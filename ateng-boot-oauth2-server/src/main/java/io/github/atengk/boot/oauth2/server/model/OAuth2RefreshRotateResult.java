package io.github.atengk.boot.oauth2.server.model;

/**
 * 刷新令牌零宽限一次性原子轮换结果载体
 *
 * @param status               轮换结果状态
 * @param previousRefreshToken 原刷新令牌元数据（仅 ROTATED 时非空）
 * @param tokenFamily          所属令牌家族当前状态
 * @param reusedFamilyId       检测到重放或家族已吊销时关联的家族标识
 * @param reusedClientId       关联客户端标识
 * @param reusedSubjectId      关联主体标识
 * @param reusedTenantId       关联多租户标识
 * @author Ateng
 * @since 2026-12-14
 */
public record OAuth2RefreshRotateResult(
        Status status,
        OAuth2RefreshToken previousRefreshToken,
        OAuth2TokenFamily tokenFamily,
        String reusedFamilyId,
        String reusedClientId,
        String reusedSubjectId,
        String reusedTenantId
) {

    /**
     * 刷新令牌轮换原子状态枚举
     */
    public enum Status {
        /**
         * 零宽限原子轮换成功，已作废旧令牌并持久化新令牌
         */
        ROTATED,
        /**
         * 刷新令牌不存在或单次有效期已过
         */
        NOT_FOUND_OR_EXPIRED,
        /**
         * 检测到已轮换或已作废的刷新令牌二次重用，已级联自毁整个令牌家族
         */
        REUSE_DETECTED,
        /**
         * 所属令牌家族已到达绝对最长生命周期上限
         */
        FAMILY_EXPIRED,
        /**
         * 所属令牌家族已被吊销
         */
        FAMILY_REVOKED,
        /**
         * 请求认证客户端与刷新令牌所属客户端不匹配
         */
        CLIENT_MISMATCH
    }

    public static OAuth2RefreshRotateResult rotated(OAuth2RefreshToken previousRefreshToken,
                                                    OAuth2TokenFamily tokenFamily) {
        return new OAuth2RefreshRotateResult(
                Status.ROTATED,
                previousRefreshToken,
                tokenFamily,
                previousRefreshToken.getFamilyId(),
                previousRefreshToken.getClientId(),
                previousRefreshToken.getSubjectId(),
                previousRefreshToken.getTenantId()
        );
    }

    public static OAuth2RefreshRotateResult notFoundOrExpired() {
        return new OAuth2RefreshRotateResult(Status.NOT_FOUND_OR_EXPIRED, null, null, null, null, null, null);
    }

    public static OAuth2RefreshRotateResult reuseDetected(String familyId,
                                                          String clientId,
                                                          String subjectId,
                                                          String tenantId) {
        return new OAuth2RefreshRotateResult(Status.REUSE_DETECTED, null, null, familyId, clientId, subjectId, tenantId);
    }

    public static OAuth2RefreshRotateResult familyExpired(OAuth2TokenFamily family) {
        return new OAuth2RefreshRotateResult(
                Status.FAMILY_EXPIRED,
                null,
                family,
                family != null ? family.getFamilyId() : null,
                family != null ? family.getClientId() : null,
                family != null ? family.getSubjectId() : null,
                family != null ? family.getTenantId() : null
        );
    }

    public static OAuth2RefreshRotateResult familyRevoked(String familyId,
                                                          String clientId,
                                                          String subjectId,
                                                          String tenantId) {
        return new OAuth2RefreshRotateResult(Status.FAMILY_REVOKED, null, null, familyId, clientId, subjectId, tenantId);
    }

    public static OAuth2RefreshRotateResult clientMismatch() {
        return new OAuth2RefreshRotateResult(Status.CLIENT_MISMATCH, null, null, null, null, null, null);
    }
}
