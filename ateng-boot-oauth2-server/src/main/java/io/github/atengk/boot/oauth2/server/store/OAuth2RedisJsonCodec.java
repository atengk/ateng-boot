package io.github.atengk.boot.oauth2.server.store;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.oauth2.server.enums.OAuth2GrantType;
import io.github.atengk.boot.oauth2.server.model.OAuth2AccessToken;
import io.github.atengk.boot.oauth2.server.model.OAuth2AuthorizationCode;
import io.github.atengk.boot.oauth2.server.model.OAuth2AuthorizationRequest;
import io.github.atengk.boot.oauth2.server.model.OAuth2ConsentRecord;
import io.github.atengk.boot.oauth2.server.model.OAuth2RefreshToken;
import io.github.atengk.boot.oauth2.server.model.OAuth2TokenFamily;

import java.time.Instant;
import java.util.Map;
import java.util.Set;

/**
 * Redis 存储层无类型污染（零 {@code @class}）JSON 编解码器
 * 基于私有独立 {@link ObjectMapper} 与扁平 DTO 完成不可变领域模型的安全序列化与反序列化
 *
 * @author Ateng
 * @since 2026-12-14
 */
final class OAuth2RedisJsonCodec {

    private static final ObjectMapper MAPPER = JsonUtil.createDefaultObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private OAuth2RedisJsonCodec() {
    }

    static String encodeAccessToken(OAuth2AccessToken token) {
        AccessTokenDto dto = new AccessTokenDto(
                token.getTokenHash(),
                token.getClientId(),
                token.getSubjectId(),
                token.getTenantId(),
                token.getGrantType() != null ? token.getGrantType().name() : null,
                token.getScopes(),
                token.getFamilyId(),
                token.getIssuedAt().toEpochMilli(),
                token.getExpiresAt().toEpochMilli(),
                token.getAdditionalAttributes()
        );
        return writeValue(dto);
    }

    static OAuth2AccessToken decodeAccessToken(String json) {
        AccessTokenDto dto = readValue(json, AccessTokenDto.class);
        return OAuth2AccessToken.builder()
                .tokenHash(dto.tokenHash())
                .clientId(dto.clientId())
                .subjectId(dto.subjectId())
                .tenantId(dto.tenantId())
                .grantType(dto.grantType() != null ? OAuth2GrantType.valueOf(dto.grantType()) : null)
                .scopes(dto.scopes())
                .familyId(dto.familyId())
                .issuedAt(Instant.ofEpochMilli(dto.issuedAtMillis()))
                .expiresAt(Instant.ofEpochMilli(dto.expiresAtMillis()))
                .additionalAttributes(dto.additionalAttributes())
                .build();
    }

    static String encodeAuthorizationRequest(OAuth2AuthorizationRequest req) {
        AuthRequestDto dto = new AuthRequestDto(
                req.getRequestHash(),
                req.getClientId(),
                req.getRedirectUri(),
                req.getResponseType(),
                req.getRequestedScopes(),
                req.getState(),
                req.getNonce(),
                req.getCodeChallenge(),
                req.getCodeChallengeMethod(),
                req.getPrompts(),
                req.getMaxAge(),
                req.getSubjectId(),
                req.getPreviousSubjectId(),
                req.getPreviousAuthenticatedAt() != null ? req.getPreviousAuthenticatedAt().toEpochMilli() : null,
                req.isFreshAuthRequired(),
                req.getTenantId(),
                req.getCreatedAt().toEpochMilli(),
                req.getExpiresAt().toEpochMilli()
        );
        return writeValue(dto);
    }

    static OAuth2AuthorizationRequest decodeAuthorizationRequest(String json) {
        AuthRequestDto dto = readValue(json, AuthRequestDto.class);
        return OAuth2AuthorizationRequest.builder()
                .requestHash(dto.requestHash())
                .clientId(dto.clientId())
                .redirectUri(dto.redirectUri())
                .responseType(dto.responseType())
                .requestedScopes(dto.requestedScopes())
                .state(dto.state())
                .nonce(dto.nonce())
                .codeChallenge(dto.codeChallenge())
                .codeChallengeMethod(dto.codeChallengeMethod())
                .prompts(dto.prompts())
                .maxAge(dto.maxAge())
                .subjectId(dto.subjectId())
                .previousSubjectId(dto.previousSubjectId())
                .previousAuthenticatedAt(dto.previousAuthenticatedAtMillis() != null
                        ? Instant.ofEpochMilli(dto.previousAuthenticatedAtMillis()) : null)
                .freshAuthRequired(dto.freshAuthRequired())
                .tenantId(dto.tenantId())
                .createdAt(Instant.ofEpochMilli(dto.createdAtMillis()))
                .expiresAt(Instant.ofEpochMilli(dto.expiresAtMillis()))
                .build();
    }

