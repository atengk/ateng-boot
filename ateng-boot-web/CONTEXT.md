# Web Context

`ateng-boot-web` 负责 Web 运行时的非侵入性增强，涵盖请求链路追踪流转、全局异常安全拦截、JSON 序列化标准与跨域策略。

## Language

**TraceFilter**:
在 HTTP 请求入口处提取并严格校验入站链路追踪标识（长度 `max-length` 默认 `64` 与安全字符集校验防 CRLF/超长载荷注入，非法或缺失时生成 UUID）、写入日志 MDC、回写响应头并在出口安全清理的高优先级 Web 过滤器；同时自动剔除优雅停机控制面端点（`/pre-stop`、`/actuator/pre-stop` 及自定义 `mvc-endpoint-path`）避免在途请求自计数阻塞。
_Avoid_: LogFilter, TraceInterceptor, MDCFilter

**GlobalExceptionHandler**:
捕获 MVC 请求解析、路由分发与控制器执行全过程抛出的已知业务异常、协议与传输异常及未知系统异常，将其统一转译为标准 Result 结构并对内部错误做生产脱敏的全局切面处理器。
_Avoid_: ExceptionAdvice, ErrorHandler, WebExceptionHandler

**JacksonCustomizer**:
基于 Spring 标准构建器定制器挂载的上下文感知长整型转字符串（响应 `@JsonFormat(shape = JsonFormat.Shape.NUMBER / NUMBER_INT)` 与 Core `NumericLongSerializer` 显式数值保真覆写，兼顾主键防雪花失真与分页/时间戳等度量字段保真）、高精度 `BigDecimal` 防科学计数法平原输出（`WRITE_BIGDECIMAL_AS_PLAIN`）、Java 8 全量日期东八区标准化配置与 `IBaseEnum` 通用枚举自动发现。
_Avoid_: ObjectMapperConfig, JsonConfig, JacksonConfig

**CorsConfiguration**:
基于属性开关动态启闭与配置允许跨域源、HTTP 方法及请求头的 Web 安全规则。
_Avoid_: CrossFilter, WebCorsConfig

**TraceUtil**:
全链路追踪 MDC 与 HTTP 上下文操作门面，提供 traceId 的安全读取、写入与确定性清理。
_Avoid_: TraceHelper, MdcUtil, LogTraceUtil

**IpUtil**:
多级反向代理客户端真实 IP 提取工具，内置全局默认授信反向代理列表（`defaultTrustedProxies`，初始含 `127.0.0.1`、`::1` 并自动合并配置基线）与可信反向代理逆向清洗防伪造机制，支持按需传入自定义 `trustedProxies`、本地环回与 IPv6 规整及纯原生无 DNS 依赖 CIDR 判定。
_Avoid_: AddressUtil, NetworkUtil, ClientIpUtil

**ServletUtil**:
Servlet 上下文与请求响应静态操作门面，基于 RequestContextHolder 安全获取当前 Request/Response 并提供 Header（含 `HEADER_USER_AGENT` 与 `getUserAgent` 快捷提取）、Cookie、JSON/AJAX 请求识别、JSON 文本直接写入，以及基于 RFC 6266 / RFC 5987 双重文件名防乱码编码的安全流式文件下载与导出辅助（setDownloadHeader / writeDownload）。
_Avoid_: WebUtil, HttpUtil, RequestUtil

**WebLog**:
Web 接口审计日志注解，支持标注于 Controller 类或方法上，提供操作描述、入参/出参打印控制、耗时观测与敏感参数排除配置（自动叠加 `ateng.boot.web.log.default-exclude-params` 全局 11 项默认脱敏基线，支持嵌套对象与集合忽略大小写递归掩码）。
_Avoid_: ApiLog, AuditLog, RequestLog, LogOperation

**WebLogAspect**:
基于 AOP 环绕拦截的 Web 接口审计日志切面，由 `ateng.boot.web.log.enabled` 开关驱动装配，自动提取客户端真实 IP、感知链路追踪 traceId、过滤大文件与流式对象防 OOM，并在方法成功或异常时统一输出结构化审计日志。
_Avoid_: ApiLogAspect, AuditLogAspect, RequestLogAspect

**Idempotent**:
Web 接口防重幂等注解，声明于 Controller 方法上，定义幂等键 SpEL 表达式、锁定超时时长（TTL）与异常自动释放策略。
_Avoid_: RepeatSubmit, PreventDuplicate, Idempotence, NoRepeat

**IdempotentAspect**:
基于 AOP 环绕拦截的接口防重幂等切面，解析 `@Idempotent` 契约，调用 `IdempotentKeyStore` 实施原子加锁与全生命周期治理；默认 `fail-open=false`（Fail-Closed 严格阻断），开启 `fail-open=true` 且分布式存储异常时自动降级回退至进程内 `InMemoryIdempotentKeyStore` 后备存储维持单机防重。
_Avoid_: IdempotentInterceptor, RepeatSubmitAspect, DuplicateAspect

**IdempotentKeyStore**:
幂等键状态存储与锁操作的通用 SPI 接口，定义原子加锁（tryLock）、主动释放（unlock）与过期时间淘汰契约。
_Avoid_: LockStore, IdempotentManager, KeyStorage, DistributedLockStore

