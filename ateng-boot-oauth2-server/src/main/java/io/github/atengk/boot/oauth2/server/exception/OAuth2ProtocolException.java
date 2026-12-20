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

    /**
     * 可选 RFC 6749 §4.1.2.1 授权端点错误回跳目标回调地址（非空时异常处理器将执行 302 重定向而非 400 JSON）
     */
    private final String redirectUri;

    /**
     * 与 {@link #redirectUri} 配套原样回传的防 CSRF 状态参数
     */
    private final String state;

    /**
     * 当前异常对应的授权服务器专属结果码
     */
    private final OAuth2ServerResultCode serverResultCode;

    public OAuth2ProtocolException(OAuth2ServerResultCode resultCode,
                                   String error,
                                   String errorDescription,
                                   int httpStatus) {
        this(resultCode, error, errorDescription, httpStatus, null, null, null, null);
    }

    public OAuth2ProtocolException(OAuth2ServerResultCode resultCode,
                                   String error,
                                   String errorDescription,
                                   int httpStatus,
                                   String wwwAuthenticate) {
        this(resultCode, error, errorDescription, httpStatus, wwwAuthenticate, null, null, null);
    }

    public OAuth2ProtocolException(OAuth2ServerResultCode resultCode,
                                   String error,
                                   String errorDescription,
                                   int httpStatus,
                                   String wwwAuthenticate,
                                   Throwable cause) {
        this(resultCode, error, errorDescription, httpStatus, wwwAuthenticate, null, null, cause);
    }

    public OAuth2ProtocolException(OAuth2ServerResultCode resultCode,
                                   String error,
                                   String errorDescription,
                                   int httpStatus,
                                   String wwwAuthenticate,
                                   String redirectUri,
                                   String state,
                                   Throwable cause) {
        super(resultCode != null ? resultCode : OAuth2ServerResultCode.INVALID_REQUEST,
                errorDescription != null && !errorDescription.isBlank()
                        ? errorDescription
                        : (resultCode != null ? resultCode.getMsg() : error),
                cause);
        this.serverResultCode = resultCode != null ? resultCode : OAuth2ServerResultCode.INVALID_REQUEST;
        this.error = (error != null && !error.isBlank()) ? error.trim() : "invalid_request";
        this.errorDescription = errorDescription != null && !errorDescription.isBlank()
                ? errorDescription
                : getMsg();
        this.httpStatus = httpStatus;
        this.wwwAuthenticate = (wwwAuthenticate != null && !wwwAuthenticate.isBlank())
                ? wwwAuthenticate.trim() : null;
        this.redirectUri = (redirectUri != null && !redirectUri.isBlank())
                ? redirectUri.trim() : null;
        this.state = (state != null && !state.isEmpty()) ? state : null;
    }

    /**
     * 判断当前异常是否携带已校验通过的授权回调地址（用于触发 302 错误重定向）
     *
     * @return true 表示应执行 302 重定向回客户端
     */
    public boolean hasRedirectUri() {
        return redirectUri != null;
    }

    /**
     * 派生携带已通过校验 {@code redirect_uri} 与 {@code state} 的 302 重定向协议异常
     *
     * @param validatedRedirectUri 已精确匹配且安全校验通过的回调地址
     * @param requestState         客户端原始 state（可为 null）
     * @return 携带重定向上下文的新异常实例
     */
    public OAuth2ProtocolException withRedirect(String validatedRedirectUri, String requestState) {
        if (validatedRedirectUri == null || validatedRedirectUri.isBlank()) {
            return this;
        }
        return new OAuth2ProtocolException(
                this.serverResultCode,
                this.error,
                this.errorDescription,
                302,
                this.wwwAuthenticate,
                validatedRedirectUri,
                requestState,
                this.getCause()
        );
    }

    public static OAuth2ProtocolException invalidRequest(String description) {
        return new OAuth2ProtocolException(
                OAuth2ServerResultCode.INVALID_REQUEST, "invalid_request", description, 400);
    }

    public static OAuth2ProtocolException invalidClient(String description) {
        return new OAuth2ProtocolException(
                OAuth2ServerResultCode.INVALID_CLIENT, "invalid_client", description, 401);
    }

    public static OAuth2ProtocolException invalidClientBadRequest(String description) {
        return new OAuth2ProtocolException(
                OAuth2ServerResultCode.INVALID_CLIENT, "invalid_client", description, 400);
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

    public static OAuth2ProtocolException invalidRedirectUri(String description) {
        return new OAuth2ProtocolException(
                OAuth2ServerResultCode.INVALID_REDIRECT_URI,
                "invalid_request",
                description,
                400);
    }

    public static OAuth2ProtocolException unsupportedResponseType(String description) {
        return new OAuth2ProtocolException(
                OAuth2ServerResultCode.UNSUPPORTED_RESPONSE_TYPE,
                "unsupported_response_type",
                description,
                400);
    }

    public static OAuth2ProtocolException pkceInvalidRequest(String description) {
        return new OAuth2ProtocolException(
                OAuth2ServerResultCode.PKCE_VERIFICATION_FAILED,
                "invalid_request",
                description,
                400);
    }

    public static OAuth2ProtocolException pkceInvalidGrant(String description) {
        return new OAuth2ProtocolException(
                OAuth2ServerResultCode.PKCE_VERIFICATION_FAILED,
                "invalid_grant",
                description,
                400);
    }

    public static OAuth2ProtocolException authorizationRequestInvalid(String description) {
        return new OAuth2ProtocolException(
                OAuth2ServerResultCode.AUTHORIZATION_REQUEST_INVALID,
                "invalid_request",
                description,
                400);
    }

    public static OAuth2ProtocolException invalidAuthorizationCode(String description) {
        return new OAuth2ProtocolException(
                OAuth2ServerResultCode.INVALID_AUTHORIZATION_CODE,
                "invalid_grant",
                description,
                400);
    }

    public static OAuth2ProtocolException invalidRefreshToken(String description) {
        return new OAuth2ProtocolException(
                OAuth2ServerResultCode.INVALID_REFRESH_TOKEN,
                "invalid_grant",
                description,
                400);
    }

    public static OAuth2ProtocolException invalidIdTokenHint(String description) {
        return new OAuth2ProtocolException(
                OAuth2ServerResultCode.INVALID_ID_TOKEN_HINT,
                "invalid_request",
                description,
                400);
    }

    public static OAuth2ProtocolException accessDenied(String description) {
        return new OAuth2ProtocolException(
                OAuth2ServerResultCode.ACCESS_DENIED,
                "access_denied",
                description,
                400);
    }

    public static OAuth2ProtocolException interactionRequired(String error, String description) {
        String effectiveError = (error != null && !error.isBlank()) ? error.trim() : "interaction_required";
        return new OAuth2ProtocolException(
                OAuth2ServerResultCode.INTERACTION_REQUIRED,
                effectiveError,
                description,
                400);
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
