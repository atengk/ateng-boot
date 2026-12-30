package io.github.atengk.boot.wechat.mp.http;

import lombok.Getter;
import org.springframework.http.HttpHeaders;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * 微信小程序 HTTP 响应封装
 *
 * @author Ateng
 * @since 2026-12-24
 */
@Getter
public final class WechatMpHttpResponse {

    private final int statusCode;
    private final HttpHeaders headers;
    private final byte[] body;

    public WechatMpHttpResponse(int statusCode, HttpHeaders headers, byte[] body) {
        this.statusCode = statusCode;
        HttpHeaders copy = new HttpHeaders();
        if (headers != null) {
            copy.putAll(headers);
        }
        this.headers = HttpHeaders.readOnlyHttpHeaders(copy);
        this.body = body != null ? Arrays.copyOf(body, body.length) : new byte[0];
    }

    /**
     * 以 UTF-8 解码响应体文本
     *
     * @return UTF-8 文本
     */
    public String bodyAsUtf8() {
        return new String(body, StandardCharsets.UTF_8);
    }
}