**InMemoryIdempotentKeyStore**:
基于 JDK 原生无锁并发容器与防爆淘汰机制的单机内存幂等存储默认实现，提供零外部依赖的开箱即用保障。
_Avoid_: LocalKeyStore, MemoryLockStore, SimpleKeyStore

**RedisIdempotentKeyStore**:
基于 Spring Data Redis 的分布式原子加锁与过期释放实现，作为 Tier 2 次级分布式存储提供者。
_Avoid_: DistributedRedisStore, RedisLockStore

**RedissonIdempotentKeyStore**:
基于 RedissonClient RBucket 原生原子抢占与存活周期的分布式幂等存储实现，作为 Tier 1 最高优先级分布式存储提供者。
_Avoid_: RedissonLockStore, RedissonStore

**AtengIdempotentAutoConfiguration**:
防重幂等三级自适应统一自动装配类，按序探测并装配 Tier 1（`RedissonIdempotentConfiguration` -> `RedissonIdempotentKeyStore`）、Tier 2（`RedisIdempotentConfiguration` -> `RedisIdempotentKeyStore`）或 Tier 3 单机内存存储兜底（`InMemoryIdempotentConfiguration` -> `InMemoryIdempotentKeyStore`），并装配 AOP 切面（`IdempotentAspect`）。
_Avoid_: IdempotentConfig, IdempotentAspectAutoConfiguration

**RateLimiter**:
Web 接口防刷限流注解，声明于 Controller 方法上，定义时间窗口、请求次数阈值、限流维度（含 `LimitType.HEADER` 搭配 `headerName`）与 SpEL 业务键。
_Avoid_: Limit, RateLimit, TrafficControl, FlowControl

**RateLimiterAspect**:
基于 AOP 环绕拦截的接口限流切面，解析 `@RateLimiter` 契约与全局配置前缀（`RateLimiterProperties.keyPrefix`），支持按 `LimitType` 多维键与安全只读请求头 SpEL 上下文计算限流键，调用 `RateLimiterStore` 执行原子令牌判定、管理超限熔断并在 `include-headers=true` 时写入 `X-RateLimit-Limit` / `X-RateLimit-Remaining` 与 `Retry-After` 响应头；默认 `fail-open=false`（Fail-Closed），开启 `fail-open=true` 且分布式存储异常时自动降级回退至进程内 `InMemoryRateLimiterStore` 维持单机限流。
_Avoid_: LimitAspect, RateLimitInterceptor, FlowAspect

**RateLimiterStore**:
限流状态统计与许可扣减的通用 SPI 接口，完备提供原子尝试获取许可（`tryAcquire`）、只读查询剩余可用许可（`getAvailablePermits`）与状态清理重置（`reset`）契约。
_Avoid_: LimitStore, RateLimiterManager, RateLimitStorage

**CorsOriginProvider**:
动态跨域来源校验与提供者 SPI 接口，定义根据传入 Origin 动态判定是否允许跨域访问的契约。
_Avoid_: OriginValidator, CorsProvider, AllowedOriginProvider

**ApiSign**:
Web 接口数据签名与防篡改注解，声明于 Controller 方法或类上，提供双向或单向验签与加签控制、防重放时效配置、注解级算法路由属性 `algorithm`（默认 `SignAlgorithm.DEFAULT` 跟随全局配置，可按接口覆盖 `HMAC_SHA256` / `RSA` / `SM2`）以及入站授权范围声明（`scopes` 与 `scopeMode`）；出站响应加签严格遵守 Fail-Closed 语义，失败或缺失私钥时抛出受控异常。
_Avoid_: Sign, DataSign, Signature, SecureApi

**ScopeMode**:
`@ApiSign` 注解接口授权 Scope 集合的逻辑校验模式枚举，定义全部满足（`ALL`，默认）与任一满足（`ANY`）两种策略。
_Avoid_: ScopeLogic, ScopeMatchMode, PermissionMode

**ApiSigner**:
数字签名生成与验证的通用 SPI 接口，定义明文摘要哈希计算与数字验签契约。
_Avoid_: SignManager, SignatureEngine, CryptoSigner

**Traffic Drain**:
容器下线前将就绪探针置为拒绝流量并执行两阶段自适应排空（先等待 `quiet-period` 保障网关路由摘除传播，再在剩余 `drain-timeout` 窗口内按 `poll-interval` 轮询探测在途请求归零即提前退出）的流量排空阶段，防止在途请求与网关路由摘除延迟导致 502/504。
_Avoid_: PreStop Sleep, Force Kill, Fast Shutdown

**Slow Request Alert**:
单次 HTTP 请求执行耗时超过预设阈值时触发的主动性能告警与全链路溯源现场记录机制。
_Avoid_: Request Timeout, Slow Query, Latency Monitor

**ContentCachingFilter**:
通用请求体可重读过滤器与包装管道，解决 ServletInputStream 阅后即焚冲突并在超限时快速失败截断防 OOM。
_Avoid_: BodyCacheFilter, ReReadFilter, RequestWrapperFilter

**OperateLog**:
声明式企业级操作审计注解，声明于 Controller 类或方法上，定义模块、操作类型、业务描述、敏感参数排除（自动叠加 `ateng.boot.web.operate-log.default-exclude-params` 全局 11 项默认脱敏基线）及请求 URL 采集策略（`urlStrategy`，默认 `OperateLogUrlStrategy.DEFAULT` 继承全局配置）。
_Avoid_: OperationLog, SysLog, UserLog, ActionLog

