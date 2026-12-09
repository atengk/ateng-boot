# HTTP Context

`ateng-boot-http` 负责基于 Spring 6 原生 `RestClient` 与 JDK 17+ 体系的高并发、生产级 HTTP 远程通信底座，兼顾命令式流畅操作与声明式接口契约，杜绝重型第三方包装框架。

## Language

**HttpTemplate**:
HTTP 模块命令式操作核心门面具体类，提供对称的动词 CRUD、RFC 5789 PATCH、HEAD/OPTIONS 元数据拉取、application/x-www-form-urlencoded 标准表单提交、大文件与 SSE 文本行零缓冲流式传输、ResponseEntity 完整实体包装、`withDefaultOptions` 默认选项衍生（含 `RequestOptions.externalSafe()`）及单次 RequestOptions 动态覆盖能力。
_Avoid_: RestTemplate, HttpUtil, WebClient, HttpClientHelper

**ApacheHttpClient5Factory**:
基于 Apache HttpClient 5 生产级池化连接管理器的物理连接工厂，提供后台空闲与过期连接自动驱逐、借出保活探测、快速失败租借、Opt-in 禁 3xx 重定向与安全 `DnsResolver` 挂载能力。
_Avoid_: OkHttpFactory, PoolingClientFactory, HttpClientFactory

**JdkHttpClientFactory**:
基于 JDK 17 原生 HttpClient 的传输工厂实现，作为无 HttpClient 5 运行时环境下的零依赖优雅降级底座，支持 `Redirect.NEVER`/`NORMAL` 切换与建连前安全主机校验。
_Avoid_: SimpleClientHttpRequestFactory, FallbackClientFactory

**RequestOptions**:
单次 HTTP 请求维度的不可变动态参数配置载荷，支持覆盖单次建联超时（`connectTimeout`）与读取超时（`readTimeout`）、单次 3xx 重定向控制（`followRedirects`）、注入自定义 Header、结构化 Query 参数、URI 模板变量、显式业务上下文/TraceId 透传开关（含 `externalSafe()` / `disableContextPropagation()`）及归属命名客户端标识（`clientName`）。
_Avoid_: HttpOptions, RequestConfig, CallOptions

**HttpRequestContextHolder**:
HTTP 单次请求与方法级动态上下文持有者，基于受管 `ThreadLocal` 维护单次请求或 `@HttpTimeout` 的 `readTimeout`、`connectTimeout`、单次 `followRedirects` 及跨拦截器显式 `clientName` 路由标识，严格遵循 `try-finally` 现场还原不变量，杜绝线程池与虚拟线程复用污染。
_Avoid_: TimeoutContext, HttpThreadLocal, RequestContext

**HttpRemoteException**:
HTTP 远程通信统一语义化业务异常（继承 Core 模块 BusinessException），封装远端 HTTP 状态码、请求方法、URI、安全截断的响应体及统一错误码，提供 getResponseBodyAs 强类型结构化错误载荷解析能力。
_Avoid_: RestClientException, RemoteException, HttpCallException

**HttpErrorHandler**:
Spring 6 RestClient 统一出站错误响应处理器，拦截 4xx/5xx 响应，杜绝黑盒剥壳，安全提取错误载荷并转译为 HttpRemoteException。
_Avoid_: ResponseErrorHandler, ErrorInterceptor, HttpErrorDecoder

**HttpClient5Customizer**:
底层 Apache HttpClient 5 构建过程的函数式定制器 SPI，允许下游在不覆盖自动装配的前提下深度微调连接管理与 Socket 策略。
_Avoid_: HttpClientCustomizer, HttpCustomizer

**TraceContextInterceptor**:
出站 HTTP 请求四维上下文透传与非信任域隔离拦截器，自动捕获 MDC 链路追踪标识、租户标识与用户标识注入标准请求头，支持零信任默认隔离与显式关闭 TraceId/上下文头透传，在目标为非信任域时执行物理安全剥离。
_Avoid_: ContextInterceptor, HeaderInterceptor, TraceFilter

**HttpLoggingInterceptor**:
出站 HTTP 结构化日志拦截器，提供四级日志开关、终端可复现 cURL 脚本打印、敏感 Header 与 URL Query 参数动态掩码脱敏及大响应体容量安全截断。
_Avoid_: LoggingInterceptor, HttpLogger, CurlInterceptor

**HttpRetryInterceptor**:
出站弹性重试拦截器，深度接入 Core 模块 RetryUtil 函数式引擎，针对幂等动词在遭遇网络 I/O 抖动与 429/502/503/504 异常时执行指数退避重试与随机抖动打散，自适应解析 RFC 7231 / RFC 6585 Retry-After 响应头精准覆盖退避时延。
_Avoid_: RetryInterceptor, BackoffInterceptor, SpringRetryTemplate

