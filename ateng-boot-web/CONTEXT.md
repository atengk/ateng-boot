# Web Context

`ateng-boot-web` 负责 Web 运行时的非侵入性增强与全链路接入层治理，涵盖全链路追踪与异步计数、全局异常安全防御与多语言解析、上下文感知 Jackson 序列化与只读枚举字典、动态安全 CORS、OWASP 安全响应头、请求体可重读与直通有界采样日志、慢请求告警事件、XSS 双轨线性清洗、CIDR IP 防火墙、API 多版本路由与废弃治理、K8s 优雅停机排空、声明式操作审计、三级自适应防重幂等与限流防刷、开放平台双向加签验签、API 传输层混合加解密及纯 JDK 图形验证码。

## Language

**TraceFilter**:
在 HTTP 请求入口处提取并严格校验入站链路追踪标识（支持自定义头、W3C `traceparent` 与既有 MDC 复用，长度 `max-length` 默认 `64` 与安全字符集校验防 CRLF/超长载荷注入，非法或缺失时生成 UUID）、写入日志 MDC 与请求属性、回写响应头并在出口安全清理的高优先级 Web 过滤器（`ORDER = HIGHEST_PRECEDENCE + 0`）；覆盖 `ASYNC` 与 `ERROR` 分发，通过幂等 `AsyncListener` 精确维护在途请求计数，并动态剔除优雅停机控制面端点（`/pre-stop`、自定义 `mvc-endpoint-path` 及动态解析 Actuator `base-path`/`path-mapping`）避免在途请求自计数阻塞。
_Avoid_: LogFilter, TraceInterceptor, MDCFilter

**GlobalExceptionHandler**:
捕获 MVC 请求解析、路由分发与控制器执行全过程抛出的已知业务异常、协议与传输异常（含 `NoHandlerFoundException`、`ServletRequestBindingException`、`MultipartException` 三轨分级与客户端断连全链路降噪）及未知系统异常，透传致命 JVM `Error`（`VirtualMachineError` / `LinkageError`）与未定制的 `ResponseStatusException`，挂载 `GlobalExceptionCustomizer` 与 `ErrorMessageResolver` SPI，支持非 JSON 协商直写 JSON、可选物理 HTTP 状态码（`exception.use-http-status`）与可选结构化字段校验明细（`FieldValidationError`），对未知根异常强制生产脱敏。
_Avoid_: ExceptionAdvice, ErrorHandler, WebExceptionHandler

**ErrorMessageResolver**:
全局异常与校验错误消息解析 `@FunctionalInterface` SPI，允许外部多语言模块按目标 `Locale` 对错误消息键与 Bean Validation `MessageSourceResolvable` 执行动态译文解析，未装配实现时无损回退默认错误文案。
_Avoid_: I18nErrorResolver, ExceptionMessageProvider, ErrorTranslator

**FieldValidationError**:
不可变结构化字段校验错误记录模型（`field`、`message`），当显式开启 `ateng.boot.web.exception.include-validation-details=true` 时随 `Result.data` 返回字段级校验明细列表，默认关闭以 100% 保持既有契约兼容。
_Avoid_: ValidationFieldVO, FieldErrorItem, ParamErrorDetail

**JacksonCustomizer**:
实现 `Ordered`（尊重用户 `spring.jackson.time-zone`）的 Spring 标准构建器定制器，挂载上下文感知长整型转字符串（响应 `@JsonFormat(shape = JsonFormat.Shape.NUMBER / NUMBER_INT)` 与 Core `NumericLongSerializer` 显式数值保真覆写）、高精度 `BigDecimal` 平原输出（`WRITE_BIGDECIMAL_AS_PLAIN`）、Java 8 日期多格式容错反序列化（兼容空格与 ISO-8601 `T`/毫秒格式）与 `IBaseEnum` 通用枚举值及 Map Key 反序列化自动发现（让位显式 `@JsonCreator`）。
_Avoid_: ObjectMapperConfig, JsonConfig, JacksonConfig

**WebProperties**:
Web 运行时增强模块主配置属性类（前缀 `ateng.boot.web`），实现 Spring 原生 `Validator` 契约在启动绑定期执行 Fail-Fast 校验，统管链路追踪、授信代理、Jackson、异常响应、CORS、请求体缓存、采样日志、慢请求、安全响应头、ETag、XSS、操作审计、访问日志、优雅停机、加签验签、传输加密、启动卡片与生产自检全量配置。
_Avoid_: WebConfigProperties, AtengWebProperties