**OperateLogAspect**:
基于 AOP 环绕拦截的结构化操作审计切面，在异步派发前于请求线程同步采集四维全链路上下文、按四阶优先级（方法注解 > 类级注解 > 全局 `templateUrls` > 全局 `urlStrategy`）并经 `OperateLogUrlCustomizer` 解析后的请求 URL，以及净化限长后的 `User-Agent` / 解析结果，并在出参联动视图脱敏（守卫 ADR-0012 内存真明文）。
_Avoid_: SysLogAspect, AuditAspect, ActionAspect

**OperateLogProperties**:
定义于 `WebProperties.OperateLogProperties`（前缀 `ateng.boot.web.operate-log`）的操作审计强类型配置属性组，统管总开关（`enabled`）、11 项默认脱敏基线（`defaultExcludeParams`）、URL 采集策略与 Ant 路径模板规则（`urlStrategy`、`templateUrls`）及同步客户端 UA 采集与解析防御参数（`collectUserAgent`、`parseUserAgent`、`userAgentMaxLength`）。
_Avoid_: AuditProperties, LogAspectProperties, OperateLogConfig

**OperateLogStorageProvider**:
操作审计存储解耦 `@FunctionalInterface` SPI 接口，以 `store(OperateLogModel)` 作为唯一抽象契约，支持自定义接入数据库、ES 或 Kafka。
_Avoid_: AuditStore, LogStorage, OperateLogDao, AuditStorageProvider, OperateLogStorageProvider#save

**AtengGracefulShutdownHandler**:
云原生优雅停机排空生命周期处理器，协调就绪探针反转、两阶段自适应排空等待（`drain-timeout` / `quiet-period` / `poll-interval`）、SmartLifecycle 兜底与原子幂等防重入。
_Avoid_: GracefulShutdownManager, PreStopHandler, DrainService

**SlowRequestFilter**:
长耗时慢请求性能主动告警过滤器，出口统计耗时、智能放行 WebSocket/SSE/异步长连接及附件下载/Excel/CSV 等导出响应（同时防止 JSON 错误回落响应被请求头 `Accept` 遮蔽），并输出单行全链路 WARN 告警。
_Avoid_: SlowFilter, LatencyFilter, RequestTimeoutFilter

**SlowRequestProperties**:
定义于 `WebProperties.SlowRequestProperties`（前缀 `ateng.boot.web.slow-request`）的慢请求监控强类型配置属性组，统管开关（`enabled`）、慢请求判定阈值（`threshold`）、白名单路径（`excludeUrls`）、下载响应跳过开关（`skipDownloadResponses`）与扩展跳过媒体类型列表（`skipContentTypes`）。
_Avoid_: SlowRequestConfig, SlowFilterProperties

**PayloadLoggingFilter**:
HTTP 请求与响应双向安全采样日志过滤器，内建 MIME 过滤、强类型截断、凭据正则脱敏与单行聚合输出。
_Avoid_: HttpDumpFilter, RequestResponseLogFilter, BodyPrintFilter

**SecurityHeadersFilter**:
向 HTTP 响应安全注入 OWASP 与等保三级推荐标准防护头（nosniff、SAMEORIGIN、xss-protection、referrer-policy）并抹除容器版本指纹的过滤器。
_Avoid_: SecurityFilter, HeaderFilter, SafeHeaderFilter

**XssFilter**:
XSS 跨站脚本安全清洗过滤器，协调请求包装器与 Jackson 反序列化器对 Query、Form 及 JSON 请求体实施双轨无害化清洗。
_Avoid_: AntiXssFilter, CleanFilter, ScriptFilter

**ApiVersion**:
声明式 API 多版本控制注解，配合 Spring MVC 原生 RequestCondition 挂载 URI 路径版本（/v{version}/）与请求头版本（X-API-Version）精准分流。
_Avoid_: VersionMapping, ApiV, VersionControl

**IpAccessControl**:
声明式 IP 访问控制注解，支持单 IP 与 IPv4/IPv6 CIDR 子网白名单/黑名单校验与快速拒绝。
_Avoid_: IpFilter, IpGuard, Firewall, ClientIpAuth

**Sm2Signer**:
基于国密 SM2 椭圆曲线数字签名算法与 SM3 杂凑摘要实现的 API 双向加签验签器，满足信创高合规场景。
_Avoid_: GmSigner, SmSigner, NationalCryptoSigner

**GlobalExceptionCustomizer**:
全局异常转译扩展点 SPI，允许业务方在标准 GlobalExceptionHandler 前置挂载特定领域异常的友好转译逻辑。
_Avoid_: ExceptionHandlerCustomizer, ErrorCustomizer, ExceptionSPI

**XssIgnore**:
XSS 清洗豁免注解，声明于 Controller DTO 实体属性或类上，指示 Jackson 反序列化器对特定富文本或 Markdown 字段跳过清洗。
_Avoid_: NoXss, SkipXss, RawHtml, IgnoreXss

**IpAccessMode**:
IP 访问控制校验模式枚举，定义白名单（WHITE_LIST，仅允许列表内 IP 访问）与黑名单（BLACK_LIST，拒绝列表内 IP 访问）策略。
_Avoid_: IpRuleType, AccessPolicy, FirewallMode

