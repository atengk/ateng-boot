package io.github.atengk.boot.oauth2.server.client;

import io.github.atengk.boot.oauth2.server.enums.OAuth2ClientAuthMethod;
import io.github.atengk.boot.oauth2.server.enums.OAuth2ClientType;
import io.github.atengk.boot.oauth2.server.enums.OAuth2GrantType;
import io.github.atengk.boot.oauth2.server.model.OAuth2Client;
import io.github.atengk.boot.oauth2.server.properties.OAuth2ServerProperties;
import io.github.atengk.boot.oauth2.server.spi.OAuth2ClientLoader;
import io.github.atengk.boot.oauth2.server.support.OAuth2SecretVerifier;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 基于纯 JDK 17 {@link ReentrantLock} 的内存客户端注册表与委托核验器
 * 初始化自动加载 YAML 预置客户端，支持运行期对称注册与注销，秘钥哈希仅存于注册表内部且不随 {@link OAuth2Client} 外泄
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Slf4j
public class InMemoryOAuth2ClientLoader implements OAuth2ClientLoader {

    private final ReentrantLock lock = new ReentrantLock();
    private final Map<String, RegisteredClient> registry = new LinkedHashMap<>();

    public InMemoryOAuth2ClientLoader() {
        this(null);
    }

    public InMemoryOAuth2ClientLoader(OAuth2ServerProperties properties) {
        if (properties != null && properties.getClients() != null) {
            for (Map.Entry<String, OAuth2ServerProperties.ClientItemProperties> entry : properties.getClients().entrySet()) {
                String clientId = entry.getKey();
                OAuth2ServerProperties.ClientItemProperties item = entry.getValue();
                if (clientId == null || clientId.isBlank() || item == null) {
                    continue;
                }
                OAuth2Client client = toClient(clientId.trim(), item);
                String secret = item.getClientSecret();
                if (!client.isPublicClient() && OAuth2SecretVerifier.isNoopEncoded(secret)) {
                    log.warn("OAuth2 客户端 [{}] 配置了 {{noop}} 明文测试秘钥，生产环境请切换为 {{pbkdf2}} 或 {{bcrypt}} 哈希",
                            client.getClientId());
                }
                registry.put(client.getClientId(), new RegisteredClient(client, secret));
            }
        }
    }

    /**
     * 注册或覆盖机密客户端配置及其已编码秘钥
     *
     * @param client        零秘钥客户端模型
     * @param encodedSecret 已编码秘钥（如 $pbkdf2-sha256$... / {pbkdf2}... / {bcrypt}... / {noop}...）
     */
    public void register(OAuth2Client client, String encodedSecret) {
        if (client == null) {
            throw new IllegalArgumentException("注册的 OAuth2Client 不能为 null");
        }
        if (!client.isPublicClient() && (encodedSecret == null || encodedSecret.isBlank())) {
            throw new IllegalArgumentException("机密客户端 [" + client.getClientId() + "] 必须提供已编码客户端秘钥");
        }
        if (!client.isPublicClient() && OAuth2SecretVerifier.isNoopEncoded(encodedSecret)) {
            log.warn("OAuth2 客户端 [{}] 使用 {{noop}} 明文测试秘钥注册，仅限本地与测试环境使用", client.getClientId());
        }
        lock.lock();
        try {
            registry.put(client.getClientId(), new RegisteredClient(client, encodedSecret));
        } finally {
            lock.unlock();
        }
    }

    /**
     * 注册公开客户端（无需客户端秘钥）
     *
     * @param client 公开客户端模型
     */
    public void registerPublic(OAuth2Client client) {
        if (client == null) {
            throw new IllegalArgumentException("注册的 OAuth2Client 不能为 null");
        }
        if (!client.isPublicClient()) {
            throw new IllegalArgumentException("registerPublic 仅允许注册 PUBLIC 类型客户端: " + client.getClientId());
        }
        lock.lock();
        try {
            registry.put(client.getClientId(), new RegisteredClient(client, null));
        } finally {
            lock.unlock();
        }
    }

    /**
     * 按客户端标识对称注销已注册客户端
     *
     * @param clientId 客户端标识
     * @return 原注册表存在并已移除返回 {@code true}
     */
    public boolean unregister(String clientId) {
        if (clientId == null || clientId.isBlank()) {
            return false;
        }
        lock.lock();
        try {
            return registry.remove(clientId.trim()) != null;
        } finally {
            lock.unlock();
        }
    }