**CorsProperties**:
定义于 `WebProperties.CorsProperties`（前缀 `ateng.boot.web.cors`）的跨域策略强类型配置属性组，纳管开关、允许源模式、Opt-in 自定义协议白名单（`allowed-custom-schemes`，默认空集合保持 Fail-Closed，支持合法桌面/混合壳及扩展协议如 `tauri`/`capacitor`/`app`）、方法、请求头、暴露头、凭据与本地调试放行策略；启动期与运行期双层 Fail-Closed 禁止 `allow-credentials=true` 与 `"*"`/`"null"` 组合，并永久拦截高危/非网络语义协议黑名单与非法 RFC 3986 协议名。
_Avoid_: CrossFilter, WebCorsConfig, CorsConfiguration

**TraceUtil**:
全链路追踪 MDC 与 HTTP 上下文操作门面，提供 traceId 的安全校验读取、写入、`getOrGenerateTraceId`、`openScope`（`AutoCloseable` 作用域自动还原）与确定性清理。
_Avoid_: TraceHelper, MdcUtil, LogTraceUtil

**IpUtil**:
多级反向代理客户端真实 IP 提取工具，内置受管全局默认授信反向代理列表（`defaultTrustedProxies`，初始含 `127.0.0.1`、`::1`）；当授信代理为空时采用 Fail-Closed 直接返回规范化 `remoteAddr`；授信代理场景合并多行同名转发头（默认信任 `X-Forwarded-For`、`X-Real-IP` 及可选 RFC 7239 `Forwarded` / 可配自定义头，不向老旧次级头穿透）并逆向提取首个非授信真实 IP；`isInRange` 全量委托 Core 纯字节零 DNS 的 `CidrMatcher`（支持端口剥离与 IPv4-mapped IPv6 双向匹配）。
_Avoid_: AddressUtil, NetworkUtil, ClientIpUtil

**ServletUtil**:
Servlet 上下文与请求响应静态操作门面，基于 RequestContextHolder 安全获取当前 Request/Response 并提供 Header（含 `HEADER_USER_AGENT` 与 `getUserAgent`）、遵循 RFC 6265 的精确 Cookie 读取、JSON/AJAX 请求识别、JSON 文本直接写入、非 JSON 媒体协商直写 JSON（`requiresDirectJsonResponse` / `writeDirectJsonIfNonJsonNegotiation` / `writeDirectJson` 保留既有错误状态码）、统一防绕过路径规范化匹配（`normalizePath` / `matchesAnyPath`），以及复用 Core `FileUtil` 防路径穿越清洗的 RFC 6266/5987 流式下载与在线预览辅助（`setDownloadHeader` / `writeDownload` / `writeInline`）。
_Avoid_: WebUtil, HttpUtil, RequestUtil

**WebLog**:
Web 接口审计日志注解，支持标注于 Controller 类或方法上，提供操作描述、入参/出参打印控制、耗时观测与敏感参数排除配置（自动叠加 `ateng.boot.web.log.default-exclude-params` 全局 14 项默认脱敏基线，支持嵌套对象与集合忽略大小写递归掩码）。
_Avoid_: ApiLog, AuditLog, RequestLog, LogOperation

**WebLogAspect**:
基于 AOP 环绕拦截的 Web 接口审计日志切面，由 `ateng.boot.web.log.enabled` 开关驱动装配，自动提取客户端真实 IP、感知链路追踪 traceId、过滤大文件与流式对象防 OOM，并在方法成功或异常时统一输出结构化审计日志。
_Avoid_: ApiLogAspect, AuditLogAspect, RequestLogAspect

**Idempotent**:
Web 接口防重幂等注解，可声明于 Controller 类或方法上，定义幂等请求头（`header` / `headerRequired`，支持标准 `Idempotency-Key`）、安全 `SpelUtil` 表达式、锁定超时时长（TTL）、成功即时释放（`delKeyOnSuccess`）与异常自动释放策略。
_Avoid_: RepeatSubmit, PreventDuplicate, Idempotence, NoRepeat

