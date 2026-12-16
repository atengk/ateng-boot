package io.github.atengk.boot.core.context;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.i18n.LocaleContext;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.i18n.SimpleLocaleContext;

import java.util.Locale;
import java.util.ServiceLoader;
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
}
