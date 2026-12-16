package io.github.atengk.boot.pay.core.context;

import io.github.atengk.boot.core.context.AsyncContext;
import io.github.atengk.boot.core.context.AsyncContextSnapshotProvider;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.pay.autoconfigure.AtengPayAutoConfiguration;
import io.github.atengk.boot.pay.enums.PayChannel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 支付商户上下文持有者单元测试
 *
 * @author Ateng
 * @since 2026-10-23
 */
class PayContextHolderTest {

    @AfterEach
    void tearDown() {
        PayContextHolder.clear();
        TenantContextHolder.clear();
    }

    @Test
    @DisplayName("直接商户设置与获取测试")
    void testDirectMerchantSetting() {
        assertNull(PayContextHolder.getDirectMerchantId());
        assertNull(PayContextHolder.getMerchantId());

        PayContextHolder.setMerchantId("mch_1001");
        assertEquals("mch_1001", PayContextHolder.getDirectMerchantId());
        assertEquals("mch_1001", PayContextHolder.getMerchantId());

        PayContextHolder.clear();
        assertNull(PayContextHolder.getDirectMerchantId());
        assertNull(PayContextHolder.getMerchantId());
    }

    @Test
    @DisplayName("多租户级联无感回退测试")
    void testTenantContextFallback() {
        // 1. 当 PayContext 未设置时，自动回退到 Core 的 TenantContextHolder
        TenantContextHolder.setTenantId("tenant_saas_001");
        assertNull(PayContextHolder.getDirectMerchantId(), "Direct 不应有值");
        assertEquals("tenant_saas_001", PayContextHolder.getMerchantId(), "应自动回退到租户上下文");

        // 2. 当 PayContext 显式设置时，覆盖租户上下文
        PayContextHolder.setMerchantId("mch_explicit_override");
        assertEquals("mch_explicit_override", PayContextHolder.getDirectMerchantId());
        assertEquals("mch_explicit_override", PayContextHolder.getMerchantId(), "显式商户号应优先于租户上下文");

        // 3. 清理 PayContext 后，应再次自动回退到租户上下文
        PayContextHolder.clear();
        assertEquals("tenant_saas_001", PayContextHolder.getMerchantId());
    }

    @Test
    @DisplayName("受控闭包 runWithMerchant 嵌套执行与现场还原")
    void testRunWithMerchantNested() {
        PayContextHolder.setMerchantId("outer_mch");
        assertEquals("outer_mch", PayContextHolder.getMerchantId());

        PayContextHolder.runWithMerchant("inner_mch_1", () -> {
            assertEquals("inner_mch_1", PayContextHolder.getMerchantId());

            String result = PayContextHolder.runWithMerchant("inner_mch_2", () -> {
                assertEquals("inner_mch_2", PayContextHolder.getMerchantId());
                return "SUCCESS_2";
            });

            assertEquals("SUCCESS_2", result);
            assertEquals("inner_mch_1", PayContextHolder.getMerchantId(), "内层2退出后应还原为内层1");
        });

        assertEquals("outer_mch", PayContextHolder.getMerchantId(), "内层全部退出后应还原为外层商户");
    }

    @Test
    @DisplayName("跨线程 ThreadLocal 上下文隔离测试")
    void testThreadLocalIsolation() throws Exception {
        PayContextHolder.setMerchantId("main_thread_mch");

        AtomicReference<String> asyncMerchant = new AtomicReference<>();
        Thread asyncThread = new Thread(() -> {
            asyncMerchant.set(PayContextHolder.getMerchantId());
            PayContextHolder.setMerchantId("async_thread_mch");
        });

        asyncThread.start();
        asyncThread.join();

        assertNull(asyncMerchant.get(), "子线程不应读取到父线程未透传的上下文");
        assertEquals("main_thread_mch", PayContextHolder.getMerchantId(), "主线程上下文不应受子线程篡改");
    }

    @Test
    @DisplayName("AppId 设置与兜底解析测试")
    void testAppIdResolution() {
        assertNull(PayContextHolder.getDirectAppId());
        assertNull(PayContextHolder.getAppId());

        // 当仅设置 MerchantId 时，AppId 默认回退为 MerchantId
        PayContextHolder.setMerchantId("mch_app_fallback");
        assertEquals("mch_app_fallback", PayContextHolder.getAppId());
        assertNull(PayContextHolder.getDirectAppId());

        // 当显式设置 AppId 时，优先返回 AppId
        PayContextHolder.setAppId("wx1234567890");
        assertEquals("wx1234567890", PayContextHolder.getDirectAppId());
        assertEquals("wx1234567890", PayContextHolder.getAppId());
    }

