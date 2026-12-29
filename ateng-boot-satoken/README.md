# ateng-boot-satoken 安全鉴权与分布式会话治理套件

> 基于 Sa-Token `1.46.0` 构建的 Spring Boot 3 工业级安全基础设施与分布式会话治理 Starter，提供强类型 `LoginUser` / `LoginHelper`（含阶梯封禁、终端与可信设备治理、租户应急强退）、短效业务令牌 `TempTokenHelper` 与挑战令牌 `ChallengeTokenHelper`、HTTP Method 感知双轨白名单与 Spring 组合元注解增强、四维上下文与 `AsyncContext` 跨线程全链路穿透、多账号（`loginType`）物理与缓存隔离、`SpelUtil` 只读沙箱 `@CheckDataOwner` 水平越权防御、Fail-Closed 授信代理双轨防爆破、微服务 Same-Token 出站防泄密与双密钥轮换、安全防火墙与 Cookie 基线加固、`ReentrantLock` 虚拟线程安全、低基数 Micrometer 指标可观测性及集群 Redis Pub/Sub 即时广播同步。

---

## 0. 特性与公共 API 全景速查矩阵 (Feature & API Panorama Matrix)

| 特性分类 | 特性名称 | 核心门面 / 注解 / SPI | 关键配置项 (`ateng.boot.satoken.*`) | 关键 API 签名 / 核心行为 | 锚定验证源头 (`*Test` / `Sample`) |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **会话登录与基线** | 强类型登录、端隔离与安全基线 | `LoginHelper`<br>`TokenProperties`<br>`CookieProperties` | `enabled`<br>`token.token-name` / `token-prefix`<br>`token.timeout` / `active-timeout` / `dynamic-active-timeout` / `auto-renew`<br>`token.is-concurrent` / `is-share` / `max-login-count` / `token-style`<br>`token.replaced-range` / `replaced-login-exit-mode` / `overflow-logout-mode` / `logout-range`<br>`token.is-read-body`(默认 `false`) / `is-read-header` / `is-read-cookie` / `is-write-header` / `is-lasting-cookie` / `allow-login-id-colon` / `is-print` / `same-token-timeout`<br>`token.cookie.{domain,path,secure,http-only,same-site,extra-attrs}` | `login(LoginUser)` / `login(loginType, LoginUser)` / `login(LoginUser, deviceType)` / `login(loginType, LoginUser, deviceType)` / `login(LoginUser, SaLoginParameter)` / `login(loginType, LoginUser, SaLoginParameter)`（自动嗅探固化 `loginIp`、`SaLoginEvent` 期间可读完整 `LoginUser`、默认禁 Query 读参 `is-read-body=false`、Cookie 默认 `HttpOnly=true` 与 `SameSite=Lax`） | `LoginHelperTest` / `SaTokenHardeningLifecycleAndDataTest` / `AuthSessionController` / `SampleSaTokenTokenPropertiesIntegrationTest` |
| **会话注销** | 会话、参数化与设备注销 | `LoginHelper` | `token.logout-range` | `logout([loginType])` / `logout(loginId, SaLogoutParameter)` / `logoutByLoginType(loginType, loginId, SaLogoutParameter)` / `logoutByTokenValue([loginType,] tokenValue)` / `logoutByDevice([loginType,] deviceType)` / `logoutByLoginId(loginId[, deviceType])` / `logoutByLoginType(loginType, loginId[, deviceType])` | `LoginHelperTest` / `SaTokenHardeningLifecycleAndDataTest` / `AuthSessionController` |
| **状态与活跃续签** | 状态校验、活跃心跳与有效期续期 | `LoginHelper` | `token.timeout`<br>`token.active-timeout`<br>`token.dynamic-active-timeout`<br>`token.auto-renew` | `isLogin([loginType])` / `checkLogin([loginType])` / `isOnline([loginType,] loginId)` / `getTokenInfo([loginType])` / `getTokenValue([loginType])` / `getTokenValueByLoginId(loginId[, deviceType])` / `getTokenValueByLoginType(loginType, loginId[, deviceType])` / `getTokenTimeout([loginType])` / `getSessionTimeout([loginType])` / `getLoginDeviceType([loginType])` / `renewTimeout([loginType,] Duration)` / `renewTimeoutByToken([loginType,] tokenValue, Duration)` / `updateLastActiveToNow([loginType])` / `checkActiveTimeout([loginType])` / `isFreeze([loginType])` / `getTokenActiveTimeout([loginType])` / `getTokenLastActiveTime([loginType])` | `LoginHelperTest` / `SaTokenHardeningLifecycleAndDataTest` / `AuthSessionController` / `SampleSaTokenIntegrationTest` |
| **短效凭据** | 强类型临时业务令牌（含原子消费与泛型/索引） | `TempTokenHelper`<br>`LoginHelper` | - | `createTempToken(Object, Duration[, boolean isRecordIndex])` / `getTempTokenList(Object)` / `parseTempToken(String[, Class<T> \| TypeReference<T>])` / `consumeTempToken(String[, Class<T> \| TypeReference<T>])`（Redis Lua `GET+DEL` 或分段 `ReentrantLock` 原子阅后即焚，零 `@class` 纯 JSON） / `getTempTokenTimeout(String)` / `deleteTempToken(String)` | `TempTokenHelperTest` / `AuthSessionController` |
| **挑战令牌** | 带试错上限自毁与原子续期的挑战令牌 | `ChallengeTokenHelper`<br>`ChallengeTokenSnapshot<T>`<br>`ChallengeFailureResult`<br>`ChallengeFailureStatus` | `challenge-token.key-prefix`<br>`challenge-token.max-local-entries`<br>`ateng.boot.redis.enabled` | `create(payload, maxAttempts, ttl[, metadata])`（Core `RandomUtil.secureTokenBase64Url` 高熵凭据） / `consume([token, Class<T> \| TypeReference<T>])` / `consumeIfValid(token, Class<T> \| TypeReference<T>)` / `consumeSnapshotIfValid(token, Class<T> \| TypeReference<T>)` / `recordFailureAndConsumeIfExhausted(token)`（Redis Lua 单键原子递增与满次数自毁，非 Redis 单调时钟 + 64 分段 `ReentrantLock` 有界内存回退） / `extendTtl(token, Duration)`（原子延寿） / `inspect(token, Class<T> \| TypeReference<T>)` / `getMetadata(token)` / `getRemainingTimeout(token)` / `delete(token)` | `ChallengeTokenHelperTest` / `AuthSessionController` / `SampleSaTokenIntegrationTest` |
| **设备与终端治理** | 踢人下线、终端明细、可信设备与租户强退 | `LoginHelper` | `token.is-concurrent`<br>`token.is-share`<br>`token.max-login-count` | `kickout(loginId[, deviceType])` / `kickoutByLoginType(loginType, loginId[, deviceType])` / `kickoutByToken([loginType,] tokenValue)` / `kickoutDevice([loginType,] loginId, deviceType)` / `kickoutByDevice([loginType,] loginId, deviceType)` / `kickoutByDeviceId([loginType,] loginId, deviceId)` / `kickoutByTenant([loginType,] tenantId)` / `replaced(loginId[, deviceType])` / `replacedByLoginType(loginType, loginId[, deviceType])` / `replacedByTokenValue([loginType,] tokenValue)` / `getTerminalList([loginType,] loginId[, deviceType])` / `getTerminalInfo([loginType])` / `getTerminalInfoByToken([loginType,] tokenValue)` / `getLoginDeviceId([loginType])` / `isTrustDeviceId([loginType,] loginId, deviceId)` | `LoginHelperOnlineUserTest` / `SaTokenHardeningLifecycleAndDataTest` / `OnlineSessionController` / `SampleSaTokenIntegrationTest` |
| **账号封禁** | 多级阶梯封禁、永久封禁与 DB 回源 | `LoginHelper`<br>`@SaCheckDisable`<br>`UserRolePermissionLoader` | - | `disable(loginId, [service,] Duration)` / `disablePermanently([loginType,] loginId[, service])` / `disableLevel([loginType,] loginId, [service,] level, Duration)` / `disableByLoginType(...)` / `untieDisable([loginType,] loginId[, service])` / `isDisable(...)` / `isDisableLevel(...)` / `checkDisable(...)` / `checkDisableLevel(...)` / `getDisableTime(...)` / `getDisableLevel(...)`（均强校验时长正数防非法封禁）+ `UserRolePermissionLoader.isDisabled(...)` 桥接 1.46.0 封禁 DB 回源 | `LoginHelperTest` / `SaTokenHardeningLifecycleAndDataTest` / `OnlineSessionController` / `SampleSaTokenIntegrationTest` |
| **二级认证** | 敏感操作二次安全窗与剩余时长 | `LoginHelper`<br>`@SaCheckSafe` | - | `openSafe([service,] Duration)` / `openSafeByLoginType(...)` / `isSafe([service])` / `isSafeByLoginType(...)` / `checkSafe([service])` / `checkSafeByLoginType(...)` / `getSafeTime([loginType,] [service])` / `closeSafe([service])` / `closeSafeByLoginType(...)` | `LoginHelperTest` / `SaTokenHardeningLifecycleAndDataTest` / `AccessControlController` |
| **载荷与身份** | 强类型主体与租户剥离 | `LoginHelper`<br>`LoginUser`<br>`ParsedLoginId` | `primary-login-type` | `setLoginUser([loginType,] LoginUser)` / `getLoginUser([loginType])` / `getLoginUser([loginType,] Class<T>)` / `getSessionLoginUser(loginId, loginType)` / `resolveTargetLoginUser(loginIdOrUserId, loginType, tenantId)` / `getUserId([loginType])` / `getUserIdAsLong([loginType])` / `getRealUserIdAsLong([loginType])` / `getUserAccount([loginType])` / `getUserName([loginType])` / `getTenantId([loginType])` / `getDeptId([loginType])` / `buildCompositeLoginId(tenantId, userId)` / `parseCompositeLoginId(loginId[, loginType])`（全量基于 Session 精确消歧含 `_` 复合主键） | `LoginHelperTest` / `AuthSessionController` |
| **多账号体系** | 独立体系物理隔离 | `LoginHelper` | `primary-login-type` | `getStpLogic(String loginType)` / `registerStpLogic(String, StpLogic)` / `getPrimaryLoginType()` / `setPrimaryLoginType(String)` / `resetPrimaryLoginType()` / `getActiveLoginType([preferredType])`，独立 `satoken-{loginType}` 请求头 | `LoginHelperMultiAccountTest` / `MultiAccountController` |
| **RBAC 与元注解 AOP** | 唯一真源鉴权、组合元注解与切面定序 | `@SaCheckRole`<br>`@SaCheckPermission`<br>`LoginHelper`<br>`SaAroundAnnotationAdvisorHardeningPostProcessor` | `super-admin-roles`<br>`super-admin-permissions` | `getRoles([loginType])` / `getPermissions([loginType])` / `hasRole([loginType,] role)` / `hasPermission([loginType,] perm)` / `isSuperAdmin([loginType])`（统一以 `StpLogic`/`StpInterface` 为唯一真源杜绝撤权绕过，支持通配符与大小写不敏感超管）；`PriorityOrdered` BPP 固定 AOP 序（`@CheckSameToken (+120) < SaAroundAnnotation (+160) < @CheckDataOwner (+180)`）、支持 Spring 组合元注解（`@AliasFor`）并经 `AopUtils.getMostSpecificMethod` 修复 JDK 动态代理 | `LoginHelperTest` / `SaTokenHardeningSecurityTest` / `AccessControlController` / `SampleSaTokenIntegrationTest` |
| **数据权限桥接** | 超管上下文弱依赖同步与清理 | `DataPermissionBridge`<br>`MyBatisPlusDataPermissionBridge` | - | `setSuperAdmin(boolean)` / `clear()`，类路径存在 `DataPermissionContextHolder` 时自动在 `preHandle` 重置并注入超管状态，`afterCompletion` 与异常分支确定性清理；零强依赖持久层 | `AtengSaTokenInterceptorTest` / `SaTokenPropertiesTest` / `TenantAndRouteGovernanceController` |
| **越权防御** | 只读 SpEL 沙箱多账号水平越权防御 | `@CheckDataOwner`<br>`DataOwnerProvider<T>`<br>`LoginHelper` | `data-owner.enabled` | `@CheckDataOwner(expr, type, provider, allowAdmin, message)`（`@Order(+180)`，迁移至 Core `SpelUtil.evaluateMethod` 只读沙箱 + 有界 LRU 杜绝 SpEL 注入与 OOM；未指定 `type` 时按 `SaTokenRouteContextHolder` -> `getActiveLoginType()` 对齐）/ `DataOwnerProvider.getOwnerId(id, loginType)` / `checkSelf*` / `isSelf*` / `isBelongsToTenant*` / `checkBelongsToTenant*` | `SaCheckDataOwnerAspectTest` / `SaTokenHardeningSecurityTest` / `AccessControlController` / `MultiAccountController` / `TenantAndRouteGovernanceController` |
| **公开与白名单** | HTTP Method 感知双轨免鉴权与统一路径防卫 | `@Anonymous`<br>`@SaIgnore`<br>`AnonymousRule`<br>`SaTokenPathNormalizer`<br>`SaTokenWhitelistProvider`<br>`AnonymousUrlProcessor` | `white-list`<br>`interceptor.excludes` | 类/方法 `@Anonymous(boolean value = true)` 与原生 `@SaIgnore` 在拦截器与 AOP 双向打通（支持 `@Anonymous(false)` 反向收敛，显式方法 `@SaCheck*` 优先于类级 `@Anonymous`）；保留 HTTP Method 约束形成 `AnonymousRule`（同路径 `GET @Anonymous` 绝不放行 `DELETE`）；嵌套花括号深度状态机转译复杂正则路径；`SaTokenPathNormalizer` 精确剥离 `contextPath` 并拦截 `..`/`;`/`\`/`//`/`%2e`/`%2f`/`%5c`/`%00` 遍历变体 | `AnonymousUrlProcessorTest` / `SaTokenHardeningSecurityTest` / `AuthSessionController` / `PublicPortalController` / `SampleSaTokenIntegrationTest` |
| **动态/静态路径权限** | 动态 SPI 与 YAML 路径规则管道 | `DynamicPathPermissionProvider`<br>`PathPermissionRule` | `interceptor.enabled`<br>`interceptor.check-login`<br>`interceptor.path-permissions`<br>`interceptor.shared-login-type-paths` | `PathPermissionRule.of(...)`（支持 `httpMethod`、`loginType`、`SaMode.AND / SaMode.OR`），优先匹配动态 SPI，未命中回退 YAML `path-permissions`；`shared-login-type-paths` 支持共享路径活跃体系探测放行 | `PathPermissionRuleTest` / `SaTokenPathPermissionsAndSharedRouteTest` / `PublicPortalController` / `TenantAndRouteGovernanceController` |
| **路由拦截与注解路由** | 双轨守卫、注解自动路由与租户头治理 | `AtengSaTokenInterceptor`<br>`SaTokenWebMvcConfigurer`<br>`SaTokenRouteContextHolder`<br>`SaTokenAnnotationAutoRouteRegistrar`<br>`TenantHeaderSwitchValidator` | `interceptor.auto-route-annotation-type`<br>`interceptor.login-type-routes`<br>`interceptor.includes`<br>`interceptor.excludes`<br>`tenant.header-name`<br>`tenant.allow-anonymous-header`<br>`tenant.allow-anonymous-header-paths`<br>`tenant.allow-super-admin-switch`<br>`tenant.platform-tenant-ids` | `preHandle` 入口先清历史脏上下文并写入 `SaTokenRouteContextHolder`；替换 5 大 Sa-Token 注解处理器（天然覆盖 `@SaCheckOr`）并经 `AnnotatedElementUtils` 支持组合元注解与 `LoginHelper.getStpLogic` 懒加载路由；`isAllowAnonymousHeaderPath(String)` 支持路径级匿名租户头 AntPath 增量放行与遍历防卫；普通已登录与跨端 Token 严格忽略 `X-Tenant-Id`，全链路上下文在 `afterCompletion` 与异常路径统一清理 | `AtengSaTokenInterceptorTest` / `SaTokenAnnotationAutoRouteTest` / `SaTokenTenantHeaderTest` / `TenantAndRouteGovernanceController` / `SampleSaTokenRouteAndTenantGovernanceIntegrationTest` / `SampleSaTokenAnonymousTenantPathIntegrationTest` |
| **两级缓存** | Single-Flight 防击穿与多租户隔离权限缓存 | `CachedStpInterface`<br>`PermissionCacheService` | `permission-cache.enabled`<br>`permission-cache.timeout`<br>`permission-cache.empty-ttl`<br>`permission-cache.tenant-scoped` | 优先复用 `TwoLevelCacheManager`（自动消除双重广播与双重 Jitter），回退 `RedisPermissionCacheAdapter`（L1 按 L2 `PTTL` 裁剪 + Cluster 全主节点 `SCAN`/`UNLINK`）或 Core `ConcurrentLruCache` 有界内存回退；按 Key Single-Flight 合并并发回源；`empty-ttl <= 0` 不写永久 `__EMPTY__` 键；DB 回源期压栈 `TenantContextHolder.runWithTenant(ownerTenantId, ...)` 锁租户；对称支持 `(loginType, tenantId, id)` 全套刷新/淘汰重载 | `CachedStpInterfaceTest` / `SaTokenHardeningLifecycleAndDataTest` / `TenantScopedRolePermissionCacheTest` / `PermissionCacheServiceTest` / `PermissionCacheController` / `SampleSaTokenTenantIsolationIntegrationTest` |
| **权限 SPI** | 角色权限与封禁状态业务加载扩展 | `UserRolePermissionLoader`<br>`DefaultUserRolePermissionLoader` | - | `loadRolesByUserId(userId[, loginType[, tenantId]])` / `loadPermissionsByRole(roleCode[, loginType[, tenantId]])` / `loadDirectPermissionsByUserId(userId[, loginType[, tenantId]])` / `isDisabled(userId, service, loginType, tenantId)`（默认实现兼容复合 `{tenantId}_{userId}` 会话回退） | `CachedStpInterfaceTest` / `DefaultUserRolePermissionLoaderTest` / `SaTokenHardeningLifecycleAndDataTest` / `PermissionCacheController` |
| **集群同步** | 前置租户捕获、频道前缀与受管守护线程池 | `SaTokenClusterBroadcaster`<br>`SaTokenClusterSyncListener`<br>`SaTokenClusterMessage` | `cluster-sync.enabled`<br>`cluster-sync.channel`<br>`cluster-sync.apply-key-prefix` | `broadcast(eventType, [loginType, [tenantId,]] targetKey[, extra])` / `resolveEffectiveChannel(...)`（支持叠加 `ateng.boot.redis.key-prefix`） / `getInstanceId()` / `processRemoteMessage(msg)`；通过 `SaBefore*Event` 预捕获会话 `tenantId` 并在发起节点本机同步清理 + 异地精准驱逐；独占受管守护线程池 `ateng-satoken-pubsub-*` 彻底消除多 `TaskExecutor` 歧义与线程泄漏 | `SaTokenClusterSyncTest` / `SaTokenHardeningLifecycleAndDataTest` / `TenantScopedRolePermissionCacheTest` / `InternalClusterController` |
| **防暴力破解** | Fail-Closed 授信代理 + 原子 Lua + 对称解锁 | `LoginFailureLockService` | `login-defense.enabled`<br>`login-defense.max-retry-count`<br>`login-defense.lock-time`<br>`login-defense.window-time`<br>`login-defense.ip-max-retry-count`<br>`login-defense.ip-lock-time`<br>`login-defense.ip-window-time`<br>`login-defense.ip-white-list`<br>`login-defense.trusted-proxies` | `checkLocked` / `isLocked` / `recordFailure` / `clearFailure` / `clearAllFailure` / `unlockAccount` / `unlockIp` / `unlockAll` / `getFailureCount` / `getRemainRetryCount` / `getDisableTime` / `getLockTime` / `buildScopedAccountKey` + IP 限流与嗅探家族；弱桥接 Web `IpUtil` 授信代理防 XFF 伪造，复用 Core `CidrMatcher` + Core `ConcurrentLruCache`（单调时钟防满表 Fail-Open DoS），Redis 侧单 RTT 原子 Lua 计数与窗口锁定 | `LoginFailureLockServiceTest` / `LoginFailureLockServiceScopedTest` / `SaTokenHardeningLifecycleAndDataTest` / `LoginDefenseController` |
| **在线会话** | 增量游标、去 N+1、终端指纹关联、确定性倒序置顶与防越权 | `LoginHelper`<br>`OnlineUser`<br>`OnlineUserQuery` | `online-session.max-scan-limit`<br>`online-session.default-sort-by-login-time-desc` | `getOnlineUserCount([loginType])` / `searchOnlineUsers(...)` / `searchOnlineUserPage(...)` / `getOnlineUserByToken([loginType,] token)` / `getTokenTenantId([loginType,] token)` / `isTokenBelongsToTenant([loginType,] token, tenantId)` / `kickoutByTokenForTenant` / `logoutByTokenValueForTenant`（基于 `NotLoginException.ABNORMAL_LIST` 过滤、单次会话复用消除 N+1 RTT、`OnlineUser#deviceId` 回显终端唯一指纹且 `OnlineUserQuery#deviceId` 区分大小写精确过滤、支持 CIDR IP 匹配、倒序置顶与 `max-scan-limit` 默认 `2000`） | `LoginHelperOnlineUserTest` / `SaTokenPropertiesTest` / `OnlineSessionController` / `SampleSaTokenTenantIsolationIntegrationTest` |
| **身份模拟与异步穿透** | 双维模拟显式栈同步与 `AsyncContext` 穿透 | `LoginHelper`<br>`SaTokenCurrentUserProvider`<br>`SaTokenCurrentTenantProvider`<br>`SaTokenAsyncContextSnapshotProvider` | - | `switchTo([loginType,] String / Long targetUserId)` / `endSwitch([loginType])` / `runAs(String / Long targetUserId, Supplier<T> / Runnable)`（同步刷新 `UserContextHolder` 显式栈消除 Web 拦截器遮蔽） / `isRunAs([loginType])` / `getRealUserId([loginType])` / `getOriginalUserId([loginType])`；`SaTokenAsyncContextSnapshotProvider` 跨线程透传 `SaTokenRouteContextHolder` 与 `RUN_AS_CONTEXT`；Provider 优先感知路由上下文 | `LoginHelperTest` / `SaTokenHardeningLifecycleAndDataTest` / `ImpersonateAuditController` |
| **内部零信任** | Same-Token 防外网泄密、双密钥轮换与全局门禁 | `@CheckSameToken`<br>`SameTokenGlobalFilter`<br>`SameTokenCheckSupport`<br>`SameTokenClientHttpRequestInterceptor`<br>`SameTokenClientInjectMode` | `same-token.enabled`<br>`same-token.header-name`<br>`same-token.token-value`<br>`same-token.previous-token-value`<br>`same-token.auto-inject-client`<br>`same-token.client-inject-mode`<br>`same-token.client-allowed-hosts`<br>`same-token.global-check`<br>`same-token.excludes` | `@CheckSameToken`（`@Order(+120)`）；`SameTokenGlobalFilter`（`ORDER=+25`，位于 Cors/Actuator 之后、`ContentCachingFilter` 之前）；`SameTokenCheckSupport` 支持 `previous-token-value` 双密钥平滑轮换、Core `CryptoUtil.constantTimeEquals` 恒定时间比对与 `ReentrantLock` 并发安全刷新；出站拦截器默认 `ALLOWLIST_OR_LOCAL` 仅放行白名单/环回/私网 IP/无点号内网服务名，严禁向公网第三方与 `169.254.169.254` 云元数据泄密 | `SaCheckSameTokenAspectTest` / `SameTokenGlobalFilterTest` / `SameTokenClientHttpRequestInterceptorTest` / `SaTokenHardeningSecurityTest` / `InternalClusterController` / `SampleSaTokenGlobalSameTokenIntegrationTest` |
| **安全事件与生命周期** | 12 类 Spring 事件、异常隔离与对称注销守护 | `SaTokenEventPublisher`<br>`SaTokenStaticFacadesLifecycle` | - | 精准 `@ConditionalOnMissingBean(SaTokenEventPublisher.class)` 与业务自定义 `SaTokenListener` 零冲突共存；桥接 12 类事件（`SaLoginEvent` / `SaLogoutEvent` / `SaKickoutEvent` / `SaReplacedEvent` / `SaDisableEvent` / `SaUntieDisableEvent` / `SaOpenSafeEvent` / `SaCloseSafeEvent` / `SaRenewTimeoutEvent` / `SaBeforeLogoutEvent` / `SaBeforeKickoutEvent` / `SaBeforeReplacedEvent`）+ 监听器异常隔离 + Token 掩码日志；`SaTokenStaticFacadesLifecycle` 在容器销毁与多上下文切换时精确摘除/去重静态监听器并复位全部进程级静态注册表 | `SaTokenEventPublisherTest` / `SaTokenHardeningLifecycleAndDataTest` / `ImpersonateAuditController` |
| **分布式 DAO** | Cluster 分片安全纯 JSON 会话持久层 | `SaTokenRedisDao` | `ateng.boot.redis.enabled` | `get` / `set` / `update`（缺失键零额外 RTT + Redis `<6.0` `PTTL`+`PSETEX` 毫秒自动降级） / `delete` / `getTimeout` / `updateTimeout` / `searchData`（`escapeRedisGlob` 转义 + Redis Cluster 全主节点 `SCAN` + `maxScanKeys=50_000` 防 OOM 上限，纯 JSON 零 `@class`） | `SaTokenRedisDaoTest` / `SaTokenHardeningLifecycleAndDataTest` / `SampleSaTokenIntegrationTest` |
| **OpenAPI 协同** | Knife4j 自动锁头（含 Bearer）与治理内省 | `SaTokenOpenApiCustomizer`<br>`OperationGovernanceCustomizer`（`ateng-boot-openapi`） | `openapi.enabled`<br>`openapi.token-name` | 独立模式下识别 `Authorization + Bearer` 生成标准 HTTP Bearer Scheme，其余生成 Header APIKey；与 `ateng-boot-openapi` 共存时自动退让，`ateng-boot-openapi` 侧同步识别 `@Anonymous`/`@Anonymous(false)`/`@CheckDataOwner`/`@CheckSameToken` 与 `@SaCheckSafe`/`@SaCheckDisable`/`@SaCheckOr` | `SaTokenOpenApiCustomizerTest` / `SaTokenHardeningLifecycleAndDataTest` / `OperationGovernanceCustomizerTest` |
| **异常、防火墙与校验** | 1.46.0 全量细分异常、脱敏、防火墙加固与启动校验 | `SaTokenExceptionHandler`<br>`SaTokenExcludedExceptionResolver`<br>`SaTokenExceptionExclusionMatcher`<br>`SaFirewallStrategy`<br>`SaTokenProperties` (`Validator`) | `exception-handler.exclude-paths`<br>`exception-handler.mask-auth-detail`<br>`exception-handler.use-http-status`<br>`firewall.{enabled,allow-trace-and-connect,include-detail,allowed-hosts,white-paths,black-paths,banned-percentage}` | 覆盖 `NotLoginException`（含 `TOKEN_FREEZE` 细分）/ `DisableServiceException`（精确剩余秒数与永久封禁）/ `NotHttpBasicAuthException` & `NotHttpDigestAuthException`（输出 `WWW-Authenticate`）/ `TotpAuthException` / `ApiDisabledException` / `FirewallCheckException` / `SaSignException`；日志零明文凭据；支持 `mask-auth-detail` 与 `use-http-status`（默认继承 Web）并对齐 `TraceFilter` 与 `ERROR_RESPONSE_ATTRIBUTE`；防火墙默认禁 `TRACE`/`CONNECT` 与响应脱敏；`SaTokenProperties` 实现 Spring `Validator` 启动期 Fail-Fast | `SaTokenExceptionHandlerTest` / `SaTokenHardeningLifecycleAndDataTest` / `SaTokenPropertiesTest` / `SampleSaTokenIntegrationTest` |
| **可观测性指标** | 零强依赖低基数 Micrometer 安全指标 | `SaTokenMetricsRecorder`<br>`SaTokenMetrics`<br>`SaTokenMetricsConfiguration` | `metrics.enabled`（默认 `true`） | 上报 6 类低基数 Counter（`ateng.satoken.auth.events.total` / `auth.rejections.total` / `permission.cache.total` / `login.defense.total` / `cluster.sync.total` / `challenge.token.total`），严格限定低基数标签，严禁 `userId`/`token`/`tenantId`/`ip` 防止基数爆炸 | `SaTokenHardeningLifecycleAndDataTest` |

