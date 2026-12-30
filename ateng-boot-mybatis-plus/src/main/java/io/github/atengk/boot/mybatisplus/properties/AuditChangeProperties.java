package io.github.atengk.boot.mybatisplus.properties;

import org.springframework.validation.Errors;

/**
 * 数据变更 Diff 审计拦截器配置属性
 * 提供全局开关、超限防爆行数阈值、异步投递、事件广播与三道脱敏安全防线配置。
 *
 * @author Ateng
 * @since 2026-10-19
 */
public class AuditChangeProperties {

    /**
     * 是否启用数据变更 Diff 审计拦截器（默认 false，按需开启）
     */
    private boolean enabled = false;

    /**
     * 单次更新最大 Diff 计算行数阈值（默认 100 行），超限时自动熔断降级为摘要记录防 OOM
     */
    private int maxDiffRows = 100;

    /**
     * 是否在事务提交后异步调度投递审计记录（默认 true）
     */
    private boolean async = true;

    /**
     * 是否发布 Spring DataChangeEvent 事件（默认 true）
     */
    private boolean publishEvent = true;

    /**
     * 是否对 {@code @FieldSensitive}、{@code @FieldEncrypt} 及高敏凭据字段启用脱敏/加密熔断保护（默认 true）
     */
    private boolean maskSensitive = true;

    /**
     * 单字段快照或 Diff 字符串最大保留长度（默认 1024 字符，超长自动截断防日志与存储膨胀）
     */
    private int maxSnapshotValueLength = 1024;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public int getMaxDiffRows() {
        return maxDiffRows;
    }

    public void setMaxDiffRows(int maxDiffRows) {
        this.maxDiffRows = maxDiffRows;
    }

    public boolean isAsync() {
        return async;
    }

    public void setAsync(boolean async) {
        this.async = async;
    }

    public boolean isPublishEvent() {
        return publishEvent;
    }

    public void setPublishEvent(boolean publishEvent) {
        this.publishEvent = publishEvent;
    }

    public boolean isMaskSensitive() {
        return maskSensitive;
    }

    public void setMaskSensitive(boolean maskSensitive) {
        this.maskSensitive = maskSensitive;
    }

    public int getMaxSnapshotValueLength() {
        return maxSnapshotValueLength;
    }

    public void setMaxSnapshotValueLength(int maxSnapshotValueLength) {
        this.maxSnapshotValueLength = maxSnapshotValueLength;
    }

    /**
     * 执行启动期配置合法性校验
     *
     * @param prefix 嵌套属性路径前缀
     * @param errors Spring 校验错误收集器
     */
    public void validate(String prefix, Errors errors) {
        if (maxDiffRows < 1) {
            errors.rejectValue(prefix + ".maxDiffRows", "min.invalid",
                    "数据变更审计最大 Diff 行数 maxDiffRows 必须大于等于 1，当前值: " + maxDiffRows);
        }
        if (maxSnapshotValueLength < 16) {
            errors.rejectValue(prefix + ".maxSnapshotValueLength", "min.invalid",
                    "数据变更审计单值最大截断长度 maxSnapshotValueLength 必须大于等于 16，当前值: " + maxSnapshotValueLength);
        }
    }
}
