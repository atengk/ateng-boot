package io.github.atengk.boot.oauth2.server.model;

/**
 * 授权码原子消费结果载体
 * 明确区分首次合法消费、授权码不存在/已过期，以及触发安全自毁的已消费重放状态
 *
 * @param status            消费结果状态
 * @param authorizationCode 合法消费时返回的授权码记录
 * @param replayedFamilyId  检测到重放时关联的令牌家族标识
 * @param replayedClientId  检测到重放时关联的客户端标识
 * @param replayedSubjectId 检测到重放时关联的主体标识
 * @author Ateng
 * @since 2026-12-14
 */
public record OAuth2CodeConsumeResult(
        Status status,
        OAuth2AuthorizationCode authorizationCode,
        String replayedFamilyId,
        String replayedClientId,
        String replayedSubjectId
) {

    /**
     * 授权码原子消费状态枚举
     */
    public enum Status {
        /**
         * 授权码有效且已完成一次性消费
         */
        VALID,
        /**
         * 授权码不存在或已超过有效期
         */
        NOT_FOUND,
        /**
         * 检测到授权码二次重放，应立即吊销关联令牌家族
         */
        REPLAYED
    }

    public static OAuth2CodeConsumeResult valid(OAuth2AuthorizationCode code) {
        return new OAuth2CodeConsumeResult(Status.VALID, code, code.getFamilyId(), code.getClientId(), code.getSubjectId());
    }

    public static OAuth2CodeConsumeResult notFound() {
        return new OAuth2CodeConsumeResult(Status.NOT_FOUND, null, null, null, null);
    }

    public static OAuth2CodeConsumeResult replayed(String familyId, String clientId, String subjectId) {
        return new OAuth2CodeConsumeResult(Status.REPLAYED, null, familyId, clientId, subjectId);
    }
}
