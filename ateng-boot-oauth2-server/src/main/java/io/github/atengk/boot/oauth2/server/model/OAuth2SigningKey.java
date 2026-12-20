package io.github.atengk.boot.oauth2.server.model;

import io.github.atengk.boot.oauth2.server.enums.OAuth2KeyStatus;
import lombok.Getter;

import java.security.PrivateKey;
import java.security.PublicKey;

/**
 * OIDC 非对称 JWS 签名与验签密钥载体
 * 明确区分 {@code ACTIVE} 与 {@code RETIRED_VERIFY_ONLY} 生命周期状态并承载算法标识，
 * {@link #toString()} 严格屏蔽私钥材料以防日志泄露
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
public final class OAuth2SigningKey {

    private final String kid;
    private final String alg;
    private final OAuth2KeyStatus status;
    private final PublicKey publicKey;
    private final PrivateKey privateKey;

    public OAuth2SigningKey(String kid,
                            String alg,
                            OAuth2KeyStatus status,
                            PublicKey publicKey,
                            PrivateKey privateKey) {
        this(kid, alg, status, publicKey, privateKey, true);
    }

    private OAuth2SigningKey(String kid,
                             String alg,
                             OAuth2KeyStatus status,
                             PublicKey publicKey,
                             PrivateKey privateKey,
                             boolean requireActivePrivateKey) {
        if (kid == null || kid.isBlank()) {
            throw new IllegalArgumentException("OAuth2SigningKey kid 不能为空");
        }
        if (publicKey == null) {
            throw new IllegalArgumentException("OAuth2SigningKey publicKey 不能为 null");
        }
        OAuth2KeyStatus effectiveStatus = status != null ? status : OAuth2KeyStatus.ACTIVE;
        if (requireActivePrivateKey && effectiveStatus == OAuth2KeyStatus.ACTIVE && privateKey == null) {
            throw new IllegalArgumentException("ACTIVE 状态签名密钥必须包含 privateKey");
        }
        this.kid = kid.trim();
        this.alg = (alg != null && !alg.isBlank()) ? alg.trim() : "RS256";
        this.status = effectiveStatus;
        this.publicKey = publicKey;
        this.privateKey = privateKey;
    }

    /**
     * 构造仅包含公钥的验签密钥快照，用于 {@code OAuth2JwkSetProvider} 等验签检索场景
     *
     * @param kid       密钥唯一标识
     * @param alg       JWS 算法标识（为空时默认 {@code RS256}）
     * @param status    密钥生命周期状态（为空时默认 {@code ACTIVE}）
     * @param publicKey 非对称验签公钥
     * @return 不含私钥材料的只读密钥快照
     */
    public static OAuth2SigningKey verificationOnly(String kid,
                                                   String alg,
                                                   OAuth2KeyStatus status,
                                                   PublicKey publicKey) {
        return new OAuth2SigningKey(kid, alg, status, publicKey, null, false);
    }

    /**
     * 返回剥离私钥后的只读公钥验签快照，完整保留原 {@code kid}、{@code alg}、{@code status} 与 {@code publicKey}
     *
     * @return 不含私钥材料的 {@link OAuth2SigningKey} 实例
     */
    public OAuth2SigningKey withoutPrivateKey() {
        if (privateKey == null) {
            return this;
        }
        return new OAuth2SigningKey(kid, alg, status, publicKey, null, false);
    }

    public boolean isActive() {
        return status == OAuth2KeyStatus.ACTIVE;
    }

    @Override
    public String toString() {
        return "OAuth2SigningKey{kid='" + kid + "', alg='" + alg + "', status=" + status
                + ", hasPrivateKey=" + (privateKey != null) + '}';
    }
}
