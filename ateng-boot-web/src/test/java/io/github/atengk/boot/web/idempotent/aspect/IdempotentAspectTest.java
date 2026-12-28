package io.github.atengk.boot.web.idempotent.aspect;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.web.idempotent.annotation.Idempotent;
import io.github.atengk.boot.web.idempotent.properties.IdempotentProperties;
import io.github.atengk.boot.web.idempotent.store.IdempotentKeyStore;
import io.github.atengk.boot.web.idempotent.store.InMemoryIdempotentKeyStore;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.reflect.MethodSignature;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.Ordered;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.util.unit.DataSize;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * 接口防重幂等 AOP 切面单元测试
 *
 * @author Ateng
 * @since 2026-11-09
 */
@DisplayName("防重幂等 AOP 切面单元测试")
class IdempotentAspectTest {

    private InMemoryIdempotentKeyStore store;
    private IdempotentProperties properties;
    private IdempotentAspect aspect;
    private MockHttpServletRequest request;
    private MockHttpServletResponse response;

    @BeforeEach
    void setUp() {
        store = new InMemoryIdempotentKeyStore();
        properties = new IdempotentProperties();
        aspect = new IdempotentAspect(store, properties);
        request = new MockHttpServletRequest("POST", "/api/order/submit");
        response = new MockHttpServletResponse();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request, response));
    }

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
        TenantContextHolder.clear();
        RequestContextHolder.resetRequestAttributes();
        store.destroy();
    }

    @Test
    @DisplayName("验证切面优先级契约")
    void shouldVerifyAspectOrder() {
        assertThat(aspect.getOrder()).isEqualTo(IdempotentAspect.ORDER);
        assertThat(IdempotentAspect.ORDER).isEqualTo(Ordered.HIGHEST_PRECEDENCE + 300);
    }

    @Test
    @DisplayName("首次请求成功放行，重复请求抛出 REPEAT_SUBMIT 异常")
    void shouldAcquireFirstAndBlockDuplicate() throws Throwable {
        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        MethodSignature signature = mock(MethodSignature.class);
        Method method = SampleOrderService.class.getMethod("submitOrder", String.class);

        when(joinPoint.getSignature()).thenReturn(signature);
        when(joinPoint.getArgs()).thenReturn(new Object[]{"ORD_1001"});
        when(joinPoint.proceed()).thenReturn("order_success");
        when(signature.getMethod()).thenReturn(method);
        when(signature.getParameterNames()).thenReturn(new String[]{"orderNo"});

        Idempotent idempotent = method.getAnnotation(Idempotent.class);

        Object result1 = aspect.around(joinPoint, idempotent);
        assertThat(result1).isEqualTo("order_success");

        // 重复调用应被拦截
        assertThatThrownBy(() -> aspect.around(joinPoint, idempotent))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(CommonResultCode.REPEAT_SUBMIT.getCode());
    }

    @Test
    @DisplayName("底层存储故障时 failOpen=false 抛出异常，failOpen=true 降级至本地内存存储")
    void shouldHandleFailOpenResilience() throws Throwable {
        IdempotentKeyStore brokenStore = mock(IdempotentKeyStore.class);
        when(brokenStore.tryLock(anyString(), anyLong(), any()))
                .thenThrow(new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(), "Redis timeout"));

        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        MethodSignature signature = mock(MethodSignature.class);
        Method method = SampleOrderService.class.getMethod("submitOrder", String.class);

        when(joinPoint.getSignature()).thenReturn(signature);
        when(joinPoint.getArgs()).thenReturn(new Object[]{"ORD_FAILOPEN"});
        when(joinPoint.proceed()).thenReturn("fallback_success");
        when(signature.getMethod()).thenReturn(method);
        when(signature.getParameterNames()).thenReturn(new String[]{"orderNo"});

        Idempotent idempotent = method.getAnnotation(Idempotent.class);

        // 1. failOpen = false
        IdempotentProperties propsClosed = new IdempotentProperties();
        propsClosed.setFailOpen(false);
        IdempotentAspect aspectClosed = new IdempotentAspect(brokenStore, propsClosed);
        assertThatThrownBy(() -> aspectClosed.around(joinPoint, idempotent))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("Redis timeout");

        // 2. failOpen = true
        IdempotentProperties propsOpen = new IdempotentProperties();
        propsOpen.setFailOpen(true);
        IdempotentAspect aspectOpen = new IdempotentAspect(brokenStore, propsOpen);
        Object result = aspectOpen.around(joinPoint, idempotent);
        assertThat(result).isEqualTo("fallback_success");
    }

    @Test
    @DisplayName("自动指纹支持 MultipartFile：同用户同文件拦截，异用户/异文件名/异内容均放行且下游流完整可读")
    void shouldGenerateAutoFingerprintForMultipartFile() throws Throwable {
        Method method = SampleOrderService.class.getMethod("uploadFile", MultipartFile.class);
        Idempotent idempotent = method.getAnnotation(Idempotent.class);

        byte[] contentA = "excel-binary-payload-v1".getBytes(StandardCharsets.UTF_8);
        byte[] contentB = "excel-binary-payload-v2".getBytes(StandardCharsets.UTF_8);

        // 1. 同一用户首次上传成功，且下游仍可无损读取完整字节流
        UserContextHolder.set("user-1");
        TenantContextHolder.setTenantId("tenant-1");
        MockMultipartFile fileA1 = new MockMultipartFile("file", "users.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", contentA);
        ProceedingJoinPoint jpA1 = mockUploadJoinPoint(method, new Object[]{fileA1}, () -> fileA1.getBytes().length);
        assertThat(aspect.around(jpA1, idempotent)).isEqualTo(contentA.length);

        // 2. 同一用户重复上传同文件名同内容 -> 拦截 REPEAT_SUBMIT
        MockMultipartFile fileA2 = new MockMultipartFile("file", "users.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", contentA);
        ProceedingJoinPoint jpA2 = mockUploadJoinPoint(method, new Object[]{fileA2}, () -> fileA2.getBytes().length);
        assertThatThrownBy(() -> aspect.around(jpA2, idempotent))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(CommonResultCode.REPEAT_SUBMIT.getCode());

        // 3. 同一用户同文件名但不同二进制内容 -> 放行
        MockMultipartFile fileB = new MockMultipartFile("file", "users.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", contentB);
        ProceedingJoinPoint jpB = mockUploadJoinPoint(method, new Object[]{fileB}, () -> fileB.getBytes().length);
        assertThat(aspect.around(jpB, idempotent)).isEqualTo(contentB.length);

        // 4. 同一用户同内容但不同文件名 -> 放行
        MockMultipartFile fileRenamed = new MockMultipartFile("file", "users-batch2.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", contentA);
        ProceedingJoinPoint jpRenamed = mockUploadJoinPoint(method, new Object[]{fileRenamed}, () -> fileRenamed.getBytes().length);
        assertThat(aspect.around(jpRenamed, idempotent)).isEqualTo(contentA.length);

        // 5. 切换用户上传相同文件名与内容 -> 放行
        UserContextHolder.set("user-2");
        MockMultipartFile fileUser2 = new MockMultipartFile("file", "users.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", contentA);
        ProceedingJoinPoint jpUser2 = mockUploadJoinPoint(method, new Object[]{fileUser2}, () -> fileUser2.getBytes().length);
        assertThat(aspect.around(jpUser2, idempotent)).isEqualTo(contentA.length);
    }

    @Test
    @DisplayName("MultipartFile 上传触发业务异常时 delKeyOnException=true 应自动释锁允许立即重试")
    void shouldReleaseMultipartLockOnBusinessException() throws Throwable {
        Method method = SampleOrderService.class.getMethod("uploadFile", MultipartFile.class);
        Idempotent idempotent = method.getAnnotation(Idempotent.class);

        UserContextHolder.set("user-retry");
        MockMultipartFile emptyFile = new MockMultipartFile("file", "empty.xlsx", "application/octet-stream", new byte[0]);
        ProceedingJoinPoint jpFail = mockUploadJoinPoint(method, new Object[]{emptyFile}, () -> {
            throw new BusinessException(CommonResultCode.BAD_REQUEST.getCode(), "上传文件不能为空");
        });
        assertThatThrownBy(() -> aspect.around(jpFail, idempotent))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("上传文件不能为空");

        // 异常已释放锁，同文件立即可重新提交
        ProceedingJoinPoint jpOk = mockUploadJoinPoint(method, new Object[]{emptyFile}, () -> "retry_ok");
        assertThat(aspect.around(jpOk, idempotent)).isEqualTo("retry_ok");
    }

    @Test
    @DisplayName("MultipartFile 超出摘要上限或禁用摘要时安全降级为元数据指纹，且在流读取异常或欺骗体积时绝不 OOM")
    void shouldDegradeGracefullyWhenMultipartExceedsLimitOrDisabledOrUnreadable() throws Throwable {
        Method method = SampleOrderService.class.getMethod("uploadFile", MultipartFile.class);
        Idempotent idempotent = method.getAnnotation(Idempotent.class);
        UserContextHolder.set("user-limit");

        // 1. 超过 maxMultipartFingerprintSize（设为 16B）：降级为元数据指纹，同文件名同大小即使内容不同也命中同一元数据指纹
        IdempotentProperties smallLimitProps = new IdempotentProperties();
        smallLimitProps.setMaxMultipartFingerprintSize(DataSize.ofBytes(16));
        IdempotentAspect smallLimitAspect = new IdempotentAspect(store, smallLimitProps);

        byte[] largeA = "0123456789abcdef-AAAA".getBytes(StandardCharsets.UTF_8);
        byte[] largeB = "0123456789abcdef-BBBB".getBytes(StandardCharsets.UTF_8);
        MockMultipartFile largeFileA = new MockMultipartFile("file", "big.bin", "application/octet-stream", largeA);
        MockMultipartFile largeFileB = new MockMultipartFile("file", "big.bin", "application/octet-stream", largeB);

        ProceedingJoinPoint jpLargeA = mockUploadJoinPoint(method, new Object[]{largeFileA}, () -> largeFileA.getBytes().length);
        assertThat(smallLimitAspect.around(jpLargeA, idempotent)).isEqualTo(largeA.length);

        ProceedingJoinPoint jpLargeB = mockUploadJoinPoint(method, new Object[]{largeFileB}, () -> largeFileB.getBytes().length);
        assertThatThrownBy(() -> smallLimitAspect.around(jpLargeB, idempotent))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(CommonResultCode.REPEAT_SUBMIT.getCode());

        // 2. 声明 size 较小但实际流大于上限：分块读取超过上限立即熔断并降级，不读取剩余流
        AtomicInteger readCalls = new AtomicInteger();
        MultipartFile spoofedSizeFile = mock(MultipartFile.class);
        when(spoofedSizeFile.getOriginalFilename()).thenReturn("spoofed.bin");
        when(spoofedSizeFile.getSize()).thenReturn(8L);
        when(spoofedSizeFile.getContentType()).thenReturn("application/octet-stream");
        when(spoofedSizeFile.isEmpty()).thenReturn(false);
        when(spoofedSizeFile.getInputStream()).thenAnswer(inv -> new InputStream() {
            private int emitted = 0;

            @Override
            public int read() {
                emitted++;
                return emitted <= 1024 ? 'x' : -1;
            }

            @Override
            public int read(byte[] b, int off, int len) {
                readCalls.incrementAndGet();
                if (emitted >= 1024) {
                    return -1;
                }
                int chunk = Math.min(len, 32);
                emitted += chunk;
                return chunk;
            }
        });
        ProceedingJoinPoint jpSpoofed = mockUploadJoinPoint(method, new Object[]{spoofedSizeFile}, () -> "spoofed_ok");
        assertThat(smallLimitAspect.around(jpSpoofed, idempotent)).isEqualTo("spoofed_ok");
        assertThat(readCalls.get()).isEqualTo(1);

        // 3. getInputStream() 抛 IOException 时优雅降级元数据且不中断请求
        MultipartFile brokenStreamFile = mock(MultipartFile.class);
        when(brokenStreamFile.getOriginalFilename()).thenReturn("broken.bin");
        when(brokenStreamFile.getSize()).thenReturn(10L);
        when(brokenStreamFile.getContentType()).thenReturn("application/octet-stream");
        when(brokenStreamFile.isEmpty()).thenReturn(false);
        when(brokenStreamFile.getInputStream()).thenThrow(new IOException("stream closed"));
        ProceedingJoinPoint jpBroken = mockUploadJoinPoint(method, new Object[]{brokenStreamFile}, () -> "broken_ok");
        assertThat(smallLimitAspect.around(jpBroken, idempotent)).isEqualTo("broken_ok");

        // 4. maxMultipartFingerprintSize = 0B 时禁用内容摘要，不打开 InputStream
        IdempotentProperties disabledProps = new IdempotentProperties();
        disabledProps.setMaxMultipartFingerprintSize(DataSize.ofBytes(0));
        IdempotentAspect disabledAspect = new IdempotentAspect(store, disabledProps);
        MultipartFile noReadFile = mock(MultipartFile.class);
        when(noReadFile.getOriginalFilename()).thenReturn("meta-only.bin");
        when(noReadFile.getSize()).thenReturn(5L);
        when(noReadFile.getContentType()).thenReturn("text/plain");
        when(noReadFile.isEmpty()).thenReturn(false);
        when(noReadFile.getInputStream()).thenReturn(new ByteArrayInputStream("12345".getBytes(StandardCharsets.UTF_8)));

        ProceedingJoinPoint jpDisabled = mockUploadJoinPoint(method, new Object[]{noReadFile}, () -> "meta_ok");
        assertThat(disabledAspect.around(jpDisabled, idempotent)).isEqualTo("meta_ok");
        verify(noReadFile, never()).getInputStream();
    }

    @Test
    @DisplayName("自动指纹支持 MultipartFile[] 与 List<MultipartFile> 多文件批量上传防重")
    void shouldGenerateAutoFingerprintForMultipartArrayAndCollection() throws Throwable {
        UserContextHolder.set("user-batch");
        MockMultipartFile file1 = new MockMultipartFile("files", "a.txt", "text/plain", "alpha".getBytes(StandardCharsets.UTF_8));
        MockMultipartFile file2 = new MockMultipartFile("files", "b.txt", "text/plain", "beta".getBytes(StandardCharsets.UTF_8));
        MockMultipartFile file2Modified = new MockMultipartFile("files", "b.txt", "text/plain", "beta-2".getBytes(StandardCharsets.UTF_8));

        // 1. MultipartFile[]
        Method arrayMethod = SampleOrderService.class.getMethod("uploadArray", MultipartFile[].class);
        Idempotent arrayIdem = arrayMethod.getAnnotation(Idempotent.class);
        ProceedingJoinPoint jpArr1 = mockUploadJoinPoint(arrayMethod, new Object[]{new MultipartFile[]{file1, file2}}, () -> "arr_ok");
        assertThat(aspect.around(jpArr1, arrayIdem)).isEqualTo("arr_ok");

        ProceedingJoinPoint jpArrDup = mockUploadJoinPoint(arrayMethod, new Object[]{new MultipartFile[]{file1, file2}}, () -> "arr_ok");
        assertThatThrownBy(() -> aspect.around(jpArrDup, arrayIdem))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(CommonResultCode.REPEAT_SUBMIT.getCode());

        ProceedingJoinPoint jpArrDiff = mockUploadJoinPoint(arrayMethod, new Object[]{new MultipartFile[]{file1, file2Modified}}, () -> "arr_diff_ok");
        assertThat(aspect.around(jpArrDiff, arrayIdem)).isEqualTo("arr_diff_ok");

        // 2. List<MultipartFile>
        Method listMethod = SampleOrderService.class.getMethod("uploadList", List.class);
        Idempotent listIdem = listMethod.getAnnotation(Idempotent.class);
        ProceedingJoinPoint jpList1 = mockUploadJoinPoint(listMethod, new Object[]{List.of(file1, file2)}, () -> "list_ok");
        assertThat(aspect.around(jpList1, listIdem)).isEqualTo("list_ok");

        ProceedingJoinPoint jpListDup = mockUploadJoinPoint(listMethod, new Object[]{List.of(file1, file2)}, () -> "list_ok");
        assertThatThrownBy(() -> aspect.around(jpListDup, listIdem))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(CommonResultCode.REPEAT_SUBMIT.getCode());

        ProceedingJoinPoint jpListDiff = mockUploadJoinPoint(listMethod, new Object[]{List.of(file1, file2Modified)}, () -> "list_diff_ok");
        assertThat(aspect.around(jpListDiff, listIdem)).isEqualTo("list_diff_ok");
    }

    @FunctionalInterface
    private interface ThrowingSupplier {
        Object get() throws Throwable;
    }

    private ProceedingJoinPoint mockUploadJoinPoint(Method method, Object[] args, ThrowingSupplier action) throws Throwable {
        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        MethodSignature signature = mock(MethodSignature.class);
        when(joinPoint.getSignature()).thenReturn(signature);
        when(joinPoint.getArgs()).thenReturn(args);
        when(joinPoint.proceed()).thenAnswer(inv -> action.get());
        when(signature.getMethod()).thenReturn(method);
        when(signature.toShortString()).thenReturn("SampleOrderService." + method.getName() + "(..)");
        return joinPoint;
    }

    static class SampleOrderService {
        @Idempotent(key = "#orderNo", timeout = 10, timeUnit = TimeUnit.SECONDS)
        public String submitOrder(String orderNo) {
            return "order_success";
        }

        @Idempotent(prefix = "file:upload:", timeout = 10, timeUnit = TimeUnit.SECONDS)
        public Object uploadFile(MultipartFile file) {
            return "upload_success";
        }

        @Idempotent(prefix = "file:batch-arr:", timeout = 10, timeUnit = TimeUnit.SECONDS)
        public String uploadArray(MultipartFile[] files) {
            return "arr_success";
        }

        @Idempotent(prefix = "file:batch-list:", timeout = 10, timeUnit = TimeUnit.SECONDS)
        public String uploadList(List<MultipartFile> files) {
            return "list_success";
        }
    }
}
