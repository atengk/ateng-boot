package io.github.atengk.boot.sms.properties;

import lombok.Data;

import java.io.Serializable;

/**
 * 短信出站安全防御与成本熔断配置属性
 *
 * @author Ateng
 * @since 2026-11-02
 */
@Data
public class SmsGuardProperties implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 单日全系统发信总配额熔断阈值（0 表示不设硬上限），默认 0
     */
    private long dailyMaxQuota = 0L;

    /**
     * 是否开启按租户/作用域隔离的短信日预算熔断统计（开启后按租户或渠道独立累计，默认 false 保持全系统统一统计）
     */
    private boolean dailyBudgetTenantIsolationEnabled = false;

    /**
     * 是否启用出站黑名单静默前置拦截，默认 true
     */
    private boolean blacklistEnabled = true;

    /**
     * 初始出站拦截手机号黑名单集合
     */
    private java.util.List<String> blacklist = new java.util.ArrayList<>();

    /**
     * 是否启用渠道健康度短时熔断保护，默认 true
     */
    private boolean circuitBreakerEnabled = true;

    /**
     * 渠道连续调用失败触发短时熔断的次数阈值，默认 5 次
     */
    private int circuitBreakerFailureThreshold = 5;

    /**
     * 渠道熔断后的冷却开路时长（到期后进入半开探测自愈态），默认 60 秒
     */
    private java.time.Duration circuitBreakerOpenDuration = java.time.Duration.ofSeconds(60);

    /**
     * 是否启用出站发信幂等防重拦截，默认 false
     */
    private boolean idempotentEnabled = false;

    /**
     * 出站发信幂等防重窗口期，默认 3 分钟
     */
    private java.time.Duration idempotentWindow = java.time.Duration.ofMinutes(3);

    /**
     * 是否启用营销短信夜间免打扰时段拦截，默认 false
     */
    private boolean quietHoursEnabled = false;

    /**
     * 夜间免打扰开始时间（HH:mm 格式），默认 22:00
     */
    private String quietHoursStart = "22:00";

    /**
     * 夜间免打扰结束时间（HH:mm 格式），默认 08:00
     */
    private String quietHoursEnd = "08:00";

    /**
     * 收到用户上行退订指令（TD/退订/T）时是否自动加入出站黑名单，默认 true
     */
    private boolean autoBlacklistOnUnsubscribe = true;

    /**
     * 纯内存防护容器（限流、验证码仓储、幂等锁）最大条目上限（防恶意探测引发 OOM），默认 50000
     */
    private int inMemoryMaxEntries = 50_000;

    /**
     * 批量短信并发分片聚合超时上限，默认 30 秒
     */
    private java.time.Duration batchTimeout = java.time.Duration.ofSeconds(30);

    /**
     * 是否对非验证码业务通知短信启用单号滑动窗口频控（使用独立 notify: 命名空间与验证码隔离），默认 false 保持向后兼容
     */
    private boolean notifyRateLimitEnabled = false;

    /**
     * 日志输出及 SmsSendAuditEvent 审计快照中是否对正文 content 与敏感参数执行掩码遮罩，默认 true
     */
    private boolean logDesensitizeContent = true;

    /**
     * 触发参数值脱敏遮罩的敏感键名关键词集合
     */
    private java.util.List<String> sensitiveParamKeys = new java.util.ArrayList<>(
            java.util.List.of("code", "captcha", "pwd", "password", "pin", "token", "secret")
    );
}