---

## 1. 模块定位与极速起步 (Happy Path & Out-of-the-Box)

`ateng-boot-satoken` 基于 Sa-Token `1.46.0` 与 Spring Boot `3.3.13` 深度自适应构建，定位为轻量、零臃肿的分布式鉴权与会话治理底座：
- **显式强类型响应契约**：全域鉴权拦截与异常处理统一由 `SaTokenExceptionHandler` 返回 `Result<T>`，杜绝 `@ResponseBodyAdvice` 隐式包装与堆栈泄漏（参见 [ADR-0002](../docs/adr/0002-explicit-result-contract-no-response-body-advice.md)）；
- **全场景平滑降级**：检测到可用 Redis 时无缝接入纯净 JSON 分布式会话与集群同步；无 Redis 或关闭 `ateng.boot.redis.enabled: false` 时 100% 自动回退至内存/LRU 自洽运行；
- **全链路上下文透传**：自动注册 `CurrentUserProvider` 与 `CurrentTenantProvider`，实现从认证请求到 MyBatis-Plus 数据权限与自动审计的透明贯通。

### 1.1 Maven 依赖引入

#### 模式一：依托 BOM 统管引入（推荐，免写版本号）

在工程父 POM 或 `<dependencyManagement>` 已导入 `ateng-boot-bom`（参见 [ADR-0003](../docs/adr/0003-dependency-management-via-bom-import.md)）时，直接声明 Starter 坐标即可：

```xml
<dependency>
    <groupId>io.github.atengk</groupId>
    <artifactId>ateng-boot-satoken</artifactId>
</dependency>
```

#### 模式二：独立直接引入（显式指定版本号）

若工程未导入 `ateng-boot-bom`，需显式指定当前基线版本号 `<version>1.2.2</version>`：

```xml
<dependency>
    <groupId>io.github.atengk</groupId>
    <artifactId>ateng-boot-satoken</artifactId>
    <version>1.2.2</version>
</dependency>
```

> 按需可选增强组件：`ateng-boot-web`（驱动 `@Anonymous` 扫描、`IpUtil` 授信代理与安全日志协同）、`ateng-boot-redis` / `spring-boot-starter-data-redis`（驱动 `SaTokenRedisDao`、`TwoLevelCacheManager` 64-条带权限缓存与 Redis Pub/Sub 集群同步）、`ateng-boot-mybatis-plus`（驱动审计字段与多租户透明填充）、`springdoc-openapi-starter-webmvc-ui`（驱动 Knife4j 自动鉴权弹窗）、`micrometer-core`（驱动 `ateng.satoken.*` 低基数安全指标自动采集）。

### 1.2 最小可用配置 (`application.yml`)

```yaml
ateng:
  boot:
    satoken:
      enabled: true               # 是否开启 ateng-boot-satoken 自动装配 (默认: true)
      token:
        timeout: 24h              # Token 绝对有效期，强类型 Duration (默认: 24h)
        active-timeout: 30m       # 空闲活跃超时，强类型 Duration (默认: 30m)
```

### 1.3 极速起步实战代码（源自 `AuthSessionController.java`）

```java
@Validated
@RestController
@RequestMapping("/sample/satoken/auth")
@RequiredArgsConstructor
public class AuthSessionController {

    @PostMapping("/login")
    @Anonymous
    public Result<String> login(@RequestBody LoginRequestDTO request) {
        String userId = (request != null && request.getUserId() != null && !request.getUserId().isBlank())
                ? request.getUserId()
                : (request != null && request.getUsername() != null ? "user-" + request.getUsername() : "user-1001");
        String username = (request != null && request.getUsername() != null && !request.getUsername().isBlank())
                ? request.getUsername()
                : userId;

        LoginUser loginUser = LoginUser.builder()
                .userId(userId)
                .userAccount(username)
                .userName(username)
                .tenantId(request != null ? request.getTenantId() : null)
                .roles(request != null ? request.getRoles() : null)
                .permissions(request != null ? request.getPermissions() : null)
                .build();

        if (request != null && request.getDevice() != null && !request.getDevice().isBlank()) {
            LoginHelper.login(loginUser, request.getDevice());
        } else {
            LoginHelper.login(loginUser);
        }
        return Result.success(LoginHelper.getTokenValue());
    }

    @GetMapping("/me")
    public Result<LoginUser> getLoginUser() {
        LoginHelper.checkLogin();
        return Result.success(LoginHelper.getLoginUser());
    }
}
```

### 1.4 预期响应输出

```json
// POST /sample/satoken/auth/login 成功响应
{
  "code": 200,
  "msg": "操作成功",
  "data": "5a9f2d8e-7c41-4c72-9b1f-3d841a8c0e11",
  "success": true
}

// GET /sample/satoken/auth/me（携带请求头 satoken: <TOKEN>）
{
  "code": 200,
  "msg": "操作成功",
  "data": {
    "userId": "10086",
    "userAccount": "admin",
    "userName": "admin",
    "userType": "default",
    "tenantId": "tenant_sz",
    "roles": ["audit_manager"],
    "permissions": ["order:query"]
  },
  "success": true
}
```

---

## 2. 核心架构与设计不变量 (Core Architecture & Invariants)

```text
┌──────────────────────────────────────────────────────────────────────────────────┐
│                        HTTP 请求 / Spring RestClient 出站链路                      │
└────────────────────────────────────────┬─────────────────────────────────────────┘
                                         │
        ┌────────────────────────────────┴────────────────────────────────┐
        ▼                                                                 ▼
┌─────────────────────────────────┐                     ┌──────────────────────────────────┐
│     AtengSaTokenInterceptor     │                     │   AOP 切面体系 (Controller/Service)│
│ • 白名单 O(1)/AntPath 快速放行   │                     │ • @SaCheckRole / @SaCheckPermission│
│ • check-login 多账号路由/主账号兜底│                     │ • @CheckDataOwner (多账号 IDOR 防御)│
│ • DynamicPathPermission SPI 鉴权 │                     │ • @CheckSameToken (零信任常数时间验签)│
│ • 四维上下文对称注入与 finally 清理│                     │                                    │
└────────────────┬────────────────┘                     └────────────────┬─────────────────┘
                 │                                                       │
                 └───────────────────────┬───────────────────────────────┘
                                         ▼
┌──────────────────────────────────────────────────────────────────────────────────┐
│                    ateng-boot-satoken 核心门面与治理引擎 (ReentrantLock)          │
├────────────────────────────────┬─────────────────────────────────────────────────┤
│ • LoginHelper (多账号/续签/强退) │ • CachedStpInterface / PermissionCacheService    │
│ • TempTokenHelper (短效业务令牌) │   (TwoLevelCacheManager / 5s LRU / 有界内存)    │
│ • LoginFailureLockService      │ • SaTokenClusterBroadcaster (Redis Pub/Sub)     │
│ • OnlineUser (SCAN 游标采集 IP)  │ • SaTokenEventPublisher (8 类 Spring 安全事件)   │
└────────────────┬───────────────┴───────────────────────────────┬─────────────────┘
                 │                                               │
                 ▼                                               ▼
┌─────────────────────────────────┐             ┌──────────────────────────────────┐
│     Core / 持久层生态透传        │             │       自适应存储驱动与平滑降级      │
├─────────────────────────────────┤             ├──────────────────────────────────┤
│ CurrentUserProvider (支持 RunAs) │             │ 有 Redis: SaTokenRedisDao (纯JSON)│
│ CurrentTenantProvider -> MP 隔离│             │ 无 Redis: SaTokenDaoDefault (内存) │
└─────────────────────────────────┘             └──────────────────────────────────┘
```

### 核心设计六道不变量 (The 6 Invariants)

1. **显式响应契约 (Explicit Result Contract)**：全量安全异常与防火墙拦截统一转译为 HTTP 200 + `Result<Void>`（401 / 403 / 400），绝不穿透栈痕信息（[ADR-0002](../docs/adr/0002-explicit-result-contract-no-response-body-advice.md)）；
2. **严格无状态与虚拟线程防 Pinning (Statelessness & ReentrantLock)**：所有公共单例保持无状态；涉及懒加载与并发控制的临界区统一使用 `ReentrantLock` 替代 `synchronized`，杜绝 JDK 21+ 虚拟线程 Carrier Pinning（[ADR-0029](../docs/adr/0029-virtual-threads-and-adaptive-async-runtime.md)）；
3. **内存真明文不变量 (In-Memory Plaintext Invariant)**：会话载荷 `LoginUser` 在内存中保持 100% 原始明文，展示脱敏收敛于 Jackson 与导出层（[ADR-0012](../docs/adr/0012-lifecycle-separated-data-security.md)）；
4. **四维上下文对称生命周期 (Symmetric Context Lifecycle)**：`AtengSaTokenInterceptor.preHandle` 对称写入 `UserContextHolder` 与 `TenantContextHolder`，`afterCompletion` 在 `finally` 块中强制执行双清空；
5. **纯内存确定性平滑降级 (Zero-Mock Invariant)**：无 Redis 或 `ateng.boot.redis.enabled: false` 时，会话持久层、两级权限缓存、集群广播与防爆破计数 100% 自动降级为有界本地实现；
6. **防御性自动装配四铁律 (Defensive Autoconfiguration)**：全量装配注册于标准 Spring Boot 3 `AutoConfiguration.imports` 文件，标配条件守卫与 `@ConditionalOnMissingBean`，多账号体系共享统一 `ReentrantLock` 懒加载注册机制。

---

## 3. 会话认证、有效期续签与短效临时凭据

### 场景痛点
1. **原生标量会话类型脆弱**：原生 `StpUtil.login(id)` 仅保存标量标识，读取姓名、租户、部门、角色集往往需手工拆串或强制转换 `Map`；
2. **固定会话无法动态续期与按端下线**：长流程操作或活跃用户需要精确延长指定 Token/会话有效期，多端在线需支持仅注销当前设备；
3. **短效业务凭据污染主会话或携带 `@class`**：文件私有下载短链、扫码确认、邮件激活等一次性/短效场景，直接复用主认证 Token 存在越权风险，而传统序列化易残留脆弱的 `@class` 类型标签。

### 3.1 专属 YAML 配置片段

```yaml
ateng:
  boot:
    satoken:
      enabled: true
      token:
        timeout: 24h              # Token 绝对有效期，强类型 Duration (默认: 24h)
        active-timeout: 30m       # 空闲活跃超时，强类型 Duration (默认: 30m；<=0 表示关闭)
        is-concurrent: true       # 允许同一账号并发多端登录 (默认: true)
        is-share: true            # 同端多次登录是否共用同一 Token (默认: true)
        max-login-count: 12       # is-concurrent=true 且 is-share=false 时的最大并发展开数 (默认: 12)
        token-style: uuid         # Token 生成算法风格: uuid/simple-uuid/random-32/random-64/tik (默认: uuid)
        is-read-body: false       # 安全默认加固：关闭 URL Query/表单读 Token，防止凭据泄露进 Access Log (默认: false)
        cookie:
          http-only: true         # 禁止前端 JS 读取 Cookie，防御 XSS 窃取凭据 (默认: true)
          same-site: Lax          # 跨站 Cookie 防护级别: Strict/Lax/None (默认: Lax)
          secure: false           # 生产 HTTPS 建议设为 true (默认: false)
      challenge-token:
        key-prefix: "ateng:satoken:challenge:" # 挑战令牌 Redis 键前缀
        max-local-entries: 10000               # 无 Redis 降级时本地最大容量上限
```

