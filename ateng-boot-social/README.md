# ateng-boot-social 第三方社会化登录与 OAuth2 / OIDC Starter

> 基于 **Spring Boot `3.3.13` + Spring 6 `RestClient` + JDK 17** 纯原生构建的企业级第三方社会化登录与 OAuth2 / OIDC 基础设施底座（零第三方 HTTP/JOSE 重型依赖）。内置企业微信（`WECOM`）、钉钉（`DINGTALK`）、飞书（`FEISHU`）、微信开放平台（`WECHAT_OPEN`）、`GITHUB`、`GITEE` 与标准通用 `OIDC` 七大主流平台适配器并支持 `SocialOAuthProvider` 深 SPI；默认以**非直签纯换码模式（`session.auto-issue=false`）**运行，亦支持按需开启多 `loginType` Sa-Token 会话签发与全生命周期账号绑定闭环。

---

## 0. 特性与公共 API 全景速查矩阵

| 特性分类 | 特性名称 | 核心门面 / SPI / 模型 | 关键配置项 (`ateng.boot.social.*`) | 关键 API 签名 / 核心行为 | 锚定验证源头 (`*Test` / Sample) |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **核心门面** | 生成授权跳转 URL (含 PKCE / nonce / 回调覆写) | `SocialAuthTemplate` | `allowed-redirect-domains`, `state-timeout`, `apps.<key>.pkce` | `getAuthorizeUrl(appKey)` / `getAuthorizeUrl(appKey, context)` / `getAuthorizeUrl(appKey, context, stateTimeout)`（支持 `StateContext.callbackRedirectUri` 按次覆写并校验绝对 URL） | `SocialAuthTemplateTest` / `SocialExchangeController` |
| **核心门面** | 默认非直签纯协议换码 (Web 回调) | `SocialAuthTemplate` | `state-timeout`, `apps.<key>.ignore-check-state`, `reject-snapshot-user` | `exchangeUser(appKey, callback)` 返回 `SocialExchangeResult`（含 `socialUser` 与消费还原后的 `stateContext`，并在 7 大适配器回放一致的 `callbackRedirectUri`） | `SocialAuthTemplateTest` / `SocialExchangeController` |
| **核心门面** | 纯协议凭证直传换码 | `SocialAuthTemplate` | `apps.<key>.reject-snapshot-user` | `directExchangeUser(appKey, code)` / `directExchangeUser(appKey, callback)` | `SocialCustomProviderController` |
| **核心门面** | Web 回调编排认证登录 | `SocialAuthTemplate` | `session.auto-issue`, `session.default-login-type`, `apps.<key>.auto-sign-up` | `login(appKey, callback)` / `login(appKey, callback, options)` 返回 `LOGGED_IN` / `AUTHENTICATED` / `REQUIRE_BIND` | `SocialAuthTemplateTest` / `SocialOAuthLoginController` |
| **核心门面** | 凭据直传编排登录 | `SocialAuthTemplate` | `apps.<key>.auto-sign-up`, `reject-snapshot-user` | `directLogin(appKey, code)` / `directLogin(appKey, code, options)` / `directLogin(appKey, callback, options)` | `SocialCustomProviderController` |
| **核心门面** | 两阶段 BindTicket 绑定 | `SocialAuthTemplate` | `bind-ticket-timeout`, `session.auto-issue` | `bind(bindTicket, userId)` / `bind(bindTicket, userId, options)` / `bind(appKey, bindTicket, userId)` / `bind(appKey, bindTicket, userId, options)` | `SocialAccountBindController` |
| **核心门面** | 个人中心已登录直绑 | `SocialAuthTemplate` | `apps.<key>.reject-snapshot-user` | `bindDirect(userId, appKey, code)` / `bindDirect(userId, appKey, callback)` / `bindDirect(userId, appKey, callback, checkState)` | `SocialAccountBindController` |
| **核心门面** | 孤儿账号防卫安全解绑 | `SocialAuthTemplate` | 无 (`SocialUserDetailsService#canUnbind`) | `unbind(userId, appKey)`（阻断无密码无手机号唯一账号解绑并抛出 `7002`） | `SocialAccountBindController` |
| **核心门面** | 已绑定账号列表查询 | `SocialAuthTemplate` | 无 (保底返回空列表) | `listBoundAccounts(userId)` 返回 `List<SocialBoundAccount>`（严禁返回 `null`） | `SocialAccountBindController` |
| **核心门面** | 第三方令牌续期与吊销 | `SocialAuthTemplate` | `apps.<key>.*`, `oidc.*` | `refreshToken(appKey, refreshToken)` / `revokeToken(appKey, token)`（不支持抛出 `7011`） | `SocialOAuthLoginController` |
| **核心门面** | 平台、应用与会话路由治理 | `SocialAuthTemplate` | `session.default-login-type`, `apps.<key>.login-type` | `getAppConfig(appKey)`, `getRegisteredAppKeys()`, `registerProvider(...)`, `unregisterProvider(...)`, `getRegisteredProviderTypes()`, `resolveEffectiveLoginType(...)`, `isAutoIssueEnabled()` | `SocialOAuthLoginController` / `SocialExchangeController` |
| **内置平台** | 企业微信扫码（自建应用） | `WecomOAuthProvider` / `WecomAccessTokenStore` | `apps.<key>.wecom.*`, `wecom-token-key-prefix` | `WECOM`：默认 `wwlogin`（回退 `QRCONNECT`）、按 `(appKey, corpid, agentId)` 隔离提前 300s 刷新缓存、`user_ticket` 敏感详情 | `WecomOAuthProviderTest` / `SocialExchangeController` |
| **内置平台** | 钉钉新版 OAuth2 v1.0 | `DingtalkOAuthProvider` | `apps.<key>.dingtalk.*` | `DINGTALK`：`authCode`/`code` 换码、可选组织参数、`unionId` 回退 `openId`、`refreshToken` | `DingtalkFeishuWechatProviderTest` / `SocialOAuthLoginController` |
| **内置平台** | 飞书网页应用 | `FeishuOAuthProvider` | `apps.<key>.pkce` (默认启用 `S256`) | `FEISHU`：默认 `S256` PKCE、v2 令牌接口、`tenant_key` 作用域与 `refreshToken` | `DingtalkFeishuWechatProviderTest` / `SocialExchangeController` |
| **内置平台** | 微信开放平台网站扫码 | `WechatOpenOAuthProvider` | `apps.<key>.reject-snapshot-user` | `WECHAT_OPEN`：`snsapi_login` 扫码、`unionid`+`openid` 提取、`refreshToken` 与 `is_snapshotuser` 防卫 | `DingtalkFeishuWechatProviderTest` / `SocialExchangeController` |
| **内置平台** | GitHub 与 Gitee 适配器 | `GithubOAuthProvider` / `GiteeOAuthProvider` | `apps.<key>.github.fetch-emails`, `gitee.fetch-emails` | `GITHUB`（默认 `S256` PKCE、数字 `id`、已验证主邮箱）与 `GITEE`（v5 数字 `id`、`confirmed` 邮箱、`refreshToken`） | `GithubAndGiteeProviderTest` / `SocialExchangeController` |
| **内置平台** | 纯 JDK 17 标准通用 OIDC | `OidcOAuthProvider` / `OidcJwsVerifier` / `OidcMetadataManager` | `oidc.*`, `apps.<key>.oidc.*` | `OIDC`：Discovery/静态端点、9 算法白名单拒 `none`/`HS*`、Claims/`nonce`、30s 冷却、`userinfo.sub` 校对、HTTPS 强制 | `OidcJwsVerifierTest` / `OidcOAuthProviderTest` |
| **HTTP 与工厂** | 显式应用客户端与配置工厂 | `SocialHttpClient` (`RestClientSocialHttpClient`) / `SocialAppFactory` | `connect-timeout`, `read-timeout`, `proxy.*`, `apps.<key>.proxy.*` | `get`, `postForm`, `postJson`, `registerAppRestClient`, `unregisterAppRestClient`, `clearAppRestClients`, `setUrlRewriter`, `ensureAppClientConfigured` | `RestClientSocialHttpClientTest` / `SocialAppFactoryTest` |
| **扩展 SPI** | 平台协议扩展深 SPI | `SocialOAuthProvider` / `AbstractOAuth2Provider` / `SocialProviderRegistry` | `apps.<key>.provider` | `providerType()`, `buildAuthorizeUrl(...)`, `exchangeUser(...)`, `supportsPkce()`, `isPkceEnabled(...)`, `supportsNonce()`, `directExchangeUser(...)`, `refreshToken(...)`, `revokeToken(...)`, `resolveCallbackRedirectUri(...)` | `SampleWechatMiniProgramProvider` / `SampleEnterpriseSsoProvider` |
| **扩展 SPI** | 持久映射、动态切源与令牌存储 | `SocialUserDetailsService` / `SocialAppConfigProvider` / `WecomAccessTokenStore` | `wecom-token-key-prefix` | 本地用户反查/自动开户/绑定/解绑/列表查询；多租户动态配置热更新；企微令牌内存与 Redis 持久化 | `SampleSocialUserDetailsService` / `SampleSocialAppConfigProvider` |
| **扩展 SPI** | 会话、State 与 Ticket 存储 | `SocialSessionManager` / `SocialStateStore` / `BindTicketStore` | `session.*`, `state-*`, `bind-ticket-*`, `max-in-memory-cache-size` | 默认 `NoopSocialSessionManager` 绝不直签；`generateState`/`consume`；`createTicket`/`remove`（Redis 使用 Lua `GETDEL`） | `InMemorySocialStateStoreTest` / `RedisSocialStateStoreTest` / `SaTokenSocialSessionManagerTest` |
| **REST 控制器** | 可选内置统一端点 | `SocialAuthController` | `controller.enabled` (默认 `false`), `controller.prefix`, `allowed-redirect-domains` | `/render/{appKey}`（含可选 `callbackRedirectUri` 与非空白名单 Fail-Closed 守卫）, `/exchange/{appKey}`, `/callback/{appKey}`, `/direct-login/{appKey}`, `/bind/{appKey}`, `/bind-direct/{appKey}`, `/unbind/{appKey}`, `/refresh-token/{appKey}`, `/revoke-token/{appKey}`, `/bindings` | `SocialAuthControllerTest` / `SampleSocialIntegrationTest` |
| **领域模型** | 用户画像、令牌、结果与上下文 | `SocialUser`, `SocialToken`, `SocialCallback`, `SocialExchangeResult`, `SocialAuthResult`, `SocialAuthState`, `SocialBoundAccount`, `StateContext`, `SocialAuthorizeContext`, `SocialExchangeContext`, `SocialLoginOptions` | 无 | `SocialUser#getScopedUserId()` 防撞车、三态 `emailVerified`/`phoneVerified`、`StateContext#callbackRedirectUri` 与 `SocialExchangeContext#resolveCallbackRedirectUri()`、三态 `SocialAuthState` | `SocialUserTest` / `SocialTokenTest` / `StateContextAndOptionsTest` |
| **安全与异常** | 错误码 `7000`–`7013` 与校验器 | `SocialResultCode`, `SocialRedirectUriValidator` 与 10 个受控 `SocialException` 子类 | `allowed-redirect-domains`, `reject-snapshot-user` | `validate(...)`、`validateAbsoluteCallbackUri(...)`（RFC 6749 §3.1.2）、`hasConfiguredAllowedDomains(...)`、`7001`~`7013` 精准转译与 `cause` 链保留 | `SocialRedirectUriValidatorTest` / `SocialExceptionHierarchyTest` / `SampleSocialIntegrationTest` |
| **领域事件** | 认证、绑定、解绑与票据审计 | `SocialAuthenticatedEvent`, `SocialBoundEvent`, `SocialUnboundEvent`, `SocialBindTicketIssuedEvent` | 无 (Spring `ApplicationEvent`) | `isSessionIssued()` 区分已直签与待宿主签发；`getMaskedTicket()` 票据脱敏广播 | `SampleSocialEventListener` |