    static String encodeAuthorizationCode(OAuth2AuthorizationCode code) {
        AuthCodeDto dto = new AuthCodeDto(
                code.getCodeHash(),
                code.getFamilyId(),
                code.getClientId(),
                code.getRedirectUri(),
                code.getSubjectId(),
                code.getTenantId(),
                code.getScopes(),
                code.getCodeChallenge(),
                code.getCodeChallengeMethod(),
                code.getNonce(),
                code.getAuthTime() != null ? code.getAuthTime().toEpochMilli() : null,
                code.getIssuedAt().toEpochMilli(),
                code.getExpiresAt().toEpochMilli()
        );
        return writeValue(dto);
    }

    static OAuth2AuthorizationCode decodeAuthorizationCode(String json) {
        AuthCodeDto dto = readValue(json, AuthCodeDto.class);
        return OAuth2AuthorizationCode.builder()
                .codeHash(dto.codeHash())
                .familyId(dto.familyId())
                .clientId(dto.clientId())
                .redirectUri(dto.redirectUri())
                .subjectId(dto.subjectId())
                .tenantId(dto.tenantId())
                .scopes(dto.scopes())
                .codeChallenge(dto.codeChallenge())
                .codeChallengeMethod(dto.codeChallengeMethod())
                .nonce(dto.nonce())
                .authTime(dto.authTimeMillis() != null ? Instant.ofEpochMilli(dto.authTimeMillis()) : null)
                .issuedAt(Instant.ofEpochMilli(dto.issuedAtMillis()))
                .expiresAt(Instant.ofEpochMilli(dto.expiresAtMillis()))
                .build();
    }

    static String encodeRefreshToken(OAuth2RefreshToken token) {
        RefreshTokenDto dto = new RefreshTokenDto(
                token.getTokenHash(),
                token.getFamilyId(),
                token.getClientId(),
                token.getSubjectId(),
                token.getTenantId(),
                token.getScopes(),
                token.getAuthTime() != null ? token.getAuthTime().toEpochMilli() : null,
                token.getIssuedAt().toEpochMilli(),
                token.getExpiresAt().toEpochMilli(),
                token.isRotated()
        );
        return writeValue(dto);
    }

    static OAuth2RefreshToken decodeRefreshToken(String json) {
        RefreshTokenDto dto = readValue(json, RefreshTokenDto.class);
        return OAuth2RefreshToken.builder()
                .tokenHash(dto.tokenHash())
                .familyId(dto.familyId())
                .clientId(dto.clientId())
                .subjectId(dto.subjectId())
                .tenantId(dto.tenantId())
                .scopes(dto.scopes())
                .authTime(dto.authTimeMillis() != null ? Instant.ofEpochMilli(dto.authTimeMillis()) : null)
                .issuedAt(Instant.ofEpochMilli(dto.issuedAtMillis()))
                .expiresAt(Instant.ofEpochMilli(dto.expiresAtMillis()))
                .rotated(dto.rotated())
                .build();
    }

    static String encodeTokenFamily(OAuth2TokenFamily family) {
        TokenFamilyDto dto = new TokenFamilyDto(
                family.getFamilyId(),
                family.getClientId(),
                family.getSubjectId(),
                family.getTenantId(),
                family.getScopes(),
                family.getCurrentRefreshTokenHash(),
                family.getIssuedAt().toEpochMilli(),
                family.getMaxExpiresAt() != null ? family.getMaxExpiresAt().toEpochMilli() : null,
                family.isRevoked(),
                family.getRevokedAt() != null ? family.getRevokedAt().toEpochMilli() : null
        );
        return writeValue(dto);
    }

