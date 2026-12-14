package io.github.atengk.boot.oauth2.server.model;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import io.github.atengk.boot.core.jackson.NumericLongSerializer;
import lombok.Builder;
import lombok.Getter;

/**
 * RFC 6749 / OIDC 1.0 Core 标准令牌端点成功响应载体
 * 强制 {@code expires_in} 以 JSON Number 数值形式输出，免疫全局 {@code longToString} 精度转换策略；
 * {@link #toString()} 对所有敏感令牌字段执行掩码保护
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
@Builder
@JsonInclude(JsonInclude.Include.NON_NULL)
public final class OAuth2TokenResponse {

    @JsonProperty("access_token")
    private final String accessToken;

    @JsonProperty("token_type")
    private final String tokenType;

    @JsonProperty("expires_in")
    @JsonFormat(shape = JsonFormat.Shape.NUMBER)
    @JsonSerialize(using = NumericLongSerializer.class)
    private final Long expiresIn;

    @JsonProperty("refresh_token")
    private final String refreshToken;

    @JsonProperty("scope")
    private final String scope;

    @JsonProperty("id_token")
    private final String idToken;

    @Override
    public String toString() {
        return "OAuth2TokenResponse{tokenType='" + tokenType + "', expiresIn=" + expiresIn
                + ", scope='" + scope + "', hasAccessToken=" + (accessToken != null)
                + ", hasRefreshToken=" + (refreshToken != null)
                + ", hasIdToken=" + (idToken != null) + '}';
    }
}