**IpAccessControlFilter**:
URL 路径级 IP 访问控制过滤器，基于 Ant 风格路径匹配对未授权客户端真实 IP 实施快速无状态阻断。
_Avoid_: FirewallFilter, SafeIpFilter, ClientFilter

**IpAccessControlAspect**:
基于 AOP 环绕拦截的声明式 `@IpAccessControl` 注解切面，解析方法与类级访问控制规则并执行精细化权限拦截。
_Avoid_: IpAspect, FirewallAspect, IpGuardAspect

**IpAccessControlProperties**:
IP 访问控制运行时配置属性，以 ateng.boot.web.ip-access-control 为前缀，提供黑白名单模式、规则清单与物理 403 切换控制。
_Avoid_: IpProperties, FirewallProperties

**ApiVersionCondition**:
实现 Spring MVC 原生 RequestCondition 的版本匹配条件，负责从 URL 路径前缀（/v{version}/）、请求头（X-API-Version）中提取版本并支持缺省默认版本回退。
_Avoid_: VersionCondition, RequestVersionCondition

**ApiVersionRequestMappingHandlerMapping**:
API 版本感知型请求映射处理器，继承 RequestMappingHandlerMapping，自动挂载 ApiVersionCondition 并自动扩展 /v{version} 路径前缀模式。
_Avoid_: VersionHandlerMapping, ApiVersionMapping

**ApiVersionProperties**:
API 多版本控制运行时配置属性，以 ateng.boot.web.api-version 为前缀，提供缺省默认版本、标头名称与路径前缀启闭控制。
_Avoid_: VersionProperties, ApiProperties

**ShallowEtagHeaderFilter**:
基于 Spring 官方浅层 ETag 生成机制的条件协商缓存过滤器，对出站响应体计算哈希并在客户端 If-None-Match 命中时返回 HTTP 304 Not Modified 以节省网络带宽。
_Avoid_: EtagFilter, CacheFilter, HashFilter

**EtagProperties**:
ETag 协商缓存运行时配置属性，以 ateng.boot.web.etag 为前缀，提供开关与弱 ETag（write-weak-etag）控制。
_Avoid_: EtagConfig, CacheProperties

**XssMode**:
XSS 跨站脚本安全清洗模式枚举，定义实体转义（ESCAPE，默认将敏感字符转为 HTML 实体）与标签剔除（STRIP，直接剥离恶意脚本与 HTML 标签）两种防御模式。
_Avoid_: XssType, CleanMode, SanitizerMode

**XssCleaner**:
XSS 无害化安全清洗引擎，依托纯 JDK 原生字符串替换与正则算法实现高效实体转义与脚本标签剥离，零引入三方重型解析库。
_Avoid_: HtmlSanitizer, AntiXssUtil, XssUtil

**EnumDictionaryProperties**:
枚举字典 HTTP 运行时配置属性，以 `ateng.boot.web.enum` 为前缀，管控总开关（`enabled`）、内置 HTTP 控制器暴露开关（`endpoint-enabled`，设为 `false` 时仅保留 `EnumDictionaryRegistry` 交由上游自行接管路由与鉴权）、路由路径前缀、扫描包清单与命名转换策略。
_Avoid_: EnumProperties, DictProperties, EnumEndpointProperties

**EnumNamingStrategy**:
枚举类短名转前端别名命名策略枚举，支持小驼峰（LOWER_CAMEL_CASE）、下划线（SNAKE_CASE）与原始类名（ORIGINAL）。
_Avoid_: NamingType, EnumCaseStrategy

**EnumDictionaryRegistry**:
枚举字典启动期扫描注册中心，负责解析指定包路径内所有实现 IBaseEnum 的枚举，检测别名冲突并预编译为不可变选项缓存。
_Avoid_: EnumManager, DictRegistry, EnumCache

**EnumDictionaryController**:
提供对外只读枚举字典查询的 HTTP 控制器，遵循统一 Result 响应契约，提供单个查询、批量合并及全量目录检索端点。
_Avoid_: EnumController, DictController, EnumEndpoint

**BaseEnumDeserializer**:
Jackson 泛型反序列化定制器，拦截 IBaseEnum 实现类型，支持将前端传入的整数或字符串状态码自动解析为强类型枚举实例。
_Avoid_: EnumJsonDeserializer, BaseEnumJsonCreator

**SignAlgorithm**:
API 数据签名算法枚举，支持 HMAC_SHA256 对称哈希、RSA 非对称与 SM2 国密非对称算法。
_Avoid_: SignatureType, SignMode, CryptoAlgorithm

**SignKeyProvider**:
签名密钥对、SecretKey 与开放应用主体动态提供者 SPI 接口，支持根据 `appId` 与目标签名算法（`getVerifyKey(appId, algorithm)` / `getSignKey(appId, algorithm)`，按 RSA / SM2 专属密钥配置优先解析并兼容回退至通用 `public-key` / `private-key`）动态获取加验签密钥，并提供默认可选扩展契约 `getPrincipal(appId)` 返回 `SignAppPrincipal`。
_Avoid_: KeyManager, SecretProvider, ApiKeyStore

