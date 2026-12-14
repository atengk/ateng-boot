package io.github.atengk.boot.oauth2.server.spi;

import io.github.atengk.boot.oauth2.server.model.OAuth2AccessToken;

import java.time.Duration;

/**
 * OAuth 2.0 令牌持久化与原子状态流转 SPI
 * 持久层仅存储基于 256-bit 随机令牌计算出的 SHA-256 摘要，首期承接不透明访问令牌生命周期管理
 *
 * @author Ateng
 * @since 2026-12-14
 */
public interface OAuth2TokenStore {

    /**
     * 保存不透明访问令牌记录并设置有效 TTL
     *
     * @param accessToken 访问令牌领域记录（内部仅含 tokenHash 摘要）
     * @param ttl         存活时间（必须为正数）
     */
    void saveAccessToken(OAuth2AccessToken accessToken, Duration ttl);

    /**
     * 按令牌 SHA-256 摘要查询尚未过期的访问令牌记录
     *
     * @param tokenHash 访问令牌 SHA-256 小写十六进制摘要
     * @return 有效访问令牌记录；不存在或已过期时返回 {@code null}
     */
    OAuth2AccessToken findAccessTokenByHash(String tokenHash);

    /**
     * 按令牌 SHA-256 摘要立即移除访问令牌
     *
     * @param tokenHash 访问令牌 SHA-256 小写十六进制摘要
     */
    void deleteAccessTokenByHash(String tokenHash);
}
