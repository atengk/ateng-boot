package io.github.atengk.boot.sample.oauth2.server.controller;

import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.core.util.BusinessAssert;
import io.github.atengk.boot.core.util.PasswordUtil;
import io.github.atengk.boot.core.util.RsaUtil;
import io.github.atengk.boot.oauth2.server.client.InMemoryOAuth2ClientLoader;
import io.github.atengk.boot.oauth2.server.crypto.LocalRsaJwsKeyManager;
import io.github.atengk.boot.oauth2.server.enums.OAuth2ClientAuthMethod;
import io.github.atengk.boot.oauth2.server.enums.OAuth2ClientType;
import io.github.atengk.boot.oauth2.server.enums.OAuth2KeyStatus;
import io.github.atengk.boot.oauth2.server.model.OAuth2Client;
import io.github.atengk.boot.oauth2.server.model.OAuth2SigningKey;
import io.github.atengk.boot.oauth2.server.spi.OAuth2ClientLoader;
import io.github.atengk.boot.oauth2.server.spi.OAuth2JwkSetProvider;
import io.github.atengk.boot.oauth2.server.spi.OAuth2JwsSigner;
import io.github.atengk.boot.sample.oauth2.server.dto.ClientRegisterRequest;
import io.github.atengk.boot.sample.oauth2.server.dto.KeyRotateRequest;
import io.github.atengk.boot.sample.oauth2.server.vo.JwksStatusVO;
import io.github.atengk.boot.sample.oauth2.server.vo.RegisteredClientVO;
import io.github.atengk.boot.satoken.annotation.Anonymous;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.security.KeyPair;
import java.security.PublicKey;
import java.util.List;
import java.util.Set;

