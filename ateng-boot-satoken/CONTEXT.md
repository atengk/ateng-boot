# Sa-Token Context

`ateng-boot-satoken` 是面向企业级分布式应用与微服务架构的高性能、生产就绪型安全鉴权与分布式会话治理 Starter，基于 Sa-Token `1.46.0` 深度自适应构建，坚持显式契约、零 `@class` 冗余、双轨拦截防御、两级权限缓存、水平越权防御、声明式动态白名单、双维身份模拟、集群即时同步与登录防暴力破解。

## Language

**AtengSaTokenInterceptor**:
企业级双轨路由拦截器，经 `SaTokenPathNormalizer` 统一执行路径规范化、精确 `contextPath` 边界剥离与遍历段 Fail-Closed 防卫；深度承接 HTTP Method 感知 `@Anonymous` / `@SaIgnore` 注解白名单与静态 YAML / `SaTokenWhitelistProvider` 全方法路径白名单（统一经由 `isWhitelisted` 短路放行，确保全量路径纳入拦截生命周期闭环），支持 `check-login=true` 严格模式下的多账号体系按路径路由（`interceptor.login-type-routes` 最精确 AntPath 优先）、多账号共享路径活跃体系探测（`interceptor.shared-login-type-paths`）与 `primary-login-type` 兜底校验，支持 YAML 静态路径权限规则（`interceptor.path-permissions`）优先回退 `DynamicPathPermissionProvider`；负责全链路请求级安全上下文生命周期管理：在 `preHandle` 入口先清空历史脏 `UserContextHolder`/`TenantContextHolder`，再写入命中路由 `loginType`（`SaTokenRouteContextHolder`）、同步 `UserContextHolder`、执行安全可控的 `X-Tenant-Id` 请求头解析（普通用户严格锁定会话租户，平台超管受控切换与匿名请求头解析均经格式校验与 `TenantHeaderSwitchValidator` SPI 门禁），并弱依赖同步 `DataPermissionBridge` 超管标记，在 `afterCompletion` 与异常退出路径确定性清空全部线程上下文，杜绝容器线程池复用串染。
_Avoid_: SaRouteInterceptor, SecurityFilter, AuthInterceptor