**IdempotentProperties**:
防重幂等模块运行时配置属性类（前缀 `ateng.boot.web.idempotent`），实现 Spring 原生 `Validator` 契约，纳管开关（`enabled`）、键前缀（`key-prefix`）、故障降级策略（`fail-open`）及单机内存兜底存储参数（`in-memory.max-capacity` / `clean-interval`）。
_Avoid_: IdempotentConfig, RepeatSubmitProperties

**IdempotentAspect**:
基于 AOP 环绕拦截的接口防重幂等切面（`@Order(300)`），复用 Core 安全只读 `SpelUtil` 与反脱敏确定性指纹，为每次抢占生成唯一 `ownerToken` 实施原子加锁与属主校验安全释放；默认 `fail-open=false`（Fail-Closed 严格阻断），开启 `fail-open=true` 且分布式存储异常时自动降级回退至受管配置的进程内 `InMemoryIdempotentKeyStore` 并在容器关闭时确定性销毁。
_Avoid_: IdempotentInterceptor, RepeatSubmitAspect, DuplicateAspect

**IdempotentKeyStore**:
幂等键状态存储与锁操作的通用 SPI 接口，定义原子加锁（`tryLock` 含带 `ownerToken` 重载）、属主校验原子释放（`unlock` 含带 `ownerToken` 重载）与状态探针（`isLocked`）对称契约。
_Avoid_: LockStore, IdempotentManager, KeyStorage, DistributedLockStore

**InMemoryIdempotentKeyStore**:
基于 JDK 原生并发容器、`System.nanoTime()` 单调时钟、`ownerToken` 原子校验、防并发风暴门闩与软容量上限淘汰的单机内存幂等存储默认实现，提供零外部依赖的开箱即用保障。
_Avoid_: LocalKeyStore, MemoryLockStore, SimpleKeyStore

**RedisIdempotentKeyStore**:
基于 Spring Data Redis `SET NX PX` 与原子 Lua 属主校验删锁的分布式幂等存储实现，作为 Tier 2 次级分布式存储提供者。
_Avoid_: DistributedRedisStore, RedisLockStore

**RedissonIdempotentKeyStore**:
基于 RedissonClient `StringCodec` 原子抢占与原子 Lua 属主校验删锁的分布式幂等存储实现，作为 Tier 1 最高优先级分布式存储提供者。
_Avoid_: RedissonLockStore, RedissonStore

**AtengIdempotentAutoConfiguration**:
防重幂等三级自适应统一自动装配类，显式在 `RedissonAutoConfiguration`、`RedissonAutoConfigurationV2`、`AtengRedisAutoConfiguration`、`RedisAutoConfiguration` 与 `AtengAsyncAutoConfiguration` 之后装配 Tier 1 / Tier 2 / Tier 3 存储及 `IdempotentAspect`。
_Avoid_: IdempotentConfig, IdempotentAspectAutoConfiguration

**RateLimiter**:
Web 接口防刷限流可重复注解（`@Repeatable(RateLimiters.class)`），可声明于 Controller 类或方法上，定义时间窗口、请求次数阈值、限流维度（含 `LimitType.HEADER` 搭配 `headerName`）、路由作用域（`globalScope`）与安全 `SpelUtil` 业务键。
_Avoid_: Limit, RateLimit, TrafficControl, FlowControl

**RateLimiters**:
`@RateLimiter` 的可重复容器注解，支持在同一接口或类上叠加声明多条不同维度的限流规则，切面按声明顺序依次快速失败判定并输出最紧绷规则的剩余许可头。
_Avoid_: RateLimitGroup, MultiRateLimiter, Limits

**RateLimitResult**:
不可变单次原子限流判定结果记录模型（`acquired`、`remaining`、`retryAfterMillis`），由 `RateLimiterStore#tryAcquireWithResult` 在单次原子调用中返回，支撑零额外 RTT 的精确 `X-RateLimit-Remaining` 与 `Retry-After` 计算。
_Avoid_: LimitDecision, RateAcquireResult, AcquireOutcome

**RateLimiterProperties**:
限流治理模块运行时配置属性类（前缀 `ateng.boot.web.ratelimit`），实现 Spring 原生 `Validator` 契约，纳管开关、键前缀、`fail-open`、响应头输出、物理 HTTP 429 状态码开关（`use-http-status`）、空闲 TTL 与内存兜底参数。
_Avoid_: RateLimitConfig, LimitProperties