> 说明：`AtengSaTokenAutoConfiguration` 通过 `AopSafeSaTokenConfigBeanPostProcessor` + `SmartInitializingSingleton` 在官方 `SaBeanRegister` 绑定 `sa-token.*` 之后、`SaBeanInject` 注入 `SaManager` 之前完成全量双向桥接（覆盖 `TokenProperties` 与 `CookieProperties` 全部核心项），字段级优先级遵循 **显式 `ateng.boot.satoken.token.*` > 显式 `sa-token.*`（保留并回写 `TokenProperties`） > `TokenProperties` 生产安全基线**，并将 `active-timeout <= 0` 统一规范化为 Sa-Token 原生关闭值 `-1`；同时登录时自动嗅探客户端 IP 写入 `terminalExtra("loginIp")`，并在 `SaLoginEvent` 发布窗口内挂载瞬态主体保证监听器可实时读取 `LoginHelper.getLoginUser()`。

### 3.2 1:1 实战代码（源自 `AuthSessionController.java`）

```java
@Slf4j
@Validated
@RestController
@RequestMapping("/sample/satoken/auth")
@RequiredArgsConstructor
public class AuthSessionController {

    /**
     * 主动续期当前登录会话 Token 剩余有效时间（支持主体系与多账号 loginType）
     */
    @PostMapping("/renew-timeout")
    public Result<Long> renewTimeout(
            @RequestParam(value = "timeoutSeconds", defaultValue = "1800")
            @Positive(message = "续期时间必须大于 0 秒") long timeoutSeconds,
            @RequestParam(value = "loginType", required = false) String loginType) {
        Duration timeout = Duration.ofSeconds(timeoutSeconds);
        if (loginType != null && !loginType.isBlank()) {
            LoginHelper.checkLogin(loginType);
            LoginHelper.renewTimeout(loginType, timeout);
            return Result.success(LoginHelper.getTokenTimeout(loginType));
        }
        LoginHelper.checkLogin();
        LoginHelper.renewTimeout(timeout);
        return Result.success(LoginHelper.getTokenTimeout());
    }

    /**
     * 查询当前登录会话与底层 Sa-Token 生效超时策略快照（验证 TokenProperties 桥接生效）
     */
    @GetMapping("/token-policy")
    public Result<TokenPolicySnapshotVO> getTokenPolicy(
            @RequestParam(value = "loginType", required = false) String loginType) {
        String resolvedLoginType = (loginType != null && !loginType.isBlank()) ? loginType.trim() : StpUtil.TYPE;
        LoginHelper.checkLogin(resolvedLoginType);
        StpLogic logic = LoginHelper.getStpLogic(resolvedLoginType);
        SaTokenConfig config = logic.getConfigOrGlobal();
        return Result.success(TokenPolicySnapshotVO.builder()
                .loginType(resolvedLoginType)
                .tokenTimeout(logic.getTokenTimeout())
                .tokenActiveTimeout(logic.getTokenActiveTimeout())
                .globalTimeout(config.getTimeout())
                .globalActiveTimeout(config.getActiveTimeout())
                .isConcurrent(config.getIsConcurrent())
                .isShare(config.getIsShare())
                .maxLoginCount(config.getMaxLoginCount())
                .tokenStyle(config.getTokenStyle())
                .build());
    }

    /**
     * 签发强类型短效临时业务令牌（零 @class 纯净 JSON 存储）
     */
    @PostMapping("/temp-token/issue")
    public Result<TempTokenVO> issueTempToken(@Valid @RequestBody TempTokenIssueDTO request) {
        LoginHelper.checkLogin();
        long ttlSeconds = (request.getTimeoutSeconds() != null && request.getTimeoutSeconds() > 0)
                ? request.getTimeoutSeconds() : 300L;
        TempTokenTicketVO payload = TempTokenTicketVO.builder()
                .bizScene(request.getBizScene().trim())
                .resourceId(request.getResourceId().trim())
                .resourceName(request.getResourceName())
                .requesterId(LoginHelper.getUserId())
                .build();
        String tempToken = TempTokenHelper.createTempToken(payload, Duration.ofSeconds(ttlSeconds));
        long remainTtl = TempTokenHelper.getTempTokenTimeout(tempToken);
        return Result.success(TempTokenVO.builder()
                .token(tempToken)
                .ttlSeconds(remainTtl)
                .payload(payload)
                .build());
    }

    /**
     * 匿名核验临时业务令牌并还原强类型业务载荷
     */
    @GetMapping("/temp-token/verify")
    @Anonymous
    public Result<TempTokenVO> verifyTempToken(
            @NotBlank(message = "临时令牌不能为空") @RequestParam("token") String token) {
        TempTokenTicketVO payload = TempTokenHelper.parseTempToken(token, TempTokenTicketVO.class);
        if (payload == null) {
            return Result.fail(CommonResultCode.UNAUTHORIZED.getCode(), "临时业务令牌无效或已过期");
        }
        long remainTtl = TempTokenHelper.getTempTokenTimeout(token);
        return Result.success(TempTokenVO.builder()
                .token(token.trim())
                .ttlSeconds(remainTtl)
                .payload(payload)
                .build());
    }

    /**
     * 主动销毁临时业务令牌（实现阅后即焚一次性消费闭环）
     */
    @DeleteMapping("/temp-token/revoke")
    public Result<Void> revokeTempToken(
            @NotBlank(message = "临时令牌不能为空") @RequestParam("token") String token) {
        LoginHelper.checkLogin();
        TempTokenHelper.deleteTempToken(token);
        return Result.success();
    }

    /**
     * 单次原子消费临时业务令牌（读取与销毁合并为原子步骤，并发场景仅首次成功）
     */
    @PostMapping("/temp-token/consume")
    @Anonymous
    public Result<TempTokenVO> consumeTempToken(
            @NotBlank(message = "临时令牌不能为空") @RequestParam("token") String token) {
        TempTokenTicketVO payload = TempTokenHelper.consumeTempToken(token, TempTokenTicketVO.class);
        if (payload == null) {
            return Result.fail(CommonResultCode.UNAUTHORIZED.getCode(), "临时业务令牌无效、已过期或已被消费");
        }
        return Result.success(TempTokenVO.builder()
                .token(token.trim())
                .ttlSeconds(0L)
                .payload(payload)
                .build());
    }

    /**
     * 签发并核验带最大试错上限的通用挑战令牌（支撑二次校验、一次性握手或换票）
     */
    @PostMapping("/challenge-token/issue")
    public Result<ChallengeTokenIssueVO> issueChallengeToken(@Valid @RequestBody ChallengeTokenIssueDTO request) {
        LoginHelper.checkLogin();
        ChallengeTicketPayloadVO payload = ChallengeTicketPayloadVO.builder()
                .bizScene(request.getBizScene().trim())
                .targetId(request.getTargetId().trim())
                .expectedCode(request.getExpectedCode().trim())
                .requesterId(LoginHelper.getUserId())
                .build();
        String token = challengeTokenHelper.create(
                payload, 3, Duration.ofSeconds(300L), request.getMetadata());
        return Result.success(ChallengeTokenIssueVO.builder()
                .token(token)
                .maxAttempts(3)
                .ttlSeconds(challengeTokenHelper.getRemainingTimeout(token))
                .metadata(challengeTokenHelper.getMetadata(token))
                .build());
    }

    @PostMapping("/challenge-token/verify")
    @Anonymous
    public Result<ChallengeTokenVerifyVO> verifyChallengeToken(@Valid @RequestBody ChallengeTokenVerifyDTO request) {
        String token = request.getToken().trim();
        ChallengeTokenSnapshot<ChallengeTicketPayloadVO> current =
                challengeTokenHelper.inspect(token, ChallengeTicketPayloadVO.class);
        if (current == null || current.payload() == null) {
            return Result.fail(CommonResultCode.UNAUTHORIZED.getCode(), "挑战令牌无效、已过期或已销毁");
        }
        if (!CryptoUtil.constantTimeEquals(current.payload().getExpectedCode(), request.getSubmittedCode().trim())) {
            ChallengeFailureResult failure = challengeTokenHelper.recordFailureAndConsumeIfExhausted(token);
            return Result.success(ChallengeTokenVerifyVO.builder()
                    .verified(false).consumed(false)
                    .failureStatus(failure.status().name())
                    .failedAttempts(failure.failedAttempts())
                    .maxAttempts(failure.maxAttempts())
                    .remainingAttempts(failure.remainingAttempts())
                    .destroyed(failure.destroyed())
                    .build());
        }
        ChallengeTokenSnapshot<ChallengeTicketPayloadVO> consumed =
                challengeTokenHelper.consumeSnapshotIfValid(token, ChallengeTicketPayloadVO.class);
        if (consumed == null) {
            return Result.fail(CommonResultCode.UNAUTHORIZED.getCode(), "挑战令牌已被并发消费或已失效");
        }
        return Result.success(ChallengeTokenVerifyVO.builder()
                .verified(true).consumed(true).destroyed(true).build());
    }

    /**
     * 主动刷新当前会话最后活跃时间（Sa-Token 1.46.0 活跃超时心跳续签）
     */
    @PostMapping("/heartbeat")
    public Result<Long> heartbeat() {
        LoginHelper.checkLogin();
        LoginHelper.updateLastActiveToNow();
        return Result.success(LoginHelper.getTokenActiveTimeout());
    }

    /**
     * 原子延长有效挑战令牌剩余 TTL（适用于多步扫码确认/MFA 二次挑战延长等待窗口）
     */
    @PostMapping("/challenge-token/extend")
    @Anonymous
    public Result<Boolean> extendChallengeToken(
            @NotBlank(message = "挑战令牌不能为空") @RequestParam("token") String token,
            @Positive(message = "续期秒数必须大于 0") @RequestParam(value = "timeoutSeconds", defaultValue = "600") long timeoutSeconds) {
        return Result.success(challengeTokenHelper.extendTtl(token, Duration.ofSeconds(timeoutSeconds)));
    }

    /**
     * 指定设备端注销 / 当前会话注销
     */
    @PostMapping("/logout-device")
    public Result<Void> logoutDevice(@RequestParam("device") String device) {
        LoginHelper.logoutByDevice(device);
        return Result.success();
    }

    @PostMapping("/logout")
    public Result<Void> logout() {
        LoginHelper.logout();
        return Result.success();
    }
}
```

### 3.3 预期输出与状态变化

```json
// 1. POST /sample/satoken/auth/renew-timeout?timeoutSeconds=3600
{
  "code": 200,
  "msg": "操作成功",
  "data": 3600,
  "success": true
}

// 2. POST /sample/satoken/auth/temp-token/issue
{
  "code": 200,
  "msg": "操作成功",
  "data": {
    "token": "7c2f1a904e5d48e1a6b3e1120f9c88a1",
    "ttlSeconds": 300,
    "payload": {
      "bizScene": "FILE_DOWNLOAD",
      "resourceId": "doc-2026",
      "resourceName": "季度审计报告.pdf",
      "requesterId": "10086"
    }
  },
  "success": true
}

// 3. DELETE /temp-token/revoke 后再次 GET /temp-token/verify（阅后即焚已失效）
{
  "code": 401,
  "msg": "临时业务令牌无效或已过期",
  "data": null,
  "success": false
}
```

> 补充门面：`LoginHelper` 同时提供按指定 Token 续期方法 `renewTimeoutByToken(tokenValue, Duration)`、`updateLastActiveToNow` / `checkActiveTimeout` / `isFreeze` / `getTokenActiveTimeout` / `getTokenLastActiveTime` / `getTokenInfo` / `isOnline` / `logout(loginId, SaLogoutParameter)`，以及 `TempTokenHelper` 全量静态委托入口（含 `TypeReference<T>` 泛型重载、原子消费 `consumeTempToken` 与 1.46.0 反向索引 `createTempToken(value, timeout, isRecordIndex)` / `getTempTokenList`）；`ChallengeTokenHelper` 依托 Core `RandomUtil.secureTokenBase64Url` 生成高熵凭据，提供 `TypeReference<T>` 重载与原子续期 `extendTtl`，在 Redis 环境下依托单键 Hash + Lua 原子保障并发消费仅一次成功与试错满 `maxAttempts` 立即自毁，无 Redis 时自动降级为单调时钟（`System.nanoTime()`）+ 64 分段 `ReentrantLock` 有界本地防 OOM 容器。

---

## 4. 多账号体系隔离与多租户安全全生命周期

### 场景痛点
1. **多端会话踩踏与 Header 冲突**：管理后台（`admin`）与商城会员端（`member`）共享默认 `StpUtil` 与 `satoken` 请求头时，相同数字主键会导致异端互相踢下线或越权混读；
2. **多租户复合主键繁琐且易泄露**：SaaS 体系需用 `{tenantId}_{userId}` 做底层会话隔离，但业务与 MyBatis-Plus 审计字段期望纯净的业务 `userId`；
3. **ORM 实体直接暴露**：Controller 若直接收发持久层 Entity，极易泄露敏感审计与逻辑删除字段。

### 4.1 专属 YAML 配置片段

```yaml
sa-token:
  token-name: satoken             # 主账号体系使用请求头 satoken；独立体系自动映射为 satoken-{loginType}（如 satoken-admin / satoken-member）
  is-concurrent: true
  is-share: false

ateng:
  boot:
    satoken:
      primary-login-type: login   # 多账号共存时优先映射至 UserContextHolder 的主账号体系，也是 check-login=true 未命中路由映射时的兜底体系 (默认: login)
      interceptor:
        check-login: false        # 开启后按 login-type-routes 精确路由校验，未命中回退 primary-login-type
        login-type-routes:        # 多账号路由映射（Key 为 loginType，Value 为 AntPath 列表；最精确路径优先）
          admin:
            - "/sample/satoken/multi-account/admin/**"
          member:
            - "/sample/satoken/multi-account/member/**"
```

### 4.2 1:1 实战代码（源自 `MultiAccountController.java` 与 `AuthSessionController.java`）

```java
@Slf4j
@Validated
@RestController
@RequestMapping("/sample/satoken/multi-account")
@RequiredArgsConstructor
public class MultiAccountController {

    /**
     * 管理端独立登录（下发独立请求头 satoken-admin；标注 @Anonymous 兼容 check-login=true 严格模式）
     */
    @PostMapping("/admin/login")
    @Anonymous
    public Result<String> adminLogin(@RequestBody LoginRequestDTO request) {
        String userId = (request != null && request.getUserId() != null && !request.getUserId().isBlank())
                ? request.getUserId() : "admin-001";
        String username = (request != null && request.getUsername() != null && !request.getUsername().isBlank())
                ? request.getUsername() : userId;

        LoginUser loginUser = LoginUser.builder()
                .userId(userId)
                .userAccount(username)
                .userName(username)
                .tenantId(request != null ? request.getTenantId() : null)
                .roles(request != null && request.getRoles() != null ? request.getRoles() : Set.of("super_admin"))
                .permissions(request != null && request.getPermissions() != null ? request.getPermissions() : Set.of("system:manage"))
                .build();

        LoginHelper.login("admin", loginUser);
        return Result.success(LoginHelper.getTokenValue("admin"));
    }

    /**
     * 管理端专属角色鉴权（必须携带 admin 体系 Token）
     */
    @GetMapping("/admin/manage-roles")
    @SaCheckRole(type = "admin", value = "super_admin")
    public Result<String> checkAdminManageRoles() {
        return Result.success("管理员特权接口校验通过");
    }

    /**
     * 管理端控制台概览（无需方法内硬编码 checkLogin，由全局 check-login=true + login-type-routes 自动路由至 admin 体系校验）
     */
    @GetMapping("/admin/overview")
    public Result<MultiAccountOverviewVO> getAdminOverview() {
        return Result.success(buildOverview("admin"));
    }

    /**
     * 会员端独立登录（下发独立请求头 satoken-member，与 admin 物理隔离；标注 @Anonymous 兼容 check-login=true）
     */
    @PostMapping("/member/login")
    @Anonymous
    public Result<String> memberLogin(@RequestBody LoginRequestDTO request) {
        String userId = (request != null && request.getUserId() != null && !request.getUserId().isBlank())
                ? request.getUserId() : "member-001";
        String username = (request != null && request.getUsername() != null && !request.getUsername().isBlank())
                ? request.getUsername() : userId;

        LoginUser loginUser = LoginUser.builder()
                .userId(userId)
                .userAccount(username)
                .userName(username)
                .tenantId(request != null ? request.getTenantId() : null)
                .roles(request != null && request.getRoles() != null ? request.getRoles() : Set.of("vip_member"))
                .permissions(request != null && request.getPermissions() != null ? request.getPermissions() : Set.of("member:points:view"))
                .build();

        LoginHelper.login("member", loginUser);
        return Result.success(LoginHelper.getTokenValue("member"));
    }

    @GetMapping("/member/points")
    @SaCheckPermission(type = "member", value = "member:points:view")
    public Result<String> checkMemberPoints() {
        return Result.success("会员积分特权接口校验通过");
    }
}
```

多租户透明剥离与 MyBatis-Plus 自动审计（源自 `AuthSessionController.java`）：

```java
    @GetMapping("/user-id")
    public Result<String> getUserId() {
        LoginHelper.checkLogin();
        // 底层会话以 "{tenantId}_{userId}" 存储时，getUserId() 自动透明剥离前缀仅返回纯净业务 userId
        return Result.success(LoginHelper.getUserId());
    }

    @GetMapping("/current-tenant")
    public Result<String> getCurrentTenant() {
        LoginHelper.checkLogin();
        return Result.success(TenantContextHolder.getTenantId());
    }

    @PostMapping("/orders")
    public Result<Long> createOrder(@Valid @RequestBody OrderCreateDTO orderDto) {
        // 触发 SaTokenCurrentUserProvider / SaTokenCurrentTenantProvider 自动填充 createBy 与 tenantId
        Long orderId = sampleService.createOrder(orderDto.getOrderNo(), orderDto.getAmount());
        return Result.success(orderId);
    }

    @GetMapping("/orders/{orderId}")
    public Result<TenantOrderVO> getOrder(@PathVariable("orderId") Long orderId) {
        TenantOrderVO order = sampleService.getOrderById(orderId);
        if (order == null) {
            return Result.fail(CommonResultCode.NOT_FOUND.getCode(), "订单不存在");
        }
        return Result.success(order);
    }
```

### 4.3 预期响应输出与机制要点

```json
// GET /sample/satoken/auth/orders/1（严格遵循 Zero-Entity-Leakage，返回 TenantOrderVO；实际 Result 外层还包含 timestamp 与 traceId 字段）
{
  "code": 200,
  "msg": "操作成功",
  "data": {
    "id": 1,
    "orderNo": "ORD-20261108-01",
    "amount": 199.90,
    "tenantId": "tenant_sz",
    "createBy": "10086",
    "createTime": "2026-11-13 10:00:00",
    "updateBy": "10086",
    "updateTime": "2026-11-13 10:00:00"
  },
  "success": true
}

// 携带 member Token 访问 /sample/satoken/multi-account/admin/manage-roles（跨账号体系隔离阻断）
{
  "code": 401,
  "msg": "未提供访问凭据 (Token)",
  "data": null,
  "success": false
}
```

> 若系统需要定制特定 `loginType` 的前缀规则或独立配置，可在应用初始化时调用 `LoginHelper.registerStpLogic("open", customStpLogic)` 显式预注册；未预注册的 `loginType` 会在首次调用 `LoginHelper.getStpLogic(loginType)` 时通过 `ReentrantLock` 并发安全懒加载创建并设置独立 Cookie/Header 名 `satoken-{loginType}`。

