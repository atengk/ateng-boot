# ateng-boot-oauth2-server 纯 JDK OAuth 2.0 / OIDC 1.0 Core 授权服务器 Starter

> 基于 **JDK 17 + Spring Boot `3.3.13`** 纯原生构建的零外置重依赖标准 OAuth 2.0（RFC 6749 / 7636 / 7009）与 OIDC 1.0 Core 授权服务器基础设施底座。全面复用 `ateng-boot-core` 的 `RsaUtil`、`CryptoUtil`、`DigestUtil`、`PasswordUtil` 与 `JsonUtil` 原语，开箱提供 **OIDC Discovery 与多公钥 JWKS 平滑轮换**、**PKCE `S256` 强制校验**、**SPA 登录/同意页解耦桥接**、**`RS256` `id_token` 签发与 UserInfo Scope 白名单裁剪**、**Refresh Token 零宽限一次一密轮换与 Reuse Detection 全家族自毁**、**RFC 7009 Revoke**、**RP-Initiated Logout**、**Redis 单段 Lua / `ReentrantLock` 有界内存双模存储**，并与 **`ateng-boot-satoken`** 零冲突共生、与 **`ateng-boot-social`** `OidcOAuthProvider` 零修改端到端互操作。

---

## 0. 特性与公共 API 全景速查矩阵

| 特性分类 | 特性名称 | 核心门面 / SPI / 模型 | 关键配置项 (`ateng.boot.oauth2.server.*`) | 关键 API 签名 / 核心行为 | 锚定验证源头 (`*Test` / Sample) |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **元数据与密钥** | OIDC Discovery 与 JWKS 发布 | `OAuth2ServerTemplate` / `OAuth2DiscoveryEndpoint` / `OAuth2DiscoveryMetadata` / `OAuth2JwkSetResponse` | `issuer`, `endpoints.discovery-path`, `endpoints.jwks-path`, `token.jwks-cache-max-age` | `getDiscoveryMetadata()` / `getDiscoveryMetadata(String)` / `getJwkSet()`；默认发布 `Cache-Control: public, max-age=600` | `OAuth2ServerEndpointsAndCryptoTest` / `SampleOAuth2ServerIntegrationTest` |
| **元数据与密钥** | 本地 RSA `RS256` 签名与密钥轮换 | `LocalRsaJwsKeyManager` / `OAuth2JwsSigner` / `OAuth2JwkSetProvider` / `OAuth2SigningKey` / `OAuth2KeyStatus` | `jwk.auto-generate-dev-key`, `jwk.keys[*]` | `rotateKey(OAuth2SigningKey, boolean)` / `retireKey(String)` / `removeKey(String)` / `sign(Map, Map)` / `getActiveKeyId()` / `getPublicJwks()` / `findVerificationKey(String)` / `getVerificationKeys()`（默认冷启动待命防多副本漂移） | `OAuth2GovernanceController#rotateKey` / `SampleOAuth2ServerIntegrationTest` |
| **客户端治理** | 零秘钥客户端模型与委托核验 | `OAuth2ClientLoader` / `InMemoryOAuth2ClientLoader` / `OAuth2Client` / `OAuth2ClientAuthenticator` / `OAuth2SecretVerifier` | `clients.<id>.*`（支持 `{pbkdf2}` / `{bcrypt}` / `{noop}`） | `register(OAuth2Client, String)` / `registerPublic(OAuth2Client)` / `unregister(String)` / `contains(String)` / `listClients()` / `loadByClientId(String, String)` / `verifyClientSecret(String, String, String)`（秘钥哈希绝不出库） | `OAuth2GovernanceController#registerClient` / `OAuth2ServerEndpointsAndCryptoTest` |
| **授权码与同意桥接** | 授权入口、`prompt`/`max_age` 与 PKCE `S256` | `OAuth2ServerTemplate` / `OAuth2AuthorizeEndpoint` / `OAuth2AuthorizationRequest` / `OAuth2AuthorizeResult` | `login-page-url`, `consent-page-url`, `require-pkce-for-confidential-clients`, `allow-insecure-http-redirect`, `allow-custom-scheme-redirect`, `token.authorization-request-ttl` | `handleAuthorizeRequest(...)` / `getAuthorizationRequest(String, HttpServletRequest)` / `resumeAuthorization(String, HttpServletRequest)` / `approveAuthorization(String, Collection, HttpServletRequest)` / `denyAuthorization(String, String, HttpServletRequest)` | `OAuth2ConsentBridgeController` / `OAuth2AuthorizationCodeAndOidcFlowTest` |
| **令牌签发与验真** | `authorization_code` 换码、M2M 与进程内校验 | `OAuth2ServerTemplate` / `OAuth2TokenEndpoint` / `OAuth2TokenResponse` / `OAuth2AccessToken` | `include-user-claims-in-id-token`, `token.authorization-code-ttl`, `token.access-token-ttl`, `token.id-token-ttl` | `exchangeAuthorizationCode(...)` / `issueClientCredentialsToken(...)` / `validateAccessToken(String)` / `requireValidAccessToken(String)` / `signJwt(Map, Map)` / `getClientLoader()`（`expires_in` 强制数值输出） | `OAuth2AuditAndTokenController#validateAccessToken` / `SampleOAuth2ServerIntegrationTest` |
| **UserInfo 裁剪** | 引擎级 Scope 白名单声明裁剪 | `OAuth2UserClaimsProvider` / `OAuth2UserClaims` / `OAuth2ClaimsFilter` | `custom-scope-claims`, `endpoints.user-info-path` | `getUserInfo(String)` / `loadUserClaims(String, String, Set, String)`；按 `profile`/`email`/`phone`/`address` 及扩展字典强制裁剪，`client_credentials` 返回 `403 insufficient_scope` | `EnterpriseUserClaimsProvider` / `OAuth2AuthorizationCodeAndOidcFlowTest` |
| **刷新令牌治理** | 零宽限一次一密轮换与 Reuse Detection | `OAuth2ServerTemplate` / `OAuth2RefreshRotateResult` / `OAuth2TokenFamily` / `OAuth2RefreshToken` | `token.refresh-token-ttl`, `token.refresh-token-max-lifetime` | `refreshAccessToken(...)`；原子轮换、家族绝对寿命封顶、Scope 只缩不扩、已消费 RT 重放整族自毁、含 `openid` 时重签新鲜 `id_token`（无 `nonce`） | `OAuth2RefreshRevokeAndLogoutEndpointTest` / `SampleOAuth2ServerIntegrationTest` |
| **吊销与登出** | RFC 7009 Revoke 与 RP-Initiated Logout | `OAuth2RevokeEndpoint` / `OAuth2LogoutEndpoint` / `OAuth2LogoutResult` / `OAuth2LogoutRevocationScope` / `OAuth2IdTokenVerifier` | `logout.revocation-scope`, `logout.logout-primary-session`, `logout.default-post-logout-redirect-uri`, `logout.tenant-claim-name`, `endpoints.revoke-path`, `endpoints.logout-path` | `revokeToken(...)`（幂等 `200`、跨客户端静默隔离）；`handleLogout(...)`（`id_token_hint` 容忍过期签名、提取可选字符串/整数型租户声明避免跨租户客户端漏吊销、同源原子配对、校验登出回调并联动注销主会话；`OAuth2LogoutResult.tenantId` 与 `VerifiedIdTokenHint.tenantId` 均向后兼容） | `OAuth2IdTokenVerifierTest` / `OAuth2RefreshRevokeAndLogoutEndpointTest` / `SampleOAuth2ServerIntegrationTest` |
| **双模原子存储 SPI** | 令牌与同意记忆双模存储 | `OAuth2TokenStore` / `OAuth2ConsentStore` / `RedisOAuth2TokenStore` / `RedisOAuth2ConsentStore` / `InMemoryOAuth2TokenStore` / `InMemoryOAuth2ConsentStore` | `store.redis-enabled`, `store.redis-key-prefix`, `store.max-local-entries` | 存在 `StringRedisTemplate` 时自动启用 Redis 单段 Lua 与 `GETDEL`（零 `KEYS *`）；无 Redis 时平滑降级纯 JDK `ReentrantLock` 有界内存存储 | `OAuth2RedisAndMemoryDualStoreContractTest` |
| **主体解析与 Sa-Token 共生** | 鉴权白名单、异常豁免与多端主体解析 | `OAuth2SubjectResolver` / `OAuth2AuthenticatedSubject` / `SaTokenOAuth2SubjectResolver` / `OAuth2SaTokenWhitelistProvider` / `OAuth2SaTokenExceptionExclusionMatcher` / `OAuth2ProtocolExceptionHandler` | `satoken.enabled`, `satoken.whitelist-enabled`, `satoken.exception-exclusion-enabled`, `satoken.subject-resolver-enabled`, `satoken.login-type` | 自动放行 7 个标准端点、阻止 `SaTokenExceptionHandler` 改写协议响应为 HTTP 200 `Result`、支持指定 `loginType` 读取主体与联动注销 | `OAuth2SaTokenCoexistenceTest` / `SampleOAuth2ServerIntegrationTest` |
| **审计事件与契约** | 六类零凭据领域事件、枚举与错码 | `OAuth2TokenIssuedEvent` / `OAuth2TokenRefreshedEvent` / `OAuth2TokenRevokedEvent` / `OAuth2TokenReuseDetectedEvent` / `OAuth2AuthorizationDeniedEvent` / `OAuth2LogoutEvent` / `OAuth2ServerResultCode` | `enabled`（总开关默认 `true`） | 六类 Spring 事件严禁含 Token/秘钥/私钥明文；`OAuth2ClientType` / `OAuth2ClientAuthMethod` / `OAuth2GrantType` / `OAuth2KeyStatus`（实现 `IBaseEnum<String>`）；独占错码 `67001 ~ 67016` | `OAuth2AuditEventRecorder` / `OAuth2AuditAndTokenController#listAuditEvents` |