**RateLimiterAspect**:
基于 AOP 环绕拦截的接口限流切面（`@Order(200)`），支持单条与 `@RateLimiters` 组合限流，默认将 `HTTP Method + 规范化路由模板` 纳入限流键防跨接口串桶与路径参数绕过（支持 `globalScope=true` 跨接口共享），匿名 `USER`/`TENANT` 回退客户端 IP 隔离，复用 Core 安全 `SpelUtil` 与懒加载过滤敏感头的只读请求头视图，并在 `include-headers=true` 时输出精确 `X-RateLimit-Limit` / `X-RateLimit-Remaining` 与 `Retry-After` 响应头。
_Avoid_: LimitAspect, RateLimitInterceptor, FlowAspect

**RateLimiterStore**:
限流状态统计与许可扣减的通用 SPI 接口，完备提供原子获取许可（`tryAcquire` 及单次返回 `RateLimitResult` 的 `tryAcquireWithResult`）、只读查询剩余许可（`getAvailablePermits`）与状态清理重置（`reset`）契约。
_Avoid_: LimitStore, RateLimiterManager, RateLimitStorage

**CorsOriginProvider**:
动态跨域来源校验与提供者 `@FunctionalInterface` SPI 接口，定义根据传入 Origin 动态判定是否允许跨域访问的契约。
_Avoid_: OriginValidator, CorsProvider, AllowedOriginProvider

**ApiSign**:
Web 接口数据签名与防篡改注解，声明于 Controller 方法或类上，提供双向或单向验签与加签控制、防重放时效配置、注解级算法路由属性 `algorithm`（默认 `SignAlgorithm.DEFAULT` 跟随全局配置，可按接口覆盖 `HMAC_SHA256` / `RSA` / `SM2`）以及入站授权范围声明（`scopes` 与 `scopeMode`）；出站响应加签严格遵守 Fail-Closed 语义，失败或缺失私钥时抛出受控异常。
_Avoid_: Sign, DataSign, Signature, SecureApi

**SignCanonicalVersion**:
API 签名规范化待签串协议版本枚举，支持 `V1`（默认，保持存量客户端 100% 线缆兼容）与 `V2`（将 `appId` 绑定进待签串并对 Query 参数执行 RFC 3986 百分号编码以根除跨应用与参数边界碰撞）。
_Avoid_: CanonicalProtocol, SignProtocolVersion

**AtengApiSignAutoConfiguration**:
API 双向加签验签自动装配类（`ateng.boot.web.sign.enabled=true` 时生效），条件装配 `SignKeyProvider`、三算法 `ApiSigner` 与 `ApiSignAspect`。
_Avoid_: ApiSignConfig, SignAutoConfig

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
声明式企业级操作审计注解，声明于 Controller 类或方法上，定义模块、操作类型、业务描述、敏感参数排除（自动叠加 `ateng.boot.web.operate-log.default-exclude-params` 全局 14 项默认脱敏基线）及请求 URL 采集策略（`urlStrategy`，默认 `OperateLogUrlStrategy.DEFAULT` 继承全局配置）。
_Avoid_: OperationLog, SysLog, UserLog, ActionLog

**OperateLogAspect**:
基于 AOP 环绕拦截的结构化操作审计切面，在异步派发前于请求线程同步采集四维全链路上下文、按四阶优先级（方法注解 > 类级注解 > 全局 `templateUrls` > 全局 `urlStrategy`）并经 `OperateLogUrlCustomizer` 解析后的请求 URL，以及净化限长后的 `User-Agent` / 解析结果，并在出参联动视图脱敏（守卫 ADR-0012 内存真明文）。
_Avoid_: SysLogAspect, AuditAspect, ActionAspect

**OperateLogProperties**:
定义于 `WebProperties.OperateLogProperties`（前缀 `ateng.boot.web.operate-log`）的操作审计强类型配置属性组，统管总开关（`enabled`）、14 项默认脱敏基线（`defaultExcludeParams`）、入出参/异常截断上限、URL 采集策略与 Ant 路径模板规则（`urlStrategy`、`templateUrls`）及同步客户端 UA 采集与解析防御参数（`collectUserAgent`、`parseUserAgent`、`userAgentMaxLength`）。
_Avoid_: AuditProperties, LogAspectProperties, OperateLogConfig

