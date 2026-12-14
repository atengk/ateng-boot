package io.github.atengk.boot.oauth2.server.model;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Getter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * 标准 RFC 7517 JWKS 公钥集响应载体
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
public final class OAuth2JwkSetResponse {

    @JsonProperty("keys")
    private final List<Map<String, Object>> keys;

    public OAuth2JwkSetResponse(List<Map<String, Object>> keys) {
        if (keys == null || keys.isEmpty()) {
            this.keys = Collections.emptyList();
        } else {
            this.keys = Collections.unmodifiableList(new ArrayList<>(keys));
        }
    }
}
