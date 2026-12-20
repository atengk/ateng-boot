package io.github.atengk.boot.mybatisplus.handler;

import io.github.atengk.boot.core.util.CryptoUtil;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Base64;

/**
 * 数据持久层透明加解密 MyBatis 类型处理器
 * 写入数据库时自动加密为 AES 密文（16 字节随机 IV + 密文组合 Base64），读取时自动透明解密为真实明文
 * 配合 @TableField(typeHandler = EncryptTypeHandler.class) 使用
 *
 * @author Ateng
 * @since 2026-10-16
 */
public class EncryptTypeHandler extends BaseTypeHandler<String> {

    private static final Logger log = LoggerFactory.getLogger(EncryptTypeHandler.class);

    /**
     * 框架自适应派生的 32 字节（256 位）默认安全密钥字节
     */
    private static final byte[] DEFAULT_SECRET_KEY_BYTES;

    static {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            DEFAULT_SECRET_KEY_BYTES = md.digest("io.github.atengk.boot.mybatisplus.crypto.default".getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 摘要算法在当前环境不可用", e);
        }
    }

    /**
     * 密文版本前缀标识（支持未来密钥轮换与平滑解密）
     */
    public static final String CIPHER_PREFIX_V1 = "v1:";

    /**
     * 全局受管 AES 密钥字符串（支持通过 ateng.boot.mybatis-plus.crypto.secret-key 动态注入）
     */
    private static volatile String globalSecretKey;

    /**
     * 预解析并缓存的 16/24/32 字节 AES 密钥数组（杜绝每次读写重复计算 SHA-256）
     */
    private static volatile byte[] cachedSecretKeyBytes = DEFAULT_SECRET_KEY_BYTES;

    /**
     * 全局解密失败快速报错开关（默认 false，支持通过 ateng.boot.mybatis-plus.crypto.fail-on-decrypt-error 注入）
     */
    private static volatile boolean globalFailOnDecryptError = false;

    /**
     * 当前处理器实例的列级解密失败快速报错覆盖配置（null 表示继承全局开关）
     */
    private final Boolean failOnDecryptErrorOverride;

    /**
     * 默认构造器（遵循全局 failOnDecryptError 配置）
     */
    public EncryptTypeHandler() {
        this.failOnDecryptErrorOverride = null;
    }

    /**
     * 受保护构造器（支持列级严格模式处理器显式覆写 failOnDecryptError 策略）
     *
     * @param failOnDecryptError 检测到 v1 前缀密文解密失败时是否快速报错
     */
    protected EncryptTypeHandler(boolean failOnDecryptError) {
        this.failOnDecryptErrorOverride = failOnDecryptError;
    }

    /**
     * 配置全局解密失败快速报错开关
     *
     * @param failOnDecryptError true 时针对 v1 前缀密文解密失败快速抛出 {@link IllegalStateException}；false 时保持 WARN 降级返回原值
     */
    public static void setGlobalFailOnDecryptError(boolean failOnDecryptError) {
        globalFailOnDecryptError = failOnDecryptError;
    }

    /**
     * 获取当前全局解密失败快速报错开关状态
     *
     * @return true 若已开启全局解密失败快速报错
     */
    public static boolean isGlobalFailOnDecryptError() {
        return globalFailOnDecryptError;
    }

    /**
     * 解析当前 TypeHandler 实例实际生效的解密失败快速报错策略
     *
     * @return true 若应快速报错
     */
    protected boolean resolveFailOnDecryptError() {
        return failOnDecryptErrorOverride != null ? failOnDecryptErrorOverride : globalFailOnDecryptError;
    }

    /**
     * 配置全局加解密密钥
     *
     * @param secretKey 密钥字符串；若为 null 或空串则回退至自适应派生默认密钥
     */
    public static void setGlobalSecretKey(String secretKey) {
        if (secretKey == null || secretKey.isBlank()) {
            globalSecretKey = null;
            cachedSecretKeyBytes = DEFAULT_SECRET_KEY_BYTES;
        } else {
            globalSecretKey = secretKey.trim();
            cachedSecretKeyBytes = parseKeyBytes(globalSecretKey);
        }
    }

    /**
     * 获取当前生效的全局密钥字符串
     *
     * @return 密钥字符串
     */
    public static String getGlobalSecretKey() {
        return globalSecretKey;
    }