**OperateLogStorageProvider**:
操作审计存储解耦 `@FunctionalInterface` SPI 接口，以 `store(OperateLogModel)` 作为唯一抽象契约，支持自定义接入数据库、ES 或 Kafka。
_Avoid_: AuditStore, LogStorage, OperateLogDao, AuditStorageProvider, OperateLogStorageProvider#save

**AtengGracefulShutdownHandler**:
云原生优雅停机排空生命周期处理器，协调就绪探针反转、两阶段自适应排空等待（`drain-timeout` / `quiet-period` / `poll-interval`）、SmartLifecycle 兜底与原子幂等防重入。
_Avoid_: GracefulShutdownManager, PreStopHandler, DrainService

**SlowRequestFilter**:
长耗时慢请求性能主动告警过滤器（`ORDER = HIGHEST_PRECEDENCE + 50`），基于 `System.nanoTime()` 统计同步与非流式异步请求耗时，严格核验响应状态/MIME 防伪造请求头绕过、智能放行 WebSocket/SSE 及附件导出下载，超限时输出防 CRLF 单行 WARN 告警并发布 `SlowRequestEvent`。
_Avoid_: SlowFilter, LatencyFilter, RequestTimeoutFilter

**SlowRequestEvent**:
慢请求告警 Spring 应用事件载体，封装 HTTP 方法、规范化 URI、状态码、耗时（ms）、阈值（ms）、客户端 IP 与 `traceId`，便于下游对接告警通知或 Prometheus 指标采集。
_Avoid_: SlowHttpEvent, LatencyAlertEvent

**SlowRequestProperties**:
定义于 `WebProperties.SlowRequestProperties`（前缀 `ateng.boot.web.slow-request`）的慢请求监控强类型配置属性组，统管开关（`enabled`）、慢请求判定阈值（`threshold`）、白名单路径（`excludeUrls`）、下载响应跳过开关（`skipDownloadResponses`）与扩展跳过媒体类型列表（`skipContentTypes`）。
_Avoid_: SlowRequestConfig, SlowFilterProperties

**PayloadLoggingFilter**:
HTTP 请求与响应双向安全采样日志过滤器（`ORDER = HIGHEST_PRECEDENCE + 40`），采用直通透传 + 旁路有界捕获机制（`BoundedPayloadCaptureResponseWrapper`）根除大文件下载 OOM 与 SSE 推流阻塞，内置 MIME 过滤、强类型截断、可配扩展敏感词与边界兜底掩码、防 CRLF 清洗、异步 `AsyncListener` 精确耗时与单行聚合输出。
_Avoid_: HttpDumpFilter, RequestResponseLogFilter, BodyPrintFilter

**BoundedPayloadCaptureResponseWrapper**:
直通透传并旁路有界捕获响应体前 `maxPayloadSize + 1` 字节的 `HttpServletResponseWrapper`，写操作零阻塞直达底层流、遇二进制/SSE/附件下载自动熔断旁路缓冲，杜绝日志采样引发 OOM 或 SSE 卡死。
_Avoid_: CachingPayloadResponseWrapper, BoundedResponseWrapper

**SecurityHeadersFilter**:
高优先级 HTTP 安全响应头防御与容器指纹清洗过滤器（`ORDER = HIGHEST_PRECEDENCE + 5`，覆盖 `ERROR` 分发与前置 403/413 短路响应），注入 OWASP 现代基线安全头（`nosniff`、`SAMEORIGIN`、`X-XSS-Protection: 0`、`Referrer-Policy` 及可选 HSTS/CSP/Permissions-Policy/COOP/CORP/COEP），并抹除 `Server` 与 `X-Powered-By` 容器版本指纹。
_Avoid_: SecurityFilter, HeaderFilter, SafeHeaderFilter

**XssFilter**:
XSS 跨站脚本安全清洗过滤器（`ORDER = HIGHEST_PRECEDENCE + 80`），基于规范化路径排除白名单协调 `XssHttpServletRequestWrapper`（Query/Form 与可选非排除 Header，自动豁免签名/加密/追踪/版本头）与 MVC 专属拷贝 `ObjectMapper` 挂载的 `XssStringDeserializer`，严守绝不污染内部 `JsonUtil` 的“内存真明文”不变量。
_Avoid_: AntiXssFilter, CleanFilter, ScriptFilter

