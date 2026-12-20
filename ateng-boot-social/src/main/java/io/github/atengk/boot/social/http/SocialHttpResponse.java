package io.github.atengk.boot.social.http;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Value;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * 第三方社交平台 HTTP 响应不可变值对象
 *
 * @author Ateng
 * @since 2026-12-07
 */
@Value
@Builder
@AllArgsConstructor
public class SocialHttpResponse {

    /**
     * HTTP 状态码是否处于 2xx 成功区间
     */
    boolean success;

    /**
     * HTTP 状态码
     */
    int statusCode;

    /**
     * 响应头集合
     */
    @Builder.Default
    Map<String, List<String>> headers = Collections.emptyMap();

    /**
     * UTF-8 响应文本体
     */
    String body;

    /**
     * 按忽略大小写方式读取首个响应头值
     *
     * @param name 响应头名称
     * @return 响应头首值；未命中返回 null
     */
    public String getFirstHeader(String name) {
        if (name == null || headers == null || headers.isEmpty()) {
            return null;
        }
        for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
            if (name.equalsIgnoreCase(entry.getKey()) && entry.getValue() != null && !entry.getValue().isEmpty()) {
                return entry.getValue().get(0);
            }
        }
        return null;
    }
}
