# OAuth2 Server 授权服务器与 OIDC 1.0 Core IdP 底座

`ateng-boot-oauth2-server` 是基于 JDK 17、Spring Boot 3 与 `ateng-boot-core` 原语构建的零重依赖标准 OAuth 2.0（RFC 6749 / 7636 / 7009）与 OIDC 1.0 Core 授权服务器底座，提供 PKCE `S256`、`RS256` `id_token` 签发、Discovery / JWKS 密钥轮换发布、刷新令牌家族防重放吊销及 RP-Initiated Logout 能力。底座默认以单权威 `issuer` 结合全链路可选 `tenantId` 透传运行，并严格保持与宿主业务用户表、同意页 UI 及存储引擎解耦。

## Language

**OAuth2ServerTemplate**:
授权服务器对外唯一编程式核心编排门面，对称提供待决授权请求查询、批准/拒绝与恢复续跑、令牌签发与刷新、不透明令牌进程内校验、令牌吊销、Discovery/JWKS 构建、UserInfo 声明裁剪及 RP-Initiated Logout 处理能力。
_Avoid_: OAuth2Service, OAuth2Manager, OidcServerUtil

**OAuth2Client**:
已注册第三方接入客户端的零秘钥公开配置模型，承载客户端标识、类型（机密或公开）、允许认证方式、授权类型、精确回调与登出回调列表、允许 Scope、PKCE 与生命周期覆写策略及可选归属 `tenantId`（全局/跨租户共享客户端可置空或设为全局默认租户，其归属租户与终端用户的令牌分桶租户相互独立），绝不包含客户端秘钥或哈希。
_Avoid_: OAuthApp, ClientDetails, SocialAppConfig, SharedTenantClient

**OAuth2ClientLoader**:
客户端加载与密码学委托核验 SPI，按 `clientId` 解析 `OAuth2Client` 并将 `verifyClientSecret(clientId, rawSecret)` 核验收敛至持久层或远程服务内部，防止秘钥哈希跨边界外泄；默认内置支持运行期对称注册与注销的内存实现。
_Avoid_: ClientRepository, ClientDao, OAuth2ClientDetailsService

**OAuth2AuthorizationRequest**:
由短效 `auth_req_id` 索引的待决授权请求上下文快照，固化请求客户端、精确回调地址、已校验 Scope 集合、`state`、`nonce`、PKCE `code_challenge`、`prompt`/`max_age` 参数及已登录主会话强绑定的 `subjectId`，支撑与前端 SPA 同意页的安全解耦桥接。
_Avoid_: AuthRequest, ConsentTicket, PendingAuth

**OAuth2AuthorizationCode**:
原子单次消费的高熵授权码记录（持久层仅存储摘要），强绑定所属客户端、回调地址、主体身份、授权时间 `authTime`、已批准 Scope 集合、PKCE 挑战及 `nonce`，消费后留存短效已消费标记以回溯吊销重放攻击关联的令牌家族。
_Avoid_: AuthCode, GrantCode, OAuthCode

**OAuth2TokenFamily**:
锚定同一次用户授权的刷新令牌轮换谱系，按主体与有效租户 `(subjectId, tenantId)` 维度隔离索引，记录唯一家族标识、绝对最长生命周期上限与关联的活跃刷新令牌及访问令牌集合，并在触发一次一密 Reuse Detection 或主动吊销时执行全家族原子级联失效。
_Avoid_: TokenChain, RefreshGroup, SessionFamily

**OAuth2AccessToken / OAuth2RefreshToken**:
256-bit 高熵不透明访问令牌与单次轮换刷新令牌领域记录（持久层仅落 SHA-256 摘要），分别表征资源访问凭证与家族内可轮换续期凭证。
_Avoid_: BearerToken, JwtAccessToken, OAuthSession

**OAuth2TokenStore**:
授权请求、授权码、访问令牌与刷新令牌家族的持久化及原子状态流转 SPI，支持通过 Redis Lua 原子脚本实现单次消费与防并发重放检测，并在无 Redis 时平滑降级为基于纯 JDK `ReentrantLock` 的有界内存存储。
_Avoid_: TokenDao, TokenRepository, OAuth2Cache

**OAuth2ConsentRecord / OAuth2ConsentStore**:
用户针对特定客户端与主体的历史授权同意记录及持久化 SPI，保存已记忆批准的 Scope 集合并透传 `tenantId` 隔离，用于静默授权跳过重复确认及支持 `prompt=consent` 强制重确认。
_Avoid_: ApprovalStore, UserConsentDao, GrantHistory

**OAuth2AuthenticatedSubject / OAuth2SubjectResolver**:
主登录会话主体快照（封装 `subjectId`、`authTime`、可选 `tenantId` 与 `sessionId`）及当前请求主体解析与登出联动 SPI，在类路径集成 `ateng-boot-satoken` 时默认按可配 `loginType` 桥接 `LoginHelper`。
_Avoid_: LoginUser, PrincipalVO, CurrentUserResolver

**OAuth2UserClaims / OAuth2UserClaimsProvider**:
OIDC 标准用户声明载荷模型与宿主按 `subjectId` 及已授权 Scope 查询声明的 SPI；所有返回属性均由授权引擎依据已授权 Scope 白名单强制执行最小化裁剪，严防未授权隐私泄漏。
_Avoid_: UserInfoDTO, OidcUserService, ProfileProvider

**OAuth2SigningKey / OAuth2JwsSigner / OAuth2JwkSetProvider**:
非对称签名密钥记录（区分当前激活 `ACTIVE` 与宽限验签 `RETIRED_VERIFY_ONLY` 状态并承载 `kid` 与算法标识 `alg`）、`id_token` Compact JWS 签发 SPI 及公钥集发布 SPI，允许上层将签名动作委托至远端 KMS/RPC 以保持授权节点零私钥驻留。
_Avoid_: JwtKeyPair, RsaKeyManager, JwkRepository

**OAuth2ProtocolException / OAuth2ServerResultCode**:
严格遵循 RFC 6749 / 6750 协议契约的语义异常（触发专属高优先级协议处理器输出 HTTP `400`/`401`/`403` JSON、`WWW-Authenticate` 及 `Cache-Control: no-store`）与独占 `67001 ~ 67999` 号段的强类型结果码枚举（实现 `IResultCode`）。
_Avoid_: OAuthError, AuthServerException

**OAuth2 Domain Events**:
授权服务器内置六类轻量 Spring 领域事件家族（`OAuth2TokenIssuedEvent`、`OAuth2TokenRefreshedEvent`、`OAuth2TokenRevokedEvent`、`OAuth2TokenReuseDetectedEvent`、`OAuth2AuthorizationDeniedEvent`、`OAuth2LogoutEvent`），在令牌签发、刷新、吊销、重放告警、授权拒绝及登出阶段零明文凭据发布，支撑业务审计与风控联动。
_Avoid_: AuthAuditEvent, OAuthMessage, TokenNotify
