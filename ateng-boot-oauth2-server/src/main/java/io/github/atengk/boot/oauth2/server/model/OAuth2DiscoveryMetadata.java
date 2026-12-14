package io.github.atengk.boot.oauth2.server.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Builder;
import lombok.Getter;

import java.util.List;

/**
 * OIDC Discovery 1.0 {@code /.well-known/openid-configuration} 标准元数据载体
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
@Builder
@JsonInclude(JsonInclude.Include.NON_NULL)
public final class OAuth2DiscoveryMetadata {

    @JsonProperty("issuer")
    private final String issuer;

    @JsonProperty("authorization_endpoint")
    private final String authorizationEndpoint;

    @JsonProperty("token_endpoint")
    private final String tokenEndpoint;

    @JsonProperty("userinfo_endpoint")
    private final String userinfoEndpoint;

    @JsonProperty("jwks_uri")
    private final String jwksUri;

    @JsonProperty("revocation_endpoint")
    private final String revocationEndpoint;

    @JsonProperty("end_session_endpoint")
    private final String endSessionEndpoint;

    @JsonProperty("response_types_supported")
    private final List<String> responseTypesSupported;

    @JsonProperty("grant_types_supported")
    private final List<String> grantTypesSupported;

    @JsonProperty("subject_types_supported")
    private final List<String> subjectTypesSupported;

    @JsonProperty("id_token_signing_alg_values_supported")
    private final List<String> idTokenSigningAlgValuesSupported;

    @JsonProperty("code_challenge_methods_supported")
    private final List<String> codeChallengeMethodsSupported;

    @JsonProperty("token_endpoint_auth_methods_supported")
    private final List<String> tokenEndpointAuthMethodsSupported;

    @JsonProperty("scopes_supported")
    private final List<String> scopesSupported;

    @JsonProperty("claims_supported")
    private final List<String> claimsSupported;
}
