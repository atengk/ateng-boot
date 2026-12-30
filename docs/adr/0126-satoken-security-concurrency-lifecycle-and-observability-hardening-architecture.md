# ADR-0126: Sa-Token 安全鉴权、并发存储、生命周期与可观测性全面加固架构

- **状态 (Status)**: `Accepted`
- **日期 (Date)**: `2026-12-26`
- **关联模块 (Modules)**: `ateng-boot-satoken`、`ateng-boot-openapi`、`ateng-boot-samples/ateng-boot-sample-satoken`（严格守护 `ateng-boot-admin` / `ateng-boot-realtime` / `ateng-boot-oauth2-server` / `ateng-boot-social` / `ateng-boot-storage` / `ateng-boot-sample-smoke-test` 跨模块契约，零修改 `ateng-boot-core`）
- **演进溯源 (Extends / Relates to)**: 全面深化 [ADR-0024](./0024-enterprise-satoken-authentication-and-security-architecture.md) 与 [ADR-0059](./0059-satoken-hierarchical-cache-multi-account-and-zero-trust-closed-loop-architecture.md)，对标 [ADR-0122](./0122-core-security-concurrency-and-reliability-hardening-architecture.md)、[ADR-0123](./0123-web-security-concurrency-protocol-and-governance-hardening-architecture.md)、[ADR-0124](./0124-mybatis-plus-security-concurrency-dialect-and-governance-hardening-architecture.md) 与 [ADR-0125](./0125-redis-security-serialization-concurrency-cache-and-messaging-hardening-architecture.md)。

---

## 1. 背景与痛点 (Context)

`ateng-boot-satoken` 是全框架的统一认证鉴权、多账号隔离、多租户上下文贯通与微服务零信任内网安全底座，被 `ateng-boot-all` 全家桶聚合透传，并与 `admin`、`realtime`、`oauth2-server`、`openapi`、`social`、`storage` 等 6 个核心模块深度协同。结合 Sa-Token `1.46.0` 官方源码、全量 63 个主干文件、全仓跨模块交叉调用链及 `local` 真实 Redis 联调日志进行逐行审计，系统性暴露出以下高危漏洞与工程缺口：

1. **权限真源失真与鉴权绕过风险**：
   - `LoginUser.getRoles()` / `getPermissions()` 恒返回非空 `Collections.emptySet()`，导致 `LoginHelper.getRoles` / `getPermissions` 回退 `StpUtil.getRoleList()` / `getPermissionList()` 成为死代码；使用 `UserRolePermissionLoader` + `CachedStpInterface` 的数据库 RBAC 场景下 `LoginHelper.getRoles` / `isSuperAdmin` 返回空集，撤权并刷新缓存后仍读登录时旧快照（权限撤回绕过）；`hasPermission` 仅做精确 `Set.contains()` 不支持 Sa-Token 通配符（`user:*`），`isSuperAdmin` 角色匹配大小写敏感；
   - `AnonymousUrlProcessor.scanAnonymousUrls()` 丢弃了 `RequestMappingInfo` 的 HTTP Method 条件，导致 `@Anonymous @GetMapping("/items/{id}")` 连带放行同路径 `DELETE`/`PUT`（RESTful 跨方法越权绕过）；`@Anonymous` 与 Sa-Token 原生 `@SaIgnore` 在拦截器与 AOP 两侧双向割裂；`AtengSaTokenInterceptor` 仅在匿名租户头路径做了遍历校验，白名单/路由/动态规则入口缺失统一路径规范化与遍历拦截；
   - `SaCheckDataOwnerAspect` 使用无沙箱 `StandardEvaluationContext` 与无界 `ConcurrentHashMap`，存在 SpEL 注入与 DoS 风险；`@CheckSameToken`、`SaAroundAnnotationPointcutAdvisor` 与 `@CheckDataOwner` 均无显式 `@Order`，落在 `@RateLimiter (+200)` / `@Idempotent (+300)` / `@DistributedLock (+400)` / `@OperateLog (+500)` 之后；`sa-token-spring-aop` 切面未解析 JDK 动态代理真实实现方法，且不支持 Spring 组合元注解（`@AliasFor`）。
