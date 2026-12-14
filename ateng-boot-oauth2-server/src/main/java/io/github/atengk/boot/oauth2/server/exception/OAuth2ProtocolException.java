package io.github.atengk.boot.oauth2.server.exception;

import io.github.atengk.boot.core.exception.BusinessException;
import lombok.Getter;

/**
 * OAuth 2.0 / OIDC 1.0 Core 标准协议语义异常
 * 承载 RFC 6749/6750 标准错误标识、HTTP 状态码、可选 {@code WWW-Authenticate} 质询与内部错码，
 * 由专属高优先级协议异常处理器直接映射为 RFC 标准 JSON 响应并附带 {@code Cache-Control: no-store}
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
public class OAuth2ProtocolException extends BusinessException {

    private static final long serialVersionUID = 1L;

    /**
     * RFC 6749 / 6750 标准协议错误码（如 invalid_request、invalid_client、invalid_grant）
     */
    private final String error;

    /**
     * RFC 协议错误描述文案
     */
    private final String errorDescription;

    /**
     * 映射的标准 HTTP 状态码（如 400、401、403、500）
     */
    private final int httpStatus;

    /**
     * 可选 WWW-Authenticate 质询响应头内容
     */
    private final String wwwAuthenticate;

    public OAuth2ProtocolException(OAuth2ServerResultCode resultCode,
                                   String error,
                                   String errorDescription,
                                   int httpStatus) {
        this(resultCode, error, errorDescription, httpStatus, null, null);
    }

    public OAuth2ProtocolException(OAuth2ServerResultCode resultCode,
                                   String error,
                                   String errorDescription,
                                   int httpStatus,
                                   String wwwAuthenticate) {
        this(resultCode, error, errorDescription, httpStatus, wwwAuthenticate, null);
    }

    public OAuth2ProtocolException(OAuth2ServerResultCode resultCode,
                                   String error,
                                   String errorDescription,
                                   int httpStatus,
                                   String wwwAuthenticate,
                                   Throwable cause) {
        super(resultCode != null ? resultCode : OAuth2ServerResultCode.INVALID_REQUEST,
                errorDescription != null && !errorDescription.isBlank()
                        ? errorDescription
                        : (resultCode != null ? resultCode.getMsg() : error),
                cause);
        this.error = (error != null && !error.isBlank()) ? error.trim() : "invalid_request";
        this.errorDescription = errorDescription != null && !errorDescription.isBlank()
                ? errorDescription
                : getMsg();
        this.httpStatus = httpStatus;
        this.wwwAuthenticate = (wwwAuthenticate != null && !wwwAuthenticate.isBlank())
                ? wwwAuthenticate.trim() : null;
    }

    public static OAuth2ProtocolException invalidRequest(String description) {
        return new OAuth2ProtocolException(
                OAuth2ServerResultCode.INVALID_REQUEST, "invalid_request", description, 400);
    }

    public static OAuth2ProtocolException invalidClient(String description) {
        return new OAuth2ProtocolException(
                OAuth2ServerResultCode.INVALID_CLIENT, "invalid_client", description, 401);
    }

    public static OAuth2ProtocolException invalidClientBasic(String description) {
        return new OAuth2ProtocolException(
                OAuth2ServerResultCode.INVALID_CLIENT,
                "invalid_client",
                description,
                401,
                "Basic realm=\"oauth2\"");
    }

    public static OAuth2ProtocolException unauthorizedClient(String description) {
        return new OAuth2ProtocolException(
                OAuth2ServerResultCode.UNAUTHORIZED_CLIENT, "unauthorized_client", description, 400);
    }

    public static OAuth2ProtocolException unsupportedGrantType(String description) {
        return new OAuth2ProtocolException(
                OAuth2ServerResultCode.UNSUPPORTED_GRANT_TYPE, "unsupported_grant_type", description, 400);
    }

    public static OAuth2ProtocolException invalidScope(String description) {
        return new OAuth2ProtocolException(
                OAuth2ServerResultCode.INVALID_SCOPE, "invalid_scope", description, 400);
    }

    public static OAuth2ProtocolException insufficientScope(String description) {
        return new OAuth2ProtocolException(
                OAuth2ServerResultCode.INVALID_SCOPE,
                "insufficient_scope",
                description,
                403,
                "Bearer error=\"insufficient_scope\"");
    }

    public static OAuth2ProtocolException invalidAccessToken(String description) {
        return new OAuth2ProtocolException(
                OAuth2ServerResultCode.INVALID_ACCESS_TOKEN,
                "invalid_token",
                description,
                401,
                "Bearer error=\"invalid_token\"");
    }

    public static OAuth2ProtocolException signingKeyUnavailable(String description, Throwable cause) {
        return new OAuth2ProtocolException(
                OAuth2ServerResultCode.SIGNING_KEY_UNAVAILABLE,
                "server_error",
                description,
                500,
                null,
                cause);
    }

    public static OAuth2ProtocolException serverError(OAuth2ServerResultCode code, String description, Throwable cause) {
        return new OAuth2ProtocolException(
                code != null ? code : OAuth2ServerResultCode.INVALID_REQUEST,
                "server_error",
                description,
                500,
                null,
                cause);
    }
}
