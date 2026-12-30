package io.github.atengk.boot.core.lifecycle;

import io.github.atengk.boot.core.util.FileUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.core.Ordered;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 应用受管临时目录生命周期清理监听器
 * 在 Spring 容器完成优雅停机与异步线程池排空后（{@link DisposableBean#destroy()} 阶段）执行残留清理，
 * 并在目录不存在时直接跳过（绝不反向创建空目录）；支持按进程 PID 隔离目录与开关控制
 *
 * @author Ateng
 * @since 2026-10-30
 */
public class AppTempDirCleanupListener
        implements DisposableBean, ApplicationContextAware, ApplicationListener<ContextClosedEvent>, Ordered {

    private static final Logger log = LoggerFactory.getLogger(AppTempDirCleanupListener.class);

    private final String appName;
    private final boolean enabled;
    private final boolean isolateByPid;
    private final AtomicBoolean executed = new AtomicBoolean(false);
    private volatile ApplicationContext applicationContext;

    public AppTempDirCleanupListener() {
        this("application", true, false);
    }

    public AppTempDirCleanupListener(String appName) {
        this(appName, true, false);
    }

    public AppTempDirCleanupListener(String appName, boolean enabled, boolean isolateByPid) {
        this.appName = (appName != null && !appName.isBlank()) ? appName : "application";
        this.enabled = enabled;
        this.isolateByPid = isolateByPid;
    }

    @Override
    public void setApplicationContext(ApplicationContext applicationContext) throws BeansException {
        this.applicationContext = applicationContext;
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE - 10;
    }

    @Override
    public void onApplicationEvent(ContextClosedEvent event) {
        if (!enabled) {
            return;
        }
        // 受 Spring 容器托管时延后至 DisposableBean.destroy()（等待优雅停机与在途任务结束），避免误删在途临时文件
        if (this.applicationContext != null) {
            return;
        }
        if (event.getApplicationContext().getParent() != null) {
            return;
        }
        performCleanup();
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
        performCleanup();
    }

    private void performCleanup() {
        if (!executed.compareAndSet(false, true)) {
            return;
        }
        try {
            Path tempDir = FileUtil.resolveAppTempDirectoryPath(appName, isolateByPid);
            if (!Files.exists(tempDir) || Files.isSymbolicLink(tempDir)) {
                return;
            }
            int cleanedCount = FileUtil.cleanDirectorySafely(tempDir);
            if (cleanedCount > 0) {
                log.debug("[ATENG] Successfully cleaned {} temporary files in [{}]", cleanedCount, tempDir);
            }
        } catch (Exception ex) {
            // 防御异常，绝不阻塞应用停机下线
            log.warn("[ATENG] Failed to clean temporary directory for application [{}]: {}", appName, ex.getMessage());
        }
    }
}
