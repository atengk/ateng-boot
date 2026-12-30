package io.github.atengk.boot.web.sign.util;

import io.github.atengk.boot.core.util.DigestUtil;
import io.github.atengk.boot.web.sign.enums.SignCanonicalVersion;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * API 加签验签标准化待签串工具类
 * 严格对齐金融级统一拼装协议，消解排版空格与参数乱序引起的签名哈希漂移；
 * 同时支持 V1（兼容基线）与 V2（绑定 {@code appId} 且对 Query 键值执行 RFC 3986 编码防边界碰撞）双协议版本
 *
 * @author Ateng
 * @since 2026-10-16
 */
public final class SignCanonicalUtil {

    private static final char[] UPPER_HEX = "0123456789ABCDEF".toCharArray();

    private SignCanonicalUtil() {
    }

    /**
     * 构建入站请求标准化待签串（V1 兼容基线格式）
     * 规范格式：Method\nURI\nTimestamp\nNonce\nSortedQueryString\nBodySha256
     *
     * @param method       HTTP 请求方法（如 POST, GET）
     * @param uri          请求 URI（如 /api/orders）
     * @param timestamp    客户端时间戳
     * @param nonce        随机字符串 Nonce
     * @param parameterMap 请求 Query 参数映射
     * @param bodySha256   请求体 SHA-256 小写十六进制摘要
     * @return 标准化待签名字符串
     */
    public static String buildRequestCanonicalString(String method,
                                                     String uri,
                                                     String timestamp,
                                                     String nonce,
                                                     Map<String, String[]> parameterMap,
                                                     String bodySha256) {
        String cleanMethod = method != null ? method.toUpperCase(Locale.ROOT) : "GET";
        String cleanUri = StringUtils.hasText(uri) ? uri : "/";
        String cleanTimestamp = timestamp != null ? timestamp : "";
        String cleanNonce = nonce != null ? nonce : "";
        String sortedQuery = buildSortedQueryString(parameterMap);
        String cleanBodySha256 = StringUtils.hasText(bodySha256)
                ? bodySha256.toLowerCase(Locale.ROOT)
                : DigestUtil.sha256Hex("");

        return String.join("\n", cleanMethod, cleanUri, cleanTimestamp, cleanNonce, sortedQuery, cleanBodySha256);
    }

    /**
     * 按指定协议版本构建入站请求标准化待签串
     * <ul>
     *     <li>{@link SignCanonicalVersion#V1}：{@code Method\nURI\nTimestamp\nNonce\nSortedQuery\nBodySha256}</li>
     *     <li>{@link SignCanonicalVersion#V2}：{@code V2\nAppId\nMethod\nURI\nTimestamp\nNonce\nRfc3986SortedQuery\nBodySha256}</li>
     * </ul>
     *
     * @param version      规范串协议版本（null 默认回退 V1）
     * @param appId        应用标识（V2 版本将强制绑定至签名载荷）
     * @param method       HTTP 请求方法
     * @param uri          请求 URI
     * @param timestamp    客户端时间戳
     * @param nonce        随机字符串 Nonce
     * @param parameterMap 请求 Query 参数映射
     * @param bodySha256   请求体 SHA-256 小写十六进制摘要
     * @return 标准化待签名字符串
     */
    public static String buildRequestCanonicalString(SignCanonicalVersion version,
                                                     String appId,
                                                     String method,
                                                     String uri,
                                                     String timestamp,
                                                     String nonce,
                                                     Map<String, String[]> parameterMap,
                                                     String bodySha256) {
        if (version == null || version == SignCanonicalVersion.V1) {
            return buildRequestCanonicalString(method, uri, timestamp, nonce, parameterMap, bodySha256);
        }
        String cleanAppId = appId != null ? appId : "";
        String cleanMethod = method != null ? method.toUpperCase(Locale.ROOT) : "GET";
        String cleanUri = StringUtils.hasText(uri) ? uri : "/";
        String cleanTimestamp = timestamp != null ? timestamp : "";
        String cleanNonce = nonce != null ? nonce : "";
        String sortedQuery = buildRfc3986SortedQueryString(parameterMap);
        String cleanBodySha256 = StringUtils.hasText(bodySha256)
                ? bodySha256.toLowerCase(Locale.ROOT)
                : DigestUtil.sha256Hex("");

        return String.join("\n", "V2", cleanAppId, cleanMethod, cleanUri, cleanTimestamp, cleanNonce, sortedQuery, cleanBodySha256);
    }

