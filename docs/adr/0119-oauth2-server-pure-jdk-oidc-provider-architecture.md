# ADR-0119: 纯 JDK 17 轻量 OAuth 2.0 / OIDC 1.0 Core 授权服务器底座 ateng-boot-oauth2-server 架构决策

- **状态 (Status)**: `Accepted`（设计与孵化跟踪 GitHub Issue [`#1235`](https://github.com/atengk/ateng-boot/issues/1235)；`2026-12-15` 增量修订跟踪 [`#1254`](https://github.com/atengk/ateng-boot/issues/1254)）
- **日期 (Date)**: `2026-12-14`
- **作者 (Author)**: `Ateng`
- **关联模块 (Modules)**: `ateng-boot-oauth2-server`、`ateng-boot-core`、`ateng-boot-bom`、`ateng-boot-satoken`、`ateng-boot-web`、`ateng-boot-social`、`ateng-boot-samples/ateng-boot-sample-oauth2-server`
- **演进溯源 (Relates to)**: 继承并践行 [ADR-0003](./0003-dependency-management-via-bom-import.md)（BOM 统管）、[ADR-0005](./0005-jackson-customizer-over-objectmapper-override.md)（Jackson 定制与数值保真）、[ADR-0006](./0006-dependency-baseline-and-upgrade-strategy.md)（JDK 17 编译基线）、[ADR-0011](./0011-zero-bloat-and-co-located-utilities.md)（纯原生零膨胀）、[ADR-0029](./0029-virtual-threads-and-adaptive-async-runtime.md)（`ReentrantLock` 防虚拟线程 Pinning）、[ADR-0113](./0113-core-native-cryptography-primitives-and-cross-module-convergence-architecture.md)（Core `RsaUtil` 原语下沉与复用）及 [ADR-0114](./0114-social-native-restclient-providers-and-non-auto-issue-architecture.md)（OIDC RP 客户端互操作基线）。

---

## 1. 背景与痛点 (Context & Problem Statement)

在企业级统一身份源（IdP）建设中，第三方 Web SPA（PKCE `S256`）、服务端应用及标准 OIDC Relying Party（含仓库内置 `ateng-boot-social` `OidcOAuthProvider`）对授权服务器提出了刚性协议要求：强制支持 PKCE `S256`（拒绝 `plain` 降级）、发布标准 OIDC Discovery 与支持多公钥轮换的 JWKS、签发携带 `kid` 的非对称 `RS256` `id_token`、提供按 Scope 裁剪的 `/oauth2/userinfo`、实施一次一密且具备 Reuse Detection 家族吊销的 `Refresh Token` 轮换、严格字节级 `redirect_uri` 防开放重定向、RFC 7009 `/oauth2/revoke`、RP-Initiated Logout，以及严格符合 RFC 6749/6750 语义的 HTTP `400`/`401`/`403` JSON 响应与 `Cache-Control: no-store`。

既有方案存在三类结构性痛点：
1. **三方插件协议缺失与依赖臃肿**：经评估常见方案（如 `sa-token-oauth2`），其缺失 PKCE `S256`、Discovery/JWKS/UserInfo/Logout 等 OIDC Core 能力，默认绑定对称 `HS256` 与非一次一密刷新语义，直接与 `ateng-boot-social` 已落地的纯非对称 `RS256/ES256 + JWKS` 校验线冲突；而引入 Nimbus JOSE+JWT、BouncyCastle 或 Spring Authorization Server 又会引入庞大传递依赖链并打破框架既有的轻量化与 Sa-Token 会话体系；
2. **协议响应与 Web/Sa-Token 框架契约冲突**：`ateng-boot-web` 默认全局 `longToString` 会误将协议层数值字段（`expires_in`、`exp`、`iat`、`auth_time`、`updated_at`）序列化为字符串；`SaTokenExceptionHandler`（`@Order(HIGHEST_PRECEDENCE + 100)`）若不加豁免与路由隔离，会将协议端点抛出的鉴权异常改写为 HTTP 200 `Result.fail(...)`；
3. **跨模块能力铺垫已就绪**：`#1239` 已在 `ateng-boot-core` `RsaUtil` 中补齐纯 JDK 17 RSA JWK 导出与 RFC 7638 `kid` Thumbprint 计算，`#1241` 已在 `ateng-boot-satoken` `SaTokenExceptionHandler` 中新增 `SaTokenExceptionExclusionMatcher` SPI；同时经核查仓库基线，根 `pom.xml` 与 `ateng-boot-bom/pom.xml` 统一锁定编译字节码为 **JDK 17 LTS**（通过 `ReentrantLock` 兼容 JDK 21+ 虚拟线程运行时），且错误码 `67001 ~ 67999` 区间尚完全空闲。

为此，决定孵化纯 JDK 17、零重依赖的标准 OAuth 2.0 / OIDC 1.0 Core 授权服务器 Starter **`ateng-boot-oauth2-server`**（按需独立引入，不进入 `ateng-boot-all`），纳入根 `pom.xml` 与 `ateng-boot-bom/pom.xml` 统管，包名定为 `io.github.atengk.boot.oauth2.server`，配置前缀定为 `ateng.boot.oauth2.server`，独占 `OAuth2ServerResultCode`（`67001 ~ 67999`）。

---

## 2. 决策内容与落地设计 (Decision & Architecture)

```mermaid
flowchart LR
    RP["第三方应用 / OIDC RP (如 ateng-boot-social)"] --> EP["7 个标准协议端点 (Discovery/JWKS/Authorize/Token/UserInfo/Revoke/Logout)"]
    SPA["宿主前端 SPA 同意页控制器"] --> FACADE["OAuth2ServerTemplate (核心编排门面)"]
    EP --> ADV["专属高优先级协议异常处理 + 数值保真 JSON"]
    EP --> FACADE
    FACADE --> STORE["OAuth2TokenStore / OAuth2ConsentStore (Redis Lua 或 ReentrantLock 有界内存)"]
    FACADE --> CLIENT["OAuth2ClientLoader (零秘钥 OAuth2Client + verifyClientSecret)"]
    FACADE --> SIGN["OAuth2JwsSigner / OAuth2JwkSetProvider (RS256 + ACTIVE/RETIRED 公钥轮换)"]
    FACADE --> CLAIMS["OAuth2UserClaimsProvider (引擎级 Scope 白名单强制裁剪)"]
    FACADE --> SUB["OAuth2SubjectResolver (可选桥接 Sa-Token / 独立 SPI)"]
    FACADE --> EVT["六类零凭据 Spring 领域事件"]
```

### 核心架构支柱与真实权衡 (Design & Trade-offs)

1. **基线对齐、零重依赖与可选协作边界**：
   - 严格恪守 [ADR-0006](./0006-dependency-baseline-and-upgrade-strategy.md) 采用 **JDK 17** 编译字节码（纠偏 Issue `#1235` 原文中关于“JDK 21”编译与 `ateng-boot-dependencies` 的表述，统一纳入根 `pom.xml` 与 `ateng-boot-bom/pom.xml`），全链路并发控制采用 `ReentrantLock` 杜绝 JDK 21+ 虚拟线程 Carrier Pinning；
   - 强依赖仅限 `ateng-boot-core` 与 `spring-boot-autoconfigure`；`ateng-boot-satoken`、`ateng-boot-redis`（`spring-data-redis`）、`ateng-boot-web`、`spring-webmvc` 全部声明 `<optional>true</optional>`，零 Nimbus JOSE+JWT、零 BouncyCastle、零 `sa-token-oauth2`；
   - **命名空间预留权衡**：配置前缀采用分层 `ateng.boot.oauth2.server`、包名采用 `io.github.atengk.boot.oauth2.server`，为未来可能孵化的正交客户端或资源服务器校验组件（如 `oauth2-resource-server`）留出无冲突演化空间。
2. **纯标准协议端点与宿主 Consent UI 彻底解耦**：
   - 仅内置 **7 个标准 RFC/OIDC 协议端点**（均支持配置路径与开关）：`GET /.well-known/openid-configuration`、`GET /.well-known/jwks.json`、`GET /oauth2/authorize`、`POST /oauth2/token`、`GET/POST /oauth2/userinfo`、`POST /oauth2/revoke`、`GET/POST /oauth2/logout`；
   - **明确取舍**：不内置任何面向前端同意页的业务 JSON Controller（如 `/oauth2/consent`），避免将宿主系统的业务登录态校验、CORS/CSRF 策略与 UI 契约耦合进协议层。SPA 同意页所需的查询待决请求、恢复续跑、批准与拒绝动作全部收敛至 `OAuth2ServerTemplate`，由宿主在自有受保护 Controller 中以标准 `Result<T>` 自主编排。
3. **Opaque Token 摘要存储、单权威 Issuer 与默认 `introspect` 边界**：
   - `access_token` 与 `refresh_token` 均使用 256-bit `SecureRandom` 生成不透明高熵令牌，**`OAuth2TokenStore` 持久层仅落 SHA-256 摘要**，确保缓存或持久化意外泄漏时攻击者无法还原出可用 Bearer 令牌，同时支持毫秒级确定性吊销；
   - **明确取舍**：首期不内置 RFC 7662 HTTP `POST /oauth2/introspect` 端点（令牌内省通过 `OAuth2ServerTemplate.validateAccessToken(...)` 进程内门面与 `/oauth2/userinfo` 承接）；在多租户模型上采纳**单权威 `issuer` + 全链路透传可选 `tenantId`**，避免每个租户裂变独立 Discovery/JWKS 路由增加接入心智负担。
4. **安全基线：防开放重定向、PKCE 防降级、Code/RT 家族防重放与 Scope 裁剪**：
   - **`redirect_uri` 与错误分流（RFC 6749 §4.1.2.1）**：严格字节级精确匹配注册列表，严禁 `*`、`#fragment` 与 `/../` 路径穿越；默认强制 `https://`（仅显式开关允许 RFC 8252 本地回环或原生端自定义 Scheme）；`client_id` 或 `redirect_uri` 任一无效时绝不 302 跳转，直接返回 HTTP 400 JSON；支持 OIDC `prompt`（`none`/`login`/`consent`）与 `max_age`；
   - **客户端认证与 PKCE 防降级**：支持 `client_secret_basic`（严格 RFC 6749 §2.3.1 URL 解码）、`client_secret_post` 与 `none`，单请求同时携带 Basic 与表单 `client_secret` 时直接拒收 `400 invalid_request`；Public Client 强制 PKCE `S256`（禁 `plain`），Confidential Client 按配置决定是否强制 PKCE，但只要授权期携带 `code_challenge` 则换码期必校 `code_verifier`；
   - **Code 与 RT 家族防重放**：授权码经 `GETDEL` 原子一次消费后保留短效已消费标记（默认 `5m`）指向关联令牌家族，检测到二次重放自动回溯吊销已签发 AT/RT 家族；**Refresh Token 采用零宽限严格一次一密轮换**（Redis 单段 Lua 或 `ReentrantLock` 原子流转），任何已轮换或已吊销 RT 再次提交即触发 Reuse Detection，原子级联吊销整个 `OAuth2TokenFamily` 下的全部 RT 与活跃 AT 并发布 `OAuth2TokenReuseDetectedEvent`；刷新请求 `scope` 只缩不扩，原含 `openid` 时重签新鲜 `id_token`（沿用原 `auth_time` 且不含 `nonce`）；
   - **`client_credentials` 隔离与引擎级 Claims 裁剪**：`client_credentials` 严禁签发 `refresh_token` 与 `id_token`，`/oauth2/userinfo` 强校令牌含 `openid` Scope 与人类 `subjectId`（否则返回 HTTP `403` + `WWW-Authenticate: Bearer error="insufficient_scope"`）；引擎对 `OAuth2UserClaimsProvider` 返回字段按已授权 Scope 白名单执行强制裁剪，`id_token` 默认仅含核心声明 + `at_hash`（按需开关内嵌用户声明）。
5. **非对称 `RS256` 签名、安全冷启动与 RP-Initiated Logout**：
   - 首期锁定 `RS256` 并复用 Core `RsaUtil` 生成标准 JWK（`ACTIVE` + `RETIRED_VERIFY_ONLY` 双态支持平滑轮换）；通过 `OAuth2JwsSigner` / `OAuth2JwkSetProvider` SPI 支持远端 RPC 签名与授权节点零私钥驻留；
   - **冷启动防御权衡**：未提供自定义 `OAuth2JwsSigner` 且未配置静态密钥时，**默认防御性平滑待命并在首次签发时 Fail-Fast 报错**（防止 K8s 多副本各自隐式生成随机密钥导致 JWKS 飘移），仅在显式开启 `jwk.auto-generate-dev-key=true` 时才自动生成内存临时 RSA 2048 密钥对；
   - **RP-Initiated Logout**：`id_token_hint` 强校 JWS 签名与 `iss`/`aud`（容忍 `exp` 已过期）；携带 `post_logout_redirect_uri` 时必须经 `id_token_hint` 或 `client_id`（双传须一致）精确匹配注册登出回调，否则 HTTP 400 绝不跳转；默认吊销目标客户端令牌家族并联动 `OAuth2SubjectResolver.logoutCurrentSession()`（均支持配置范围/开关）。
     - **跨租户/共享客户端登出分桶裁决修订（`#1254` / `2026-12-15`）**：令牌家族按 `(subjectId, tenantId)` 分桶存储，而全局共享客户端（`client.tenantId` 为空或全局默认租户）在匿名浏览器顶层跳转登出时缺少主会话上下文，因此支持从已验签 `id_token_hint` 提取可选租户声明（通过 `logout.tenant-claim-name` 配置，默认 `tenant_id`，置空显式禁用，启动期拒绝 OIDC 核心保留声明；仅接受非空字符串与精确整数型数值，其余类型宽容忽略）。为防止同浏览器切租户或换号导致 `subjectId` 与 `tenantId` 双源混拼（漏吊销或跨租户误杀），存在 `id_token_hint` 时采用**同源原子配对优先级**：`verifiedHint.tenantId` >（仅主体与 `verifiedHint.subjectId` 一致时回退 `currentSubject.tenantId`）> `targetClient.tenantId` > `TenantContextHolder.getTenantId()`；无 `id_token_hint` 时依次回退 `currentSubject.tenantId` > `targetClient.tenantId` > `TenantContextHolder.getTenantId()`。明确取舍：① **仅登出侧消费**，不改动 `OAuth2IdTokenBuilder` 默认最小声明契约，避免向外部 RP 隐式暴露内部租户标识；② 保持 `clientLoader.loadByClientId(targetClientId, TenantContextHolder.getTenantId())` 原入参语义，避免破坏将非空 `tenantId` 视为严格过滤条件的自定义客户端加载器加载共享客户端；③ 编程式结果 `OAuth2LogoutResult` 与 `OAuth2LogoutEvent` 对称携带 `tenantId`，但 HTTP 登出 JSON 响应绝不向外暴露租户标识。
6. **零秘钥委托核验、框架防劫持共生、默认运维参数与错误码**：
   - `OAuth2Client` 公开模型不含 `clientSecret`，校验收敛于 `OAuth2ClientLoader.verifyClientSecret(clientId, rawSecret)`；内置内存加载器支持 Core `PasswordUtil`（`{pbkdf2}`/`{bcrypt}`）并兼容 `{noop}` 供本地测试且恒定时间比对；
   - 协议控制器装配限定范围的专属高优先级 `@RestControllerAdvice`（`@Order(Ordered.HIGHEST_PRECEDENCE + 50)`），并强制对数值时间/有效期字段数值保真；存在 `ateng-boot-satoken` 时默认自动装配 `SaTokenWhitelistProvider`、基于 `#1241` SPI 的 `SaTokenExceptionExclusionMatcher` 与可配 `loginType` 的 `SaTokenOAuth2SubjectResolver`（均可独立开关关闭）；
   - Discovery / JWKS 端点默认输出 `Cache-Control: public, max-age=600`，其余协议端点与错误响应强制 `Cache-Control: no-store`、`Pragma: no-cache`；`/oauth2/revoke` 有效/无效令牌均幂等返回 `200`，且严格限制仅能吊销归属本 `client_id` 的令牌（跨客户端提交静默忽略）。

#### 默认生命周期配置基线（`java.time.Duration`，均支持客户端级覆写）

| 配置项 | 默认值 | 说明 |
| :--- | :---: | :--- |
| `authorizationRequestTtl` | `5m` | `auth_req_id` 待决授权请求存活时间 |
| `authorizationCodeTtl` | `5m` | 授权码存活时间与已消费重放标记留存窗 |
| `accessTokenTtl` | `30m` | Opaque Access Token 有效时间 |
| `refreshTokenTtl` | `7d` | 单次 Refresh Token 轮换有效时间 |
| `refreshTokenMaxLifetime` | `30d` | 令牌家族绝对最长生命周期上限（`0` 表示不限） |
| `idTokenTtl` | `1h` | `id_token` JWS 有效时间 |
| `jwksCacheMaxAge` | `600s` | Discovery 与 JWKS HTTP 响应缓存时长 |

#### 错误码规划：`OAuth2ServerResultCode`（独占 `67001 ~ 67999`）

| 错码 | 枚举语义 | 对应协议场景 |
| :--- | :--- | :--- |
| `67001` | `INVALID_REQUEST` | 协议请求参数缺失、格式非法或认证方式冲突（`invalid_request`） |
| `67002` | `INVALID_CLIENT` | 客户端不存在或客户端身份认证失败（`invalid_client`） |
| `67003` | `UNAUTHORIZED_CLIENT` | 客户端未授权使用当前认证方式、授权模式或响应类型（`unauthorized_client`） |
| `67004` | `INVALID_REDIRECT_URI` | 回调地址或登出回调地址未精确匹配、含通配/`#fragment` 或违反传输协议 |
| `67005` | `UNSUPPORTED_GRANT_TYPE` | 不支持的 `grant_type`（`unsupported_grant_type`） |
| `67006` | `UNSUPPORTED_RESPONSE_TYPE` | 不支持的 `response_type`（`unsupported_response_type`） |
| `67007` | `INVALID_SCOPE` | 请求 `scope` 超限、尝试扩权或 `/oauth2/userinfo` 缺少 `openid`（`invalid_scope` / `insufficient_scope`） |
| `67008` | `PKCE_VERIFICATION_FAILED` | Public Client 缺失 PKCE、尝试 `plain` 降级或 `code_verifier` 不匹配 |
| `67009` | `AUTHORIZATION_REQUEST_INVALID` | `auth_req_id` 不存在、已过期、已被消费或主会话 `subjectId` 不匹配 |
| `67010` | `INVALID_AUTHORIZATION_CODE` | 授权码无效、已过期、客户端/回调不匹配或触发二次重放家族自毁（`invalid_grant`） |
| `67011` | `INVALID_REFRESH_TOKEN` | 刷新令牌无效、已过期或触发一次一密 Reuse Detection 全家族吊销（`invalid_grant`） |
| `67012` | `INVALID_ACCESS_TOKEN` | 访问令牌无效、已过期或已随家族吊销（`invalid_token`） |
| `67013` | `SIGNING_KEY_UNAVAILABLE` | 未配置且未开启开发自生成密钥，或签名服务失败 |
| `67014` | `INVALID_ID_TOKEN_HINT` | `id_token_hint` JWS 验签、`iss`/`aud` 或归属客户端校验失败 |
| `67015` | `ACCESS_DENIED` | 用户拒绝授权或同意页显式拒绝（`access_denied`） |
| `67016` | `INTERACTION_REQUIRED` | `prompt=none` 或 `max_age` 触发 `login_required` / `consent_required` |

#### 严格排除边界

- 明确裁出 OAuth 2.0 Implicit（`response_type=token`）、ROPC（`grant_type=password`）、SAML 2.0 与 CAS；
- 首期不内置带持久化队列的异步 Back-Channel Logout 投递（SPI 可预留结构）；
- 严禁耦合任何业务用户表、租户管理表结构、管理后台 CRUD Controller 或特定项目权限码。

---

## 3. 后果与演进考量 (Consequences)

- **正向收益**：任何服务通过 `ateng-boot-bom` 按需引入单个轻量 JAR 即可具备符合 RFC 6749/7636/7009 与 OIDC 1.0 Core 安全基线的生产级 IdP 引擎，与 `ateng-boot-social` OIDC 客户端开箱零修改端到端互通，与 `ateng-boot-web`/`ateng-boot-satoken` 零冲突共存，且全链路虚拟线程友好、无 Redis 时可单机内存自洽验证。
- **妥协与约束**：
  1. 严格零宽限一次一密 RT 轮换意味多标签页未做单飞（Single-Flight）锁并发刷新时会触发 Reuse Detection 家族吊销，前端 SPA/SDK 需在客户端侧收敛刷新请求；
  2. 单权威 `issuer` 架构不支持单进程对外暴露多域名/多路径动态 Discovery；多租户场景统一通过业务侧及 `tenantId` 声明区分；
  3. 默认缺失密钥时在首次签发才 Fail-Fast 而非阻止宿主启动，部署生产前应通过初始化校验或预置签名密钥确保多副本 JWKS 一致；
  4. 首期不提供 HTTP `/oauth2/introspect`，外部非同进程资源服务若需验票需通过业务网关 RPC 调用 `OAuth2ServerTemplate.validateAccessToken` 或使用 `/oauth2/userinfo`。
- **未来演进路径**：已在 `OAuth2SigningKey`、`OAuth2JwsSigner` 与端点开关模型中预留扩展位，后续可在保持现有 SPI 100% 向后兼容的前提下平滑增量扩充 `ES256`/`PS256` 签名套件、RFC 7662 `/oauth2/introspect`、可选宽限防并发刷新窗口及异步 Back-Channel Logout 队列插件。
