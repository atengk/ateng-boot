# Social Context

`ateng-boot-social` 是基于 Spring 6 `RestClient` 与 JDK 17 纯原生构建的零臃肿第三方社会化登录与 OAuth2/OIDC 基础设施底座（零 `dromara-anduin`、Guava、Jackson 3.x 与 Caffeine 依赖），内置 8 类主流平台适配器并支持深 SPI 扩展。底座默认以非直签纯换码模式运行，亦可选提供多 `loginType` Sa-Token 会话治理与全生命周期账号绑定闭环。

## Language

**SocialAuthTemplate**:
社交认证与账号绑定双层操作门面，对外提供纯协议换码（`exchangeUser`、`directExchangeUser`、`getAuthorizeUrl`、`refreshToken`、`revokeToken`）与可选编排登录绑定（`login`、`directLogin`、`bind`、`bindDirect`、`unbind`、`listBoundAccounts`）两层对称 API。
_Avoid_: OAuthService, SocialUtil, SocialManager, ThirdPartyLoginHelper

**SocialOAuthProvider**:
第三方 OAuth2 / OIDC 平台协议适配深 SPI，由各平台声明 `providerType()`、`buildAuthorizeUrl(...)` 与 `exchangeUser(...)`，并可选覆写 PKCE、`nonce`、`directExchangeUser`、`refreshToken` 与 `revokeToken` 能力。
_Avoid_: AuthRequest, AuthSource, OAuthAdapter, ThirdPartyClient

**SocialProviderRegistry / SocialProviderType**:
平台适配器注册中心与内置 8 类平台强类型枚举（`WECOM`、`DINGTALK`、`FEISHU`、`WECHAT_OPEN`、`APPLE`、`GITHUB`、`GITEE`、`OIDC`，实现 `IBaseEnum<String>`），支持容器 Bean 自动发现与运行期对称注册或注销自定义 `SocialOAuthProvider`。
_Avoid_: AuthRequestBuilder, AuthDefaultSource, SourceRegistry

**SocialAppFactory**:
多应用实例配置路由与网络客户端协同工厂，支持按 `@Order` 顺序链式遍历多个 `SocialAppConfigProvider` 动态切源（全部返回 `null` 时平滑回退本地 YAML 静态配置），并按代理与超时指纹热更新应用级专有客户端。
_Avoid_: AuthRequestFactory, SocialClientBuilder, OAuthAppRegistry

**SocialHttpClient**:
基于 Spring 6 `RestClient` 的受管出站 HTTP 通信抽象（默认实现为 `RestClientSocialHttpClient`），按 `appKey` 显式路由专有代理与超时配置，自动挂载 `X-Trace-Id` 链路追踪标头并支持离线测试 URL 重写。
_Avoid_: HttpClientAdapter, AnduinHttpBridge, OAuthRestClient

**SocialCallback**:
第三方授权回调自有强类型入参载体，统一承接 `code`、`state`、`authCode`、`error`、`errorDescription` 与扩展参数字典。
_Avoid_: AuthCallback, OAuthCallbackDTO, ThirdPartyCallback

**SocialExchangeResult**:
纯协议换码模式返回值模型，封装 `appKey`、标准化用户画像 `socialUser` 与消费还原后的 `stateContext`，供宿主认证中心在零直签模式下自主执行风控与会话签发。
_Avoid_: OAuthResult, ExchangeVO, SocialTokenUserPair

**SocialUser**:
纯化后的标准化第三方用户画像模型，以 `provider`、`tenantScopeId`、`providerUserId`、`unionId`、`openId`（及 `getScopedUserId()` 防撞车复合键）界定身份。模型同时承载 `nickname`、`username`、`avatar`、`email`/`phone` 及其三态可信验证标记（`emailVerified` / `phoneVerified`）、`snapshotUser`、强类型 `token` 与不可变 `Map<String, Object> rawAttributes`。
_Avoid_: AuthUser, ThirdPartyUser, OAuthUserInfo, OpenUser, rawUserInfo, rawToken, source

**SocialToken**:
第三方 OAuth2 / OIDC 强类型令牌模型，封装 `accessToken`、`refreshToken`、`expireIn`（及 `Duration` 视图）、`tokenType`、`scope`、`idToken`、`openId`、`unionId`、`tenantScopeId` 与不可变 `rawAttributes`。
_Avoid_: AuthToken, OAuthToken, AccessTokenVO, ThirdPartyToken

**SocialBoundAccount**:
个人中心已绑定第三方账号标准化视图模型，承载 `appKey`、`provider`、`tenantScopeId`、`providerUserId`、`openId`、`unionId`、`username`、`nickname`、`avatar` 与绑定时间 `boundAt`。
_Avoid_: BoundUserVO, SocialBindingDTO, ThirdPartyAccountVO

**SocialStateStore**:
防伪 State 状态存储与原子消费 SPI，基于 256-bit `SecureRandom` 生成防伪键并在单条记录内聚 `appKey`、`tenantId`、`redirectUrl`、`callbackRedirectUri`、PKCE `codeVerifier`、`nonce` 与扩展上下文，换码前强制一次性原子消费并核验 `appKey` 归属（纯 JDK 17 有界 TTL 内存兜底，Redis 环境使用 Lua `GETDEL`）。
_Avoid_: SocialAuthStateCache, AuthStateCache, SocialStateRepository, StateCache, OAuthStateStore, StateService