**SignAppPrincipal**:
开放平台应用签名主体不可变契约模型，承载应用标识（`appId`）、主副轮换密钥、启停与有效期状态、IP 白名单、授权 Scope 集合及归属租户/用户上下文。
_Avoid_: OpenSignPrincipal, SignClientInfo, ApiAppAccount

**DefaultSignKeyProvider**:
基于本地配置属性（SignProperties）加载密钥的开箱即用默认提供者实现。
_Avoid_: SimpleSignKeyProvider, ConfigSignKeyProvider

**HmacSha256Signer**:
基于纯 JDK 原生 Mac 实现的 HMAC-SHA256 对称签名与验签引擎。
_Avoid_: HmacSigner, Sha256Signer

**RsaSigner**:
基于纯 JDK 原生 SHA256withRSA 实现的非对称数字签名与验签引擎。
_Avoid_: RsaSignatureEngine, RsaCryptoSigner

**SignCanonicalUtil**:
API 签名规范化规约工具，提供 Query 参数与 JSON 请求体字典序排序、键值拼接与防重放摘要基底构造。
_Avoid_: CanonicalHelper, SignUtil, UrlParamUtil

**LimitType**:
接口限流防刷维度枚举，支持默认接口方法级（DEFAULT）、客户端真实 IP（IP）、用户身份（USER）、多租户（TENANT）与 HTTP 请求头（HEADER）维度。
_Avoid_: RateLimitType, LimitDimension, FlowRuleType

**InMemoryRateLimiterStore**:
基于纯 JDK 原生并发容器与防爆容量软上限的单机令牌桶限流存储实现（Tier 3 兜底）。
_Avoid_: LocalRateLimiterStore, MemoryRateLimiterStore

**RedisRateLimiterStore**:
基于 Spring Data Redis 与原子 Lua 脚本的分布式令牌桶限流存储实现（Tier 2 次级）。
_Avoid_: DistributedRedisRateLimiter, RedisLimitStore

**RedissonRateLimiterStore**:
基于 RedissonClient RRateLimiter 原生分布式令牌桶的限流存储实现（Tier 1 最高优先级），在令牌判定后异步刷新键族空闲过期时间（Idle TTL），防止动态 IP/用户键长期滞留。
_Avoid_: RedissonLimitStore, DistributedRedissonStore

**AtengRateLimiterAutoConfiguration**:
限流治理三级自适应自动装配类，负责按序探测 Redisson/Redis/InMemory 存储并装配 RateLimiterAspect。
_Avoid_: RateLimiterAutoConfig, RateLimiterConfiguration

**PreStopEndpoint**:
基于 Spring Boot Actuator 的云原生 Pod 生命周期流量排空端点，暴露 /actuator/pre-stop。
_Avoid_: PreStopActuator, DrainEndpoint

**PreStopController**:
无 Actuator 依赖时的轻量级 Spring MVC 流量排空控制器，暴露 /pre-stop。
_Avoid_: PreStopMvcController, ShutdownController

**ApplicationReadyCardListener**:
应用启动就绪事件监听器，探测服务端口、真实内网 IP 与接口文档端点并渲染一体化 ASCII 欢迎卡片。
_Avoid_: StartupCardListener, BannerPrinter, ReadyListener

**ProductionSanityChecker**:
生产环境（激活 `prod`、`production`、`prod-*` 或 `prod_*` Profile，忽略大小写）高危配置防呆自检器，启动期探测 Swagger 公网暴露、Payload 全量日志、H2 控制台及 SMS/Mail 测试沙箱与生产 Mock 风险（并感知容器内动态 `SmsChannelProvider` SPI 豁免纯 DB 动态模式误报）后输出安全警示。
_Avoid_: SecuritySanityChecker, ProductionGuard, StartupChecker

**DynamicCorsConfigurationSource**:
基于属性配置与 CorsOriginProvider 的动态安全跨域配置源，实施请求时动态来源判定与凭据安全反射。
_Avoid_: DynamicCorsSource, CustomCorsConfigurationSource, WebCorsSource

**DefaultCorsOriginProvider**:
基于属性配置白名单与正则表达式模式的开箱即用默认跨域来源校验提供者。
_Avoid_: SimpleCorsOriginProvider, ConfigCorsOriginProvider

**CachedBodyHttpServletRequest**:
可重复读取请求体的 HttpServletRequest 包装器，支持载荷上限拦截防 OOM 与 HTTP 200 + 413 业务错误码快速失败。
_Avoid_: BodyCacheRequest, ReReadRequest, CachedRequest

**XssHttpServletRequestWrapper**:
XSS 安全清洗 HTTP 请求包装器，拦截 Query/Form 参数与非排除 Header 并实施无害化清洗与伪协议剥离。
_Avoid_: CleanRequestWrapper, AntiXssRequestWrapper, SafeRequest

**XssStringDeserializer**:
Jackson 字符串反序列化器，在 JSON 请求体反序列化为对象属性阶段根据 XssCleaner 执行无害化清洗，支持 @XssIgnore 字段级豁免。
_Avoid_: JsonXssCleaner, XssDeserializer, StringCleanDeserializer

