# ADR-0114: Social 底座去 Anduin/BOM 净化、纯 Spring 6 RestClient 七平台深 SPI 与默认非直签多 loginType 架构

- **状态 (Status)**: `Accepted`（设计与重构跟踪 GitHub Issue [`#1207`](https://github.com/atengk/ateng-boot/issues/1207)）
- **日期 (Date)**: `2026-12-07`
- **作者 (Author)**: `Ateng`
- **关联模块 (Modules)**: `ateng-boot-social`、`ateng-boot-bom`、`ateng-boot-satoken`、`ateng-boot-core`、`ateng-boot-samples/ateng-boot-sample-social`
- **演进溯源 (Supersedes / Relates to)**: 正式替代 [ADR-0085](./0085-enterprise-social-oauth2-and-satoken-session-architecture.md)，回归并兑现 [ADR-0003](./0003-dependency-management-via-bom-import.md)（BOM 洁净边界）、[ADR-0011](./0011-zero-bloat-and-co-located-utilities.md)（零重型外部依赖）、[ADR-0024](./0024-enterprise-satoken-authentication-and-security-architecture.md)、[ADR-0029](./0029-virtual-threads-and-adaptive-async-runtime.md)（`ReentrantLock` 防 Pinning）与 [ADR-0059](./0059-satoken-hierarchical-cache-multi-account-and-zero-trust-closed-loop-architecture.md)（多 `loginType` 治理）。

---

## 1. 背景与痛点 (Context & Problem Statement)

随着 `ateng-boot-social` 演进及全仓库依赖基线审计（详见 Issue [`#1207`](https://github.com/atengk/ateng-boot/issues/1207)），原基于 `org.dromara.anduin:dromara-anduin:2.3.0` 构建的实现暴露出三类难以局部修补的结构性缺陷：

1. **重型三方依赖入侵与全局 BOM 覆写污染**：
   - `ateng-boot-social` 直接引入 `dromara-anduin:2.3.0`，连带强绑定 `com.google.guava:guava:33.4.0-jre`、`tools.jackson.core:jackson-databind:3.2.4`（使 **Jackson 3.x 与 Spring Boot 3.3 原生 Jackson 2.x 在同一 classpath 并存**）、`org.apache.commons:commons-collections4:4.4` 与 `caffeine`；
   - 为迁就上述传递依赖，根 `pom.xml` 与 `ateng-boot-bom/pom.xml` 全局将 `commons-lang3` 覆写为 `3.18.0`、将 `jackson-annotations` 跨越升级覆写为 `2.22`，波及消费 `ateng-boot-bom` 的全部上游业务工程；
   - 源码共有 17 个类导入 `org.dromara.anduin.*` / `tools.jackson.*` / `caffeine`，`SocialUser.rawUserInfo` 转换强耦合 Jackson 3.x `JsonNode`，`AnduinHttpBridge` 甚至通过反射篡改 `UnifiedHttpClient.httpClientAdapter` 静态字段。全仓扫描确认除 `ateng-boot-social` 与其 1:1 样例工程外，其余模块均不依赖上述入侵组件，当前尚处早期净切窗口。
2. **会话强制直签耦合与多 `loginType` 冲突/硬编码**：
   - 只要类路径存在 `LoginHelper`，`SaTokenSocialSessionConfiguration` 即强制激活 `SaTokenSocialSessionManager`，导致 `SocialAuthTemplate` 在换码成功后直接签发 Sa-Token 会话，绕过宿主应用统一的认证中心风控、防爆破锁定与登录审计；
   - 内置 `SocialAuthController` 硬编码调用默认 `StpUtil.isLogin()` / `StpUtil.getLoginIdAsString()`，无法适配多账号体系；
   - `SocialAppItemProperties` 中历史遗留的企业微信字段 `loginType = "CorpApp"` 与 Sa-Token 多账号体系 `loginType` 产生直接命名碰撞。
3. **协议安全、TOCTOU 并发窗口与状态契约隐患**：
   - `SocialAuthStateCache` 与 `BindTicketStore` 默认使用 `IdUtil.fastSimpleUUID()`（底层基于非密码学安全的 `ThreadLocalRandom`），防伪 `state` 与 `bindTicket` 存在熵与可预测性隐患；
   - 回调校验先调用 `containsKey(state)` 判定再于 `finally` 清理，存在并发 TOCTOU 重放窗口，且未刚性核验 `state` 归属的 `appKey`，存在跨应用串用风险；
   - 纯换码方法 `getSocialUser(...)` 丢弃了服务端还原的 `StateContext`（宿主无法取回 `tenantId` 与 `redirectUrl`）；`SocialAuthState` 仅包含 `LOGGED_IN` 与 `REQUIRE_BIND`，在非直签模式下将未签发会话（`tokenInfo == null`）标记为 `LOGGED_IN` 易诱发空指针或业务误判。

---

## 2. 决策内容与落地设计 (Decision & Architecture)

经三轮 `/grill-with-docs` 架构推演与全仓事实核查，确立以下破坏性净切重构架构与 8 项设计不变量：

```mermaid
flowchart TB
    subgraph Client["宿主接入与终端入口"]
        HOST["宿主认证中心或业务 Service"]
        CTRL["SocialAuthController (默认关闭, 支持多 loginType)"]
    end

    subgraph Facade["SocialAuthTemplate 双层核心门面"]
        EXCHANGE["纯协议换码层: getAuthorizeUrl / exchangeUser / directExchangeUser"]
        ORCH["可选编排层: login / directLogin / bind / bindDirect / unbind"]
    end

    subgraph Security["CSPRNG 防伪与有界 TTL 双模存储"]
        STATE["SocialStateStore (256-bit SecureRandom + 原子 consume + appKey 核验)"]
        TICKET["BindTicketStore (256-bit SecureRandom + 原子 GETDEL)"]
        STORE["Redis StringRedisTemplate+Lua / 纯 JDK 17 ReentrantLock 有界缓存"]
    end

    subgraph SPI["平台深 SPI 与纯 Spring 6 RestClient"]
        REG["SocialProviderRegistry (7 类内置适配器 + 自定义 SocialOAuthProvider)"]
        FACTORY["SocialAppFactory (SocialAppConfigProvider 动态切源 + YAML 回退)"]
        HTTP["SocialHttpClient / RestClientSocialHttpClient (按 appKey 路由 + X-Trace-Id)"]
    end

    subgraph SessionSPI["可选持久映射与会话治理"]
        USER["SocialUserDetailsService (跨号防卫 / canUnbind 孤儿防卫)"]
        SESS["SocialSessionManager (默认 auto-issue=false -> Noop, 开启 -> SaToken 多 loginType)"]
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

### 2.1 BOM 全面净化、破坏性净切与纯 JDK 17 有界 TTL 本地缓存

1. **BOM 与传递依赖彻底清零**：
   - 从 `ateng-boot-social/pom.xml`、根 `pom.xml` 及 `ateng-boot-bom/pom.xml` 彻底移除 `dromara-anduin`、`guava`、`commons-collections4`、`tools.jackson.core:jackson-databind` 与 `caffeine`；
   - 撤销根 `pom.xml` 与 `ateng-boot-bom/pom.xml` 对 `commons-lang3:3.18.0` 与 `jackson-annotations:2.22` 的全局覆写，100% 还原至 Spring Boot `3.3.13` 原生托管基线（验证除 `ateng-boot-social` 与 `ateng-boot-sample-social` 外全仓无其他模块引用上述版本）；
   - JSON 序列化与解析全面收口至 Jackson 2.x 与 `ateng-boot-core` `JsonUtil`。
2. **纯 JDK 17 虚拟线程安全本地缓存底座**：
   - 单机内存降级缓存（涵盖 `SocialStateStore`、`BindTicketStore`、企业微信 `access_token` 缓存、OIDC Discovery 与 JWKS 缓存）统一基于纯 JDK 17 `ReentrantLock`（严禁使用 `synchronized` 防 JDK 21+ 虚拟线程 Carrier Pinning）+ 有界容量淘汰 + 独立条目 TTL 过期实现；
   - 存在 `StringRedisTemplate` 时继续自动升级至分布式 Redis 存储，并统一依托 Lua `GETDEL` 保障原子消费与跨节点一致性。
3. **破坏性净切范围与保留钩子**：
   - 彻底清理 `org.dromara.anduin.*` 暴露类型与历史 30+ 平台散落配置字段（如 `alipayPublicKey`、`kid`、`teamId`、`stackOverflowKey` 等）；
   - 首批内置适配器严格收敛为 7 类高频主流平台；同时在门面与 SPI 中保留可选的 `directLogin` / `directExchangeUser` 钩子与 `rejectSnapshotUser` / 错误码 `7009` 通用防卫机制，供宿主通过自定义 `SocialOAuthProvider` SPI 零阻力扩展小程序或公众号等专有场景。

### 2.2 领域词汇表重构与 `SocialUser` 身份四元组纯化

1. **权威术语切换**：`ateng-boot-social/CONTEXT.md` 同步完成术语净切——确立 `SocialStateStore`（替代 `SocialAuthStateCache`/`AuthStateCache`）、`provider`（替代 `source`）、`SocialUser.token`（强类型 `SocialToken` 替代 `Object rawToken`）与 `SocialUser.rawAttributes`（不可变 `Map<String, Object>` 替代 `rawUserInfo` 与 Jackson 3 `JsonNode`）。
2. **`SocialUser` 身份四元组与防撞车语义**：
   - **身份界定**：`provider`（如 `WECOM`、`OIDC`）、`appKey`、`tenantScopeId`（企业微信存 `corpid`、钉钉存 `corpId`、飞书存 `tenant_key`、OIDC 存 `iss`；无租户作用域平台为 `null`）、`providerUserId`（平台侧不可变主标识：OIDC 存纯 `sub`，企微存 `userid` 或 `open_userid`，钉钉/飞书优先 `unionId` 回退 `openId`，GitHub/Gitee 存不可变数字 `id` 字符串，微信存 `openId`）、`unionId`、`openId`；
   - **防撞车复合键**：提供只读辅助方法 `getScopedUserId()`——当 `tenantScopeId` 非空时返回 `tenantScopeId + "#" + providerUserId`，否则返回 `providerUserId`，从模型层杜绝多企业/多 OIDC 发行方之间同一 `userid`/`sub` 撞车；
   - **可信验证标记与字段纯化**：承载 `nickname`、`username`、`avatar`、`email`、`Boolean emailVerified`（三态区分明确已验证 `true` / 明确未验证 `false` / 平台未提供 `null`，防止未验证邮箱自动合并导致账号接管 ATO）、`phone`、`Boolean phoneVerified`、`boolean snapshotUser`、`SocialToken token` 与不可变 `Map<String, Object> rawAttributes`；移除旧 `uuid`、`blog`、`company`、`location`、`remark`、`gender` 等非通用字段及 Anduin 转换方法。
3. **周边模型同步对齐**：
   - `SocialBoundAccount` 将 `source` 替换为 `provider` 并补齐 `tenantScopeId`、`providerUserId`；
   - `SocialToken` 移除 `rawToken` 与 `fromAuthToken`/`toAuthToken`，收敛为 `accessToken`、`refreshToken`、`expireIn`（及 `Duration getExpireDuration()`）、`tokenType`、`scope`、`idToken`、`openId`、`unionId`、`tenantScopeId` 与不可变 `rawAttributes`。

### 2.3 默认非直签纯换码双层架构与四级多 `loginType` 治理

1. **默认非直签守卫 (`ateng.boot.social.session.auto-issue=false`)**：
   - 新增 `ateng.boot.social.session.auto-issue` 配置项（默认 `false`）；
   - 默认装配 `NoopSocialSessionManager`，**绝对不主动调用 Sa-Token 签发会话**，彻底避免绕过宿主应用的统一风控、防爆破锁定与登录审计；仅当显式配置 `ateng.boot.social.session.auto-issue=true`、类路径存在 `LoginHelper` 且宿主未提供自定义 `SocialSessionManager` Bean 时，方自动激活 `SaTokenSocialSessionManager`。
2. **双层 API 清晰分层**：
   - **纯协议换码层（推荐宿主认证中心首选）**：在 `SocialAuthTemplate` 新增一等公民方法 `exchangeUser(appKey, SocialCallback) -> SocialExchangeResult` 与 `directExchangeUser(appKey, SocialCallback) -> SocialExchangeResult`；返回模型 `SocialExchangeResult` 完整封装 `appKey`、`SocialUser` 与服务端消费还原后的 `StateContext`（含 `tenantId`、`redirectUrl`、`extraParams`），**零依赖** `SocialUserDetailsService` 与 `SocialSessionManager`；
   - **可选编排登录绑定层**：保留 `login` / `directLogin` / `bind` / `bindDirect` / `unbind` / `listBoundAccounts`；当 `auto-issue=false` 时完成本地用户检索或绑定持久化后不签发会话（`tokenInfo == null`）。
3. **三态 `SocialAuthState` 消除“未签发误标已登录”歧义**：
   - `LOGGED_IN`：已匹配（或自动开户）本地用户，且已成功签发会话（`tokenInfo != null`）；
   - `AUTHENTICATED`：已匹配（或自动开户）本地用户，但因 `auto-issue=false` 或 `NoopSocialSessionManager` 未自动签发会话（`tokenInfo == null`）；
   - `REQUIRE_BIND`：未匹配本地用户且未自动开户，已签发阅后即焚 `bindTicket`；
   - `SocialAuthResult` 提供 `isLoggedIn()`、`isAuthenticated()`（匹配 `LOGGED_IN || AUTHENTICATED`）、`isSessionIssued()` 与 `isRequireBind()`；`SocialAuthenticatedEvent` 新增 `boolean sessionIssued` 供下游审计精准区分。
4. **消解 `loginType` 命名碰撞与多账号体系四级优先级**：
   - 企业微信原 `loginType`（`CorpApp` / `ServiceApp`）移出通用字段（收敛至企微专属配置），将 `loginType` 专用于 Sa-Token 多账号体系；
   - 确立四级 `loginType` 解析优先级：**单次请求显式传入（`SocialLoginOptions.loginType` 或控制器参数） > 应用级配置 `apps.<key>.login-type` > 全局配置 `session.default-login-type` > `LoginHelper.getPrimaryLoginType()`**；
   - `SocialAuthController`（默认保持 `controller.enabled=false`）在启用时全面改用 `LoginHelper.getStpLogic(resolvedLoginType)` 解析当前登录态与会话，彻底清除 `StpUtil` 硬编码。

### 2.4 `SocialOAuthProvider` 轻量深 SPI、CSPRNG 256-bit 防伪与原子 State 消费

1. **轻量深 SPI 契约 (`SocialOAuthProvider`)**：
   - 自动发现 Spring 容器中的 `SocialOAuthProvider` Bean 并注册至 `SocialProviderRegistry`（提供强类型 `SocialProviderType` 枚举实现 `IBaseEnum<String>`，同时支持运行期对称 `registerProvider` / `unregisterProvider` 扩展自定义平台）；
   - 核心方法签名：`String providerType()`、`String buildAuthorizeUrl(SocialAppConfig config, SocialAuthorizeContext context)`、`SocialUser exchangeUser(SocialAppConfig config, SocialCallback callback, SocialExchangeContext context)`；
   - 可选默认能力：`boolean supportsPkce()`（默认 `false`）、`boolean supportsNonce()`（默认 `false`）、`SocialUser directExchangeUser(SocialAppConfig config, SocialCallback callback)`、`SocialToken refreshToken(SocialAppConfig config, String refreshToken)`、`void revokeToken(SocialAppConfig config, String token)`（不支持的操作统一抛出 `7011 SOCIAL_OPERATION_UNSUPPORTED`）。
2. **256-bit CSPRNG 与原子单 Key 防重放闭环**：
   - `state`、PKCE `code_verifier`、OIDC `nonce` 与 `bindTicket` 全部升级为基于 `SecureRandom` 生成的 **32 字节（256-bit 熵）Base64URL 无填充随机串**，杜绝 `ThreadLocalRandom` 可预测风险；
   - `SocialStateStore` 单条记录内聚 `appKey`、`tenantId`、`redirectUrl`、`codeVerifier`、`nonce` 与 `extraParams`（废除旧 `rawStateValue` 与多 Key 拆分清理 hack）；
   - 换码前**先执行一次性原子 `consume(state)`**（Redis Lua `GETDEL` / 纯 JDK 锁内原子 `remove`）销毁凭证，并**刚性校验 `stateContext.appKey.equals(currentAppKey)`**，彻底消除并发 TOCTOU 重放窗口与跨应用串用漏洞。

### 2.5 去反射 `SocialHttpClient` 底座与精简分组配置 Schema

1. **去反射与去 `ThreadLocal`**：删除 `AnduinHttpBridge`、`AppKeyAwareAuthRequest` 与 `CurrentSocialAppContextHolder`；
2. **`SocialHttpClient` 转正**：将原 `SpringRestClientHttpImpl` 演进为接口 `SocialHttpClient` 与默认实现 `RestClientSocialHttpClient`，通过方法显式传入 `appKey` 路由应用级专有代理与超时 `RestClient`，保留 `AppClientFingerprint` 原子指纹热更新、对称 `unregisterAppRestClient` / `clearAppRestClients`、`SocialTraceInterceptor` 透传 `X-Trace-Id` 及离线单测 `urlRewriter`；当 classpath 存在可选 `httpclient5` 时优先选用 `HttpComponentsClientHttpRequestFactory` 池化传输，缺省时平滑回退 JDK 原生工厂；
3. **精简分组 YAML Schema (`ateng.boot.social.*`)**：
   - 全局新增 `session`（`auto-issue: false`、`default-login-type`）与 `oidc`（`discovery-cache-ttl: 1h`、`jwks-cache-ttl: 10m`、`jwks-refresh-cooldown: 30s`、`clock-skew: 60s`、`allow-insecure-http: false`）配置块；
   - `apps.<appKey>` 保留纯净通用项（`provider`、`client-id`、`client-secret`、`redirect-uri`、`scopes`、`pkce`、`ignore-check-state`、`ignore-check-redirect-uri`、`login-type`、`auto-sign-up`、`reject-snapshot-user`、`proxy`、`connect-timeout`、`read-timeout`、`extra` 扩展字典）及轻量平台专属子块（`wecom`、`dingtalk`、`github`、`gitee`、`oidc`）。

### 2.6 标准通用 OIDC 适配器（`OIDC`）五道安全红线

纯 JDK 17 实现通用 OIDC 协议（零 `nimbus-jose-jwt` 等三方 JOSE 库依赖），支持多实例配置并锁定五道安全红线：

1. **非对称 JWS 算法严格白名单**：基于纯 JDK `KeyFactory`（RSA / EC）与 `Signature` 支持 `RS256`、`RS384`、`RS512`、`PS256`、`PS384`、`PS512`（`RSASSA-PSS`）以及 `ES256`、`ES384`、`ES512`（JDK 17 原生 `*withECDSAinP1363Format`）；**无条件拒绝 `alg=none` 与任何对称 `HS*` 算法**，彻底杜绝算法混淆与无签名伪造；
2. **`id_token` 必校 Claims 集合**：严格校对 `iss` 匹配配置/Discovery 发行方、`aud` 包含 `clientId`（当 `aud` 为多值列表时强制校验 `azp == clientId`）、`exp`/`nbf` 校验（应用可配 `clockSkew`，默认 `60s`），以及 `nonce` 与 `SocialStateStore` 消费值的恒定时间相等比对（`CryptoUtil.constantTimeEquals`）；
3. **Discovery / JWKS 有界缓存与密钥轮换防 DoS**：Discovery 文档（默认 `1h`）与 JWKS 公钥集（默认 `10m`）采用纯 JDK 有界 TTL 缓存；当遇到未知 `kid` 时最多触发 1 次强制拉新 JWKS，但按单 `issuer` 施加 **`30s` 冷却窗口**，防御恶意伪造随机 `kid` 引发的上游 IdP 缓存穿透与 DoS 放大；同时支持静态手工配置授权/令牌/JWKS/UserInfo 端点以兼容内网非标 IdP；
4. **`userinfo` 拉取与 `sub` 一致性校对**：当存在 `userinfo_endpoint` 且未显式关闭 `fetchUserInfo`（默认 `true`）时，携带 `access_token` 请求 `userinfo` 并**刚性校验 `userinfo.sub == id_token.sub`**（不匹配立即抛出 `7012` 阻断），融合提取标准资料与三态 `email_verified` / `phone_number_verified`；缺失 `userinfo_endpoint` 或显式关闭时安全回退仅从已验签 `id_token` 提取；
5. **HTTPS 传输防卫**：Discovery、JWKS、Token 与 UserInfo 端点默认强制 `https://` 协议，仅当应用或全局显式开启 `allow-insecure-http=true`（默认 `false`，供本地开发/离线测试）时放行 `http://`。

### 2.7 其余 6 大主流平台适配器协议契约汇总矩阵

| 平台标识 (`provider`) | 授权与换码端点规范 | PKCE / Token 治理 | 身份标识映射 (`SocialUser`) 与专属增强 |
| :--- | :--- | :--- | :--- |
| **`WECOM`**（企业微信扫码） | 默认新版 `login.work.weixin.qq.com/wwlogin/sso/login`（支持配置回退旧版 `qrConnect`）+ `qyapi.weixin.qq.com/cgi-bin/gettoken` + `auth/getuserinfo` + 可选 `auth/getuserdetail` | 内置按 `(appKey, corpid, agentId)` 隔离且提前 `300s` 过期的 `access_token` 内存/Redis 缓存防频控 | `tenantScopeId = corpid`，`providerUserId = userid`（回退 `open_userid`）；存在 `user_ticket` 且 `fetchUserDetail=true` 时换取敏感手机/邮箱/头像；支持配置扫码模式（`CorpApp`/`ServiceApp`）与 `agentId` |
| **`DINGTALK`**（钉钉新版 OAuth2） | `login.dingtalk.com/oauth2/auth` -> `POST api.dingtalk.com/v1.0/oauth2/userAccessToken` -> `GET api.dingtalk.com/v1.0/contact/users/me`（`x-acs-dingtalk-access-token`） | 支持 `refreshToken` 续期 | 提取跨应用 `unionId` 与应用内 `openId`，`providerUserId = unionId`（回退 `openId`），支持可选 `corpId` 与专属登录参数 |
| **`FEISHU`**（飞书网页应用） | `accounts.feishu.cn/open-apis/authen/v1/authorize` -> `POST open.feishu.cn/open-apis/authen/v2/oauth/token` -> `GET open.feishu.cn/open-apis/authen/v1/user_info` | 默认开启 `S256` PKCE；支持 `refreshToken` 续期 | `tenantScopeId = tenant_key`，提取 `union_id`、`open_id`、`name`、`avatar_url`、`email`、`mobile`，`providerUserId = union_id`（回退 `open_id`） |
| **`WECHAT_OPEN`**（微信开放平台网站扫码） | `open.weixin.qq.com/connect/qrconnect`（`scope=snsapi_login`）-> `sns/oauth2/access_token` -> `sns/userinfo` | 支持 `refreshToken` 续期 | 稳定提取 `openid` 与跨应用 `unionid`（`providerUserId = openid`），保留 `is_snapshotuser` 检查与 `7009` 防卫 |
| **`GITHUB`**（GitHub OAuth Apps） | `github.com/login/oauth/authorize` -> `github.com/login/oauth/access_token` -> `GET /user` + 可选 `GET /user/emails` | 默认开启 `S256` PKCE | 取不可变数字 `id` 作为 `providerUserId`；`fetchEmails=true` 时调用 `/user/emails` 严筛 `primary && verified` 主邮箱（次选任一 `verified` 邮箱）并标记 `emailVerified = true` |
| **`GITEE`**（Gitee OAuth2 v5） | `gitee.com/oauth/authorize` -> `gitee.com/oauth/token` -> `GET /api/v5/user` + 可选 `GET /api/v5/emails` | 支持 `refreshToken` 续期 | 取不可变数字 `id` 作为 `providerUserId`；`fetchEmails=true` 时调用 `/api/v5/emails` 严筛 `state=confirmed` 主邮箱并标记 `emailVerified = true` |

### 2.8 错误码扩充（`7010~7013`）与内置 `SocialAuthController` 收敛

1. **错误码增量扩充 (`SocialResultCode`)**：保留既有 `7000~7009`，新增 4 个高区分度错误码：
   - `7010` `SOCIAL_PROVIDER_NOT_FOUND`：未知或未注册的第三方平台 `provider`；
   - `7011` `SOCIAL_OPERATION_UNSUPPORTED`：目标平台不支持 `refreshToken`、`revokeToken` 或 `directExchangeUser`；
   - `7012` `SOCIAL_OIDC_TOKEN_INVALID`：OIDC `id_token` 算法、签名、Claims、`nonce` 或 `userinfo.sub` 一致性校验失败；
   - `7013` `SOCIAL_HTTP_ERROR`：上游 HTTP 通信超时、非预期状态码或响应解析失败（100% 保留原始 `cause` 链并屏蔽 `clientSecret` / Token 明文泄漏）。
2. **`SocialAuthController` 端点收敛（默认维持 `controller.enabled=false`）**：
   - 新增纯换码端点 `GET/POST /exchange/{appKey}`，显式返回 `Result<SocialExchangeResult>`；
   - `/callback/{appKey}` 切换为自有 `SocialCallback`，支持可选 `loginType` 与 `deviceType` 参数走四级 `loginType` 优先级；
   - `/bindings` 支持可选 `loginType` 参数，统一通过 `LoginHelper.getStpLogic(resolvedLoginType)` 解析当前用户标识，彻底移除 `StpUtil` 硬编码。

---

## 3. 备选方案与权衡 (Considered Options & Consequences)

### 备选方案考量
- **方案 A（拒绝）**：继续保留 `dromara-anduin` 并仅在 POM 中排包修补或做局部包装。因 `dromara-anduin:2.3.0` 硬依赖 Jackson 3.x 与 Guava 集合/字符串 API 且 `UnifiedHttpClient` 为静态桥接，局部排包将导致运行期 `NoClassDefFoundError` 且无法从根源清除根 POM / BOM 全局覆写。
- **方案 B（拒绝）**：引入 `nimbus-jose-jwt` 或 Spring Security OAuth2 Client 承担 OIDC 解析。前者会引入额外传递依赖链，后者违背 `ateng-boot` 零 Spring Security 轻量底座定位；纯 JDK 17 `KeyFactory` + `Signature` + Jackson 2.x 即可干净覆盖主流非对称 JWS 场景。

### 正向收益 (Positive Consequences)
1. **BOM 与下游彻底减负**：根 POM 与 `ateng-boot-bom` 恢复 Spring Boot 3.3.13 原生 `commons-lang3` 与 `jackson-annotations` 基线，彻底消灭 Jackson 2.x/3.x 双版本冲突、Guava 与 `AnduinHttpBridge` 反射污染。
2. **宿主认证零侵入集成**：`session.auto-issue=false` 叠加返回完整 `StateContext` 的 `exchangeUser(...)` 纯换码门面，使业务系统能够把第三方认证无缝并入统一的风控、防爆破、二次核验与登录审计管道。
3. **金融级协议安全加固**：256-bit `SecureRandom`、单 Key 原子 `consume` + `appKey` 归属校验、OIDC 算法白名单与 `30s` JWKS 刷新防 DoS、三态 `emailVerified` 防账号接管、以及全 `ReentrantLock` 虚拟线程安全，全面补齐协议安全短板。

### 妥协成本与缓解措施 (Trade-offs & Mitigations)
- **破坏性净切兼容代价**：移除了 `org.dromara.anduin.*` 公开契约、部分旧字段名（`source` -> `provider`）及历史冷门内置平台，已依赖旧模型或旧平台的应用需同步迁移。
  - *缓解措施*：`ateng-boot-social` 尚处早期窗口且仓内无下游模块依赖；保留 `directLogin` 钩子与 `SocialOAuthProvider` 深 SPI，自定义接入旧平台或微信小程序仅需实现单个轻量 Provider Bean。
- **纯 JDK OIDC 能力边界**：通用 OIDC 适配器专注非对称 JWS 验签与标准授权码流，不内置 JWE 加密 `id_token` 解密与对称 `HS*` 验签。
  - *缓解措施*：主流企业级 IdP（Keycloak、Auth0、Okta、Azure AD/Entra、飞书/自建 OIDC）均以 JWKS 非对称签名为标准实践，且禁用 `HS*` 与 `alg=none` 正好消除算法降级攻击面；特殊私密协议可通过注册自定义 `SocialOAuthProvider` 扩展。

---

## 4. 验证源头与 Sample 四控制器演进蓝图 (Verification & Sample Alignment)

- **目标主模块**：`ateng-boot-social`
- **1:1 独立场景沙箱**：`ateng-boot-samples/ateng-boot-sample-social`
- **后续实施 Sample-First 四控制器蓝图**（基于 `MockWebServer` 100% 离线自洽端到端闭环，并同步覆盖 `application-local.example.yml` 双模联调）：
  1. `SocialExchangeController`：演示默认非直签纯换码模式（`/exchange` 返回完整 `SocialUser` 与 `StateContext`）、7 大主流平台（含 OIDC Discovery + JWKS 动态轮换签发真实密钥 `id_token` 验签、企业微信 `access_token` 缓存与 `user_ticket`、GitHub/Gitee 已验证主邮箱筛选、飞书/钉钉/微信开放平台）全流程闭环；
  2. `SocialOAuthLoginController`：演示显式开启 `session.auto-issue=true`、四级多 `loginType` 账号体系隔离登录与开放重定向白名单拦截；
  3. `SocialAccountBindController`：演示两阶段 `bindTicket` 绑定防重放、个人中心直绑、跨号冲突防卫（`7007`）、`canUnbind` 孤儿账号防卫与已绑定列表多 `loginType` 查询；
  4. `SocialCustomProviderController`：演示通过自定义 `SocialOAuthProvider` Bean 扩展微信小程序 `directLogin` / `directExchangeUser`、微信快照虚拟号拦截（`7009`）与 `SocialAppConfigProvider` 多租户动态切源及代理超时热更新。
- **文档与测试闭环**：实施阶段将依先 Sample 全绿实测再 1:1 逆向提取更新 `ateng-boot-social/README.md`（5D 生产标准）与 `ateng-boot-sample-social/README.md`（四段式体验卡），并通过阶梯二定向测试及 `/code-review` 双轴准出门禁。

---

## 5. 演进注记 (Incremental Addendum — #1217)

针对多前端入口、多域名 SPA 与多租户自定义域名共用单一 `appKey` 场景（详见 Issue [`#1217`](https://github.com/atengk/ateng-boot/issues/1217)），在保持 100% 向后兼容的前提下增量补充协议级 `callbackRedirectUri` 按次覆写与一致回放机制：

1. **语义隔离与防伪固化**：严格区分站内业务深链 `StateContext.redirectUrl`（允许单斜杠相对路径，绝不发往第三方 IdP）与协议级 `StateContext.callbackRedirectUri`；后者经校验后持久化于防伪 `StateContext`，并在换码（`exchangeUser` / `doBindDirect`）阶段仅从服务端消费的 `StateContext` 还原并按 RFC 6749 §4.1.3 回放至全部 7 个内置适配器（其中 `Feishu`、`Gitee`、`GitHub`、`OIDC` 在换码请求同步回放一致的 `redirect_uri`），严禁信任回调请求侧额外传入的覆写参数。
2. **RFC 6749 §3.1.2 绝对地址边界**：`SocialRedirectUriValidator.validateAbsoluteCallbackUri` 对空值 Fail-Fast 抛出 `7008`，同时拒绝控制字符/CRLF、危险伪协议、`//` 与单斜杠相对路径、非 `http(s)` 协议、`userinfo` 与 `#fragment`；`ignoreCheckRedirectUri` 历史字段绝不豁免上述安全校验。
3. **双层白名单安全权衡（Template 弹性放行 vs 内置 Controller Fail-Closed）**：
   - **`SocialAuthTemplate` 编程层**：复用 `ateng.boot.social.allowed-redirect-domains`，非空时强校，为空时放行，避免阻断由数据库驱动动态域名、无法在 YAML 静态穷举的多租户 SaaS 接入；
   - **内置公网端点 `SocialAuthController#renderAuthorizeUrl`**：当未鉴权的 HTTP 请求传入非空 `callbackRedirectUri` 时，强制要求 `allowed-redirect-domains` 至少包含一个非空白域名条目，否则直接抛出 `7008`（Fail-Closed），从架构上杜绝运维忘配白名单时公网接口沦为任意 `redirect_uri` 注入面。

---

## 6. 演进注记 (Incremental Addendum — #1292)

围绕原生移动 App（iOS / Android）第三方登录、合规注销及多域配置源共存场景（详见 Issue [`#1292`](https://github.com/atengk/ateng-boot/issues/1292)），在保持既有 API 100% 向后兼容与零新增重型三方依赖前提下增量演进三项通用能力：

1. **微信开放平台 App 直传换码（`WechatOpenOAuthProvider#directExchangeUser`）**：抽取公共 `exchangeByCode(config, code)`，跳过 `state` 与 `redirect_uri` 校验直接调用 `sns/oauth2/access_token`（沿用 `validateCallbackAndExtractCode` 在缺码/回调错误时抛出 `7003 SocialAuthException`）；默认继续拉取 `sns/userinfo`，并支持通过 `extra.fetchUserInfo=false` 跳过以兼容仅 `snsapi_base` 授权范围。
2. **新增 Sign in with Apple 原生登录与令牌吊销适配器（`APPLE` / `AppleOAuthProvider`）**：
   - **配置与敏感脱敏**：在 `SocialProviderType` 新增 `APPLE`，新增独立配置块 `AppleAppConfig`（挂载至 `SocialAppConfig.apple` / `SocialAppItemProperties.apple`，含 `teamId`、`keyId`、`@ToString.Exclude privateKeyPem`、默认官方端点及可选覆写项、`allowInsecureHttp`、`clockSkew` 与 `clientSecretTtl` 上限 `180d`），同步对 `SocialAppConfig.clientSecret` 补充 `@ToString.Exclude`；
   - **纯 JDK 17 协议闭环**：复用 `OidcJwsVerifier` 与共享 `OidcMetadataManager`（扩展支持按实例传入 `allowInsecureHttp` 覆写）验证原生 `identityToken`（支持 `rawNonce` SHA-256 小写十六进制摘要比对与 `nonce` 字面恒定时间比对）；仅实现 `directExchangeUser` 与 `revokeToken`（`buildAuthorizeUrl`/`exchangeUser`/`refreshToken` 走 `7011`）；
   - **安全防卫**：当同时携带 `authorizationCode` 且 `.p8` 三件套齐全时，依托纯 JDK 17 `SHA256withECDSAinP1363Format` 动态签发 `ES256` `client_secret` JWT 调用 `auth/token`（不传 `redirect_uri`），若响应携带 `id_token` 则强制验签并恒定时间校对其 `sub == identityToken.sub` 防混拼，上游失败或缺 `refresh_token` Fail-Fast 抛出 `SocialAuthException`；三件套均未配置时静默跳过换码，仅配置部分字段时 Fail-Fast 提示；`revokeToken` 强制要求三件套齐全并携带 `token_type_hint=refresh_token` 吊销，全程对私钥、`client_secret` 与令牌脱敏；本轮保持 `SocialDirectLoginRequest` 与内置 `SocialAuthController` 不变。
3. **多 `SocialAppConfigProvider` 按 `@Order` 链式解析**：`SocialAppFactory#getAppConfig` 由 `getIfAvailable()` 升级为按 `orderedStream()` 顺序遍历，命中首个非 `null` 配置即返回（自动补齐空白 `appKey`），仅返回 `null` 时继续向后查找，异常直接 Fail-Fast 传播以防故障被静默吞咽或导致配置串源；全部未命中时平滑回退本地 YAML 静态配置。