**SaTokenPathNormalizer**:
统一 Servlet 路径归一化、精确 `contextPath` 边界剥离（防 `/app` 误截 `/application`）与全量目录遍历/编码绕过（`..`、`;`、`\`、`%2e`/`%2f`/`%5c`/`%25`）Fail-Closed 拦截工具，被 `AtengSaTokenInterceptor`、`SameTokenGlobalFilter` 与 `SaTokenExceptionHandler` 三处共享复用。
_Avoid_: PathCleanUtil, UriNormalizer, RouteSanitizer

**SaTokenAsyncContextSnapshotProvider**:
实现 Core `AsyncContextSnapshotProvider` SPI 的异步上下文透传提供者，在受管线程池执行 `@Async` / `AsyncContext.runAsync(...)` 期间自动捕获、应用并 `finally` 还原 `SaTokenRouteContextHolder` 与 `LoginHelper` 瞬态 `RunAs` 上下文（不透传易失效的 Servlet `HttpServletRequest`）。
_Avoid_: SaAsyncDecorator, AuthThreadPropagator

**SaTokenRouteContextHolder**:
当前 Web 请求命中的多账号路由体系（`loginType`）线程上下文持有者，由 `AtengSaTokenInterceptor` 在 `preHandle`（含白名单分支）写入并在 `afterCompletion` 与异常路径确定性清理，驱动无 `type` 注解及 `@CheckDataOwner` 在同一请求链路下自动对齐对应账号体系。
_Avoid_: LoginTypeThreadLocal, RequestAuthContext

**SaTokenAnnotationAutoRouteRegistrar**:
Sa-Token 鉴权注解多账号自动路由注册器，受控于 `interceptor.auto-route-annotation-type`（默认 `true`），替换 `SaAnnotationStrategy.instance` 的 5 个核心鉴权注解处理器（`@SaCheckPermission`、`@SaCheckRole`、`@SaCheckLogin`、`@SaCheckSafe`、`@SaCheckDisable`，天然覆盖 `@SaCheckOr`），未显式声明 `type()` 时按 `路由命中 loginType > primary-login-type > "login"` 顺序通过 `LoginHelper.getStpLogic` 懒加载并路由鉴权。
_Avoid_: AnnotationAspectOverride, StpAnnotationRouter

**TenantHeaderSwitchValidator**:
请求头租户解析与平台超管切换租户校验 SPI（`@ConditionalOnMissingBean` 默认放行），在触发全局匿名开关（`tenant.allow-anonymous-header`）、路径级匿名租户头白名单（`tenant.allow-anonymous-header-paths`）或平台超管切换（`tenant.allow-super-admin-switch`）时，供业务层验证 `X-Tenant-Id` 目标租户存在性与启用状态，校验失败时阻断请求。
_Avoid_: TenantSwitchFilter, TenantValidator

**DataPermissionBridge**:
持久层数据权限超管上下文弱依赖桥接 SPI（默认实现 `MyBatisPlusDataPermissionBridge` 通过类路径存在性隔离加载 `DataPermissionContextHolder`），确保 `ateng-boot-satoken` 对 `ateng-boot-mybatis-plus` 零强制编译与运行时依赖。
_Avoid_: DataScopeSync, MyBatisPlusBridge

**LoginHelper**:
基于 Sa-Token `1.46.0` 强类型扩展的高级登录与上下文门面工具类，提供开箱即用的登录会话构建（自动嗅探并固化终端 `loginIp`，保障 `SaLoginEvent` 监听器同步可读 `LoginUser`）、多账号体系解耦（多 `loginType` 重载路由与 `registerStpLogic` 显式注册）、多终端与可信设备治理（`getTerminalList`/`getTerminalInfo`/`getLoginDeviceId`/`isTrustDeviceId`/`kickoutByDeviceId`/`logout(SaLogoutParameter)`/`replacedByTokenValue`/`isOnline`/`getTokenInfo`）、强类型会话载荷读写（`LoginUser`）、权威 `StpLogic`/`StpInterface` 角色与权限通配符鉴权（消除撤权绕过，`super-admin-roles` 忽略大小写）、活跃超时与续签（`renewTimeout`/`updateLastActiveToNow`/`checkActiveTimeout`/`isFreeze`/`getTokenActiveTimeout`/`getTokenLastActiveTime`）、二级安全认证（`openSafe`/`checkSafe`/`closeSafe`/`getSafeTime`）、阶梯封禁与永久封禁（`disableLevel`/`isDisableLevel`/`checkDisableLevel`/`getDisableLevel`/`disablePermanently`）、数据所有权校验（`checkSelf`/`checkBelongsToTenant`）、与 `UserContextHolder` 显式栈联动的双维身份模拟（`switchTo`/`runAs`）、SaaS 租户一键强退（`kickoutByTenant`）及消除 N+1 的条件分页在线会话治理（`searchOnlineUserPage` + `OnlineUserQuery`）。内置对多租户复合主键（`{tenantId}_{userId}`）的双向对称解析与剥离（`ParsedLoginId` / `parseCompositeLoginId`），确保 `getUserId()` 始终返回纯净业务主键。
_Avoid_: AuthHelper, SessionManager, SecurityUtils, TokenHelper

**ParsedLoginId**:
不可变多租户复合登录标识拆解载体（含 `tenantId`、`userId` 与 `rawLoginId`），统一支撑 `LoginHelper`、`CachedStpInterface`、`PermissionCacheService` 与 `SaTokenClusterSyncListener` 对 `{tenantId}_{userId}` 的一致拆解与向后兼容解析。
_Avoid_: CompositeIdParts, LoginIdTuple, TenantUserId

**TempTokenHelper**:
面向短效一次性或限时业务凭据场景（如大文件私有下载短链、跨系统回调 Ticket、敏感操作扫码确认、一次性握手票据）的强类型临时令牌对称门面。底层基于 `SaTempUtil` 与 `JsonUtil` 纯净 JSON 封包构建，提供 `createTempToken`（支持 `Duration` 与任意强类型载荷，零 `@class` 污染）、`parseTempToken`、`consumeTempToken`（Redis Lua `GET+DEL` 单次原子消费及非 Redis 分段 `ReentrantLock` 防并发双花）、`getTempTokenTimeout` 与 `deleteTempToken` 完整读写消费销毁闭环。
_Avoid_: SaTempUtil, TicketHelper, ShortTokenUtil, OneTimeTokenManager

**ChallengeTokenHelper**:
通用防并发双花与带试错上限的挑战令牌原语（受 `@ConditionalOnMissingBean` 自动装配管理，支持独立实例化）。底层在 Redis 环境下依托单键 Hash + Lua 脚本原子实现创建、只读探查（`inspect` / `getMetadata`）、单次消费核销（`consume` / `consumeIfValid` / `consumeSnapshotIfValid`）与失败计数满 `maxAttempts` 同一原子事务自毁（`recordFailureAndConsumeIfExhausted`）；无 Redis 时自动降级为 64 分段 `ReentrantLock` + 有界容量本地容器防 OOM。
_Avoid_: MfaChallengeService, OtpTokenManager, ChallengeStore

**ChallengeTokenSnapshot**:
承载挑战令牌业务载荷、只读不可变扩展元数据（`metadata`）、最大失败上限（`maxAttempts`）、当前已失败次数（`failedAttempts`）、剩余试错次数（`remainingAttempts`）与剩余 TTL 的强类型不可变状态快照 Record。
_Avoid_: ChallengeContext, ChallengeStateDTO

**ChallengeFailureResult**:
承载挑战令牌原子失败记录结果状态的不可变 Record（含 `ChallengeFailureStatus`：`RECORDED`、`EXHAUSTED_DESTROYED`、`NOT_FOUND_OR_EXPIRED`，以及 `failedAttempts`、`maxAttempts`、`remainingAttempts`、`destroyed`）。
_Avoid_: AttemptResult, VerifyFailureVO

**ChallengeFailureStatus**:
表征挑战令牌原子记错处理结果的强类型枚举（`RECORDED` 累计仍有效、`EXHAUSTED_DESTROYED` 满次数已自毁、`NOT_FOUND_OR_EXPIRED` 不存在或已失效）。
_Avoid_: ChallengeErrorCode, AttemptStatusEnum

**LoginUser**:
企业级强类型会话载荷标准模型，封装 `userId`、`userAccount`、`userName`、`userType`、`deptId`、`tenantId`、`roles`（角色编码集）、`permissions`（细粒度权限码集）及安全扩展字典 `extraData`。在会话持久化与网络传输中始终保持规范自洽。
_Avoid_: UserSession, PrincipalVO, AuthUser, SessionUser

**SaTokenRedisDao**:
基于 Spring `StringRedisTemplate` 的生产级分布式会话与持久层实现，支持 Redis Cluster 全主节点分片有界 `SCAN` 防 OOM 与 glob 特殊字符转义，`update` 优先 `SET XX KEEPTTL` 且仅在低版本不支持异常时自动降级毫秒级回退；应用会话载荷 `LoginUser` 由 `LoginHelper` 经 `JsonUtil` 以纯 JSON 字符串封包存储，`SaSession` 容器本身遵循 Sa-Token `1.46.0` 官方 Jackson 契约以保证跨模块（含 `ateng-boot-admin`）兼容。
_Avoid_: RedisDao, SaRedisTemplate, RedisSessionStore

**SaTokenStaticFacadesLifecycle**:
`AtengSaTokenAutoConfiguration` 托管的 `DisposableBean` 生命周期守卫，在 Spring 容器关闭/重载时对称移除 `SaTokenEventCenter` 中本容器注册的 `SaTokenEventPublisher`（根治静态监听器内存泄漏与多倍事件触发），并复位 `UserContextHolder`/`TenantContextHolder`/`LoginHelper`/`SaTokenAnnotationAutoRouteRegistrar`/`SaAnnotationStrategy`/`SaFirewallStrategy`/`SaTokenMetricsRecorder` 静态状态。
_Avoid_: SaShutdownHook, SaStaticCleaner

**SaTokenMetricsRecorder / SaTokenMetrics**:
零强依赖可选低基数 Micrometer 指标 SPI 与实现（由 `SaTokenMetricsConfiguration` 在存在 `MeterRegistry` 时条件装配，默认 `NOOP`），上报 `ateng.satoken.*` 认证事件、鉴权拒绝、权限缓存、防爆破拦截、集群同步与挑战令牌 6 类指标，严格禁用 `userId`/`token`/`tenantId`/`ip` 高基数标签。
_Avoid_: AuthMetricsCollector, SecurityPrometheusExporter

**SameTokenClientInjectMode**:
出站 HTTP 客户端 `SameTokenClientHttpRequestInterceptor` 注入边界策略枚举（`ALLOWLIST_OR_LOCAL` 默认安全模式放行白名单/环回/私网 IP/无点号内网服务名、`ALLOWLIST_ONLY` 严格白名单模式、`ALL` 全量兼容逃生模式），彻底阻断向公网第三方接口泄露内网零信任密钥。
_Avoid_: SameTokenScope, ClientTokenPolicy

**CachedStpInterface**:
高性能两级角色与权限数据源切片适配器，先经由 `LoginHelper.parseCompositeLoginId` 拆解出纯净 `userId` 与归属 `tenantId` 传入 `UserRolePermissionLoader`，并在 DB 回源期间通过 `TenantContextHolder.runWithTenant(ownerTenantId, ...)` 压栈保护主体归属租户（`finally` 精准恢复切租户视角下的工作租户上下文）；构建 `[loginType : (可选 tenantId :) userId -> 角色编码/直属权限集]` 与 `[loginType : (可选 tenantId :) 角色编码 -> 权限码集]` 对称两级隔离缓存切片；内置 `__EMPTY__` 短 TTL 哨兵防穿透机制与 10%~20% 动态 Jitter 随机抖动防雪崩机制，杜绝跨账号/跨租户权限串染。
_Avoid_: StpInterfaceImpl, PermissionDataSource, SaPermissionProvider

**UserRolePermissionLoader**:
用户角色、角色权限与直属权限数据库回源 SPI 接口，统一以剥离租户前缀的纯净 `userId`、`loginType` 与可选主体归属 `tenantId` 作为契约入参，提供默认委托旧两参签名的 `default` 扩展重载；默认开箱实现 `DefaultUserRolePermissionLoader` 兼容纯净与 `{tenantId}_{userId}` 复合 `SaSession` 会话回退查询。
_Avoid_: PermissionLoader, RoleDao, AuthLoaderSpi

**PermissionCacheService**:
高性能两级级联权限与角色即时热刷新治理服务，构建 L1（JVM 进程内微缓存，带防 OOM 边界与极短 TTL）+ L2（Redis 分布式缓存）级联架构。提供与 `CachedStpInterface` 键格式 100% 对称的默认体系、多账号体系（`loginType`）及显式租户维度（`(loginType, tenantId, userId)` 与 `roleCode`）刷新/淘汰门面及全域游标增量清空（`clearAll`），既有无 `tenantId` 签名兼容自动/当前上下文清理；本地更新即时淘汰 L1+L2，并通过 `SaTokenClusterBroadcaster` 透传 `tenantId` 触发 Redis Pub/Sub 全集群广播以秒级驱逐异地节点 L1 微缓存。
_Avoid_: CacheCleaner, PermissionCacheManager, RefreshService

**@CheckDataOwner**:
水平越权（BOLA / IDOR）声明式防卫注解，配合 AOP 切面 `SaCheckDataOwnerAspect`。支持通过 SpEL 表达式提取业务入参目标用户/实体归属标识，支持显式指定 `type`（`loginType`）或按 `SaTokenRouteContextHolder` -> `LoginHelper.getActiveLoginType()` 顺序自动对齐当前账号体系，并支持挂载 `DataOwnerProvider` SPI 进行数据所有权反查校验，内置超级管理员自动豁免机制。未通过时快速失败阻断并返回统一 HTTP 200 + 403 业务响应。
_Avoid_: @DataOwner, @CheckOwner, @VerifyOwner, @ResourceOwner

**DataOwnerProvider**:
数据所有权校验与反查泛型 SPI 接口（`DataOwnerProvider<T>`），当入参为复杂实体主键（如 `orderId`）或非当前用户直接主键时，允许业务层注入自定义校验逻辑（支持感知 `loginType`）反查数据实际归属人；内置提供 `DefaultDataOwnerProvider` 实施直等断言。
_Avoid_: DataOwnerChecker, OwnerService, OwnerResolver, OwnerVerifier

**@Anonymous**:
声明式公开访问与动态白名单注解，可标注于 Controller 方法或类级别（类级别支持局部方法排除）。由 `AnonymousUrlProcessor` 在应用就绪时自动扫描 Spring MVC 端点并自适应转译 AntPath（如 `{id}` 转译为 `*`），无感汇聚至受管拦截器白名单，免除静态 YAML 硬编码配置。
_Avoid_: @Public, @PermitAll, @IgnoreAuth, @NoLogin, @Uncheck

**SaTokenWhitelistProvider**:
动态白名单提供者 SPI 接口，支持业务模块、插件 Starter 或配置中心在运行时动态向安全拦截器注册免鉴权 URL 路径集合，实现松耦合的白名单扩展机制。
_Avoid_: DynamicWhitelist, WhitelistService, WhitelistProvider, PathFilterSPI

**DynamicPathPermissionProvider**:
数据库驱动的动态 URL 路径权限匹配 SPI 接口，支持业务层从数据库或配置中心动态加载“HTTP Method + AntPath 路径 + 可选 `loginType` -> 权限码”映射规则（`PathPermissionRule`），并在 `AtengSaTokenInterceptor` 中自动执行动态匹配校验，免去在 Controller 方法硬编码注解。
_Avoid_: PathPermissionChecker, UrlAuthService, DynamicRbacSPI

**OnlineUser**:
企业级在线会话聚合模型，封装在线用户 `userId`、`userAccount`、`userName`、`tenantId`、`loginType`、`tokenValue`、`loginDevice`（登录终端设备类型，如 `PC`/`APP`/`WEB`/`DESKTOP`）、`deviceId`（可选终端设备唯一指纹标识，映射自 `SaTerminalInfo#getDeviceId()`，未设置或空白时归一化为 `null`）、`loginIp`、`loginTime`（依次从终端/用户/令牌会话提取，缺失时保持 `null` 以便排序置后）及当前 Token 剩余有效时间（`tokenTimeout`），专供管理后台在线用户列表监控与强退治理。
_Avoid_: OnlineSessionVO, ActiveUser, SessionDetail