    /**
     * 判断客户端是否已注册
     *
     * @param clientId 客户端标识
     * @return true 表示存在
     */
    public boolean contains(String clientId) {
        if (clientId == null || clientId.isBlank()) {
            return false;
        }
        lock.lock();
        try {
            return registry.containsKey(clientId.trim());
        } finally {
            lock.unlock();
        }
    }

    /**
     * 列出当前全部已注册客户端零秘钥公开视图
     *
     * @return 不可变客户端列表
     */
    public List<OAuth2Client> listClients() {
        lock.lock();
        try {
            if (registry.isEmpty()) {
                return Collections.emptyList();
            }
            List<OAuth2Client> list = new ArrayList<>(registry.size());
            for (RegisteredClient entry : registry.values()) {
                list.add(entry.client());
            }
            return Collections.unmodifiableList(list);
        } finally {
            lock.unlock();
        }
    }

    @Override
    public OAuth2Client loadByClientId(String clientId) {
        if (clientId == null || clientId.isBlank()) {
            return null;
        }
        lock.lock();
        try {
            RegisteredClient entry = registry.get(clientId.trim());
            return entry != null ? entry.client() : null;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public boolean verifyClientSecret(String clientId, String rawSecret) {
        if (clientId == null || clientId.isBlank() || rawSecret == null || rawSecret.isEmpty()) {
            return false;
        }
        final RegisteredClient entry;
        lock.lock();
        try {
            entry = registry.get(clientId.trim());
        } finally {
            lock.unlock();
        }
        if (entry == null || entry.client().isPublicClient()) {
            return false;
        }
        return OAuth2SecretVerifier.matches(rawSecret, entry.encodedSecret());
    }

    private static OAuth2Client toClient(String clientId, OAuth2ServerProperties.ClientItemProperties item) {
        OAuth2ClientType type = item.getClientType() != null
                ? item.getClientType() : OAuth2ClientType.CONFIDENTIAL;

        Set<OAuth2ClientAuthMethod> authMethods = item.getTokenEndpointAuthMethods();
        if (authMethods == null || authMethods.isEmpty()) {
            authMethods = type == OAuth2ClientType.PUBLIC
                    ? Set.of(OAuth2ClientAuthMethod.NONE)
                    : new LinkedHashSet<>(List.of(
                    OAuth2ClientAuthMethod.CLIENT_SECRET_BASIC,
                    OAuth2ClientAuthMethod.CLIENT_SECRET_POST));
        }

        Set<OAuth2GrantType> grantTypes = item.getAuthorizedGrantTypes();
        if (grantTypes == null || grantTypes.isEmpty()) {
            grantTypes = type == OAuth2ClientType.PUBLIC
                    ? new LinkedHashSet<>(List.of(OAuth2GrantType.AUTHORIZATION_CODE, OAuth2GrantType.REFRESH_TOKEN))
                    : new LinkedHashSet<>(List.of(
                    OAuth2GrantType.AUTHORIZATION_CODE,
                    OAuth2GrantType.REFRESH_TOKEN,
                    OAuth2GrantType.CLIENT_CREDENTIALS));
        }

        return OAuth2Client.builder()
                .clientId(clientId)
                .clientName(item.getClientName())
                .clientType(type)
                .tokenEndpointAuthMethods(authMethods)
                .authorizedGrantTypes(grantTypes)
                .redirectUris(item.getRedirectUris())
                .postLogoutRedirectUris(item.getPostLogoutRedirectUris())
                .allowedScopes(item.getAllowedScopes())
                .requirePkce(item.getRequirePkce())
                .autoApprove(item.isAutoApprove())
                .accessTokenTtl(item.getAccessTokenTtl())
                .refreshTokenTtl(item.getRefreshTokenTtl())
                .refreshTokenMaxLifetime(item.getRefreshTokenMaxLifetime())
                .idTokenTtl(item.getIdTokenTtl())
                .tenantId(item.getTenantId())
                .metadata(item.getMetadata())
                .build();
    }

    private record RegisteredClient(OAuth2Client client, String encodedSecret) {
    }
}
