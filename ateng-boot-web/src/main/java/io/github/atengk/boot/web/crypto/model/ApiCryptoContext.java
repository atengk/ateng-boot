package io.github.atengk.boot.web.crypto.model;

import io.github.atengk.boot.web.crypto.enums.CryptoAlgorithm;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Objects;

/**
 * API 传输层加解密单次执行上下文契约
 *
 * @author Ateng
 * @since 2026-11-27
 */
public final class ApiCryptoContext {

    private final CryptoAlgorithm algorithm;
    private final String appId;
    private final String keyId;
    private final String key;
    private final byte[] aad;

    public ApiCryptoContext(CryptoAlgorithm algorithm, String appId, String keyId, String key, byte[] aad) {
        this.algorithm = Objects.requireNonNull(algorithm, "CryptoAlgorithm must not be null");
        this.appId = appId != null ? appId : "";
        this.keyId = keyId != null ? keyId : "";
        this.key = key;
        this.aad = aad != null ? aad.clone() : null;
    }

    public CryptoAlgorithm getAlgorithm() {
        return algorithm;
    }

    public String getAppId() {
        return appId;
    }

    public String getKeyId() {
        return keyId;
    }

    public String getKey() {
        return key;
    }

    public byte[] getAad() {
        return aad != null ? aad.clone() : null;
    }

    /**
     * 按统一规范拼装 AEAD 附加认证数据 AAD（{@code appId|keyId|algorithm}）
     *
     * @param appId     应用标识
     * @param keyId     密钥版本标识
     * @param algorithm 加解密算法
     * @return UTF-8 编码的 AAD 字节数组
     */
    public static byte[] buildStandardAad(String appId, String keyId, CryptoAlgorithm algorithm) {
        String safeAppId = appId != null ? appId : "";
        String safeKeyId = keyId != null ? keyId : "";
        String safeAlg = algorithm != null ? algorithm.name() : "";
        return (safeAppId + "|" + safeKeyId + "|" + safeAlg).getBytes(StandardCharsets.UTF_8);
    }

    /**
     * 按严格定长前缀规范拼装高安全 AEAD 附加认证数据 AAD，彻底消除 {@code |} 分隔符碰撞、跨接口密文移植及跨方向密文反射面
     * <p>
     * 规范编码格式（UTF-8）：
     * {@code v2:<len>:<direction>;<len>:<METHOD>;<len>:<uri>;<len>:<appId>;<len>:<keyId>;<len>:<algorithm>;}
     * 其中 {@code <len>} 为各字段 UTF-8 字节长度（十进制整数），具备严格双射无歧义特性。
     *
     * @param direction 传输方向标识（{@code "REQ"} 表示入站请求，{@code "RESP"} 表示出站响应）
     * @param method    HTTP 请求方法（统一按 {@link Locale#ROOT} 规整为大写）
     * @param uri       归一化后的请求路径 URI
     * @param appId     应用标识
     * @param keyId     密钥版本标识
     * @param algorithm 加解密算法套件
     * @return UTF-8 编码的严格 AAD 字节数组
     */
    public static byte[] buildStrictAad(String direction,
                                        String method,
                                        String uri,
                                        String appId,
                                        String keyId,
                                        CryptoAlgorithm algorithm) {
        String safeDirection = direction != null ? direction.toUpperCase(Locale.ROOT) : "";
        String safeMethod = method != null ? method.toUpperCase(Locale.ROOT) : "";
        String safeUri = uri != null ? uri : "";
        String safeAppId = appId != null ? appId : "";
        String safeKeyId = keyId != null ? keyId : "";
        String safeAlg = algorithm != null ? algorithm.name() : "";

        StringBuilder sb = new StringBuilder(128);
        sb.append("v2:");
        appendLengthPrefixed(sb, safeDirection);
        appendLengthPrefixed(sb, safeMethod);
        appendLengthPrefixed(sb, safeUri);
        appendLengthPrefixed(sb, safeAppId);
        appendLengthPrefixed(sb, safeKeyId);
        appendLengthPrefixed(sb, safeAlg);
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static void appendLengthPrefixed(StringBuilder sb, String value) {
        int byteLen = value.getBytes(StandardCharsets.UTF_8).length;
        sb.append(byteLen).append(':').append(value).append(';');
    }
}
