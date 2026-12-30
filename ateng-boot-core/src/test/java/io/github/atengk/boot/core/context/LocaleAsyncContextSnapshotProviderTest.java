package io.github.atengk.boot.core.context;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.i18n.LocaleContext;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.i18n.SimpleLocaleContext;
import org.springframework.context.i18n.SimpleTimeZoneAwareLocaleContext;
import org.springframework.context.i18n.TimeZoneAwareLocaleContext;

import java.util.Locale;
import java.util.ServiceLoader;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.StreamSupport;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 国际化语种上下文异步快照提供者测试
 *
 * @author Ateng
 * @since 2026-12-16
 */
@DisplayName("LocaleAsyncContextSnapshotProvider 单元测试")
class LocaleAsyncContextSnapshotProviderTest {

    private final LocaleAsyncContextSnapshotProvider provider = new LocaleAsyncContextSnapshotProvider();

    @BeforeEach
    @AfterEach
    void cleanup() {
        LocaleContextHolder.resetLocaleContext();
    }

    @Test
    @DisplayName("通过 SPI ServiceLoader 自动发现 LocaleAsyncContextSnapshotProvider")
    void shouldBeDiscoveredViaServiceLoader() {
        ServiceLoader<AsyncContextSnapshotProvider> loader = ServiceLoader.load(AsyncContextSnapshotProvider.class);
        boolean found = StreamSupport.stream(loader.spliterator(), false)
                .anyMatch(LocaleAsyncContextSnapshotProvider.class::isInstance);
        assertTrue(found, "META-INF/services 应自动注册 LocaleAsyncContextSnapshotProvider");
    }

    @Test
    @DisplayName("捕获并应用父线程 LocaleContext 且在 restore 时准确还原工作线程旧现场")
    void shouldCaptureApplyAndRestoreLocaleContext() {
        LocaleContext parentContext = new SimpleLocaleContext(Locale.SIMPLIFIED_CHINESE);
        LocaleContextHolder.setLocaleContext(parentContext);
        Object captured = provider.capture();
        assertSame(parentContext, captured);

        // 模拟工作线程原有语种现场
        LocaleContext workerOldContext = new SimpleLocaleContext(Locale.KOREA);
        LocaleContextHolder.setLocaleContext(workerOldContext);
        Object previous = provider.capturePrevious();

        provider.apply(captured);
        assertEquals(Locale.SIMPLIFIED_CHINESE, LocaleContextHolder.getLocale());

        provider.restore(previous);
        assertEquals(Locale.KOREA, LocaleContextHolder.getLocale());

        // 若传入 null 快照则清理当前线程语种上下文
        provider.apply(null);
        assertNull(LocaleContextHolder.getLocaleContext());
    }

    @Test
    @DisplayName("捕获延迟 LocaleContext 时提前物化为脱离 HttpServletRequest 的不可变快照")
    void shouldMaterializeLazyLocaleContextBeforeRequestRecycled() {
        AtomicBoolean recycled = new AtomicBoolean(false);
        AtomicInteger readCount = new AtomicInteger(0);
        // 模拟 Spring MVC DispatcherServlet#buildLocaleContext 绑定的延迟 Lambda（持有 Tomcat RequestFacade）
        LocaleContext lazyRequestLocaleContext = () -> {
            readCount.incrementAndGet();
            if (recycled.get()) {
                throw new IllegalStateException("The request object has been recycled and is no longer associated with this facade");
            }
            return Locale.SIMPLIFIED_CHINESE;
        };

        LocaleContextHolder.setLocaleContext(lazyRequestLocaleContext);
        Object captured = provider.capture();
        assertNotNull(captured);
        assertNotSame(lazyRequestLocaleContext, captured);
        assertEquals(1, readCount.get(), "capture 阶段必须在父线程立即求值一次");

        // 模拟 HTTP 响应结束、Tomcat 回收 RequestFacade
        recycled.set(true);
        LocaleContextHolder.resetLocaleContext();

        provider.apply(captured);
        assertEquals(Locale.SIMPLIFIED_CHINESE, LocaleContextHolder.getLocale());
        assertEquals(1, readCount.get(), "异步线程读取已物化快照时绝不能再次访问原始请求对象");
    }

    @Test
    @DisplayName("捕获延迟 TimeZoneAwareLocaleContext 时同步物化 Locale 与 TimeZone，已回收态平滑降级 null")
    void shouldMaterializeLazyTimeZoneAwareLocaleContextAndDegradeWhenAlreadyRecycled() {
        AtomicBoolean recycled = new AtomicBoolean(false);
        TimeZone shanghai = TimeZone.getTimeZone("Asia/Shanghai");
        TimeZoneAwareLocaleContext lazyTzContext = new TimeZoneAwareLocaleContext() {
            @Override
            public Locale getLocale() {
                if (recycled.get()) {
                    throw new IllegalStateException("The request object has been recycled and is no longer associated with this facade");
                }
                return Locale.US;
            }

            @Override
            public TimeZone getTimeZone() {
                if (recycled.get()) {
                    throw new IllegalStateException("The request object has been recycled and is no longer associated with this facade");
                }
                return shanghai;
            }
        };

        LocaleContextHolder.setLocaleContext(lazyTzContext);
        Object captured = provider.capture();
        assertInstanceOf(SimpleTimeZoneAwareLocaleContext.class, captured);

        // HTTP 请求回收后在异步线程应用快照，Locale 与 TimeZone 均保持完整
        recycled.set(true);
        LocaleContextHolder.resetLocaleContext();
        provider.apply(captured);
        assertEquals(Locale.US, LocaleContextHolder.getLocale());
        assertEquals(shanghai, LocaleContextHolder.getTimeZone());

        // 若捕获瞬间源延迟上下文已处于回收异常态，应平滑降级返回 null 而非阻断异步提交
        LocaleContextHolder.setLocaleContext(lazyTzContext);
        assertNull(provider.capture());
    }
}
