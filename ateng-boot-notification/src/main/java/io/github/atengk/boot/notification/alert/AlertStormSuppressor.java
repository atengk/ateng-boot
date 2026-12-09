package io.github.atengk.boot.notification.alert;

import io.github.atengk.boot.core.context.AsyncContext;
import io.github.atengk.boot.core.util.BusinessAssert;
import io.github.atengk.boot.core.util.DigestUtil;
import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.notification.exception.NotificationException;
import io.github.atengk.boot.notification.exception.NotificationResultCode;
import io.github.atengk.boot.notification.model.CardColor;
import io.github.atengk.boot.notification.model.CardMessage;
import io.github.atengk.boot.notification.properties.NotificationAlertProperties;
import io.github.atengk.boot.notification.template.NotificationTemplate;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.lang.reflect.Method;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 协同通知防告警风暴聚合抑制引擎
 * 基于 MD5 异常指纹实施“首发即时通报 + 窗口期原子计数静默拦截 + 周期末聚合通报”三阶抗洪算法
 *
 * @author Ateng
 * @since 2026-10-23
 */
@Slf4j
public class AlertStormSuppressor implements DisposableBean {

    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final String DETAIL_ACTION_TEXT = "查看链路详情";

    private final NotificationTemplate notificationTemplate;
    private final NotificationAlertProperties alertProperties;
    private final TaskScheduler taskScheduler;
    private final boolean selfManagedScheduler;
    private final AlertStormWindowStore distributedWindowStore;

    private final ConcurrentMap<String, SuppressRecord> activeWindows = new ConcurrentHashMap<>();

    public AlertStormSuppressor(NotificationTemplate notificationTemplate, NotificationAlertProperties alertProperties) {
        this(notificationTemplate, alertProperties, createDefaultManagedScheduler(), true, null);
    }

    public AlertStormSuppressor(NotificationTemplate notificationTemplate,
                                NotificationAlertProperties alertProperties,
                                TaskScheduler taskScheduler) {
        this(notificationTemplate, alertProperties, requireTaskScheduler(taskScheduler), false, null);
    }

    public AlertStormSuppressor(NotificationTemplate notificationTemplate,
                                NotificationAlertProperties alertProperties,
                                TaskScheduler taskScheduler,
                                AlertStormWindowStore distributedWindowStore) {
        this(notificationTemplate, alertProperties, requireTaskScheduler(taskScheduler), false, distributedWindowStore);
    }

    private AlertStormSuppressor(NotificationTemplate notificationTemplate,
                                 NotificationAlertProperties alertProperties,
                                 TaskScheduler taskScheduler,
                                 boolean selfManagedScheduler,
                                 AlertStormWindowStore distributedWindowStore) {
        this.notificationTemplate = notificationTemplate;
        this.alertProperties = alertProperties != null ? alertProperties : new NotificationAlertProperties();
        this.taskScheduler = taskScheduler;
        this.selfManagedScheduler = selfManagedScheduler;
        this.distributedWindowStore = distributedWindowStore;
    }

    /**
     * 处理异常告警上下文（执行三阶防风暴抑制算法，支持分布式 Leader-Pod Redis 协同与单机平滑降级）
     *
     * @param alert 结构化告警上下文
     * @return true 若为首发并立即触发了紧急通报；false 若命中窗口期被静默拦截
     */
    public boolean processAlert(AlertContext alert) {
        if (alert == null) {
            return false;
        }

        String fingerprint = alert.getFingerprint();
        Duration window = (alert.getSuppressWindow() != null && !alert.getSuppressWindow().isNegative() && !alert.getSuppressWindow().isZero())
                ? alert.getSuppressWindow()
                : alertProperties.getSuppressWindow();
        if (window == null || window.isZero() || window.isNegative()) {
            window = Duration.ofSeconds(60);
        }

        if (isDistributedEnabled()) {
            return processDistributedAlert(alert, fingerprint, window);
        }
        return processLocalAlert(alert, fingerprint, window);
    }

    private boolean isDistributedEnabled() {
        return alertProperties.isDistributed() && distributedWindowStore != null;
    }