---

## 1. 模块定位与快速起步

`ateng-boot-social` 专注解决企业级第三方社会化登录与 OIDC 接入中的三方重型依赖污染（Jackson 2.x/3.x 冲突、Guava 传递绑定）、会话强制直签旁路风控、多账号体系 `loginType` 冲突、并发 `state` TOCTOU 重放及自建协议扩展困难等核心痛点。

### Maven 依赖引入

**方式一：已引入 `ateng-boot-bom`（推荐，免写版本号）**

```xml
<dependency>
    <groupId>io.github.atengk</groupId>
    <artifactId>ateng-boot-social</artifactId>
</dependency>
```

**方式二：独立引入（显式声明当前稳定版本号）**

```xml
<dependency>
    <groupId>io.github.atengk</groupId>
    <artifactId>ateng-boot-social</artifactId>
    <version>1.2.1</version>
</dependency>
```

> 若需启用分布式集群缓存与可选内置 Sa-Token 多账号体系会话签发，可按需引入 `ateng-boot-redis`（提供 `StringRedisTemplate`）与 `ateng-boot-satoken`（提供 `LoginHelper`）；二者缺省时自动降级为纯 JDK 17 有界内存缓存与 `NoopSocialSessionManager`。

### 60 秒默认非直签纯换码起步（1:1 提取自 Sample）