**OnlineUserQuery**:
强类型在线会话条件分页检索条件模型，封装可选 `tenantId` 精确过滤、综合关键词（匹配 `userId`/`userAccount`/`userName`/`tokenValue`，不混入 `deviceId`）、单列细化条件（`userId`/`userAccount`/`userName`、`loginDevice` 设备类型忽略大小写精确匹配、`deviceId` 设备唯一指纹大小写敏感精确匹配）、`loginIp` 精确及复用 Core `CidrMatcher` 的网段匹配、单次扫描上限覆盖（`maxScanLimit`），以及展示控制参数 `sortByLoginTimeDesc`（默认随全局配置倒序）与 `prioritizeTokenValue`（置顶首位，不计入 `hasNoFilterCriteria()` 且严格受过滤条件约束）。
_Avoid_: OnlineSessionQuery, SessionFilterDTO, ActiveUserCriteria

**OnlineSessionProperties**:
定义于 `SaTokenProperties.OnlineSessionProperties`（前缀 `ateng.boot.satoken.online-session`）的在线会话检索治理配置属性组，统管条件分页检索的最大扫描令牌上限（`maxScanLimit`，默认 `2000`）与默认按登录时间倒序开关（`defaultSortByLoginTimeDesc`，默认 `true`），替代早期硬编码 500 截断限制。
_Avoid_: SessionScanProperties, OnlineQueryConfig

