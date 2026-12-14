package io.github.atengk.boot.oauth2.server.spi;

import io.github.atengk.boot.oauth2.server.model.OAuth2AccessToken;
import io.github.atengk.boot.oauth2.server.model.OAuth2AuthorizationCode;
import io.github.atengk.boot.oauth2.server.model.OAuth2AuthorizationRequest;
import io.github.atengk.boot.oauth2.server.model.OAuth2CodeConsumeResult;
import io.github.atengk.boot.oauth2.server.model.OAuth2RefreshRotateResult;
import io.github.atengk.boot.oauth2.server.model.OAuth2RefreshToken;
import io.github.atengk.boot.oauth2.server.model.OAuth2TokenFamily;

import java.time.Duration;
import java.time.Instant;

/**
 * OAuth 2.0 令牌与授权暂态记录持久化 SPI
 * 负责 {@link OAuth2AccessToken}、{@link OAuth2AuthorizationRequest}、{@link OAuth2AuthorizationCode}、
 * {@link OAuth2RefreshToken} 与 {@link OAuth2TokenFamily} 的摘要持久化、原子消费与级联吊销（绝不保存可用令牌明文）
 *
 * @author Ateng
 * @since 2026-12-14
 */
public interface OAuth2TokenStore {

    /**
     * 持久化不透明访问令牌记录
     *
     * @param accessToken 访问令牌记录（主键为 SHA-256 摘要 {@code tokenHash}）
     * @param ttl         存活时间
     */
    void saveAccessToken(OAuth2AccessToken accessToken, Duration ttl);

    /**
     * 按令牌摘要检索未过期的访问令牌记录
     *
     * @param tokenHash 访问令牌 SHA-256 摘要
     * @return 有效令牌记录；不存在、已过期或所属家族已吊销时返回 {@code null}
     */
    OAuth2AccessToken findAccessTokenByHash(String tokenHash);

    /**
     * 删除指定摘要的访问令牌记录
     *
     * @param tokenHash 访问令牌 SHA-256 摘要
     */
    void deleteAccessTokenByHash(String tokenHash);

    /**
     * 保存短生命周期待决授权请求（用于前后端分离登录与 SPA 同意页桥接）
     *
     * @param request 待决授权请求记录（主键为 {@code auth_req_id} SHA-256 摘要）
     * @param ttl     存活时间
     */
    default void saveAuthorizationRequest(OAuth2AuthorizationRequest request, Duration ttl) {
        throw new UnsupportedOperationException("当前 OAuth2TokenStore 未实现 saveAuthorizationRequest");
    }

    /**
     * 按请求摘要只读探测未过期的待决授权请求（供 SPA 同意页展示客户端与申请范围详情）
     *
     * @param requestHash {@code auth_req_id} SHA-256 摘要
     * @return 有效授权请求；不存在或已过期时返回 {@code null}
     */
    default OAuth2AuthorizationRequest findAuthorizationRequestByHash(String requestHash) {
        throw new UnsupportedOperationException("当前 OAuth2TokenStore 未实现 findAuthorizationRequestByHash");
    }

    /**
     * 原子获取并消费删除待决授权请求（保证 {@code auth_req_id} 严格一次性）
     *
     * @param requestHash {@code auth_req_id} SHA-256 摘要
     * @return 消费成功返回原请求；不存在、已消费或已过期时返回 {@code null}
     */
    default OAuth2AuthorizationRequest consumeAuthorizationRequestByHash(String requestHash) {
        throw new UnsupportedOperationException("当前 OAuth2TokenStore 未实现 consumeAuthorizationRequestByHash");
    }

    /**
     * 保存一次性授权码记录
     *
     * @param authorizationCode 授权码记录（主键为 SHA-256 摘要 {@code codeHash}）
     * @param ttl               存活时间
     */
    default void saveAuthorizationCode(OAuth2AuthorizationCode authorizationCode, Duration ttl) {
        throw new UnsupportedOperationException("当前 OAuth2TokenStore 未实现 saveAuthorizationCode");
    }

    /**
     * 原子消费授权码，并在留存窗口期内检测二次重放攻击
     *
     * @param codeHash        授权码 SHA-256 摘要
     * @param replayMarkerTtl 已消费重放标记留存时长
     * @return 消费结果（合法消费 / 不存在或过期 / 重放告警）
     */
    default OAuth2CodeConsumeResult consumeAuthorizationCodeByHash(String codeHash, Duration replayMarkerTtl) {
        throw new UnsupportedOperationException("当前 OAuth2TokenStore 未实现 consumeAuthorizationCodeByHash");
    }