    private boolean processDistributedAlert(AlertContext alert, String fingerprint, Duration window) {
        String windowId = IdUtil.fastSimpleUUID();
        boolean acquiredLeader;
        try {
            acquiredLeader = distributedWindowStore.tryAcquireOrIncrement(fingerprint, windowId, window);
        } catch (Exception ex) {
            if (alertProperties.isFailOpenOnRedisError()) {
                log.warn("分布式防告警风暴 Redis 协同异常，触发 fail-open 降级至本地内存窗口抑制 [fingerprint={}]: {}",
                        fingerprint, ex.getMessage(), ex);
                return processLocalAlert(alert, fingerprint, window);
            }
            throw new NotificationException(NotificationResultCode.NOTIFICATION_CIRCUIT_BROKEN,
                    "分布式防告警风暴 Redis 协同异常（fail-closed） [fingerprint=" + fingerprint + "]: " + ex.getMessage(), ex);
        }

        if (acquiredLeader) {
            AsyncContext.ContextSnapshot callerSnapshot = AsyncContext.capture();
            SuppressRecord leaderRecord = new SuppressRecord(alert, window, callerSnapshot, windowId);
            activeWindows.put(fingerprint, leaderRecord);

            dispatchInitialEmergencyAlert(alert, fingerprint);

            try {
                ScheduledFuture<?> future = taskScheduler.schedule(
                        () -> onDistributedWindowExpired(fingerprint, windowId),
                        Instant.now().plus(window)
                );
                leaderRecord.setScheduledFuture(future);
            } catch (Throwable ex) {
                activeWindows.remove(fingerprint, leaderRecord);
                distributedWindowStore.releaseWindow(fingerprint, windowId);
                log.error("分布式防告警风暴汇总调度提交失败，已回滚清理抑制窗口 [fingerprint={}]: {}",
                        fingerprint, ex.getMessage(), ex);
            }
            return true;
        }

        SuppressRecord localMirror = activeWindows.get(fingerprint);
        if (localMirror != null) {
            localMirror.incrementSuppressed();
        }
        if (log.isDebugEnabled()) {
            log.debug("Suppressing duplicate alert in distributed window [fingerprint={}]", fingerprint);
        }
        return false;
    }

    private boolean processLocalAlert(AlertContext alert, String fingerprint, Duration window) {
        AsyncContext.ContextSnapshot callerSnapshot = AsyncContext.capture();
        SuppressRecord newRecord = new SuppressRecord(alert, window, callerSnapshot, null);
        SuppressRecord existing = activeWindows.putIfAbsent(fingerprint, newRecord);

        if (existing == null) {
            // 阶段一：首发即时透传
            dispatchInitialEmergencyAlert(alert, fingerprint);

            // 依托 Spring 受管 TaskScheduler 调度周期末汇总通报任务；若调度提交被拒绝则立即回滚窗口避免永久静默
            try {
                ScheduledFuture<?> future = taskScheduler.schedule(
                        () -> onWindowExpired(fingerprint),
                        Instant.now().plus(window)
                );
                newRecord.setScheduledFuture(future);
            } catch (Throwable ex) {
                activeWindows.remove(fingerprint, newRecord);
                log.error("防告警风暴汇总调度提交失败，已回滚清理抑制窗口 [fingerprint={}]: {}",
                        fingerprint, ex.getMessage(), ex);
            }
            return true;
        } else {
            // 阶段二：窗口期静默抗洪，累加原子计数器
            int suppressedCount = existing.incrementSuppressed();
            if (log.isDebugEnabled()) {
                log.debug("Suppressing duplicate alert [fingerprint={}, count={}]", fingerprint, suppressedCount);
            }
            return false;
        }
    }

    private void dispatchInitialEmergencyAlert(AlertContext alert, String fingerprint) {
        if (log.isDebugEnabled()) {
            log.debug("Dispatching initial emergency alert [fingerprint={}, method={}]",
                    fingerprint, alert.getMethodSignature());
        }
        try {
            sendEmergencyAlert(alert);
        } catch (Throwable ex) {
            log.error("首发即时告警卡片推送失败 [fingerprint={}, channel={}]: {}",
                    fingerprint, alert.getChannel(), ex.getMessage(), ex);
        }
    }

