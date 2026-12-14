package io.github.atengk.boot.oauth2.server.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * RFC 6749 §5.2 / RFC 6750 标准协议错误响应载体
 *
 * @param error            RFC 标准错误码
 * @param errorDescription 错误描述文本
 * @author Ateng
 * @since 2026-12-14
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record OAuth2ErrorResponse(
        @JsonProperty("error") String error,
        @JsonProperty("error_description") String errorDescription
) {
}