---

## 1. 模块定位与快速起步

`ateng-boot-oauth2-server` 专注解决业务系统落地企业级 OAuth 2.0 / OIDC 统一身份提供方（IdP）时的三类结构性痛点：避免引入 Nimbus JOSE+JWT / Spring Authorization Server 带来的庞大传递依赖链、消除与 `ateng-boot-web`（`longToString`）及 `ateng-boot-satoken`（拦截器与全局异常包装）共存时的协议响应劫持冲突，并彻底隔离协议端点与宿主业务用户表及 SPA 前端同意页 UI。

### Maven 依赖引入

**方式一：已导入 `ateng-boot-bom`（推荐，免写版本号）**

```xml
<dependency>
    <groupId>io.github.atengk</groupId>
    <artifactId>ateng-boot-oauth2-server</artifactId>
</dependency>
```

**方式二：独立引入（显式声明当前稳定版本号）**

```xml
<dependency>
    <groupId>io.github.atengk</groupId>
    <artifactId>ateng-boot-oauth2-server</artifactId>
    <version>1.2.1</version>
</dependency>
```

**按需叠加的可选运行时依赖（全部 `<optional>true</optional>`，零强制绑定）**：

| 协作组件 | 引入坐标示例 | 启用能力 |
| :--- | :--- | :--- |
| **Web 运行时** | `org.springframework.boot:spring-boot-starter-web` / `io.github.atengk:ateng-boot-web` | 自动装配 7 个标准 RFC/OIDC HTTP 端点与专属 `OAuth2ProtocolExceptionHandler` |
| **分布式存储** | `org.springframework.boot:spring-boot-starter-data-redis` / `io.github.atengk:ateng-boot-redis` | 检测到 `StringRedisTemplate` 时自动启用 `RedisOAuth2TokenStore`（单段 Lua 原子脚本）与 `RedisOAuth2ConsentStore` |
| **统一会话体系** | `io.github.atengk:ateng-boot-satoken` | 自动注册协议白名单、协议路径异常豁免及基于 `LoginHelper` 的多端主会话解析与登出联动 |

### 60 秒最小起步（1:1 提取自 Sample）

```yaml
ateng:
  boot:
    oauth2:
      server:
        enabled: true
        # 本地联调可放行 http://localhost 回调；生产环境请保持默认 false 并显式配置 https:// 权威 issuer
        allow-insecure-http-redirect: true
        login-page-url: http://localhost:3000/login
        consent-page-url: http://localhost:3000/consent
        jwk:
          # 仅限单机开发演示开启；多副本生产环境请配置静态 jwk.keys 或自定义 OAuth2JwsSigner SPI
          auto-generate-dev-key: true
        clients:
          corp-social-rp:
            client-name: "企业统一接入 OIDC 客户端"
            client-type: CONFIDENTIAL
            # 仅限本地演示使用 {noop}；生产环境请替换为 $pbkdf2-sha256$... 或 {bcrypt}...
            client-secret: "{noop}DEMO_OIDC_RP_SECRET"
            token-endpoint-auth-methods:
              - CLIENT_SECRET_BASIC
              - CLIENT_SECRET_POST
            authorized-grant-types:
              - AUTHORIZATION_CODE
              - REFRESH_TOKEN
            redirect-uris:
              - "http://localhost:8080/social/oidc/callback"
            post-logout-redirect-uris:
              - "http://localhost:8080/social/oidc/logged-out"
            allowed-scopes:
              - openid
              - profile
              - email
              - phone
            require-pkce: true
```

