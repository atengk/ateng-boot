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
        if (kid == null || kid.isBlank()) {
            throw new IllegalArgumentException("OAuth2SigningKey kid 不能为空");
        }
        if (publicKey == null) {
            throw new IllegalArgumentException("OAuth2SigningKey publicKey 不能为 null");
        }
        OAuth2KeyStatus effectiveStatus = status != null ? status : OAuth2KeyStatus.ACTIVE;
        if (effectiveStatus == OAuth2KeyStatus.ACTIVE && privateKey == null) {
            throw new IllegalArgumentException("ACTIVE 状态签名密钥必须包含 privateKey");
        }
        this.kid = kid.trim();
        this.alg = (alg != null && !alg.isBlank()) ? alg.trim() : "RS256";
        this.status = effectiveStatus;
        this.publicKey = publicKey;
        this.privateKey = privateKey;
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