    /**
     * 计算异常指纹无碰撞哈希
     * 算法：MD5(ExceptionClassName + ":" + RootCauseClassName + ":" + MethodSignature + ":" + LineNumber)
     *
     * @param method    触发异常的目标方法
     * @param throwable 抛出的异常对象
     * @return 32 位小写十六进制 MD5 摘要
     */
    public static String computeFingerprint(Method method, Throwable throwable) {
        if (throwable == null) {
            return "00000000000000000000000000000000";
        }
        String exceptionClassName = throwable.getClass().getName();
        Throwable rootCause = findRootCause(throwable);
        String rootCauseClassName = rootCause.getClass().getName();
        String methodSignature = (method != null)
                ? method.getDeclaringClass().getName() + "#" + method.getName()
                : "unknown";
        int lineNumber = findFirstBusinessLineNumber(throwable, method);

        String raw = exceptionClassName + ":" + rootCauseClassName + ":" + methodSignature + ":" + lineNumber;
        return DigestUtil.md5Hex(raw);
    }

    /**
     * 提取最底层根因异常
     *
     * @param throwable 抛出的异常
     * @return 根因异常
     */
    public static Throwable findRootCause(Throwable throwable) {
        if (throwable == null) {
            return null;
        }
        Throwable root = throwable;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        return root;
    }

    /**
     * 查找业务代码首发错误行号
     *
     * @param throwable 异常实例
     * @param method    触发方法
     * @return 错误行号，未检索到返回 0
     */
    public static int findFirstBusinessLineNumber(Throwable throwable, Method method) {
        if (throwable == null) {
            return 0;
        }
        String declaringClassName = (method != null) ? method.getDeclaringClass().getName() : null;

        // 穿透异常因果链（从外层向内层 cause 追溯），查找业务声明类所在的真实代码行号
        Throwable current = throwable;
        while (current != null) {
            for (StackTraceElement element : current.getStackTrace()) {
                if (declaringClassName != null && element.getClassName().equals(declaringClassName)) {
                    return Math.max(0, element.getLineNumber());
                }
            }
            if (current.getCause() == null || current.getCause() == current) {
                break;
            }
            current = current.getCause();
        }

        // 若未匹配到声明类，优先取 rootCause 顶层行号，最后保底取外层首行
        Throwable root = findRootCause(throwable);
        if (root != null && root.getStackTrace().length > 0) {
            return Math.max(0, root.getStackTrace()[0].getLineNumber());
        }
        if (throwable.getStackTrace().length > 0) {
            return Math.max(0, throwable.getStackTrace()[0].getLineNumber());
        }
        return 0;
    }

    /**
     * 获取当前处于活跃抑制窗口中的指纹数量
     *
     * @return 活跃窗口数量
     */
    public int getActiveWindowsCount() {
        return activeWindows.size();
    }

    /**
     * 获取指定指纹对应的抑制记录（用于测试断言与状态检查）
     *
     * @param fingerprint 异常指纹
     * @return SuppressRecord 记录
     */
    public SuppressRecord getRecord(String fingerprint) {
        return activeWindows.get(fingerprint);
    }

    /**
     * 重置并清空所有抑制窗口与待执行调度任务（分布式模式下同步释放本地持有窗口对应的 Redis 键，不使用 KEYS 扫描）
     */
    public void reset() {
        activeWindows.forEach((fingerprint, record) -> {
            if (record.getScheduledFuture() != null) {
                record.getScheduledFuture().cancel(false);
            }
            if (distributedWindowStore != null && record.getWindowId() != null) {
                distributedWindowStore.releaseWindow(fingerprint, record.getWindowId());
            }
        });
        activeWindows.clear();
    }

    @Override
    public void destroy() {
        reset();
        if (selfManagedScheduler && taskScheduler instanceof DisposableBean disposable) {
            try {
                disposable.destroy();
            } catch (Exception ex) {
                log.warn("关闭防告警风暴调度器异常: {}", ex.getMessage(), ex);
            }
        }
    }

    /**
     * 解析并插值告警链路详情跳转地址（注解显式配置优先，缺省回退全局配置，自动替换 ${traceId}）
     *
     * @param explicitDetailUrl 显式配置或告警上下文中的跳转地址模板
     * @param defaultDetailUrl  全局默认跳转地址模板
     * @param traceId           链路追踪 ID
     * @return 解析后的完整 URL，无有效配置时返回 null
     */
    public static String resolveDetailUrl(String explicitDetailUrl, String defaultDetailUrl, String traceId) {
        String template = (explicitDetailUrl != null && !explicitDetailUrl.isBlank())
                ? explicitDetailUrl.trim()
                : (defaultDetailUrl != null && !defaultDetailUrl.isBlank() ? defaultDetailUrl.trim() : null);
        if (template == null) {
            return null;
        }
        String effectiveTraceId = (traceId != null && !traceId.isBlank()) ? traceId.trim() : "";
        String resolved = template.replace("${traceId}", effectiveTraceId).trim();
        return resolved.isEmpty() ? null : resolved;
    }

