package io.github.atengk.boot.core.util;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Base64;
import java.util.Locale;
import java.util.Objects;

/**
 * 纯 JDK 17 原生安全散列消息认证码（HMAC）工具类
 * 提供标准 HMAC-SHA256、HMAC-SHA512、HMAC-SHA1、HMAC-MD5 与纯 JDK 原生国密 HmacSM3 密钥加签，
 * 并内置基于 {@link CryptoUtil#constantTimeEquals} 的恒定时间安全比对防侧信道时序攻击
 *
 * @author Ateng
 * @since 2026-10-27
 */
public final class HmacUtil {

    public static final String HMAC_SHA256 = "HmacSHA256";
    public static final String HMAC_SHA512 = "HmacSHA512";
    public static final String HMAC_SHA1 = "HmacSHA1";
    public static final String HMAC_MD5 = "HmacMD5";
    public static final String HMAC_SM3 = "HmacSM3";

    private static final int SM3_BLOCK_SIZE = 64;
    private static final byte SM3_IPAD = 0x36;
    private static final byte SM3_OPAD = 0x5c;

    private HmacUtil() {
    }

    /**
     * 基于指定算法对数据进行 HMAC 加签
     *
     * @param algorithm HMAC 算法名称（如 HmacSHA256、HmacSHA512、HmacSHA1、HmacMD5、HmacSM3）
     * @param data      待签名源数据
     * @param key       签名密钥字节数组
     * @return 签名结果字节数组
     */
    public static byte[] hmac(String algorithm, byte[] data, byte[] key) {
        Objects.requireNonNull(algorithm, "HMAC 算法 algorithm 不能为 null");
        if (HMAC_SM3.equalsIgnoreCase(algorithm)) {
            return hmacSm3(data, key);
        }
        Objects.requireNonNull(data, "待签名数据 data 不能为 null");
        Objects.requireNonNull(key, "签名密钥 key 不能为 null");
        try {
            Mac mac = Mac.getInstance(algorithm);
            SecretKeySpec secretKeySpec = new SecretKeySpec(key, algorithm);
            mac.init(secretKeySpec);
            return mac.doFinal(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException("HMAC 签名计算失败", e);
        }
    }

    /**
     * 使用 HMAC-SHA256 算法生成签名
     *
     * @param data 待签名源数据
     * @param key  签名密钥字节数组
     * @return 签名字节数组
     */
    public static byte[] hmacSha256(byte[] data, byte[] key) {
        return hmac(HMAC_SHA256, data, key);
    }

    /**
     * 使用 HMAC-SHA256 算法生成十六进制小写格式签名字符串
     *
     * @param data 待签名源数据
     * @param key  签名密钥字节数组
     * @return 64 位十六进制签名字符串
     */
    public static String hmacSha256Hex(byte[] data, byte[] key) {
        return HexUtil.encodeHex(hmacSha256(data, key));
    }

    /**
     * 使用 HMAC-SHA256 算法生成十六进制小写格式签名字符串
     *
     * @param data 待签名文本（UTF-8）
     * @param key  签名密钥文本（UTF-8）
     * @return 64 位十六进制签名字符串
     */
    public static String hmacSha256Hex(String data, String key) {
        Objects.requireNonNull(data, "待签名文本 data 不能为 null");
        Objects.requireNonNull(key, "签名密钥文本 key 不能为 null");
        byte[] keyBytes = key.getBytes(StandardCharsets.UTF_8);
        try {
            return hmacSha256Hex(data.getBytes(StandardCharsets.UTF_8), keyBytes);
        } finally {
            Arrays.fill(keyBytes, (byte) 0);
        }
    }

    /**
     * 使用 HMAC-SHA256 算法生成 Base64 格式签名字符串
     *
     * @param data 待签名源数据
     * @param key  签名密钥字节数组
     * @return Base64 编码签名字符串
     */
    public static String hmacSha256Base64(byte[] data, byte[] key) {
        return Base64.getEncoder().encodeToString(hmacSha256(data, key));
    }

    /**
     * 使用 HMAC-SHA256 算法生成 Base64 格式签名字符串
     *
     * @param data 待签名文本（UTF-8）
     * @param key  签名密钥文本（UTF-8）
     * @return Base64 编码签名字符串
     */
    public static String hmacSha256Base64(String data, String key) {
        Objects.requireNonNull(data, "待签名文本 data 不能为 null");
        Objects.requireNonNull(key, "签名密钥文本 key 不能为 null");
        byte[] keyBytes = key.getBytes(StandardCharsets.UTF_8);
        try {
            return hmacSha256Base64(data.getBytes(StandardCharsets.UTF_8), keyBytes);
        } finally {
            Arrays.fill(keyBytes, (byte) 0);
        }
    }

    /**
     * 使用 HMAC-SHA512 算法生成签名
     *
     * @param data 待签名源数据
     * @param key  签名密钥字节数组
     * @return 64 字节签名字节数组
     * @throws IllegalArgumentException {@code data} 为 {@code null} 或 {@code key} 为空时抛出
     * @throws IllegalStateException    HMAC-SHA512 算法初始化或运算失败时抛出（保留原始 {@code cause}）
     */
    public static byte[] hmacSha512(byte[] data, byte[] key) {
        if (data == null) {
            throw new IllegalArgumentException("待签名数据 data 不能为 null");
        }
        if (key == null || key.length == 0) {
            throw new IllegalArgumentException("HMAC 签名密钥不能为空");
        }
        try {
            Mac mac = Mac.getInstance(HMAC_SHA512);
            SecretKeySpec secretKeySpec = new SecretKeySpec(key, HMAC_SHA512);
            mac.init(secretKeySpec);
            return mac.doFinal(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA512 签名计算失败", e);
        }
    }

    /**
     * 使用 HMAC-SHA512 算法生成十六进制小写格式签名字符串
     *
     * @param data 待签名源数据
     * @param key  签名密钥字节数组
     * @return 128 位十六进制签名字符串
     */
    public static String hmacSha512Hex(byte[] data, byte[] key) {
        return HexUtil.encodeHex(hmacSha512(data, key));
    }

    /**
     * 使用 HMAC-SHA512 算法生成十六进制小写格式签名字符串
     *
     * @param data 待签名文本（UTF-8）
     * @param key  签名密钥文本（UTF-8，不能为空）
     * @return 128 位十六进制签名字符串
     * @throws IllegalArgumentException {@code data} 为 {@code null} 或 {@code key} 为空时抛出
     * @throws IllegalStateException    签名计算失败时抛出
     */
    public static String hmacSha512Hex(String data, String key) {
        if (data == null) {
            throw new IllegalArgumentException("待签名文本 data 不能为 null");
        }
        if (key == null || key.isEmpty()) {
            throw new IllegalArgumentException("HMAC 签名密钥文本 key 不能为空");
        }
        byte[] keyBytes = key.getBytes(StandardCharsets.UTF_8);
        try {
            return hmacSha512Hex(data.getBytes(StandardCharsets.UTF_8), keyBytes);
        } finally {
            Arrays.fill(keyBytes, (byte) 0);
        }
    }

    /**
     * 使用 HMAC-SHA512 算法生成 Base64 格式签名字符串
     *
     * @param data 待签名源数据
     * @param key  签名密钥字节数组
     * @return Base64 编码签名字符串
     */
    public static String hmacSha512Base64(byte[] data, byte[] key) {
        return Base64.getEncoder().encodeToString(hmacSha512(data, key));
    }

    /**
     * 使用 HMAC-SHA512 算法生成 Base64 格式签名字符串
     *
     * @param data 待签名文本（UTF-8）
     * @param key  签名密钥文本（UTF-8，不能为空）
     * @return Base64 编码签名字符串
     * @throws IllegalArgumentException {@code data} 为 {@code null} 或 {@code key} 为空时抛出
     * @throws IllegalStateException    签名计算失败时抛出
     */
    public static String hmacSha512Base64(String data, String key) {
        if (data == null) {
            throw new IllegalArgumentException("待签名文本 data 不能为 null");
        }
        if (key == null || key.isEmpty()) {
            throw new IllegalArgumentException("HMAC 签名密钥文本 key 不能为空");
        }
        byte[] keyBytes = key.getBytes(StandardCharsets.UTF_8);
        try {
            return hmacSha512Base64(data.getBytes(StandardCharsets.UTF_8), keyBytes);
        } finally {
            Arrays.fill(keyBytes, (byte) 0);
        }
    }

    /**
     * 使用 HMAC-SHA1 算法生成签名
     * <p>
     * <b>安全提示：</b>仅用于兼容存量协议（如 TOTP/OAuth 1.0），新协议请优先选用 {@link #hmacSha256} 或 {@link #hmacSm3}。
     *
     * @param data 待签名源数据
     * @param key  签名密钥字节数组
     * @return 签名字节数组
     */
    public static byte[] hmacSha1(byte[] data, byte[] key) {
        return hmac(HMAC_SHA1, data, key);
    }

    /**
     * 使用 HMAC-SHA1 算法生成十六进制小写格式签名字符串
     *
     * @param data 待签名源数据
     * @param key  签名密钥字节数组
     * @return 40 位十六进制签名字符串
     */
    public static String hmacSha1Hex(byte[] data, byte[] key) {
        return HexUtil.encodeHex(hmacSha1(data, key));
    }

    /**
     * 使用 HMAC-SHA1 算法生成十六进制小写格式签名字符串
     *
     * @param data 待签名文本（UTF-8）
     * @param key  签名密钥文本（UTF-8）
     * @return 40 位十六进制签名字符串
     */
    public static String hmacSha1Hex(String data, String key) {
        Objects.requireNonNull(data, "待签名文本 data 不能为 null");
        Objects.requireNonNull(key, "签名密钥文本 key 不能为 null");
        byte[] keyBytes = key.getBytes(StandardCharsets.UTF_8);
        try {
            return hmacSha1Hex(data.getBytes(StandardCharsets.UTF_8), keyBytes);
        } finally {
            Arrays.fill(keyBytes, (byte) 0);
        }
    }

    /**
     * 使用 HMAC-SHA1 算法生成 Base64 格式签名字符串
     *
     * @param data 待签名源数据
     * @param key  签名密钥字节数组
     * @return Base64 编码签名字符串
     */
    public static String hmacSha1Base64(byte[] data, byte[] key) {
        return Base64.getEncoder().encodeToString(hmacSha1(data, key));
    }

    /**
     * 使用 HMAC-SHA1 算法生成 Base64 格式签名字符串
     *
     * @param data 待签名文本（UTF-8）
     * @param key  签名密钥文本（UTF-8）
     * @return Base64 编码签名字符串
     */
    public static String hmacSha1Base64(String data, String key) {
        Objects.requireNonNull(data, "待签名文本 data 不能为 null");
        Objects.requireNonNull(key, "签名密钥文本 key 不能为 null");
        byte[] keyBytes = key.getBytes(StandardCharsets.UTF_8);
        try {
            return hmacSha1Base64(data.getBytes(StandardCharsets.UTF_8), keyBytes);
        } finally {
            Arrays.fill(keyBytes, (byte) 0);
        }
    }

    /**
     * 使用 HMAC-MD5 算法生成签名
     * <p>
     * <b>安全提示：</b>MD5 属历史弱散列算法，仅用于兼容遗留接口，新协议请优先选用 {@link #hmacSha256} 或 {@link #hmacSm3}。
     *
     * @param data 待签名源数据
     * @param key  签名密钥字节数组
     * @return 签名字节数组
     */
    public static byte[] hmacMd5(byte[] data, byte[] key) {
        return hmac(HMAC_MD5, data, key);
    }

    /**
     * 使用 HMAC-MD5 算法生成十六进制小写格式签名字符串
     *
     * @param data 待签名源数据
     * @param key  签名密钥字节数组
     * @return 32 位十六进制签名字符串
     */
    public static String hmacMd5Hex(byte[] data, byte[] key) {
        return HexUtil.encodeHex(hmacMd5(data, key));
    }

    /**
     * 使用 HMAC-MD5 算法生成十六进制小写格式签名字符串
     *
     * @param data 待签名文本（UTF-8）
     * @param key  签名密钥文本（UTF-8）
     * @return 32 位十六进制签名字符串
     */
    public static String hmacMd5Hex(String data, String key) {
        Objects.requireNonNull(data, "待签名文本 data 不能为 null");
        Objects.requireNonNull(key, "签名密钥文本 key 不能为 null");
        byte[] keyBytes = key.getBytes(StandardCharsets.UTF_8);
        try {
            return hmacMd5Hex(data.getBytes(StandardCharsets.UTF_8), keyBytes);
        } finally {
            Arrays.fill(keyBytes, (byte) 0);
        }
    }

    /**
     * 使用 HMAC-MD5 算法生成 Base64 格式签名字符串
     *
     * @param data 待签名源数据
     * @param key  签名密钥字节数组
     * @return Base64 编码签名字符串
     */
    public static String hmacMd5Base64(byte[] data, byte[] key) {
        return Base64.getEncoder().encodeToString(hmacMd5(data, key));
    }

    /**
     * 使用 HMAC-MD5 算法生成 Base64 格式签名字符串
     *
     * @param data 待签名文本（UTF-8）
     * @param key  签名密钥文本（UTF-8）
     * @return Base64 编码签名字符串
     */
    public static String hmacMd5Base64(String data, String key) {
        Objects.requireNonNull(data, "待签名文本 data 不能为 null");
        Objects.requireNonNull(key, "签名密钥文本 key 不能为 null");
        byte[] keyBytes = key.getBytes(StandardCharsets.UTF_8);
        try {
            return hmacMd5Base64(data.getBytes(StandardCharsets.UTF_8), keyBytes);
        } finally {
            Arrays.fill(keyBytes, (byte) 0);
        }
    }

    // ==================== 纯 JDK 原生国密 HmacSM3 (RFC 2104) ====================

    /**
     * 使用纯原生国密 HmacSM3 算法生成签名（基于 RFC 2104，分组长度 64 字节）
     * 当密钥长度超过 64 字节时，自动通过 {@link DigestUtil#sm3(byte[])} 压缩至 32 字节后再做零填充
     *
     * @param data 待签名源数据
     * @param key  签名密钥字节数组（非空）
     * @return 32 字节 HmacSM3 签名
     */
    public static byte[] hmacSm3(byte[] data, byte[] key) {
        BusinessAssert.notNull(data, "HmacSM3 待签名数据 data 不能为 null");
        BusinessAssert.isTrue(key != null && key.length > 0, "HmacSM3 签名密钥 key 不能为空");
        byte[] compressedKey = null;
        byte[] normalizedKey = key;
        if (key.length > SM3_BLOCK_SIZE) {
            compressedKey = DigestUtil.sm3(key);
            normalizedKey = compressedKey;
        }
        byte[] kIpad = new byte[SM3_BLOCK_SIZE];
        byte[] kOpad = new byte[SM3_BLOCK_SIZE];
        byte[] innerHash = null;
        try {
            for (int i = 0; i < SM3_BLOCK_SIZE; i++) {
                byte keyByte = (i < normalizedKey.length) ? normalizedKey[i] : 0;
                kIpad[i] = (byte) (keyByte ^ SM3_IPAD);
                kOpad[i] = (byte) (keyByte ^ SM3_OPAD);
            }
            innerHash = DigestUtil.sm3(kIpad, data);
            return DigestUtil.sm3(kOpad, innerHash);
        } finally {
            Arrays.fill(kIpad, (byte) 0);
            Arrays.fill(kOpad, (byte) 0);
            if (innerHash != null) {
                Arrays.fill(innerHash, (byte) 0);
            }
            if (compressedKey != null) {
                Arrays.fill(compressedKey, (byte) 0);
            }
        }
    }

    /**
     * 使用纯原生国密 HmacSM3 算法生成签名字节数组（UTF-8）
     *
     * @param data 待签名文本（UTF-8）
     * @param key  签名密钥文本（UTF-8，非空）
     * @return 32 字节 HmacSM3 签名
     */
    public static byte[] hmacSm3(String data, String key) {
        BusinessAssert.notNull(data, "HmacSM3 待签名文本 data 不能为 null");
        BusinessAssert.isTrue(key != null && !key.isEmpty(), "HmacSM3 签名密钥文本 key 不能为空");
        byte[] keyBytes = key.getBytes(StandardCharsets.UTF_8);
        try {
            return hmacSm3(data.getBytes(StandardCharsets.UTF_8), keyBytes);
        } finally {
            Arrays.fill(keyBytes, (byte) 0);
        }
    }

    /**
     * 使用纯原生国密 HmacSM3 算法生成 64 位小写十六进制签名字符串
     *
     * @param data 待签名源数据
     * @param key  签名密钥字节数组
     * @return 64 位小写十六进制签名字符串
     */
    public static String hmacSm3Hex(byte[] data, byte[] key) {
        return HexUtil.encodeHex(hmacSm3(data, key));
    }

    /**
     * 使用纯原生国密 HmacSM3 算法生成 64 位小写十六进制签名字符串
     *
     * @param data 待签名文本（UTF-8）
     * @param key  签名密钥文本（UTF-8）
     * @return 64 位小写十六进制签名字符串
     */
    public static String hmacSm3Hex(String data, String key) {
        return HexUtil.encodeHex(hmacSm3(data, key));
    }

    /**
     * 使用纯原生国密 HmacSM3 算法生成 Base64 编码签名字符串
     *
     * @param data 待签名源数据
     * @param key  签名密钥字节数组
     * @return Base64 编码签名字符串
     */
    public static String hmacSm3Base64(byte[] data, byte[] key) {
        return Base64.getEncoder().encodeToString(hmacSm3(data, key));
    }

    /**
     * 使用纯原生国密 HmacSM3 算法生成 Base64 编码签名字符串
     *
     * @param data 待签名文本（UTF-8）
     * @param key  签名密钥文本（UTF-8）
     * @return Base64 编码签名字符串
     */
    public static String hmacSm3Base64(String data, String key) {
        return Base64.getEncoder().encodeToString(hmacSm3(data, key));
    }

    /**
     * 恒定时间安全比对两个字节数组（防侧信道时序攻击）
     *
     * @param expected 预期签名
     * @param actual   实际签名
     * @return 若完全一致返回 true，任一为 null 或内容不匹配返回 false
     */
    public static boolean verify(byte[] expected, byte[] actual) {
        return CryptoUtil.constantTimeEquals(expected, actual);
    }

    /**
     * 恒定时间安全比对两个十六进制签名字符串（基于 {@link Locale#ROOT} 规整大小写）
     *
     * @param expectedHex 预期十六进制签名
     * @param actualHex   实际十六进制签名
     * @return 若完全一致返回 true
     */
    public static boolean verifyHex(String expectedHex, String actualHex) {
        if (expectedHex == null || actualHex == null) {
            return false;
        }
        return verify(
                expectedHex.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8),
                actualHex.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8)
        );
    }

    /**
     * 恒定时间安全比对两个 Base64 签名字符串
     *
     * @param expectedBase64 预期 Base64 签名
     * @param actualBase64   实际 Base64 签名
     * @return 若完全一致返回 true
     */
    public static boolean verifyBase64(String expectedBase64, String actualBase64) {
        if (expectedBase64 == null || actualBase64 == null) {
            return false;
        }
        return verify(
                expectedBase64.getBytes(StandardCharsets.UTF_8),
                actualBase64.getBytes(StandardCharsets.UTF_8)
        );
    }
}