```java
// 1. 提供业务用户 OIDC 声明查询 SPI（1:1 提取自 EnterpriseUserClaimsProvider）
@Component
public class EnterpriseUserClaimsProvider implements OAuth2UserClaimsProvider {

    @Override
    public OAuth2UserClaims loadUserClaims(String subjectId, String tenantId,
                                           Set<String> grantedScopes, String clientId) {
        return OAuth2UserClaims.builder()
                .subjectId(subjectId)
                .name("林知秋")
                .email("linzhiqiu@ateng-corp.example")
                .emailVerified(true)
                .additionalClaims(Map.of("department", "平台架构部", "employee_no", "AT-10086"))
                .build();
    }
}

// 2. 在受保护业务 Controller 中通过 OAuth2ServerTemplate 承接 SPA 同意页交互（提取自 OAuth2ConsentBridgeController）
@RestController
@RequestMapping("/sample/oauth2-server/consent")
@RequiredArgsConstructor
public class OAuth2ConsentBridgeController {

    private final OAuth2ServerTemplate serverTemplate;

    @PostMapping("/resume")
    public Result<AuthorizeDecisionVO> resume(@Valid @RequestBody ConsentResumeRequest dto,
                                              HttpServletRequest request) {
        OAuth2AuthorizeResult result = serverTemplate.resumeAuthorization(dto.getAuthReqId(), request);
        return Result.success(AuthorizeDecisionVO.from(result));
    }

    @PostMapping("/approve")
    public Result<AuthorizeDecisionVO> approve(@Valid @RequestBody ConsentApproveRequest dto,
                                               HttpServletRequest request) {
        OAuth2AuthorizeResult result = serverTemplate.approveAuthorization(
                dto.getAuthReqId(), dto.getApprovedScopes(), request);
        return Result.success(AuthorizeDecisionVO.from(result));
    }
}
```

---

## 2. 核心架构与设计不变量

```mermaid
flowchart LR
    RP["第三方应用 / OIDC Relying Party"] --> EP["7 个标准 RFC 与 OIDC 协议端点"]
    SPA["宿主登录与 SPA 同意页 Controller"] --> FACADE["OAuth2ServerTemplate (核心编排门面)"]
    EP --> ADV["OAuth2ProtocolExceptionHandler (数值保真 JSON)"]
    EP --> FACADE
    FACADE --> STORE["OAuth2TokenStore / OAuth2ConsentStore (Redis Lua 或 ReentrantLock 内存)"]
    FACADE --> CLIENT["OAuth2ClientLoader (零秘钥模型与委托核验)"]
    FACADE --> SIGN["OAuth2JwsSigner / OAuth2JwkSetProvider (RS256 多公钥轮换)"]
    FACADE --> CLAIMS["OAuth2UserClaimsProvider (Scope 白名单强裁剪)"]
    FACADE --> SUB["OAuth2SubjectResolver (自动桥接 Sa-Token)"]
    FACADE --> EVT["六类零凭据 Spring 领域事件"]
```

### 核心设计不变量 (Invariants)

1. **纯 JDK 17 零重依赖与 Core 原语收敛**：强依赖仅限 `ateng-boot-core` 与 `spring-boot-autoconfigure`；RSA `RS256` 签验、RFC 7638 JWK Thumbprint、恒定时间比对及 PBKDF2 口令校验 100% 复用 Core 原语，零 Nimbus JOSE+JWT、零 BouncyCastle、零 `sa-token-oauth2`。
2. **协议端点与业务 UI / 用户表绝对解耦**：框架仅内置 7 个标准 RFC/OIDC 协议端点（全部实现标记接口 `OAuth2ProtocolEndpoint`），绝不内置同意页 JSON Controller 或耦合任何业务用户表；宿主应用通过 `OAuth2ServerTemplate` 自主承接登录态、同意页与审计界面。
3. **摘要落盘与零秘钥不变量**：`access_token`、`refresh_token`、`code` 与 `auth_req_id` 均为 256-bit `SecureRandom` 高熵随机串，**持久层仅保存 SHA-256 小写十六进制摘要**；`OAuth2Client` 公开模型绝不含 `clientSecret` 或哈希字段，校验完全收敛于 `OAuth2ClientLoader.verifyClientSecret`。
4. **冷启动密钥防呆机制**：未配置 `jwk.keys` 且 `jwk.auto-generate-dev-key=false`（默认）时，`LocalRsaJwsKeyManager` 保持空密钥环平滑启动并在首次签发 `id_token` 时 Fail-Fast 报错（`67013`），彻底杜绝 K8s 多副本各自隐式生成随机 RSA 密钥导致 JWKS 验签飘移。
5. **协议防劫持与数值精确输出**：`OAuth2ProtocolExceptionHandler` 以 `@Order(Ordered.HIGHEST_PRECEDENCE + 50)` 精确拦截 `OAuth2ProtocolEndpoint` 异常，输出 RFC 标准错误 JSON 与 `Cache-Control: no-store`；`expires_in`、`exp`、`iat`、`auth_time` 与 `updated_at` 全程保持 JSON Number，彻底免疫 `ateng.boot.web.long-to-string=true` 改写。
6. **虚拟线程友好与有界容量兜底**：全链路并发临界区统一采用 `ReentrantLock`（零 `synchronized`），避免 JDK 21+ 虚拟线程 Carrier Pinning；单机兜底存储全部具备 `max-local-entries` LRU/过期淘汰保护，防止 OOM。

---

## 3. 标准协议端点、授权码 PKCE 与同意页桥接

### 3.1 OIDC Discovery、JWKS 发布与多公钥平滑轮换

**本节专属 YAML 配置**：

```yaml
ateng:
  boot:
    oauth2:
      server:
        # 静态固定权威 issuer；留空时 Discovery 将按请求来源 URL 自动推导
        issuer: https://auth.example.com
        endpoints:
          discovery-path: /.well-known/openid-configuration
          jwks-path: /.well-known/jwks.json
        token:
          # Discovery 与 JWKS HTTP 响应 Cache-Control: public, max-age=... 时长
          jwks-cache-max-age: 600s
        jwk:
          auto-generate-dev-key: false
          keys:
            - kid: key-2026-12
              alg: RS256
              status: ACTIVE
              private-key-pem: ${OAUTH2_ACTIVE_PRIVATE_KEY_PEM}
            - kid: key-2026-06
              alg: RS256
              status: RETIRED_VERIFY_ONLY
              public-key-pem: ${OAUTH2_RETIRED_PUBLIC_KEY_PEM}
```

**实战业务 Java 示例（1:1 提取自 `OAuth2GovernanceController`）**：

```java
// 1. 生成新 2048-bit RSA 密钥并执行平滑轮换：新密钥设为 ACTIVE，原 ACTIVE 自动降级为 RETIRED_VERIFY_ONLY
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
keyManager.rotateKey(newActiveKey, true);

// 2. 查看当前激活 kid 与全部发布验签公钥摘要，宽限期结束后对称摘除退役公钥
String activeKid = jwsSigner.getActiveKeyId();
List<OAuth2SigningKey> verificationKeys = jwkSetProvider.getVerificationKeys();
keyManager.retireKey(oldKid);
keyManager.removeKey(oldKid);
```

**机制与边界说明**：
- **双态无缝轮换**：`LocalRsaJwsKeyManager` 对外发布的 `/.well-known/jwks.json` 同时包含 `ACTIVE` 与 `RETIRED_VERIFY_ONLY` 状态公钥（绝不输出任何私钥字段），确保密钥切换期间存量未过期 `id_token` 与登出 `id_token_hint` 零中断验签；静态配置 `jwk.keys` 最多允许存在 1 把 `ACTIVE` 密钥且 `kid` 不可重复，启动期即校验 Fail-Fast。
- **静态私钥推导公钥**：静态配置仅提供 `private-key-pem` 时，管理器自动从 `RSAPrivateCrtKey` 推导公钥并按 RFC 7638 计算 `kid` Thumbprint；`RETIRED_VERIFY_ONLY` 状态公钥可仅配置 `public-key-pem`。