**ApiVersion**:
声明式 API 多版本控制注解，配合 Spring MVC 原生 `RequestCondition` 挂载 URI 路径版本（`/v{version}/` 或 `{version}` 占位）与请求头版本（`X-API-Version`）精准或向下兼容分流，并支持 `deprecated` / `sunset` 声明触发 RFC 8594 废弃响应头。
_Avoid_: VersionMapping, ApiV, VersionControl

**ApiVersionMatchMode**:
API 多版本匹配策略枚举，支持精确匹配（`EXACT`，默认）与向下兼容匹配（`COMPATIBLE`，客户端请求版本自动路由至 `<= requestedVersion` 的最高可用版本）。
_Avoid_: VersionStrategy, VersionResolveMode

**ApiVersionDeprecationInterceptor**:
API 多版本废弃治理 Spring MVC 拦截器，读取命中端点上的 `@ApiVersion(deprecated, sunset)` 声明，自动注入 RFC 8594 标准 `Deprecation: true` 与 `Sunset` 响应头。
_Avoid_: VersionSunsetFilter, DeprecatedApiInterceptor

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

**AtengWebAutoConfiguration**:
Web 运行时增强核心自动装配类，按确定性优先级注册全链路追踪、安全响应头、动态 CORS、请求体可重读、直通采样日志、慢请求监控、ETag、XSS 双轨隔离、全局异常处理、Jackson 定制、审计切面、授信代理基线同步（含 `DisposableBean` 复位）、启动就绪卡片与生产自检器。
_Avoid_: WebAutoConfig, AtengWebConfig

**AtengIpAccessControlAutoConfiguration**:
IP 访问控制自动装配类，条件装配路径级 `IpAccessControlFilter` 与注解级 `IpAccessControlAspect`，并同步全局与模块级授信反向代理清单。
_Avoid_: IpFirewallConfig, IpAutoConfig

**AtengApiVersionAutoConfiguration**:
API 多版本路由自动装配类，条件装配 `ApiVersionRequestMappingHandlerMapping`（含冲突自检告警）与 `ApiVersionDeprecationInterceptor`。
_Avoid_: ApiVersionConfig, VersionAutoConfig

**AtengGracefulShutdownAutoConfiguration**:
云原生优雅停机自动装配类，显式在 `WebEndpointAutoConfiguration` 之前注册 `AtengGracefulShutdownHandler`、`PreStopEndpoint`（含默认 `PathMapper`）或降级 `PreStopController`。
_Avoid_: ShutdownAutoConfig, GracefulShutdownConfig

**AtengEnumDictionaryAutoConfiguration**:
枚举字典自动装配类，显式在 `MessageSourceAutoConfiguration`、`AtengI18nAutoConfiguration` 与 `WebMvcAutoConfiguration` 之后装配 `EnumDictionaryRegistry` 与可选 `EnumDictionaryController`。
_Avoid_: EnumDictConfig, DictAutoConfig

**EnumDictionaryRefreshEvent**:
枚举字典多语言缓存刷新 Spring 应用事件，支持按指定 `Locale` 精准失效或全量清空 `EnumDictionaryRegistry` 本地化缓存。
_Avoid_: DictCacheClearEvent, EnumRefreshEvent

**EnumDictionaryRegistry**:
枚举字典启动期扫描注册中心，采用不可变快照与 Core `ConcurrentLruCache`（单调时钟 + 防 `Accept-Language` 投毒 + 零虚拟线程 Pinning）维护多语言字典缓存，对外防御拷贝 `OptionItem` 防止缓存污染，提供 `clearLocalizedCache` 并监听 `EnumDictionaryRefreshEvent` 及解耦外部 `*MessageRefreshEvent` 自动失效。
_Avoid_: EnumManager, DictRegistry, EnumCache

**EnumDictionaryController**:
提供对外只读枚举字典查询的 HTTP 控制器，遵循统一 Result 响应契约，提供单个查询、受 `max-batch-size` 防 DoS 保护的批量合并及全量目录检索端点，并回写 `Vary: Accept-Language` 与可选 `Cache-Control` 缓存头。
_Avoid_: EnumController, DictController, EnumEndpoint

