package io.github.atengk.boot.web.sign.model;

import io.github.atengk.boot.web.sign.enums.SignAlgorithm;
import lombok.Builder;
import lombok.Getter;
import org.springframework.util.StringUtils;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 开放平台 API 签名应用主体认证与授权凭证模型（由 {@link io.github.atengk.boot.web.sign.spi.SignKeyProvider#getPrincipal(String)} 返回）
 * <p>
 * 全不可变设计：承载应用启停状态、有效期、主备轮换密钥（对称与分算法非对称）、来源 IP/CIDR 白名单、
 * 授权 Scope 集合以及多租户/机器账号上下文透传契约。
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Getter
@Builder
public class SignAppPrincipal {

    /**
     * 签名应用唯一标识
     */
    private final String appId;

    /**
     * 应用启用状态（默认 true；false 时入站验签触发 403 FORBIDDEN 拒绝）
     */
    @Builder.Default
    private final boolean enabled = true;

    /**
     * 凭证过期时间（null 表示永不过期；当前时间到达或超过该时间点时触发 403 FORBIDDEN 拒绝）
     */
    private final Instant expiresAt;

    /**
     * 对称签名算法（如 HMAC-SHA256）主密钥（用于入站验签与出站加签）
     */
    private final String secretKey;

    /**
     * 对称签名算法平滑轮换次密钥（仅用于入站兜底验签，绝不用于出站加签）
     */
    private final String secondarySecretKey;

    /**
     * 通用非对称公钥（当未配置具体算法专属公钥时作为入站主验签密钥回退）
     */
    private final String publicKey;

    /**
     * 通用非对称平滑轮换次公钥（仅用于入站兜底验签）
     */
    private final String secondaryPublicKey;

    /**
     * 通用非对称私钥（当未配置具体算法专属私钥时作为出站加签密钥回退）
     */
    private final String privateKey;

    /**
     * RSA 专属入站主公钥（Base64 X.509 / PEM）
     */
    private final String rsaPublicKey;

    /**
     * RSA 专属平滑轮换次公钥（仅用于入站兜底验签）
     */
    private final String secondaryRsaPublicKey;

    /**
     * RSA 专属出站私钥（Base64 PKCS8 / PEM）
     */
    private final String rsaPrivateKey;

    /**
     * SM2 专属入站主公钥（Hex / Base64）
     */
    private final String sm2PublicKey;

    /**
     * SM2 专属平滑轮换次公钥（仅用于入站兜底验签）
     */
    private final String secondarySm2PublicKey;

    /**
     * SM2 专属出站私钥（Hex / Base64）
     */
    private final String sm2PrivateKey;

    /**
     * 允许访问的客户端来源 IP 或 CIDR 白名单集合（构造期深拷贝只读快照，空集合表示不限制来源 IP）
     */
    private final Set<String> allowedIps;

    /**
     * 当前应用被授予的开放接口 Scope 权限集合（构造期深拷贝只读快照，支持 {@code *} 全通配及 {@code prefix:*} 冒号前缀通配）
     */
    private final Set<String> scopes;

    /**
     * 绑定的默认租户 ID（非空白时在请求执行期间强制注入 {@link io.github.atengk.boot.core.context.TenantContextHolder}）
     */
    private final String tenantId;

    /**
     * 绑定的机器/系统账号 ID（仅在调用方 {@link io.github.atengk.boot.core.context.UserContextHolder} 当前为空白时自动补全）
     */
    private final String userId;

    /**
     * 绑定的机器/系统账号名称（可选；当 {@code userId} 未配置时作为用户上下文补全回退）
     */
    private final String userName;

    /**
     * 获取只读来源 IP 白名单集合
     *
     * @return 不可变 IP/CIDR 集合（永不为 null）
     */
    public Set<String> getAllowedIps() {
        return allowedIps == null ? Collections.emptySet() : allowedIps;
    }

    /**
     * 获取只读授权 Scope 集合
     *
     * @return 不可变 Scope 集合（永不为 null）
     */
    public Set<String> getScopes() {
        return scopes == null ? Collections.emptySet() : scopes;
    }

    /**
     * 判断当前凭证在指定时间点是否已过期
     *
     * @param now 参考当前时间（null 时不判定为过期）
     * @return {@code true} 表示已过期
     */
    public boolean isExpired(Instant now) {
        return expiresAt != null && now != null && !now.isBefore(expiresAt);
    }

    /**
     * 解析指定算法下的入站主验签密钥（优先分算法专属配置，其次回退通用公钥）
     *
     * @param algorithm 生效签名算法
     * @return 主验签密钥，未配置返回 null
     */
    public String resolvePrimaryVerifyKey(SignAlgorithm algorithm) {
        return resolveByAlgorithm(algorithm, rsaPublicKey, sm2PublicKey, publicKey, secretKey);
    }

    /**
     * 解析指定算法下的入站平滑轮换次验签密钥
     *
     * @param algorithm 生效签名算法
     * @return 次验签密钥，未配置返回 null
     */
    public String resolveSecondaryVerifyKey(SignAlgorithm algorithm) {
        return resolveByAlgorithm(algorithm, secondaryRsaPublicKey, secondarySm2PublicKey, secondaryPublicKey, secondarySecretKey);
    }

    /**
     * 按主密钥优先、次密钥兜底顺序收集去重后的候选入站验签密钥列表
     *
     * @param algorithm 生效签名算法
     * @return 非空白候选验签密钥列表
     */
    public List<String> resolveCandidateVerifyKeys(SignAlgorithm algorithm) {
        Set<String> keys = new LinkedHashSet<>();
        String primary = resolvePrimaryVerifyKey(algorithm);
        if (StringUtils.hasText(primary)) {
            keys.add(primary);
        }
        String secondary = resolveSecondaryVerifyKey(algorithm);
        if (StringUtils.hasText(secondary)) {
            keys.add(secondary);
        }
        return new ArrayList<>(keys);
    }

    /**
     * 解析指定算法下的出站加签密钥（始终只取主密钥，绝不降级使用次密钥）
     *
     * @param algorithm 生效签名算法
     * @return 出站加签密钥，未配置返回 null
     */
    public String resolveSignKey(SignAlgorithm algorithm) {
        return resolveByAlgorithm(algorithm, rsaPrivateKey, sm2PrivateKey, privateKey, secretKey);
    }

    private String resolveByAlgorithm(SignAlgorithm algorithm,
                                      String rsaKey,
                                      String sm2Key,
                                      String genericAsymmetricKey,
                                      String hmacKey) {
        if (algorithm == SignAlgorithm.RSA) {
            return firstNonBlank(rsaKey, genericAsymmetricKey);
        }
        if (algorithm == SignAlgorithm.SM2) {
            return firstNonBlank(sm2Key, genericAsymmetricKey);
        }
        return hmacKey;
    }

    private static String firstNonBlank(String primary, String fallback) {
        if (StringUtils.hasText(primary)) {
            return primary;
        }
        return StringUtils.hasText(fallback) ? fallback : null;
    }

    private static Set<String> immutableSetCopy(Collection<String> source) {
        if (source == null || source.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> copy = new LinkedHashSet<>(source.size());
        for (String item : source) {
            if (StringUtils.hasText(item)) {
                copy.add(item.trim());
            }
        }
        return copy.isEmpty() ? Collections.emptySet() : Collections.unmodifiableSet(copy);
    }

    /**
     * 构造期集合深拷贝扩展，确保 {@code allowedIps} 与 {@code scopes} 与外部入参集合彻底隔离
     */
    public static class SignAppPrincipalBuilder {

        /**
         * 深拷贝设置允许的客户端 IP/CIDR 白名单集合
         *
         * @param allowedIps 客户端 IP/CIDR 集合
         * @return Builder 实例
         */
        public SignAppPrincipalBuilder allowedIps(Set<String> allowedIps) {
            this.allowedIps = immutableSetCopy(allowedIps);
            return this;
        }

        /**
         * 深拷贝设置授权 Scope 集合
         *
         * @param scopes Scope 权限集合
         * @return Builder 实例
         */
        public SignAppPrincipalBuilder scopes(Set<String> scopes) {
            this.scopes = immutableSetCopy(scopes);
            return this;
        }
    }
}