### 3.2 授权码 + PKCE `S256` 与前后端分离 SPA 同意页桥接

**本节专属 YAML 配置**：

```yaml
ateng:
  boot:
    oauth2:
      server:
        # 生产严禁放行明文 http:// 回调；本地开发联调 localhost/127.0.0.1/[::1] 时可显式开启
        allow-insecure-http-redirect: true
        allow-custom-scheme-redirect: false
        require-pkce-for-confidential-clients: false
        login-page-url: http://localhost:3000/login
        consent-page-url: http://localhost:3000/consent
        token:
          authorization-request-ttl: 5m
          authorization-code-ttl: 5m
        clients:
          erp-spa-portal:
            client-name: "企业工作台 SPA 门户"
            client-type: PUBLIC
            token-endpoint-auth-methods: [NONE]
            authorized-grant-types: [AUTHORIZATION_CODE, REFRESH_TOKEN]
            redirect-uris: ["http://localhost:3000/auth/callback"]
            allowed-scopes: [openid, profile, email, phone, dept]
            auto-approve: false
```

**实战业务 Java 示例（1:1 提取自 `OAuth2ConsentBridgeController`）**：

```java
// 1. 门户登录页签发主会话后，凭 auth_req_id 恢复授权决策（若尚未同意则返回 CONSENT_REQUIRED 与新 authReqId）
OAuth2AuthorizeResult resumeResult = serverTemplate.resumeAuthorization(dto.getAuthReqId(), request);

// 2. SPA 同意页只读探测客户端展示名与请求 Scope 列表（不消费 auth_req_id）
OAuth2AuthorizationRequest authReq = serverTemplate.getAuthorizationRequest(authReqId, request);
OAuth2Client client = serverTemplate.getClientLoader().loadByClientId(
        authReq.getClientId(), authReq.getTenantId());

// 3. 用户勾选 Scope 子集后批准授权，返回携带 code 与 state 的 302 客户端回调地址
OAuth2AuthorizeResult approveResult = serverTemplate.approveAuthorization(
        dto.getAuthReqId(), dto.getApprovedScopes(), request);

// 4. 若用户点击拒绝，原子消费 auth_req_id、发布 OAuth2AuthorizationDeniedEvent 并生成 access_denied 回调地址
OAuth2AuthorizeResult denyResult = serverTemplate.denyAuthorization(
        dto.getAuthReqId(), dto.getReason(), request);
```

**机制与边界说明**：
- **防开放重定向硬防线（RFC 6749 §4.1.2.1）**：`OAuth2RedirectUriValidator` 对 `redirect_uri` 实施未经规范化的**字节级精确匹配**，严禁 `*` 通配符、Fragment `#`、用户信息段、`..`/`%2e%2e` 路径穿越及危险 Scheme。若 `client_id` 无效或 `redirect_uri` 不匹配，端点**绝不执行 302 跳转**，直接返回 HTTP 400 JSON。
- **PKCE `S256` 强制防降级**：所有 `PUBLIC` 客户端强制要求 `code_challenge_method=S256`（全面拒绝 `plain` 降级）；只要授权请求携带了 `code_challenge`，无论客户端类型换码时均以恒定时间比对 `code_verifier`。
- **会话绑定与防跨号同意**：授权码与 `auth_req_id` 在 `OAuth2TokenStore` 内部均只存储 SHA-256 摘要；`getAuthorizationRequest` / `approveAuthorization` / `denyAuthorization` 强校当前登录主体与请求绑定 `subjectId` 一致性；同意页批准时支持裁剪 Scope 子集，但原请求含 `openid` 时严禁剔除 `openid`；授权码 `GETDEL` 一次性消费后在 `authorizationCodeTtl`（默认 `5m`）窗内留存已消费标记，检测二次重放立即回溯吊销关联 `OAuth2TokenFamily` 并发布 `OAuth2TokenReuseDetectedEvent`。
- **OIDC `prompt` 与 `max_age` 语义**：支持 `prompt=none`（未登录或未同意抛出 `login_required`/`consent_required` 错误回跳）、`prompt=login` 与 `max_age`（校验 `resumeAuthorization` 前确已完成新鲜认证且认证时间未超限）以及 `prompt=consent`（强制重确认）。

### 3.3 `client_credentials` 机器凭证与 UserInfo Scope 裁剪

**本节专属 YAML 配置**：

```yaml
ateng:
  boot:
    oauth2:
      server:
        # id_token 默认仅含核心协议声明与 at_hash；按需开启后内嵌经 Scope 裁剪的用户声明
        include-user-claims-in-id-token: false
        custom-scope-claims:
          dept:
            - department
            - employee_no
        clients:
          billing-sync-worker:
            client-name: "财务清结算同步服务"
            client-type: CONFIDENTIAL
            client-secret: "{noop}DEMO_BILLING_CLIENT_SECRET"
            token-endpoint-auth-methods: [CLIENT_SECRET_BASIC, CLIENT_SECRET_POST]
            authorized-grant-types: [CLIENT_CREDENTIALS]
            allowed-scopes: ["billing:read", "billing:write"]
            access-token-ttl: 15m
```

**实战业务 Java 示例（1:1 提取自 `OAuth2GovernanceController` & `OAuth2AuditAndTokenController`）**：

```java
// 1. 运行期动态注册机密 M2M 客户端（强制通过 Core PasswordUtil 生成加盐 PBKDF2 哈希入库）
String encodedSecret = PasswordUtil.hash(dto.getRawClientSecret());
inMemoryLoader.register(client, encodedSecret);

// 2. 同进程资源服务或内部网关无异常探测不透明访问令牌（失效或家族已吊销返回 null）
OAuth2AccessToken token = serverTemplate.validateAccessToken(dto.getAccessToken());
return Result.success(AccessTokenIntrospectVO.from(token));
```

**机制与边界说明**：
- **认证冲突拦截**：`OAuth2ClientAuthenticator` 支持严格的 `client_secret_basic`（含 RFC 6749 §2.3.1 UTF-8 URL 解码）与 `client_secret_post`，同一请求同时传递 `Basic` 头与表单 `client_secret` 或两者 `client_id` 不一致时直接拒绝 `400 invalid_request`；内置秘钥比对器兼容 Core `$pbkdf2-sha256$` / `{pbkdf2}`、Sa-Token `{bcrypt}` 与 `{noop}`，无合法前缀一律 Fail-Closed 拒绝。
- **M2M 隔离与 UserInfo 裁剪**：`client_credentials` 仅签发不透明 `access_token`（严禁签发 `refresh_token` 与 `id_token`），访问 `/oauth2/userinfo` 直接返回 HTTP `403` 与 `WWW-Authenticate: Bearer error="insufficient_scope"`。引擎对 `OAuth2UserClaimsProvider` 返回值按实际获批 Scope 严格裁剪：`profile`（`name`/`given_name`/`family_name`/`middle_name`/`nickname`/`preferred_username`/`profile`/`picture`/`website`/`gender`/`birthdate`/`zoneinfo`/`locale`/`updated_at`）、`email`（`email`/`email_verified`）、`phone`（`phone_number`/`phone_number_verified`）、`address` 及 `custom-scope-claims` 映射字段，并强制覆盖权威 `sub`。

