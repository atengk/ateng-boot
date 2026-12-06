package io.github.atengk.boot.job.xxl.metrics;

import io.github.atengk.boot.job.xxl.properties.XxlJobProperties;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * XXL-Job 调度任务 Micrometer 核心监控度量绑定器
 *
 * <p>遵循云原生 Observability 规范，统一收集并发布任务执行度量指标：
 * <ul>
 *     <li><b>指标名称</b>：{@code ateng.job.xxl.execution}；</li>
 *     <li><b>核心维度 (Tags)</b>：{@code handler}、{@code status}（默认省略高基数 {@code tenant} 标签，可通过 {@code metrics-include-tenant-tag} 按需开启）；</li>
 *     <li><b>有界溢出防爆</b>：通过受 {@link ReentrantLock} 保护的 {@code metricsMaxCacheSize}（默认 {@code 1024}）封顶缓存，超限键统一归入 {@code _overflow_} 保护桶；</li>
 *     <li><b>度量数据</b>：任务执行总吞吐量 (Throughput Count)、失败计数 (Failures)、耗时百分位数分布 (P50/P95/P99 Latency)。</li>
 * </ul></p>
 *
 * @author Ateng
 * @since 2026-10-31
 */
public class XxlJobMetricsBinder implements MeterBinder {

    public static final String METRIC_NAME = "ateng.job.xxl.execution";
    public static final String METRIC_DESCRIPTION = "XXL-Job 任务执行吞吐量与耗时百分位度量";

    public static final String TAG_HANDLER = "handler";
    public static final String TAG_STATUS = "status";
    public static final String TAG_TENANT = "tenant";

    public static final String STATUS_SUCCESS = "SUCCESS";
    public static final String STATUS_FAILURE = "FAILURE";
    public static final String OVERFLOW_TAG_VALUE = "_overflow_";
    public static final int DEFAULT_MAX_CACHE_SIZE = 1024;

    private volatile MeterRegistry registry;
    private final boolean includeTenantTag;
    private final int maxCacheSize;
    private final ConcurrentMap<String, Timer> timerCache = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, Timer> overflowTimers = new ConcurrentHashMap<>();
    private final ReentrantLock cacheLock = new ReentrantLock();

    public XxlJobMetricsBinder() {
        this(false, DEFAULT_MAX_CACHE_SIZE);
    }

    public XxlJobMetricsBinder(XxlJobProperties properties) {
        this(
                properties != null && properties.isMetricsIncludeTenantTag(),
                (properties != null && properties.getMetricsMaxCacheSize() > 0)
                        ? properties.getMetricsMaxCacheSize()
                        : DEFAULT_MAX_CACHE_SIZE
        );
    }

    public XxlJobMetricsBinder(boolean includeTenantTag, int maxCacheSize) {
        this.includeTenantTag = includeTenantTag;
        this.maxCacheSize = maxCacheSize > 0 ? maxCacheSize : DEFAULT_MAX_CACHE_SIZE;
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        this.registry = registry;
    }

    /**
     * 记录一次调度任务的执行度量
     *
     * @param jobHandler 任务 Handler 名称
     * @param status     执行状态 (SUCCESS / FAILURE)
     * @param tenantId   租户标识 (仅当开启 metricsIncludeTenantTag 时纳入标签，可为 null)
     * @param duration   执行耗时
     */
    public void recordExecution(String jobHandler, String status, String tenantId, Duration duration) {
        MeterRegistry currentRegistry = this.registry;
        if (currentRegistry == null || duration == null) {
            return;
        }

        String safeHandler = StringUtils.hasText(jobHandler) ? jobHandler : "unknownHandler";
        String safeStatus = StringUtils.hasText(status) ? status : STATUS_SUCCESS;
        String safeTenant = includeTenantTag
                ? (StringUtils.hasText(tenantId) ? tenantId : "default")
                : null;

        String key = includeTenantTag
                ? (safeHandler + "#" + safeStatus + "#" + safeTenant)
                : (safeHandler + "#" + safeStatus);

        Timer timer = timerCache.get(key);
        if (timer == null) {
            timer = resolveOrCreateTimer(currentRegistry, key, safeHandler, safeStatus, safeTenant);
        }
        timer.record(duration);
    }

    private Timer resolveOrCreateTimer(
            MeterRegistry currentRegistry, String key, String handler, String status, String tenant) {
        cacheLock.lock();
        try {
            Timer existing = timerCache.get(key);
            if (existing != null) {
                return existing;
            }
            if (timerCache.size() < maxCacheSize) {
                Timer created = buildTimer(currentRegistry, handler, status, tenant);
                timerCache.put(key, created);
                return created;
            }
            String overflowStatus = (STATUS_SUCCESS.equals(status) || STATUS_FAILURE.equals(status))
                    ? status
                    : OVERFLOW_TAG_VALUE;
            return overflowTimers.computeIfAbsent(overflowStatus, s ->
                    buildTimer(currentRegistry, OVERFLOW_TAG_VALUE, s, includeTenantTag ? OVERFLOW_TAG_VALUE : null));
        } finally {
            if (cacheLock.isHeldByCurrentThread()) {
                cacheLock.unlock();
            }
        }
    }

    private Timer buildTimer(MeterRegistry currentRegistry, String handler, String status, String tenant) {
        Tags tags = includeTenantTag
                ? Tags.of(TAG_HANDLER, handler, TAG_STATUS, status, TAG_TENANT, tenant)
                : Tags.of(TAG_HANDLER, handler, TAG_STATUS, status);
        return Timer.builder(METRIC_NAME)
                .description(METRIC_DESCRIPTION)
                .tags(tags)
                .publishPercentiles(0.5, 0.95, 0.99)
                .register(currentRegistry);
    }

    /**
     * 获取当前已缓存的独立维度 Timer 数量（不含 _overflow_ 保护桶）
     *
     * @return 当前缓存条目数
     */
    public int getCachedTimerCount() {
        return timerCache.size();
    }

    /**
     * 获取配置的 Timer 缓存上限
     *
     * @return 最大缓存条目数
     */
    public int getMaxCacheSize() {
        return maxCacheSize;
    }

    /**
     * 获取当前绑定的 MeterRegistry
     *
     * @return 注册中心实例
     */
    public MeterRegistry getRegistry() {
        return registry;
    }
}
