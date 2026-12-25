package io.github.atengk.boot.core.util;

import javax.crypto.Cipher;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.Key;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.interfaces.RSAKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.PSSParameterSpec;
import java.security.spec.RSAPublicKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 纯 JDK 17 原生 RSA 非对称加解密与数字签名原语工具类
 * 统一提供 2048/3072/4096 位密钥生成、X.509/PKCS#8 密钥解析与 PEM 编解码、
 * 单块 {@code RSA-OAEP-SHA256}（显式 {@code MGF1-SHA256}）加解密及 {@code SHA256withRSA} / {@code RSASSA-PSS} 签验
 *
 * @author Ateng
 * @since 2026-11-27
 */
public final class RsaUtil {

    public static final String ALGORITHM_RSA = "RSA";
    public static final String TRANSFORMATION_OAEP_SHA256 = "RSA/ECB/OAEPWithSHA-256AndMGF1Padding";
    public static final String SIGN_ALGORITHM_SHA256 = "SHA256withRSA";
    public static final String SIGN_ALGORITHM_PSS = "RSASSA-PSS";
    public static final int DEFAULT_KEY_SIZE = 2048;
    public static final int MIN_KEY_SIZE = 2048;
    public static final int MAX_KEY_SIZE = 8192;
    public static final int OAEP_SHA256_OVERHEAD = 66;
    public static final String JWK_KTY_RSA = "RSA";
    public static final String JWK_USE_SIG = "sig";
    public static final String JWK_ALG_RS256 = "RS256";

    private static final int MAX_KEY_TEXT_LENGTH = 16_384;
    private static final int MAX_JWK_FIELD_LENGTH = 2_048;
    private static final BigInteger MIN_PUBLIC_EXPONENT = BigInteger.valueOf(3);

    private static final Base64.Encoder BASE64_URL_ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder BASE64_URL_DECODER = Base64.getUrlDecoder();
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final OAEPParameterSpec OAEP_SHA256_SPEC = new OAEPParameterSpec(
            "SHA-256",
            "MGF1",
            MGF1ParameterSpec.SHA256,
            PSource.PSpecified.DEFAULT
    );
    private static final PSSParameterSpec PSS_SHA256_SPEC = new PSSParameterSpec(
            "SHA-256",
            "MGF1",
            MGF1ParameterSpec.SHA256,
            32,
            1
    );

    private RsaUtil() {
    }

    /**
     * 生成默认 2048 位 RSA 密钥对
     *
     * @return RSA 密钥对
     */
    public static KeyPair generateKeyPair() {
        return generateKeyPair(DEFAULT_KEY_SIZE);
    }