**BaseEnumDeserializer**:
Jackson 泛型值与 Map Key 反序列化定制器，拦截未标注显式 `@JsonCreator` 的 `IBaseEnum` 实现类型，执行防整数截断值域校验与 `Locale.ROOT` 大小写不敏感常量名查找，将整数或字符串状态码安全解析为强类型枚举实例。
_Avoid_: EnumJsonDeserializer, BaseEnumJsonCreator

**SignAlgorithm**:
API 数据签名算法枚举，包含 `DEFAULT`（注解继承全局配置）、`HMAC_SHA256` 对称哈希、`RSA` 非对称与 `SM2` 国密非对称算法。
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
基于 RedissonClient `RScript` 与 `StringCodec` 的 1-RTT 原子连续令牌桶 Lua 分布式限流存储实现（Tier 1 最高优先级），单次原子完成配额计算、扣减、自适应空闲 TTL（`max(window * 2, minIdleTtl)`）刷新与精确 `Retry-After` 返回，速率变更即时生效。
_Avoid_: RedissonLimitStore, DistributedRedissonStore

**AtengRateLimiterAutoConfiguration**:
限流治理三级自适应自动装配类，负责按序探测 Redisson/Redis/InMemory 存储并装配 RateLimiterAspect。
_Avoid_: RateLimiterAutoConfig, RateLimiterConfiguration

**PreStopEndpoint**:
基于 Spring Boot Actuator 的云原生 Pod 生命周期流量排空端点，暴露 /actuator/pre-stop。
_Avoid_: PreStopActuator, DrainEndpoint

**PreStopController**:
无 Actuator 依赖时的轻量级 Spring MVC 流量排空控制器，暴露 `/pre-stop`（默认 `GET` 只读返回状态快照、`POST` 触发排空，受 `PreStopAccessGuard` 守卫）。
_Avoid_: PreStopMvcController, ShutdownController

**PreStopAccessGuard**:
云原生 `/pre-stop` 与 `/actuator/pre-stop` 端点最小权限访问守卫，仅校验物理直连 `request.getRemoteAddr()`（绝不读取 `X-Forwarded-For` 防伪造，默认仅允许 `127.0.0.1`/`::1`）与可选恒定时间 `X-Pre-Stop-Token` 令牌，防止公网或内网未授权摘流 DoS。
_Avoid_: PreStopAuthFilter, ShutdownGuard, PreStopInterceptor

**ApplicationReadyCardListener**:
应用启动就绪事件监听器，探测服务端口、真实内网 IP 与接口文档端点并渲染一体化 ASCII 欢迎卡片。
_Avoid_: StartupCardListener, BannerPrinter, ReadyListener

**ProductionSanityChecker**:
生产环境（激活 `prod`、`production`、`prod-*` 或 `prod_*` Profile，忽略大小写）高危配置防呆自检器，启动期探测 Swagger 公网暴露、Payload 全量日志、H2 控制台及 SMS/Mail 测试沙箱与生产 Mock 风险（并感知容器内动态 `SmsChannelProvider` SPI 豁免纯 DB 动态模式误报）后输出安全警示。
_Avoid_: SecuritySanityChecker, ProductionGuard, StartupChecker

**DynamicCorsConfigurationSource**:
基于属性配置与 `CorsOriginProvider` 的动态安全跨域配置源，在委托 `CorsOriginProvider` 前统一结合 `CorsProperties.allowedCustomSchemes` 执行严格 Origin 语法、永久危险协议黑名单与防绕过校验，并实施请求时动态来源判定与凭据安全反射。
_Avoid_: DynamicCorsSource, CustomCorsConfigurationSource, WebCorsSource