    @Test
    @DisplayName("MerchantKey 语义别名读写、租户回退与清理兼容性测试")
    void testMerchantKeyAliasCompatibility() {
        assertNull(PayContextHolder.getMerchantKey());

        // 1. 通过 setMerchantKey 写入可同时被 getMerchantKey 与 getMerchantId 读取
        PayContextHolder.setMerchantKey("tenant_key_01");
        assertEquals("tenant_key_01", PayContextHolder.getMerchantKey());
        assertEquals("tenant_key_01", PayContextHolder.getMerchantId());
        assertEquals("tenant_key_01", PayContextHolder.getDirectMerchantId());

        // 2. 与 setMerchantId / runWithMerchant 互操作保持对称
        PayContextHolder.runWithMerchant("nested_key_02", () ->
                assertEquals("nested_key_02", PayContextHolder.getMerchantKey()));
        assertEquals("tenant_key_01", PayContextHolder.getMerchantKey());

        // 3. 清理后同步回退租户上下文，再清零归 null
        PayContextHolder.clear();
        TenantContextHolder.setTenantId("saas_tenant_03");
        assertEquals("saas_tenant_03", PayContextHolder.getMerchantKey());
        TenantContextHolder.clear();
        assertNull(PayContextHolder.getMerchantKey());
    }

    @Test
    @DisplayName("PayContextSnapshotProvider 联动 AsyncContext 异步透传并还原清理 PayContextHolder")
    void testAsyncContextSnapshotPropagationAndCleanup() throws Exception {
        PayContextHolder.setMerchantId("async_mch_01");
        PayContextHolder.setAppId("async_app_02");
        PayContextHolder.setChannel(PayChannel.WECHAT_PAY);

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            // 预设工作线程原有现场，验证任务结束后精准还原且不泄漏新任务数据
            pool.submit(() -> {
                PayContextHolder.setMerchantId("worker_prev_mch");
                PayContextHolder.setAppId("worker_prev_app");
                PayContextHolder.setChannel(PayChannel.ALIPAY);
            }).get(5, TimeUnit.SECONDS);

            AtomicReference<String> capturedMerchant = new AtomicReference<>();
            AtomicReference<String> capturedApp = new AtomicReference<>();
            AtomicReference<PayChannel> capturedChannel = new AtomicReference<>();

            Runnable wrapped = AsyncContext.wrap(() -> {
                capturedMerchant.set(PayContextHolder.getDirectMerchantId());
                capturedApp.set(PayContextHolder.getDirectAppId());
                capturedChannel.set(PayContextHolder.getChannel());
            });

            pool.submit(wrapped).get(5, TimeUnit.SECONDS);

            assertEquals("async_mch_01", capturedMerchant.get());
            assertEquals("async_app_02", capturedApp.get());
            assertEquals(PayChannel.WECHAT_PAY, capturedChannel.get());

            // 校验工作线程已恢复至任务前现场，未污染为 async_mch_01
            Future<String> workerRestored = pool.submit(() -> {
                String current = PayContextHolder.getDirectMerchantId()
                        + "|" + PayContextHolder.getDirectAppId()
                        + "|" + PayContextHolder.getChannel();
                PayContextHolder.clear();
                return current;
            });
            assertEquals("worker_prev_mch|worker_prev_app|ALIPAY", workerRestored.get(5, TimeUnit.SECONDS));

            // 校验无工作线程前置现场时自动清理归 null
            PayContextHolder.clear();
            PayContextHolder.setMerchantId("parent_only");
            pool.submit(AsyncContext.wrap(() -> assertEquals("parent_only", PayContextHolder.getDirectMerchantId())))
                    .get(5, TimeUnit.SECONDS);
            assertNull(pool.submit(PayContextHolder::getDirectMerchantId).get(5, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("AtengPayAutoConfiguration 自动装配 PayContextSnapshotProvider Bean")
    void testAutoConfigurationRegistersSnapshotProvider() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengPayAutoConfiguration.class))
                .run(context -> {
                    assertTrue(context.containsBean("payContextSnapshotProvider"));
                    assertInstanceOf(PayContextSnapshotProvider.class,
                            context.getBean(AsyncContextSnapshotProvider.class));
                });
    }
}
