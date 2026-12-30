package io.github.atengk.boot.web.crypto.provider;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.web.crypto.enums.CryptoAlgorithm;
import io.github.atengk.boot.web.crypto.spi.ApiCryptoKeyProvider;
import io.github.atengk.boot.web.properties.WebProperties;
import org.springframework.util.StringUtils;

import java.util.Map;
import java.util.Objects;

/**
 * 默认 API 传输层加解密密钥提供者实现
 * 基于 {@link WebProperties.CryptoProperties} 严格按 {@code appId} 校验与隔离密钥，
 * 支持 {@code apps.<appId>.*} 静态多应用隔离配置与 {@code keys.<keyId>} 多版本平滑轮换及停用拦截；
 * 对未登记的未知 {@code appId} 严格 Fail-Closed 拒绝，杜绝跨应用密钥串用
 *
 * @author Ateng
 * @since 2026-11-27
 */
public class DefaultApiCryptoKeyProvider implements ApiCryptoKeyProvider {

    private final WebProperties.CryptoProperties properties;

    public DefaultApiCryptoKeyProvider(WebProperties.CryptoProperties properties) {
        this.properties = Objects.requireNonNull(properties, "CryptoProperties must not be null");
    }

    @Override
    public String getServerPrivateKey(String appId, String keyId, CryptoAlgorithm algorithm) {
        WebProperties.CryptoAppProperties appConfig = resolveAndValidateApp(appId);
        if (appConfig != null) {
            String appActiveKeyId = resolveAppActiveKeyId(appConfig);
            WebProperties.CryptoKeyVersionProperties version = resolveAndValidateVersion(keyId, appConfig.getKeys(), appActiveKeyId);
            if (version != null) {
                String key = extractServerPrivateKey(version, algorithm);
                if (StringUtils.hasText(key)) {
                    return key;
                }
                if (appActiveKeyId.equals(resolveEffectiveKeyId(keyId, appActiveKeyId))) {
                    return extractServerPrivateKey(appConfig, algorithm);
                }
                return null;
            }
            return extractServerPrivateKey(appConfig, algorithm);
        }

        String defaultActiveKeyId = resolveDefaultActiveKeyId();
        WebProperties.CryptoKeyVersionProperties version = resolveAndValidateVersion(keyId, properties.getKeys(), defaultActiveKeyId);
        if (version != null) {
            String key = extractServerPrivateKey(version, algorithm);
            if (StringUtils.hasText(key)) {
                return key;
            }
            if (defaultActiveKeyId.equals(resolveEffectiveKeyId(keyId, defaultActiveKeyId))) {
                return extractTopLevelServerPrivateKey(algorithm);
            }
            return null;
        }
        return extractTopLevelServerPrivateKey(algorithm);
    }

    @Override
    public String getClientPublicKey(String appId, String keyId, CryptoAlgorithm algorithm) {
        WebProperties.CryptoAppProperties appConfig = resolveAndValidateApp(appId);
        if (appConfig != null) {
            String appActiveKeyId = resolveAppActiveKeyId(appConfig);
            WebProperties.CryptoKeyVersionProperties version = resolveAndValidateVersion(keyId, appConfig.getKeys(), appActiveKeyId);
            if (version != null) {
                String key = extractClientPublicKey(version, algorithm);
                if (StringUtils.hasText(key)) {
                    return key;
                }
                if (appActiveKeyId.equals(resolveEffectiveKeyId(keyId, appActiveKeyId))) {
                    return extractClientPublicKey(appConfig, algorithm);
                }
                return null;
            }
            return extractClientPublicKey(appConfig, algorithm);
        }

        String defaultActiveKeyId = resolveDefaultActiveKeyId();
        WebProperties.CryptoKeyVersionProperties version = resolveAndValidateVersion(keyId, properties.getKeys(), defaultActiveKeyId);
        if (version != null) {
            String key = extractClientPublicKey(version, algorithm);
            if (StringUtils.hasText(key)) {
                return key;
            }
            if (defaultActiveKeyId.equals(resolveEffectiveKeyId(keyId, defaultActiveKeyId))) {
                return extractTopLevelClientPublicKey(algorithm);
            }
            return null;
        }
        return extractTopLevelClientPublicKey(algorithm);
    }

    @Override
    public String getActiveKeyId(String appId, CryptoAlgorithm algorithm) {
        WebProperties.CryptoAppProperties appConfig = findConfiguredApp(appId);
        if (appConfig != null) {
            return resolveAppActiveKeyId(appConfig);
        }
        return resolveDefaultActiveKeyId();
    }

