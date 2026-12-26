package io.github.atengk.boot.social.config;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

import java.io.Serializable;
import java.time.Duration;

/**
 * Sign in with Apple 原生登录与令牌吊销专有配置模型
 * <p>
 * 默认指向 Apple 官方端点；支持按实例覆写 {@code issuerUri}、{@code jwksUri}、{@code tokenUri} 与
 * {@code revocationUri} 以便内网代理或离线测试。敏感私钥 {@link #privateKeyPem} 已排除出 {@code toString()}，
 * 严防明文写入日志。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AppleAppConfig implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * Apple 官方默认发行方地址
     */
    public static final String DEFAULT_ISSUER_URI = "https://appleid.apple.com";

    /**
     * Apple 官方默认 JWKS 公钥集地址
     */
    public static final String DEFAULT_JWKS_URI = "https://appleid.apple.com/auth/keys";

    /**
     * Apple 官方默认令牌换取地址
     */
    public static final String DEFAULT_TOKEN_URI = "https://appleid.apple.com/auth/token";

    /**
     * Apple 官方默认令牌吊销地址
     */
    public static final String DEFAULT_REVOCATION_URI = "https://appleid.apple.com/auth/revoke";

    /**
     * Apple Developer Team ID（10 位标识，用于动态签发 ES256 client_secret JWT 的 iss 声明）
     */
    private String teamId;

    /**
     * Sign in with Apple 私钥 Key ID（用于动态签发 ES256 client_secret JWT 的 kid 头部）
     */
    private String keyId;

    /**
     * PKCS#8 格式的 EC P-256（.p8）私钥 PEM 字符串（用于动态签发 ES256 client_secret JWT，严禁明文日志输出）
     */
    @ToString.Exclude
    private String privateKeyPem;

    /**
     * Apple 发行方标识，默认 {@value #DEFAULT_ISSUER_URI}
     */
    @Builder.Default
    private String issuerUri = DEFAULT_ISSUER_URI;

    /**
     * Apple JWKS 公钥集地址，默认 {@value #DEFAULT_JWKS_URI}
     */
    @Builder.Default
    private String jwksUri = DEFAULT_JWKS_URI;

    /**
     * Apple 令牌换取地址，默认 {@value #DEFAULT_TOKEN_URI}
     */
    @Builder.Default
    private String tokenUri = DEFAULT_TOKEN_URI;

    /**
     * Apple 令牌吊销地址，默认 {@value #DEFAULT_REVOCATION_URI}
     */
    @Builder.Default
    private String revocationUri = DEFAULT_REVOCATION_URI;

    /**
     * 是否允许当前实例使用明文 http:// 端点（可选，为空时继承全局 ateng.boot.social.oidc.allow-insecure-http）
     */
    private Boolean allowInsecureHttp;

    /**
     * identityToken exp/nbf 校验时钟容忍偏移（可选，为空时继承全局 ateng.boot.social.oidc.clock-skew）
     */
    private Duration clockSkew;

    /**
     * 动态签发 ES256 client_secret JWT 的有效期，默认 5 分钟（Apple 官方上限为 6 个月 / 180 天）
     */
    @Builder.Default
    private Duration clientSecretTtl = Duration.ofMinutes(5);
}