---

## 4. 令牌生命周期治理、双模原子存储与 Sa-Token 共生

### 4.1 Refresh Token 零宽限轮换与 Reuse Detection 全家族自毁

**本节专属 YAML 配置**：

```yaml
ateng:
  boot:
    oauth2:
      server:
        token:
          access-token-ttl: 30m
          # 单次轮换有效时长
          refresh-token-ttl: 7d
          # 家族绝对最长生命周期上限（从首次授权起算，0 表示不封顶）
          refresh-token-max-lifetime: 30d
          id-token-ttl: 1h
```

**实战业务 Java 示例（1:1 提取自 `SampleOAuth2ServerIntegrationTest` & `OAuth2AuditEventRecorder`）**：

```java
// 1. 通过 OidcOAuthProvider（或 HTTP POST /oauth2/token grant_type=refresh_token）执行零宽限一次一密刷新
SocialToken refreshedToken = oidcProvider.refreshToken(appConfig, oldRefreshToken);
String newAccessToken = refreshedToken.getAccessToken();
String newRefreshToken = refreshedToken.getRefreshToken();

// 2. 重放旧 refresh_token 将立即触发 Reuse Detection 并级联吊销整个家族（包括已签发的 newAccessToken）
//    此时可通过 OAuth2TokenReuseDetectedEvent 订阅风控告警（零明文凭据）
@EventListener
public void onTokenReuseDetected(OAuth2TokenReuseDetectedEvent event) {
    // 仅含 clientId / subjectId / tenantId / familyId / tokenType / detectedAt，无令牌原文
    alertService.notifySuspiciousReplay(event.getClientId(), event.getSubjectId(), event.getFamilyId());
}
```

**机制与边界说明**：
- **零宽限一次一密语义**：单次原子操作内作废旧 `refresh_token` 并签发新 `access_token` 与新 `refresh_token`；任何已轮换或已吊销的 `refresh_token` 再次提交（包括多并发竞态提交），立即触发 `REUSE_DETECTED`，在 Redis 单段 Lua 或内存 `ReentrantLock` 内原子吊销整个 `OAuth2TokenFamily` 下的全部历史 RT 与活跃 AT。
- **单飞刷新建议**：由于采用零宽限策略，多标签页同时发起并发刷新会触发家族自毁，前端 SPA 或客户端网关务必对 `refresh_token` 请求实施单飞锁（Single-Flight）。
- **OIDC 重签规则**：刷新请求传入 `scope` 时仅允许做原授权范围的子集收窄（越权返回 `invalid_scope`）；当原始授权包含 `openid` 时同步重签新鲜 `RS256 id_token`，严格遵循 OIDC Core §12.2 沿用原始 `auth_time` 且**不包含**旧 `nonce`。

### 4.2 RFC 7009 令牌吊销与 OIDC RP-Initiated Logout

**本节专属 YAML 配置**：

```yaml
ateng:
  boot:
    oauth2:
      server:
        endpoints:
          revoke-path: /oauth2/revoke
          logout-path: /oauth2/logout
        logout:
          # TARGET_CLIENT（默认，仅吊销目标客户端家族）或 ALL_CLIENTS（同租户跨客户端全量吊销）
          revocation-scope: TARGET_CLIENT
          # 登出时是否联动调用 OAuth2SubjectResolver.logoutCurrentSession() 注销宿主主会话
          logout-primary-session: true
          # 未传 post_logout_redirect_uri 时的可选默认登出完成页回调地址
          default-post-logout-redirect-uri: ""
          # 从已验签 id_token_hint 提取可选租户声明的键名（置空显式禁用）
          tenant-claim-name: tenant_id
```

**实战业务 Java 示例（1:1 提取自 `SampleOAuth2ServerIntegrationTest` & `OAuth2ConsentBridgeController`）**：

```java
// 1. 客户端通过 RFC 7009 端点吊销令牌（吊销 RT 时自动级联注销整族 AT）
oidcProvider.revokeToken(appConfig, activeAccessToken);

// 2. RP-Initiated Logout（GET/POST /oauth2/logout?id_token_hint=...&post_logout_redirect_uri=...&state=...）
//    联动吊销令牌家族与宿主 Sa-Token 主会话后，通过现有会话查询接口确认主登录态已同步清除
@Anonymous
@GetMapping("/session")
public Result<PortalSessionVO> currentSession() {
    boolean loggedIn = LoginHelper.isLogin();
    return Result.success(PortalSessionVO.builder().loggedIn(loggedIn).build());
}
```

**机制与边界说明**：
- **RFC 7009 跨客户端隔离与幂等性**：`POST /oauth2/revoke` 强校请求客户端认证（失败返回 HTTP `401 invalid_client`）；认证通过后无论是有效令牌、已过期/无效令牌，还是**提交他人客户端的令牌**，均幂等返回 HTTP `200 OK`（提交他人客户端令牌静默忽略，绝不越权吊销）；吊销 `refresh_token` 自动级联清除整族 `OAuth2TokenFamily`。
- **RP-Initiated Logout 校验链与跨租户分桶裁决**：携带 `id_token_hint` 时强制使用 `OAuth2IdTokenVerifier` 验签（同时支持 `ACTIVE` 与 `RETIRED_VERIFY_ONLY` 公钥）并核对 `iss`、`sub` 与 `aud`/`azp`，按规范**容忍已过期的 `exp`**，并支持从可选 `logout.tenant-claim-name`（默认 `tenant_id`，置空显式禁用，启动期拒绝 OIDC 核心保留声明）提取非空字符串或精确整数型租户声明（其余非标类型宽容忽略）。存在 `id_token_hint` 时按**同源原子配对优先级**解析有效租户：`verifiedHint.tenantId` >（仅当前主会话 `subjectId` 与 `verifiedHint.subjectId` 一致时回退 `currentSubject.tenantId`）> `targetClient.tenantId` > `TenantContextHolder.getTenantId()`；无 `id_token_hint` 时依次回退 `currentSubject.tenantId` > `targetClient.tenantId` > `TenantContextHolder.getTenantId()`，防止共享/跨租户客户端匿名登出漏吊销或同浏览器切租户/换号误杀他租户令牌家族。编程式结果 `OAuth2LogoutResult` 与 `OAuth2LogoutEvent` 对称携带 `tenantId`，但 HTTP 登出 JSON 响应绝不向外暴露租户标识；携带 `post_logout_redirect_uri` 时必须能从 `id_token_hint` 或 `client_id`（同传须一致）解析合法客户端并精确匹配 `postLogoutRedirectUris`，未匹配时直接返回 HTTP `400` 绝不跳转。

