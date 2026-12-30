package io.github.atengk.boot.web.sign.provider;

import io.github.atengk.boot.web.properties.WebProperties;
import io.github.atengk.boot.web.sign.enums.SignAlgorithm;
import io.github.atengk.boot.web.sign.model.SignAppPrincipal;
import io.github.atengk.boot.web.sign.spi.SignKeyProvider;
import org.springframework.util.StringUtils;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;

/**
 * 默认签名密钥提供者实现
 * 基于 {@link WebProperties.SignProperties} 严格按 {@code appId} 校验并提取密钥，
 * 支持 {@code ateng.boot.web.sign.apps.<appId>.*} 静态多应用隔离配置（含启停、过期、主副密钥轮换、IP 白名单、Scope 与租户/用户上下文）
 * 及单应用默认配置开箱即用；未登记的未知 {@code appId} 严格 Fail-Closed 返回 {@code null}，彻底杜绝任意 {@code appId} 无限重放
 *
 * @author Ateng
 * @since 2026-10-16
 */
public class DefaultSignKeyProvider implements SignKeyProvider {

    private final WebProperties.SignProperties properties;

    public DefaultSignKeyProvider(WebProperties.SignProperties properties) {
        this.properties = Objects.requireNonNull(properties, "SignProperties must not be null");
    }

    @Override
    public String getSecretKey(String appId) {
        WebProperties.SignAppProperties app = findConfiguredApp(appId);
        if (app != null) {
            return app.getSecretKey();
        }
        return isDefaultApp(appId) ? properties.getSecretKey() : null;
    }

    @Override
    public String getPublicKey(String appId) {
        WebProperties.SignAppProperties app = findConfiguredApp(appId);
        if (app != null) {
            return app.getPublicKey();
        }
        return isDefaultApp(appId) ? properties.getPublicKey() : null;
    }

    @Override
    public String getPrivateKey(String appId) {
        WebProperties.SignAppProperties app = findConfiguredApp(appId);
        if (app != null) {
            return app.getPrivateKey();
        }
        return isDefaultApp(appId) ? properties.getPrivateKey() : null;
    }

    @Override
    public String getVerifyKey(String appId, SignAlgorithm algorithm) {
        WebProperties.SignAppProperties app = findConfiguredApp(appId);
        if (app != null) {
            if (algorithm == SignAlgorithm.RSA && StringUtils.hasText(app.getRsaPublicKey())) {
                return app.getRsaPublicKey();
            }
            if (algorithm == SignAlgorithm.SM2 && StringUtils.hasText(app.getSm2PublicKey())) {
                return app.getSm2PublicKey();
            }
            return SignKeyProvider.super.getVerifyKey(appId, algorithm);
        }
        if (!isDefaultApp(appId)) {
            return null;
        }
        if (algorithm == SignAlgorithm.RSA && StringUtils.hasText(properties.getRsaPublicKey())) {
            return properties.getRsaPublicKey();
        }
        if (algorithm == SignAlgorithm.SM2 && StringUtils.hasText(properties.getSm2PublicKey())) {
            return properties.getSm2PublicKey();
        }
        return SignKeyProvider.super.getVerifyKey(appId, algorithm);
    }

    @Override
    public String getSignKey(String appId, SignAlgorithm algorithm) {
        WebProperties.SignAppProperties app = findConfiguredApp(appId);
        if (app != null) {
            if (algorithm == SignAlgorithm.RSA && StringUtils.hasText(app.getRsaPrivateKey())) {
                return app.getRsaPrivateKey();
            }
            if (algorithm == SignAlgorithm.SM2 && StringUtils.hasText(app.getSm2PrivateKey())) {
                return app.getSm2PrivateKey();
            }
            return SignKeyProvider.super.getSignKey(appId, algorithm);
        }
        if (!isDefaultApp(appId)) {
            return null;
        }
        if (algorithm == SignAlgorithm.RSA && StringUtils.hasText(properties.getRsaPrivateKey())) {
            return properties.getRsaPrivateKey();
        }
        if (algorithm == SignAlgorithm.SM2 && StringUtils.hasText(properties.getSm2PrivateKey())) {
            return properties.getSm2PrivateKey();
        }
        return SignKeyProvider.super.getSignKey(appId, algorithm);
    }

    @Override
    public SignAppPrincipal getPrincipal(String appId) {
        String normalizedAppId = normalizeAppId(appId);
        if (normalizedAppId == null) {
            return null;
        }
        WebProperties.SignAppProperties app = findConfiguredApp(normalizedAppId);
        if (app == null) {
            return null;
        }
        return SignAppPrincipal.builder()
                .appId(normalizedAppId)
                .enabled(app.isEnabled())
                .expiresAt(app.getExpiresAt())
                .secretKey(app.getSecretKey())
                .secondarySecretKey(app.getSecondarySecretKey())
                .publicKey(app.getPublicKey())
                .secondaryPublicKey(app.getSecondaryPublicKey())
                .privateKey(app.getPrivateKey())
                .rsaPublicKey(app.getRsaPublicKey())
                .secondaryRsaPublicKey(app.getSecondaryRsaPublicKey())
                .rsaPrivateKey(app.getRsaPrivateKey())
                .sm2PublicKey(app.getSm2PublicKey())
                .secondarySm2PublicKey(app.getSecondarySm2PublicKey())
                .sm2PrivateKey(app.getSm2PrivateKey())
                .allowedIps(app.getAllowedIps() != null ? new LinkedHashSet<>(app.getAllowedIps()) : null)
                .scopes(app.getScopes() != null ? new LinkedHashSet<>(app.getScopes()) : null)
                .tenantId(app.getTenantId())
                .userId(app.getUserId())
                .userName(app.getUserName())
                .build();
    }

    private WebProperties.SignAppProperties findConfiguredApp(String appId) {
        String normalized = normalizeAppId(appId);
        if (normalized == null) {
            return null;
        }
        Map<String, WebProperties.SignAppProperties> apps = properties.getApps();
        return (apps != null && !apps.isEmpty()) ? apps.get(normalized) : null;
    }

    private boolean isDefaultApp(String appId) {
        String normalized = normalizeAppId(appId);
        String defaultAppId = StringUtils.hasText(properties.getAppId()) ? properties.getAppId().trim() : "default";
        if (normalized == null) {
            return properties.isAllowDefaultFallback();
        }
        return defaultAppId.equals(normalized);
    }

    private static String normalizeAppId(String appId) {
        return StringUtils.hasText(appId) ? appId.trim() : null;
    }
}