```yaml
ateng:
  boot:
    social:
      enabled: true
      allowed-redirect-domains:
        - "ateng.example.com"
        - "*.example.com"
      session:
        # 生产安全默认值：绝不旁路宿主登录风控自动直签会话
        auto-issue: false
      apps:
        github_app:
          provider: GITHUB
          client-id: YOUR_GITHUB_CLIENT_ID
          client-secret: YOUR_GITHUB_CLIENT_SECRET
          redirect-uri: https://ateng.example.com/sample/social/exchange/callback/github_app
```

```java
@RestController
@RequestMapping("/sample/social/exchange")
@RequiredArgsConstructor
public class SocialExchangeController {

    private final SampleSocialScenarioService scenarioService;

    @GetMapping("/render/{appKey}")
    public Result<String> renderAuthorizeUrl(
            @PathVariable("appKey") String appKey,
            @RequestParam(value = "redirectUrl", required = false) String redirectUrl,
            @RequestParam(value = "tenantId", required = false) String tenantId,
            @RequestParam(value = "callbackRedirectUri", required = false) String callbackRedirectUri) {
        return Result.success(scenarioService.generateAuthorizeUrl(appKey, redirectUrl, tenantId, callbackRedirectUri));
    }

    @RequestMapping(value = "/callback/{appKey}", method = {RequestMethod.GET, RequestMethod.POST})
    public Result<SocialExchangeResult> callbackExchange(
            @PathVariable("appKey") String appKey,
            SocialCallback callback) {
        return Result.success(scenarioService.exchangeUser(appKey, callback));
    }
}
```

---

## 2. 核心架构与设计不变量

```mermaid
flowchart TB
    subgraph Client["宿主认证中心与接入入口"]
        HOST["宿主业务 Service / 认证中心"]
        CTRL["内置 SocialAuthController（默认关闭, 支持多 loginType）"]
    end

    subgraph Facade["SocialAuthTemplate 双层核心门面"]
        EXCHANGE["纯协议换码层: getAuthorizeUrl / exchangeUser / directExchangeUser"]
        ORCH["可选编排层: login / directLogin / bind / bindDirect / unbind"]
    end

    subgraph Security["CSPRNG 防伪与有界 TTL 双模存储"]
        STATE["SocialStateStore（256-bit SecureRandom + 原子 consume + appKey 校验）"]
        TICKET["BindTicketStore（256-bit SecureRandom + 原子即焚）"]
        STORE["Redis Lua GETDEL / 纯 JDK ReentrantLock 有界缓存"]
    end

    subgraph SPI["深 SPI 与纯 Spring 6 RestClient"]
        REG["SocialProviderRegistry（7 大内置适配器 + 自定义 SocialOAuthProvider）"]
        FACTORY["SocialAppFactory（SocialAppConfigProvider 动态切源 + 指纹热更新）"]
        HTTP["SocialHttpClient / RestClientSocialHttpClient（显式 appKey 路由 + X-Trace-Id）"]
    end

    subgraph SessionSPI["可选持久化与会话管理"]
        USER["SocialUserDetailsService（跨号防卫 / 孤儿账号防卫）"]
        SESS["SocialSessionManager（默认 Noop -> AUTHENTICATED; 开启 auto-issue -> Sa-Token）"]
    end

    HOST --> EXCHANGE
    HOST --> ORCH
    CTRL --> EXCHANGE
    CTRL --> ORCH
    EXCHANGE --> STATE
    EXCHANGE --> REG
    ORCH --> STATE
    ORCH --> TICKET
    ORCH --> USER
    ORCH --> SESS
    STATE --> STORE
    TICKET --> STORE
    REG --> FACTORY
    REG --> HTTP
```

### 八项核心设计不变量

1. **默认非直签纯换码首选**：默认 `ateng.boot.social.session.auto-issue=false` 装配 `NoopSocialSessionManager`，推荐使用 `exchangeUser(...)` 仅返回标准化 `SocialUser` 与还原后 `StateContext`，确保宿主风控、二次核验与防爆破审计不被旁路。
2. **显式响应与持久层绝对隔离**：控制器统一显式返回强类型 `Result<T>`；传输边界严禁暴露持久层实体或明文 `clientSecret`（参考样例 `SocialAppConfigView`）。
3. **256-bit CSPRNG 与原子防重放**：`state`、PKCE `code_verifier`、OIDC `nonce` 与 `bindTicket` 全量使用 `SecureRandom` 生成 32 字节（43 位 Base64URL）高熵令牌；换码前置原子 `consume(state)` 并强制比对 `StateContext.appKey`，根除 TOCTOU 与跨应用串用。
4. **`SocialUser` 身份四元组与防撞车复合键**：通过 `provider`、`appKey`、`tenantScopeId`、`providerUserId` 及 `getScopedUserId()`（非空时输出 `tenantScopeId + "#" + providerUserId`）杜绝多企业或不同 OIDC 发行方同号撞车；`emailVerified`/`phoneVerified` 采用三态 `Boolean`（`true`/`false`/`null`），阻止未验证邮箱自动合并导致账号接管。
5. **纯 JDK 17 虚拟线程友好缓存**：单机内存缓存（`BoundedTtlStore`）与分片并发锁统一使用 `ReentrantLock`（零 `synchronized`），避免 JDK 21+ 虚拟线程 Carrier Pinning，且全量支持可变 `Clock` 与容量上限淘汰。
6. **四级多 `loginType` 严格隔离路由**：彻底消除静态 `StpUtil` 硬编码，通过 `LoginHelper.getStpLogic(resolvedLoginType)` 按“请求参数 > `apps.<key>.login-type` > `session.default-login-type` > `LoginHelper.getPrimaryLoginType()`”四级优先级路由会话。
7. **因果异常链与全链路凭据脱敏**：所有外部通信异常均转译为对应 `SocialResultCode` 受控异常并 100% 保留原始 `cause` 链，经 `SocialRandomUtil.maskSensitive` 遮蔽 `clientSecret`、`corpsecret`、`access_token`、`refresh_token` 与 `id_token`。
8. **双模自动升级平滑降级**：存在 `StringRedisTemplate` 时 `SocialStateStore`、`BindTicketStore` 与 `WecomAccessTokenStore` 自动激活 Redis 分布式存储（State/Ticket 基于 Lua `GETDEL` 原子销毁）；无 Redis 时自动降级纯 JDK 内存有界缓存。

---

## 3. 能力领域一：默认非直签纯换码与七大内置平台实战

### 3.1 默认非直签纯协议换码与 `StateContext` 还原