### 4.4 超管判定收敛、数据权限桥接与 `X-Tenant-Id` 受控切换（三要素闭环）

#### 专属 YAML 配置片段

```yaml
ateng:
  boot:
    satoken:
      super-admin-roles:          # 收敛平台超管角色编码（默认 ["admin", "super_admin"]；多租户场景建议收口为 ["super_admin"]）
        - "super_admin"
      super-admin-permissions: [] # 显式配置空列表 [] 时禁用通配符（* / *:*:*）超管判定
      tenant:
        header-name: "X-Tenant-Id"          # 租户请求头名称 (默认: X-Tenant-Id)
        allow-anonymous-header: false       # 是否全局放行所有未登录接口解析租户头 (默认: false；推荐配合路径白名单按需放行)
        allow-anonymous-header-paths:       # 路径级匿名租户头 AntPath 白名单（默认 []；与 allow-anonymous-header 为增量 OR 关系）
          - "/sample/satoken/governance/public/storefront/**"
        allow-super-admin-switch: true      # 是否允许平台超管通过请求头受控切换租户视角 (默认: false)
        platform-tenant-ids:                # 平台超管自身所属租户白名单（为空时不额外限制超管自身所属租户）
          - "0"
```

#### 1:1 实战代码（源自 `TenantAndRouteGovernanceController.java`）

```java
@RestController
@RequestMapping("/sample/satoken/governance")
public class TenantAndRouteGovernanceController {

    /**
     * C 端门店公开商品目录接口（演示 allow-anonymous-header=false 下由路径级白名单 allow-anonymous-header-paths 精准放行匿名 X-Tenant-Id）
     */
    @GetMapping("/public/storefront/catalog")
    @Anonymous
    public Result<GovernanceContextVO> getPublicStorefrontCatalog() {
        return Result.success(snapshot("public-storefront-catalog"));
    }

    /**
     * 管理端登录页公开元数据接口（虽为 @Anonymous 免登录，但未命中 allow-anonymous-header-paths 时须 Fail-Closed 忽略客户端 X-Tenant-Id）
     */
    @GetMapping("/admin/public/login-meta")
    @Anonymous
    public Result<GovernanceContextVO> getAdminLoginMeta() {
        return Result.success(snapshot("admin-public-login-meta"));
    }

    /**
     * 管理端数据导出接口：
     * 自动桥接 DataPermissionContextHolder.isSuperAdmin() 并支持平台超管受控切换 X-Tenant-Id
     */
    @GetMapping("/admin/users/export")
    @SaCheckPermission("system:user:export")
    public Result<GovernanceContextVO> exportAdminUsers() {
        return Result.success(snapshot("admin-export"));
    }

    private GovernanceContextVO snapshot(String scene) {
        return GovernanceContextVO.builder()
                .userId(UserContextHolder.get())
                .tenantId(TenantContextHolder.getTenantId())
                .routeLoginType(SaTokenRouteContextHolder.get())
                .dataPermissionSuperAdmin(DataPermissionContextHolder.isSuperAdmin())
                .scene(scene)
                .build();
    }
}
```

#### 核心安全机制与边界防御
1. **路径级匿名租户头精细放行与正交防线**：推荐保持 `allow-anonymous-header: false`，仅在 `allow-anonymous-header-paths` 中声明面向外部游客的公开读路径（如门店商品目录）；二者为增量放行（OR）关系，未命中路径默认 Fail-Closed 忽略 `X-Tenant-Id`（若同时开启 `allow-anonymous-header=true` 与非空路径白名单，自动装配启动期会输出 `WARN` 提示防范误配）。该白名单与免登录白名单严格正交（命中路径绝不跳过 `check-login`），并在白名单匿名分支与 `check-login=false` 非白名单匿名分支对称生效，同时对原始 URI 与 `lookupPath` 叠加 `..`、`%2e%2e`、`;`、`\`、`%2f`、`%5c` 路径遍历段 Fail-Closed 防卫。
2. **白名单闭环与防绕过**：`SaTokenWebMvcConfigurer` 不再向 Spring MVC 注册 `excludePathPatterns`，静态/注解白名单统一经过 `AtengSaTokenInterceptor.isWhitelisted` 短路放行并在 `afterCompletion` 清理；**普通已登录用户（及白名单路径下携带有效 Token 或跨端活跃会话的请求）绝对忽略 `X-Tenant-Id`**，强制锁定 `LoginHelper.getTenantId(loginType)`。
3. **平台超管受控切换与 Fail-Fast**：仅当满足 `LoginHelper.isSuperAdmin(loginType)`、开启 `allow-super-admin-switch=true` 且（`platform-tenant-ids` 为空或命中平台租户白名单）时，方可解析 `X-Tenant-Id`；若目标租户格式非法或未通过 `TenantHeaderSwitchValidator` SPI 校验，拦截器直接 Fail-Fast 抛出 `BusinessException`（400/403）并清理上下文。
4. **弱依赖数据权限桥接**：存在 `ateng-boot-mybatis-plus` 时，`MyBatisPlusDataPermissionBridge` 在 `preHandle` 先重置 `setSuperAdmin(false)` 再同步超管标记，在 `afterCompletion` 与异常路径确定性调用 `DataPermissionContextHolder.clear()`；未引入持久层模块时零 `ClassNotFoundException` 风险。

---

## 5. 细粒度访问控制、二级认证与水平越权防御 (IDOR)

### 场景痛点
1. **Service 内层缺乏方法级鉴权防线**：仅在网关或 Controller 做拦截，业务 Service 被跨模块调用时仍可能越权；
2. **高危操作缺少时效性二次验证**：大额结算、敏感改密等场景凭据一旦被盗即引发资金损失；
3. **BOLA / IDOR 水平越权漏洞与多账号盲区**：用户篡改 `userId` 或 `orderId` 操作他人数据时，手工校验极易遗漏，且传统校验注解只认默认 `login` 体系，在 `member` 多账号体系下失效。

### 5.1 专属 YAML 配置片段

```yaml
ateng:
  boot:
    satoken:
      data-owner:
        enabled: true             # 是否启用 @CheckDataOwner 水平越权防御 AOP 切面 (默认: true)
```

### 5.2 1:1 实战代码（源自 `AccessControlController.java`、`MultiAccountController.java` 与 `SampleOrderDataOwnerProvider.java`）

```java
@Validated
@RestController
@RequestMapping("/sample/satoken/access")
@RequiredArgsConstructor
public class AccessControlController {

    private final SaTokenSampleService sampleService;

    /**
     * Spring 组合元注解示例：封装财务总监角色校验契约，由增强型 Sa-Token AOP Advisor 原生解析生效
     */
    @Target({ElementType.METHOD, ElementType.TYPE})
    @Retention(RetentionPolicy.RUNTIME)
    @SaCheckRole("finance_director")
    public @interface FinanceAdminOnly {
    }

    @GetMapping("/meta-finance-only")
    @FinanceAdminOnly
    public Result<String> checkMetaFinanceOnly() {
        return Result.success("组合元注解财务总监鉴权通过");
    }

    /**
     * 1. RBAC 注解鉴权（OR 逻辑 / Service 穿透）
     */
    @GetMapping("/role-audit")
    @SaCheckRole(value = {"audit_manager", "finance_director"}, mode = SaMode.OR)
    public Result<String> checkRoleAudit() {
        return Result.success("审计角色鉴权通过");
    }

    @GetMapping("/service-permission")
    public Result<String> checkServicePermission() {
        // 穿透调用标注 @SaCheckPermission("order:cancel") 的 Service 方法
        return Result.success(sampleService.checkServicePermission());
    }

    /**
     * 2. 二级安全认证时间窗与敏感业务双模式校验
     */
    @PostMapping("/open-safe")
    public Result<Integer> openSafe(@RequestParam(value = "timeout", defaultValue = "120") int timeout) {
        LoginHelper.openSafe(Duration.ofSeconds(timeout));
        return Result.success(timeout);
    }

    @PostMapping("/safe-settle-anno")
    @SaCheckSafe
    public Result<String> safeSettleDeclarative(@Valid @RequestBody SettlementRequestDTO dto) {
        return Result.success("大额资金结算已完成 (声明式): " + dto.getAmount());
    }

    /**
     * 3. @CheckDataOwner 直等 SpEL 与 SPI 资源反查防水平越权
     */
    @PostMapping("/profile/update")
    @CheckDataOwner(expr = "#dto.userId")
    public Result<String> updateProfile(@Valid @RequestBody UserProfileDTO dto) {
        return Result.success("个人资料更新成功: " + dto.getNickname());
    }

    @PostMapping("/orders/{orderId}/cancel")
    @CheckDataOwner(expr = "#orderId", provider = SampleOrderDataOwnerProvider.class)
    public Result<String> cancelOrder(@PathVariable("orderId") Long orderId) {
        return Result.success("订单已成功取消: " + orderId);
    }

    /**
     * 4. 编程式本人与租户归属强断言
     */
    @PostMapping("/assert-self")
    public Result<String> assertSelf(@RequestParam("userId") String userId) {
        LoginHelper.checkSelf(userId);
        return Result.success("本人所有权断言校验通过: " + userId);
    }
}
```

多账号体系下的显式 `@CheckDataOwner` 与 SPI 反查：

```java
// 1. MultiAccountController.java：显式指定 type = "member" 对齐会员账号体系
@PostMapping("/member/profile/update")
@CheckDataOwner(type = "member", expr = "#dto.userId")
public Result<String> updateMemberProfile(@Valid @RequestBody UserProfileDTO dto) {
    return Result.success("会员资料更新成功: " + dto.getNickname());
}

// 2. SampleOrderDataOwnerProvider.java：实现 DataOwnerProvider<Long> SPI 反查真实归属人
@Component
public class SampleOrderDataOwnerProvider implements DataOwnerProvider<Long> {

    private static final Map<Long, String> MOCK_ORDER_OWNER_DB = Map.of(
            88001L, "10086",
            88002L, "20001"
    );

    @Override
    public String getOwnerId(Long resourceId) {
        return MOCK_ORDER_OWNER_DB.get(resourceId);
    }
}
```

### 5.3 预期输出与关键机制

```json
// 本人 (userId="10086") 取消自己的订单 88001
{
  "code": 200,
  "msg": "操作成功",
  "data": "订单已成功取消: 88001",
  "success": true
}

// 用户 "10086" 企图取消属于 "20001" 的订单 88002（@CheckDataOwner 水平越权阻断）
{
  "code": 403,
  "msg": "无权访问该资源",
  "data": null,
  "success": false
}

// 未调用 /open-safe 直接请求 @SaCheckSafe 接口
{
  "code": 403,
  "msg": "无权访问：当前操作需要二级安全认证",
  "data": null,
  "success": false
}
```

> **权限真源、AOP 确定性定序与 SpEL 只读沙箱**：
> 1. `LoginHelper.getRoles` / `getPermissions` / `hasRole` / `hasPermission` / `isSuperAdmin` 统一以 `StpLogic` / `StpInterface`（受两级缓存保护）作为唯一权威真源，撤权并刷新缓存立即生效，支持通配符权限匹配与大小写不敏感超管角色判定；
> 2. 全部安全切面确定性早于流量与日志切面执行：`@CheckSameToken (+120) < SaAroundAnnotation (+160) < @CheckDataOwner (+180) < @RateLimiter (+200) < @Idempotent (+300) < @DistributedLock (+400) < @OperateLog (+500)`；`SaAroundAnnotationAdvisorHardeningPostProcessor`（`PriorityOrdered`）支持 Spring 组合元注解（`@AliasFor`）并经 `AopUtils.getMostSpecificMethod` 修复 JDK 动态代理；
> 3. `SaCheckDataOwnerAspect` 复用 Core `SpelUtil.evaluateMethod` 只读沙箱与有界 LRU 表达式缓存（彻底阻断 `T(java.lang.Runtime)` 等 SpEL 注入与表达式 OOM），优先读取 `@CheckDataOwner(type = "...")`，缺省按 `SaTokenRouteContextHolder.get()` -> `LoginHelper.getActiveLoginType()` 对齐并透传 `loginType`。

---

## 6. 多账号两级权限缓存与分布式集群即时同步

### 场景痛点
1. **鉴权频繁穿透数据库**：高频调用 `@SaCheckPermission` 若每次直接查库或裸查 Redis，将打垮后端存储；
2. **多账号相同 `userId`/`roleCode` 缓存串染**：若 `admin` 与 `member` 共用同一缓存键 `user-roles:{userId}`，会导致两套账号体系权限互相覆盖；
3. **节点局部缓存脏读与回环广播**：节点 A 刷新权限后，节点 B 本地微缓存未驱逐造成已降权员工越权；广播时本机重复消费自身消息引发风暴。

### 6.1 专属 YAML 配置片段

```yaml
ateng:
  boot:
    satoken:
      permission-cache:
        enabled: true               # 是否开启两级权限与角色缓存 (默认: true)
        timeout: 5m                 # 权限与角色缓存基础有效期，强类型 Duration (默认: 5m；写缓存附加 +10%~+20% 动态 Jitter)
        empty-ttl: 60s              # 空角色/空权限防穿透哨兵 (__EMPTY__) 有效期，强类型 Duration (默认: 60s)
        tenant-scoped: false        # 是否开启角色权限缓存键 (role-perms) 租户维度隔离，防止跨租户同名角色串味 (默认: false)
      cluster-sync:
        enabled: true               # 是否开启基于 Redis Pub/Sub 的集群同步广播 (默认: true)
        channel: "ateng:satoken:cluster-sync" # Redis Pub/Sub 广播频道名称 (默认: ateng:satoken:cluster-sync)
        apply-key-prefix: false     # 是否叠加 ateng.boot.redis.key-prefix 前缀隔离多环境共享 Redis (默认: false)
```

### 6.2 1:1 实战代码（源自 `PermissionCacheController.java` 与 `InternalClusterController.java`）

```java
@Slf4j
@Validated
@RestController
@RequestMapping("/sample/satoken/permission-cache")
@RequiredArgsConstructor
public class PermissionCacheController {

    private final PermissionCacheService permissionCacheService;

    /**
     * 读取当前主体经两级缓存解析的角色列表（支持按 loginType 命名空间隔离查询）
     */
    @GetMapping("/roles")
    public Result<Set<String>> getCurrentRoles(@RequestParam(value = "loginType", required = false) String loginType) {
        String targetType = (loginType != null && !loginType.isBlank()) ? loginType.trim() : StpUtil.TYPE;
        LoginHelper.checkLogin(targetType);
        List<String> roleList = LoginHelper.getStpLogic(targetType).getRoleList();
        return Result.success(roleList != null ? Set.copyOf(roleList) : Collections.emptySet());
    }

    /**
     * 读取当前主体经两级缓存解析的权限码集合（支持按 loginType 命名空间隔离查询）
     */
    @GetMapping("/permissions")
    public Result<Set<String>> getCurrentPermissions(@RequestParam(value = "loginType", required = false) String loginType) {
        String targetType = (loginType != null && !loginType.isBlank()) ? loginType.trim() : StpUtil.TYPE;
        LoginHelper.checkLogin(targetType);
        List<String> permissionList = LoginHelper.getStpLogic(targetType).getPermissionList();
        return Result.success(permissionList != null ? Set.copyOf(permissionList) : Collections.emptySet());
    }

    /**
     * 精准刷新单角色权限缓存（本地驱逐 + 通过 SaTokenClusterBroadcaster 广播异地节点，支持按账号体系与租户精准清理）
     */
    @PostMapping("/refresh-role")
    public Result<String> refreshRole(
            @RequestParam("roleCode") String roleCode,
            @RequestParam(value = "loginType", required = false) String loginType,
            @RequestParam(value = "tenantId", required = false) String tenantId) {
        if ((tenantId != null && !tenantId.isBlank()) || (loginType != null && !loginType.isBlank())) {
            permissionCacheService.refreshRolePermissions(loginType, tenantId, roleCode);
        } else {
            permissionCacheService.refreshRolePermissions(roleCode);
        }
        return Result.success("角色权限缓存已刷新: " + roleCode);
    }

    /**
     * 精准刷新单用户权限缓存（支持按账号体系与租户精准清理）
     */
    @PostMapping("/refresh-user")
    public Result<String> refreshUser(
            @RequestParam("userId") String userId,
            @RequestParam(value = "loginType", required = false) String loginType,
            @RequestParam(value = "tenantId", required = false) String tenantId) {
        if ((tenantId != null && !tenantId.isBlank()) || (loginType != null && !loginType.isBlank())) {
            permissionCacheService.refreshUserPermissions(loginType, tenantId, userId);
        } else {
            permissionCacheService.refreshUserPermissions(userId);
        }
        return Result.success("用户权限缓存已刷新: " + userId);
    }

    /**
     * 全网清空两级权限缓存
     */
    @PostMapping("/clear-all")
    public Result<Void> clearAll() {
        permissionCacheService.clearAll();
        return Result.success();
    }
}
```

集群实例标识与广播触发端点（源自 `InternalClusterController.java`）：

```java
    @GetMapping("/sample/satoken/cluster/instance-id")
    @Anonymous
    public Result<String> getInstanceId() {
        return Result.success(broadcaster.getInstanceId());
    }

    @PostMapping("/sample/satoken/cluster/refresh-user")
    @Anonymous
    public Result<Void> refreshUserPermissions(@RequestParam("userId") String userId) {
        permissionCacheService.refreshUserPermissions(userId);
        return Result.success();
    }
```

### 6.3 预期输出与核心机制说明

```json
// GET /sample/satoken/permission-cache/roles?loginType=admin
{
  "code": 200,
  "msg": "操作成功",
  "data": ["super_admin"],
  "success": true
}