**Multi-Account Isolation (loginType)**:
企业级多账号体系隔离机制。通过在同一进程内显式指定 `loginType`（如 `admin` 运营后台、`member` 商城会员），实现多端会话 Cookie/Header 隔离、独立 Token 密钥空间以及独立的 `StpInterface` 角色与权限隔离加载，杜绝多端用户串号越权。
_Avoid_: MultiLogin, DualAccount, AccountIsolation

**Multi-Source Whitelist Convergence**:
多源免鉴权白名单自动汇聚机制。支持通过静态 YAML 配置、声明式注解（`@Anonymous` 及类级放行下的 `@Anonymous(false)` 反向方法保护）以及动态 SPI（`SaTokenWhitelistProvider`）多源提供免检路径，由 `AnonymousUrlProcessor` 在应用就绪时自动标准化转译并去重汇聚至拦截器，免除多处手工拼装。
_Avoid_: WhitelistMerger, UrlAggregation, PublicPathCollector

**Session Switch (switchTo / endSwitch)**:
跨请求会话级持久身份模拟。客服或平台管理员在排查客诉问题时，将当前会话主体临时切换为目标用户，内部自动固化记录最初真实操作人 `originalUserId`；连续多次切换时源头不漂移，调用 `endSwitch()` 时精准还原为最初操作人身份。
_Avoid_: SwitchUser, UserSwitching, SessionImpersonation

