package io.github.atengk.boot.oauth2.server.spi;

import io.github.atengk.boot.oauth2.server.model.OAuth2Client;

/**
 * OAuth 2.0 客户端加载与密码学委托核验 SPI
 * 负责按 {@code clientId} 加载零秘钥 {@link OAuth2Client}，并将客户端秘钥核验收敛至实现方内部执行，
 * 防止秘钥哈希跨进程或跨持久层边界外泄
 *
 * @author Ateng
 * @since 2026-12-14
 */
public interface OAuth2ClientLoader {

    /**
     * 根据客户端标识加载客户端公开配置
     *
     * @param clientId 客户端唯一标识
     * @return 客户端配置；不存在时返回 {@code null}
     */
    OAuth2Client loadByClientId(String clientId);

    /**
     * 在可选租户上下文下加载客户端公开配置（默认委托至 {@link #loadByClientId(String)}）
     *
     * @param clientId 客户端唯一标识
     * @param tenantId 可选多租户标识
     * @return 客户端配置；不存在时返回 {@code null}
     */
    default OAuth2Client loadByClientId(String clientId, String tenantId) {
        return loadByClientId(clientId);
    }

    /**
     * 委托核验机密客户端原始秘钥是否正确
     *
     * @param clientId  客户端唯一标识
     * @param rawSecret 请求传入的原始明文秘钥
     * @return 校验通过返回 {@code true}；客户端不存在、无秘钥或秘钥不匹配返回 {@code false}
     */
    boolean verifyClientSecret(String clientId, String rawSecret);

    /**
     * 在可选租户上下文下委托核验机密客户端秘钥（默认委托至 {@link #verifyClientSecret(String, String)}）
     *
     * @param clientId  客户端唯一标识
     * @param rawSecret 请求传入的原始明文秘钥
     * @param tenantId  可选多租户标识
     * @return 校验通过返回 {@code true}
     */
    default boolean verifyClientSecret(String clientId, String rawSecret, String tenantId) {
        return verifyClientSecret(clientId, rawSecret);
    }
}
