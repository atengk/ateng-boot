package io.github.atengk.boot.job.local.model;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.core.util.ValidatorUtil;
import io.github.atengk.boot.job.local.enums.TriggerType;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.ToString;
import org.slf4j.helpers.MessageFormatter;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * 任务运行时执行上下文
 * <p>
 * 在任务方法执行时作为参数传入，承载本次调度的元数据、参数、MDC 追踪号与有界实时日志收集，
 * 并提供 {@link #bind(Class)} 强类型 DTO 编程式绑定与 JSR-303 Fail-Fast 防卫。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-25
 */
@Getter
@Builder
@ToString
public class JobContext {

    /**
     * 单次任务执行默认允许收集的最大日志行数（防单次执行堆内存 OOM）
     */
    public static final int DEFAULT_MAX_LOG_LINES = 500;

    /**
     * 日志行数触达上限时的截断提示标记
     */
    public static final String LOG_TRUNCATED_MARKER = "[LOG_TRUNCATED]";

    /**
     * 单条日志默认允许保留的最大字符数（防超长异常或大载荷单行打爆堆内存）
     */
    public static final int DEFAULT_MAX_LOG_LINE_LENGTH = 2000;

    /**
     * 单条日志超出长度上限时追加的截断标记后缀
     */
    public static final String LINE_TRUNCATED_SUFFIX = "... [LINE_TRUNCATED]";

    /**
     * 任务名称
     */
    private final String jobName;

    /**
     * 本次调度的触发类型
     */
    private final TriggerType triggerType;

    /**
     * 当前调度的租户标识（若未启用租户隔离或处于 IGNORE 模态则为 null）
     */
    private final String tenantId;

    /**
     * 本次任务触发时间戳
     */
    private final Instant fireTime;

    /**
     * 外部手动触发传入的业务参数（不可变）
     */
    @Builder.Default
    private final Map<String, Object> params = Collections.emptyMap();

    /**
     * 本次执行绑定的链路追踪号
     */
    private final String traceId;

    /**
     * 单次任务允许收集的最大日志行数（默认 500 行）
     */
    @Builder.Default
    private final int maxLogLines = DEFAULT_MAX_LOG_LINES;

    /**
     * 单条日志允许保留的最大字符长度（默认 2000 字符，<= 0 表示不限制）
     */
    @Builder.Default
    private final int maxLogLineLength = DEFAULT_MAX_LOG_LINE_LENGTH;

    /**
     * 本次调度的实时执行日志收集缓冲
     */
    @Getter(AccessLevel.NONE)
    @Builder.Default
    private List<String> logs = new ArrayList<>();

    @Getter(AccessLevel.NONE)
    @ToString.Exclude
    private final ReentrantLock logLock = new ReentrantLock();

    @Getter(AccessLevel.NONE)
    @ToString.Exclude
    private transient boolean logTruncated;

    @Getter(AccessLevel.NONE)
    @ToString.Exclude
    private final AtomicBoolean localCancelled = new AtomicBoolean(false);

    @Getter(AccessLevel.NONE)
    @ToString.Exclude
    private final AtomicReference<String> localCancelReason = new AtomicReference<>();

    @Getter(AccessLevel.NONE)
    @ToString.Exclude
    private transient volatile BooleanSupplier cancelChecker;

    @Getter(AccessLevel.NONE)
    @ToString.Exclude
    private transient volatile Supplier<String> cancelReasonSupplier;

    @Getter(AccessLevel.NONE)
    @ToString.Exclude
    private final AtomicInteger attemptCounter = new AtomicInteger(1);

    @Getter(AccessLevel.NONE)
    @ToString.Exclude
    private transient JobContext logDelegate;

    /**
     * 自定义 Builder 扩展，确保外部传入不可变或 null 日志列表时仍具备防御性可变拷贝
     */
    public static class JobContextBuilder {

        public JobContextBuilder logs(List<String> logs) {
            this.logs$value = logs == null ? new ArrayList<>() : new ArrayList<>(logs);
            this.logs$set = true;
            return this;
        }
    }

    /**
     * 判断当前任务执行是否已收到协作式取消信号（含人工主动中断、优雅停机排空、硬超时或集群锁续期失败）
     * <p>
     * 建议长循环或大批量处理任务在每轮迭代前主动轮询本方法，及时完成资源收尾并提前退出。
     * </p>
     *
     * @return true 表示任务已被请求取消
     */
    public boolean isCancelled() {
        if (localCancelled.get()) {
            return true;
        }
        BooleanSupplier checker = this.cancelChecker;
        return checker != null && checker.getAsBoolean();
    }

    /**
     * 获取当前协作式取消的原因说明（未取消时返回 null）
     *
     * @return 取消原因（如 {@code MANUAL_INTERRUPT}、{@code SHUTDOWN}、{@code TIMEOUT}、{@code LOCK_RENEW_FAILED}、{@code OVERLAPPING_INTERRUPT}）
     */
    public String getCancelReason() {
        String localReason = localCancelReason.get();
        if (localReason != null) {
            return localReason;
        }
        Supplier<String> supplier = this.cancelReasonSupplier;
        return supplier != null ? supplier.get() : null;
    }

    /**
     * 获取当前执行的尝试序号（从 {@code 1} 开始计数：首次执行为 1，第 1 次退避重试为 2，以此类推）
     *
     * @return 当前尝试序号（恒 >= 1）
     */
    public int getAttempt() {
        return Math.max(1, attemptCounter.get());
    }

    /**
     * 标记当前上下文进入协作取消状态（供调度引擎内部与测试调用）
     *
     * @param reason 取消原因标识
     */
    public void markCancelled(String reason) {
        if (reason != null && !reason.isBlank()) {
            localCancelReason.compareAndSet(null, reason.trim());
        }
        localCancelled.set(true);
    }

    /**
     * 绑定外部共享的协作取消探测句柄（供调度引擎在父/子上下文间共享同一取消信号）
     *
     * @param cancelChecker        取消状态探测器
     * @param cancelReasonSupplier 取消原因提供器
     */
    public void bindCancellation(BooleanSupplier cancelChecker, Supplier<String> cancelReasonSupplier) {
        this.cancelChecker = cancelChecker;
        this.cancelReasonSupplier = cancelReasonSupplier;
    }

    /**
     * 更新当前执行的尝试序号（供调度引擎重试循环递增维护）
     *
     * @param attempt 当前尝试序号（最小钳位为 1）
     */
    public void updateAttempt(int attempt) {
        attemptCounter.set(Math.max(1, attempt));
    }

    /**
     * 为单次尝试派生隔离的执行上下文视图（共享父上下文的有界日志缓冲，但独立永久绑定本次尝试的超时/取消信号与尝试序号）
     * <p>
     * 即使某次尝试超时后主线程迅速返回或进入下一次重试，已超时尝试的 Worker 线程在异步收尾期间仍能确定性观察到
     * {@code isCancelled() == true} 与 {@code getCancelReason() == "TIMEOUT"}，彻底消除跨线程竞态与重试串扰。
     * </p>
     *
     * @param attempt              当前 1-based 尝试序号
     * @param cancelChecker        本次尝试专属取消探测器
     * @param cancelReasonSupplier 本次尝试专属取消原因提供器
     * @return 尝试级上下文视图
     */
    public JobContext forkForAttempt(int attempt,
                                     BooleanSupplier cancelChecker,
                                     Supplier<String> cancelReasonSupplier) {
        JobContext forked = JobContext.builder()
                .jobName(this.jobName)
                .triggerType(this.triggerType)
                .tenantId(this.tenantId)
                .fireTime(this.fireTime)
                .params(this.params)
                .traceId(this.traceId)
                .maxLogLines(this.maxLogLines)
                .maxLogLineLength(this.maxLogLineLength)
                .build();
        forked.logDelegate = this.logDelegate != null ? this.logDelegate : this;
        forked.updateAttempt(attempt);
        forked.bindCancellation(cancelChecker, cancelReasonSupplier);
        return forked;
    }

    /**
     * 获取本次执行已收集的实时日志只读快照（防御外部绕过有界上限直接修改内部缓冲）
     *
     * @return 不可变日志列表快照
     */
    public List<String> getLogs() {
        if (logDelegate != null) {
            return logDelegate.getLogs();
        }
        logLock.lock();
        try {
            if (logs == null) {
                return Collections.emptyList();
            }
            return Collections.unmodifiableList(new ArrayList<>(logs));
        } finally {
            if (logLock.isHeldByCurrentThread()) {
                logLock.unlock();
            }
        }
    }

    /**
     * 记录本次执行的临时业务日志（受 {@link #maxLogLines} 与 {@link #maxLogLineLength} 有界保护防 OOM）
     *
     * @param message 日志内容
     */
    public void log(String message) {
        if (message == null) {
            return;
        }
        if (logDelegate != null) {
            logDelegate.log(message);
            return;
        }
        String sanitized = truncateLineIfNeeded(message);
        int limit = maxLogLines > 0 ? maxLogLines : DEFAULT_MAX_LOG_LINES;
        logLock.lock();
        try {
            if (logs == null) {
                logs = new ArrayList<>();
            }
            if (logs.size() < limit) {
                try {
                    logs.add("[" + Instant.now() + "] " + sanitized);
                } catch (UnsupportedOperationException ex) {
                    // 防御反射或外部构造传入不可变 List 的极端情况
                    logs = new ArrayList<>(logs);
                    logs.add("[" + Instant.now() + "] " + sanitized);
                }
            } else if (!logTruncated) {
                logTruncated = true;
                String markerLine = "[" + Instant.now() + "] " + LOG_TRUNCATED_MARKER
                        + " Max log lines per execution (" + limit + ") reached, subsequent logs are omitted";
                try {
                    logs.add(markerLine);
                } catch (UnsupportedOperationException ex) {
                    logs = new ArrayList<>(logs);
                    logs.add(markerLine);
                }
            }
        } finally {
            if (logLock.isHeldByCurrentThread()) {
                logLock.unlock();
            }
        }
    }

    /**
     * 使用 SLF4J {@code {}} 占位符模板记录本次执行的业务日志
     *
     * @param format 含 {@code {}} 占位符的日志模板
     * @param args   模板参数数组
     */
    public void log(String format, Object... args) {
        if (format == null) {
            return;
        }
        if (args == null || args.length == 0) {
            log(format);
            return;
        }
        String formatted = MessageFormatter.arrayFormat(format, args).getMessage();
        log(formatted);
    }

    private String truncateLineIfNeeded(String message) {
        if (maxLogLineLength > 0 && message.length() > maxLogLineLength) {
            return message.substring(0, maxLogLineLength) + LINE_TRUNCATED_SUFFIX;
        }
        return message;
    }

    /**
     * 将当前任务上下文中的参数绑定反序列化为指定强类型 DTO，并执行 JSR-303 Fail-Fast 校验
     *
     * @param <T>         目标 DTO 类型
     * @param targetClass 目标 DTO 类
     * @return 经过强类型转换与 JSR-303 校验合规的 DTO 实例
     * @throws BusinessException 当反序列化失败或字段校验违规时抛出
     */
    public <T> T bind(Class<T> targetClass) {
        if (targetClass == null) {
            throw new IllegalArgumentException("targetClass must not be null");
        }
        T instance = null;
        if (params == null || params.isEmpty()) {
            try {
                instance = JsonUtil.convertValue(Collections.emptyMap(), targetClass);
            } catch (Exception e) {
                try {
                    instance = targetClass.getDeclaredConstructor().newInstance();
                } catch (Exception ex) {
                    throw new BusinessException(CommonResultCode.BAD_REQUEST, "无法实例化目标参数类型: " + targetClass.getName(), ex);
                }
            }
        } else {
            // 1. 若 params 中某个属性值直接就是目标强类型 DTO 实例，直接复用（跳过 Object/Map/CharSequence/基本包装类避免误命中任意参数值）
            if (!isBroadRawBindType(targetClass)) {
                for (Object val : params.values()) {
                    if (val != null && targetClass.isInstance(val)) {
                        instance = targetClass.cast(val);
                        break;
                    }
                }
            }
            // 2. 若 params 只有一个键值对且值为 JSON 格式字符串，尝试按 JSON 字符串反序列化
            if (instance == null && params.size() == 1) {
                Object singleVal = params.values().iterator().next();
                if (singleVal instanceof String strVal && (strVal.trim().startsWith("{") || strVal.trim().startsWith("["))) {
                    try {
                        instance = JsonUtil.parseObject(strVal, targetClass);
                    } catch (Exception ignored) {
                        // 忽略并继续走标准 convertValue
                    }
                }
            }
            // 3. 标准 Map 转换
            if (instance == null) {
                try {
                    instance = JsonUtil.convertValue(params, targetClass);
                } catch (Exception e) {
                    throw new BusinessException(CommonResultCode.BAD_REQUEST, "任务入参反序列化为 [" + targetClass.getSimpleName() + "] 失败: " + e.getMessage(), e);
                }
            }
        }

        if (instance == null) {
            try {
                instance = targetClass.getDeclaredConstructor().newInstance();
            } catch (Exception ex) {
                throw new BusinessException(CommonResultCode.BAD_REQUEST, "无法解析或实例化入参对象: " + targetClass.getSimpleName(), ex);
            }
        }

        // 4. JSR-303 Fail-Fast 校验
        ValidatorUtil.validate(instance);
        return instance;
    }

    private static boolean isBroadRawBindType(Class<?> targetClass) {
        return targetClass == Object.class
                || targetClass.isPrimitive()
                || CharSequence.class.isAssignableFrom(targetClass)
                || Number.class.isAssignableFrom(targetClass)
                || targetClass == Boolean.class
                || Map.class.isAssignableFrom(targetClass)
                || Iterable.class.isAssignableFrom(targetClass);
    }
}
