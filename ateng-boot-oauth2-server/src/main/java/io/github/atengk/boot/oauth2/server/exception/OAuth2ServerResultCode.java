package io.github.atengk.boot.oauth2.server.exception;

import io.github.atengk.boot.core.code.IResultCode;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * OAuth 2.0 / OIDC 1.0 Core 授权服务器专属业务状态码枚举
 * 独占 {@code 67001 ~ 67999} 号段，与全仓既有中间件错码区间完全隔离
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
@AllArgsConstructor
public enum OAuth2ServerResultCode implements IResultCode {

    INVALID_REQUEST(67001, "OAuth2 协议请求参数缺失、格式非法或认证方式冲突"),
    INVALID_CLIENT(67002, "OAuth2 客户端不存在或客户端身份认证失败"),
    UNAUTHORIZED_CLIENT(67003, "OAuth2 客户端未被授权使用当前认证方式、授权类型或响应类型"),
    INVALID_REDIRECT_URI(67004, "OAuth2 回调地址或登出回调地址未精确匹配或违反传输协议约束"),
    UNSUPPORTED_GRANT_TYPE(67005, "不支持的 OAuth2 grant_type 授权类型"),
    UNSUPPORTED_RESPONSE_TYPE(67006, "不支持的 OAuth2 response_type 响应类型"),
    INVALID_SCOPE(67007, "请求的 scope 超出授权范围或缺少必需的权限范围"),
    PKCE_VERIFICATION_FAILED(67008, "PKCE 校验失败：公开客户端缺失 S256 挑战、尝试 plain 降级或 code_verifier 不匹配"),
    AUTHORIZATION_REQUEST_INVALID(67009, "待决授权请求 auth_req_id 不存在、已过期、已被消费或主会话主体不匹配"),
    INVALID_AUTHORIZATION_CODE(67010, "授权码无效、已过期、绑定上下文不匹配或已触发二次重放家族自毁"),
    INVALID_REFRESH_TOKEN(67011, "刷新令牌无效、已过期、超过家族绝对寿命上限或已触发一次一密家族吊销"),
    INVALID_ACCESS_TOKEN(67012, "访问令牌无效、已过期或已随所属令牌家族吊销"),
    SIGNING_KEY_UNAVAILABLE(67013, "未配置或未就绪可用的 OIDC 签名密钥，或 JWS 签名执行失败"),
    INVALID_ID_TOKEN_HINT(67014, "登出提示令牌 id_token_hint 验签失败或与客户端归属不一致"),
    ACCESS_DENIED(67015, "资源拥有者拒绝授予所请求的访问权限"),
    INTERACTION_REQUIRED(67016, "授权请求触发静默登录或交互重认证阻断（login_required / consent_required）");

    private final Integer code;
    private final String msg;
}