    private void onWindowExpired(String fingerprint) {
        SuppressRecord record = activeWindows.remove(fingerprint);
        if (record == null) {
            return;
        }
        int count = record.getSuppressedCount();
        dispatchSummaryInContext(fingerprint, record, count);
    }

    private void onDistributedWindowExpired(String fingerprint, String windowId) {
        SuppressRecord record = activeWindows.get(fingerprint);
        if (record != null && windowId.equals(record.getWindowId())) {
            activeWindows.remove(fingerprint, record);
        }
        int count = 0;
        if (distributedWindowStore != null) {
            try {
                count = distributedWindowStore.drainWindowCount(fingerprint, windowId);
            } catch (Exception ex) {
                log.warn("拉取分布式防告警风暴窗口计数异常 [fingerprint={}, windowId={}]: {}",
                        fingerprint, windowId, ex.getMessage());
                count = record != null ? record.getSuppressedCount() : 0;
            }
        }
        if (record != null) {
            dispatchSummaryInContext(fingerprint, record, count);
        }
    }

    private void dispatchSummaryInContext(String fingerprint, SuppressRecord record, int count) {
        if (count <= 0) {
            return;
        }
        AsyncContext.ContextSnapshot snapshot = record.getContextSnapshot();
        AsyncContext.ContextSnapshot previous = AsyncContext.capturePrevious();
        try {
            if (snapshot != null) {
                snapshot.apply();
            }
            // 阶段三：周期末汇总通报（在首发完整四维上下文快照下执行，确保 traceId、租户与事件审计一致）
            if (log.isDebugEnabled()) {
                log.debug("Dispatching storm aggregation summary [fingerprint={}, count={}]", fingerprint, count);
            }
            try {
                sendSummaryAlert(record, count);
            } catch (Throwable ex) {
                log.error("告警风暴周期末汇总通报推送失败 [fingerprint={}]: {}",
                        fingerprint, ex.getMessage(), ex);
            }
        } finally {
            previous.restore();
        }
    }

    private void sendEmergencyAlert(AlertContext alert) {
        String channel = resolveAlertChannel(alert.getChannel());
        String content = buildEmergencyContent(alert);

        CardMessage card = CardMessage.of("[紧急告警] " + alert.getTitle(), content)
                .headerColor(CardColor.RED);
        attachDetailAction(card, alert);

        notificationTemplate.send(channel, card);
    }

    private void sendSummaryAlert(SuppressRecord record, int count) {
        AlertContext alert = record.getAlert();
        String channel = resolveAlertChannel(alert.getChannel());
        String content = buildSummaryContent(record, count);

        CardMessage card = CardMessage.of("【告警汇总】" + alert.getTitle(), content)
                .headerColor(CardColor.ORANGE);
        attachDetailAction(card, alert);

        // 异步非阻塞推送汇总卡片，彻底避免网络延迟阻塞调度器工作线程
        notificationTemplate.sendAsync(channel, card).whenComplete((res, ex) -> {
            if (ex != null) {
                log.error("告警风暴周期末汇总通报异步推送异常 [fingerprint={}]: {}",
                        record.getAlert().getFingerprint(), ex.getMessage(), ex);
            }
        });
    }

    private void attachDetailAction(CardMessage card, AlertContext alert) {
        String detailUrl = resolveDetailUrl(alert.getDetailUrl(), alertProperties.getDetailUrl(), alert.getTraceId());
        if (detailUrl != null) {
            card.singleAction(DETAIL_ACTION_TEXT, detailUrl);
        }
    }

    private String resolveAlertChannel(String explicitChannel) {
        if (explicitChannel != null && !explicitChannel.isBlank()) {
            return explicitChannel.trim();
        }
        if (alertProperties.getDefaultChannel() != null && !alertProperties.getDefaultChannel().isBlank()) {
            return alertProperties.getDefaultChannel().trim();
        }
        return null;
    }