**Transient RunAs (runAs)**:
函数式代码块瞬态安全模拟。采用 ThreadLocal 栈式快照机制与 `Supplier` / `Runnable` 函数式接口，在代码块执行期间以目标被模拟人身份运行（自动对齐 `LoginHelper.getUserId()` 与租户上下文），在 `finally` 块中绝对可靠地确定性恢复，杜绝异常退出导致的线程上下文污染。
_Avoid_: RunAsHelper, FakeRun, TemporaryLogin

**SaTokenClusterBroadcaster**:
基于 Redis Pub/Sub 的分布式集群即时同步广播器。每个节点启动时通过 `fastSimpleUUID()` 生成不可变节点实例标识 `instanceId`；在权限热刷新或安全注销事件触发时，向指定 Topic 广播强类型 `SaTokenClusterMessage`，无 Redis 时自动安全静默降级。
_Avoid_: ClusterSyncService, RedisBroadcaster, SecurityClusterSender, ClusterEventBus

**SaTokenClusterSyncListener**:
集群安全同步监听器与自消费防卫守卫（Self-Consumption Guard）。监听 Spring 原生安全事件自动触发集群广播；接收异地节点广播时比对 `instanceId`，若为本机广播则直接静默丢弃，杜绝二次清理风暴与广播回环；异地广播则按 `loginType` 与可选 `tenantId` 秒级精准失效本地两级权限缓存。
_Avoid_: ClusterReceiver, SecurityClusterConsumer, SyncHandler