**ApiSignAspect**:
基于 AOP 环绕拦截的 API 数据签名防篡改切面，解析 `@ApiSign` 契约与 `SignAppPrincipal` 主体凭据，依次执行应用回退防卫、主体状态/有效期/IP 白名单校验、防重放、主副双密钥验签、Scope 授权判定、租户/用户归属上下文绑定及双向加签控制；并与 `ApiCryptoFilter` 协同支持 `Encrypt-then-Sign`（入站由过滤器前置对原始密文验签并标记防重复与上下文挂载，出站挂起待响应加密完成后对最终密文计算签名）。
_Avoid_: SignAspect, SignatureAspect, DataSignAspect

**DocDetectionHelper**:
OpenAPI/Swagger 接口文档暴露探测辅助工具，用于应用启动就绪卡片与生产高危配置防呆探测。
_Avoid_: SwaggerHelper, DocUtil, OpenApiDetector

**ContentCachingCondition**:
通用请求体可重读过滤器装配条件评估器，当开启 API 加签验签（`ateng.boot.web.sign.enabled=true`）、开启 API 传输层加解密（`ateng.boot.web.crypto.enabled=true`）或开启 Payload 采样日志（`ateng.boot.web.payload-log.enabled=true`）时按需激活 `ContentCachingFilter`，关闭时保持零包装开销。
_Avoid_: BodyCacheCondition, CachingSwitchCondition

**DrainResult**:
云原生优雅停机流量排空结果契约模型（记录模型），承载探针目标状态、实际执行标志、排水等待时长、排水开始与结束时的活跃在途请求水位（`inFlightRequestsAtStart` / `inFlightRequestsRemaining`）及诊断摘要。
_Avoid_: ShutdownResult, DrainReport, PreStopResult

**OptionItem**:
跨模块复用自 `ateng-boot-core` 的强类型标准枚举字典选项模型，作为 `EnumDictionaryRegistry` 预编译缓存与 `EnumDictionaryController` HTTP 查询接口的对外标准视图模型。
_Avoid_: EnumItemVO, DictOptionVO, SelectOption

**SecurityHeadersProperties**:
定义于 `WebProperties.SecurityHeadersProperties`（前缀 `ateng.boot.web.security-headers`）的 HTTP 安全响应头强类型配置属性组，统一纳管 `X-Content-Type-Options`、`X-Frame-Options`、`X-XSS-Protection`、`Referrer-Policy`、`Content-Security-Policy`、`Permissions-Policy` 与容器 `Server` 标头剥离策略。
_Avoid_: HeaderSecurityConfig, SecureHeaderOptions, CorsSecurityHeaders

**DefaultOperateLogStorageProvider**:
`OperateLogStorageProvider` 的开箱即用保底实现，依托受管 SLF4J 日志器以标准 JSON 格式输出 `[OPERATE_LOG]` 结构化审计记录，无外部持久化依赖即可运行；业务侧注册自定义 `OperateLogStorageProvider` Bean 时自动让位。
_Avoid_: ConsoleAuditStore, Slf4jOperateLogDao, FallbackAuditStorage

**OperateLogEvent**:
跨模块复用自 `io.github.atengk.boot.core.audit.OperateLogEvent` 的 Spring 应用事件载体，由 `OperateLogAspect` 在同步调用或 `@Async` 受管异步投递阶段协同发布，供进程内多个监听器按事件机制订阅消费 `OperateLogModel`。
_Avoid_: AuditLogEvent, OperationRecordEvent, WebOperateEvent

**OperateLogUrlStrategy**:
操作审计请求 URL 采集策略枚举，定义注解继承占位（`DEFAULT`）、原始请求路径（`RAW_URI`，全局默认）与 Spring MVC 路由模板（`BEST_MATCHING_PATTERN`，缺失时安全回退 `RAW_URI`）。
_Avoid_: UrlCollectMode, AuditUrlType, RequestUrlMode

**OperateLogUrlContext**:
传递给 `OperateLogUrlCustomizer` 的不可变 URL 定制上下文契约，承载请求对象、目标方法、`@OperateLog` 注解、生效策略、原始 URI、匹配路由模板及策略初步解析结果。
_Avoid_: UrlSanitizeContext, AuditUrlPayload

**OperateLogUrlCustomizer**:
操作审计请求 URL 轻量后置定制 `@FunctionalInterface` SPI，支持多个 Bean 按 `@Order` 顺次链式执行，允许宿主按 `OperateLogUrlContext` 对审计 `requestUrl` 实施自定义路径参数掩码或规整；执行异常或返回 `null` 时按 Fail-Safe 原则记录告警并回退既定解析值。
_Avoid_: OperateLogUrlSanitizer, UrlMasker, AuditUrlResolver

**AuditParamSanitizer**:
`@OperateLog` 与 `@WebLog` 切面共享的包内安全脱敏原语，负责合并全局 `default-exclude-params`（11 项默认敏感词基线）与注解级 `excludeParams`，并对嵌套实体、Map、Collection 与数组执行忽略大小写递归掩码及环引用防护（`[CIRCULAR_REF]` / `[EXCLUDED]`）。
_Avoid_: LogMasker, ParamFilterUtil, SensitiveArgCleaner

**CaptchaTemplate**:
图形验证码全生命周期编程式门面，负责生成图像凭据、执行严格一次一密（无论核验成败均原子消费）校验（`verify` / `verifyOrThrow`）及主动失效清理（`invalidate`）。
_Avoid_: CaptchaService, VerifyCodeManager, ImageCodeUtil

