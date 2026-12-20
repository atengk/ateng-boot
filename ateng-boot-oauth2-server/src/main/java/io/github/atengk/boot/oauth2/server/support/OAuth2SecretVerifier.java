package io.github.atengk.boot.oauth2.server.support;

import cn.dev33.satoken.secure.BCrypt;
import io.github.atengk.boot.core.util.CryptoUtil;
import io.github.atengk.boot.core.util.PasswordUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.util.ClassUtils;

/**
 * 客户端秘钥密码学核验工具
 * 优先支持 Core {@link PasswordUtil}（{@code {pbkdf2}} / {@code $pbkdf2-sha256$}）与可选 Sa-Token {@code {bcrypt}}，
 * 兼容显式 {@code {noop}} 本地测试明文前缀（恒定时间比对）；未携带合法格式前缀的存储串一律 Fail-Closed 拒绝
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Slf4j
public final class OAuth2SecretVerifier {

    public static final String PREFIX_PBKDF2 = "{pbkdf2}";
    public static final String PREFIX_BCRYPT = "{bcrypt}";
    public static final String PREFIX_NOOP = "{noop}";
    private static final String PBKDF2_HASH_HEADER = "$" + PasswordUtil.PREFIX_PBKDF2_SHA256 + "$";
    private static final boolean SATOKEN_BCRYPT_PRESENT = ClassUtils.isPresent(
            "cn.dev33.satoken.secure.BCrypt",
            OAuth2SecretVerifier.class.getClassLoader()
    );

    private OAuth2SecretVerifier() {
    }

    /**
     * 判断配置秘钥是否使用了显式不安全测试前缀 {@code {noop}}
     *
     * @param encodedSecret 已配置的秘钥文本
     * @return true 表示为 {noop} 明文前缀
     */
    public static boolean isNoopEncoded(String encodedSecret) {
        return encodedSecret != null && encodedSecret.startsWith(PREFIX_NOOP);
    }

    /**
     * 核验原始客户端秘钥与持久化秘钥表达是否匹配
     *
     * @param rawSecret     请求携带的原始明文秘钥
     * @param encodedSecret 注册存储的哈希或显式编码秘钥
     * @return 匹配返回 {@code true}；格式非法、缺失或校验失败安全返回 {@code false}
     */
    public static boolean matches(String rawSecret, String encodedSecret) {
        if (rawSecret == null || rawSecret.isEmpty() || encodedSecret == null || encodedSecret.isBlank()) {
            return false;
        }
        if (encodedSecret.startsWith(PREFIX_PBKDF2)) {
            String hash = encodedSecret.substring(PREFIX_PBKDF2.length());
            return PasswordUtil.matches(rawSecret, hash);
        }
        if (encodedSecret.startsWith(PBKDF2_HASH_HEADER)) {
            return PasswordUtil.matches(rawSecret, encodedSecret);
        }
        if (encodedSecret.startsWith(PREFIX_BCRYPT)) {
            return checkBcrypt(rawSecret, encodedSecret.substring(PREFIX_BCRYPT.length()));
        }
        if (isBareBcrypt(encodedSecret)) {
            return checkBcrypt(rawSecret, encodedSecret);
        }
        if (encodedSecret.startsWith(PREFIX_NOOP)) {
            String plain = encodedSecret.substring(PREFIX_NOOP.length());
            if (plain.isEmpty()) {
                return false;
            }
            return CryptoUtil.constantTimeEquals(plain, rawSecret);
        }
        log.warn("检测到未携带受支持算法前缀的客户端秘钥配置，已按 Fail-Closed 拒绝核验");
        return false;
    }

    private static boolean isBareBcrypt(String value) {
        return value.startsWith("$2a$") || value.startsWith("$2b$") || value.startsWith("$2y$");
    }

    private static boolean checkBcrypt(String rawSecret, String bcryptHash) {
        if (bcryptHash == null || bcryptHash.isBlank()) {
            return false;
        }
        if (!SATOKEN_BCRYPT_PRESENT) {
            log.warn("配置了 {bcrypt} 客户端秘钥但类路径缺少 Sa-Token BCrypt 支持，已拒绝认证");
            return false;
        }
        try {
            return SaTokenBcryptBridge.checkpw(rawSecret, bcryptHash);
        } catch (Exception ex) {
            log.warn("BCrypt 客户端秘钥校验格式异常: {}", ex.getMessage());
            return false;
        }
    }

    private static final class SaTokenBcryptBridge {
        private static boolean checkpw(String rawSecret, String bcryptHash) {
            return BCrypt.checkpw(rawSecret, bcryptHash);
        }
    }
}