// POST /sample/satoken/permission-cache/refresh-user?userId=10086
{
  "code": 200,
  "msg": "操作成功",
  "data": "用户权限缓存已刷新: 10086",
  "success": true
}
```

1. **三级自适应缓存适配器、Single-Flight 防击穿与零双重放大**：
   - 存在 `ateng-boot-redis` 的 `TwoLevelCacheManager` 且 Redis 开启时：自动委托给 `TwoLevelPermissionCacheAdapter`（空间 `"satoken:permissions"`，自动跳过外层重复 Jitter 与重复 Pub/Sub 广播）；
   - 仅存在 `StringRedisTemplate` 且 Redis 开启时：降级为 `RedisPermissionCacheAdapter`（Redis L2 + 按 L2 剩余 `PTTL` 裁剪的本地 5s LRU 微缓存，支持 Cluster 全主节点分片 `SCAN` + 非阻塞 `UNLINK`）；
   - 无 Redis 或 `ateng.boot.redis.enabled: false` 时：平滑降级为基于 Core `ConcurrentLruCache` 的 `InMemoryPermissionCacheAdapter`（有界 10000 条本地 LRU）；
   - `CachedStpInterface` 新增按 Key 的 Single-Flight 合并，高并发冷启动仅放行单次 DB 回源；`empty-ttl <= 0` 时不向缓存写入永久 `__EMPTY__` 哨兵键；同时实现 Sa-Token 1.46.0 `isDisabled(loginId, service, loginType)` 回调支持 DB 封禁回源（返回带有限 `disableTime` 的 `SaDisableWrapperInfo`）。
2. **复合主键剥离、切租户锁归属与多租户对称键隔离**：
   - 默认无租户体系保持 `ateng:satoken:cache:user-roles:{userId}`、`role-perms:{roleCode}`、`user-perms:{userId}`；非默认体系自动升级为 `ateng:satoken:cache:{loginType}:{segment}:{id}`。
   - **复合 LoginId 消歧与回源锁租户**：`CachedStpInterface` 经由 `LoginHelper.parseCompositeLoginId(loginId, loginType)` 优先依据 `SaSession` 中 `LoginUser.tenantId` 精确剥离 `{tenantId}_` 前缀（兼容租户 ID 与用户 ID 均含 `_`），将纯净 `userId` 与 `ownerTenantId` 传给 `UserRolePermissionLoader` 并在 DB 回源期通过 `TenantContextHolder.runWithTenant(ownerTenantId, ...)` 压栈锁租户，`finally` 严格恢复外层工作租户上下文。
   - **用户与角色全维对称隔离**：当用户携带归属租户或开启 `permission-cache.tenant-scoped=true` 时，缓存键对称隔离为 `ateng:satoken:cache:[{loginType}:]{user-roles|role-perms|user-perms}:{tenantId}:{id}`，且 `PermissionCacheService` 与 `SaTokenClusterBroadcaster`/`SaTokenClusterSyncListener` 全链路支持 `(loginType, tenantId, id)` 精确刷新与异地淘汰。
3. **前置租户捕获、受管守护线程池与集群自消费防卫**：
   - `SaTokenClusterSyncListener` 监听 `SaBeforeLogoutEvent` / `SaBeforeKickoutEvent` / `SaBeforeReplacedEvent` 在会话删除前捕获归属 `tenantId`，注销/踢人/封禁时同步驱逐发起节点本机缓存并精准广播租户键；
   - Redis Pub/Sub 订阅容器独享有界守护线程池 `ateng-satoken-pubsub-*`（容器销毁同步 `shutdown()`），彻底消除多 `TaskExecutor` 启动歧义与线程泄漏；`cluster-sync.apply-key-prefix=true` 可叠加 `ateng.boot.redis.key-prefix` 实现多环境频道隔离；
   - 每个节点持有一个无锁 `fastSimpleUUID()` 生成的 `instanceId`；`SaTokenClusterSyncListener` 命中本机广播时直接静默丢弃，避免回环风暴。

---

## 7. 客户端 IP 自动嗅探与双轨防爆破熔断 (Dual-Track Brute Force Defense)

### 场景痛点
恶意攻击者除对单一账号发起密码字典爆破外，还会从单攻击 IP 对海量账号并发“撞库”。若只锁账号易造成合法账号大面积拒绝服务（DoS）；若无差别封禁 IP，又可能误伤使用统一 NAT 出口的企业内网员工。

### 7.1 专属 YAML 配置片段

```yaml
ateng:
  boot:
    satoken:
      login-defense:
        enabled: true             # 是否开启登录防暴力破解策略器（默认: false，按需显式开启）
        max-retry-count: 5        # 单账号最大允许连续失败次数 (默认: 5)
        lock-time: 15m            # 账号触发锁定后的封禁时长，强类型 Duration (默认: 15m)
        window-time: 15m          # 账号失败计数滑动统计窗口，强类型 Duration (默认: 15m)
        ip-max-retry-count: 30    # 单客户端 IP 最大允许连续失败次数 (默认: 30)
        ip-lock-time: 30m         # 客户端 IP 触发熔断后的锁定时长，强类型 Duration (默认: 30m)
        ip-window-time: 15m       # 客户端 IP 失败计数滑动统计窗口，强类型 Duration (默认: 15m)
        ip-white-list:            # IP 豁免白名单（支持精确 IPv4/IPv6 与 CIDR 网段如 10.0.0.0/8）
          - "127.0.0.1"
          - "0:0:0:0:0:0:0:1"
          - "::1"
        trusted-proxies:          # 授信反向代理 IP/CIDR（Fail-Closed 防 X-Forwarded-For 伪造；引入 ateng-boot-web 时优先与 IpUtil 协同）
          - "127.0.0.1"
          - "::1"
```

### 7.2 1:1 实战代码（源自 `LoginDefenseController.java`）

```java
@Slf4j
@Validated
@RestController
@RequestMapping("/sample/satoken/defense")
@RequiredArgsConstructor
public class LoginDefenseController {

    private final LoginFailureLockService lockService;

    /**
     * 防爆破安全登录接口：支持账号(含多租户/多账号体系隔离) + 客户端真实 IP 双轨滑动统计与 Fail-Fast 阻断
     */
    @PostMapping("/login")
    public Result<String> login(@Valid @RequestBody DefenseLoginRequestDTO request) {
        String account = request.getAccount();
        // 支持显式传入或由 lockService.sniffClientIp() 自动嗅探真实客户端 IP（规范化 ::1 为 127.0.0.1）
        String clientIp = lockService.resolveClientIp(request.getClientIp());
        String tenantId = request.getTenantId();
        String loginType = request.getLoginType();
        boolean scoped = hasText(tenantId) || hasText(loginType);

        // 1. 前置 Fail-Fast：账号锁定或非白名单 IP 熔断直接拦截
        if (scoped) {
            lockService.checkLocked(tenantId, loginType, account, clientIp);
        } else {
            lockService.checkLocked(account, clientIp);
        }

        // 2. 密码校验示例（约定正确密码为 123456）
        if (!"123456".equals(request.getPassword())) {
            int remain = scoped
                    ? lockService.recordFailure(tenantId, loginType, account, clientIp)
                    : lockService.recordFailure(account, clientIp);
            if (remain == 0) {
                throw new BusinessException(CommonResultCode.FORBIDDEN, "登录失败次数过多，已被锁定，请稍后再试");
            }
            throw new BusinessException(CommonResultCode.UNAUTHORIZED, "账号或密码错误，剩余重试机会: " + remain + " 次");
        }

        // 3. 登录成功，对称清零账号与客户端 IP 失败计数
        if (scoped) {
            lockService.clearAllFailure(tenantId, loginType, account, clientIp);
        } else {
            lockService.clearAllFailure(account, clientIp);
        }

        LoginUser loginUser = LoginUser.builder()
                .userId("user-" + account)
                .userAccount(account)
                .userName(account)
                .tenantId(hasText(tenantId) ? tenantId.trim() : null)
                .build();
        if (hasText(loginType)) {
            String targetType = loginType.trim();
            LoginHelper.login(targetType, loginUser);
            return Result.success(LoginHelper.getTokenValue(targetType));
        }
        LoginHelper.login(loginUser);
        return Result.success(LoginHelper.getTokenValue());
    }

    @GetMapping("/account-status")
    public Result<AccountDefenseStatusVO> getAccountStatus(
            @RequestParam("account") String account,
            @RequestParam(value = "tenantId", required = false) String tenantId,
            @RequestParam(value = "loginType", required = false) String loginType) {
        boolean scoped = hasText(tenantId) || hasText(loginType);
        return Result.success(AccountDefenseStatusVO.builder()
                .account(account)
                .locked(scoped ? lockService.isLocked(tenantId, loginType, account) : lockService.isLocked(account))
                .failureCount(scoped ? lockService.getFailureCount(tenantId, loginType, account) : lockService.getFailureCount(account))
                .remainRetryCount(scoped ? lockService.getRemainRetryCount(tenantId, loginType, account) : lockService.getRemainRetryCount(account))
                .lockTime(scoped ? lockService.getLockTime(tenantId, loginType, account) : lockService.getLockTime(account))
                .build());
    }

    @GetMapping("/ip-status")
    public Result<IpDefenseStatusVO> getIpStatus(@RequestParam(value = "clientIp", required = false) String clientIp) {
        String resolvedIp = lockService.resolveClientIp(clientIp);
        return Result.success(IpDefenseStatusVO.builder()
                .clientIp(resolvedIp)
                .locked(lockService.isIpLocked(resolvedIp))
                .failureCount(lockService.getIpFailureCount(resolvedIp))
                .remainRetryCount(lockService.getIpRemainRetryCount(resolvedIp))
                .lockTime(lockService.getIpLockTime(resolvedIp))
                .whiteListed(lockService.isIpWhiteListed(resolvedIp))
                .build());
    }

    @PostMapping("/unlock-account")
    public Result<String> unlockAccount(
            @RequestParam("account") String account,
            @RequestParam(value = "tenantId", required = false) String tenantId,
            @RequestParam(value = "loginType", required = false) String loginType) {
        if (hasText(tenantId) || hasText(loginType)) {
            lockService.unlockAccount(tenantId, loginType, account);
        } else {
            lockService.unlockAccount(account);
        }
        return Result.success("账号已解锁: " + account);
    }

    @PostMapping("/unlock-ip")
    public Result<String> unlockIp(@RequestParam("clientIp") String clientIp) {
        lockService.unlockIp(clientIp);
        return Result.success("客户端 IP 已解除熔断: " + clientIp);
    }

    @PostMapping("/unlock-all")
    public Result<String> unlockAll(
            @RequestParam("account") String account,
            @RequestParam("clientIp") String clientIp,
            @RequestParam(value = "tenantId", required = false) String tenantId,
            @RequestParam(value = "loginType", required = false) String loginType) {
        if (hasText(tenantId) || hasText(loginType)) {
            lockService.unlockAll(tenantId, loginType, account, clientIp);
        } else {
            lockService.unlockAll(account, clientIp);
        }
        return Result.success("账号与客户端 IP 双轨锁定已解除");
    }
}
```

### 7.3 预期输出与双轨防护规则

```json
// 1. 密码输错第 1 次失败响应（HTTP 200 + 业务码 401）
{
  "code": 401,
  "msg": "账号或密码错误，剩余重试机会: 4 次",
  "data": null,
  "success": false
}

// 2. GET /sample/satoken/defense/account-status?account=audit_operator_01（连续输错被锁后）
{
  "code": 200,
  "msg": "操作成功",
  "data": {
    "account": "audit_operator_01",
    "locked": true,
    "failureCount": 5,
    "remainRetryCount": 0,
    "lockTime": 900
  },
  "success": true
}

// 3. GET /sample/satoken/defense/ip-status?clientIp=198.51.100.66 与非白名单 IP 触发 ip-max-retry-count 熔断后再次登录尝试
{
  "code": 403,
  "msg": "客户端 IP 连续登录失败次数超限，已被临时锁定",
  "data": null,
  "success": false
}
```

> **多租户防爆破隔离、Fail-Closed 授信代理与原子降级机制**：`LoginFailureLockService` 全量提供 `(tenantId, loginType, account, ...)` 对称重载（含对称紧急解封门面 `unlockAccount` / `unlockIp` / `unlockAll`），通过十进制长度前缀定界编码 `scoped:{len}:{tenantId}|{len}:{loginType}|{len}:{account}` 防止参数碰撞。`sniffClientIp()` 弱桥接复用 `ateng-boot-web` `IpUtil` 授信代理模型（无 Web 依赖时使用内置 `trusted-proxies` 从右向左解析，非授信直连一律忽略 `X-Forwarded-For` 防伪造）；CIDR 校验复用 Core `CidrMatcher` 零 DNS 阻塞；Redis 失败累计采用单 RTT 原子 Lua 脚本；无 Redis 时全面迁移至 Core `ConcurrentLruCache`（单调时钟 + O(1) 有界 LRU，彻底根治满表 Fail-Open DoS）。

---

## 8. 在线会话安全游标监控与精准强退治理 (Online User Governance)

### 场景痛点
运营与安全审计后台需要统计集群在线人数、按账号体系或关键字检索会话设备、IP 与剩余寿命，并按指定 Token、指定设备端或封禁时长进行精确处置，且绝不能因全量拉取会话导致 Redis 阻塞或应用 OOM。

### 8.1 专属 YAML 配置片段

```yaml
ateng:
  boot:
    satoken:
      enabled: true
      token:
        timeout: 24h              # 会话基础有效期
        is-concurrent: true       # 允许同一账号多终端并行在线
      online-session:
        max-scan-limit: 2000                  # 条件/排序分页检索单次最大安全扫描上限 (默认: 2000)
        default-sort-by-login-time-desc: true # 默认按登录时间倒序排列（设 false 回退无过滤快速分页路径）
```

### 8.2 1:1 实战代码（源自 `OnlineSessionController.java`）

```java
@Slf4j
@Validated
@RestController
@RequestMapping("/sample/satoken/online")
@RequiredArgsConstructor
public class OnlineSessionController {

    @GetMapping("/count")
    public Result<Long> getOnlineCount(@RequestParam(value = "loginType", required = false) String loginType) {
        if (loginType != null && !loginType.isBlank()) {
            return Result.success(LoginHelper.getOnlineUserCount(loginType));
        }
        return Result.success(LoginHelper.getOnlineUserCount());
    }

    /**
     * 多维条件分页检索在线会话（支持 tenantId/deviceId 精确筛选、keyword、CIDR IP 网段、默认登录时间倒序与可选置顶）
     */
    @GetMapping("/page")
    public Result<PageResult<OnlineUser>> searchOnlineUserPage(
            @RequestParam(value = "loginType", required = false) String loginType,
            @RequestParam(value = "tenantId", required = false) String tenantId,
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "userId", required = false) String userId,
            @RequestParam(value = "userAccount", required = false) String userAccount,
            @RequestParam(value = "userName", required = false) String userName,
            @RequestParam(value = "loginDevice", required = false) String loginDevice,
            @RequestParam(value = "deviceId", required = false) String deviceId,
            @RequestParam(value = "loginIp", required = false) String loginIp,
            @RequestParam(value = "maxScanLimit", required = false) Integer maxScanLimit,
            @RequestParam(value = "sortByLoginTimeDesc", required = false) Boolean sortByLoginTimeDesc,
            @RequestParam(value = "prioritizeTokenValue", required = false) String prioritizeTokenValue,
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "size", defaultValue = "10") int size) {
        OnlineUserQuery query = OnlineUserQuery.builder()
                .loginType(loginType)
                .tenantId(tenantId)
                .keyword(keyword)
                .userId(userId)
                .userAccount(userAccount)
                .userName(userName)
                .loginDevice(loginDevice)
                .deviceId(deviceId)
                .loginIp(loginIp)
                .maxScanLimit(maxScanLimit)
                .sortByLoginTimeDesc(sortByLoginTimeDesc)
                .prioritizeTokenValue(prioritizeTokenValue)
                .build();
        return Result.success(LoginHelper.searchOnlineUserPage(loginType, query, page, size));
    }

    @GetMapping("/token-info")
    public Result<OnlineUser> getOnlineUserByToken(
            @NotBlank @RequestParam("tokenValue") String tokenValue,
            @RequestParam(value = "loginType", required = false) String loginType) {
        return Result.success(LoginHelper.getOnlineUserByToken(loginType, tokenValue));
    }

    @PostMapping("/kickout-token-for-tenant")
    public Result<Boolean> kickoutByTokenForTenant(
            @NotBlank @RequestParam("tokenValue") String tokenValue,
            @NotBlank @RequestParam("expectedTenantId") String expectedTenantId,
            @RequestParam(value = "loginType", required = false) String loginType) {
        return Result.success(LoginHelper.kickoutByTokenForTenant(loginType, tokenValue, expectedTenantId));
    }

    @PostMapping("/logout-token-for-tenant")
    public Result<Boolean> logoutByTokenValueForTenant(
            @NotBlank @RequestParam("tokenValue") String tokenValue,
            @NotBlank @RequestParam("expectedTenantId") String expectedTenantId,
            @RequestParam(value = "loginType", required = false) String loginType) {
        return Result.success(LoginHelper.logoutByTokenValueForTenant(loginType, tokenValue, expectedTenantId));
    }

    @PostMapping("/kickout-token")
    public Result<Void> kickoutByToken(@NotBlank @RequestParam("tokenValue") String tokenValue) {
        LoginHelper.kickoutByToken(tokenValue);
        return Result.success();
    }

    @PostMapping("/kickout-device")
    public Result<Void> kickoutDevice(@NotBlank @RequestParam("userId") String userId,
                                      @NotBlank @RequestParam("device") String device) {
        LoginHelper.kickoutDevice(userId, device);
        return Result.success();
    }

    @PostMapping("/replaced")
    public Result<Void> replaced(@NotBlank @RequestParam("userId") String userId,
                                 @RequestParam(value = "device", defaultValue = "PC") String device) {
        LoginHelper.replaced(userId, device);
        return Result.success();
    }

    @PostMapping("/disable")
    public Result<String> disableUser(@NotBlank @RequestParam("userId") String userId,
                                      @RequestParam(value = "durationSeconds", defaultValue = "300") long durationSeconds) {
        LoginHelper.disable(userId, Duration.ofSeconds(durationSeconds));
        return Result.success("账号已封禁，时长: " + durationSeconds + " 秒");
    }

    @GetMapping("/restricted-action")
    @SaCheckDisable
    public Result<String> checkRestrictedAction() {
        return Result.success("受限操作调用成功");
    }

    @PostMapping("/disable-level")
    public Result<Integer> disableLevel(
            @NotBlank @RequestParam("userId") String userId,
            @RequestParam(value = "service", defaultValue = "comment") String service,
            @Min(1) @RequestParam(value = "level", defaultValue = "2") int level,
            @RequestParam(value = "durationSeconds", defaultValue = "300") long durationSeconds) {
        LoginHelper.disableLevel(userId, service, level, Duration.ofSeconds(durationSeconds));
        return Result.success(LoginHelper.getDisableLevel(userId, service));
    }

    @PostMapping("/kickout-tenant")
    public Result<Integer> kickoutByTenant(
            @NotBlank @RequestParam("tenantId") String tenantId,
            @RequestParam(value = "loginType", required = false) String loginType) {
        int kicked = (loginType != null && !loginType.isBlank())
                ? LoginHelper.kickoutByTenant(loginType, tenantId)
                : LoginHelper.kickoutByTenant(tenantId);
        return Result.success(kicked);
    }

    @GetMapping("/terminals")
    public Result<Map<String, Object>> getTerminals(
            @NotBlank @RequestParam("userId") String userId,
            @RequestParam(value = "deviceId", required = false) String deviceId) {
        List<SaTerminalInfo> terminals = LoginHelper.getTerminalList(userId);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("online", LoginHelper.isOnline(userId));
        result.put("terminalCount", terminals.size());
        if (deviceId != null && !deviceId.isBlank()) {
            result.put("trustedDevice", LoginHelper.isTrustDeviceId(userId, deviceId));
        }
        return Result.success(result);
    }
}
```

### 8.3 预期输出示例

```json
// GET /sample/satoken/online/page?loginType=login&keyword=admin&page=1&size=10
{
  "code": 200,
  "msg": "操作成功",
  "data": {
    "records": [
      {
        "userId": "10086",
        "userAccount": "admin",
        "userName": "admin",
        "tenantId": "tenant_sz",
        "loginType": "login",
        "tokenValue": "5a9f2d8e-7c41-4c72-9b1f-3d841a8c0e11",
        "loginDevice": "DESKTOP",
        "loginIp": "127.0.0.1",
        "loginTime": 1762992000000,
        "tokenTimeout": 86385,
        "deviceId": "desktop-mac-A01"
      }
    ],
    "total": 1,
    "size": 10,
    "current": 1,
    "pages": 1
  },
  "success": true
}

// 被 kickout 强退后原 Token 访问业务接口
{
  "code": 401,
  "msg": "当前账号已被踢下线",
  "data": null,
  "success": false
}
```

### 8.4 核心机制与生产边界说明

1. **确定性默认倒序与次级平局键**：分页结果默认按 `loginTime` 降序排列，保证最近登录会话优先出现在第 1 页；同毫秒会话以 `tokenValue` 自然升序确定性打破平局；若会话缺失创建时间，`loginTime` 保持 `null`（不伪造当前时间）并稳定置后。
2. **置顶防越权与窗口外兜底**：传入 `prioritizeTokenValue` 时会在分页切片前将其置顶至第 1 页首位（翻页不重复且 `total` 准确），同时严格校验有效性与全部过滤条件（如 `tenantId` / `deviceId` 隔离），跨租户或不符合条件时静默忽略；当目标 Token 恰好落于 `max-scan-limit` 窗口之外时，框架自动执行一次 `O(1)` 直查校验并纳入置顶，裁剪尾部维持上限约束。
3. **终端类型（`loginDevice`）与唯一指纹（`deviceId`）正交关联**：`OnlineUser#deviceId` 仅从 `SaTerminalInfo#getDeviceId()` 提取，未设置或纯空白统一归一化为 `null`（100% 兼容既有 10 参构造器与序列化）；`OnlineUserQuery#deviceId` 纳入 `hasNoFilterCriteria()` 并按 `trim` 后**大小写敏感精确匹配**（与 `kickoutByDeviceId` / `isTrustDeviceId` 语义完全一致），`keyword` 综合搜索保持仅匹配 `userId`/`userAccount`/`userName`/`tokenValue` 4 个字段不混入设备指纹。
4. **单次会话复用消除 N+1 与 Sa-Token 1.46.0 终端/租户治理**：`searchOnlineUserPage` 内部按 `loginId` 复用单次 `SaSession` 读取结果并统一使用 `NotLoginException.ABNORMAL_LIST` 校验有效令牌，大幅压降多端在线用户的 Redis RTT；同时提供 `disableLevel*` / `disablePermanently*`、`getTerminalList*` / `getTerminalInfo*` / `isTrustDeviceId*` / `kickoutByDeviceId*`、`isOnline*` 与 SaaS 应急批量清理 `kickoutByTenant([loginType,] tenantId)`。