**DefaultCorsOriginProvider**:
基于 `CorsProperties` 配置白名单的结构化跨域来源校验提供者，采用严格 `URI` 解析校验精确来源、`scheme + *.subdomain + port` 子域通配、仅限 `http`/`https` 的精确 `localhost`/`127.0.0.1`/`[::1]` 本地开发放行，以及经 `allowedCustomSchemes` Opt-in 授权且不在永久危险协议黑名单内的自定义协议显式白名单匹配（要求显式声明协议前缀、不套用默认端口 `80`、不被无协议或通配协议规则隐式吸收），并拒绝 `"null"` 与控制字符。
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
`@OperateLog` 与 `@WebLog` 切面共享的包内安全脱敏原语，负责合并全局 `default-exclude-params`（14 项默认敏感词基线）与注解级 `excludeParams`，并对嵌套实体、Map、Collection 与数组执行忽略大小写递归掩码及环引用防护（`[CIRCULAR_REF]` / `[EXCLUDED]`）。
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
基于 Core `ConcurrentLruCache`（O(1) LRU 软容量淘汰、单调时钟与 `ReentrantLock` 零虚拟线程 Carrier Pinning）的单机内存验证码存储兜底实现（Tier 3 兜底）。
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

**CryptoAadMode**:
API 传输层混合加密 AEAD 附加认证数据（AAD）绑定模式枚举，支持 `NONE`（不绑定）、`STANDARD`（兼容既有 `bind-aad=true`，绑定 `appId|keyId|alg`）与 `STRICT`（长度前缀绑定 `direction|method|uri|appId|keyId|alg`，防御跨接口密文移植与跨方向反射攻击）。
_Avoid_: AadPolicy, CryptoAadStrategy

**ApiCipherInput**:
API 传输层加解密入参载体模型，封装会话密钥密文、随机 IV 与载荷密文信封元数据。
_Avoid_: CipherRequest, DecryptPayload

**ApiCipherResult**:
API 传输层加解密出参载体模型，封装加密后的封装会话密钥、随机 IV 与 Base64 载荷密文。
_Avoid_: CipherResponse, EncryptOutput

**ApiCryptoResponseWrapper**:
API 传输层出站响应加密专用有界缓冲包装器，负责按 `max-body-size` 拦截缓冲明文 JSON，并在遇到二进制流、SSE、`Content-Disposition: attachment`、`sendError`/`sendRedirect` 时无损切换直通透传。
_Avoid_: CryptoResponseBuffer, EncryptResponseWrapper

**DecryptedBodyHttpServletRequest**:
API 传输层入站解密后替换请求体流的 `HttpServletRequestWrapper`，同步覆写 `Content-Length` 头与 UTF-8 字符集/媒体类型，并在过滤器 `finally` 中确定性抹零明文字节数组。
_Avoid_: PlainBodyRequest, DecryptedRequestWrapper

**AtengApiCryptoAutoConfiguration**:
API 传输层混合加解密自动装配类（`ateng.boot.web.crypto.enabled=true` 时生效），显式在 `JacksonAutoConfiguration` 与 `WebMvcAutoConfiguration` 之后条件装配 `ApiCryptoKeyProvider`、`ApiCipher` 双套件实现、`ApiCryptoFilter` 与动态 `ApiSign` 协同钩子。
_Avoid_: ApiCryptoConfig, CryptoAutoConfig

---

## Disambiguation & Errata

- **WebLogEvent**: 历史拟定审计事件载体；当前模块坚持零多余内存开销，直接由 `WebLogAspect` 结构化输出 SLF4J JSON 审计日志，无需额外中间事件模型。
- **RequestBodyCachingFilter**: 已净切移除的历史加签专用请求体缓存过滤器，统一由 `ContentCachingFilter` 与 `CachedBodyHttpServletRequest` 替代。
- **OperateLogStorageProvider#save**: 已净切移除的历史别名方法，统一使用唯一抽象契约 `store(OperateLogModel)`。
- **EnumItemVO**: 历史拟定枚举字典视图模型；当前模块统一复用 Core 底座提供的强类型 `OptionItem<T>` 标准选项模型（参见 ADR-0060）。
- **MultipartConfig**: 历史拟定文件上传配置类；100% 依托 Spring Boot 原生 `spring.servlet.multipart.*` 机制，不额外引入无谓配置包装类。
- **UserAgentUtil / UserAgentInfo**: 已解除早期 Errata 搁置限制，仍严格禁止引入重型外部 UA 规则库（ADR-0011）；现由 `ateng-boot-core` 统一提供纯 JDK 17 零依赖原生解析原语 `UserAgentUtil` 与不可变记录 `UserAgentInfo`，并由本模块 `ServletUtil` 与 `OperateLogAspect` 同步采集衔接（历史废弃别名 **`ClientInfo`** 仍保持禁用）。