2. **防爆破、零信任出站与防火墙安全缺口**：
   - `LoginFailureLockService` 无条件信任 `X-Forwarded-For` / `Proxy-Client-IP` 等 6 个可伪造代理头（绕过 Web `IpUtil` 授信代理 Fail-Closed 防伪造模型），手写 `matchCidr` 存在 DNS 阻塞风险，单机降级满 10,000 条直接返回 `maxRetry`（Fail-Open 逃逸 DoS）并使用易受 NTP 跳变影响的墙上时钟，Redis 侧非原子多 RTT 写，且缺失对称的 `unlockAccount` / `unlockAll`；
   - `SameTokenClientHttpRequestInterceptor` 在 `auto-inject-client=true` 默认配置下将 `SA-SAME-TOKEN` 注入全部出站 `RestClient`/`RestTemplate` 请求，向公网第三方 API / Webhook 泄露内网零信任密钥；`SameTokenGlobalFilter.ORDER (+50)` 与 `SlowRequestFilter (+50)` 撞车且晚于 `ContentCachingFilter (+30)`，且缺失静态双密钥平滑轮换与 `SaSameTemplate` 并发刷新保护；
   - `TokenProperties` 仅桥接 Sa-Token `1.46.0` 38 项配置中的 6 项，完全裸奔 `isReadBody=true`（URL `?satoken=` 泄露且优先级高于 Header）与 `SaCookieConfig`（`httpOnly=false`/`sameSite=null`）；`SaFirewallStrategy` 默认放行 `TRACE`/`CONNECT` 危险方法且回显攻击者原始恶意 URI。
3. **生命周期泄漏、上下文遮蔽与分布式缓存/存储隐患**：
   - `AtengSaTokenAutoConfiguration` 对 `SaTokenEventPublisher` 使用 `@ConditionalOnMissingBean(SaTokenListener.class)`，导致任何自定义 `SaTokenListener`（如 `RealtimeSaTokenListener`）都会静默误杀全部 Spring 安全事件与集群同步；同时容器销毁期从未从 `SaTokenEventCenter.listenerList` 静态列表移除 `SaTokenEventPublisher`，多上下文运行期实锤触发 **3 倍重复事件与死容器内存泄漏**；`doRenewTimeout` 形参 `loginType` 与 `tokenValue` 写反并打印明文 Token；
   - `LoginHelper.runAs` / `switchTo` 未同步更新 `UserContextHolder` 显式栈，在真实 Web 请求中被拦截器 `UserContextHolder.set(userId)` 遮蔽；`SaTokenCurrentUserProvider` / `SaTokenCurrentTenantProvider` 未优先读取 `SaTokenRouteContextHolder`；`SaTokenRouteContextHolder` 与 `RUN_AS_CONTEXT` 未接入 Core `AsyncContextSnapshotProvider`；
   - `SaTokenRedisDao.searchData` 与 `RedisPermissionCacheAdapter.clearAll` 在 Redis Cluster 下仅扫单分片、无上限拉入 `HashSet`（OOM 风险）且用阻塞 `DELETE`；`SaTokenRedisDao.update` 对不存在键多打一次 `TTL` RTT 却未捕获 Redis `< 6.0` 不支持 `KEEPTTL` 的语法异常；`CachedStpInterface` 缺少按 Key Single-Flight 合并，且 `empty-ttl <= 0` 会向 Redis 写入永久 `__EMPTY__` 键；`TwoLevelCache` 与 `SaTokenClusterBroadcaster` 并存时触发双重 Pub/Sub 广播与双重 Jitter；`SaTokenClusterSyncListener` 在注销/踢人后因会话已删丢失 `tenantId` 且不清理本机缓存；多 `TaskExecutor` Bean 场景下 `taskExecutorProvider.getIfAvailable()` 抛出 `NoUniqueBeanDefinitionException`。
4. **异常处理、原生能力与可观测性缺口**：
   - `DisableServiceException` 把剩余封禁秒数误拼为 `"当前账号已被封禁至 900"`；`TOKEN_FREEZE (-6)` 文案失准；漏映射 `NotHttpBasicAuthException`/`NotHttpDigestAuthException`/`TotpAuthException`/`ApiDisabledException`/`FirewallCheckException`/`SaSignException`；告警日志打印 `NotLoginException`/`SameTokenInvalidException` 明文凭据；未对齐 Web ADR-0123 的动态 `TraceFilter` 头、可选 `use-http-status` 与 `ERROR_RESPONSE_ATTRIBUTE`；
   - `SaTokenProperties` 缺少 Spring 原生 `Validator` 启动期校验；缺少可选低基数 Micrometer 指标体系；`LoginHelper` 缺少 Sa-Token `1.46.0` 阶梯封禁、终端与可信设备治理、活跃超时控制及 SaaS 租户强退 API；`ateng-boot-openapi` 的 `OperationGovernanceCustomizer` 尚未识别 `@Anonymous` / `@CheckDataOwner` / `@CheckSameToken`。