/**
 * OAuth 2.0 客户端动态注册与 JWKS 非对称公钥平滑轮换治理控制器
 * <p>
 * 为便于本地交互演示与自动化集成自验标示 {@link Anonymous}；生产环境接入管理后台时应移除匿名注解并施加管理员角色守卫。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Anonymous
@RestController
@RequestMapping("/sample/oauth2-server/governance")
@RequiredArgsConstructor
public class OAuth2GovernanceController {

    private final OAuth2ClientLoader clientLoader;
    private final ObjectProvider<LocalRsaJwsKeyManager> localKeyManagerProvider;
    private final OAuth2JwkSetProvider jwkSetProvider;
    private final OAuth2JwsSigner jwsSigner;

    /**
     * 查询当前已注册的全部客户端零秘钥公开配置视图
     *
     * @return 客户端视图列表
     */
    @GetMapping("/clients")
    public Result<List<RegisteredClientVO>> listClients() {
        InMemoryOAuth2ClientLoader inMemoryLoader = requireInMemoryClientLoader();
        List<RegisteredClientVO> views = inMemoryLoader.listClients().stream()
                .map(RegisteredClientVO::from)
                .toList();
        return Result.success(views);
    }

    /**
     * 运行期动态注册 OAuth 2.0 客户端（机密客户端强制经 {@link PasswordUtil#hash} 慢哈希编码入库）
     *
     * @param dto 客户端注册请求
     * @return 零秘钥公开客户端视图
     */
    @PostMapping("/clients")
    public Result<RegisteredClientVO> registerClient(@Valid @RequestBody ClientRegisterRequest dto) {
        InMemoryOAuth2ClientLoader inMemoryLoader = requireInMemoryClientLoader();

        Set<OAuth2ClientAuthMethod> authMethods = dto.getTokenEndpointAuthMethods();
        if (authMethods == null || authMethods.isEmpty()) {
            authMethods = dto.getClientType() == OAuth2ClientType.PUBLIC
                    ? Set.of(OAuth2ClientAuthMethod.NONE)
                    : Set.of(OAuth2ClientAuthMethod.CLIENT_SECRET_BASIC, OAuth2ClientAuthMethod.CLIENT_SECRET_POST);
        }

        OAuth2Client client = OAuth2Client.builder()
                .clientId(dto.getClientId())
                .clientName(dto.getClientName())
                .clientType(dto.getClientType())
                .tokenEndpointAuthMethods(authMethods)
                .authorizedGrantTypes(dto.getAuthorizedGrantTypes())
                .redirectUris(dto.getRedirectUris())
                .postLogoutRedirectUris(dto.getPostLogoutRedirectUris())
                .allowedScopes(dto.getAllowedScopes())
                .requirePkce(dto.getRequirePkce())
                .autoApprove(dto.isAutoApprove())
                .tenantId(dto.getTenantId())
                .build();

        if (client.isPublicClient()) {
            inMemoryLoader.registerPublic(client);
        } else {
            BusinessAssert.hasText(dto.getRawClientSecret(), "注册机密客户端时 rawClientSecret 不能为空");
            String encodedSecret = PasswordUtil.hash(dto.getRawClientSecret());
            inMemoryLoader.register(client, encodedSecret);
        }
        return Result.success(RegisteredClientVO.from(client));
    }

    /**
     * 对称注销指定客户端注册记录
     *
     * @param clientId 客户端标识
     * @return 存在并已移除返回 true
     */
    @DeleteMapping("/clients/{clientId}")
    public Result<Boolean> unregisterClient(@PathVariable("clientId") String clientId) {
        InMemoryOAuth2ClientLoader inMemoryLoader = requireInMemoryClientLoader();
        return Result.success(inMemoryLoader.unregister(clientId));
    }

    /**
     * 查看当前激活签名 {@code kid} 与公钥环验签状态视图
     *
     * @return JWKS 状态视图
     */
    @GetMapping("/jwks")
    public Result<JwksStatusVO> getJwksStatus() {
        return Result.success(buildJwksStatus());
    }

    /**
     * 触发 RSA 2048 签名密钥平滑轮换（生成新 ACTIVE 密钥并按需将旧密钥降级为 RETIRED_VERIFY_ONLY）
     *
     * @param dto 可选轮换策略请求
     * @return 轮换后的 JWKS 状态视图
     */
    @PostMapping("/keys/rotate")
    public Result<JwksStatusVO> rotateKey(@RequestBody(required = false) KeyRotateRequest dto) {
        LocalRsaJwsKeyManager keyManager = requireLocalKeyManager();
        boolean keepPrevious = dto == null || dto.isKeepPreviousAsRetired();

        KeyPair keyPair = RsaUtil.generateKeyPair(RsaUtil.DEFAULT_KEY_SIZE);
        PublicKey publicKey = keyPair.getPublic();
        String newKid = RsaUtil.computeJwkThumbprint(publicKey);
        OAuth2SigningKey newActiveKey = new OAuth2SigningKey(
                newKid,
                "RS256",
                OAuth2KeyStatus.ACTIVE,
                publicKey,
                keyPair.getPrivate()
        );
        keyManager.rotateKey(newActiveKey, keepPrevious);
        return Result.success(buildJwksStatus());
    }

    /**
     * 将指定密钥降级为仅验签状态（{@code RETIRED_VERIFY_ONLY}）
     *
     * @param kid 密钥标识
     * @return 命中并降级成功返回 true
     */
    @PostMapping("/keys/{kid}/retire")
    public Result<Boolean> retireKey(@PathVariable("kid") String kid) {
        LocalRsaJwsKeyManager keyManager = requireLocalKeyManager();
        return Result.success(keyManager.retireKey(kid));
    }

    /**
     * 对称移除已过宽限期的公钥记录
     *
     * @param kid 密钥标识
     * @return 存在并已移除返回 true
     */
    @DeleteMapping("/keys/{kid}")
    public Result<Boolean> removeKey(@PathVariable("kid") String kid) {
        LocalRsaJwsKeyManager keyManager = requireLocalKeyManager();
        return Result.success(keyManager.removeKey(kid));
    }

    private InMemoryOAuth2ClientLoader requireInMemoryClientLoader() {
        BusinessAssert.isTrue(clientLoader instanceof InMemoryOAuth2ClientLoader,
                "当前 OAuth2ClientLoader 非内存注册表实现，不支持运行期内存动态增删");
        return (InMemoryOAuth2ClientLoader) clientLoader;
    }

    private LocalRsaJwsKeyManager requireLocalKeyManager() {
        LocalRsaJwsKeyManager manager = localKeyManagerProvider.getIfAvailable();
        BusinessAssert.notNull(manager, "当前未使用 LocalRsaJwsKeyManager 默认密钥管理器，无法执行本地轮换");
        return manager;
    }

    private JwksStatusVO buildJwksStatus() {
        List<JwksStatusVO.KeySummaryVO> summaries = jwkSetProvider.getVerificationKeys().stream()
                .map(key -> JwksStatusVO.KeySummaryVO.builder()
                        .kid(key.getKid())
                        .alg(key.getAlg())
                        .status(key.getStatus())
                        .algorithmType(key.getPublicKey().getAlgorithm())
                        .build())
                .toList();
        return JwksStatusVO.builder()
                .activeKeyId(jwsSigner.getActiveKeyId())
                .keyCount(summaries.size())
                .keys(summaries)
                .build();
    }
}