**LoginFailureLockService**:
登录防暴力破解策略服务，支持“账号锁定 + IP 限流熔断”双轨防卫。提供默认账号及多租户/多账号体系作用域 `(tenantId, loginType, account, ...)` 全量对称重载方法（采用长度前缀防碰撞定界编码），覆盖失败原子累计（`recordFailure`）、成功对称清零（`clearFailure` / `clearAllFailure`）、剩余次数与锁定状态查询及 `checkLocked` Fail-Fast 防卫。采用 Redis（带滑动窗口 TTL）与进程内线程安全内存容器（带时间戳惰性淘汰与容量超限淘汰）双模自适应存储，连续输错达到上限自动联动 `LoginHelper.disable` / `disableByLoginType` 接入框架原生封禁底座。
_Avoid_: LoginDefenseService, BruteForceLocker, LoginAttemptService, FailureCounter

**SameTokenClientHttpRequestInterceptor**:
微服务内部零信任调用客户端请求拦截器（基于 Spring 6 `ClientHttpRequestInterceptor`）。在服务发起跨服务 HTTP 调用时，自动从底层 `SaSameUtil.getToken()` 提取当前微服务内网防伪凭据并注入请求头，与服务端 `@CheckSameToken` 切面构成全闭环防伪壁垒。
_Avoid_: SameTokenFilter, FeignSameTokenInterceptor, InternalTokenInjector