```yaml
ateng:
  boot:
    social:
      session:
        auto-issue: false
      allowed-redirect-domains:
        - "ateng.example.com"
        - "*.example.com"
```

```java
// 1. 生成携带多租户与深链上下文的高熵授权 URL（支持自动拼接 S256 PKCE 与 OIDC nonce）
StateContext context = StateContext.builder()
        .redirectUrl("https://ateng.example.com/home")
        .tenantId("t_github")
        .build();
String authorizeUrl = socialAuthTemplate.getAuthorizeUrl("github_app", context);

// 2. 回调执行纯协议换码：零依赖 SocialUserDetailsService 与 SocialSessionManager
SocialExchangeResult exchangeResult = socialAuthTemplate.exchangeUser(
        "github_app",
        SocialCallback.builder().code(code).state(state).build()
);
SocialUser socialUser = exchangeResult.getSocialUser();
String restoredTenantId = exchangeResult.getStateContext().getTenantId();
```

- **机制与边界**：`exchangeUser` 在向第三方发起任何 HTTP 请求之前，已通过 `stateStore.consume(state)` 原子销毁 `state` 并校对 `StateContext.appKey.equals(appKey)`；多租户 `tenantId` 随服务端 `StateContext` 原样还原，严禁通过浏览器 URL 明文透传信任参数。

### 3.2 标准通用 `OIDC` 适配器与五道安全红线

```yaml
ateng:
  boot:
    social:
      oidc:
        discovery-cache-ttl: 1h
        jwks-cache-ttl: 10m
        jwks-refresh-cooldown: 30s
        clock-skew: 60s
        allow-insecure-http: false
      apps:
        oidc_keycloak_app:
          provider: OIDC
          client-id: YOUR_OIDC_CLIENT_ID
          client-secret: YOUR_OIDC_CLIENT_SECRET
          redirect-uri: https://ateng.example.com/sample/social/exchange/callback/oidc_keycloak_app
          oidc:
            issuer-uri: https://idp.ateng.example.com/realms/enterprise
            fetch-user-info: true
```

```java
// 与所有平台保持统一编程契约：框架自动完成 Discovery、PKCE/nonce 生成与五道防线校验
String authUrl = scenarioService.generateAuthorizeUrl("oidc_keycloak_app", null, "ent_01");
SocialExchangeResult result = scenarioService.exchangeUser("oidc_keycloak_app",
        SocialCallback.builder().code(code).state(state).build());

SocialUser oidcUser = result.getSocialUser();
// tenantScopeId 映射自 verified iss，scopedUserId 自动输出 iss#sub 防跨发行方撞车
String scopedUserId = oidcUser.getScopedUserId();
Boolean emailVerified = oidcUser.getEmailVerified();
```

- **机制与边界（五道红线）**：
  1. **非对称算法白名单**：纯 JDK `KeyFactory` 与 `Signature` 仅放行 `RS256/384/512`、`PS256/384/512`（`RSASSA-PSS`）与 `ES256/384/512`（P1363 格式）；无条件拒绝 `alg=none` 与任何 `HS*` 对称算法（抛出 `7012 SOCIAL_OIDC_TOKEN_INVALID`）。
  2. **必校 Claims 与恒定时间 `nonce`**：核验 `iss`、`sub`、`aud`（多值 `aud` 强制校对 `azp == clientId`）、`exp`/`nbf`（支持实例或全局 `clockSkew`）及 `CryptoUtil.constantTimeEquals` 比对 `nonce`。
  3. **有界缓存与 30s 防 DoS 冷却**：Discovery 与 JWKS 均采用纯 JDK `BoundedTtlStore`；遇到未知 `kid` 最多触发 1 次强制刷新 JWKS 完成密钥轮换，并按单 `issuer` 施加 `30s` 冷却窗口防恶意伪造随机 `kid` 穿透上游。
  4. **`userinfo` 强一致校对**：启用 `fetchUserInfo` 且存在端点时强校 `userinfo.sub == id_token.sub`（不等立即抛出 `7012`）；缺失端点或关闭时安全回退 `id_token`。
  5. **HTTPS 强制防卫**：所有 OIDC 端点默认强制 `https://`，仅在显式设置 `allow-insecure-http: true` 时放行内网或本地开发 `http://`；若为内网未暴露 Discovery 的 IdP，可同步配置静态 `authorization-uri`、`token-uri`、`jwks-uri` 跳过 Discovery 拉取。

### 3.3 企业微信扫码（`WECOM`）

```yaml
ateng:
  boot:
    social:
      wecom-token-key-prefix: "social:wecom:access_token:"
      apps:
        wecom_app:
          provider: WECOM
          client-id: YOUR_WECOM_CORPID
          client-secret: YOUR_WECOM_CORPSECRET
          redirect-uri: https://ateng.example.com/sample/social/exchange/callback/wecom_app
          wecom:
            agent-id: "YOUR_WECOM_AGENT_ID"
            login-mode: WWLOGIN
            wecom-login-type: CorpApp
            lang: zh
            fetch-user-detail: true
```

```java
SocialExchangeResult wecomResult = scenarioService.exchangeUser("wecom_app",
        SocialCallback.builder().code(code).state(state).build());
SocialUser wecomUser = wecomResult.getSocialUser();
// tenantScopeId = corpid，providerUserId = userid（无则回退 open_userid），scopedUserId = corpid#userid
String scopedId = wecomUser.getScopedUserId();
String mobile = wecomUser.getPhone();
```

- **机制与边界**：默认对接 `login.work.weixin.qq.com/wwlogin/sso/login`（可配置 `login-mode: QRCONNECT` 回退旧版入口）；企业 `access_token` 严格按 `(appKey, corpid, agentId)` 隔离存储并采用 64 分片 `ReentrantLock` 防并发击穿、提前 `300s` 过期刷新，遇到 `40014`/`42001` 自动驱逐重试 1 次；敏感详情换取异常时自动降级保留基础 `userid`。

### 3.4 钉钉新版 OAuth2（`DINGTALK`）、飞书（`FEISHU`）与微信开放平台（`WECHAT_OPEN`）

```yaml
ateng:
  boot:
    social:
      apps:
        dingtalk_app:
          provider: DINGTALK
          client-id: YOUR_DINGTALK_CLIENT_ID
          client-secret: YOUR_DINGTALK_CLIENT_SECRET
          redirect-uri: https://ateng.example.com/sample/social/login/callback/dingtalk_app
          login-type: ADMIN
          dingtalk:
            corp-id: dt_corp_01
            exclusive-login: false
        feishu_app:
          provider: FEISHU
          client-id: YOUR_FEISHU_APP_ID
          client-secret: YOUR_FEISHU_APP_SECRET
          redirect-uri: https://ateng.example.com/sample/social/exchange/callback/feishu_app
        wechat_open_app:
          provider: WECHAT_OPEN
          client-id: YOUR_WECHAT_OPEN_APPID
          client-secret: YOUR_WECHAT_OPEN_APPSECRET
          redirect-uri: https://ateng.example.com/sample/social/exchange/callback/wechat_open_app
          reject-snapshot-user: true
```