---

## 2. 决策内容与落地设计 (Decision)

### 2.1 全链路纵深安全防御序与统一路径规范化

```mermaid
flowchart LR
    subgraph FilterChain["Servlet 过滤器纵深序"]
        F0["-104 SaTokenContext<br/>-102 SaFirewall<br/>(禁 TRACE/CONNECT + 响应脱敏)"] --> F1["+0 TraceFilter<br/>+5 SecurityHeaders<br/>+10 IpAccessControl<br/>+20 Cors / Actuator"]
        F1 --> F2["+25 SameTokenGlobalFilter<br/>(精确 contextPath + 双密钥轮换)"]
        F2 --> F3["+30 ContentCaching<br/>+40 PayloadLog<br/>+50 SlowRequest"]
    end

    subgraph Interceptor["MVC 拦截器 (AtengSaTokenInterceptor)"]
        I1["SaTokenPathNormalizer<br/>统一归一化 + 遍历 Fail-Closed"] --> I2["Method 感知 @Anonymous/@SaIgnore<br/>+ 静态/SPI 白名单"]
        I2 --> I3["多账号路由 + 动态/YAML 规则<br/>+ 四维上下文清空/绑定 + DataPermissionBridge"]
    end

    subgraph AopChain["AOP 安全切面确定性序（早于流量与日志切面）"]
        A1["+120 @CheckSameToken"] --> A2["+160 SaAroundAnnotation<br/>(JDK 代理修复 + Spring 元注解)"]
        A2 --> A3["+180 @CheckDataOwner<br/>(Core SpelUtil 沙箱)"]
        A3 --> A4["+200 @RateLimiter<br/>+300 @Idempotent<br/>+500 @OperateLog"]
    end

    FilterChain --> Interceptor --> AopChain
```

