package io.github.atengk.boot.social.provider;

import io.github.atengk.boot.social.config.SocialAppConfig;
import io.github.atengk.boot.social.exception.SocialUnsupportedOperationException;
import io.github.atengk.boot.social.model.SocialCallback;
import io.github.atengk.boot.social.model.SocialToken;
import io.github.atengk.boot.social.model.SocialUser;

/**
 * 第三方 OAuth2 / OIDC 平台协议适配深 SPI
 * <p>
 * 宿主应用或底座内部适配器通过实现本接口并注册为 Spring Bean（或运行期注册至 {@link SocialProviderRegistry}），
 * 即可零侵入扩展任意第三方 OAuth2、OIDC、企业单点或微信小程序直传换码协议。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-07
 */
public interface SocialOAuthProvider {

    /**
     * 获取当前适配器唯一标识的平台类型（如 GITHUB、GITEE、WECOM、OIDC 或自定义平台名）
     *
     * @return 平台类型标识
     */
    String providerType();

    /**
     * 是否支持 OAuth 2.1 PKCE 协议（默认 false；支持方在构建授权 URL 时将接收生成的 S256 挑战码）
     *
     * @return true 表示支持 PKCE
     */
    default boolean supportsPkce() {
        return false;
    }

    /**
     * 是否在默认未显式配置 {@code pkce} 时主动启用 PKCE（默认 false）
     *
     * @param config 应用配置
     * @return true 表示默认开启 PKCE
     */
    default boolean isPkceEnabled(SocialAppConfig config) {
        return supportsPkce() && config != null && Boolean.TRUE.equals(config.getPkce());
    }

    /**
     * 是否需要框架生成与校验 OIDC {@code nonce} 防重放标识（默认 false）
     *
     * @return true 表示生成并透传 nonce
     */
    default boolean supportsNonce() {
        return false;
    }

    /**
     * 构建第三方平台授权重定向 URL
     *
     * @param config  应用配置
     * @param context 授权上下文（包含 state、可选 PKCE 与 nonce）
     * @return 完整授权跳转 URL
     */
    String buildAuthorizeUrl(SocialAppConfig config, SocialAuthorizeContext context);

    /**
     * 执行 Web 回调授权码换取标准化第三方用户画像
     *
     * @param config   应用配置
     * @param callback 平台回调参数
     * @param context  换码上下文（包含消费还原后的 StateContext、codeVerifier 与 nonce）
     * @return 标准化用户画像
     */
    SocialUser exchangeUser(SocialAppConfig config, SocialCallback callback, SocialExchangeContext context);

    /**
     * 执行小程序或原生 App 凭据直传换码获取标准化用户画像（可选钩子，不支持的平台默认抛出 7011 受控异常）
     *
     * @param config   应用配置
     * @param callback 凭据回调载体
     * @return 标准化用户画像
     */
    default SocialUser directExchangeUser(SocialAppConfig config, SocialCallback callback) {
        throw new SocialUnsupportedOperationException(providerType(), "directExchangeUser");
    }

    /**
     * 刷新第三方 OAuth2 访问令牌（可选钩子，不支持的平台默认抛出 7011 受控异常）
     *
     * @param config       应用配置
     * @param refreshToken 刷新令牌
     * @return 续期后的标准化令牌模型
     */
    default SocialToken refreshToken(SocialAppConfig config, String refreshToken) {
        throw new SocialUnsupportedOperationException(providerType(), "refreshToken");
    }

    /**
     * 吊销第三方 OAuth2 授权凭据（可选钩子，不支持的平台默认抛出 7011 受控异常）
     *
     * @param config 应用配置
     * @param token  访问令牌或刷新令牌
     */
    default void revokeToken(SocialAppConfig config, String token) {
        throw new SocialUnsupportedOperationException(providerType(), "revokeToken");
    }
}