```java
// 飞书（默认 S256 PKCE + tenant_key）与微信开放平台（提取 unionid/openid + 快照虚拟号防卫）
SocialExchangeResult feishuResult = scenarioService.exchangeUser("feishu_app",
        SocialCallback.builder().code(code).state(state).build());
SocialExchangeResult wxOpenResult = scenarioService.exchangeUser("wechat_open_app",
        SocialCallback.builder().code(code).state(state).build());
```

- **机制与边界**：
  - `DINGTALK` 对接新版 `v1.0/oauth2/userAccessToken` 与 `v1.0/contact/users/me`（支持 `authCode` 与 `code` 回调字段），`providerUserId` 优先 `unionId` 回退 `openId`；
  - `FEISHU` 默认开启 `S256` PKCE（可设 `pkce: false` 关闭），提取 `tenant_key` 至 `tenantScopeId`；
  - `WECHAT_OPEN` 基于 `snsapi_login` 扫码拉取 `unionid` 与 `openid`（`providerUserId=openid`），若上游返回 `is_snapshotuser=1` 且开启 `reject-snapshot-user=true` 则立即抛出 `7009 SocialSnapshotUserException`。

### 3.5 GitHub（`GITHUB`）与 Gitee（`GITEE`）

```yaml
ateng:
  boot:
    social:
      apps:
        github_app:
          provider: GITHUB
          client-id: YOUR_GITHUB_CLIENT_ID
          client-secret: YOUR_GITHUB_CLIENT_SECRET
          redirect-uri: https://ateng.example.com/sample/social/exchange/callback/github_app
          github:
            fetch-emails: true
        gitee_app:
          provider: GITEE
          client-id: YOUR_GITEE_CLIENT_ID
          client-secret: YOUR_GITEE_CLIENT_SECRET
          redirect-uri: https://ateng.example.com/sample/social/exchange/callback/gitee_app
          gitee:
            fetch-emails: true
```

```java
SocialExchangeResult githubResult = scenarioService.exchangeUser("github_app",
        SocialCallback.builder().code(code).state(state).build());
// 仅当 /user/emails 返回 primary && verified 邮箱时置 emailVerified=true，绝不信任未验证主邮箱
Boolean trustedEmail = githubResult.getSocialUser().getEmailVerified();
```

- **机制与边界**：`GITHUB` 与 `GITEE` 均采用平台不可变数字 `id` 字符串作为 `providerUserId`（避免用户改 `login` 登录名引发漂移）；`GITHUB` 默认开启 `S256` PKCE 且不支持刷新与吊销（调用 `refreshToken`/`revokeToken` 抛出 `7011`），`GITEE` 支持 `refreshToken` 续期。

### 3.6 多域名按次覆写 `callbackRedirectUri` 与换码一致回放（RFC 6749 §4.1.3）

```yaml
ateng:
  boot:
    social:
      allowed-redirect-domains:
        - "ateng.example.com"
        - "*.example.com"
        - "localhost"
      apps:
        github_app:
          provider: GITHUB
          client-id: YOUR_GITHUB_CLIENT_ID
          client-secret: YOUR_GITHUB_CLIENT_SECRET
          redirect-uri: http://localhost:8080/sample/social/exchange/callback/github_app
```

```java
// 1. 站内相对深链 redirectUrl 与协议级绝对 callbackRedirectUri 共存（提取自 SampleSocialScenarioService 与 SampleSocialIntegrationTest）
StateContext context = StateContext.builder()
        .redirectUrl("/workspace/home")
        .tenantId("t_spa")
        .callbackRedirectUri("https://tenant-a.example.com/oauth/callback")
        .build();
String authorizeUrl = socialAuthTemplate.getAuthorizeUrl("github_app", context);

// 2. 换码阶段仅采信服务端 State 中固化的 callbackRedirectUri（绝不信任回调侧额外入参）
SocialExchangeResult exchangeResult = socialAuthTemplate.exchangeUser(
        "github_app",
        SocialCallback.builder().code(code).state(state).build()
);
String restoredDeepLink = exchangeResult.getStateContext().getRedirectUrl();
String restoredCallbackUri = exchangeResult.getStateContext().getCallbackRedirectUri();
```

- **机制与边界**：
  - **双语义严格隔离**：`StateContext.redirectUrl` 专用于换码后的站内落地跳转（放行 `/workspace/home` 等单斜杠相对路径，绝不发往第三方 IdP）；`StateContext.callbackRedirectUri` 用于按次覆写静态 `SocialAppConfig.redirectUri`。
  - **RFC 6749 §3.1.2 安全校验**：生成 State 前先调用 `SocialRedirectUriValidator.validateAbsoluteCallbackUri`（对空值 Fail-Fast，拒绝控制字符/CRLF、危险伪协议、相对路径、`userinfo` 与 `#fragment`，且历史开关 `ignore-check-redirect-uri` 绝不豁免安全校验）。
  - **全适配器一致回放**：7 个内置适配器在 `buildAuthorizeUrl` 均调用 `AbstractOAuth2Provider#resolveCallbackRedirectUri`（其中 `WECOM` 覆盖 `WWLOGIN` 与 `QRCONNECT` 双模式）；`FEISHU`、`GITEE`、`GITHUB` 与 `OIDC` 在换码请求体同步回放一致的 `redirect_uri`，`bindDirect(..., checkState=true)` 同样从服务端 State 还原回放。
  - **双层白名单防卫**：直调 `SocialAuthTemplate` 时复用 `allowed-redirect-domains`（非空强校、为空放行以兼容数据库驱动的多租户动态域名）；启用内置公网 `SocialAuthController#renderAuthorizeUrl` 且传入非空 `callbackRedirectUri` 时，强制要求已配置非空 `allowed-redirect-domains`（否则直接抛出 `7008`）。

---

## 4. 能力领域二：显式会话直签、四级多 `loginType` 治理与令牌生命周期

### 4.1 显式开启 `session.auto-issue=true` 与四级多 `loginType` 隔离

```yaml
ateng:
  boot:
    social:
      session:
        auto-issue: true
        default-login-type: USER
      apps:
        dingtalk_app:
          provider: DINGTALK
          client-id: YOUR_DINGTALK_CLIENT_ID
          client-secret: YOUR_DINGTALK_CLIENT_SECRET
          login-type: ADMIN
```