- **权限权威真源收敛 (`LoginHelper`)**：`getRoles`/`getPermissions`/`hasRole`/`hasPermission`/`isSuperAdmin` 统一以 `StpLogic` / `StpInterface`（受 `CachedStpInterface` 两级缓存保护）作为唯一权威真源，彻底消除登录快照滞后引发的撤权绕过；`hasRole` / `hasPermission` 委托 Sa-Token 通配符匹配语义；`super-admin-roles` 改为大小写不敏感匹配；纯会话嵌入场景经 `DefaultUserRolePermissionLoader` / `DefaultStpInterface` 透明回落读取 `LoginUser`，原始登录快照仍可通过 `getLoginUser().getRoles()` 读取。
- **统一路径规范化 (`SaTokenPathNormalizer`) 与 Method 感知白名单**：收敛 `AtengSaTokenInterceptor`、`SameTokenGlobalFilter`、`SaTokenExceptionHandler` 三处路径归一化、精确 `contextPath` 边界剥离（`uri.equals(ctx) || uri.startsWith(ctx + "/")`）与全量遍历段防卫（`..`、`;`、`\`、`%2e`/`%2f`/`%5c`/`%25`）；`AnonymousUrlProcessor` 引入 HTTP Method 感知规则集合，仅放行标注注解的实际 HTTP 方法（无显式 Method 放行全方法），保持静态 YAML 与 `SaTokenWhitelistProvider` 全方法向后兼容，并双向打通 `@Anonymous`（支持 `@Anonymous(false)` 反向收敛）与原生 `@SaIgnore`；改用嵌套花括号深度状态机转译复杂正则路径并去重启动扫描。
- **AOP 安全沙箱与元注解增强**：`SaCheckDataOwnerAspect` 全面迁移至 Core `SpelUtil`（只读沙箱 + 有界 `ConcurrentLruCache`）并定序 `+180`；`SaCheckSameTokenAspect` 定序 `+120`；通过基础设施级 `BeanPostProcessor` 非侵入加固 `SaAroundAnnotationPointcutAdvisor`（定序 `+160`、`AopUtils.getMostSpecificMethod` 修复 JDK 动态代理、切点与 `SaAnnotationStrategy.instance.getAnnotation` 全面接入 Spring `AnnotatedElementUtils` 组合元注解支持）。
- **Same-Token 零信任全闭环**：`SameTokenGlobalFilter` 调序至 `+25`；`SameTokenCheckSupport` 新增 `previous-token-value` 双密钥平滑轮换、统一复用 Core `CryptoUtil.constantTimeEquals`、封装高并发防踩踏动态刷新并脱敏异常日志；`SameTokenClientHttpRequestInterceptor` 新增 `client-inject-mode`（`ALLOWLIST_OR_LOCAL` 默认仅放行 `client-allowed-hosts` + 本地环回 + 私网 IP + 无点号内网服务名，阻断向公网第三方域名外泄，支持 `ALLOWLIST_ONLY` 与 `ALL` 逃生模式）。

### 2.2 Sa-Token `1.46.0` 安全配置基线、防火墙、生命周期与异常处理

- **强类型配置全量桥接与启动期 `Validator` (`SaTokenProperties`)**：
  - 扩展 `TokenProperties` 与嵌套 `CookieProperties`，全量桥接 Sa-Token `1.46.0` 核心参数（`tokenName`/`tokenPrefix`/`isReadBody`/`isReadHeader`/`isReadCookie`/`isWriteHeader`/`isLastingCookie`/`dynamicActiveTimeout`/`autoRenew`/`replacedRange`/`replacedLoginExitMode`/`overflowLogoutMode`/`logoutRange`/`allowLoginIdColon`/`isPrint`/`sameTokenTimeout` 及 `cookie.{domain,path,httpOnly,secure,sameSite,extraAttrs}`）；保持既有 6 项与 `isReadCookie=true` 兼容，默认加固 `token.is-read-body=false`、`cookie.http-only=true`、`cookie.same-site=Lax`（所有字段均尊重显式 `sa-token.*` 优先覆盖）；
  - 新增 `FirewallProperties`（默认 `allow-trace-and-connect=false` 禁 `TRACE`/`CONNECT`、`include-detail=false` 响应脱敏，支持 `allowed-hosts`、`white-paths`、`black-paths`、`banned-percentage`）、`ChallengeTokenProperties` 与 `MetricsProperties`；
  - `SaTokenProperties` 实现纯 Spring 原生 `org.springframework.validation.Validator`，在绑定期零依赖 Fail-Fast 拦截负超时、非法阈值、CRLF 头注入与危险配置。
- **确定性生命周期与事件总线闭环**：
  - `SaTokenEventPublisher` 条件装配修正为 `@ConditionalOnMissingBean(SaTokenEventPublisher.class)`，彻底解除对 `ateng-boot-realtime` 等自定义 `SaTokenListener` 的静默误杀；修正 `doRenewTimeout` 参数顺序并脱敏日志；补齐 `SaRenewTimeoutEvent`、`SaBeforeLogoutEvent`、`SaBeforeKickoutEvent`、`SaBeforeReplacedEvent` 与单事件发布异常隔离；
  - 新增 `SaTokenStaticFacadesLifecycle`（`DisposableBean`），在容器销毁时确定性调用 `SaTokenEventCenter.removeListener(publisher)` 彻底根治多上下文重复事件与内存泄漏，并对称复位 `UserContextHolder`/`TenantContextHolder`/`LoginHelper`/`SaTokenAnnotationAutoRouteRegistrar`/`SaAnnotationStrategy`/`SaFirewallStrategy`/`SaTokenMetricsRecorder`。
- **异常契约对齐与日志脱敏 (`SaTokenExceptionHandler`)**：修复 `DisableServiceException` 剩余秒数/永久封禁语义与 `TOKEN_FREEZE (-6)` 提示；补齐 `NotHttpBasicAuthException` / `NotHttpDigestAuthException`（规范输出 401 + `WWW-Authenticate`）、`TotpAuthException`、`ApiDisabledException`、`FirewallCheckException`、`SaSignException` 细分处理；日志严格脱敏 `NotLoginException`/`SameTokenInvalidException` 凭据；新增 `mask-auth-detail`（默认 `false` 保兼容）与 `use-http-status`（默认继承 `ateng.boot.web.exception.use-http-status`，同步对齐 `TraceFilter.resolveHeaderName` / `resolveTraceId` 与 `GlobalExceptionHandler.ERROR_RESPONSE_ATTRIBUTE`）。

### 2.3 并发存储、缓存协同、上下文透传、防爆破与可观测性

- **防爆破加固 (`LoginFailureLockService`)**：客户端 IP 弱桥接复用 Web `IpUtil` Fail-Closed 授信代理模型（无 Web 依赖时使用可配置 `trusted-proxies` Fail-Closed）；CIDR 复用 Core `CidrMatcher`；单机降级容器全面迁移至 Core `ConcurrentLruCache`（单调时钟 + O(1) LRU 根治满表 Fail-Open DoS）；Redis 失败累计与窗口锁定收敛为单 RTT 原子 Lua 脚本；补齐对称门面 `unlockAccount` / `unlockAll`。
- **分布式 DAO 与两级权限缓存加固 (`SaTokenRedisDao` / `CachedStpInterface` / `PermissionCacheService` / `SaTokenCluster*`)**：
  - `SaTokenRedisDao.searchData` 与 `RedisPermissionCacheAdapter.clearAll` 支持 Redis Cluster 全主节点分片遍历、硬上限防 OOM、glob 通配符转义与分批非阻塞 `UNLINK`；`SaTokenRedisDao.update` 仅捕获 Redis `< 6.0` 不支持 `KEEPTTL` 异常时切换毫秒级回退并缓存降级态，不再对不存在键发起冗余 `TTL` RTT；
  - `CachedStpInterface` 新增按 Key Single-Flight 合并防击穿、`empty-ttl <= 0` 禁用空哨兵（杜绝永久 `__EMPTY__` 键）、桥接 `UserRolePermissionLoader.isDisabled`（1.46.0 封禁 DB 回源）；`TwoLevelPermissionCacheAdapter` 激活时自动消除双重 Pub/Sub 广播与双重 Jitter；`RedisPermissionCacheAdapter` 局部 L1 按 L2 剩余 `PTTL` 裁剪；`InMemoryPermissionCacheAdapter` 迁移至 Core `ConcurrentLruCache`；
  - `SaTokenClusterSyncListener` 借助 `SaBefore*Event` 预先捕获会话 `tenantId`，在注销/踢人/封禁时同步清理本机缓存并广播准确租户键；`cluster-sync.apply-key-prefix`（默认 `false` 保兼容）支持多环境共享 Redis 频道隔离；`RedisMessageListenerContainer` 采用专用有界守护线程池，彻底消除多 `TaskExecutor` 启动崩溃与野线程。
- **上下文贯通、令牌原语、原生 API 补齐与低基数指标**：
  - `LoginHelper.runAs` 同步嵌套 `UserContextHolder.runWithUser`，`switchTo`/`endSwitch` 同步刷新当前请求显式用户上下文；`SaTokenCurrentUserProvider`/`SaTokenCurrentTenantProvider` 优先感知 `SaTokenRouteContextHolder`；新增 `SaTokenAsyncContextSnapshotProvider` 将 `SaTokenRouteContextHolder` 与 `RUN_AS_CONTEXT` 纳入 Core `AsyncContext` 全链路透传；`AtengSaTokenInterceptor.preHandle` 入口先清历史脏上下文；
  - `LoginHelper` 修复 `login()` 使 `SaLoginEvent` 监听器可读 `LoginUser`、全量收口 `parseCompositeLoginId`、校验 `openSafe`/`disable` 非法 `<= 0` 时长、改用 `NotLoginException.ABNORMAL_LIST` 校验有效会话、消除 `searchOnlineUserPage` N+1 Redis RTT（并在 `OnlineUser` / `OnlineUserQuery` 增量暴露可选终端设备唯一指纹 `deviceId`：与设备类型 `loginDevice` 语义分离，仅提取 `SaTerminalInfo#getDeviceId()` 且空白归一化为 `null`，按 `trim` 后大小写敏感精确过滤且不混入 `keyword` 模糊检索，同步保留既有全参构造器重载向后兼容），并补齐 1.46.0 高价值 API（阶梯封禁 `disableLevel*` / `disablePermanently`、终端与可信设备 `getTerminalList`/`getTerminalInfo`/`getLoginDeviceId`/`isTrustDeviceId`/`kickoutByDeviceId`/`logout(SaLogoutParameter)`/`replacedByTokenValue`/`isOnline`/`getTokenInfo`、活跃超时 `updateLastActiveToNow`/`checkActiveTimeout`/`isFreeze`/`getTokenActiveTimeout`/`getTokenLastActiveTime`/`getSafeTime` 与 SaaS 租户强退 `kickoutByTenant`）；TOTP 明确归属 `ateng-boot-mfa` 保持模块正交；
  - `TempTokenHelper` 与 `ChallengeTokenHelper` 补齐 `TypeReference<T>` 重载、`ChallengeTokenHelper` 切换单调时钟 + Core `RandomUtil` + 配置化 + `extendTtl`；`SaTokenOpenApiCustomizer` 适配 `tokenPrefix`；`ateng-boot-openapi` `OperationGovernanceCustomizer` 同步识别 `@Anonymous`（含 `@Anonymous(false)` 反向收敛）、`@CheckDataOwner` 与 `@CheckSameToken`；
  - 引入可选零强依赖 `micrometer-core` 与 `SaTokenMetricsRecorder` / `SaTokenMetrics` / `SaTokenMetricsConfiguration`，上报 `ateng.satoken.*` 6 类严格低基数指标（仅限归一化 `login_type`/`event`/`reason`/`tier`/`dimension`/`outcome` 标签，严禁 `userId`/`token`/`tenantId`/`ip`）。

