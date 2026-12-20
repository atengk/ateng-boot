package io.github.atengk.boot.oauth2.server.support;

import io.github.atengk.boot.core.util.CryptoUtil;
import io.github.atengk.boot.core.util.DigestUtil;
import io.github.atengk.boot.oauth2.server.exception.OAuth2ProtocolException;
import io.github.atengk.boot.oauth2.server.model.OAuth2AuthorizationCode;
import io.github.atengk.boot.oauth2.server.model.OAuth2Client;
import io.github.atengk.boot.oauth2.server.properties.OAuth2ServerProperties;

import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/**
 * RFC 7636 / OAuth 2.1 PKCE {@code S256} 强制校验器
 * <p>
 * 强制公开客户端必须使用 {@code code_challenge_method=S256}，全面封杀明文 {@code plain} 降级；
 * 对机密客户端支持基于客户端或全局开关的 PKCE 强制策略，且一旦授权请求携带了挑战码，
 * 在令牌交换阶段无论客户端类型均强制实施常数时间 {@code S256} 摘要比对。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
public final class OAuth2PkceVerifier {

    public static final String METHOD_S256 = "S256";
    private static final Pattern CHALLENGE_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{43,128}$");
    private static final Pattern VERIFIER_PATTERN = Pattern.compile("^[A-Za-z0-9\\-._~]{43,128}$");

    private OAuth2PkceVerifier() {
    }

    /**
     * 判断给定客户端与全局策略下是否强制要求 PKCE S256
     *
     * @param client     客户端配置
     * @param properties 全局配置属性
     * @return true 表示强制要求
     */
    public static boolean isPkceRequired(OAuth2Client client, OAuth2ServerProperties properties) {
        if (client == null) {
            return true;
        }
        if (client.isPublicClient()) {
            return true;
        }
        if (client.getRequirePkce() != null) {
            return client.getRequirePkce();
        }
        return properties != null && properties.isRequirePkceForConfidentialClients();
    }

    /**
     * 在授权端点入口校验 PKCE {@code code_challenge} 与 {@code code_challenge_method} 参数组合
     *
     * @param client              客户端配置
     * @param codeChallenge       授权请求携带的挑战码（可为空）
     * @param codeChallengeMethod 授权请求携带的挑战方法（可为空）
     * @param properties          全局配置属性
     */
    public static void validateAuthorizeRequest(OAuth2Client client,
                                                String codeChallenge,
                                                String codeChallengeMethod,
                                                OAuth2ServerProperties properties) {
        boolean hasChallenge = codeChallenge != null && !codeChallenge.isBlank();
        boolean hasMethod = codeChallengeMethod != null && !codeChallengeMethod.isBlank();
        boolean required = isPkceRequired(client, properties);

        if (!hasChallenge) {
            if (hasMethod) {
                throw OAuth2ProtocolException.pkceInvalidRequest("传递 code_challenge_method 时必须提供 code_challenge");
            }
            if (required) {
                throw OAuth2ProtocolException.pkceInvalidRequest(
                        "当前客户端强制要求 PKCE S256 挑战，缺少 code_challenge");
            }
            return;
        }

        if (!METHOD_S256.equals(codeChallengeMethod)) {
            throw OAuth2ProtocolException.pkceInvalidRequest(
                    "PKCE code_challenge_method 必须为 S256，严禁使用 plain 或空值降级");
        }
        String trimmedChallenge = codeChallenge.trim();
        if (!CHALLENGE_PATTERN.matcher(trimmedChallenge).matches()) {
            throw OAuth2ProtocolException.pkceInvalidRequest("PKCE code_challenge 格式或长度非法");
        }
    }

    /**
     * 在令牌交换端点校验 {@code code_verifier} 与授权码绑定的 {@code S256} 挑战码一致性
     *
     * @param client       当前已认证客户端
     * @param authCode     已消费的授权码记录
     * @param codeVerifier 请求表单提交的 code_verifier
     * @param properties   全局配置属性
     */
    public static void verifyTokenExchange(OAuth2Client client,
                                           OAuth2AuthorizationCode authCode,
                                           String codeVerifier,
                                           OAuth2ServerProperties properties) {
        String storedChallenge = authCode != null ? authCode.getCodeChallenge() : null;
        boolean mustVerify = (storedChallenge != null && !storedChallenge.isBlank())
                || isPkceRequired(client, properties);

        if (!mustVerify) {
            return;
        }
        if (storedChallenge == null || storedChallenge.isBlank()) {
            throw OAuth2ProtocolException.pkceInvalidGrant("当前客户端强制要求 PKCE，但授权码未绑定 S256 挑战");
        }
        if (codeVerifier == null || codeVerifier.isBlank()) {
            throw OAuth2ProtocolException.pkceInvalidRequest("缺少必填 PKCE code_verifier 参数");
        }
        String trimmedVerifier = codeVerifier.trim();
        if (!VERIFIER_PATTERN.matcher(trimmedVerifier).matches()) {
            throw OAuth2ProtocolException.pkceInvalidGrant("PKCE code_verifier 字符集或长度（43~128位）非法");
        }

        byte[] sha256 = DigestUtil.sha256(trimmedVerifier.getBytes(StandardCharsets.US_ASCII));
        String computedChallenge = CryptoUtil.encodeBase64Url(sha256);
        if (!CryptoUtil.constantTimeEquals(computedChallenge, storedChallenge)) {
            throw OAuth2ProtocolException.pkceInvalidGrant("PKCE code_verifier S256 摘要校验不匹配");
        }
    }
}