---

## 9. 声明式双轨白名单与动态 URL 路径权限管道

### 场景痛点
1. **静态白名单维护割裂与漏保护**：手工在配置文件硬编码放行路径容易在接口改名后遗漏；而整个 Controller 类公开时，偶发的 VIP 或高敏接口缺少快捷“反向收敛”能力；
2. **动态 URL 权限修改需要发版**：运营配置菜单权限映射后，硬编码的 `@SaCheckPermission` 无法运行时热刷新，且多账号体系下的同路径接口需要独立 `loginType` 路由隔离。

### 9.1 专属 YAML 配置片段

```yaml
ateng:
  boot:
    satoken:
      white-list:                 # 全局基础白名单（自动与 interceptor.excludes 及 @Anonymous/SPI 合并去重）
        - "/doc.html"
        - "/v3/api-docs/**"
      interceptor:
        enabled: true             # 是否挂载双轨拦截器 AtengSaTokenInterceptor (默认: true)
        check-login: false        # 严格模式：开启后按 规则 > login-type-routes > 共享探测/primary-login-type 执行登录校验 (默认: false)
        auto-route-annotation-type: true # 是否开启 @SaCheckPermission/@SaCheckRole/@SaCheckLogin/@SaCheckSafe/@SaCheckDisable 及 @SaCheckOr 自动路由 (默认: true)
        login-type-routes:        # 多账号体系路径路由表（最精确 AntPath 优先，同精度先声明优先）
          admin:
            - "/sample/satoken/multi-account/admin/**"
            - "/sample/satoken/governance/admin/**"
          member:
            - "/sample/satoken/multi-account/member/**"
            - "/sample/satoken/governance/member/**"
        shared-login-type-paths:  # 多账号共享路径模式列表（check-login=true 下允许任意有效活跃账号体系探测放行）
          - "/sample/satoken/governance/shared/**"
        path-permissions:         # YAML 静态路径权限规则（复用 PathPermissionRule，DynamicPathPermissionProvider 未命中时回退匹配）
          - path-pattern: "/sample/satoken/governance/shared/enums/**"
            http-method: "GET"
            permissions:
              - "system:enum:list"
            mode: OR
        includes:
          - "/**"
        excludes:
          - "/sample/satoken/auth/login"
```

### 9.2 1:1 实战代码（源自 `PublicPortalController.java`、`SampleWhitelistProvider.java` 与 `SampleDynamicPathPermissionProvider.java`）

```java
// 1. 类级 @Anonymous 声明公开，局部高敏接口使用 @Anonymous(false) 反向收敛保护
@Slf4j
@RestController
@RequestMapping("/sample/satoken/portal")
@Anonymous
@RequiredArgsConstructor
public class PublicPortalController {

    private final SampleDynamicPathPermissionProvider dynamicPathPermissionProvider;

    @GetMapping("/announcement")
    public Result<String> getAnnouncement() {
        return Result.success("【系统公告】双十一全场云原生基础设施 Starter 限时特惠开启！");
    }

    @GetMapping("/products/{productId}")
    public Result<Map<String, Object>> getProductDetail(@PathVariable("productId") String productId) {
        // AnonymousUrlProcessor 启动时自动将 {productId} 转译为 /sample/satoken/portal/products/* 并入白名单
        Map<String, Object> product = new LinkedHashMap<>();
        product.put("productId", productId);
        product.put("title", "Spring Boot 3 企业级微服务开发实战");
        product.put("price", new BigDecimal("99.00"));
        product.put("stock", 500);
        return Result.success(product);
    }

    @GetMapping("/products/{productId}/vip-price")
    @Anonymous(false)
    @SaCheckLogin
    public Result<Map<String, Object>> getVipPrice(@PathVariable("productId") String productId) {
        Map<String, Object> vipPrice = new LinkedHashMap<>();
        vipPrice.put("productId", productId);
        vipPrice.put("originalPrice", new BigDecimal("99.00"));
        vipPrice.put("vipPrice", new BigDecimal("69.00"));
        vipPrice.put("vipDiscount", "70%");
        return Result.success(vipPrice);
    }

    @GetMapping("/categories")
    @Anonymous(false) // 由 SampleWhitelistProvider SPI 动态放行 /sample/satoken/portal/categories/**
    public Result<List<String>> getCategories() {
        return Result.success(List.of("云计算", "中间件", "数据库", "开发框架"));
    }

    @GetMapping("/reports/daily")
    @Anonymous(false) // 拦截器动态匹配管道强制校验 portal:report:view
    public Result<String> getDailyReport() {
        return Result.success("每日运营分析报表数据汇总");
    }

    @PostMapping("/reports/daily")
    @Anonymous(false) // 拦截器动态匹配管道强制校验 portal:report:export
    public Result<String> exportDailyReport() {
        return Result.success("每日运营分析报表导出任务已提交");
    }

    @DeleteMapping("/reports/daily")
    @Anonymous(false) // 拦截器动态匹配管道强制校验 SaMode.AND: portal:report:delete + portal:report:audit
    public Result<String> deleteDailyReport() {
        return Result.success("每日运营历史归档报表已彻底销毁");
    }

    @GetMapping("/reports/unprotected")
    @Anonymous(false)
    public Result<String> getUnprotectedReport() {
        return Result.success("无约束报表数据公开汇总");
    }

    @GetMapping("/rules")
    public Result<List<PathPermissionRule>> getRules() {
        return Result.success(dynamicPathPermissionProvider.getPathPermissionRules());
    }

    @PostMapping("/rules/refresh")
    public Result<Void> refreshRules() {
        dynamicPathPermissionProvider.refresh();
        return Result.success();
    }
}

// 2. 动态白名单扩展 SPI（SampleWhitelistProvider.java）
@Component
public class SampleWhitelistProvider implements SaTokenWhitelistProvider {
    @Override
    public Set<String> getWhitelist() {
        return Set.of("/sample/satoken/portal/categories/**");
    }
}

// 3. 数据库驱动动态路径权限 SPI（SampleDynamicPathPermissionProvider.java）
@Component
public class SampleDynamicPathPermissionProvider implements DynamicPathPermissionProvider {

    private final List<PathPermissionRule> rules = new CopyOnWriteArrayList<>();
    private final ReentrantLock rulesLock = new ReentrantLock();

    public SampleDynamicPathPermissionProvider() {
        initDefaultRules();
    }

    private void initDefaultRules() {
        rules.clear();
        rules.add(PathPermissionRule.of("/sample/satoken/portal/reports/daily", "GET", "portal:report:view"));
        rules.add(PathPermissionRule.of("/sample/satoken/portal/reports/daily", "POST", "portal:report:export"));
        rules.add(PathPermissionRule.of("/sample/satoken/portal/reports/daily", "DELETE", SaMode.AND, "portal:report:delete", "portal:report:audit"));
    }

    @Override
    public List<PathPermissionRule> getPathPermissionRules() {
        return Collections.unmodifiableList(rules);
    }

    public void refresh() {
        rulesLock.lock();
        try {
            initDefaultRules();
        } finally {
            if (rulesLock.isHeldByCurrentThread()) {
                rulesLock.unlock();
            }
        }
    }

    public void addRule(PathPermissionRule rule) {
        if (rule == null) {
            return;
        }
        rulesLock.lock();
        try {
            rules.add(rule);
        } finally {
            if (rulesLock.isHeldByCurrentThread()) {
                rulesLock.unlock();
            }
        }
    }

    public void clearRules() {
        rulesLock.lock();
        try {
            rules.clear();
        } finally {
            if (rulesLock.isHeldByCurrentThread()) {
                rulesLock.unlock();
            }
        }
    }
}
```

### 9.3 预期输出示例

```json
// GET /sample/satoken/portal/rules
{
  "code": 200,
  "msg": "操作成功",
  "data": [
    {
      "pathPattern": "/sample/satoken/portal/reports/daily",
      "httpMethod": "GET",
      "permissions": ["portal:report:view"],
      "mode": "OR"
    },
    {
      "pathPattern": "/sample/satoken/portal/reports/daily",
      "httpMethod": "POST",
      "permissions": ["portal:report:export"],
      "mode": "OR"
    },
    {
      "pathPattern": "/sample/satoken/portal/reports/daily",
      "httpMethod": "DELETE",
      "permissions": ["portal:report:delete", "portal:report:audit"],
      "mode": "AND"
    }
  ],
  "success": true
}

// 无 portal:report:view 权限访问 GET /sample/satoken/portal/reports/daily
{
  "code": 403,
  "msg": "无权访问：缺少所需权限码 [portal:report:view]",
  "data": null,
  "success": false
}
```

> `PathPermissionRule` 同时提供绑定 `loginType` 的工厂重载 `PathPermissionRule.of(pathPattern, httpMethod, loginType, mode, permissions)`，可在多账号系统下精确路由到 `admin` 或 `member` 体系执行权限断言。

### 9.4 无 `type` 注解自动路由、YAML `path-permissions` 与共享路径多账号探测（源自 `TenantAndRouteGovernanceController.java`）

```java
@RestController
@RequestMapping("/sample/satoken/governance")
public class TenantAndRouteGovernanceController {

    /**
     * 会员端订单导出接口（未显式声明注解 type，由 SaTokenAnnotationAutoRouteRegistrar 按路由自动对齐 member 体系）
     */
    @GetMapping("/member/orders/export")
    @SaCheckPermission("member:order:export")
    public Result<GovernanceContextVO> exportMemberOrders() {
        return Result.success(snapshot("member-export"));
    }

    /**
     * 会员端个人主页（未显式声明 @CheckDataOwner type，切面优先读取 SaTokenRouteContextHolder 对齐 member 体系）
     */
    @GetMapping("/member/profile/{userId}")
    @CheckDataOwner(expr = "#userId")
    public Result<GovernanceContextVO> getMemberProfile(@PathVariable("userId") String userId) {
        return Result.success(snapshot("member-profile:" + userId));
    }

    /**
     * 跨端共享枚举字典接口（无方法级注解，由 YAML path-permissions 与 shared-login-type-paths 协同治理）
     */
    @GetMapping("/shared/enums/{dictCode}")
    public Result<GovernanceContextVO> getSharedEnums(@PathVariable("dictCode") String dictCode) {
        return Result.success(snapshot("shared-enum:" + dictCode));
    }
}
```

1. **注解自动路由优先级与懒加载**：开启 `auto-route-annotation-type=true`（默认）时，`SaTokenAnnotationAutoRouteRegistrar` 替换 `@SaCheckPermission`、`@SaCheckRole`、`@SaCheckLogin`、`@SaCheckSafe`、`@SaCheckDisable` 处理器（天然覆盖 `@SaCheckOr`），当注解未写 `type()` 时按 `当前请求路由命中 loginType > primary-login-type > "login"` 解析并通过 `LoginHelper.getStpLogic(resolvedType)` 懒加载。
2. **YAML 静态规则与共享路径防误杀**：`ateng-boot-web` 保持对 `ateng-boot-satoken` 零反向依赖；业务方可通过 YAML `path-permissions` 直接治理框架内置端点（如 `/api/system/enums/**`），并通过 `shared-login-type-paths` 允许 `admin` / `member` 任一活跃登录体系放行共享路径，同时显式命中 `login-type-routes` 的端点严格锁定各自体系、绝不串号。
3. **`@Anonymous` / `@SaIgnore` Method 感知白名单与统一路径防卫**：`AnonymousUrlProcessor` 保留 `@GetMapping`/`@PostMapping` 等 HTTP Method 约束生成 `AnonymousRule`（同路径 `GET @Anonymous` 绝不连带放行 `DELETE`/`PUT`），并双向打通 `@Anonymous`（含 `@Anonymous(false)` 反向收敛）与原生 `@SaIgnore`；使用嵌套花括号深度状态机转译 `{id:[0-9]{1,10}}` 复杂路径并去重启动扫描；`AtengSaTokenInterceptor` 经 `SaTokenPathNormalizer` 统一执行精确 `contextPath` 边界剥离与 `..`/`;`/`\`/`//`/`%2e`/`%2f`/`%5c`/`%00` 遍历拦截，并在 `preHandle` 入口先清历史脏上下文；未命中 `login-type-routes` 的公开端点重置 `SaTokenRouteContextHolder` 为 `null`，全链路上下文在 `afterCompletion` 与异常路径统一清理。

---

## 10. 微服务内部零信任通信与客户端自动透传 (Same-Token)

### 场景痛点
内部微服务之间直接暴露的清算或管理接口若缺乏调用来源证明，绕过网关直连端口将引发重大内网安全漏洞；而要求每次使用 `RestClient` / `RestTemplate` 时人工从 `SaSameUtil` 读取并拼接请求头极易遗漏。

### 10.1 专属 YAML 配置片段

```yaml
ateng:
  boot:
    satoken:
      same-token:
        enabled: true             # 是否启用内部 Same-Token 校验 (默认: true)
        header-name: SA-SAME-TOKEN # 请求头名称 (默认: SA-SAME-TOKEN)
        token-value: "${SAME_TOKEN_SECRET:}" # 可选固定主密钥（留空采用动态轮转凭据；Core CryptoUtil.constantTimeEquals 恒定时间比对）
        previous-token-value: "${SAME_TOKEN_PREV_SECRET:}" # 可选静态双密钥轮换上一代副密钥（平滑切换期与主密钥同时放行）
        auto-inject-client: true  # 自动为 RestClient.Builder 与 RestTemplate 注入 SameTokenClientHttpRequestInterceptor (默认: true)
        client-inject-mode: ALLOWLIST_OR_LOCAL # 出站安全边界模式：ALLOWLIST_OR_LOCAL(默认防外泄) / ALLOWLIST_ONLY / ALL
        client-allowed-hosts:     # 允许自动注入 Same-Token 的目标主机白名单（支持精确域名、*.internal.local 与 CIDR）
          - "*.internal.local"
        global-check: false       # 是否开启全局 HTTP 入站零信任过滤器（SameTokenGlobalFilter.ORDER=+25，早于 ContentCachingFilter）
        excludes:                 # 开启 global-check=true 时默认跳过拦截的 AntPath 白名单
          - "/actuator/**"
          - "/error"
          - "/favicon.ico"
```

### 10.2 1:1 实战代码（源自 `InternalClusterController.java`）

```java
@Slf4j
@RestController
@RequiredArgsConstructor
public class InternalClusterController {

    private final RestClient.Builder restClientBuilder;

    /**
     * 服务端受 @CheckSameToken 零信任保护的内部清算接口
     */
    @GetMapping("/sample/satoken/internal/clearing/voucher")
    @Anonymous
    @CheckSameToken
    public Result<String> getClearingVoucher() {
        return Result.success("清算凭证数据 [CLR-20261108-9988]");
    }

    /**
     * 客户端通过受管 RestClient.Builder 发起跨服务调用（自动透明携带 SA-SAME-TOKEN 请求头）
     */
    @PostMapping("/sample/satoken/internal/call-clearing")
    @Anonymous
    public Result<String> callClearing(@RequestParam(value = "targetUrl", required = false) String targetUrl) {
        String url = (targetUrl != null && !targetUrl.isBlank())
                ? targetUrl
                : "http://localhost:8080/sample/satoken/internal/clearing/voucher";
        try {
            String response = restClientBuilder.build()
                    .get()
                    .uri(url)
                    .retrieve()
                    .body(String.class);
            return Result.success("内部清算远程调用成功，下游返回: " + response);
        } catch (Exception e) {
            log.error("内部清算远程调用异常: ", e);
            return Result.fail("内部调用失败: " + e.getMessage());
        }
    }
}
```

### 10.3 预期输出与生态正交边界

```json
// 未携带有效 SA-SAME-TOKEN 请求头直连 /sample/satoken/internal/clearing/voucher
{
  "code": 403,
  "msg": "微服务内部鉴权凭据无效或已失效",
  "data": null,
  "success": false
}
```

> **出站防泄密边界、平滑轮换与生态协同**：`SameTokenClientHttpRequestInterceptor` 默认采用 `ALLOWLIST_OR_LOCAL` 模式，仅向 `client-allowed-hosts` 白名单、本地环回、RFC1918/ULA 私网 IP、`.svc.cluster.local` 或无点号微服务注册名（如 `order-service`）注入 `SA-SAME-TOKEN`，自动拒绝公网第三方 API 与云元数据地址 `169.254.169.254`；入站 `SameTokenCheckSupport` 支持主/副双密钥平滑轮换与 `ReentrantLock` 并发安全动态刷新并脱敏异常凭据；`SameTokenGlobalFilter` 优先级为 `Ordered.HIGHEST_PRECEDENCE + 25`（位于 Cors/Actuator `+20` 之后、`ContentCachingFilter +30` 之前）。跨服务 OpenFeign / Dubbo / WebFlux 网关协同参见 [ADR-0059](../docs/adr/0059-satoken-hierarchical-cache-multi-account-and-zero-trust-closed-loop-architecture.md) 与 [ADR-0126](../docs/adr/0126-satoken-security-concurrency-lifecycle-and-observability-hardening-architecture.md)。

---

## 11. 身份模拟双维审计与 Spring 原生安全事件总线

### 场景痛点
客服代客排障或系统自动补偿订单时，既需要持久/瞬态以目标用户上下文运行（驱动 MyBatis-Plus 自动填入被模拟人 `createBy`），又必须不可篡改地记录最初真实登录操作人以便风控追溯；同时登录、注销、踢人、封禁与二级认证事件需零侵入地接入 Spring 事件总线。

### 11.1 专属 YAML 配置片段

```yaml
ateng:
  boot:
    satoken:
      enabled: true               # 自动装配 SaTokenEventPublisher（12 类 Spring ApplicationEvent，与自定义 SaTokenListener 零冲突共存）与 SaTokenAsyncContextSnapshotProvider
```

### 11.2 1:1 实战代码（源自 `ImpersonateAuditController.java` 与 `SampleSecurityEventListener.java`）

```java
@Slf4j
@Validated
@RestController
@RequestMapping("/sample/satoken/impersonate")
@RequiredArgsConstructor
public class ImpersonateAuditController {

    private final SaTokenSampleService sampleService;
    private final SampleSecurityEventListener securityEventListener;

    /**
     * 1. 会话级持久身份模拟（switchTo / endSwitch）与双维状态查询
     */
    @PostMapping("/switch")
    public Result<String> switchTo(@NotBlank @RequestParam("targetUserId") String targetUserId) {
        LoginHelper.switchTo(targetUserId);
        return Result.success("会话已切换至目标用户: " + targetUserId);
    }

    @GetMapping("/status")
    public Result<ImpersonateStatusVO> getImpersonateStatus() {
        return Result.success(ImpersonateStatusVO.builder()
                .isRunAs(LoginHelper.isRunAs())
                .currentUserId(LoginHelper.getUserId())         // 当前生效目标用户
                .realUserId(LoginHelper.getRealUserId())       // 始终锁定真实登录人
                .originalUserId(LoginHelper.getOriginalUserId())
                .build());
    }

    @PostMapping("/end-switch")
    public Result<String> endSwitch() {
        LoginHelper.endSwitch();
        return Result.success("已结束会话模拟，恢复原始身份");
    }

    /**
     * 2. 代码块级瞬态身份模拟（runAs，栈式保护并在 finally 中自动还原）
     */
    @PostMapping("/compensate-order")
    public Result<Long> compensateOrder(@NotBlank @RequestParam("targetUserId") String targetUserId,
                                        @NotBlank @RequestParam("orderNo") String orderNo,
                                        @NotNull @DecimalMin("0.01") @RequestParam("amount") BigDecimal amount) {
        Long orderId = LoginHelper.runAs(targetUserId, () -> sampleService.createOrder(orderNo, amount));
        return Result.success(orderId);
    }

    @GetMapping("/events")
    public Result<List<SecurityEventVO>> getSecurityEvents() {
        return Result.success(securityEventListener.getAllEventsList());
    }
}
```