    private String buildEmergencyContent(AlertContext alert) {
        StringBuilder sb = new StringBuilder();
        String timeStr = (alert.getOccurrenceTime() != null)
                ? alert.getOccurrenceTime().format(TIME_FORMATTER)
                : "";

        sb.append("**发生时间**: ").append(timeStr).append("\n");
        sb.append("**链路跟踪**: `").append(alert.getTraceId() != null ? alert.getTraceId() : "N/A").append("`\n");
        sb.append("**操作人员**: ").append(alert.getUserId() != null ? alert.getUserId() : "anonymous").append("\n");
        sb.append("**触发方法**: `").append(alert.getMethodSignature()).append("`\n");
        sb.append("**异常类型**: `").append(alert.getExceptionClassName()).append("`\n");
        sb.append("**异常信息**: `").append(alert.getExceptionMessage() != null ? alert.getExceptionMessage() : "").append("`\n");

        if (alert.getDesensitizedArgs() != null && !alert.getDesensitizedArgs().isBlank()) {
            sb.append("\n**方法入参**:\n```json\n")
                    .append(alert.getDesensitizedArgs())
                    .append("\n```\n");
        }

        if (alert.getTopStackFrames() != null && !alert.getTopStackFrames().isBlank()) {
            sb.append("\n**核心调用栈**:\n```text\n")
                    .append(alert.getTopStackFrames())
                    .append("\n```");
        }

        return sb.toString();
    }

    private String buildSummaryContent(SuppressRecord record, int count) {
        AlertContext alert = record.getAlert();
        long windowSeconds = record.getWindowDuration().toSeconds();
        if (windowSeconds <= 0) {
            windowSeconds = Math.max(1, record.getWindowDuration().toMillis() / 1000);
        }

        return String.format(
                "在过去 **%d** 秒内，该异常在相同代码位置累计重复触发了 **%d** 次。\n\n" +
                        "- **异常指纹**: `%s`\n" +
                        "- **首发排查链路**: `%s`\n" +
                        "- **触发方法**: `%s`\n" +
                        "- **异常类型**: `%s`",
                windowSeconds,
                count,
                alert.getFingerprint(),
                alert.getTraceId() != null ? alert.getTraceId() : "N/A",
                alert.getMethodSignature(),
                alert.getExceptionClassName()
        );
    }

    private static TaskScheduler createDefaultManagedScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(2);
        scheduler.setThreadNamePrefix("ateng-notif-alert-");
        scheduler.setDaemon(true);
        scheduler.setWaitForTasksToCompleteOnShutdown(true);
        scheduler.setAwaitTerminationSeconds(10);
        scheduler.setRemoveOnCancelPolicy(true);
        scheduler.initialize();
        return scheduler;
    }

    private static TaskScheduler requireTaskScheduler(TaskScheduler taskScheduler) {
        BusinessAssert.notNull(taskScheduler, "防告警风暴调度器 TaskScheduler 不能为空");
        return taskScheduler;
    }

    /**
     * 内部单指纹窗口抑制状态记录
     */
    @Getter
    public static class SuppressRecord {
        private final AlertContext alert;
        private final Duration windowDuration;
        private final AsyncContext.ContextSnapshot contextSnapshot;
        private final String windowId;
        private final AtomicInteger suppressedCount = new AtomicInteger(0);
        private volatile ScheduledFuture<?> scheduledFuture;

        SuppressRecord(AlertContext alert, Duration windowDuration) {
            this(alert, windowDuration, AsyncContext.capture(), null);
        }

        SuppressRecord(AlertContext alert, Duration windowDuration, AsyncContext.ContextSnapshot contextSnapshot) {
            this(alert, windowDuration, contextSnapshot, null);
        }

        SuppressRecord(AlertContext alert,
                       Duration windowDuration,
                       AsyncContext.ContextSnapshot contextSnapshot,
                       String windowId) {
            this.alert = alert;
            this.windowDuration = windowDuration;
            this.contextSnapshot = contextSnapshot;
            this.windowId = windowId;
        }

        public int incrementSuppressed() {
            return suppressedCount.incrementAndGet();
        }

        public int getSuppressedCount() {
            return suppressedCount.get();
        }

        void setScheduledFuture(ScheduledFuture<?> future) {
            this.scheduledFuture = future;
        }
    }
}