    private WebProperties.CryptoAppProperties resolveAndValidateApp(String appId) {
        String defaultAppId = resolveDefaultAppId();
        String effectiveAppId = StringUtils.hasText(appId) ? appId.trim() : defaultAppId;
        WebProperties.CryptoAppProperties appConfig = findConfiguredApp(effectiveAppId);
        if (appConfig != null) {
            if (!appConfig.isEnabled()) {
                throw new BusinessException(CommonResultCode.BAD_REQUEST, "加密应用已停用");
            }
            return appConfig;
        }
        if (!defaultAppId.equals(effectiveAppId)) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST, "未知的加密应用标识");
        }
        return null;
    }

    private WebProperties.CryptoAppProperties findConfiguredApp(String appId) {
        if (!StringUtils.hasText(appId)) {
            return null;
        }
        Map<String, WebProperties.CryptoAppProperties> apps = properties.getApps();
        return (apps != null && !apps.isEmpty()) ? apps.get(appId.trim()) : null;
    }

    private String resolveDefaultAppId() {
        return StringUtils.hasText(properties.getAppId()) ? properties.getAppId().trim() : "default";
    }

    private String resolveDefaultActiveKeyId() {
        return StringUtils.hasText(properties.getActiveKeyId()) ? properties.getActiveKeyId().trim() : "v1";
    }

    private String resolveAppActiveKeyId(WebProperties.CryptoAppProperties appConfig) {
        if (appConfig != null && StringUtils.hasText(appConfig.getActiveKeyId())) {
            return appConfig.getActiveKeyId().trim();
        }
        return resolveDefaultActiveKeyId();
    }

    private WebProperties.CryptoKeyVersionProperties resolveAndValidateVersion(
            String keyId,
            Map<String, WebProperties.CryptoKeyVersionProperties> keys,
            String activeKeyId) {
        String effectiveKeyId = resolveEffectiveKeyId(keyId, activeKeyId);
        if (keys != null && !keys.isEmpty()) {
            WebProperties.CryptoKeyVersionProperties version = keys.get(effectiveKeyId);
            if (version == null) {
                throw new BusinessException(CommonResultCode.BAD_REQUEST, "未知的加密密钥版本: " + effectiveKeyId);
            }
            if (!version.isEnabled()) {
                throw new BusinessException(CommonResultCode.BAD_REQUEST, "加密密钥版本已过期或停用: " + effectiveKeyId);
            }
            return version;
        }
        if (StringUtils.hasText(keyId) && StringUtils.hasText(activeKeyId) && !activeKeyId.equals(keyId.trim())) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST, "未知或已过期的加密密钥版本: " + keyId);
        }
        return null;
    }

    private String resolveEffectiveKeyId(String keyId, String activeKeyId) {
        if (StringUtils.hasText(keyId)) {
            return keyId.trim();
        }
        return activeKeyId;
    }

    private String extractTopLevelServerPrivateKey(CryptoAlgorithm algorithm) {
        if (algorithm == CryptoAlgorithm.RSA_AES_GCM && StringUtils.hasText(properties.getRsaServerPrivateKey())) {
            return properties.getRsaServerPrivateKey();
        }
        if (algorithm == CryptoAlgorithm.SM2_SM4_GCM && StringUtils.hasText(properties.getSm2ServerPrivateKey())) {
            return properties.getSm2ServerPrivateKey();
        }
        return properties.getServerPrivateKey();
    }

    private String extractTopLevelClientPublicKey(CryptoAlgorithm algorithm) {
        if (algorithm == CryptoAlgorithm.RSA_AES_GCM && StringUtils.hasText(properties.getRsaClientPublicKey())) {
            return properties.getRsaClientPublicKey();
        }
        if (algorithm == CryptoAlgorithm.SM2_SM4_GCM && StringUtils.hasText(properties.getSm2ClientPublicKey())) {
            return properties.getSm2ClientPublicKey();
        }
        return properties.getClientPublicKey();
    }

    private String extractServerPrivateKey(WebProperties.CryptoKeyVersionProperties version, CryptoAlgorithm algorithm) {
        if (algorithm == CryptoAlgorithm.RSA_AES_GCM && StringUtils.hasText(version.getRsaServerPrivateKey())) {
            return version.getRsaServerPrivateKey();
        }
        if (algorithm == CryptoAlgorithm.SM2_SM4_GCM && StringUtils.hasText(version.getSm2ServerPrivateKey())) {
            return version.getSm2ServerPrivateKey();
        }
        return version.getServerPrivateKey();
    }

    private String extractClientPublicKey(WebProperties.CryptoKeyVersionProperties version, CryptoAlgorithm algorithm) {
        if (algorithm == CryptoAlgorithm.RSA_AES_GCM && StringUtils.hasText(version.getRsaClientPublicKey())) {
            return version.getRsaClientPublicKey();
        }
        if (algorithm == CryptoAlgorithm.SM2_SM4_GCM && StringUtils.hasText(version.getSm2ClientPublicKey())) {
            return version.getSm2ClientPublicKey();
        }
        return version.getClientPublicKey();
    }
}