**HttpResultCode**:
HTTP 远程通信专职语义化结果码枚举（实现 Core 模块 IResultCode 契约），精准区分远程下游客户端错误（40001）、下游服务端内部错误（50001）、网络调用超时（50004）及网关不可达（50002）。
_Avoid_: ResultCode, HttpResponseCode, ErrorCode

**HttpClient**:
声明式 HTTP 客户端核心标记注解，用于修饰 Spring 6 远程契约接口并显式绑定命名客户端标识、BaseUrl、占位符及 fallback 本地优雅降级实现类。
_Avoid_: FeignClient, RetrofitClient, HttpApi, RemoteService

**HttpTimeout**:
声明式 HTTP 超时控制注解，支持标注于 @HttpClient 接口类或特定方法上，提供微粒度建联超时与读取超时覆盖控制，调用时现场还原防线程复用污染。
_Avoid_: Timeout, ReadTimeout, RequestTimeout

**EnableHttpInterfaces**:
声明式 HTTP 客户端接口包扫描驱动注解，自动导入 HttpInterfaceRegistrar 扫描指定候选包路径并向 Spring 容器注册代理工厂 Bean。
_Avoid_: EnableFeignClients, ScanHttpInterfaces, EnableHttpServices

**HttpInterfaceRegistrar**:
基于 Spring 原生 ImportBeanDefinitionRegistrar 的轻量级包扫描注册器，负责解析带有 @HttpClient 注解的接口元数据并动态注入 HttpInterfaceFactoryBean。
_Avoid_: FeignClientsRegistrar, HttpClientScanner, HttpServiceRegistrar

**HttpInterfaceFactoryBean**:
声明式 HTTP 接口动态代理工厂 Bean（实现 Spring FactoryBean 契约），负责自适应桥接 RestClient 并基于 Spring 6 原生 HttpServiceProxyFactory 生成强类型代理实例。
_Avoid_: HttpProxyFactoryBean, FeignClientFactoryBean, DynamicHttpProxy

**RestClientRegistry**:
多命名客户端 RestClient 实例集中纳管注册表，提供按 clientName 的配置融合（BaseUrl/超时/默认请求头/隔离性）与单例实例缓存。
_Avoid_: ClientManager, HttpClientContainer, RestClientPool

**MockServerProviderController**:
样例工程内置的 `@Profile("!local")` 离线 HTTP 回环仿真控制器，挂载于 `/mock/provider/*`，为 `HttpTemplate` 与声明式客户端提供真实的物理网络端点，保证请求穿越真实网络 Socket 与全链路拦截器，实现 100% 离线自洽自验。
_Avoid_: MockServerProvider, WireMockServer, TestHttpServer, MockApiServer

**ClientScopedHttpRequestFactory**:
客户端级作用域请求工厂包装器，将全局连接池物理工厂与特定命名客户端的超时、代理、TLS 等个性化配置进行安全绑定，确保各客户端共享底层物理连接池的同时保持逻辑配置独立。
_Avoid_: ScopedFactory, ClientFactoryWrapper, CustomRequestFactory

**HttpSslUtil**:
基于 JDK 17 标准安全包与 Apache HttpClient 5 构建的 TLS/mTLS 专用证书与安全上下文加载工具，提供 X.509 凭据解析、双向认证 KeyStore/TrustStore 初始化与安全校验能力。
_Avoid_: SslUtil, CertUtil, TlsHelper

**HttpDnsResolver**:
引擎无关的 HTTP DNS 解析器扩展 SPI，在 Apache HttpClient 5 中桥接底层 `DnsResolver`、在 JDK 17 引擎中于建连前执行解析与安全策略核验。
_Avoid_: DnsService, CustomDnsResolver

**HttpHostAddressValidator**:
出站目标网络地址安全校验器函数式 SPI，内建 `publicOnly()` 默认联动 `ateng-boot-core` `NetUtil.isInternalOrReservedAddress` 执行 Fail-Closed 内网/保留地址判定。
_Avoid_: IpValidator, HostFilter, SsrfChecker

**SafeDnsResolver**:
装饰器式安全 DNS 解析器，对解析得到的全部 `InetAddress` 记录执行原子白名单校验（默认任意记录命中受限地址即整批中止），消除 SSRF 与 DNS Rebinding 窗口。
_Avoid_: SecureDns, FilteringDnsResolver

**SafeApacheDnsResolver**:
Apache HttpClient 5 `DnsResolver` 安全适配器，将 `HttpDnsResolver`/`SafeDnsResolver` 或既有 Apache `DnsResolver` 包装后注入连接池管理器，确保域名解析与 TCP Socket 建连共用同一受检 IP。
_Avoid_: ApacheDnsAdapter, CustomApacheDnsResolver

**BlockedHostException**:
继承自 `java.net.UnknownHostException` 的安全主机拦截受检异常，携带被拦截主机名与目标 `InetAddress`，触发 `HttpRetryInterceptor` 零重试快速失败透传。
_Avoid_: SsrfException, HostDeniedException