```java
// 控制器路由示例（提取自 SocialOAuthLoginController）：支持可选 loginType 覆盖应用级与全局默认配置
@RequestMapping(value = "/callback/{appKey}", method = {RequestMethod.GET, RequestMethod.POST})
public Result<SocialAuthResult> loginCallback(
        @PathVariable("appKey") String appKey,
        SocialCallback callback,
        @RequestParam(value = "loginType", required = false) String loginType,
        @RequestParam(value = "deviceType", required = false) String deviceType) {
    SocialLoginOptions options = SocialLoginOptions.builder()
            .loginType(hasText(loginType) ? loginType.trim() : null)
            .deviceType(hasText(deviceType) ? deviceType.trim() : "PC")
            .build();
    return Result.success(socialAuthTemplate.login(appKey, callback, options));
}
```

- **机制与边界**：`auto-issue=false` 时对已匹配本地用户的 `login(...)` 返回 `SocialAuthState.AUTHENTICATED`（`tokenInfo=null`，`sessionIssued=false`）；`auto-issue=true` 且类路径存在 `LoginHelper` 时签发对应 `StpLogic` 会话并返回 `SocialAuthState.LOGGED_IN`（`sessionIssued=true`）；未绑定本地用户且未开启 `auto-sign-up` 时一律签发高熵 `bindTicket` 并返回 `SocialAuthState.REQUIRE_BIND`。

### 4.2 内置 `SocialAuthController` 按需激活与开放重定向防卫（`7008`）

```yaml
ateng:
  boot:
    social:
      controller:
        enabled: true
        prefix: /auth/social
      allowed-redirect-domains:
        - "ateng.example.com"
        - "*.example.com"
```

```java
// 传入非白名单域名（如 https://evil.phishing.com/steal）将立即被 SocialRedirectUriValidator 拦截（7008）
StateContext context = StateContext.builder()
        .redirectUrl(redirectUrl)
        .tenantId(tenantId)
        .build();
String authorizeUrl = socialAuthTemplate.getAuthorizeUrl("github_app", context);
```

- **机制与边界**：内置 `SocialAuthController` 默认处于关闭状态（`controller.enabled=false`）；开启后所有端点均按 `Result<T>` 契约响应，其中 `/render/{appKey}` 支持可选 `callbackRedirectUri` 参数并在未配置非空 `allowed-redirect-domains` 时 Fail-Closed 阻断（`7008`），`/exchange/{appKey}` 始终不签发会话，`/callback/{appKey}` 与 `/bindings` 支持 `loginType` 参数动态路由多账号体系。

### 4.3 第三方令牌续期与授权吊销

```yaml
ateng:
  boot:
    social:
      apps:
        oidc_keycloak_app:
          provider: OIDC
          client-id: YOUR_OIDC_CLIENT_ID
          client-secret: YOUR_OIDC_CLIENT_SECRET
          oidc:
            issuer-uri: https://idp.ateng.example.com/realms/enterprise
```

```java
@PostMapping("/refresh-token/{appKey}")
public Result<SocialToken> refreshToken(
        @PathVariable("appKey") String appKey,
        @Valid @RequestBody SocialTokenRefreshRequest request) {
    return Result.success(socialAuthTemplate.refreshToken(appKey, request.getRefreshToken()));
}

@PostMapping("/revoke-token/{appKey}")
public Result<Void> revokeToken(
        @PathVariable("appKey") String appKey,
        @Valid @RequestBody SocialTokenRevokeRequest request) {
    socialAuthTemplate.revokeToken(appKey, request.getAccessToken());
    return Result.success();
}
```

- **机制与边界**：支持 `refreshToken` 的内置平台包括 `OIDC`（存在令牌端点）、`DINGTALK`、`FEISHU`、`WECHAT_OPEN`、`GITEE`；支持 `revokeToken` 的内置平台为 `OIDC`（配置了 `revocation_endpoint` 或 `revocationUri`）；其他未实现对应能力的平台或自定义 SPI 调用时统一受控抛出 `7011 SocialUnsupportedOperationException`。

---

## 5. 能力领域三：全生命周期账号绑定与安全防卫体系

### 5.1 两阶段 `BindTicket` 原子绑定与防重放（`7005`）

```yaml
ateng:
  boot:
    social:
      bind-ticket-timeout: 5m
      bind-ticket-key-prefix: "social:bind_ticket:"
```

```java
@PostMapping("/two-phase/{appKey}")
public Result<SocialAuthResult> twoPhaseBind(
        @PathVariable("appKey") String appKey,
        @Valid @RequestBody SocialBindRequest request) {
    SocialLoginOptions options = SocialLoginOptions.builder()
            .loginType(request.getLoginType())
            .deviceType(request.getDeviceType())
            .build();
    return Result.success(socialAuthTemplate.bind(
            appKey, request.getBindTicket(), request.getUserId(), options));
}
```

- **机制与边界**：当 `login` / `directLogin` 返回 `REQUIRE_BIND` 时，底座基于 256-bit `SecureRandom` 签发高熵 `bindTicket` 并发布 `SocialBindTicketIssuedEvent`（票据首尾掩码）；调用 `bind(...)` 时通过 `bindTicketStore.remove(bindTicket)` 执行一次性原子核销（Redis 环境为 Lua `GETDEL`）并校对 `appKey` 归属，重复提交立即抛出 `7005`。

### 5.2 个人中心已登录直绑与跨号抢占防卫（`7007`）

```yaml
ateng:
  boot:
    social:
      reject-snapshot-user: true
```

```java
@PostMapping("/direct/{appKey}")
public Result<SocialUser> directBind(
        @PathVariable("appKey") String appKey,
        @Valid @RequestBody SocialDirectBindRequest request) {
    SocialUser socialUser = (request.getState() != null && !request.getState().isBlank())
            ? socialAuthTemplate.bindDirect(request.getUserId(), appKey,
                    SocialCallback.builder().code(request.getCode()).state(request.getState()).build())
            : socialAuthTemplate.bindDirect(request.getUserId(), appKey, request.getCode());
    return Result.success(socialUser);
}
```

- **机制与边界**：无论是两阶段绑定还是已登录直绑，持久层写入前均强制调用 `SocialUserDetailsService#loadUserIdBySocialUser` 检测是否已归属其他本地账号；跨号抢占刚性抛出 `7007 SocialAlreadyBoundException`，同用户重复绑定保持幂等。

### 5.3 孤儿账号解绑防卫（`7002`）与多 `loginType` 已绑定列表