---

## 3. 后果与权衡 (Consequences & Trade-offs)

### 正向收益
1. **安全红线全面闭环**：根治 RBAC 撤权绕过、RESTful 跨方法白名单绕过、XFF 伪造绕过防爆破、SpEL 无沙箱注入、Same-Token 外网泄露、URL Query Token 泄露、Cookie 缺 `HttpOnly`/`SameSite`、`TRACE`/`CONNECT` 放行与日志明文凭据外泄；
2. **并发韧性与多上下文稳定性跃升**：根治 `SaTokenEventCenter` 静态监听器内存泄漏与重复触发、多 `TaskExecutor` 启动崩溃、Cluster 单分片漏扫/OOM、缓存击穿与永久 `__EMPTY__` 哨兵、以及 `runAs` 被 Web 拦截器显式栈遮蔽；
3. **100% 跨模块契约兼容与全栈协同**：完整保留 `admin`、`realtime`、`oauth2-server`、`openapi`、`social`、`storage` 与 `sample-smoke-test` 全部公共契约，同时打通 `openapi` 文档注解内省与 Web/Redis/Core 最新加固基线。

### 妥协与迁移注意事项
1. **权限真源收敛**：`LoginHelper.getRoles`/`getPermissions`/`isSuperAdmin` 不再直接返回登录期 `LoginUser` 旧快照，而是统一委托 `StpLogic`/`StpInterface`；使用纯会话内嵌角色的存量应用由 `DefaultUserRolePermissionLoader` 透明兼容，仅在单元测试中静态 Mock `StpUtil` 时需同步 stub `getRoleList()`/`getPermissionList()`（或读取 `getLoginUser().getRoles()`）。
2. **默认安全收紧与兼容逃生**：
   - `token.is-read-body` 默认加固为 `false`（禁止 URL Query `?satoken=` 传参），历史强依赖 Query 传 Token 的旧客户端可显式配置 `ateng.boot.satoken.token.is-read-body: true` 或 `sa-token.is-read-body: true`；
   - `token.cookie.http-only` 默认 `true`、`same-site` 默认 `Lax`（如需兼容旧前端 JS 读 Cookie 或跨站三方 Cookie 可显式覆盖）；
   - `same-token.client-inject-mode` 默认 `ALLOWLIST_OR_LOCAL`（仅放行白名单/环回/私网/内网服务名），若确需向非私网自定义域名注入内部凭据，将其加入 `same-token.client-allowed-hosts` 或显式设置 `ALL`；
   - `firewall.allow-trace-and-connect` 默认 `false`、`firewall.include-detail` 默认 `false`（按需可通过 YAML 恢复）。
3. **跨模块职责正交**：Sa-Token `1.46.0` 内置的 `SaTotpTemplate` 不在 `ateng-boot-satoken` 中重复封装，多因素认证统一收敛于专职模块 `ateng-boot-mfa`。