### 4.3 Redis Lua 双模原子存储与 Sa-Token 零冲突共生

**本节专属 YAML 配置**：

```yaml
ateng:
  boot:
    web:
      # 业务 Result<Long> 自动转 String 防前端精度丢失；协议数值（expires_in/exp 等）仍严格保持 Number
      long-to-string: true
    satoken:
      interceptor:
        enabled: true
        check-login: true
    oauth2:
      server:
        store:
          redis-enabled: true
          redis-key-prefix: "ateng:sample:oauth2:"
          max-local-entries: 50000
        satoken:
          enabled: true
          whitelist-enabled: true
          exception-exclusion-enabled: true
          subject-resolver-enabled: true
          # 多账号体系时指定具体 loginType（如 member）；留空时默认回退 LoginHelper.getPrimaryLoginType()
          login-type: ""
```

**机制与边界说明**：
- **Redis 单段 Lua 原子脚本（零 `KEYS *`）**：`RedisOAuth2TokenStore` 通过单键 `GETDEL` + 重放标记实现授权码严格单次消费；通过单段 Lua 脚本在 Redis 服务端原子完成 `refresh_token` 状态检查、`rotated` 覆写、新 AT/RT 写入与家族成员集合维护及重放整族级联删除；索引采用 `family:ats`、`family:rts`、`sub:families` Set 精确追踪与清理，**严禁 `KEYS *`**；设置 `store.redis-enabled=false` 或排查无 `StringRedisTemplate` 时自动启用基于 `ReentrantLock` 的 `InMemoryOAuth2TokenStore` 与 `InMemoryOAuth2ConsentStore`。
- **Sa-Token 三件套自动桥接**：类路径存在 `ateng-boot-satoken` 时默认装配（每项均可独立开关关闭）：
  1. `OAuth2SaTokenWhitelistProvider`：自动向 `SaTokenWhitelistProvider` 注册 7 个标准协议路径，防止未登录请求 `/oauth2/authorize` 被业务拦截器截胡为 HTTP 200 JSON；
  2. `OAuth2SaTokenExceptionExclusionMatcher`：实现核心异常豁免 SPI（含路径穿越段防御），确保协议端点异常直达 `OAuth2ProtocolExceptionHandler`；
  3. `SaTokenOAuth2SubjectResolver`：按可配 `loginType` 从 `LoginHelper` 读取 `userId`、`tenantId` 与 `TokenSession/AccountSession` 创建时间作为 `auth_time`，并在登出时同步注销对应账号体系会话。

---

## 5. 与 `ateng-boot-social` OIDC 零修改互操作实战

本模块已与 `ateng-boot-social` 内置的纯原生 `OidcOAuthProvider` 在真实 HTTP 端口完成全流程零修改端到端互操作验收（1:1 提取自 `SampleOAuth2ServerIntegrationTest`）：

```java
// 1. 构造零修改的 ateng-boot-social OidcOAuthProvider（本地 HTTP 测试配置 allowInsecureHttp 与短刷新冷却）
AtengSocialProperties.OidcGlobalConfig oidcGlobalConfig = new AtengSocialProperties.OidcGlobalConfig();
oidcGlobalConfig.setAllowInsecureHttp(true);
oidcGlobalConfig.setJwksRefreshCooldown(Duration.ofMillis(1));

OidcOAuthProvider oidcProvider = new OidcOAuthProvider(
        new RestClientSocialHttpClient(),
        oidcGlobalConfig,
        100L,
        Clock.systemUTC()
);

// 2. 配置 OidcAppConfig.issuerUri：自动发现 /.well-known/openid-configuration 与 /.well-known/jwks.json
SocialAppConfig appConfig = SocialAppConfig.builder()
        .appKey("corp-social-app")
        .provider("OIDC")
        .clientId("corp-social-rp")
        .clientSecret("DEMO_OIDC_RP_SECRET")
        .redirectUri("http://localhost:8080/social/oidc/callback")
        .scopes(List.of("openid", "profile", "email"))
        .pkce(true)
        .oidc(OidcAppConfig.builder()
                .issuerUri(baseUrl)
                .fetchUserInfo(true)
                .allowInsecureHttp(true)
                .build())
        .build();

// 3. 构建带 PKCE S256 与 nonce 的授权地址 -> 换码并自动验签 RS256 id_token 与 UserInfo sub
String authorizeUrl = oidcProvider.buildAuthorizeUrl(appConfig, SocialAuthorizeContext.builder()
        .appKey("corp-social-app")
        .state(state)
        .nonce(nonce)
        .codeVerifier(codeVerifier)
        .codeChallenge(codeChallenge)
        .build());

SocialUser socialUser = oidcProvider.exchangeUser(
        appConfig,
        SocialCallback.builder().code(code).state(state).build(),
        SocialExchangeContext.builder()
                .appKey("corp-social-app")
                .codeVerifier(codeVerifier)
                .nonce(nonce)
                .build()
);
```

> **互操作配置提醒**：`ateng-boot-social` `OidcOAuthProvider` 在 `/oauth2/token` 与 `/oauth2/revoke` 请求中采用表单提交 `client_id` 与 `client_secret`，因此接入方客户端的 `token-endpoint-auth-methods` 必须包含 `CLIENT_SECRET_POST`（默认即包含 `CLIENT_SECRET_BASIC` 与 `CLIENT_SECRET_POST`）；密钥轮换后当 `OidcOAuthProvider` 收到未知 `kid` 时会在冷却窗口外自动刷新 `/jwks.json` 并无缝验签通过。

---

## 6. 生产扩展接管与核心非功能边界

### 6.1 生产扩展接管 (SPI 与领域事件)

全部核心组件均通过 `@ConditionalOnMissingBean` 装配，在业务工程中向 Spring 容器声明对应接口实现 Bean 即可无侵入接管：

| SPI 接口 | 默认实现 | 典型生产接管场景 |
| :--- | :--- | :--- |
| `OAuth2ClientLoader` | `InMemoryOAuth2ClientLoader` | 对接数据库/配置中心客户端注册表；将密码学比对收敛在远端服务或仓库内部实现 `verifyClientSecret` |
| `OAuth2JwsSigner` / `OAuth2JwkSetProvider` | `LocalRsaJwsKeyManager` | 对接云 KMS/HSM 或内部签名 RPC 网关，授权服务器节点零私钥驻留 |
| `OAuth2TokenStore` | `RedisOAuth2TokenStore` / `InMemoryOAuth2TokenStore` | 替换为多区域缓存、自定义数据库审计或混合存储 |
| `OAuth2ConsentStore` | `RedisOAuth2ConsentStore` / `InMemoryOAuth2ConsentStore` | 将用户长期授权同意记忆落盘至关系型数据库（支持历史授权管理中心查看/解绑） |
| `OAuth2SubjectResolver` | `SaTokenOAuth2SubjectResolver`（无 Sa-Token 时回退 `UserContextHolder`） | 接入自定义网关透传登录态、Spring Session 或混合会话体系 |
| `OAuth2UserClaimsProvider` | 仅返回 `sub` 的最小默认实现 | 对接统一员工目录/账号中心，返回标准 OIDC 声明与 `custom-scope-claims` 扩展字段 |