```yaml
ateng:
  boot:
    social:
      session:
        default-login-type: USER
```

```java
@PostMapping("/unbind/{appKey}")
public Result<Void> unbindUser(
        @PathVariable("appKey") String appKey,
        @Valid @RequestBody SocialUnbindRequest request) {
    socialAuthTemplate.unbind(request.getUserId(), appKey);
    return Result.success();
}

@GetMapping("/bindings")
public Result<List<SocialBoundAccount>> listBindings(
        @RequestParam(value = "userId", required = false) String userId,
        @RequestParam(value = "loginType", required = false) String loginType) {
    String effectiveLoginType = socialAuthTemplate.resolveEffectiveLoginType(null,
            loginType != null ? SocialLoginOptions.builder().loginType(loginType).build() : null);
    StpLogic stpLogic = LoginHelper.getStpLogic(effectiveLoginType);
    String targetUserId = (userId != null && !userId.isBlank())
            ? userId : (stpLogic != null && stpLogic.isLogin() ? stpLogic.getLoginIdAsString() : null);
    return Result.success(socialAuthTemplate.listBoundAccounts(targetUserId));
}
```

- **机制与边界**：解绑前置执行 `SocialUserDetailsService#canUnbind(userId, appKey)`，当本地用户既未设独立密码又未绑手机号（唯一登入凭据）时返回 `false`，底座拦截并抛出 `7002 SocialUnbindRejectedException`。

---

## 6. 深 SPI 扩展接管、多租户热更新与生产非功能边界

### 6.1 扩展自定义平台 SPI（小程序直传 / 企业私有 SSO）

将自定义实现注册为 Spring Bean 即可被 `SocialProviderRegistry` 自动发现，亦可通过 `socialAuthTemplate.registerProvider(...)` / `unregisterProvider(...)` 在运行期对称动态启停；继承 `AbstractOAuth2Provider` 的自定义适配器可直接调用 `resolveCallbackRedirectUri(config, context)` 零成本复用单次回调地址覆写与换码回放能力（1:1 提取自 Sample `SampleWechatMiniProgramProvider` 与 `SampleEnterpriseSsoProvider`）：

```java
@Component
public class SampleWechatMiniProgramProvider extends AbstractOAuth2Provider {

    public static final String PROVIDER_TYPE = "WECHAT_MINI_PROGRAM";
    private static final String CODE2SESSION_URL = "https://api.weixin.qq.com/sns/jscode2session";

    public SampleWechatMiniProgramProvider(SocialHttpClient httpClient) {
        super(httpClient);
    }

    @Override
    public String providerType() {
        return PROVIDER_TYPE;
    }

    @Override
    public String buildAuthorizeUrl(SocialAppConfig config, SocialAuthorizeContext context) {
        return CODE2SESSION_URL;
    }

    @Override
    public SocialUser exchangeUser(SocialAppConfig config, SocialCallback callback, SocialExchangeContext context) {
        return directExchangeUser(config, callback);
    }

    @Override
    public SocialUser directExchangeUser(SocialAppConfig config, SocialCallback callback) {
        String code = validateCallbackAndExtractCode(config, callback);
        Map<String, String> params = Map.of(
                "appid", config.getClientId(),
                "secret", config.getClientSecret(),
                "js_code", code,
                "grant_type", "authorization_code"
        );
        SocialHttpResponse response = httpClient.get(config.getAppKey(), CODE2SESSION_URL, params, null);
        Map<String, Object> data = parseJsonObjectOrThrow(response, config, "微信小程序 code2Session");
        String openId = getString(data, "openid");
        boolean snapshot = isTruthyFlag(data, "is_snapshotuser");
        return SocialUser.builder()
                .provider(PROVIDER_TYPE)
                .appKey(config.getAppKey())
                .providerUserId(openId)
                .openId(openId)
                .unionId(getString(data, "unionid"))
                .snapshotUser(snapshot)
                .rawAttributes(data)
                .build();
    }
}
```

### 6.2 SaaS 多租户动态切源、网络指纹热更新与领域事件监听

实现 `SocialAppConfigProvider` 即可基于数据库、Nacos 或 `TenantContextHolder` 按租户动态覆盖 `SocialAppConfig`。结合 `SocialAppFactory#ensureAppClientConfigured` 在代理或超时配置变更时原子重建专属 `RestClient`，同时严禁在查询视图中暴露 `clientSecret`：

```java
public SocialAppConfigView updateTenantAppNetwork(TenantAppNetworkUpdateRequest request) {
    SocialAppConfig updated = dynamicConfigProvider.updateNetworkConfig(
            request.getAppKey(),
            request.getTenantId(),
            Duration.ofSeconds(request.getConnectTimeoutSeconds()),
            Duration.ofSeconds(request.getReadTimeoutSeconds()),
            SocialProxyConfig.builder().type(Proxy.Type.HTTP)
                    .host(request.getProxyHost()).port(request.getProxyPort()).build()
    );
    socialAppFactory.ensureAppClientConfigured(updated.getAppKey(), updated);
    return SocialAppConfigView.from(updated);
}
```

### 6.3 统一业务错误码表 (`SocialResultCode`)

| 错误码 | 枚举常量 | 对应受控异常类 | 触发场景与防卫说明 |
| :--- | :--- | :--- | :--- |
| `7000` | `SOCIAL_ERROR` | `SocialException` | 通用社交模块受控基础异常 |
| `7001` | `SOCIAL_APP_NOT_FOUND` | `SocialAppNotFoundException` | 指定 `appKey` 未在动态 SPI 或静态 YAML 中配置 |
| `7002` | `SOCIAL_UNBIND_REJECTED` | `SocialUnbindRejectedException` | `canUnbind` 拦截孤儿死号解绑操作 |
| `7003` | `SOCIAL_AUTH_FAILED` | `SocialAuthException` | 授权拒签、缺失应用凭据或第三方平台业务 `errcode` 失败 |
| `7004` | `SOCIAL_STATE_INVALID` | `SocialStateExpiredException` | `state` 缺失、过期、已消费重放或 `appKey` 归属不匹配 |
| `7005` | `SOCIAL_BIND_TICKET_INVALID` | `SocialException` | `bindTicket` 非法、过期、已销毁或与目标 `appKey` 不一致 |
| `7006` | `SOCIAL_USER_NOT_FOUND` | `SocialException` | 未匹配到本地绑定用户（保留异常编码契约） |
| `7007` | `SOCIAL_ALREADY_BOUND` | `SocialAlreadyBoundException` | 第三方身份已归属其他本地用户，阻断跨号抢占冲突 |
| `7008` | `SOCIAL_REDIRECT_URI_INVALID` | `SocialRedirectUriInvalidException` | 重定向或协议回调地址包含伪协议、控制字符、相对路径/`userinfo`/`#fragment`（`callbackRedirectUri`）、未命中域名白名单或内置控制器覆写时未配非空白名单 |
| `7009` | `SOCIAL_SNAPSHOT_USER_REJECTED` | `SocialSnapshotUserException` | 微信快照页虚拟号且配置 `reject-snapshot-user=true` 阻断 |
| `7010` | `SOCIAL_PROVIDER_NOT_FOUND` | `SocialProviderNotFoundException` | 平台类型未注册至 `SocialProviderRegistry` |
| `7011` | `SOCIAL_OPERATION_UNSUPPORTED` | `SocialUnsupportedOperationException` | 平台不支持 `directExchangeUser`、`refreshToken` 或 `revokeToken` |
| `7012` | `SOCIAL_OIDC_TOKEN_INVALID` | `SocialOidcTokenException` | OIDC 算法拒绝、签名非法、Claims/`nonce` 不匹配、30s 冷却拦截或 `userinfo.sub` 不一致 |
| `7013` | `SOCIAL_HTTP_ERROR` | `SocialHttpException` | 上游 HTTP 通信超时、非 2xx 状态码或 JSON 解析异常（保留 `cause` 与凭据脱敏） |