    @Override
    public void setNonNullParameter(PreparedStatement ps, int i, String parameter, JdbcType jdbcType) throws SQLException {
        ps.setString(i, encrypt(parameter));
    }

    @Override
    public String getNullableResult(ResultSet rs, String columnName) throws SQLException {
        return decrypt(rs.getString(columnName), resolveFailOnDecryptError());
    }

    @Override
    public String getNullableResult(ResultSet rs, int columnIndex) throws SQLException {
        return decrypt(rs.getString(columnIndex), resolveFailOnDecryptError());
    }

    @Override
    public String getNullableResult(CallableStatement cs, int columnIndex) throws SQLException {
        return decrypt(cs.getString(columnIndex), resolveFailOnDecryptError());
    }

    /**
     * 对明文字符串进行 AES 加密
     *
     * @param plaintext 明文字符串
     * @return 带版本前缀的 Base64 组合密文字符串；若明文为 null 或空串则原样返回
     */
    public static String encrypt(String plaintext) {
        if (plaintext == null || plaintext.isEmpty()) {
            return plaintext;
        }
        try {
            byte[] keyBytes = cachedSecretKeyBytes;
            byte[] iv = CryptoUtil.generateIv();
            byte[] plainBytes = plaintext.getBytes(StandardCharsets.UTF_8);
            byte[] cipherBytes = CryptoUtil.encryptCbc(plainBytes, keyBytes, iv);

            // 前置拼接 16 字节 IV 与密文内容
            byte[] combined = new byte[iv.length + cipherBytes.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(cipherBytes, 0, combined, iv.length, cipherBytes.length);
            return CIPHER_PREFIX_V1 + CryptoUtil.encodeBase64(combined);
        } catch (Exception e) {
            log.error("数据持久化加密失败: {}", e.getMessage(), e);
            throw new IllegalStateException("数据持久化加密失败", e);
        }
    }

    /**
     * 基于 HMAC-SHA256 合成初始化向量（SIV）对明文字符串进行确定性 AES-CBC 加密
     * 对相同明文始终生成一致的以 "v1:" 为前缀的密文字符串，支持精确等值检索与 IN 检索；
     * 产出的密文与默认随机 IV 密文 100% 双向解密兼容。
     *
     * @param plaintext 明文字符串
     * @return 带 "v1:" 前缀的 Base64 组合密文字符串；若明文为 null 或空串则原样返回
     */
    public static String encryptDeterministic(String plaintext) {
        if (plaintext == null || plaintext.isEmpty()) {
            return plaintext;
        }
        try {
            byte[] keyBytes = cachedSecretKeyBytes;
            byte[] plainBytes = plaintext.getBytes(StandardCharsets.UTF_8);

            // 基于 HMAC-SHA256(secretKey, plaintext) 截取前 16 字节作为合成初始化向量 (SIV)
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(keyBytes, "HmacSHA256"));
            byte[] hmac = mac.doFinal(plainBytes);
            byte[] siv = Arrays.copyOfRange(hmac, 0, CryptoUtil.DEFAULT_CBC_IV_SIZE);

            byte[] cipherBytes = CryptoUtil.encryptCbc(plainBytes, keyBytes, siv);

            // 前置拼接 16 字节 SIV 与密文内容
            byte[] combined = new byte[siv.length + cipherBytes.length];
            System.arraycopy(siv, 0, combined, 0, siv.length);
            System.arraycopy(cipherBytes, 0, combined, siv.length, cipherBytes.length);
            return CIPHER_PREFIX_V1 + CryptoUtil.encodeBase64(combined);
        } catch (Exception e) {
            log.error("数据确定性持久化加密失败: {}", e.getMessage(), e);
            throw new IllegalStateException("数据确定性持久化加密失败", e);
        }
    }

    /**
     * 对 Base64 组合密文进行 AES 解密（兼容带 v1: 前缀与无前缀历史密文，遵循全局快速报错开关）
     *
     * @param ciphertext 密文字符串
     * @return 解密后的真实明文；若密文为 null 或空串则原样返回
     */
    public static String decrypt(String ciphertext) {
        return decrypt(ciphertext, globalFailOnDecryptError);
    }