监听全生命周期事件（源自 `SampleSecurityEventListener.java`）：

```java
@Slf4j
@Component
public class SampleSecurityEventListener {

    private final List<SaLoginEvent> loginEvents = new CopyOnWriteArrayList<>();
    private final List<SaKickoutEvent> kickoutEvents = new CopyOnWriteArrayList<>();
    private final List<SecurityEventVO> allEvents = new CopyOnWriteArrayList<>();

    @EventListener
    public void onLogin(SaLoginEvent event) {
        log.info("【安全事件监听】收到用户登录事件: userId={}, token={}", event.getLoginId(), event.getTokenValue());
        loginEvents.add(event);
        allEvents.add(SecurityEventVO.builder()
                .eventType("LOGIN")
                .loginType(event.getLoginType())
                .loginId(String.valueOf(event.getLoginId()))
                .tokenValue(event.getTokenValue())
                .details("用户登录成功")
                .timestamp(LocalDateTime.now())
                .build());
    }

    @EventListener
    public void onLogout(SaLogoutEvent event) {
        log.info("【安全事件监听】收到用户注销事件: userId={}, token={}", event.getLoginId(), event.getTokenValue());
        allEvents.add(SecurityEventVO.builder()
                .eventType("LOGOUT")
                .loginType(event.getLoginType())
                .loginId(String.valueOf(event.getLoginId()))
                .tokenValue(event.getTokenValue())
                .details("用户主动注销")
                .timestamp(LocalDateTime.now())
                .build());
    }

    @EventListener
    public void onKickout(SaKickoutEvent event) {
        log.info("【安全事件监听】收到用户被踢下线事件: userId={}, token={}", event.getLoginId(), event.getTokenValue());
        kickoutEvents.add(event);
        allEvents.add(SecurityEventVO.builder()
                .eventType("KICKOUT")
                .loginType(event.getLoginType())
                .loginId(String.valueOf(event.getLoginId()))
                .tokenValue(event.getTokenValue())
                .details("用户被强制踢下线")
                .timestamp(LocalDateTime.now())
                .build());
    }

    @EventListener
    public void onReplaced(SaReplacedEvent event) {
        log.info("【安全事件监听】收到用户被顶替下线事件: userId={}, token={}", event.getLoginId(), event.getTokenValue());
        allEvents.add(SecurityEventVO.builder()
                .eventType("REPLACED")
                .loginType(event.getLoginType())
                .loginId(String.valueOf(event.getLoginId()))
                .tokenValue(event.getTokenValue())
                .details("用户同端被新登录顶替")
                .timestamp(LocalDateTime.now())
                .build());
    }

    @EventListener
    public void onDisable(SaDisableEvent event) {
        log.info("【安全事件监听】收到账号封禁事件: userId={}, service={}, time={}s",
                event.getLoginId(), event.getService(), event.getDisableTime());
        allEvents.add(SecurityEventVO.builder()
                .eventType("DISABLE")
                .loginType(event.getLoginType())
                .loginId(String.valueOf(event.getLoginId()))
                .details("账号被封禁: service=" + event.getService() + ", duration=" + event.getDisableTime() + "s")
                .timestamp(LocalDateTime.now())
                .build());
    }

    @EventListener
    public void onUntieDisable(SaUntieDisableEvent event) {
        log.info("【安全事件监听】收到账号解封事件: userId={}, service={}", event.getLoginId(), event.getService());
        allEvents.add(SecurityEventVO.builder()
                .eventType("UNTIE_DISABLE")
                .loginType(event.getLoginType())
                .loginId(String.valueOf(event.getLoginId()))
                .details("账号解除封禁: service=" + event.getService())
                .timestamp(LocalDateTime.now())
                .build());
    }

    @EventListener
    public void onOpenSafe(SaOpenSafeEvent event) {
        log.info("【安全事件监听】收到开启二级安全认证事件: service={}, time={}s", event.getService(), event.getSafeTime());
        allEvents.add(SecurityEventVO.builder()
                .eventType("OPEN_SAFE")
                .loginType(event.getLoginType())
                .details("开启二级安全认证: service=" + event.getService() + ", time=" + event.getSafeTime() + "s")
                .timestamp(LocalDateTime.now())
                .build());
    }

    @EventListener
    public void onCloseSafe(SaCloseSafeEvent event) {
        log.info("【安全事件监听】收到关闭二级安全认证事件: service={}", event.getService());
        allEvents.add(SecurityEventVO.builder()
                .eventType("CLOSE_SAFE")
                .loginType(event.getLoginType())
                .details("关闭二级安全认证: service=" + event.getService())
                .timestamp(LocalDateTime.now())
                .build());
    }
}
```

### 11.3 预期输出示例

> **Web 显式栈同步、跨线程穿透与 12 类安全事件生命周期**：
> - `LoginHelper.runAs` 自动嵌套 `UserContextHolder.runWithUser`、`switchTo`/`endSwitch` 同步刷新当前请求显式用户上下文，彻底消除 Web 拦截器预先写入真实操作人导致的遮蔽问题；
> - `SaTokenAsyncContextSnapshotProvider` 自动注册至 Core `AsyncContext`，异步线程池任务透明继承 `SaTokenRouteContextHolder` 与 `RUN_AS_CONTEXT` 双维身份；
> - `SaTokenEventPublisher` 在原 8 类事件基础上补齐 `SaRenewTimeoutEvent`（修正 `loginType`/`tokenValue` 参数顺序）、`SaBeforeLogoutEvent`、`SaBeforeKickoutEvent`、`SaBeforeReplacedEvent` 共 **12 类 Spring 事件**，并对 Token 日志执行头尾掩码、对单个监听器异常执行隔离防中断主流程；容器关闭或上下文切换时由 `SaTokenStaticFacadesLifecycle` 精确摘除并去重静态监听器。

---

## 12. OpenAPI / Knife4j 鉴权弹窗无侵入自动化

### 场景痛点
前后端联调或通过 Swagger / Knife4j 文档调试受保护接口时，手工在每个请求单独填写真实请求头极其繁琐。当仅引入 `springdoc-openapi-starter-webmvc-ui` 时，`SaTokenOpenApiCustomizer` 自动在 OpenAPI Schema 中幂等防重注册全局 Header 鉴权定义；当项目同时引入 `ateng-boot-openapi` 时，本配置类依托 `@ConditionalOnMissingClass` 自动退让，交由 `ateng-boot-openapi` 侧 `SaTokenSecurityCustomizer` 统一管控多 `loginType` / 自定义 `tokenName` 锁头，彻底避免双锁头重复弹窗。

### 12.1 专属 YAML 配置片段

```yaml
ateng:
  boot:
    satoken:
      openapi:
        enabled: true             # 仅独立使用 SpringDoc 时生效；引入 ateng-boot-openapi 时由后者 openapi.satoken.enabled 接管
        token-name: satoken       # 鉴权 Header 名称（未配置时自动回退 sa-token.token-name，兜底 satoken）
```

### 12.2 定制扩展与调用效果

若需多体系文档联动或自定义定制器，可在应用配置中直接观察 `/v3/api-docs` 装配结果或在 `SaTokenOpenApiCustomizerTest` 中验证：

```java
// 自动化装配条件（源自 AtengSaTokenAutoConfiguration.java）
@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(GlobalOpenApiCustomizer.class)
@ConditionalOnMissingClass("io.github.atengk.boot.openapi.autoconfigure.OpenApiAutoConfiguration")
public static class OpenApiConfiguration {

    @Bean
    @ConditionalOnMissingBean(SaTokenOpenApiCustomizer.class)
    @ConditionalOnProperty(prefix = "ateng.boot.satoken.openapi", name = "enabled", havingValue = "true", matchIfMissing = true)
    public SaTokenOpenApiCustomizer saTokenOpenApiCustomizer(SaTokenProperties properties) {
        return new SaTokenOpenApiCustomizer(properties);
    }
}
```

> **独立模式与 `ateng-boot-openapi` 协同升级**：独立使用 SpringDoc 时，当配置 `token.token-name: Authorization` 且 `token.token-prefix: Bearer` 时自动生成标准 HTTP Bearer Scheme；引入 `ateng-boot-openapi` 时由后者独占锁头且 `OperationGovernanceCustomizer` 同步支持 `@Anonymous`（含 `@Anonymous(false)` 反向收敛）、`@CheckDataOwner`、`@CheckSameToken` 与 `@SaCheckSafe` / `@SaCheckDisable` / `@SaCheckOr` 治理契约渲染。

```json
{
  "components": {
    "securitySchemes": {
      "satoken": {
        "type": "apiKey",
        "name": "satoken",
        "in": "header"
      }
    }
  },
  "security": [
    {
      "satoken": []
    }
  ]
}
```

---

## 13. 生产扩展与 SPI 接管指南 (Customization & Extensibility)

| 扩展点 SPI / Bean | 默认实现 | 典型业务接管场景 |
| :--- | :--- | :--- |
| `UserRolePermissionLoader` | `DefaultUserRolePermissionLoader` | 从数据库 RBAC 表实时加载角色、权限码、用户直属权限与 1.46.0 封禁状态回源（`isDisabled`）；重写两参 `(id, loginType)` 与三参 `(userId/roleCode, loginType, tenantId)` 重载实现多账号与多租户隔离查询；DB 回源期间当前线程 `TenantContextHolder` 自动锁定主体归属租户 |
| `SaTokenMetricsRecorder` | `SaTokenMetrics`（存在 `MeterRegistry` 时） / `NOOP` | 自定义低基数安全可观测性指标上报（覆盖认证事件、鉴权拒绝、权限缓存、防爆破、集群同步、挑战令牌 6 大维度） |
| `SaTokenExceptionExclusionMatcher` | 无（按 `@Order` 链式执行） | 动态判定标准协议路径豁免（如 OAuth2 / OIDC 透传交由协议专属异常处理器返回原生 HTTP 400/401） |
| `TenantHeaderSwitchValidator` | 默认格式通过即放行（`@ConditionalOnMissingBean`） | 开启 `tenant.allow-anonymous-header`、命中 `tenant.allow-anonymous-header-paths` 或开启 `tenant.allow-super-admin-switch` 时校验目标 `X-Tenant-Id` 是否存在且启用，返回 `false` 直接 Fail-Fast 403 阻断 |
| `DataPermissionBridge` | `MyBatisPlusDataPermissionBridge`（弱依赖） | 桥接或替换持久层数据权限超管上下文同步逻辑（`setSuperAdmin` / `clear`），无持久层依赖时保持静默安全 |
| `DataOwnerProvider<T>` | `DefaultDataOwnerProvider` | 根据业务主键（如订单 ID、文件 ID）反查真实归属人 `userId`，支持接收 `loginType` 区分多端用户主键空间 |
| `DynamicPathPermissionProvider` | 无（未注册自动跳过） | 从数据库菜单/接口表动态加载 `List<PathPermissionRule>`，支持 `AntPath`、`HTTP Method` 与可选 `loginType` |
| `SaTokenWhitelistProvider` | 无 | 由业务模块或第三方 Starter 动态向 `AtengSaTokenInterceptor` 汇聚公开路由白名单 |
| `SaTokenDao` | `SaTokenRedisDao`（Redis 可用时） | 替换或定制自定义会话持久化引擎（注入 `@Primary` 同类型 Bean 即可平滑覆盖） |
| `LoginHelper.registerStpLogic` | `LoginHelper` 懒加载默认构造 | 预先绑定拥有专属前缀或生命周期策略的自定义 `StpLogic` 实例 |

### 接入自定义数据库权限加载器示例（多账号体系隔离版）

```java
@Component
public class DatabaseUserRolePermissionLoader implements UserRolePermissionLoader {

    @Override
    public List<String> loadRolesByUserId(String userId) {
        return Collections.emptyList();
    }

    @Override
    public List<String> loadRolesByUserId(String userId, String loginType) {
        // 按账号体系（admin / member）分别查询各自角色表，彻底隔离缓存与鉴权空间
        return "admin".equals(loginType) ? queryAdminRoles(userId) : queryMemberRoles(userId);
    }

    @Override
    public List<String> loadPermissionsByRole(String roleCode) {
        return Collections.emptyList();
    }

    @Override
    public List<String> loadPermissionsByRole(String roleCode, String loginType) {
        return "admin".equals(loginType) ? queryAdminRolePerms(roleCode) : queryMemberRolePerms(roleCode);
    }

    @Override
    public List<String> loadPermissionsByRole(String roleCode, String loginType, String tenantId) {
        // 开启 permission-cache.tenant-scoped=true 后可按租户精准查询角色权限
        return queryTenantRolePerms(tenantId, loginType, roleCode);
    }

    @Override
    public List<String> loadRolesByUserId(String userId, String loginType, String tenantId) {
        // userId 已由 CachedStpInterface 自动剥离 {tenantId}_ 前缀；DB 查询期当前线程 TenantContextHolder 已锁定为 tenantId
        return queryTenantUserRoles(tenantId, loginType, userId);
    }

    @Override
    public List<String> loadDirectPermissionsByUserId(String userId, String loginType, String tenantId) {
        return queryTenantUserDirectPerms(tenantId, loginType, userId);
    }
}
```

---

## 14. 生产并发边界、虚拟线程安全、防火墙、指标与异常转译

1. **JDK 21+ 虚拟线程零 Pinning 与确定性生命周期清理**：`LoginHelper`、`PermissionCacheService`、`AtengSaTokenInterceptor`、`SameTokenCheckSupport`、`ChallengeTokenHelper` 与 `AnonymousUrlProcessor` 中全部懒加载与互斥临界区均统一使用 `ReentrantLock` 并在 `isHeldByCurrentThread()` 守卫下于 `finally` 释放；`SaTokenStaticFacadesLifecycle` 实现 `DisposableBean`，容器销毁时精确摘除 `SaTokenEventCenter` 静态监听器、`AsyncContext` 提供者并复位全部静态门面，杜绝多上下文重复触发与内存泄漏；
2. **Redis Cluster 全主节点安全游标扫描与低版本兼容**：`SaTokenRedisDao.searchData` 与 `RedisPermissionCacheAdapter.clearAll` 支持 Redis Cluster 全主节点分片 `SCAN`（`ScanOptions.count(1000)` + `escapeRedisGlob` + 硬上限 `50_000` 防 OOM + 分批非阻塞 `UNLINK`）；`SaTokenRedisDao.update` 缺失键零额外 RTT，并自动检测 Redis `< 6.0` 不支持 `KEEPTTL` 语法异常降级为毫秒级 `PTTL` + `PSETEX`；在线会话检索上限由 `online-session.max-scan-limit`（默认 `2000`）与单页最大 `100` 强约束；
3. **内存降级有界防御防 OOM 与启动期 Fail-Fast**：无 Redis 时，`InMemoryPermissionCacheAdapter` 与 `LoginFailureLockService` 全面复用 Core `ConcurrentLruCache`（单调时钟 + O(1) 有界 `10,000` 防满表 Fail-Open DoS），`ChallengeTokenHelper` 本地有界容量受 `challenge-token.max-local-entries`（默认 `10,000`）约束；`SaTokenProperties` 实现 Spring 原生 `Validator`，在启动绑定期零依赖 Fail-Fast 拦截负超时、非法枚举、CRLF 头注入与非法阈值；
4. **防穿透、防击穿与防雪崩三保险**：`CachedStpInterface` 具备按 Key Single-Flight 合并防击穿、`empty-ttl` 哨兵防穿透（设 `0s` 即关闭，绝不写永久键）、`+10% ~ +20%` 动态随机 Jitter 防雪崩（`TwoLevelCacheManager` 激活时自动跳过外层重复 Jitter）；
5. **Sa-Token 防火墙加固与低基数 Micrometer 指标**：`FirewallProperties` 默认关闭高危 HTTP 方法 `TRACE`/`CONNECT`（`allow-trace-and-connect: false`）并默认脱敏拦截响应（`include-detail: false`，原始明细仅记 WARN 日志），按需支持 `allowed-hosts`、`white-paths`、`black-paths` 与 `banned-percentage`；引入 `micrometer-core` 且存在 `MeterRegistry` 时自动装配 `SaTokenMetrics`（`metrics.enabled=true`），上报 `ateng.satoken.{auth.events,auth.rejections,permission.cache,login.defense,cluster.sync,challenge.token}.total` 6 类严格低基数指标（严禁高基数标签）；
6. **全局异常映射一览 (`SaTokenExceptionHandler` 与 `BusinessException` 协同转译)**：

| 触发异常 / 拦截场景 | 处理处理器 | HTTP 状态码（默认 / `use-http-status=true`） | `Result.code` | 提示语契约示例（日志零明文凭据） |
| :--- | :--- | :--- | :--- | :--- |
| `NotLoginException`（未提供/无效/过期/被顶替/被踢/`TOKEN_FREEZE` 冻结/无前缀） | `SaTokenExceptionHandler` | `200` / `401` | `401` | `"未提供访问凭据 (Token)"` / `"当前会话因长时间未操作已被冻结，请重新登录"` / `"当前账号已被踢下线"` 等 |
| `NotRoleException` / `NotPermissionException` | `SaTokenExceptionHandler` | `200` / `403` | `403` | 默认 `"无权访问：缺少所需角色 [admin]"`；开启 `mask-auth-detail=true` 后脱敏为 `"无权访问：当前账号缺少所需角色"` |
| `NotSafeException` | `SaTokenExceptionHandler` | `200` / `403` | `403` | `"无权访问：当前操作需要二级安全认证"` |
| `DisableServiceException` | `SaTokenExceptionHandler` | `200` / `403` | `403` | 限时封禁：`"当前账号已被封禁，剩余解封时间: 120 秒"`；永久封禁（`-1`）：`"当前账号已被永久封禁"` |
| `NotHttpBasicAuthException` / `NotHttpDigestAuthException` | `SaTokenExceptionHandler` | `200` / `401` | `401` | 自动补齐标准 `WWW-Authenticate: Basic/Digest` 挑战响应头 |
| `TotpAuthException` | `SaTokenExceptionHandler` | `200` / `401` | `401` | `"动态口令 (TOTP) 校验失败"` |
| `ApiDisabledException` / `SameTokenInvalidException` | `SaTokenExceptionHandler` | `200` / `403` | `403` | `"当前接口已被禁用"` / `"微服务内部鉴权凭据无效或已失效"` |
| `FirewallCheckException` / `SaSignException` / 其它 `SaTokenException` | `SaTokenExceptionHandler` / `SaFirewallStrategy` | `200` / `400` | `400` | 防火墙默认返回脱敏 `"非法请求已被安全防火墙拦截"`，签名/其他安全异常返回 `400` |
| `@CheckDataOwner` / `LoginHelper.checkSelf*` / `LoginFailureLockService.checkIpLocked` / 租户请求头校验失败 / 临时令牌反序列化失败 | `ateng-boot-web` `GlobalExceptionHandler`（捕获 `BusinessException`） | `200` / 对齐 Web | `403` / `400` | `"无权访问该资源"` / `"客户端 IP 连续登录失败次数超限，已被临时锁定"` / `"非法租户标识格式"` / `"无权切换或访问目标租户"` |