**SaTokenEventPublisher**:
Sa-Token 全生命周期底层监听器与 Spring 原生 `ApplicationEvent` 总线桥接发布器，将登录、注销、被踢、被顶、封禁、解封及二级认证开启/关闭等动作发布为标准 Spring 事件（`SaLoginEvent`、`SaKickoutEvent` 等），支持业务通过 `@EventListener` 零侵入异步解耦消费。
_Avoid_: SecurityEventListener, SaEventListener, EventBridge

**SaTokenOpenApiCustomizer**:
基于 `@ConditionalOnClass(GlobalOpenApiCustomizer.class)` 与 `@ConditionalOnMissingClass("io.github.atengk.boot.openapi.autoconfigure.OpenApiAutoConfiguration")` 条件装配的独立模式 OpenAPI / Knife4j 鉴权定制器；当与 `ateng-boot-openapi` 共存时自动退让不装配以避免双锁头冲突，仅在独立使用原生 SpringDoc 场景下幂等挂载 APIKey 鉴权方案与全局 `SecurityRequirement`。
_Avoid_: SwaggerSecurityCustomizer, Knife4jAuthInjector, OpenApiDocCustomizer

**@CheckSameToken**:
微服务内部跨服务安全调用零信任校验注解，配合 `SaCheckSameTokenAspect` AOP 切面与 `SaSameUtil.checkCurrentRequestToken()`，强制校验微服务调用链携带的内部 Same-Token 防伪签名，构筑零信任微服务内网安全壁垒。
_Avoid_: @InternalOnly, @RequireSameToken, @VerifyServiceToken

**SaTokenCurrentUserProvider**:
对接 `ateng-boot-core` 的 `CurrentUserProvider` SPI 适配机制，在 `AtengSaTokenAutoConfiguration` 初始化时自动完成 `UserContextHolder.setUserProvider(new SaTokenCurrentUserProvider(properties))` 挂载，在无 Web 请求或离线调用时安全防卫并提供用户上下文，无缝透传至 MyBatis-Plus 审计自动填充引擎（自动写入 `createBy`、`updateBy`）。
_Avoid_: UserAuditorProvider, SecurityUserAdapter

**SaTokenCurrentTenantProvider**:
对接 `ateng-boot-core` 的 `CurrentTenantProvider` SPI 适配机制，在 `AtengSaTokenAutoConfiguration` 初始化时自动完成 `TenantContextHolder.setTenantProvider(new SaTokenCurrentTenantProvider(properties))` 挂载，无缝透传至 MyBatis-Plus 多租户行级与列级数据隔离引擎。
_Avoid_: TenantAuditorProvider, SecurityTenantAdapter

**Zero-Trust Same-Token Defense**:
微服务内网零信任防穿透壁垒。在服务端通过 `@CheckSameToken` 切面强制校验内部受信签名，阻断绕过网关直连内部微服务暴露端口的非法探测；原生客户端通过 `SameTokenClientHttpRequestInterceptor` 自动注入出站标头；微服务跨服务 RPC 治理（Feign / Dubbo）与响应式网关（WebFlux Gateway）统一由 `ateng-cloud` 套件正交承接。
_Avoid_: 内部令牌, 网关白名单, 服务鉴权头
