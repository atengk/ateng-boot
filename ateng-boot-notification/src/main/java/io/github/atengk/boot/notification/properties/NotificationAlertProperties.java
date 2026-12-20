package io.github.atengk.boot.notification.properties;

import lombok.Data;

import java.time.Duration;

/**
 * 协同通知异常告警与防风暴抑制配置属性
 *
 * @author Ateng
 * @since 2026-10-23
 */
@Data
public class NotificationAlertProperties {

    /**
     * 是否开启声明式 @NotifyAlert 异常告警切面拦截，默认开启
     */
    private boolean enabled = true;

    /**
     * 告警推送的缺省渠道标识（未指定时回退至全局 default-channel）
     */
    private String defaultChannel;

    /**
     * 是否启用基于 Redis 的分布式多节点防告警风暴窗口协同（需引入 spring-boot-starter-data-redis 且存在 StringRedisTemplate Bean），默认关闭（多 Pod 生产集群强烈建议开启）
     */
    private boolean distributed = false;

    /**
     * 分布式 Redis 防告警风暴键统一前缀，默认 ateng:notification:alert:storm:
     */
    private String redisKeyPrefix = "ateng:notification:alert:storm:";

    /**
     * 分布式防风暴遇 Redis 异常时的容灾策略：true 为 fail-open（记录警告日志并平滑降级至单机内存窗口抑制），false 为快速失败；默认 true
     */
    private boolean failOpenOnRedisError = true;

    /**
     * 防告警风暴抑制聚合时间窗口，默认 60 秒
     */
    private Duration suppressWindow = Duration.ofSeconds(60);

    /**
     * 是否在告警卡片中包含经过脱敏的方法调用入参，默认开启
     */
    private boolean includeArgs = true;

    /**
     * 全局默认告警链路详情跳转地址模板（可选，支持 ${traceId} 变量插值，如 https://trace.example.com/trace/${traceId}）
     */
    private String detailUrl;

    /**
     * 入参脱敏的敏感字段关键字列表，默认包含 password, secret, token, credential, idCard, mobile 等
     */
    private java.util.List<String> desensitizeKeys = new java.util.ArrayList<>(java.util.List.of(
            "password", "secret", "token", "credential", "pwd", "passwd", "idcard", "mobile", "auth"
    ));
}
