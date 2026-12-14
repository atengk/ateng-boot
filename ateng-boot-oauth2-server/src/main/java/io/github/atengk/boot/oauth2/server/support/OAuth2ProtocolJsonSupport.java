package io.github.atengk.boot.oauth2.server.support;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.core.util.JsonUtil;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.nio.charset.StandardCharsets;

/**
 * OAuth 2.0 / OIDC 协议专属数值保真 JSON 序列化与安全响应构建辅助工具
 * <p>
 * 内部持有独立基于 {@link JsonUtil#createDefaultObjectMapper()} 构建的私有 {@link ObjectMapper}
 * （绝不开启 {@code longToString} 且不随全局 {@code JsonUtil.init} 变化），确保协议层数值字段
 * （如 {@code expires_in}、{@code exp}、{@code iat}、{@code auth_time}、{@code updated_at}）
 * 在引入 {@code ateng-boot-web} 时始终以标准 JSON Number 形态输出。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
public final class OAuth2ProtocolJsonSupport {

    public static final String CACHE_CONTROL_NO_STORE = "no-store";
    public static final String PRAGMA_NO_CACHE = "no-cache";
    private static final MediaType APPLICATION_JSON_UTF8 = new MediaType(MediaType.APPLICATION_JSON, StandardCharsets.UTF_8);

    private static final ObjectMapper PROTOCOL_MAPPER = JsonUtil.createDefaultObjectMapper();

    private OAuth2ProtocolJsonSupport() {
    }

    /**
     * 将协议响应对象序列化为保留原生数字类型的 JSON 字符串
     *
     * @param value 协议载荷对象
     * @return JSON 字符串
     */
    public static String toJson(Object value) {
        try {
            return PROTOCOL_MAPPER.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("OAuth2 协议 JSON 序列化失败: " + ex.getMessage(), ex);
        }
    }

    /**
     * 将协议对象序列化为 UTF-8 字节数组（专供 JWS 头部与 Claims 编码）
     *
     * @param value 待序列化对象
     * @return UTF-8 字节数组
     */
    public static byte[] toJsonBytes(Object value) {
        try {
            return PROTOCOL_MAPPER.writeValueAsBytes(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("OAuth2 JWS JSON 字节序列化失败: " + ex.getMessage(), ex);
        }
    }

    /**
     * 构建携带 {@code Cache-Control: no-store} 与 {@code Pragma: no-cache} 的标准协议 JSON 响应
     *
     * @param httpStatus      HTTP 状态码
     * @param body            响应载荷
     * @param wwwAuthenticate 可选 {@code WWW-Authenticate} 质询响应头
     * @return 标准化 HTTP 响应实体
     */
    public static ResponseEntity<String> noStoreJson(int httpStatus, Object body, String wwwAuthenticate) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(APPLICATION_JSON_UTF8);
        headers.set(HttpHeaders.CACHE_CONTROL, CACHE_CONTROL_NO_STORE);
        headers.set(HttpHeaders.PRAGMA, PRAGMA_NO_CACHE);
        if (wwwAuthenticate != null && !wwwAuthenticate.isBlank()) {
            headers.set(HttpHeaders.WWW_AUTHENTICATE, wwwAuthenticate.trim());
        }
        return ResponseEntity.status(httpStatus).headers(headers).body(toJson(body));
    }

    /**
     * 构建带公网缓存指令（{@code Cache-Control: public, max-age=...}）的 Discovery / JWKS 响应
     *
     * @param body          响应载荷
     * @param maxAgeSeconds 最大缓存秒数（<= 0 时退化为 {@code no-store}）
     * @return HTTP 200 标准化 JSON 响应实体
     */
    public static ResponseEntity<String> cacheableJson(Object body, long maxAgeSeconds) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(APPLICATION_JSON_UTF8);
        if (maxAgeSeconds > 0) {
            headers.set(HttpHeaders.CACHE_CONTROL, "public, max-age=" + maxAgeSeconds);
        } else {
            headers.set(HttpHeaders.CACHE_CONTROL, CACHE_CONTROL_NO_STORE);
            headers.set(HttpHeaders.PRAGMA, PRAGMA_NO_CACHE);
        }
        return ResponseEntity.ok().headers(headers).body(toJson(body));
    }
}
