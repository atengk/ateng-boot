package io.github.atengk.boot.job.local.model;

import io.github.atengk.boot.job.local.enums.JobStatus;
import io.github.atengk.boot.job.local.enums.JobTenantMode;
import io.github.atengk.boot.job.local.enums.OverlappingStrategy;
import io.github.atengk.boot.job.local.enums.TriggerType;
import lombok.Getter;
import lombok.Setter;
import lombok.ToString;

import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 任务静态与在线可调元数据定义对象
 * <p>
 * 对外保持所有既有 getter/setter 与 Builder 签名向后兼容，内部区分“未显式赋值”与“显式赋值为默认值（如 false/0）”，
 * 以支持重启阶段部分列持久化合并与全量在线调优保留。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-25
 */
@ToString
public class JobDefinition {

    /**
     * 任务唯一标识名称
     */
    @Getter
    @Setter
    private String jobName;

    /**
     * 触发类型
     */
    @Getter
    @Setter
    private TriggerType triggerType;

    /**
     * Cron 调度表达式
     */
    @Getter
    @Setter
    private String cron;

    /**
     * 固定频率调度间隔
     */
    @Getter
    @Setter
    private Duration fixedRate;

    /**
     * 固定延迟调度间隔
     */
    @Getter
    @Setter
    private Duration fixedDelay;

    /**
     * 初始延迟启动时长
     */
    @Getter
    @Setter
    private Duration initialDelay;

    /**
     * 并发重叠防卫策略（内部可空以区分未显式赋值，getter 缺省返回 DISCARD）
     */
    private OverlappingStrategy strategy;

    /**
     * 单次任务硬超时时长
     */
    @Getter
    @Setter
    private Duration timeout;

    /**
     * 单次任务软性慢任务预警阈值（达到时发布 JobSlowEvent，不中断执行）
     */
    @Getter
    @Setter
    private Duration slowThreshold;

    /**
     * 失败重试次数（内部可空以区分未显式赋值，getter 缺省返回 0）
     */
    private Integer maxRetries;

    /**
     * 重试退避间隔
     */
    @Getter
    @Setter
    private Duration retryInterval;

    /**
     * 可选任务级重试退避乘子（null 表示沿用全局 ateng.boot.job.local.retry.multiplier）
     */
    @Getter
    @Setter
    private Double retryMultiplier;

    /**
     * 可选任务级最大重试退避上限（null 表示沿用全局 ateng.boot.job.local.retry.max-delay）
     */
    @Getter
    @Setter
    private Duration maxRetryDelay;

    /**
     * 可选任务级重试 Equal Jitter 抖动开关（null 表示沿用全局 ateng.boot.job.local.retry.jitter）
     */
    @Getter
    @Setter
    private Boolean retryJitter;

    /**
     * 可选任务级致命异常短路重试开关（null 表示沿用全局 ateng.boot.job.local.retry.skip-fatal-exceptions）
     */
    @Getter
    @Setter
    private Boolean retrySkipFatalExceptions;

    /**
     * 是否开启集群互斥锁（内部可空以区分未显式赋值，getter 缺省返回 false）
     */
    private Boolean clusterLock;

    /**
     * 集群互斥锁租约时长
     */
    @Getter
    @Setter
    private Duration clusterLockLeaseTime;

    /**
     * 集群互斥锁最小持有时长（防时钟漂移重复执行）
     */
    @Getter
    @Setter
    private Duration clusterLockMinHoldTime;

    /**
     * 任务业务描述
     */
    @Getter
    @Setter
    private String description;

    /**
     * 静态启用状态（内部可空以区分未显式赋值，getter 缺省按 status 推导或返回 true）
     */
    private Boolean enabled;

    /**
     * 超时熔断降级补偿方法名
     */
    @Getter
    @Setter
    private String fallbackMethod;

    /**
     * SaaS 多租户并发遍历度（<=0 归一化为 1，内部可空以区分未显式赋值）
     */
    private Integer tenantConcurrency;

    /**
     * SaaS 多租户调度模态（内部可空以区分未显式赋值，getter 缺省返回 IGNORE）
     */
    private JobTenantMode tenantMode;

    /**
     * 运行时生命周期状态（内部可空以区分未显式赋值，getter 缺省按 enabled 推导或返回 RUNNING）
     */
    private JobStatus status;

    /**
     * 任务显式调度时区标识（如 Asia/Shanghai，内部可空表示沿用全局或系统默认时区）
     */
    @Getter
    @Setter
    private String zone;

    /**
     * 集群互斥锁看门狗自动续期开关（内部可空以区分未显式赋值，getter 缺省返回 true）
     */
    private Boolean clusterLockAutoRenew;

