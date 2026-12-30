package io.github.atengk.boot.core.lifecycle;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.core.Ordered;

import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 应用优雅下线生命周期监听器
 * 在 Spring 容器完成优雅停机与受管组件销毁后输出友好摘要与总运行时长 (Uptime)；
 * 同时保持向后兼容，支持脱离容器直接触发 {@link ContextClosedEvent}
 *
 * @author Ateng
 * @since 2026-10-30
 */
public class AppShutdownListener
        implements DisposableBean, ApplicationContextAware, ApplicationListener<ContextClosedEvent>, Ordered {

    private static final Logger log = LoggerFactory.getLogger(AppShutdownListener.class);

    private final boolean enabled;
    private final AtomicBoolean reported = new AtomicBoolean(false);
    private volatile ApplicationContext applicationContext;

    public AppShutdownListener() {
        this(true);
    }

    public AppShutdownListener(boolean enabled) {
        this.enabled = enabled;
    }

    @Override
    public void setApplicationContext(ApplicationContext applicationContext) throws BeansException {
        this.applicationContext = applicationContext;
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }

    @Override
    public void onApplicationEvent(ContextClosedEvent event) {
        if (!enabled) {
            return;
        }
        // 受 Spring 容器托管时延后至 DisposableBean.destroy()（在优雅停机与线程池排空之后）再输出摘要
        if (this.applicationContext != null) {
            return;
        }
        if (event.getApplicationContext().getParent() != null) {
            return;
        }
        logGracefulShutdown(event.getApplicationContext());
    }

    @Override
    public void destroy() {
        if (!enabled) {
            return;
        }
        ApplicationContext ctx = this.applicationContext;
        if (ctx != null && ctx.getParent() != null) {
            return;
        }
        logGracefulShutdown(ctx);
    }

    private void logGracefulShutdown(ApplicationContext ctx) {
        if (!reported.compareAndSet(false, true)) {
            return;
        }
        String appName = ctx != null
                ? ctx.getEnvironment().getProperty("spring.application.name", "application")
                : "application";
        long uptimeMs = ManagementFactory.getRuntimeMXBean().getUptime();
        String formattedUptime = formatUptime(uptimeMs);

        log.info("[ATENG] Application [{}] stopped gracefully. Total Uptime: {}", appName, formattedUptime);
    }

    /**
     * 格式化运行时长为可读字符串
     *
     * @param uptimeMs 毫秒数（小于 0 时按 0 处理）
     * @return 格式化时长（如 "2h 15m 30s" 或 "12.345s"）
     */
    public static String formatUptime(long uptimeMs) {
        long safeMs = Math.max(0L, uptimeMs);
        Duration duration = Duration.ofMillis(safeMs);
        long hours = duration.toHours();
        long minutes = duration.toMinutesPart();
        long seconds = duration.toSecondsPart();

        if (hours > 0) {
            return String.format(Locale.ROOT, "%dh %dm %ds", hours, minutes, seconds);
        }
        if (minutes > 0) {
            return String.format(Locale.ROOT, "%dm %ds", minutes, seconds);
        }
        return String.format(Locale.ROOT, "%.3fs", safeMs / 1000.0);
    }
}