    static OAuth2TokenFamily decodeTokenFamily(String json) {
        TokenFamilyDto dto = readValue(json, TokenFamilyDto.class);
        return OAuth2TokenFamily.builder()
                .familyId(dto.familyId())
                .clientId(dto.clientId())
                .subjectId(dto.subjectId())
                .tenantId(dto.tenantId())
                .scopes(dto.scopes())
                .currentRefreshTokenHash(dto.currentRefreshTokenHash())
                .issuedAt(Instant.ofEpochMilli(dto.issuedAtMillis()))
                .maxExpiresAt(dto.maxExpiresAtMillis() != null ? Instant.ofEpochMilli(dto.maxExpiresAtMillis()) : null)
                .revoked(dto.revoked())
                .revokedAt(dto.revokedAtMillis() != null ? Instant.ofEpochMilli(dto.revokedAtMillis()) : null)
                .build();
    }

    static String encodeConsentRecord(OAuth2ConsentRecord record) {
        ConsentRecordDto dto = new ConsentRecordDto(
                record.getSubjectId(),
                record.getTenantId(),
                record.getClientId(),
                record.getGrantedScopes(),
                record.getGrantedAt().toEpochMilli(),
                record.getExpiresAt() != null ? record.getExpiresAt().toEpochMilli() : null
        );
        return writeValue(dto);
    }

    static OAuth2ConsentRecord decodeConsentRecord(String json) {
        ConsentRecordDto dto = readValue(json, ConsentRecordDto.class);
        return OAuth2ConsentRecord.builder()
                .subjectId(dto.subjectId())
                .tenantId(dto.tenantId())
                .clientId(dto.clientId())
                .grantedScopes(dto.grantedScopes())
                .grantedAt(Instant.ofEpochMilli(dto.grantedAtMillis()))
                .expiresAt(dto.expiresAtMillis() != null ? Instant.ofEpochMilli(dto.expiresAtMillis()) : null)
                .build();
    }

    private static String writeValue(Object dto) {
        try {
            return MAPPER.writeValueAsString(dto);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("OAuth2 Redis JSON 序列化失败: " + ex.getMessage(), ex);
        }
    }

    private static <T> T readValue(String json, Class<T> type) {
        try {
            return MAPPER.readValue(json, type);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("OAuth2 Redis JSON 反序列化失败 (" + type.getSimpleName() + "): " + ex.getMessage(), ex);
        }
    }

    private record AccessTokenDto(
            String tokenHash,
            String clientId,
            String subjectId,
            String tenantId,
            String grantType,
            Set<String> scopes,
            String familyId,
            long issuedAtMillis,
            long expiresAtMillis,
            Map<String, Object> additionalAttributes
    ) {
    }

    private record AuthRequestDto(
            String requestHash,
            String clientId,
            String redirectUri,
            String responseType,
            Set<String> requestedScopes,
            String state,
            String nonce,
            String codeChallenge,
            String codeChallengeMethod,
            Set<String> prompts,
            Long maxAge,
            String subjectId,
            String previousSubjectId,
            Long previousAuthenticatedAtMillis,
            boolean freshAuthRequired,
            String tenantId,
            long createdAtMillis,
            long expiresAtMillis
    ) {
    }

    private record AuthCodeDto(
            String codeHash,
            String familyId,
            String clientId,
            String redirectUri,
            String subjectId,
            String tenantId,
            Set<String> scopes,
            String codeChallenge,
            String codeChallengeMethod,
            String nonce,
            Long authTimeMillis,
            long issuedAtMillis,
            long expiresAtMillis
    ) {
    }

    private record RefreshTokenDto(
            String tokenHash,
            String familyId,
            String clientId,
            String subjectId,
            String tenantId,
            Set<String> scopes,
            Long authTimeMillis,
            long issuedAtMillis,
            long expiresAtMillis,
            boolean rotated
    ) {
    }

    private record TokenFamilyDto(
            String familyId,
            String clientId,
            String subjectId,
            String tenantId,
            Set<String> scopes,
            String currentRefreshTokenHash,
            long issuedAtMillis,
            Long maxExpiresAtMillis,
            boolean revoked,
            Long revokedAtMillis
    ) {
    }

    private record ConsentRecordDto(
            String subjectId,
            String tenantId,
            String clientId,
            Set<String> grantedScopes,
            long grantedAtMillis,
            Long expiresAtMillis
    ) {
    }
}