    /**
     * 静态配置的默认入参字典（内部可空以区分未显式赋值，执行时与运行期传入参数浅合并）
     */
    private Map<String, Object> defaultParams;

    public JobDefinition() {
    }

    public OverlappingStrategy getStrategy() {
        return strategy != null ? strategy : OverlappingStrategy.DISCARD;
    }

    public void setStrategy(OverlappingStrategy strategy) {
        this.strategy = strategy;
    }

    public boolean hasExplicitStrategy() {
        return strategy != null;
    }

    public int getMaxRetries() {
        return maxRetries != null ? maxRetries : 0;
    }

    public void setMaxRetries(int maxRetries) {
        this.maxRetries = maxRetries;
    }

    public boolean hasExplicitMaxRetries() {
        return maxRetries != null;
    }

    public boolean isClusterLock() {
        return Boolean.TRUE.equals(clusterLock);
    }

    public void setClusterLock(boolean clusterLock) {
        this.clusterLock = clusterLock;
    }

    public boolean hasExplicitClusterLock() {
        return clusterLock != null;
    }

    public boolean isEnabled() {
        if (enabled != null) {
            return enabled;
        }
        return status == null || status == JobStatus.RUNNING;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean hasExplicitEnabled() {
        return enabled != null;
    }

    public int getTenantConcurrency() {
        return tenantConcurrency != null ? tenantConcurrency : 1;
    }

    public void setTenantConcurrency(int tenantConcurrency) {
        this.tenantConcurrency = tenantConcurrency;
    }

    public boolean hasExplicitTenantConcurrency() {
        return tenantConcurrency != null;
    }

    public JobTenantMode getTenantMode() {
        return tenantMode != null ? tenantMode : JobTenantMode.IGNORE;
    }

    public void setTenantMode(JobTenantMode tenantMode) {
        this.tenantMode = tenantMode;
    }

    public boolean hasExplicitTenantMode() {
        return tenantMode != null;
    }

    public JobStatus getStatus() {
        if (status != null) {
            return status;
        }
        return Boolean.FALSE.equals(enabled) ? JobStatus.PAUSED : JobStatus.RUNNING;
    }

    public void setStatus(JobStatus status) {
        this.status = status;
    }

    public boolean hasExplicitStatus() {
        return status != null;
    }

    public boolean hasExplicitZone() {
        return zone != null && !zone.isBlank();
    }

    public Boolean getClusterLockAutoRenew() {
        return clusterLockAutoRenew;
    }

    public boolean isClusterLockAutoRenew() {
        return clusterLockAutoRenew == null || clusterLockAutoRenew;
    }

    public void setClusterLockAutoRenew(Boolean clusterLockAutoRenew) {
        this.clusterLockAutoRenew = clusterLockAutoRenew;
    }

    public boolean hasExplicitClusterLockAutoRenew() {
        return clusterLockAutoRenew != null;
    }

    public Map<String, Object> getDefaultParams() {
        return defaultParams != null ? defaultParams : Collections.emptyMap();
    }

    public void setDefaultParams(Map<String, Object> defaultParams) {
        if (defaultParams == null) {
            this.defaultParams = null;
        } else {
            this.defaultParams = Collections.unmodifiableMap(new LinkedHashMap<>(defaultParams));
        }
    }

    public boolean hasExplicitDefaultParams() {
        return defaultParams != null;
    }

    /**
     * 创建当前任务定义的独立浅拷贝（保留所有显式赋值状态）
     *
     * @return 拷贝后的 JobDefinition
     */
    public JobDefinition copy() {
        JobDefinition copy = new JobDefinition();
        copy.jobName = this.jobName;
        copy.triggerType = this.triggerType;
        copy.cron = this.cron;
        copy.fixedRate = this.fixedRate;
        copy.fixedDelay = this.fixedDelay;
        copy.initialDelay = this.initialDelay;
        copy.strategy = this.strategy;
        copy.timeout = this.timeout;
        copy.slowThreshold = this.slowThreshold;
        copy.maxRetries = this.maxRetries;
        copy.retryInterval = this.retryInterval;
        copy.retryMultiplier = this.retryMultiplier;
        copy.maxRetryDelay = this.maxRetryDelay;
        copy.retryJitter = this.retryJitter;
        copy.retrySkipFatalExceptions = this.retrySkipFatalExceptions;
        copy.clusterLock = this.clusterLock;
        copy.clusterLockLeaseTime = this.clusterLockLeaseTime;
        copy.clusterLockMinHoldTime = this.clusterLockMinHoldTime;
        copy.description = this.description;
        copy.enabled = this.enabled;
        copy.fallbackMethod = this.fallbackMethod;
        copy.tenantConcurrency = this.tenantConcurrency;
        copy.tenantMode = this.tenantMode;
        copy.status = this.status;
        copy.zone = this.zone;
        copy.clusterLockAutoRenew = this.clusterLockAutoRenew;
        copy.defaultParams = this.defaultParams != null
                ? Collections.unmodifiableMap(new LinkedHashMap<>(this.defaultParams))
                : null;
        return copy;
    }

    public static JobDefinitionBuilder builder() {
        return new JobDefinitionBuilder();
    }

    /**
     * 兼容 Lombok {@code @Builder} 契约的流式构建器
     */
    public static class JobDefinitionBuilder {

        private final JobDefinition instance = new JobDefinition();

        public JobDefinitionBuilder jobName(String jobName) {
            instance.setJobName(jobName);
            return this;
        }

        public JobDefinitionBuilder triggerType(TriggerType triggerType) {
            instance.setTriggerType(triggerType);
            return this;
        }

        public JobDefinitionBuilder cron(String cron) {
            instance.setCron(cron);
            return this;
        }

        public JobDefinitionBuilder fixedRate(Duration fixedRate) {
            instance.setFixedRate(fixedRate);
            return this;
        }

        public JobDefinitionBuilder fixedDelay(Duration fixedDelay) {
            instance.setFixedDelay(fixedDelay);
            return this;
        }

        public JobDefinitionBuilder initialDelay(Duration initialDelay) {
            instance.setInitialDelay(initialDelay);
            return this;
        }

        public JobDefinitionBuilder strategy(OverlappingStrategy strategy) {
            instance.setStrategy(strategy);
            return this;
        }

        public JobDefinitionBuilder timeout(Duration timeout) {
            instance.setTimeout(timeout);
            return this;
        }

        public JobDefinitionBuilder slowThreshold(Duration slowThreshold) {
            instance.setSlowThreshold(slowThreshold);
            return this;
        }

        public JobDefinitionBuilder maxRetries(int maxRetries) {
            instance.setMaxRetries(maxRetries);
            return this;
        }

        public JobDefinitionBuilder retryInterval(Duration retryInterval) {
            instance.setRetryInterval(retryInterval);
            return this;
        }

        public JobDefinitionBuilder retryMultiplier(Double retryMultiplier) {
            instance.setRetryMultiplier(retryMultiplier);
            return this;
        }

        public JobDefinitionBuilder maxRetryDelay(Duration maxRetryDelay) {
            instance.setMaxRetryDelay(maxRetryDelay);
            return this;
        }

        public JobDefinitionBuilder retryJitter(Boolean retryJitter) {
            instance.setRetryJitter(retryJitter);
            return this;
        }

        public JobDefinitionBuilder retrySkipFatalExceptions(Boolean retrySkipFatalExceptions) {
            instance.setRetrySkipFatalExceptions(retrySkipFatalExceptions);
            return this;
        }

        public JobDefinitionBuilder clusterLock(boolean clusterLock) {
            instance.setClusterLock(clusterLock);
            return this;
        }

        public JobDefinitionBuilder clusterLockLeaseTime(Duration clusterLockLeaseTime) {
            instance.setClusterLockLeaseTime(clusterLockLeaseTime);
            return this;
        }

        public JobDefinitionBuilder clusterLockMinHoldTime(Duration clusterLockMinHoldTime) {
            instance.setClusterLockMinHoldTime(clusterLockMinHoldTime);
            return this;
        }

        public JobDefinitionBuilder description(String description) {
            instance.setDescription(description);
            return this;
        }

        public JobDefinitionBuilder enabled(boolean enabled) {
            instance.setEnabled(enabled);
            return this;
        }

        public JobDefinitionBuilder fallbackMethod(String fallbackMethod) {
            instance.setFallbackMethod(fallbackMethod);
            return this;
        }

        public JobDefinitionBuilder tenantConcurrency(int tenantConcurrency) {
            instance.setTenantConcurrency(tenantConcurrency);
            return this;
        }

        public JobDefinitionBuilder tenantMode(JobTenantMode tenantMode) {
            instance.setTenantMode(tenantMode);
            return this;
        }

        public JobDefinitionBuilder status(JobStatus status) {
            instance.setStatus(status);
            return this;
        }

        public JobDefinitionBuilder zone(String zone) {
            instance.setZone(zone);
            return this;
        }

        public JobDefinitionBuilder clusterLockAutoRenew(Boolean clusterLockAutoRenew) {
            instance.setClusterLockAutoRenew(clusterLockAutoRenew);
            return this;
        }

        public JobDefinitionBuilder defaultParams(Map<String, Object> defaultParams) {
            instance.setDefaultParams(defaultParams);
            return this;
        }

        public JobDefinition build() {
            return instance.copy();
        }
    }
}