    /**
     * 保存不透明刷新令牌记录
     *
     * @param refreshToken 刷新令牌记录（主键为 SHA-256 摘要 {@code tokenHash}）
     * @param ttl          存活时间
     */
    default void saveRefreshToken(OAuth2RefreshToken refreshToken, Duration ttl) {
        throw new UnsupportedOperationException("当前 OAuth2TokenStore 未实现 saveRefreshToken");
    }

    /**
     * 按摘要检索刷新令牌记录
     *
     * @param tokenHash 刷新令牌 SHA-256 摘要
     * @return 刷新令牌记录；不存在或已过期时返回 {@code null}
     */
    default OAuth2RefreshToken findRefreshTokenByHash(String tokenHash) {
        throw new UnsupportedOperationException("当前 OAuth2TokenStore 未实现 findRefreshTokenByHash");
    }

    /**
     * 保存或更新令牌家族主记录
     *
     * @param family 令牌家族记录
     * @param ttl    建议存储留存时间（为 null 或非正值时由实现方依据 {@code maxExpiresAt} 或默认保底 TTL 存储）
     */
    default void saveTokenFamily(OAuth2TokenFamily family, Duration ttl) {
        throw new UnsupportedOperationException("当前 OAuth2TokenStore 未实现 saveTokenFamily");
    }

    /**
     * 按家族标识查询令牌家族主记录
     *
     * @param familyId 家族标识
     * @return 令牌家族记录；不存在时返回 {@code null}
     */
    default OAuth2TokenFamily findTokenFamily(String familyId) {
        throw new UnsupportedOperationException("当前 OAuth2TokenStore 未实现 findTokenFamily");
    }

    /**
     * 立即吊销整个令牌家族及该家族下全部活跃访问令牌与刷新令牌
     *
     * @param familyId  令牌家族标识
     * @param revokedAt 吊销时间戳
     */
    default void revokeTokenFamily(String familyId, Instant revokedAt) {
        throw new UnsupportedOperationException("当前 OAuth2TokenStore 未实现 revokeTokenFamily");
    }

    /**
     * 原子执行刷新令牌零宽限一次一密轮换，并在检测到已轮换或已作废令牌被重用时级联自毁整族令牌
     *
     * @param oldRefreshTokenHash 原刷新令牌 SHA-256 摘要
     * @param clientId            当前请求认证客户端标识
     * @param newAccessToken      新签发的不透明访问令牌（若仅探针检测重放可传 {@code null}）
     * @param accessTokenTtl      新访问令牌有效期
     * @param newRefreshToken     新签发的一次一密刷新令牌（若仅探针检测重放可传 {@code null}）
     * @param refreshTokenTtl     新刷新令牌有效期
     * @param now                 当前时刻
     * @return 原子轮换结果（含 Reuse Detection 与家族寿命超限状态）
     */
    default OAuth2RefreshRotateResult rotateRefreshToken(String oldRefreshTokenHash,
                                                           String clientId,
                                                           OAuth2AccessToken newAccessToken,
                                                           Duration accessTokenTtl,
                                                           OAuth2RefreshToken newRefreshToken,
                                                           Duration refreshTokenTtl,
                                                           Instant now) {
        throw new UnsupportedOperationException("当前 OAuth2TokenStore 未实现 rotateRefreshToken");
    }

    /**
     * 按资源拥有者主体与可选目标客户端批量吊销活跃令牌家族（供 RP-Initiated Logout 使用）
     *
     * @param subjectId 资源拥有者主体标识
     * @param tenantId  可选多租户标识
     * @param clientId  目标客户端标识（为 {@code null} 时按 {@code ALL_CLIENTS} 策略吊销该主体全客户端家族）
     * @param revokedAt 吊销时间戳
     * @return 本次实际吊销的令牌家族数量
     */
    default int revokeTokenFamiliesBySubject(String subjectId, String tenantId, String clientId, Instant revokedAt) {
        throw new UnsupportedOperationException("当前 OAuth2TokenStore 未实现 revokeTokenFamiliesBySubject");
    }
}
