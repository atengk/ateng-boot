package io.github.atengk.boot.oauth2.server.enums;

/**
 * RP-Initiated Logout 触发时服务端令牌家族级联吊销范围策略枚举
 *
 * @author Ateng
 * @since 2026-12-14
 */
public enum OAuth2LogoutRevocationScope {

    /**
     * 默认策略：仅吊销本次登出目标客户端关联的令牌家族
     */
    TARGET_CLIENT,

    /**
     * 严格策略：吊销当前主体在该租户下跨全部客户端的所有活跃令牌家族
     */
    ALL_CLIENTS
}
