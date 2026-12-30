package io.github.atengk.boot.core.context;

import org.springframework.context.i18n.LocaleContext;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.i18n.SimpleLocaleContext;
import org.springframework.context.i18n.SimpleTimeZoneAwareLocaleContext;
import org.springframework.context.i18n.TimeZoneAwareLocaleContext;

import java.util.Locale;
import java.util.TimeZone;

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
            LocaleContext current = LocaleContextHolder.getLocaleContext();
            if (current == null) {
                return null;
            }
            // 已是脱离 Servlet 容器对象生命周期的不可变值快照，直接零拷贝复用
            if (current.getClass() == SimpleLocaleContext.class
                    || current.getClass() == SimpleTimeZoneAwareLocaleContext.class) {
                return current;
            }
            // Spring MVC DispatcherServlet#buildLocaleContext 默认绑定持有 Tomcat RequestFacade 的延迟 Lambda，
            // 必须在父线程活跃期内提前求值物化为纯值对象，防止 HTTP 响应回收请求后异步线程触发 IllegalStateException
            try {
                Locale locale = current.getLocale();
                if (current instanceof TimeZoneAwareLocaleContext timeZoneAware) {
                    TimeZone timeZone = timeZoneAware.getTimeZone();
                    return new SimpleTimeZoneAwareLocaleContext(locale, timeZone);
                }
                return new SimpleLocaleContext(locale);
            } catch (IllegalStateException ex) {
                // 捕获瞬间若源延迟上下文关联的请求已被容器回收，则安全降级为空快照，避免阻断异步提交
                return null;
            }
        }

        private static Object capturePrevious() {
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
        if (!LOCALE_CONTEXT_HOLDER_PRESENT) {
            return null;
        }
        return SpringLocaleBridge.capturePrevious();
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