    /**
     * 对 Base64 组合密文进行 AES 解密（显式控制 v1 前缀密文解密失败时的快速报错策略）
     *
     * @param ciphertext         密文字符串
     * @param failOnDecryptError true 时检测到带 "v1:" 前缀的密文发生 Base64 非法、截断或 AES 解密异常立即抛出 {@link IllegalStateException}；
     *                           false 时按历史兼容策略 WARN 降级返回原值
     * @return 解密后的真实明文；若密文为 null、空串或无 "v1:" 前缀的合法历史明文则安全原样返回
     */
    public static String decrypt(String ciphertext, boolean failOnDecryptError) {
        if (ciphertext == null || ciphertext.isEmpty()) {
            return ciphertext;
        }
        boolean hasV1Prefix = ciphertext.startsWith(CIPHER_PREFIX_V1);
        String rawCiphertext = hasV1Prefix ? ciphertext.substring(CIPHER_PREFIX_V1.length()) : ciphertext;

        byte[] combined;
        try {
            combined = CryptoUtil.decodeBase64(rawCiphertext);
        } catch (Exception e) {
            if (failOnDecryptError && hasV1Prefix) {
                throw new IllegalStateException(
                        "数据持久化密文解密失败：检测到 v1 密文前缀但 Base64 格式非法（可能存在密文损坏）", e);
            }
            log.warn("密文解密失败或数据为明文，安全回退至原始值: {}", e.getMessage());
            return ciphertext;
        }

        if (combined == null || combined.length <= CryptoUtil.DEFAULT_CBC_IV_SIZE) {
            if (failOnDecryptError && hasV1Prefix) {
                throw new IllegalStateException(
                        "数据持久化密文解密失败：检测到 v1 密文前缀但密文载荷长度不足（可能发生截断或损坏）");
            }
            // 无 v1 前缀且长度不足 IV 长度，判定为历史未加密数据，安全原样返回
            return ciphertext;
        }

        try {
            byte[] iv = Arrays.copyOfRange(combined, 0, CryptoUtil.DEFAULT_CBC_IV_SIZE);
            byte[] cipherBytes = Arrays.copyOfRange(combined, CryptoUtil.DEFAULT_CBC_IV_SIZE, combined.length);
            byte[] keyBytes = cachedSecretKeyBytes;
            byte[] decrypted = CryptoUtil.decryptCbc(cipherBytes, keyBytes, iv);
            if (failOnDecryptError && hasV1Prefix) {
                return StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(decrypted))
                        .toString();
            }
            return new String(decrypted, StandardCharsets.UTF_8);
        } catch (Exception e) {
            if (failOnDecryptError && hasV1Prefix) {
                throw new IllegalStateException(
                        "数据持久化密文解密失败：检测到 v1 密文前缀但 AES 解密异常（请检查 ateng.boot.mybatis-plus.crypto.secret-key 配置是否跨节点一致或密文是否损坏）",
                        e);
            }
            // 历史明文数据或非标准密文解密失败时做防御性降级，记录日志并返回原值，杜绝系统崩溃
            log.warn("密文解密失败或数据为明文，安全回退至原始值: {}", e.getMessage());
            return ciphertext;
        }
    }

    /**
     * 获取当前生效的 16/24/32 字节 AES 密钥数组
     *
     * @return 16/24/32 字节数组
     */
    public static byte[] resolveKeyBytes() {
        return cachedSecretKeyBytes;
    }

    private static byte[] parseKeyBytes(String key) {
        if (key == null || key.isBlank()) {
            return DEFAULT_SECRET_KEY_BYTES;
        }
        byte[] bytes = key.getBytes(StandardCharsets.UTF_8);
        if (bytes.length == 16 || bytes.length == 24 || bytes.length == 32) {
            return bytes;
        }

        // 尝试 Base64 解码校验
        try {
            byte[] decoded = Base64.getDecoder().decode(key);
            if (decoded.length == 16 || decoded.length == 24 || decoded.length == 32) {
                return decoded;
            }
        } catch (IllegalArgumentException ignored) {
            // 忽略非 Base64 格式
        }

        // 自适应哈希派生：使用 SHA-256 计算 32 字节哈希值
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return md.digest(bytes);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 摘要算法在当前环境不可用", e);
        }
    }
}