**CaptchaResult**:
不可变图形验证码生成结果契约模型（记录模型），承载随机唯一键（`captchaKey`）、Base64 Data URL 图像载荷（`imageBase64`）与有效时长秒数（`expireSeconds`）。
_Avoid_: CaptchaVO, CaptchaResponse, VerifyCodeDTO

**CaptchaStore**:
图形验证码答案状态存储的通用 SPI 接口，定义带 TTL 写入（`save`）、严格单次消费原子取删（`getAndDelete`）及主动清除（`delete`）契约。
_Avoid_: CaptchaCache, CaptchaRepository, CodeStorage

**RedissonCaptchaStore**:
基于 `RedissonClient` `RBucket` 原生原子 `getAndDelete` 与存活周期实现的分布式验证码存储（Tier 1 最高优先级）。
_Avoid_: RedissonVerifyStore, RedissonCodeCache

**RedisCaptchaStore**:
基于 `StringRedisTemplate` 与原子 `getAndDelete` 原语实现的分布式验证码存储（Tier 2 次级）。
_Avoid_: RedisVerifyStore, StringRedisCaptchaCache

**InMemoryCaptchaStore**:
基于纯 JDK `ConcurrentHashMap`、`ReentrantLock` 细粒度并发控制、软容量上限淘汰及 CAS 节流清理的单机内存验证码存储兜底实现（Tier 3 兜底）。
_Avoid_: LocalCaptchaStore, MemoryCaptchaCache

**CaptchaRenderer**:
图形验证码图像渲染 SPI 接口，定义根据展示文本与配置参数生成 Base64 Data URL 图像载荷的契约。
_Avoid_: CaptchaDrawer, ImageGenerator, CaptchaPainter

**SvgCaptchaRenderer**:
默认零系统字体依赖的纯 JDK 矢量图形渲染器，基于内置字符轮廓 `<path>` 表叠加随机旋转缩放、贝塞尔干扰曲线与噪点生成 `data:image/svg+xml;base64,...` 图像，输出不含 `<text>` 标签以防御正则直读。
_Avoid_: SvgDrawer, VectorCaptchaGenerator

**PngCaptchaRenderer**:
基于纯 JDK `BufferedImage` / `Graphics2D` 与逻辑字体渲染字符扭曲、干扰线及噪点并输出 `data:image/png;base64,...` 位图的备选图形渲染器。
_Avoid_: AwtCaptchaGenerator, BufferedImageCaptchaDrawer

**CaptchaType**:
图形验证码内容模式枚举，支持随机字符（`CHAR`）与简单加减乘算术表达式（`MATH`）。
_Avoid_: CaptchaCategory, VerifyType

**CaptchaCharType**:
随机字符模式字符集策略枚举，支持剔除易混淆字符的安全字母数字混合（`ALPHANUMERIC_SAFE`，默认）、纯数字（`NUMERIC`）、纯字母（`ALPHA`）与全量字母数字（`ALPHANUMERIC`）。
_Avoid_: CharMode, CodeCharset

**CaptchaRendererType**:
图形验证码内置渲染引擎类型枚举，支持零字体依赖矢量图（`SVG`，默认）与位图（`PNG`）。
_Avoid_: ImageFormat, RenderEngine

**CaptchaProperties**:
图形验证码运行时强类型配置属性，以 `ateng.boot.web.captcha` 为前缀，纳管开关、Key 前缀、渲染引擎、内容模式、字符集、尺寸、过期时长（`Duration`）、大小写策略、干扰强度、故障降级开关（`fail-open`）及内存兜底参数。
_Avoid_: VerifyCodeProperties, ImageCaptchaConfig

**AtengCaptchaAutoConfiguration**:
图形验证码三级自适应自动装配类，按序探测并装配 `CaptchaStore`（Redisson → Redis → InMemory）、`CaptchaRenderer`（SVG / PNG）及编程式门面 `CaptchaTemplate`。
_Avoid_: CaptchaConfig, CaptchaAutoConfig

**ApiDecrypt**:
声明式 API 传输层入站请求体解密注解，可标注于 Controller 类或方法（方法级优先，支持 `enabled=false` 局部豁免、`required=false` 灰度明文兼容与注解级 `algorithm` 覆盖）。
_Avoid_: @DecryptBody, @RequestDecrypt, @DecryptApi

**ApiEncrypt**:
声明式 API 传输层出站响应体加密注解，可标注于 Controller 类或方法（方法级优先，支持 `enabled=false` 局部豁免、`encryptError` 错误密文化开关、注解级 `algorithm` 覆盖及 `keyMode` 响应密钥模式覆盖，默认 `CryptoResponseKeyMode.DEFAULT`）。
_Avoid_: @EncryptBody, @ResponseEncrypt, @EncryptApi

**CryptoAlgorithm**:
API 传输层混合加密套件枚举，包含 `DEFAULT`（继承全局配置）、`RSA_AES_GCM`（RSA-OAEP-SHA256 + AES-256-GCM）与 `SM2_SM4_GCM`（国密 SM2 + SM4-GCM）。
_Avoid_: EncryptAlgorithm, CipherSuite, TransportCipherType