### 6.4 生产非功能与高并发边界

- **HttpClient 5 自适应与代理安全**：类路径存在可选 `org.apache.httpcomponents.client5:httpclient5` 且代理非 `SOCKS` 时自动使用连接池（总连接 `100`、单路由 `20`），缺省或使用 `SOCKS` 代理时回退 JDK 原生工厂；全链路出站请求经 `SocialTraceInterceptor` 自动注入 `X-Trace-Id`。
- **虚拟线程与有界内存防护**：所有本地缓存与分片锁均基于 `ReentrantLock` + `max-in-memory-cache-size`（默认 `10000`）先清理过期后淘汰最老条目，防止虚拟线程 Pinning 与无界内存增长。
- **Redis 与内存双向一致**：存在 `StringRedisTemplate` 时 `SocialStateStore` 与 `BindTicketStore` 默认采用 Lua 脚本 `GETDEL` 保证分布式一次性原子消费，`WecomAccessTokenStore` 存入扣除 `300s` 安全余量后的 TTL。

---

## 7. 完整 YAML 配置属性清单

```yaml
ateng:
  boot:
    social:
      # 是否启用社交登录自动装配（默认 true）
      enabled: true
      # 全局 HTTP 连接超时（默认 10s）
      connect-timeout: 10s
      # 全局 HTTP 读取超时（默认 15s）
      read-timeout: 15s
      # OAuth2 / OIDC 防伪 State 默认有效时长（默认 5m）
      state-timeout: 5m
      # 两阶段 BindTicket 默认有效时长（默认 5m）
      bind-ticket-timeout: 5m
      # Redis 防伪 State 键前缀（默认 social:state:）
      state-key-prefix: "social:state:"
      # Redis 绑定票据键前缀（默认 social:bind_ticket:）
      bind-ticket-key-prefix: "social:bind_ticket:"
      # Redis 企业微信 access_token 键前缀（默认 social:wecom:access_token:）
      wecom-token-key-prefix: "social:wecom:access_token:"
      # 单机本地有界缓存最大容量上限（默认 10000）
      max-in-memory-cache-size: 10000
      # 允许的重定向回跳域名白名单（空表示编程直调不限；内置控制器传 callbackRedirectUri 时必须非空；支持精确域名与 *.example.com）
      allowed-redirect-domains: []
      # 全局默认是否开启首次登录静默自动注册（默认 false）
      auto-sign-up: false
      # 全局默认是否拒绝第三方平台快照虚拟账号（默认 false）
      reject-snapshot-user: false
      # 全局出站网络代理（可选）
      proxy:
        type: HTTP # HTTP / SOCKS
        host: proxy.internal.example.com
        port: 8080
      # 会话签发与多账号体系治理
      session:
        # 默认 false 非直签模式；开启后且类路径存在 LoginHelper 才直签 Sa-Token 会话
        auto-issue: false
        # 全局默认 Sa-Token loginType（为空回退 LoginHelper.getPrimaryLoginType()）
        default-login-type: USER
      # 标准通用 OIDC 全局默认安全与缓存配置
      oidc:
        discovery-cache-ttl: 1h
        jwks-cache-ttl: 10m
        jwks-refresh-cooldown: 30s
        clock-skew: 60s
        allow-insecure-http: false
      # 可选内置 REST 控制器端点（默认关闭）
      controller:
        enabled: false
        prefix: /auth/social
      # 命名社交应用配置字典
      apps:
        <appKey>:
          provider: GITHUB # GITHUB / GITEE / WECOM / DINGTALK / FEISHU / WECHAT_OPEN / OIDC / 自定义平台
          client-id: YOUR_CLIENT_ID
          client-secret: YOUR_CLIENT_SECRET
          # OAuth2 / OIDC 默认静态回调地址（可通过 StateContext.callbackRedirectUri 按次覆写）
          redirect-uri: https://your-domain.example.com/callback
          scopes: []
          pkce: null # 为空由具体适配器决定默认值
          ignore-check-state: false
          # 仅限直传场景配置标识，绝不豁免 callbackRedirectUri 的绝对 URL 与白名单校验
          ignore-check-redirect-uri: false
          login-type: null # 专用于 Sa-Token 多账号体系标识（优先于 session.default-login-type）
          auto-sign-up: null # 覆盖全局 auto-sign-up
          reject-snapshot-user: null # 覆盖全局 reject-snapshot-user
          connect-timeout: null # 覆盖全局连接超时
          read-timeout: null # 覆盖全局读取超时
          proxy: # 覆盖全局代理
            type: HTTP
            host: app-proxy.example.com
            port: 3128
          wecom:
            agent-id: YOUR_WECOM_AGENT_ID
            login-mode: WWLOGIN # WWLOGIN / QRCONNECT
            wecom-login-type: CorpApp # CorpApp / ServiceApp
            lang: zh
            fetch-user-detail: true
          dingtalk:
            corp-id: null
            exclusive-login: false
            exclusive-corp-id: null
            org-type: null
          github:
            fetch-emails: true
          gitee:
            fetch-emails: true
          oidc:
            issuer-uri: https://idp.example.com/realms/main
            authorization-uri: null
            token-uri: null
            user-info-uri: null
            jwks-uri: null
            revocation-uri: null
            fetch-user-info: true
            allow-insecure-http: null
            clock-skew: null
          extra: {} # 自定义 SPI 扩展属性字典
```
