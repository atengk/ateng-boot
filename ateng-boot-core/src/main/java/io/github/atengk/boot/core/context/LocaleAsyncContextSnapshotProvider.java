package io.github.atengk.boot.core.context;

import org.springframework.context.i18n.LocaleContext;
import org.springframework.context.i18n.LocaleContextHolder;

/**
 * 国际化语种上下文异步全链路快照提供者
 * 在异步任务调度前捕获当前线程的 {@link LocaleContextHolder} 语种及可选时区上下文快照，
 * 于工作线程安全应用并在 finally 块精确还原前序现场，避免异步执行丢失请求 Locale 或导致线程池语种污染；
 * 当类路径缺失 {@code spring-context} 时自动降级为零异常空操作
 *
 * @author Ateng
 * @since 2026-12-16
 */
public class LocaleAsyncContextSnapshotProvider implements AsyncContextSnapshotProvider {

    private static final String LOCALE_CONTEXT_HOLDER_CLASS =
            "org.springframework.context.i18n.LocaleContextHolder";

    private static final boolean LOCALE_CONTEXT_HOLDER_PRESENT = isLocaleContextHolderPresent();

    private static boolean isLocaleContextHolderPresent() {
        try {
            Class.forName(LOCALE_CONTEXT_HOLDER_CLASS, false, LocaleAsyncContextSnapshotProvider.class.getClassLoader());
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 仅在确认类路径存在 spring-context 时由 JVM 延迟加载，避免无 Spring 依赖场景触发 NoClassDefFoundError
     */
    private static final class SpringLocaleBridge {

        private SpringLocaleBridge() {
        }

        private static Object capture() {
            return LocaleContextHolder.getLocaleContext();
        }

        private static void restore(Object snapshot) {
            if (snapshot instanceof LocaleContext localeContext) {
                LocaleContextHolder.setLocaleContext(localeContext);
            } else {
                LocaleContextHolder.resetLocaleContext();
            }
        }
    }

    // 保留对象引用判等：防止 Spring 容器销毁注销 Bean 时将 ServiceLoader 加载的全局 SPI 实例误删

    @Override
    public Object capture() {
        if (!LOCALE_CONTEXT_HOLDER_PRESENT) {
            return null;
        }
        return SpringLocaleBridge.capture();
    }

    @Override
    public Object capturePrevious() {
        return capture();
    }

    @Override
    public void apply(Object snapshot) {
        if (!LOCALE_CONTEXT_HOLDER_PRESENT) {
            return;
        }
        SpringLocaleBridge.restore(snapshot);
    }

    @Override
    public void restore(Object previous) {
        if (!LOCALE_CONTEXT_HOLDER_PRESENT) {
            return;
        }
        SpringLocaleBridge.restore(previous);
    }
}