**CryptoResponseKeyMode**:
API 传输层出站响应加密密钥来源模式枚举，包含 `DEFAULT`（注解继承全局配置）、`CLIENT_PUBLIC_KEY`（默认，基于客户端公钥封装全新会话密钥）与 `REQUEST_SESSION_KEY`（纯 Web SPA 无静态私钥场景，复用本次请求 `X-Encrypt-Key` 解封的一次性对称会话密钥配合全新随机 IV 加密响应，支持无体 `GET` 密钥握手）。
_Avoid_: EncryptMode, SpaCryptoMode, KeyStrategy, ResponseEncryptMode

**ApiCryptoFilter**:
基于 `HandlerMethod` 按需生效的 API 传输层加解密过滤器（`ORDER = HIGHEST_PRECEDENCE + 90`），位于 `PayloadLoggingFilter` 与 `XssFilter` 之后以防日志明文泄露，严守 ADR-0002 不使用 `ResponseBodyAdvice` 并与 `ApiSignAspect` 协同实现物理级 `Encrypt-then-Sign`，在 `REQUEST_SESSION_KEY` 模式下支持无体请求前置解封 Fail-Fast 与局部变量作用域内存抹零。
_Avoid_: ApiEncryptFilter, CryptoAdvice, BodyCryptoFilter

**ApiCipher**:
API 传输层混合加密算法引擎 SPI 契约，定义会话密钥封装、AEAD 载荷加解密、算法匹配标识及向后兼容的 `default` 会话密钥解封与复用加解密原语契约。
_Avoid_: CryptoEngine, TransportCipher, PayloadEncryptor

**RsaAesGcmApiCipher**:
基于纯 JDK 原生 `RSA/ECB/OAEPWithSHA-256AndMGF1Padding` 与 `AES/GCM/NoPadding`（256-bit 会话密钥、12 字节 IV、128-bit Tag）的混合加解密默认引擎实现。
_Avoid_: RsaAesCipher, DefaultApiCipher

**Sm2Sm4GcmApiCipher**:
基于纯 JDK 原生国密 `SM2`（`C1C3C2` 封装且解密兼容 ASN.1 DER）与 Core `CryptoUtil` `SM4-GCM`（128-bit 会话密钥、12 字节 IV、128-bit GHASH Tag）的信创国密混合加解密引擎实现，零 Bouncy Castle 依赖。
_Avoid_: Sm2Sm4Cipher, GmApiCipher

**ApiCryptoKeyProvider**:
面向多应用（`appId`）与多密钥版本（`keyId`）平滑轮换的加解密非对称密钥检索 SPI 接口，提供服务端私钥读取、客户端公钥读取及出站活跃版本决策契约。
_Avoid_: CryptoKeyManager, ApiKeyProvider, EncryptKeyStore

**DefaultApiCryptoKeyProvider**:
基于 `WebProperties.CryptoProperties` 全局基础公私钥及 `keys.<keyId>.*` 多版本字典加载密钥的开箱即用默认提供者实现。
_Avoid_: SimpleCryptoKeyProvider, PropertiesKeyProvider

**ApiCryptoContext**:
API 传输层加解密单次调用不可变上下文载体，封装方向、算法、`appId`、`keyId`、可选服务端/客户端密钥及 AAD 附加认证数据绑定标记。
_Avoid_: CryptoParams, EncryptContext

**ApiEncryptedPayload**:
HTTP 传输层统一密文信封 JSON 模型（`{"cipherText":"<Base64>"}`），与请求/响应头加密元数据协同构成标准传输契约。
_Avoid_: CipherEnvelope, EncryptedBody, CryptoWrapper

**AtengApiCryptoAutoConfiguration**:
API 传输层混合加解密自动装配类（`ateng.boot.web.crypto.enabled=true` 时生效），条件装配 `ApiCryptoKeyProvider`、`ApiCipher` 双套件实现、`ApiCryptoFilter` 与动态 `ApiSign` 协同钩子。
_Avoid_: ApiCryptoConfig, CryptoAutoConfig

---

## Disambiguation & Errata

- **WebLogEvent**: 历史拟定审计事件载体；当前模块坚持零多余内存开销，直接由 `WebLogAspect` 结构化输出 SLF4J JSON 审计日志，无需额外中间事件模型。
- **RequestBodyCachingFilter**: 已净切移除的历史加签专用请求体缓存过滤器，统一由 `ContentCachingFilter` 与 `CachedBodyHttpServletRequest` 替代。
- **OperateLogStorageProvider#save**: 已净切移除的历史别名方法，统一使用唯一抽象契约 `store(OperateLogModel)`。
- **EnumItemVO**: 历史拟定枚举字典视图模型；当前模块统一复用 Core 底座提供的强类型 `OptionItem<T>` 标准选项模型（参见 ADR-0060）。
- **MultipartConfig**: 历史拟定文件上传配置类；100% 依托 Spring Boot 原生 `spring.servlet.multipart.*` 机制，不额外引入无谓配置包装类。
- **UserAgentUtil / UserAgentInfo**: 已解除早期 Errata 搁置限制，仍严格禁止引入重型外部 UA 规则库（ADR-0011）；现由 `ateng-boot-core` 统一提供纯 JDK 17 零依赖原生解析原语 `UserAgentUtil` 与不可变记录 `UserAgentInfo`，并由本模块 `ServletUtil` 与 `OperateLogAspect` 同步采集衔接（历史废弃别名 **`ClientInfo`** 仍保持禁用）。