**StateContext**:
防伪状态服务端上下文载荷，持久化 `appKey`、`tenantId`、`redirectUrl`、`callbackRedirectUri`、PKCE `codeVerifier`、OIDC `nonce` 与自定义扩展参数，杜绝浏览器 URL 明文传参篡改与跨应用串用。
_Avoid_: StatePayload, OAuthStateData, StateMeta

**redirectUrl**:
授权换码完成后业务侧站内或跨站落地跳转深链（允许单斜杠相对路径，绝不发往第三方 IdP）。
_Avoid_: callbackUrl, idpRedirectUri

**callbackRedirectUri**:
按次覆写 `SocialAppConfig.redirectUri`、随防伪 `StateContext` 服务端固化并在换码阶段按 RFC 6749 §4.1.3 一致回放的协议级绝对 `http(s)` 回调端点。
_Avoid_: overrideRedirectUri, dynamicRedirectUrl, oauthCallbackUrl

**BindTicketStore**:
两阶段绑定临时票据存储 SPI，基于 256-bit `SecureRandom` 签发短时高熵 `BindTicket` 并提供原子消费即焚（`remove`），默认提供纯 JDK 17 有界 TTL 内存实现与 Redis Lua `GETDEL` 实现。
_Avoid_: TicketCache, BindTokenStore, BindSessionDao

**SocialLoginOptions**:
社交登录多端设备与会话控制参数，显式传递 `deviceType`、Sa-Token 多账号体系 `loginType`、`timeout` 与会话扩展参数。
_Avoid_: LoginParam, SessionConfig, AuthOptions

**SocialAuthResult / SocialAuthState**:
编排登录结果模型与三态结果枚举（`LOGGED_IN` 已匹配本地用户并签发会话、`AUTHENTICATED` 已匹配本地用户但未自动签发会话、`REQUIRE_BIND` 未绑定已签发 `bindTicket`），统一封装 `userId`、`tokenInfo`、`bindTicket`、`socialUser` 与 `stateContext`。
_Avoid_: AuthResponse, LoginResultVO, SocialLoginVO

**SocialUserDetailsService**:
第三方身份与本地用户映射持久化 SPI，由宿主实现按标准化画像反查本地用户、可选自动开户（`autoRegisterUser`）、孤儿账号解绑防卫（`canUnbind`）、绑定或解绑落库及已绑定列表查询。
_Avoid_: SocialAccountService, UserMappingSPI, SocialMemberProvider

**SocialSessionManager**:
受管会话签发 SPI；默认 `ateng.boot.social.session.auto-issue=false` 时装配 `NoopSocialSessionManager` 绝不直签，仅显式开启 `auto-issue=true` 且类路径存在 `LoginHelper` 时激活 `SaTokenSocialSessionManager` 并按四级优先级路由多 `loginType`。
_Avoid_: TokenService, SessionIssuer, SaTokenBridge

**SocialAppConfigProvider**:
多租户动态社交应用配置供给 SPI，支持按 `appKey` 与租户上下文实时拉取与热更新 `SocialAppConfig`。
_Avoid_: DynamicSocialAppProvider, DynamicOAuthProvider, TenantSocialProvider

**SocialAppConfig / SocialAppItemProperties**:
社交应用实例领域配置与精简分组 YAML 属性载体，承载 `provider`、`clientId`、`clientSecret`、`redirectUri`、`scopes`、`pkce`、`loginType`（专指 Sa-Token 账号体系）、`proxy`、超时、`extra` 扩展字典及 `wecom`、`dingtalk`、`github`、`gitee`、`oidc`、`apple` 平台专属配置块。
_Avoid_: AuthConfig, SocialAppProperties, OAuthClientConfig

**SocialAuthController**:
可选装配的受管 REST 控制器（默认 `controller.enabled=false`），显式返回 `Result<T>`，覆盖 `/render`、纯换码 `/exchange`、`/callback`（GET/POST）、`/direct-login`、`/bind`、`/bind-direct`、`/unbind`、`/refresh-token`、`/revoke-token` 与支持 `loginType` 参数的 `/bindings`。
_Avoid_: SocialController, OAuthController, AuthEndpoint

**SocialAlreadyBoundException / SocialRedirectUriInvalidException / SocialSnapshotUserException**:
受控安全防卫业务异常三件套，分别在跨号抢占冲突（`7007`）、非白名单开放重定向（`7008`）及平台快照虚拟账号拦截（`7009`）时刚性阻断。
_Avoid_: AccountConflictException, RedirectException, FakeUserException

**SocialAuthenticatedEvent / SocialBoundEvent / SocialUnboundEvent / SocialBindTicketIssuedEvent**:
Spring 领域事件四件套，在认证通过（含 `sessionIssued` 标记）、绑定完成、解绑完成及绑定票据签发时发布广播，支撑下游审计与风控。
_Avoid_: SocialEvent, AuthMessage, SocialAuditNotice
