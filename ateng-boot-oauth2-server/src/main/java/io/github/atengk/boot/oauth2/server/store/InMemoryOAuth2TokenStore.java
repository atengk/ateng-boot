package io.github.atengk.boot.oauth2.server.store;

import io.github.atengk.boot.oauth2.server.model.OAuth2AccessToken;
import io.github.atengk.boot.oauth2.server.spi.OAuth2TokenStore;
import io.github.atengk.boot.oauth2.server.support.OAuth2BoundedTtlStore;

import java.time.Clock;
import java.time.Duration;

/**
 * 基于纯 JDK 17 {@link OAuth2BoundedTtlStore} 的有界内存令牌存储实现
 * 持久层仅保存基于 256-bit 随机令牌计算出的 SHA-256 摘要，并支持可注入 {@link Clock} 精准推进时间
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class InMemoryOAuth2TokenStore implements OAuth2TokenStore {

    private final OAuth2BoundedTtlStore<OAuth2AccessToken> accessTokenStore;
    private final Clock clock;

    public InMemoryOAuth2TokenStore() {
        this(100_000L, Clock.systemUTC());
    }

    public InMemoryOAuth2TokenStore(long maxLocalEntries, Clock clock) {
        this.clock = clock != null ? clock : Clock.systemUTC();
        this.accessTokenStore = new OAuth2BoundedTtlStore<>(maxLocalEntries, Duration.ofMinutes(30), this.clock);
    }

    @Override
    public void saveAccessToken(OAuth2AccessToken accessToken, Duration ttl) {
        if (accessToken == null || accessToken.getTokenHash() == null || accessToken.getTokenHash().isBlank()) {
            throw new IllegalArgumentException("待保存的 OAuth2AccessToken 与 tokenHash 不能为空");
        }
        if (ttl == null || ttl.isNegative() || ttl.isZero()) {
            throw new IllegalArgumentException("访问令牌 TTL 必须为正数");
        }
        accessTokenStore.put(accessToken.getTokenHash(), accessToken, ttl);
    }

    @Override
    public OAuth2AccessToken findAccessTokenByHash(String tokenHash) {
        if (tokenHash == null || tokenHash.isBlank()) {
            return null;
        }
        OAuth2AccessToken found = accessTokenStore.get(tokenHash.trim());
        if (found == null) {
            return null;
        }
        if (found.isExpired(clock.instant())) {
            accessTokenStore.remove(tokenHash.trim());
            return null;
        }
        return found;
    }

    @Override
    public void deleteAccessTokenByHash(String tokenHash) {
        if (tokenHash == null || tokenHash.isBlank()) {
            return;
        }
        accessTokenStore.remove(tokenHash.trim());
    }
}