> **Web 异常协议对齐与标准协议路径豁免**：`SaTokenExceptionHandler` 自动标记 `GlobalExceptionHandler.ERROR_RESPONSE_ATTRIBUTE`、对齐 `TraceFilter.resolveHeaderName` / `resolveTraceId` 动态链路头，并在 `exception-handler.use-http-status` 为空时继承 `ateng.boot.web.exception.use-http-status`；命中 `exception-handler.exclude-paths`（如 `/oauth2/**`）或 `SaTokenExceptionExclusionMatcher` SPI 时向上透传，由 `SaTokenExcludedExceptionResolver` 交由协议专属 `@RestControllerAdvice` 输出标准 HTTP `400`/`401` 协议 JSON。

---

## 15. 全量配置项与默认值参考 (`SaTokenProperties`)

| YAML 全路径 (`ateng.boot.satoken.*`) | Java 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `enabled` | `boolean` | `true` | 模块增强与自动装配总开关 |
| `primary-login-type` | `String` | `"login"` | 多账号共存时主上下文映射体系标识 |
| `super-admin-roles` | `List<String>` | `["admin", "super_admin"]` | 超管判定角色集合（不区分大小写，供 `LoginHelper.isSuperAdmin()` 与租户切换鉴权复用） |
| `super-admin-permissions` | `List<String>` | `["*", "*:*:*"]` | 超管通配符权限集合 |
| `white-list` | `List<String>` | `["/doc.html", "/webjars/**", "/swagger-resources/**", "/v3/api-docs/**", "/favicon.ico", "/actuator/**"]` | 全局静态路由白名单（与 `interceptor.excludes` 合并去重） |
| `token.token-name` | `String` | `null`（回退 `satoken`） | Token 名称（同时作为 Cookie 名、请求头名与存储键前缀） |
| `token.token-prefix` | `String` | `null` | Token 固定提交前缀（如 `Bearer`） |
| `token.timeout` | `Duration` | `24h` | Token 绝对有效期（`-1s` 代表永久有效，双向桥接至 Sa-Token） |
| `token.active-timeout` | `Duration` | `30m` | 活跃空闲超时时长（`<= 0` 关闭） |
| `token.dynamic-active-timeout` | `boolean` | `false` | 是否允许单次登录经 `SaLoginParameter` 覆写独立活跃超时 |
| `token.auto-renew` | `boolean` | `true` | 每次鉴权是否自动刷新最后活跃时间 |
| `token.is-concurrent` | `boolean` | `true` | 是否允许同账号并发多端登录 |
| `token.is-share` | `boolean` | `true` | 同端多次登录是否共用 Token（生产推荐按需设为 `false`） |
| `token.replaced-range` | `String` | `null` | 单端互斥顶下线范围：`CURR_DEVICE_TYPE` / `ALL_DEVICE_TYPE` |
| `token.replaced-login-exit-mode` | `String` | `null` | 单端互斥退出策略：`OLD_DEVICE` / `NEW_DEVICE` |
| `token.max-login-count` | `int` | `12` | 最大并发会话数上限（`-1` 不限） |
| `token.overflow-logout-mode` | `String` | `null` | 超出 `max-login-count` 时的下线方式：`LOGOUT` / `KICKOUT` / `REPLACED` |
| `token.logout-range` | `String` | `null` | 无参 `logout()` 注销范围：`TOKEN` / `ACCOUNT` |
| `token.token-style` | `String` | `"uuid"` | Token 生成算法风格 |
| `token.is-read-body` | `boolean` | `false` | 是否从 URL Query/请求体读取 Token（安全默认加固为 `false` 防 Access Log 泄露） |
| `token.is-read-header` | `boolean` | `true` | 是否从 HTTP Header 读取 Token |
| `token.is-read-cookie` | `boolean` | `true` | 是否从 Cookie 读写 Token |
| `token.is-write-header` | `boolean` | `false` | 登录成功后是否自动将 Token 写入响应头 |
| `token.is-lasting-cookie` | `boolean` | `true` | Cookie 是否为持久 Cookie（`false` 为关闭浏览器即失效的会话 Cookie） |
| `token.allow-login-id-colon` | `boolean` | `false` | 是否允许 `loginId` 包含冒号 |
| `token.is-print` | `Boolean` | `null` | 是否打印 Sa-Token 启动 ASCII Banner |
| `token.same-token-timeout` | `Duration` | `null` | Same-Token 动态轮转有效期（为空沿用默认 `24h`） |
| `token.cookie.domain` | `String` | `null` | Cookie 作用域（多子域共享时配置） |
| `token.cookie.path` | `String` | `null` | Cookie 路径（为空沿用 `/`） |
| `token.cookie.secure` | `boolean` | `false` | 是否仅在 HTTPS 传输 Cookie（生产 HTTPS 强烈建议设为 `true`） |
| `token.cookie.http-only` | `boolean` | `true` | 是否禁止前端 JS 读取 Cookie（安全默认 `true` 防 XSS） |
| `token.cookie.same-site` | `String` | `"Lax"` | 跨站 Cookie 限制级别：`Strict` / `Lax` / `None` |
| `token.cookie.extra-attrs` | `` `Map<String, String>` `` | `{}` | 额外扩展 Cookie 属性（如 `Partitioned`、`Priority`） |
| `interceptor.enabled` | `boolean` | `true` | 是否挂载双轨拦截器与 `@Anonymous` 处理器 |
| `interceptor.check-login` | `boolean` | `false` | 严格全局登录拦截开关（开启后按 `自定义 auth > 规则 loginType > login-type-routes > 共享路径活跃体系探测 > primary-login-type` 校验） |
| `interceptor.auto-route-annotation-type` | `boolean` | `true` | 是否开启 Sa-Token 鉴权注解多账号自动路由（替换默认注解处理器，未显式声明 `type` 时按 `路由命中 loginType > primary-login-type > "login"` 路由） |
| `interceptor.login-type-routes` | `` `Map<String, List<String>>` `` | `{}` | 多账号体系路由映射表（Key 为 `loginType`，Value 为 AntPath 模式列表；最精确路径优先，未开启 `check-login` 时仅作路由与上下文对齐提示） |
| `interceptor.path-permissions` | `` `List<PathPermissionRule>` `` | `[]` | YAML 静态路径权限规则列表（支持 `pathPattern`/`httpMethod`/`permissions`/`mode`/`loginType`；`DynamicPathPermissionProvider` 优先，未命中时回退本配置） |
| `interceptor.shared-login-type-paths` | `List<String>` | `[]` | 多账号共享路径 AntPath 模式列表（未命中显式路由与规则 `loginType` 时，按当前请求活跃登录态探测放行） |
| `interceptor.includes` | `List<String>` | `["/**"]` | 拦截器匹配路径模式 |
| `interceptor.excludes` | `List<String>` | `["/doc.html", "/webjars/**", "/swagger-resources/**", "/v3/api-docs/**", "/favicon.ico", "/actuator/**", "/error", "/*.html", "/*.css", "/*.js"]` | 拦截器排除路径列表（注意：YAML 中显式覆盖该 `List` 时将替换默认集合，建议完整保留或通过 `@Anonymous`/`SaTokenWhitelistProvider` 增量追加） |
| `same-token.enabled` | `boolean` | `true` | 微服务内部 Same-Token 校验开关 |
| `same-token.header-name` | `String` | `"SA-SAME-TOKEN"` | Same-Token 请求头名称 |
| `same-token.token-value` | `String` | `null` | 可选固定主密钥（留空使用动态轮转凭据） |
| `same-token.previous-token-value` | `String` | `null` | 可选静态双密钥轮换上一代副密钥（平滑切换期与主密钥同时被入站恒定时间放行） |
| `same-token.auto-inject-client` | `boolean` | `true` | 是否为受管 HTTP 客户端自动注入拦截器 |
| `same-token.client-inject-mode` | `SameTokenClientInjectMode` | `ALLOWLIST_OR_LOCAL` | 出站自动注入边界模式：`ALLOWLIST_OR_LOCAL`（默认防公网外泄）/ `ALLOWLIST_ONLY` / `ALL` |
| `same-token.client-allowed-hosts` | `` `List<String>` `` | `[]` | 允许出站自动注入 Same-Token 的主机白名单（支持精确域名、通配子域 `*.internal.local` 与 CIDR） |
| `same-token.global-check` | `boolean` | `false` | 是否开启全局 HTTP 入站过滤器 `SameTokenGlobalFilter`（`ORDER=+25`） |
| `same-token.excludes` | `` `List<String>` `` | `["/actuator/**", "/error", "/favicon.ico"]` | 开启全局 HTTP 校验时的 AntPath 白名单排除列表（内置全量路径穿越防卫） |
| `permission-cache.enabled` | `boolean` | `true` | 是否开启权限与角色缓存 |
| `permission-cache.tenant-scoped` | `boolean` | `false` | 是否开启角色权限缓存多租户维度隔离（开启后生成 `ateng:satoken:cache:[<loginType>:]role-perms:<tenantId>:<roleCode>`） |
| `permission-cache.timeout` | `Duration` | `5m` (`300s`) | 权限缓存基础有效期 |
| `permission-cache.empty-ttl` | `Duration` | `60s` | 空集合 `__EMPTY__` 防穿透哨兵有效期（设为 `0s` 禁用空哨兵，杜绝永久键） |
| `cluster-sync.enabled` | `boolean` | `true` | 是否开启 Redis Pub/Sub 集群同步广播 |
| `cluster-sync.channel` | `String` | `"ateng:satoken:cluster-sync"` | Redis Pub/Sub 广播频道名称 |
| `cluster-sync.apply-key-prefix` | `boolean` | `false` | 是否为广播频道叠加 `ateng.boot.redis.key-prefix` 实现多环境共享 Redis 隔离 |
| `login-defense.enabled` | `boolean` | `false` | 是否开启双轨防暴力破解策略 |
| `login-defense.max-retry-count` | `int` | `5` | 账号最大连续失败次数 |
| `login-defense.lock-time` | `Duration` | `15m` | 账号锁定持续时长 |
| `login-defense.window-time` | `Duration` | `15m` | 账号失败计数统计时间窗口 |
| `login-defense.ip-max-retry-count` | `int` | `30` | 客户端 IP 最大连续失败次数 |
| `login-defense.ip-lock-time` | `Duration` | `30m` | 客户端 IP 熔断锁定持续时长 |
| `login-defense.ip-window-time` | `Duration` | `15m` | 客户端 IP 失败计数统计时间窗口 |
| `login-defense.ip-white-list` | `` `List<String>` `` | `["127.0.0.1", "0:0:0:0:0:0:0:1", "::1"]` | IP 防爆破豁免白名单（支持 CIDR） |
| `login-defense.trusted-proxies` | `` `List<String>` `` | `["127.0.0.1", "::1"]` | 授信反向代理 IP/CIDR 列表（Fail-Closed 防 XFF 伪造；引入 `ateng-boot-web` 时优先协同 `IpUtil`） |
| `data-owner.enabled` | `boolean` | `true` | `@CheckDataOwner` 水平越权防御切面开关（`@Order(+180)` + Core `SpelUtil` 只读沙箱） |
| `tenant.header-name` | `String` | `"X-Tenant-Id"` | 匿名租户提示或受控跨租户切换请求头名称 |
| `tenant.allow-anonymous-header` | `boolean` | `false` | 匿名请求未登录时是否全局允许按 `tenant.header-name` 绑定租户上下文 |
| `tenant.allow-anonymous-header-paths` | `` `List<String>` `` | `[]` | 路径级匿名租户头 AntPath 白名单（与 `allow-anonymous-header` 为增量 OR 关系） |
| `tenant.allow-super-admin-switch` | `boolean` | `false` | 是否允许平台超管经由 `TenantHeaderSwitchValidator` 在请求头显式切换租户 |
| `tenant.platform-tenant-ids` | `` `List<String>` `` | `[]` | 有权执行跨租户切换的平台级租户白名单（留空时仅要求超管身份） |
| `online-session.max-scan-limit` | `int` | `2000` | 条件/排序分页检索在线会话单次最大安全扫描采样上限 |
| `online-session.default-sort-by-login-time-desc` | `boolean` | `true` | 在线会话分页查询是否默认按登录时间（`loginTime`）倒序排列 |
| `openapi.enabled` | `boolean` | `true` | OpenAPI / Knife4j 鉴权注入开关（引入 `ateng-boot-openapi` 时自动退让由后者接管） |
| `openapi.token-name` | `String` | `null` | Swagger Header 名称（默认回退 `token.token-name` / Sa-Token 配置） |
| `exception-handler.exclude-paths` | `` `List<String>` `` | `[]` | 异常拦截豁免 AntPath 路径模式列表（命中路径或 SPI 时透传 `SaTokenException`） |
| `exception-handler.mask-auth-detail` | `boolean` | `false` | 是否脱敏隐藏角色/权限拒绝响应中的内部编码（生产高敏建议 `true`） |
| `exception-handler.use-http-status` | `Boolean` | `null` | 是否输出物理 HTTP 4xx 状态码（为空继承 `ateng.boot.web.exception.use-http-status`，兜底 `false`） |
| `firewall.enabled` | `boolean` | `true` | 是否启用 Sa-Token 安全防火墙接管与规则桥接 |
| `firewall.allow-trace-and-connect` | `boolean` | `false` | 是否允许 `TRACE`/`CONNECT` 危险 HTTP 方法（默认禁用防 XST） |
| `firewall.include-detail` | `boolean` | `false` | 防火墙拦截 JSON 响应是否附带异常明细（默认 `false` 脱敏防反射回显） |
| `firewall.allowed-hosts` | `` `List<String>` `` | `[]` | 允许的请求 Host 白名单（非空自动开启 Host Header 注入校验） |
| `firewall.white-paths` | `` `List<String>` `` | `[]` | 防火墙放行白名单路径列表 |
| `firewall.black-paths` | `` `List<String>` `` | `[]` | 防火墙拦截黑名单路径列表 |
| `firewall.banned-percentage` | `boolean` | `false` | 是否禁止路径中出现百分号 `%` |
| `challenge-token.key-prefix` | `String` | `"ateng:satoken:challenge:"` | 挑战令牌 Redis 存储键前缀 |
| `challenge-token.max-local-entries` | `int` | `10000` | 无 Redis 降级时本地挑战令牌最大容量上限 |
| `metrics.enabled` | `boolean` | `true` | 存在 `MeterRegistry` 时是否自动开启低基数 `ateng.satoken.*` 安全指标采集 |

<details>
<summary>点击展开完整生产参考 application.yml 配置模板</summary>

```yaml
sa-token:
  token-name: satoken
  is-read-header: true
  is-read-cookie: false
  is-log: false
  same-token-timeout: 86400

ateng:
  boot:
    satoken:
      enabled: true
      primary-login-type: login
      super-admin-roles:
        - "admin"
        - "super_admin"
      super-admin-permissions:
        - "*"
        - "*:*:*"
      white-list:
        - "/doc.html"
        - "/webjars/**"
        - "/swagger-resources/**"
        - "/v3/api-docs/**"
        - "/favicon.ico"
        - "/actuator/**"
      token:
        timeout: 24h
        active-timeout: 30m
        dynamic-active-timeout: false
        auto-renew: true
        is-concurrent: true
        is-share: true
        max-login-count: 12
        token-style: uuid
        is-read-body: false
        is-read-header: true
        is-read-cookie: true
        is-write-header: false
        is-lasting-cookie: true
        allow-login-id-colon: false
        cookie:
          secure: false
          http-only: true
          same-site: Lax
          extra-attrs: {}
      interceptor:
        enabled: true
        check-login: false
        auto-route-annotation-type: true
        login-type-routes: {}
        path-permissions: []
        shared-login-type-paths: []
        includes:
          - "/**"
        # 注意：YAML 配置 List 会整体覆盖默认排除列表，生产中建议保留以下 10 项基础放行后再追加业务路径
        excludes:
          - "/doc.html"
          - "/webjars/**"
          - "/swagger-resources/**"
          - "/v3/api-docs/**"
          - "/favicon.ico"
          - "/actuator/**"
          - "/error"
          - "/*.html"
          - "/*.css"
          - "/*.js"
          - "/sample/satoken/auth/login"
      same-token:
        enabled: true
        header-name: SA-SAME-TOKEN
        token-value: "${SAME_TOKEN_SECRET:}"
        previous-token-value: "${SAME_TOKEN_PREV_SECRET:}"
        auto-inject-client: true
        client-inject-mode: ALLOWLIST_OR_LOCAL
        client-allowed-hosts: []
        global-check: false
        excludes:
          - "/actuator/**"
          - "/error"
          - "/favicon.ico"
      permission-cache:
        enabled: true
        tenant-scoped: false
        timeout: 5m
        empty-ttl: 60s
      cluster-sync:
        enabled: true
        channel: "ateng:satoken:cluster-sync"
        apply-key-prefix: false
      login-defense:
        enabled: true
        max-retry-count: 5
        lock-time: 15m
        window-time: 15m
        ip-max-retry-count: 30
        ip-lock-time: 30m
        ip-window-time: 15m
        ip-white-list:
          - "127.0.0.1"
          - "0:0:0:0:0:0:0:1"
          - "::1"
        trusted-proxies:
          - "127.0.0.1"
          - "::1"
      data-owner:
        enabled: true
      tenant:
        header-name: "X-Tenant-Id"
        allow-anonymous-header: false
        allow-anonymous-header-paths: []
        allow-super-admin-switch: false
        platform-tenant-ids: []
      online-session:
        max-scan-limit: 2000
        default-sort-by-login-time-desc: true
      openapi:
        enabled: true             # 引入 ateng-boot-openapi 时自动退让由后者接管
        token-name: satoken       # 独立使用 SpringDoc 时的默认锁头 Header 名称
      exception-handler:
        exclude-paths: []         # 可选协议路径豁免 AntPath 列表（如 /oauth2/**、/protocol/**）
        mask-auth-detail: false   # 是否隐藏内部角色/权限编码
        use-http-status: null     # 为空继承 ateng.boot.web.exception.use-http-status
      firewall:
        enabled: true
        allow-trace-and-connect: false
        include-detail: false
        allowed-hosts: []
        white-paths: []
        black-paths: []
        banned-percentage: false
      challenge-token:
        key-prefix: "ateng:satoken:challenge:"
        max-local-entries: 10000
      metrics:
        enabled: true
```

</details>

---

## 16. 架构决策与设计参考

- [Sa-Token 领域模型术语表](./CONTEXT.md)
- [Sample 体验工程与多领域端点一键体验卡](../ateng-boot-samples/ateng-boot-sample-satoken/README.md)
- [ADR-0024: 企业级 Sa-Token 安全鉴权与分布式会话治理架构](../docs/adr/0024-enterprise-satoken-authentication-and-security-architecture.md)
- [ADR-0059: 企业级 Sa-Token 级联两级缓存、多账号体系与微服务零信任全闭环架构决策](../docs/adr/0059-satoken-hierarchical-cache-multi-account-and-zero-trust-closed-loop-architecture.md)
- [ADR-0126: Sa-Token 安全鉴权、并发存储、生命周期与可观测性全面加固架构](../docs/adr/0126-satoken-security-concurrency-lifecycle-and-observability-hardening-architecture.md)
- [ADR-0002: 显式统一响应契约](../docs/adr/0002-explicit-result-contract-no-response-body-advice.md)
- [ADR-0012: 生命周期分离的数据安全模型与内存真明文原则](../docs/adr/0012-lifecycle-separated-data-security.md)
- [ADR-0022: 双核驱动 Redis 基础设施与分布式协同架构](../docs/adr/0022-dual-core-redis-and-distributed-coordination-architecture.md)
- [ADR-0029: 虚拟线程适配与异步任务四维上下文透明穿透架构](../docs/adr/0029-virtual-threads-and-adaptive-async-runtime.md)
