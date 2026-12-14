package io.github.atengk.boot.oauth2.server.endpoint;

/**
 * OAuth 2.0 / OIDC 1.0 Core 标准协议控制器标记接口
 * 用于限定 {@link OAuth2ProtocolExceptionHandler} 的作用范围，确保协议异常响应与宿主业务统一 {@code Result} 契约完全隔离
 *
 * @author Ateng
 * @since 2026-12-14
 */
public interface OAuth2ProtocolEndpoint {
}