**订阅全部六类零凭据领域事件（1:1 提取自 `OAuth2AuditEventRecorder`）**：

```java
@Component
public class OAuth2AuditEventRecorder {

    @EventListener
    public void onTokenIssued(OAuth2TokenIssuedEvent event) { /* 令牌签发 */ }

    @EventListener
    public void onTokenRefreshed(OAuth2TokenRefreshedEvent event) { /* RT 一次一密刷新 */ }

    @EventListener
    public void onTokenRevoked(OAuth2TokenRevokedEvent event) { /* RFC 7009 主动吊销 */ }

    @EventListener
    public void onTokenReuseDetected(OAuth2TokenReuseDetectedEvent event) { /* 授权码或 RT 重放整族自毁告警 */ }

    @EventListener
    public void onAuthorizationDenied(OAuth2AuthorizationDeniedEvent event) { /* 用户在同意页拒绝授权 */ }

    @EventListener
    public void onLogout(OAuth2LogoutEvent event) { /* RP-Initiated Logout 完成 */ }
}
```

### 6.2 `OAuth2ServerResultCode` 全量错误码表 (`67001 ~ 67016`)

| 内部错码 | 枚举常量 | 协议 `error` 与 HTTP 状态 | 典型触发场景 |
| :---: | :--- | :--- | :--- |
| `67001` | `INVALID_REQUEST` | `invalid_request` (`400`) | 缺少必填参数、重复参数、Basic 与表单双传秘钥、`prompt=none` 组合冲突 |
| `67002` | `INVALID_CLIENT` | `invalid_client` (`401` / `400`) | 客户端不存在、Basic/Post 凭据校验失败（授权端点查无此客户端返回 `400`） |
| `67003` | `UNAUTHORIZED_CLIENT` | `unauthorized_client` (`400`) | 客户端未被授权使用当前认证方式、授权模式或 `response_type` |
| `67004` | `INVALID_REDIRECT_URI` | `invalid_request` (`400`) | `redirect_uri` / `post_logout_redirect_uri` 未精确匹配、含 `*`/`#` 或非法协议（绝不 302 跳转） |
| `67005` | `UNSUPPORTED_GRANT_TYPE` | `unsupported_grant_type` (`400`) | 传入不支持的 `grant_type`（仅支持 `authorization_code`、`refresh_token`、`client_credentials`） |
| `67006` | `UNSUPPORTED_RESPONSE_TYPE` | `unsupported_response_type` (`400`/`302`) | 传入非 `code` 的 `response_type`（已裁出 Implicit） |
| `67007` | `INVALID_SCOPE` | `invalid_scope` (`400`) / `insufficient_scope` (`403`) | 请求或刷新扩权超出范围、同意页剔除 `openid`、M2M 令牌访问 `/oauth2/userinfo` |
| `67008` | `PKCE_VERIFICATION_FAILED` | `invalid_request` / `invalid_grant` (`400`) | 公开客户端缺 `S256` 挑战、尝试 `plain` 降级或 `code_verifier` 不匹配 |
| `67009` | `AUTHORIZATION_REQUEST_INVALID` | `invalid_request` (`400`) | `auth_req_id` 无效/过期/已消费，或当前登录主体与绑定主体不一致 |
| `67010` | `INVALID_AUTHORIZATION_CODE` | `invalid_grant` (`400`) | 授权码无效/过期、客户端或回调地址不匹配、或触发二次重放整族自毁 |
| `67011` | `INVALID_REFRESH_TOKEN` | `invalid_grant` (`400`) | 刷新令牌无效/过期、超家族绝对寿命上限或触发 Reuse Detection 整族自毁 |
| `67012` | `INVALID_ACCESS_TOKEN` | `invalid_token` (`401`) | Bearer 访问令牌缺失、过期或所属家族已吊销（附 `WWW-Authenticate`） |
| `67013` | `SIGNING_KEY_UNAVAILABLE` | `server_error` (`500`) | 未配置静态密钥且未开启开发自生成密钥，或签名执行异常 |
| `67014` | `INVALID_ID_TOKEN_HINT` | `invalid_request` (`400`) | `id_token_hint` JWS 验签失败、`iss` 不一致或与 `client_id` 冲突 |
| `67015` | `ACCESS_DENIED` | `access_denied` (`400`/`302`) | 用户在同意页主动拒绝授权 |
| `67016` | `INTERACTION_REQUIRED` | `login_required` / `consent_required` (`302`/`400`) | `prompt=none` / `max_age` 触发交互阻断或 `prompt=login` 未完成新鲜认证 |

### 6.3 核心非功能生产边界与排障指南

1. **多副本部署底线**：生产环境多节点集群部署务必同时满足两点——① 引入 Redis 启用 `RedisOAuth2TokenStore`（单段 Lua 原子轮换防双花）；② 通过静态 `jwk.keys` 或统一外部 `OAuth2JwsSigner` / `OAuth2JwkSetProvider` 共享签名私钥与公钥集（关闭 `auto-generate-dev-key`）。
2. **协议响应始终保持 `Cache-Control: no-store`**：除 Discovery 与 JWKS 端点输出 `Cache-Control: public, max-age=...` 之外，所有授权重定向、令牌签发、UserInfo、吊销、登出及错误响应一律附带 `Cache-Control: no-store` 与 `Pragma: no-cache`。
3. **关闭总开关平滑退让**：配置 `ateng.boot.oauth2.server.enabled=false` 时全部协议端点与自动装配 Bean 静默退让不生效；Sa-Token 桥接三项组件亦支持通过 `ateng.boot.oauth2.server.satoken.*` 单独降级关闭。

---

## 7. 完整 YAML 配置属性清单