    /**
     * 生成指定位长的 RSA 密钥对
     *
     * @param keySize 密钥位长，仅支持 2048、3072 或 4096
     * @return RSA 密钥对
     * @throws IllegalArgumentException {@code keySize} 不在允许列表时抛出
     */
    public static KeyPair generateKeyPair(int keySize) {
        if (keySize != 2048 && keySize != 3072 && keySize != 4096) {
            throw new IllegalArgumentException("RSA 密钥位长必须为 2048、3072 或 4096，实际入参: " + keySize);
        }
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance(ALGORITHM_RSA);
            generator.initialize(keySize, SECURE_RANDOM);
            return generator.generateKeyPair();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("当前 JDK 环境不支持 RSA 算法", e);
        }
    }

    /**
     * 将 RSA 公钥编码为 X.509 Base64 字符串
     *
     * @param publicKey RSA 公钥
     * @return Base64 编码公钥；入参为 {@code null} 时返回 {@code null}
     */
    public static String encodePublicKeyBase64(PublicKey publicKey) {
        if (publicKey == null) {
            return null;
        }
        return Base64.getEncoder().encodeToString(publicKey.getEncoded());
    }

    /**
     * 将 RSA 私钥编码为 PKCS#8 Base64 字符串（内部瞬态编码字节清零）
     *
     * @param privateKey RSA 私钥
     * @return Base64 编码私钥；入参为 {@code null} 时返回 {@code null}
     */
    public static String encodePrivateKeyBase64(PrivateKey privateKey) {
        if (privateKey == null) {
            return null;
        }
        byte[] encoded = privateKey.getEncoded();
        try {
            return Base64.getEncoder().encodeToString(encoded);
        } finally {
            if (encoded != null) {
                Arrays.fill(encoded, (byte) 0);
            }
        }
    }

    /**
     * 将 RSA 公钥编码为标准 X.509 PEM 格式（64 字符换行）
     *
     * @param publicKey RSA 公钥
     * @return PEM 格式公钥；入参为 {@code null} 时返回 {@code null}
     */
    public static String encodePublicKeyToPem(PublicKey publicKey) {
        if (publicKey == null) {
            return null;
        }
        return formatAsPem("PUBLIC KEY", encodePublicKeyBase64(publicKey));
    }

    /**
     * 将 RSA 私钥编码为标准 PKCS#8 PEM 格式（64 字符换行，内部瞬态编码字节清零）
     *
     * @param privateKey RSA 私钥
     * @return PEM 格式私钥；入参为 {@code null} 时返回 {@code null}
     */
    public static String encodePrivateKeyToPem(PrivateKey privateKey) {
        if (privateKey == null) {
            return null;
        }
        byte[] encoded = privateKey.getEncoded();
        try {
            String base64 = Base64.getEncoder().encodeToString(encoded);
            return formatAsPem("PRIVATE KEY", base64);
        } finally {
            if (encoded != null) {
                Arrays.fill(encoded, (byte) 0);
            }
        }
    }

    /**
     * 解析 PEM 或 Base64 编码的 X.509 RSA 公钥
     *
     * @param publicKeyStr X.509 PEM 或 Base64 公钥字符串
     * @return RSA {@link PublicKey}
     * @throws IllegalArgumentException 公钥为空或格式非法时抛出
     */
    public static PublicKey parsePublicKey(String publicKeyStr) {
        if (publicKeyStr == null || publicKeyStr.isBlank()) {
            throw new IllegalArgumentException("RSA 公钥不能为空");
        }
        if (publicKeyStr.length() > MAX_KEY_TEXT_LENGTH) {
            throw new IllegalArgumentException("RSA 公钥文本长度超出安全上限");
        }
        String clean = cleanKeyString(publicKeyStr, "PUBLIC KEY");
        byte[] keyBytes;
        try {
            keyBytes = Base64.getDecoder().decode(clean);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("RSA 公钥 Base64 格式非法", e);
        }
        return parsePublicKey(keyBytes);
    }

    /**
     * 解析 X.509 DER 二进制编码的 RSA 公钥（严格校验模数位长在 [2048, 8192] 与合法奇数公钥指数）
     *
     * @param x509DerBytes X.509 DER 字节数组
     * @return RSA {@link PublicKey}
     * @throws IllegalArgumentException 字节数组为空、密钥强度不合规或结构非法时抛出
     */
    public static PublicKey parsePublicKey(byte[] x509DerBytes) {
        if (x509DerBytes == null || x509DerBytes.length == 0) {
            throw new IllegalArgumentException("RSA 公钥 DER 字节数组不能为空");
        }
        if (x509DerBytes.length > MAX_KEY_TEXT_LENGTH) {
            throw new IllegalArgumentException("RSA 公钥 DER 字节长度超出安全上限");
        }
        try {
            X509EncodedKeySpec spec = new X509EncodedKeySpec(x509DerBytes);
            PublicKey key = KeyFactory.getInstance(ALGORITHM_RSA).generatePublic(spec);
            validateRsaKey(key);
            return key;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("RSA X.509 公钥解析失败", e);
        }
    }

    /**
     * 解析 PEM 或 Base64 编码的 PKCS#8 RSA 私钥（暂不支持传统 PKCS#1，检测到将明确报错指引转换）
     *
     * @param privateKeyStr PKCS#8 PEM 或 Base64 私钥字符串
     * @return RSA {@link PrivateKey}
     * @throws IllegalArgumentException 私钥为空、为传统 PKCS#1、密钥强度不合规或格式非法时抛出
     */
    public static PrivateKey parsePrivateKey(String privateKeyStr) {
        if (privateKeyStr == null || privateKeyStr.isBlank()) {
            throw new IllegalArgumentException("RSA 私钥不能为空");
        }
        if (privateKeyStr.length() > MAX_KEY_TEXT_LENGTH) {
            throw new IllegalArgumentException("RSA 私钥文本长度超出安全上限");
        }
        boolean hasPkcs1Header = privateKeyStr.contains("BEGIN RSA PRIVATE KEY");
        String clean = cleanKeyString(privateKeyStr, "PRIVATE KEY");
        byte[] keyBytes;
        try {
            keyBytes = Base64.getDecoder().decode(clean);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("RSA 私钥 Base64 格式非法", e);
        }
        try {
            return parsePrivateKey(keyBytes);
        } catch (IllegalArgumentException e) {
            if (hasPkcs1Header) {
                throw new IllegalArgumentException(
                        "检测到传统 OpenSSL PKCS#1 RSA 私钥，请先转换为 PKCS#8 格式（如 openssl pkcs8 -topk8 -nocrypt）",
                        e
                );
            }
            throw e;
        } finally {
            Arrays.fill(keyBytes, (byte) 0);
        }
    }

    /**
     * 解析 PKCS#8 DER 二进制编码的 RSA 私钥（严格校验模数位长在 [2048, 8192]）
     *
     * @param pkcs8DerBytes PKCS#8 DER 字节数组
     * @return RSA {@link PrivateKey}
     * @throws IllegalArgumentException 字节数组为空、密钥强度不合规或非合法 PKCS#8 格式时抛出
     */
    public static PrivateKey parsePrivateKey(byte[] pkcs8DerBytes) {
        if (pkcs8DerBytes == null || pkcs8DerBytes.length == 0) {
            throw new IllegalArgumentException("RSA 私钥 DER 字节数组不能为空");
        }
        if (pkcs8DerBytes.length > MAX_KEY_TEXT_LENGTH) {
            throw new IllegalArgumentException("RSA 私钥 DER 字节长度超出安全上限");
        }
        try {
            PKCS8EncodedKeySpec spec = new PKCS8EncodedKeySpec(pkcs8DerBytes);
            PrivateKey key = KeyFactory.getInstance(ALGORITHM_RSA).generatePrivate(spec);
            validateRsaKey(key);
            return key;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("RSA PKCS#8 私钥解析失败", e);
        }
    }

    /**
     * 获取 RSA-OAEP-SHA256 单块允许加密的最大明文字节长度（{@code keyBytes - 66}）
     *
     * @param key RSA 公钥或私钥
     * @return 单块最大明文字节长度
     */
    public static int getOaepMaxPlaintextBytes(Key key) {
        int keyBytes = getKeyLengthBytes(key);
        int maxPlain = keyBytes - OAEP_SHA256_OVERHEAD;
        if (maxPlain <= 0) {
            throw new IllegalArgumentException("RSA 密钥长度过短，无法支持 OAEP-SHA256 填充");
        }
        return maxPlain;
    }

    /**
     * 使用 RSA-OAEP-SHA256（显式 {@code MGF1-SHA256}）对单块明文字节加密
     *
     * @param plaintext 明文字节数组（长度不能超过 {@code keyBytes - 66}）
     * @param publicKey RSA 公钥
     * @return 密文字节数组
     * @throws IllegalArgumentException 明文或公钥为 null、或明文超出单块上限时抛出
     * @throws IllegalStateException    加密运算失败时抛出
     */
    public static byte[] encryptOaep(byte[] plaintext, PublicKey publicKey) {
        if (plaintext == null) {
            throw new IllegalArgumentException("RSA 待加密明文不能为 null");
        }
        if (publicKey == null) {
            throw new IllegalArgumentException("RSA 加密公钥不能为 null");
        }
        int maxPlainBytes = getOaepMaxPlaintextBytes(publicKey);
        if (plaintext.length > maxPlainBytes) {
            throw new IllegalArgumentException(
                    "RSA-OAEP-SHA256 单块明文长度超出上限 (" + maxPlainBytes + " 字节)，实际: " + plaintext.length);
        }
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION_OAEP_SHA256);
            cipher.init(Cipher.ENCRYPT_MODE, publicKey, OAEP_SHA256_SPEC);
            return cipher.doFinal(plaintext);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("RSA-OAEP 加密执行失败", e);
        }
    }

    /**
     * 使用 RSA-OAEP-SHA256（显式 {@code MGF1-SHA256}）对单块明文字节加密
     *
     * @param plaintext    明文字节数组
     * @param publicKeyStr X.509 PEM 或 Base64 公钥字符串
     * @return 密文字节数组
     */
    public static byte[] encryptOaep(byte[] plaintext, String publicKeyStr) {
        return encryptOaep(plaintext, parsePublicKey(publicKeyStr));
    }

    /**
     * 使用 RSA-OAEP-SHA256 加密 UTF-8 字符串并返回标准 Base64 密文
     *
     * @param plaintext    明文字符串（UTF-8）
     * @param publicKeyStr X.509 PEM 或 Base64 公钥字符串
     * @return 标准 Base64 编码密文
     */
    public static String encryptOaepBase64(String plaintext, String publicKeyStr) {
        if (plaintext == null) {
            throw new IllegalArgumentException("RSA 待加密明文不能为 null");
        }
        byte[] plainBytes = plaintext.getBytes(StandardCharsets.UTF_8);
        try {
            byte[] cipherBytes = encryptOaep(plainBytes, parsePublicKey(publicKeyStr));
            return Base64.getEncoder().encodeToString(cipherBytes);
        } finally {
            Arrays.fill(plainBytes, (byte) 0);
        }
    }

    /**
     * 使用 RSA-OAEP-SHA256（显式 {@code MGF1-SHA256}）对单块密文字节解密
     *
     * @param ciphertext 密文字节数组
     * @param privateKey RSA 私钥
     * @return 解密后的明文字节数组
     * @throws IllegalArgumentException 密文或私钥为空时抛出
     * @throws IllegalStateException    解密或填充校验失败时抛出（保留原始 cause）
     */
    public static byte[] decryptOaep(byte[] ciphertext, PrivateKey privateKey) {
        if (ciphertext == null || ciphertext.length == 0) {
            throw new IllegalArgumentException("RSA 待解密密文不能为空");
        }
        if (privateKey == null) {
            throw new IllegalArgumentException("RSA 解密私钥不能为 null");
        }
        int keyBytes = getKeyLengthBytes(privateKey);
        if (ciphertext.length != keyBytes) {
            throw new IllegalArgumentException(
                    "RSA-OAEP 单块密文长度必须等于密钥字节长度 (" + keyBytes + " 字节)，实际: " + ciphertext.length);
        }
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION_OAEP_SHA256);
            cipher.init(Cipher.DECRYPT_MODE, privateKey, OAEP_SHA256_SPEC);
            return cipher.doFinal(ciphertext);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("RSA-OAEP 解密执行失败", e);
        }
    }

    /**
     * 使用 RSA-OAEP-SHA256（显式 {@code MGF1-SHA256}）对单块密文字节解密
     *
     * @param ciphertext    密文字节数组
     * @param privateKeyStr PKCS#8 PEM 或 Base64 私钥字符串
     * @return 解密后的明文字节数组
     */
    public static byte[] decryptOaep(byte[] ciphertext, String privateKeyStr) {
        return decryptOaep(ciphertext, parsePrivateKey(privateKeyStr));
    }

    /**
     * 使用 RSA-OAEP-SHA256 解密 Base64 编码密文并返回 UTF-8 明文字符串
     *
     * @param ciphertextBase64 Base64 编码密文
     * @param privateKeyStr    PKCS#8 PEM 或 Base64 私钥字符串
     * @return UTF-8 明文字符串
     */
    public static String decryptOaepBase64(String ciphertextBase64, String privateKeyStr) {
        if (ciphertextBase64 == null || ciphertextBase64.isBlank()) {
            throw new IllegalArgumentException("RSA Base64 密文不能为空");
        }
        byte[] cipherBytes;
        try {
            cipherBytes = Base64.getDecoder().decode(ciphertextBase64.replaceAll("\\s+", ""));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("RSA 密文 Base64 格式非法", e);
        }
        byte[] plainBytes = decryptOaep(cipherBytes, parsePrivateKey(privateKeyStr));
        try {
            return new String(plainBytes, StandardCharsets.UTF_8);
        } finally {
            Arrays.fill(plainBytes, (byte) 0);
        }
    }

    /**
     * 使用 {@code SHA256withRSA} 对字节数组生成数字签名
     *
     * @param data       待签名数据
     * @param privateKey RSA 私钥
     * @return 签名字节数组
     */
    public static byte[] signSha256(byte[] data, PrivateKey privateKey) {
        return signInternal(SIGN_ALGORITHM_SHA256, null, data, privateKey);
    }

    /**
     * 使用 {@code SHA256withRSA} 对字符串生成 Base64 数字签名
     *
     * @param data          待签名文本（UTF-8）
     * @param privateKeyStr PKCS#8 PEM 或 Base64 私钥
     * @return Base64 编码签名
     */
    public static String signSha256Base64(String data, String privateKeyStr) {
        if (data == null) {
            throw new IllegalArgumentException("待签名文本不能为 null");
        }
        return Base64.getEncoder().encodeToString(
                signSha256(data.getBytes(StandardCharsets.UTF_8), parsePrivateKey(privateKeyStr))
        );
    }

    /**
     * 使用 {@code SHA256withRSA} 验签
     *
     * @param data      原文数据
     * @param signature 签名字节数组
     * @param publicKey RSA 公钥
     * @return 验签通过返回 {@code true}；参数为空或校验失败安全返回 {@code false}
     */
    public static boolean verifySha256(byte[] data, byte[] signature, PublicKey publicKey) {
        return verifyInternal(SIGN_ALGORITHM_SHA256, null, data, signature, publicKey);
    }

    /**
     * 使用 {@code SHA256withRSA} 对 Base64 签名执行验签
     *
     * @param data            原文文本（UTF-8）
     * @param signatureBase64 Base64 签名
     * @param publicKeyStr    X.509 PEM 或 Base64 公钥
     * @return 验签通过返回 {@code true}；入参非法或验签失败安全返回 {@code false}
     */
    public static boolean verifySha256Base64(String data, String signatureBase64, String publicKeyStr) {
        return verifyBase64Internal(SIGN_ALGORITHM_SHA256, null, data, signatureBase64, publicKeyStr);
    }

    /**
     * 使用 {@code RSASSA-PSS}（SHA-256 / MGF1-SHA256 / saltLen=32）生成数字签名
     *
     * @param data       待签名数据
     * @param privateKey RSA 私钥
     * @return 签名字节数组
     */
    public static byte[] signPss(byte[] data, PrivateKey privateKey) {
        return signInternal(SIGN_ALGORITHM_PSS, PSS_SHA256_SPEC, data, privateKey);
    }

    /**
     * 使用 {@code RSASSA-PSS}（SHA-256 / MGF1-SHA256 / saltLen=32）生成 Base64 数字签名
     *
     * @param data          待签名文本（UTF-8）
     * @param privateKeyStr PKCS#8 PEM 或 Base64 私钥
     * @return Base64 编码签名
     */
    public static String signPssBase64(String data, String privateKeyStr) {
        if (data == null) {
            throw new IllegalArgumentException("待签名文本不能为 null");
        }
        return Base64.getEncoder().encodeToString(
                signPss(data.getBytes(StandardCharsets.UTF_8), parsePrivateKey(privateKeyStr))
        );
    }

    /**
     * 使用 {@code RSASSA-PSS}（SHA-256 / MGF1-SHA256 / saltLen=32）验签
     *
     * @param data      原文数据
     * @param signature 签名字节数组
     * @param publicKey RSA 公钥
     * @return 验签通过返回 {@code true}；参数为空或校验失败安全返回 {@code false}
     */
    public static boolean verifyPss(byte[] data, byte[] signature, PublicKey publicKey) {
        return verifyInternal(SIGN_ALGORITHM_PSS, PSS_SHA256_SPEC, data, signature, publicKey);
    }

    /**
     * 使用 {@code RSASSA-PSS}（SHA-256 / MGF1-SHA256 / saltLen=32）对 Base64 签名执行验签
     *
     * @param data            原文文本（UTF-8）
     * @param signatureBase64 Base64 签名
     * @param publicKeyStr    X.509 PEM 或 Base64 公钥
     * @return 验签通过返回 {@code true}；入参非法或验签失败安全返回 {@code false}
     */
    public static boolean verifyPssBase64(String data, String signatureBase64, String publicKeyStr) {
        return verifyBase64Internal(SIGN_ALGORITHM_PSS, PSS_SHA256_SPEC, data, signatureBase64, publicKeyStr);
    }

    /**
     * 将非负 {@link BigInteger} 转换为无符号大端序（Unsigned Big-Endian）字节数组
     * 当最高位为 1 时，{@link BigInteger#toByteArray()} 会前置 {@code 0x00} 符号字节；
     * 本方法严格剥离多余前导 {@code 0x00} 字节以符合 RFC 7518 JWA {@code Base64urlUInt} 规范，并对 {@code 0} 保留单字节 {@code {0}}
     *
     * @param value 非负大整数
     * @return 无符号大端序字节数组
     * @throws IllegalArgumentException 入参为 {@code null} 或负数时抛出
     */
    public static byte[] toUnsignedBigEndianBytes(BigInteger value) {
        if (value == null) {
            throw new IllegalArgumentException("大整数值不能为 null");
        }
        if (value.signum() < 0) {
            throw new IllegalArgumentException("RSA JWK 无符号整数字段不能为负数");
        }
        byte[] bytes = value.toByteArray();
        if (bytes.length > 1 && bytes[0] == 0x00) {
            return Arrays.copyOfRange(bytes, 1, bytes.length);
        }
        return bytes;
    }

    /**
     * 将非负 {@link BigInteger} 按 RFC 7518 {@code Base64urlUInt} 规则编码为无填充 Base64URL 字符串
     *
     * @param value 非负大整数
     * @return 无 padding 的 Base64URL 字符串
     * @throws IllegalArgumentException 入参为 {@code null} 或负数时抛出
     */
    public static String encodeBase64UrlUInt(BigInteger value) {
        return BASE64_URL_ENCODER.encodeToString(toUnsignedBigEndianBytes(value));
    }

    /**
     * 提取 RSA 公钥模数 {@code n} 的无符号大端序 Base64URL（无 padding）编码
     *
     * @param publicKey RSA 公钥
     * @return 模数 {@code n} 的 Base64URL 字符串
     * @throws IllegalArgumentException 公钥为 {@code null} 时抛出
     */
    public static String encodeModulusBase64Url(RSAPublicKey publicKey) {
        if (publicKey == null) {
            throw new IllegalArgumentException("RSA 公钥不能为 null");
        }
        return encodeBase64UrlUInt(publicKey.getModulus());
    }

    /**
     * 提取 RSA 公钥指数 {@code e} 的无符号大端序 Base64URL（无 padding）编码
     *
     * @param publicKey RSA 公钥
     * @return 公钥指数 {@code e} 的 Base64URL 字符串
     * @throws IllegalArgumentException 公钥为 {@code null} 时抛出
     */
    public static String encodeExponentBase64Url(RSAPublicKey publicKey) {
        if (publicKey == null) {
            throw new IllegalArgumentException("RSA 公钥不能为 null");
        }
        return encodeBase64UrlUInt(publicKey.getPublicExponent());
    }

    /**
     * 严格遵循 RFC 7638 Section 3.1 计算 RSA 公钥的 SHA-256 JWK Thumbprint（常用于标准 {@code kid} 指纹）
     * 按规范字典序序列化 {@code {"e":"...","kty":"RSA","n":"..."}} 为 UTF-8 字节后计算 SHA-256 并编码为无 padding Base64URL
     *
     * @param publicKey RSA 公钥
     * @return 43 位无 padding Base64URL SHA-256 Thumbprint
     * @throws IllegalArgumentException 公钥为 {@code null} 时抛出
     */
    public static String computeJwkThumbprint(RSAPublicKey publicKey) {
        if (publicKey == null) {
            throw new IllegalArgumentException("RSA 公钥不能为 null");
        }
        String n = encodeModulusBase64Url(publicKey);
        String e = encodeExponentBase64Url(publicKey);
        String canonicalJson = "{\"e\":\"" + e + "\",\"kty\":\"" + JWK_KTY_RSA + "\",\"n\":\"" + n + "\"}";
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonicalJson.getBytes(StandardCharsets.UTF_8));
            return BASE64_URL_ENCODER.encodeToString(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("当前 JDK 环境不支持 SHA-256 算法", ex);
        }
    }

    /**
     * 严格遵循 RFC 7638 计算通用 {@link PublicKey}（必须为 {@link RSAPublicKey}）的 SHA-256 JWK Thumbprint
     *
     * @param publicKey RSA 公钥
     * @return Base64URL SHA-256 Thumbprint
     * @throws IllegalArgumentException 公钥为 {@code null} 或非 {@link RSAPublicKey} 时抛出
     */
    public static String computeJwkThumbprint(PublicKey publicKey) {
        if (!(publicKey instanceof RSAPublicKey rsaPublicKey)) {
            throw new IllegalArgumentException("仅支持 RSAPublicKey 计算 RSA JWK Thumbprint");
        }
        return computeJwkThumbprint(rsaPublicKey);
    }

    /**
     * 将 RSA 公钥导出为标准 RSA JWK 只读映射字典
     * 默认包含：{@code kty="RSA"}, {@code use="sig"}, {@code alg="RS256"}, {@code kid=RFC 7638 Thumbprint}, {@code n}, {@code e}
     *
     * @param publicKey RSA 公钥
     * @return 不可变标准 RSA JWK 属性字典
     */
    public static Map<String, Object> toJwkMap(RSAPublicKey publicKey) {
        return toJwkMap(publicKey, null, JWK_USE_SIG, JWK_ALG_RS256);
    }

    /**
     * 将通用 {@link PublicKey}（必须为 {@link RSAPublicKey}）导出为标准 RSA JWK 只读映射字典
     *
     * @param publicKey RSA 公钥
     * @return 不可变标准 RSA JWK 属性字典
     * @throws IllegalArgumentException 公钥为 {@code null} 或非 {@link RSAPublicKey} 时抛出
     */
    public static Map<String, Object> toJwkMap(PublicKey publicKey) {
        if (!(publicKey instanceof RSAPublicKey rsaPublicKey)) {
            throw new IllegalArgumentException("仅支持 RSAPublicKey 导出为 RSA JWK");
        }
        return toJwkMap(rsaPublicKey);
    }

    /**
     * 将 RSA 公钥导出为自定义元数据参数的标准 RSA JWK 只读映射字典
     *
     * @param publicKey RSA 公钥（非 null）
     * @param kid       可选自定义密钥 ID；为空或空白时自动回退计算 RFC 7638 Thumbprint
     * @param use       可选用途标识（如 {@code "sig"}、{@code "enc"}；为空或空白时省略）
     * @param alg       可选算法标识（如 {@code "RS256"}、{@code "PS256"}；为空或空白时省略）
     * @return 不可变标准 RSA JWK 属性字典
     * @throws IllegalArgumentException {@code publicKey} 为 {@code null} 时抛出
     */
    public static Map<String, Object> toJwkMap(RSAPublicKey publicKey, String kid, String use, String alg) {
        if (publicKey == null) {
            throw new IllegalArgumentException("RSA 公钥不能为 null");
        }
        String effectiveKid = (kid != null && !kid.isBlank()) ? kid.trim() : computeJwkThumbprint(publicKey);
        Map<String, Object> jwk = new LinkedHashMap<>(6);
        jwk.put("kty", JWK_KTY_RSA);
        if (use != null && !use.isBlank()) {
            jwk.put("use", use.trim());
        }
        if (alg != null && !alg.isBlank()) {
            jwk.put("alg", alg.trim());
        }
        jwk.put("kid", effectiveKid);
        jwk.put("n", encodeModulusBase64Url(publicKey));
        jwk.put("e", encodeExponentBase64Url(publicKey));
        return Collections.unmodifiableMap(jwk);
    }

    /**
     * 从标准 RSA 公钥 JWK Map 对称解析还原 {@link RSAPublicKey}
     * 校验 {@code kty == "RSA"} 与无符号大端序 Base64URL {@code n}/{@code e} 参数合法性
     *
     * @param jwk RSA 公钥 JWK 字典
     * @return 还原的 {@link RSAPublicKey}
     * @throws IllegalArgumentException JWK 为空、类型不为 RSA 或参数解码失败时抛出
     */
    public static RSAPublicKey parsePublicKeyFromJwk(Map<String, ?> jwk) {
        if (jwk == null || jwk.isEmpty()) {
            throw new IllegalArgumentException("RSA JWK Map 不能为空");
        }
        Object kty = jwk.get("kty");
        if (!JWK_KTY_RSA.equals(kty)) {
            throw new IllegalArgumentException("JWK kty 必须为 RSA，实际值: " + kty);
        }
        BigInteger modulus = decodeBase64UrlUIntField(jwk, "n");
        BigInteger exponent = decodeBase64UrlUIntField(jwk, "e");
        if (modulus.signum() <= 0 || exponent.signum() <= 0) {
            throw new IllegalArgumentException("RSA JWK 模数 n 与指数 e 必须为正整数");
        }
        try {
            PublicKey key = KeyFactory.getInstance(ALGORITHM_RSA)
                    .generatePublic(new RSAPublicKeySpec(modulus, exponent));
            if (!(key instanceof RSAPublicKey rsaPublicKey)) {
                throw new IllegalArgumentException("无法构造标准 RSAPublicKey");
            }
            validateRsaKey(rsaPublicKey);
            return rsaPublicKey;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("从 JWK 解析 RSA 公钥失败", e);
        }
    }

    private static BigInteger decodeBase64UrlUIntField(Map<String, ?> jwk, String field) {
        Object raw = jwk.get(field);
        if (!(raw instanceof String str) || str.isBlank()) {
            throw new IllegalArgumentException("RSA JWK 缺少合法字符串字段: " + field);
        }
        String trimmed = str.trim();
        if (trimmed.length() > MAX_JWK_FIELD_LENGTH) {
            throw new IllegalArgumentException("RSA JWK 字段长度超出安全上限: " + field);
        }
        if (trimmed.indexOf('=') >= 0) {
            throw new IllegalArgumentException("RSA JWK Base64urlUInt 字段不允许包含 '=' 填充字符: " + field);
        }
        byte[] bytes;
        try {
            bytes = BASE64_URL_DECODER.decode(trimmed);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("RSA JWK 字段 Base64URL 格式非法: " + field, e);
        }
        if (bytes.length == 0) {
            throw new IllegalArgumentException("RSA JWK 字段解码字节为空: " + field);
        }
        if (bytes.length > 1 && bytes[0] == 0x00) {
            throw new IllegalArgumentException("RSA JWK Base64urlUInt 字段不允许包含冗余前导零字节: " + field);
        }
        return new BigInteger(1, bytes);
    }

    private static byte[] signInternal(String algorithm, PSSParameterSpec pssSpec, byte[] data, PrivateKey privateKey) {
        if (data == null) {
            throw new IllegalArgumentException("待签名数据不能为 null");
        }
        if (privateKey == null) {
            throw new IllegalArgumentException("RSA 签名私钥不能为 null");
        }
        validateRsaKey(privateKey);
        try {
            Signature signer = Signature.getInstance(algorithm);
            if (pssSpec != null) {
                signer.setParameter(pssSpec);
            }
            signer.initSign(privateKey);
            signer.update(data);
            return signer.sign();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("RSA 数字签名计算失败", e);
        }
    }

    private static boolean verifyInternal(String algorithm, PSSParameterSpec pssSpec,
                                          byte[] data, byte[] signature, PublicKey publicKey) {
        if (data == null || signature == null || signature.length == 0 || publicKey == null) {
            return false;
        }
        try {
            validateRsaKey(publicKey);
            Signature verifier = Signature.getInstance(algorithm);
            if (pssSpec != null) {
                verifier.setParameter(pssSpec);
            }
            verifier.initVerify(publicKey);
            verifier.update(data);
            return verifier.verify(signature);
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean verifyBase64Internal(String algorithm, PSSParameterSpec pssSpec,
                                                String data, String signatureBase64, String publicKeyStr) {
        if (data == null || signatureBase64 == null || signatureBase64.isBlank()
                || publicKeyStr == null || publicKeyStr.isBlank()) {
            return false;
        }
        try {
            PublicKey publicKey = parsePublicKey(publicKeyStr);
            byte[] sigBytes = Base64.getDecoder().decode(signatureBase64.replaceAll("\\s+", ""));
            return verifyInternal(algorithm, pssSpec, data.getBytes(StandardCharsets.UTF_8), sigBytes, publicKey);
        } catch (Exception e) {
            return false;
        }
    }

    private static void validateRsaKey(Key key) {
        if (!(key instanceof RSAKey rsaKey)) {
            throw new IllegalArgumentException("非 RSA 密钥类型，无法通过安全参数校验");
        }
        BigInteger modulus = rsaKey.getModulus();
        if (modulus == null || modulus.signum() <= 0) {
            throw new IllegalArgumentException("RSA 模数 n 非法");
        }
        int bitLength = modulus.bitLength();
        if (bitLength < MIN_KEY_SIZE || bitLength > MAX_KEY_SIZE) {
            throw new IllegalArgumentException(
                    "RSA 密钥模数位长必须在 [" + MIN_KEY_SIZE + ", " + MAX_KEY_SIZE + "] 范围内，实际为: " + bitLength);
        }
        if (key instanceof RSAPublicKey rsaPublicKey) {
            BigInteger exponent = rsaPublicKey.getPublicExponent();
            if (exponent == null
                    || exponent.compareTo(MIN_PUBLIC_EXPONENT) < 0
                    || !exponent.testBit(0)
                    || exponent.compareTo(modulus) >= 0) {
                throw new IllegalArgumentException("RSA 公钥指数 e 非法：必须为大于等于 3 且小于模数 n 的奇数");
            }
        }
    }

    private static int getKeyLengthBytes(Key key) {
        validateRsaKey(key);
        RSAKey rsaKey = (RSAKey) key;
        return (rsaKey.getModulus().bitLength() + 7) / 8;
    }

    private static String cleanKeyString(String keyStr, String type) {
        return keyStr
                .replace("-----BEGIN RSA " + type + "-----", "")
                .replace("-----END RSA " + type + "-----", "")
                .replace("-----BEGIN " + type + "-----", "")
                .replace("-----END " + type + "-----", "")
                .replaceAll("\\s+", "");
    }

    private static String formatAsPem(String type, String base64) {
        StringBuilder sb = new StringBuilder(base64.length() + 64);
        sb.append("-----BEGIN ").append(type).append("-----\n");
        for (int i = 0; i < base64.length(); i += 64) {
            int end = Math.min(i + 64, base64.length());
            sb.append(base64, i, end).append('\n');
        }
        sb.append("-----END ").append(type).append("-----");
        return sb.toString();
    }
}