    /**
     * 构建出站响应标准化待签串
     * 规范格式：Timestamp\nNonce\nResponseBodySha256
     *
     * @param timestamp          出站响应时间戳
     * @param nonce              出站响应随机 Nonce
     * @param responseBodySha256 响应体 JSON SHA-256 小写十六进制摘要
     * @return 标准化待签名字符串
     */
    public static String buildResponseCanonicalString(String timestamp,
                                                      String nonce,
                                                      String responseBodySha256) {
        String cleanTimestamp = timestamp != null ? timestamp : "";
        String cleanNonce = nonce != null ? nonce : "";
        String cleanBodySha256 = StringUtils.hasText(responseBodySha256)
                ? responseBodySha256.toLowerCase(Locale.ROOT)
                : DigestUtil.sha256Hex("");

        return String.join("\n", cleanTimestamp, cleanNonce, cleanBodySha256);
    }

    /**
     * 将请求参数映射按 ASCII 字典序排序组装为标准化 Query 串 (k1=v1&k2=v2)
     * 对 {@code null} 键与 {@code null} 值执行空安全归一化，避免排序期抛出 NPE
     *
     * @param parameterMap 请求参数映射
     * @return 排序后的 Query 字符串；无参数时返回空字符串
     */
    public static String buildSortedQueryString(Map<String, String[]> parameterMap) {
        if (parameterMap == null || parameterMap.isEmpty()) {
            return "";
        }

        List<String> sortedKeys = new ArrayList<>(parameterMap.size());
        for (String key : parameterMap.keySet()) {
            if (key != null) {
                sortedKeys.add(key);
            }
        }
        if (sortedKeys.isEmpty()) {
            return "";
        }
        Collections.sort(sortedKeys);

        List<String> pairs = new ArrayList<>();
        for (String key : sortedKeys) {
            String[] values = parameterMap.get(key);
            if (values == null || values.length == 0) {
                pairs.add(key + "=");
            } else {
                String[] safeValues = new String[values.length];
                for (int i = 0; i < values.length; i++) {
                    safeValues[i] = values[i] != null ? values[i] : "";
                }
                Arrays.sort(safeValues);
                for (String val : safeValues) {
                    pairs.add(key + "=" + val);
                }
            }
        }

        return String.join("&", pairs);
    }

    /**
     * 将请求参数映射按 RFC 3986 百分号编码后依字节字典序组装为无歧义 Query 串（供 V2 规范串使用，杜绝 {@code &}/{@code =} 边界碰撞）
     *
     * @param parameterMap 请求参数映射
     * @return RFC 3986 编码并排序后的 Query 字符串；无参数时返回空字符串
     */
    public static String buildRfc3986SortedQueryString(Map<String, String[]> parameterMap) {
        if (parameterMap == null || parameterMap.isEmpty()) {
            return "";
        }
        List<String> encodedPairs = new ArrayList<>();
        for (Map.Entry<String, String[]> entry : parameterMap.entrySet()) {
            if (entry.getKey() == null) {
                continue;
            }
            String encodedKey = rfc3986Encode(entry.getKey());
            String[] values = entry.getValue();
            if (values == null || values.length == 0) {
                encodedPairs.add(encodedKey + "=");
            } else {
                for (String val : values) {
                    encodedPairs.add(encodedKey + "=" + rfc3986Encode(val != null ? val : ""));
                }
            }
        }
        if (encodedPairs.isEmpty()) {
            return "";
        }
        Collections.sort(encodedPairs);
        return String.join("&", encodedPairs);
    }

    /**
     * 按 RFC 3986 规范对字符串执行 UTF-8 百分号编码（仅保留未保留字符 {@code A-Z a-z 0-9 - _ . ~}）
     *
     * @param value 原始字符串
     * @return RFC 3986 编码结果
     */
    public static String rfc3986Encode(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        StringBuilder sb = new StringBuilder(bytes.length + 8);
        for (byte b : bytes) {
            int c = b & 0xFF;
            if ((c >= 'A' && c <= 'Z')
                    || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9')
                    || c == '-' || c == '_' || c == '.' || c == '~') {
                sb.append((char) c);
            } else {
                sb.append('%')
                        .append(UPPER_HEX[(c >>> 4) & 0x0F])
                        .append(UPPER_HEX[c & 0x0F]);
            }
        }
        return sb.toString();
    }
}