| 配置键 (`ateng.boot.oauth2.server.*`) | 类型 | 默认值 | 说明 |
| :--- | :--- | :---: | :--- |
| `enabled` | `boolean` | `true` | 是否启用 OAuth 2.0 / OIDC 授权服务器底座 |
| `issuer` | `String` | `null` | 权威发行方标识 `iss`；为空时按当前请求源自动推导 |
| `allow-insecure-http-redirect` | `boolean` | `false` | 是否放行本地回环 HTTP 回调地址（`localhost`/`127.0.0.1`/`[::1]`） |
| `allow-custom-scheme-redirect` | `boolean` | `false` | 是否放行原生应用自定义 Scheme 回调地址 |
| `require-pkce-for-confidential-clients` | `boolean` | `false` | 是否全局强制机密客户端使用 PKCE `S256`（公开客户端始终强制） |
| `include-user-claims-in-id-token` | `boolean` | `false` | 是否将经 Scope 裁剪的用户声明内嵌至 `id_token` |
| `login-page-url` | `String` | `null` | 未登录或触发重新认证时跳转的登录页 URL |
| `consent-page-url` | `String` | `null` | 需要用户确认授权范围时跳转的 SPA 同意页 URL |
| `custom-scope-claims` | `Map<String, List<String>>` | `{}` | 自定义 Scope 到 Claim 名称列表映射字典 |
| `endpoints.enabled` | `boolean` | `true` | 是否注册 7 个内置标准协议端点控制器 |
| `endpoints.discovery-path` | `String` | `/.well-known/openid-configuration` | Discovery 元数据路径 |
| `endpoints.jwks-path` | `String` | `/.well-known/jwks.json` | JWKS 公钥集发布路径 |
| `endpoints.authorize-path` | `String` | `/oauth2/authorize` | 授权端点路径 |
| `endpoints.token-path` | `String` | `/oauth2/token` | 令牌端点路径 |
| `endpoints.user-info-path` | `String` | `/oauth2/userinfo` | UserInfo 端点路径 |
| `endpoints.revoke-path` | `String` | `/oauth2/revoke` | RFC 7009 吊销端点路径 |
| `endpoints.logout-path` | `String` | `/oauth2/logout` | RP-Initiated Logout 端点路径 |
| `token.authorization-request-ttl` | `Duration` | `5m` | 待决授权请求 `auth_req_id` 存活时间 |
| `token.authorization-code-ttl` | `Duration` | `5m` | 授权码有效时间与已消费重放标记留存时长 |
| `token.access-token-ttl` | `Duration` | `30m` | 不透明访问令牌默认有效时间 |
| `token.refresh-token-ttl` | `Duration` | `7d` | 刷新令牌单次轮换有效时间 |
| `token.refresh-token-max-lifetime` | `Duration` | `30d` | 令牌家族绝对最长生命周期上限（`0` 表示不限制） |
| `token.id-token-ttl` | `Duration` | `1h` | `id_token` 默认有效时间 |
| `token.jwks-cache-max-age` | `Duration` | `600s` | Discovery 与 JWKS HTTP 响应缓存时长 |
| `store.redis-enabled` | `boolean` | `true` | 存在 `StringRedisTemplate` 时是否优先启用 Redis Lua 分布式存储 |
| `store.redis-key-prefix` | `String` | `"ateng:oauth2:"` | Redis 键命名空间前缀 |
| `store.max-local-entries` | `long` | `100000` | 单机内存模式最大缓存条目上限 |
| `jwk.auto-generate-dev-key` | `boolean` | `false` | 缺密钥时是否生成开发用内存临时 RSA 2048 密钥对 |
| `jwk.keys[*].kid` | `String` | `null` | 可选密钥 ID（为空时自动按 RFC 7638 Thumbprint 计算） |
| `jwk.keys[*].alg` | `String` | `"RS256"` | 签名算法（首期锁定 `RS256`） |
| `jwk.keys[*].status` | `OAuth2KeyStatus` | `ACTIVE` | 密钥状态：`ACTIVE` / `RETIRED_VERIFY_ONLY` |
| `jwk.keys[*].private-key-pem` | `String` | `null` | PKCS#8 PEM/Base64 格式 RSA 私钥（`RETIRED_VERIFY_ONLY` 可省略） |
| `jwk.keys[*].public-key-pem` | `String` | `null` | X.509 PEM/Base64 格式 RSA 公钥（含私钥时可省略） |
| `logout.revocation-scope` | `OAuth2LogoutRevocationScope` | `TARGET_CLIENT` | 登出令牌家族吊销范围：`TARGET_CLIENT` / `ALL_CLIENTS` |
| `logout.logout-primary-session` | `boolean` | `true` | 登出时是否联动注销当前主系统会话 |
| `logout.default-post-logout-redirect-uri` | `String` | `null` | 未传 `post_logout_redirect_uri` 时的可选默认回跳地址 |
| `logout.tenant-claim-name` | `String` | `"tenant_id"` | 从已验签 `id_token_hint` 提取可选租户声明的键名（置空显式禁用，拒绝 OIDC 核心保留声明） |
| `satoken.enabled` | `boolean` | `true` | 是否启用 `ateng-boot-satoken` 自动桥接配置 |
| `satoken.whitelist-enabled` | `boolean` | `true` | 是否自动将 7 个协议端点加入 Sa-Token 白名单 |
| `satoken.exception-exclusion-enabled` | `boolean` | `true` | 是否自动注册协议路径 Sa-Token 异常豁免匹配器 |
| `satoken.subject-resolver-enabled` | `boolean` | `true` | 是否自动装配基于 `LoginHelper` 的主体解析与登出联动器 |
| `satoken.login-type` | `String` | `null` | 指定绑定的 Sa-Token `loginType`（为空时自动回退主账号类型） |
| `clients.<id>.client-name` | `String` | `clientId` | 客户端展示名称 |
| `clients.<id>.client-type` | `OAuth2ClientType` | `CONFIDENTIAL` | 客户端类型：`CONFIDENTIAL` / `PUBLIC` |
| `clients.<id>.client-secret` | `String` | `null` | 已编码秘钥（推荐 `$pbkdf2-sha256$` / `{pbkdf2}` / `{bcrypt}`，测试可用 `{noop}`） |
| `clients.<id>.token-endpoint-auth-methods` | `Set<OAuth2ClientAuthMethod>` | 依据类型自动推导 | 允许认证方式：`CLIENT_SECRET_BASIC` / `CLIENT_SECRET_POST` / `NONE` |
| `clients.<id>.authorized-grant-types` | `Set<OAuth2GrantType>` | 依据类型自动推导 | 允许授权类型：`AUTHORIZATION_CODE` / `REFRESH_TOKEN` / `CLIENT_CREDENTIALS` |
| `clients.<id>.redirect-uris` | `Set<String>` | `[]` | 精确注册的授权回调地址集合 |
| `clients.<id>.post-logout-redirect-uris` | `Set<String>` | `[]` | 精确注册的登出回跳地址集合 |
| `clients.<id>.allowed-scopes` | `Set<String>` | `[]` | 允许请求的 Scope 集合 |
| `clients.<id>.require-pkce` | `Boolean` | `null` | 机密客户端是否强制 PKCE（为 `null` 时继承全局配置） |
| `clients.<id>.auto-approve` | `boolean` | `false` | 是否跳过交互式同意页直接自动批准 |
| `clients.<id>.access-token-ttl` | `Duration` | `null` | 客户端级访问令牌有效期覆写 |
| `clients.<id>.refresh-token-ttl` | `Duration` | `null` | 客户端级刷新令牌有效期覆写 |
| `clients.<id>.refresh-token-max-lifetime` | `Duration` | `null` | 客户端级令牌家族绝对寿命覆写 |
| `clients.<id>.id-token-ttl` | `Duration` | `null` | 客户端级 `id_token` 有效期覆写 |
| `clients.<id>.tenant-id` | `String` | `null` | 客户端归属可选多租户标识 |
| `clients.<id>.metadata` | `Map<String, Object>` | `{}` | 可选客户端扩展元数据字典 |

> 完整多控制器交互示例与可一键启动的体验工程，请参阅：[ateng-boot-sample-oauth2-server README](../ateng-boot-samples/ateng-boot-sample-oauth2-server/README.md)。
