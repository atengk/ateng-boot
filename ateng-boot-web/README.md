# ateng-boot-web Web 运行时增强套件

> 提供基于 Filter 的全链路追踪、全局统一异常安全防御拦截、Jackson 53 位精度防失真与时间格式化、自适应幂等防重、自适应限流、动态安全 CORS、双向加签验签、API 传输层混合加解密与 Encrypt-then-Sign 协同、审计日志与安全流式文件下载辅助。

---

## 0. 特性与公共 API 全景速查矩阵 (100% 覆盖)

| 特性分类 | 特性名称 | 核心门面 / 注解 / SPI | 关键配置项 (`ateng.boot.*`) | 关键 API 签名 / 核心行为 | 锚定验证源头 (*Test / Sample) |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **Web 全局开关** | Web 模块总控自动装配 | `WebProperties`, `AtengWebAutoConfiguration` | `ateng.boot.web.enabled` | 总体开关控制所有 Web 过滤器、Jackson 定制与增强切面是否自动装配（默认 `true`） | `AtengWebAutoConfigurationTest.java` |
| **链路追踪** | HTTP 链路追踪过滤器与门面 | `TraceFilter`, `TraceUtil` | `ateng.boot.web.trace.enabled`, `header` (或 `header-name`), `max-length` | `TraceUtil.getTraceId()`, `setTraceId(id)`, `clear()`, `TraceFilter.getActiveRequestCount()`；校验入站 `X-Trace-Id`（长度上限 `max-length: 64` 与安全字符集 `[a-zA-Z0-9._:-]` 防日志注入，非法时生成安全 UUID）；排除 `/pre-stop`、`/actuator/pre-stop` 与 `mvc-endpoint-path` 避免在途自计数阻塞；MDC `traceId` 注入并在 `finally` 严格清理 | `TraceFilterTest.java`, `TraceUtilTest.java`, `WebObservabilityAndAuditControllerTest.java` |
| **全局异常防御** | 全局统一异常拦截、跨进程 `traceId` 兜底回填与生产脱敏 | `GlobalExceptionHandler`, `GlobalExceptionCustomizer` | - | 挂载 `GlobalExceptionCustomizer` SPI 链式定制，拦截 `BusinessException`（双模因果堆栈，本地 MDC 为空时自动由 `ex.getTraceId()` 兜底回填 `Result.traceId`）、`MethodArgumentNotValidException`、`HandlerMethodValidationException`、`BindException`、`ConstraintViolationException`、`MultipartException`（保留 `MaxUploadSizeExceededException` `413` 最高优先级，按 `cause` 链区分客户端畸形/断连/分片超限 `400` 与服务端配置/存储故障 `500`）及 400/404/405/406/413/415/503/500 精细化转译与生产脱敏 | `GlobalExceptionHandlerTest.java`, `WebContractSampleControllerTest.java`, `WebExceptionSampleControllerTest.java`, `WebMultipartExceptionSampleTest.java` |
| **精度与时间规范** | 53 位雪花精度防截断、上下文数值保真、`BigDecimal` 平铺与时间序列化 | `JacksonCustomizer` | `ateng.boot.web.long-to-string`, `jackson.write-big-decimal-as-plain` | 委托 Core `ContextualLongToStringSerializer` 默认将 `Long`/`BigInteger` 序列化为 String，同时响应 `@JsonFormat(shape = NUMBER / NUMBER_INT)` 与 `NumericLongSerializer`（`Result.timestamp`、`PageResult` 等）输出 JSON `number`；`BigDecimal` 启用 `WRITE_BIGDECIMAL_AS_PLAIN`，标准 `yyyy-MM-dd HH:mm:ss` 格式化，不覆盖原生 `ObjectMapper` | `JacksonCustomizerTest.java`, `WebContractAndExceptionControllerTest.java`, `WebContractSampleControllerTest.java` |
| **接口审计日志** | 声明式接口耗时审计与安全防 OOM | `@WebLog`, `WebLogAspect` | `ateng.boot.web.log.enabled`, `default-exclude-params` | `@WebLog(value, printParams, printResult, printCostTime, excludeParams)`（默认关闭 `enabled: false` 按需开启），自动合并全局 11 项默认敏感基线 `default-exclude-params`（嵌套对象/集合忽略大小写递归替换为 `[EXCLUDED]`），大文件 Multipart 自动占位防 OOM | `WebLogAspectTest.java`, `WebObservabilityAndAuditControllerTest.java` |
| **动态 CORS 跨域** | 动态跨域来源校验与凭证安全反射 | `CorsOriginProvider`, `DefaultCorsOriginProvider`, `DynamicCorsConfigurationSource` | `ateng.boot.web.cors.enabled`, `allowed-origins`, `allowed-methods`, `allowed-headers`, `allow-credentials`, `allow-localhost`, `exposed-headers`, `max-age` | 基于配置属性通配或 `CorsOriginProvider.isAllowed(origin)` SPI 动态扩展校验 Origin，安全反射并支持凭据传输（Cookie），放行本地 localhost 调试 | `DynamicCorsTest.java`, `WebSecurityAndSignControllerTest.java` |
| **自适应限流防刷** | 三级自适应令牌桶与多维限流 | `@RateLimiter`, `LimitType`, `RateLimiterStore`, `InMemoryRateLimiterStore`, `RedisRateLimiterStore`, `RedissonRateLimiterStore`, `RateLimiterProperties` | `ateng.boot.web.ratelimit.enabled`, `key-prefix`, `fail-open`, `include-headers`, `idle-ttl`, `min-idle-ttl`, `in-memory.max-capacity`, `in-memory.clean-interval` | `@RateLimiter(count, time, timeUnit, limitType, headerName, key, prefix, message)`，`RateLimiterStore.tryAcquire(key, count, time, unit)`、`getAvailablePermits(key, count, time, unit)` 与 `reset(key)` 对称状态管理与只读剩余许可探针；`RedissonRateLimiterStore` 在 `tryAcquire` 后按 `max(window * 2, minIdleTtl)`（默认保底 `60s`，`idle-ttl: 0s` 可禁用）异步刷新空闲 TTL 并隔离续期异常；默认 `include-headers: true` 回写 `X-RateLimit-Limit` / `X-RateLimit-Remaining`；支持默认/IP/用户/租户（`LimitType.TENANT`）/指定请求头（`LimitType.HEADER`，空白 `headerName` 抛 500、特殊字符清洗、超 64 字符 SHA-256 折叠、缺失按 `anonymous_ip:{ip}` 兜底）多维限流及 SpEL `#header(name)` / 非覆写只读 `#headers`；`fail-open` 默认 `false` 严格透传异常，设为 `true` 时后端故障降级回退单机 `InMemoryRateLimiterStore`；`ReentrantLock` 杜绝虚拟线程 Carrier Pinning | `RateLimiterAspectTest.java`, `AtengRateLimiterAutoConfigurationTest.java`, `InMemoryRateLimiterStoreTest.java`, `RedisRateLimiterStoreTest.java`, `RedissonRateLimiterStoreTest.java`, `WebTrafficGovernanceControllerTest.java`, `WebTenantRateLimiterSampleTest.java` |
| **自适应防重幂等** | 三级自适应防重幂等引擎 | `@Idempotent`, `IdempotentKeyStore`, `InMemoryIdempotentKeyStore`, `RedisIdempotentKeyStore`, `RedissonIdempotentKeyStore`, `IdempotentProperties` | `ateng.boot.web.idempotent.enabled`, `key-prefix`, `fail-open`, `in-memory.max-capacity`, `in-memory.clean-interval` | `@Idempotent(key, prefix, timeout, timeUnit, message, delKeyOnException)`，`IdempotentKeyStore.tryLock(key, timeout, unit)`、`unlock(key)` 与 `isLocked(key)` 对称状态探针；支持 SpEL 动态提取业务键、自动防抖、业务异常释放；`fail-open` 默认 `false` 严格透传异常，设为 `true` 时后端故障降级回退单机 `InMemoryIdempotentKeyStore`；`ReentrantLock` 杜绝虚拟线程 Carrier Pinning | `IdempotentAspectTest.java`, `AtengIdempotentAutoConfigurationTest.java`, `InMemoryIdempotentKeyStoreTest.java`, `WebTrafficGovernanceControllerTest.java` |
| **纯 JDK 图形验证码** | 零字体依赖 SVG/PNG 生成与一次一密受管核验 | `CaptchaTemplate`, `CaptchaResult`, `CaptchaType`, `CaptchaCharType`, `CaptchaRendererType`, `CaptchaStore`, `InMemoryCaptchaStore`, `RedisCaptchaStore`, `RedissonCaptchaStore`, `CaptchaRenderer`, `SvgCaptchaRenderer`, `PngCaptchaRenderer`, `CaptchaProperties`, `AtengCaptchaAutoConfiguration` | `ateng.boot.web.captcha.enabled`, `key-prefix`, `renderer`, `type`, `char-type`, `length`, `math-operators`, `width`, `height`, `expire`, `ignore-case`, `noise-line-count`, `noise-dot-count`, `fail-open`, `in-memory.max-capacity`, `in-memory.clean-interval` | `CaptchaTemplate.generate()`, `generate(CaptchaType)`, `verify(key, code)`, `verifyOrThrow(key, code)`, `invalidate(key)`；`CaptchaStore.save(key, answer, ttl)`, `getAndDelete(key)`, `delete(key)`；`CaptchaRenderer.render(displayText, properties)`；默认零系统字体依赖 `SvgCaptchaRenderer`（纯 `<path>` 轮廓无 `<text>` 防直读），可切 `PngCaptchaRenderer`；支持 `CHAR`（默认剔除 `0/O/o/1/I/l`）与 `MATH`；核验严格一次一密（无论成败原子 `getAndDelete` 销毁）；Redisson $\rightarrow$ Redis $\rightarrow$ InMemory 三级自适应存储，`fail-open` 默认 `false` | `CaptchaTemplateTest.java`, `AtengCaptchaAutoConfigurationTest.java`, `InMemoryCaptchaStoreTest.java`, `RedisCaptchaStoreTest.java`, `RedissonCaptchaStoreTest.java`, `SvgCaptchaRendererTest.java`, `PngCaptchaRendererTest.java`, `WebCaptchaControllerTest.java`, `WebCaptchaPngSampleTest.java` |
| **云原生优雅停机** | K8s 就绪探针排空与在途请求感知 | `AtengGracefulShutdownHandler`, `DrainResult`, `PreStopEndpoint`, `PreStopController` | `ateng.boot.web.shutdown.enabled`, `drain-timeout`, `quiet-period`, `poll-interval`, `smart-lifecycle-enabled`, `actuator-endpoint-enabled`, `mvc-endpoint-enabled`, `mvc-endpoint-path` | `drain()`, `isDrained()`, `getInFlightRequestCount()`, 翻转 `ReadinessState.REFUSING_TRAFFIC`，两阶段自适应排空（先等待 `quiet-period` 保障路由传播，未配置时等价 `drain-timeout: 10s`；剩余窗口按 `poll-interval: 100ms` 轮询探测在途归零即提前退出），统计并返回 `inFlightRequestsAtStart` / `inFlightRequestsRemaining` 在途请求快照，`AtomicBoolean` 状态机排空幂等，支持 `/actuator/pre-stop` 与 `/pre-stop` 双模端点及 `SmartLifecycle` 兜底 | `AtengGracefulShutdownHandlerTest.java`, `PreStopEndpointTest.java`, `PreStopControllerTest.java`, `AtengGracefulShutdownAutoConfigurationTest.java`, `WebCloudLifecycleControllerTest.java` |
| **慢请求主动告警** | 长耗时慢请求性能主动告警与长连接放行 | `SlowRequestFilter`, `SlowRequestProperties` | `ateng.boot.web.slow-request.enabled`, `threshold`, `exclude-urls`, `skip-download-responses`, `skip-content-types` | 请求出口处计算总耗时，超过阈值（强类型 Duration）输出包含 TraceId、URI、Method、耗时与 ClientIp 的 `[SLOW_REQUEST]` 格式化 WARN 日志，自动放行 WebSocket、SSE、异步挂起请求及附件下载（`Content-Disposition: attachment` 与 Excel/Word/CSV/PDF/ZIP/TAR/GZIP 导出流），且校验失败回落 JSON 时不被 `Accept` 遮蔽告警，支持 Ant 路径白名单与 `skip-content-types` 扩展 | `SlowRequestFilterTest.java`, `SlowRequestMockMvcTest.java`, `AtengWebAutoConfigurationTest.java`, `WebObservabilityAndAuditControllerTest.java` |
| **结构化操作审计** | 企业级操作审计切面与存储解耦 SPI | `@OperateLog`, `OperateLogAspect`, `OperateLogStorageProvider`, `DefaultOperateLogStorageProvider`, `OperateLogUrlStrategy`, `OperateLogUrlContext`, `OperateLogUrlCustomizer`, `OperateLogModel`, `OperateLogEvent` | `ateng.boot.web.operate-log.enabled`, `default-exclude-params`, `collect-user-agent`, `parse-user-agent`, `user-agent-max-length`, `url-strategy`, `template-urls` | `@OperateLog(value, module, title, type, description, saveParams, saveResult, excludeParams, urlStrategy)`；`OperateLogUrlStrategy`（`DEFAULT` / `RAW_URI` / `BEST_MATCHING_PATTERN`）；`OperateLogUrlCustomizer.customize(OperateLogUrlContext)` 与 `OperateLogUrlContext(request, method, operateLog, effectiveStrategy, rawUri, bestMatchingPattern, resolvedUrl)`；异步派发前在请求线程同步过滤控制字符并限长采集 `User-Agent`（委托 Core `UserAgentUtil` 解析 `browser`/`os`），支持按四阶优先级（方法显式策略 > 类级显式策略 > `template-urls` Ant 规则 > 全局 `url-strategy`，默认 `RAW_URI`）切换路由模板并挂载 `@Order` 链式 `OperateLogUrlCustomizer` Fail-Safe 定制及控制字符净化；关联线程上下文与合并 11 项默认敏感基线递归掩码，出参自动联动 `@FieldSensitive` 视图脱敏，支持 `OperateLogStorageProvider.store(logModel)` 与 `OperateLogEvent` 事件广播 | `OperateLogAspectTest.java`, `OperateLogAutoConfigurationTest.java`, `WebObservabilityAndAuditControllerTest.java` |
| **请求体可重读管道** | 通用请求体重复多次读取与载荷防爆管道 | `ContentCachingFilter`, `CachedBodyHttpServletRequest` | `ateng.boot.web.body-cache.max-body-size`, `sign.enabled`, `payload-log.enabled` | 自动包装 POST/PUT/PATCH 请求为可重复读包装器，支持多次重复消费输入流；单次超限（DataSize）快速失败并优雅降级输出 HTTP 200 + Result 413 JSON 报文并回写 `X-Trace-Id`；自动跳过表单与文件上传 | `ContentCachingFilterTest.java`, `ContentCachingAutoConfigurationTest.java`, `ContentCachingMockMvcTest.java`, `WebObservabilityAndAuditControllerTest.java` |
| **载荷采样日志** | HTTP 请求/响应双向安全采样与截断防 OOM | `PayloadLoggingFilter` | `ateng.boot.web.payload-log.enabled`, `max-payload-size`, `exclude-urls` | 请求出口处单行聚合输出包含 TraceId、Method、URI、Status、Cost、ReqBody 与 RespBody 的 `[HTTP_PAYLOAD]` 日志，内建 MIME 过滤（`isBinaryOrMultipart` 覆盖 Office `.xlsx`/`.xls`/`.docx`/`.doc`、CSV、PDF 与压缩归档并同步保障 `@ApiEncrypt` 透传）、凭据正则掩码（`***`）、强类型截断（默认 4KB）、状态自适应提升（>= 400 提升为 WARN）并在 `finally` 确定性执行 `copyBodyToResponse()` | `PayloadLoggingFilterTest.java`, `PayloadLoggingMockMvcTest.java`, `WebObservabilityAndAuditControllerTest.java` |
| **双向加签验签** | API 报文防篡改防重放与开放平台多应用鉴权引擎 | `@ApiSign`, `ScopeMode`, `SignAlgorithm`, `ApiSigner`, `HmacSha256Signer`, `RsaSigner`, `Sm2Signer`, `SignKeyProvider`, `SignAppPrincipal`, `DefaultSignKeyProvider`, `SignCanonicalUtil`, `ContentCachingFilter`, `CachedBodyHttpServletRequest` | `ateng.boot.web.sign.enabled`, `algorithm`, `app-id`, `allow-default-fallback`, `require-nonce-store`, `secret-key`, `public-key`, `private-key`, `rsa-public-key`, `rsa-private-key`, `sm2-public-key`, `sm2-private-key`, `expire`, `max-body-size`, `header-app-id`(`app-id-header`), `header-timestamp`(`timestamp-header`), `header-nonce`(`nonce-header`), `header-signature`(`signature-header`), `nonce-prefix`, `fail-open` | `@ApiSign(verifyRequest, signResponse, expireSeconds, message, algorithm, scopes, scopeMode)` 支持多应用 `SignKeyProvider#getPrincipal(appId)` SPI（启停/过期/IP 白名单 403 拦截、主备双密钥平滑轮换、通配 Scope `ALL/ANY` 校验、`VERIFIED_PRINCIPAL_ATTRIBUTE` 与 `TenantContextHolder`/`UserContextHolder` 单次透传含 Encrypt-then-Sign）、防默认回退 401（`allow-default-fallback=false`）、强制 Nonce 500（`require-nonce-store=true`）、注解级多算法共存、Nonce 防重放及 Fail-Closed 出站主密钥加签 | `ApiSignAspectTest.java`, `ApiSignerTest.java`, `Sm2SignerTest.java`, `SignCanonicalUtilTest.java`, `AtengApiSignAutoConfigurationTest.java`, `ApiCryptoFilterMockMvcTest.java`, `WebSecurityAndSignControllerTest.java`, `WebOpenPlatformSignControllerTest.java`, `WebSecuritySignRsaSampleTest.java`, `WebSecuritySignSm2SampleTest.java` |
| **传输层混合加解密** | API 请求/响应体混合加解密与 Encrypt-then-Sign 协同 | `@ApiDecrypt`, `@ApiEncrypt`, `CryptoAlgorithm`, `CryptoResponseKeyMode`, `CryptoProperties`, `CryptoKeyVersionProperties`, `ApiCryptoFilter`, `DecryptedBodyHttpServletRequest`, `ApiCryptoResponseWrapper`, `ApiEncryptedPayload`, `ApiCipherInput`, `ApiCipherResult`, `ApiCryptoContext`, `ApiCipher`, `RsaAesGcmApiCipher`, `Sm2Sm4GcmApiCipher`, `ApiCryptoKeyProvider`, `DefaultApiCryptoKeyProvider`, `AtengApiCryptoAutoConfiguration` | `ateng.boot.web.crypto.enabled`, `algorithm`, `response-key-mode`, `app-id`, `active-key-id`, `max-body-size`, `bind-aad`, `use-http-status`, `server-private-key`, `server-public-key`, `client-public-key`, `rsa-server-private-key`, `rsa-server-public-key`, `rsa-client-public-key`, `sm2-server-private-key`, `sm2-server-public-key`, `sm2-client-public-key`, `keys.*`, `header-app-id`, `header-encrypt-key`, `header-encrypt-iv`, `header-key-id`, `header-encrypt-alg` | `@ApiDecrypt(enabled, algorithm, required, message)` 与 `@ApiEncrypt(enabled, algorithm, keyMode, encryptError, message)` 支持独立与 `@ApiSign` Encrypt-then-Sign 组合（先验明密文签名防 DoS、解密后消费 `@RequestBody`/`@Valid`/`@Idempotent`/XSS，出站密文加密后延迟回签）；支持默认 `CLIENT_PUBLIC_KEY` 与面向纯 Web SPA 无静态私钥的 `REQUEST_SESSION_KEY`（复用请求会话密钥 + 全新随机 IV + 省略 `X-Encrypt-Key` + 无体 `GET` `X-Encrypt-Key` 握手 + 栈帧局部抹零 + `ApiCipher` 向后兼容 `default` SPI）；支持纯 JDK 17 `RSA_AES_GCM` 与国密 `SM2_SM4_GCM`、`bind-aad` 防替换及多版本 `keyId` 轮换 | `RsaAesGcmApiCipherTest.java`, `Sm2Sm4GcmApiCipherTest.java`, `DefaultApiCryptoKeyProviderTest.java`, `AtengApiCryptoAutoConfigurationTest.java`, `ApiCryptoFilterMockMvcTest.java`, `WebSecurityCryptoSampleTest.java` (`POST /sample/web/crypto/rsa/payment`, `/sm2/archive`, `/mixed/transfer`, `/spa/checkout`, `GET /report`, `GET /spa/profile`) |
| **安全响应头防御** | 等保三级基线安全响应头注入与容器指纹剥离 | `SecurityHeadersFilter`, `SecurityHeadersProperties` | `ateng.boot.web.security-headers.enabled`, `content-type-options`, `frame-options`, `xss-protection`, `referrer-policy`, `content-security-policy`, `permissions-policy`, `remove-server-header` | 注入 `X-Content-Type-Options: nosniff`、`X-Frame-Options: SAMEORIGIN`、`X-XSS-Protection: 1; mode=block`、`Referrer-Policy: strict-origin-when-cross-origin` 等基准头，剥离容器 `Server` 头，`containsHeader` 守卫防覆盖 | `SecurityHeadersFilterTest.java`, `AtengWebAutoConfigurationTest.java`, `WebSecurityHeadersAndEtagSampleTest.java` |
| **ETag 协商缓存** | 基于浅层哈希的内容协商缓存与 304 节省带宽 | `ShallowEtagHeaderFilter`, `EtagProperties` | `ateng.boot.web.etag.enabled`, `write-weak-etag` | 条件自动装配 Spring 原生 `ShallowEtagHeaderFilter`，自动计算内容摘要并生成 `ETag` 响应头，配合 `If-None-Match` 返回 `304 Not Modified` 节省网络带宽 | `AtengWebAutoConfigurationTest.java`, `WebSecurityHeadersAndEtagSampleTest.java` |
| **XSS 安全清洗与放行** | 双轨无害化清洗与字段级富文本放行 | `XssFilter`, `XssHttpServletRequestWrapper`, `XssCleaner`, `XssMode`, `XssStringDeserializer`, `@XssIgnore` | `ateng.boot.web.xss.enabled`, `mode`, `clean-headers`, `exclude-headers`, `exclude-urls` | `XssCleaner.clean(value)`, `escape(value)`, `strip(value)`，支持 `XssMode.ESCAPE`（默认 HTML 转义）与 `STRIP`（标签剔除与 `javascript:`/`vbscript:` 伪协议剥离）；拦截 Query/Form 表单参数与请求头（`getHeader`/`getHeaders`），并在 `@ApiSign` 激活时自动合并有效签名请求头豁免（不篡改原 `XssProperties`）；`XssStringDeserializer` 拦截 JSON 请求体；通过 `@XssIgnore` 声明式在字段或类级别豁免富文本 | `XssCleanerTest.java`, `XssFilterTest.java`, `XssHttpServletRequestWrapperTest.java`, `XssStringDeserializerTest.java`, `AtengWebAutoConfigurationTest.java`, `WebXssSampleControllerTest.java`, `WebXssStripModeSampleTest.java`, `WebXssHeaderCleanSampleTest.java` |
| **IP 访问控制防火墙** | 声明式 IP 防火墙与 CIDR 子网判定 | `@IpAccessControl`, `IpAccessMode`, `IpAccessControlFilter`, `IpAccessControlAspect`, `IpAccessControlProperties` | `ateng.boot.web.trusted-proxies`, `ip-access-control.enabled`, `trusted-proxies`, `http-status-403`, `default-denied-message`, `mode`, `rules`, `filter.enabled`, `filter.mode`, `filter.rules`, `filter.url-patterns`, `filter.exclude-urls` | `@IpAccessControl(mode, rules, message, httpStatus403)`，单 IP 与 IPv4/IPv6 CIDR 子网位运算判定，白名单/黑名单双模，全局与模块 `trusted-proxies` 去重合并并逆向清洗 XFF 防伪造，方法级切面与 URL 路径级过滤器双重防线，默认 HTTP 200 + Result 403 + `X-Denied-Reason: IP_BLOCKED` | `IpUtilTest.java`, `IpAccessControlFilterTest.java`, `IpAccessControlAspectTest.java`, `WebIpAccessSampleControllerTest.java`, `WebIpAccessFilterSampleTest.java` |
| **客户端 IP 提取** | 多级反向代理穿透与 CIDR 判定 | `IpUtil` | `ateng.boot.web.trusted-proxies`, `ateng.boot.web.ip-access-control.trusted-proxies` | `IpUtil.getClientIp()`, `getClientIp(request)`, `getClientIp(trustedProxies)`, `getClientIp(request, trustedProxies)`, `getClientIpWithDefaultFallback(request, preferredTrustedProxies)`, `getDefaultTrustedProxies()`, `setDefaultTrustedProxies(trustedProxies)`, `resetDefaultTrustedProxies()`, `mergeTrustedProxies(primary, secondary)`, `configureDefaultTrustedProxies(primary, secondary)`, `normalizeIp(ip)`, `isValidIp(ip)`, `isInRange(ip, cidrOrIp)`, `isInRange(ip, Collection<String>)`, `isInRange(ip, String...)`；默认授信本地环回（`127.0.0.1`, `::1`）并在启动期同步至静态门面防 XFF 伪造，纯 JDK 原生无 DNS 依赖 CIDR 判定 | `IpUtilTest.java`, `WebRoutingAndUtilityControllerTest.java` |
| **Servlet 上下文与下载** | 上下文安全门面与 RFC 6266 文件下载 | `ServletUtil` | - | `ServletUtil.getRequest()`, `getResponse()`, `getHeader(name)`, `getHeader(request, name)`, `getUserAgent([request])`（`HEADER_USER_AGENT`）, `getCookieValue(name)`, `getCookieValue(request, name)`, `getCookie(request, name)`, `isJsonRequest(request)`, `isAjaxRequest(request)`, `writeJson(response, json)`, `writeJson(response, status, object)`, `setDownloadHeader(response, filename[, contentType])`, `writeDownload(response, filename, bytes/stream)`, `matchesAnyPath(request, patterns)`，RFC 6266 双重编码彻底杜绝浏览器乱码 | `ServletUtilTest.java`, `WebRoutingAndUtilityControllerTest.java` |
| **声明式 API 多版本分流** | 路径前缀与请求头双模版本控制 | `@ApiVersion`, `ApiVersionCondition`, `ApiVersionRequestMappingHandlerMapping`, `ApiVersionProperties` | `ateng.boot.web.api-version.enabled`, `default-version`, `header`, `path-prefix-enabled` | `@ApiVersion(value, number)` 支持 Controller 类或方法标注，URL 路径前缀（`/v{version}/`）与请求头（`X-API-Version`）双向自动分流，缺省默认版本回退与方法级覆盖类级 | `ApiVersionConditionTest.java`, `ApiVersionRequestMappingHandlerMappingTest.java`, `WebVersionSampleControllerTest.java` |
| **枚举字典与反序列化** | 启动期枚举扫描注册表、三阶只读 HTTP 字典端点、自主接管开关与 Jackson 强类型双向反序列化器 | `EnumDictionaryRegistry`, `EnumDictionaryController`, `EnumDictionaryProperties`, `EnumNamingStrategy`, `BaseEnumDeserializer`, `AtengEnumDictionaryAutoConfiguration` | `ateng.boot.web.enum.enabled`, `endpoint-enabled`, `path-prefix`, `naming-strategy`, `scan-packages` | `EnumDictionaryRegistry.scanAndRegister/register/getOptions/getBatchOptions/getAllOptions/contains/getEnumClass/getAliases`；`GET {prefix}` 全量目录索引; `GET {prefix}/{name}` 单枚举查询; `POST/GET {prefix}/batch` 批量聚合; `endpoint-enabled=false` 时仅装配注册表交由上游自行接管路由与权限; 别名冲突启动期 Fail-Fast; i18n 多语言透明适配 (`enum.{SimpleName}.{NAME}`) 与平滑回退; `BaseEnumDeserializer` 自动拦截数字 code、字符串 code 与常量名精准反序列化为 `IBaseEnum` 实例 | `EnumDictionaryTest.java`, `EnumDictionaryI18nTest.java`, `BaseEnumDeserializerTest.java`, `WebEnumSampleControllerTest.java`, `WebEnumEndpointDisabledSampleTest.java` |
| **启动一体化就绪卡片** | 启动完成规整 ASCII 欢迎卡片与在线文档直达 | `ApplicationReadyCardListener`, `ApplicationReadyEvent` | `ateng.boot.web.ready-card.enabled` | 容器启动就绪输出一体化 ASCII 卡片，依托 Core `VersionUtil` 动态解析 `ateng-boot` 真实发行版本（未打包场景优雅省略版本后缀），自适应探测 Local/Network 访问地址、Swagger/SpringDoc 接口文档、运行环境、进程 PID、JVM 堆内存与秒级启动耗时 | `ApplicationReadyCardListenerTest.java`, `WebReadyCardSampleTest.java` |
| **生产环境高危安全防呆** | 生产环境高危配置主动探测与启动防呆自检 | `ProductionSanityChecker`, `ApplicationReadyEvent` | `ateng.boot.web.sanity-check.enabled` | 生产环境 (`prod`/`production`/`prod-*`/`prod_*`，忽略大小写) 启动就绪安全防呆自检，前置扫描并告警 Swagger/Knife4j 文档公网暴露、HTTP Payload 全量双向采样日志、H2 控制台暴露、SMS（纯 DB `SmsChannelProvider` 豁免默认 `mock` 静默回退，精准拦截显式 `mock`、`allow-mock-in-prod` 与 `sandbox.enabled`/`log-only`）以及邮件服务沙箱（`ateng.boot.mail.sandbox.enabled`/`log-only`）风险，输出高危安全告警日志 | `ProductionSanityCheckerTest.java`, `WebReadyCardSampleTest.java`, `WebProductionSanitySampleTest.java`, `WebCloudLifecycleControllerTest.java` |

---

## 1. 模块定位与 Maven 坐标

`ateng-boot-web` 专注于提升 Web 接口层的高可用、安全性与工程规范。依托 Spring MVC 与 Servlet 标准，通过防御性自动装配为 Controller 传输边界提供全方位开箱即用护航。

### 1.1 引入依赖（BOM 统管与独立版本双模）

- **方式一：引入 `ateng-boot-bom`（推荐，免配版本号）**：

```xml
<dependencyManagement>
    <dependencies>
        <dependency>
            <groupId>io.github.atengk</groupId>
            <artifactId>ateng-boot-bom</artifactId>
            <version>1.2.1</version>
            <type>pom</type>
            <scope>import</scope>
        </dependency>
    </dependencies>
</dependencyManagement>

<dependencies>
    <dependency>
        <groupId>io.github.atengk</groupId>
        <artifactId>ateng-boot-web</artifactId>
    </dependency>
</dependencies>
```

- **方式二：独立引入（显式声明版本号）**：

```xml
<dependency>
    <groupId>io.github.atengk</groupId>
    <artifactId>ateng-boot-web</artifactId>
    <version>1.2.1</version>
</dependency>
```

### 1.2 最小可用配置与极简实战代码

```yaml
ateng:
  boot:
    web:
      enabled: true
      long-to-string: true
      trusted-proxies:
        - "127.0.0.1"
        - "::1"
```

```java
@RestController
@RequestMapping("/sample/web/contract")
public class QuickStartController {

    @GetMapping("/datetime")
    public Result<DateTimeDemoVO> getDateTimeDemo() {
        return Result.success(DateTimeDemoVO.builder()
                .id(1846182948192841920L)
                .amount(new BigDecimal("1E+7"))
                .dateTime(LocalDateTime.of(2026, 10, 19, 14, 30, 0))
                .build());
    }
}
```

---

## 2. 核心架构与设计不变量

### 2.1 Web 过滤器链 (Filter Chain) 优先级拓扑

框架内建完整的 Web 过滤器防线，基于 `FilterRegistrationBean.setOrder()` 严格控制执行先后次序：

```mermaid
flowchart TD
    Client(["HTTP Client"]) --> TraceFilter["1. TraceFilter<br>(HIGHEST_PRECEDENCE + 0)<br>MDC traceId 注入、在途计数与回写"]
    TraceFilter --> IpFilter["2. IpAccessControlFilter<br>(HIGHEST_PRECEDENCE + 10)<br>路径级 IP/CIDR 白黑名单防火墙与受信代理清洗"]
    IpFilter --> CorsFilter["3. CorsFilter<br>(HIGHEST_PRECEDENCE + 20)<br>DynamicCorsConfigurationSource 动态跨域"]
    CorsFilter --> CacheFilter["4. ContentCachingFilter<br>(HIGHEST_PRECEDENCE + 30)<br>请求体可重复读包装与 413 超限优雅降级"]
    CacheFilter --> PayloadFilter["5. PayloadLoggingFilter<br>(HIGHEST_PRECEDENCE + 40)<br>双向报文安全采样与凭据打码"]
    PayloadFilter --> SlowFilter["6. SlowRequestFilter<br>(HIGHEST_PRECEDENCE + 50)<br>长耗时慢请求耗时主动告警与长连接放行"]
    SlowFilter --> SecurityFilter["7. SecurityHeadersFilter<br>(HIGHEST_PRECEDENCE + 60)<br>等保三级安全头注入与指纹剥离"]
    SecurityFilter --> EtagFilter["8. ShallowEtagHeaderFilter<br>(HIGHEST_PRECEDENCE + 70)<br>ETag 协商缓存与 304 节省带宽"]
    EtagFilter --> XssFilter["9. XssFilter<br>(HIGHEST_PRECEDENCE + 80)<br>XSS 跨站脚本双轨无害化清洗与请求头清洗"]
    XssFilter --> ApiCryptoFilter["10. ApiCryptoFilter<br>(HIGHEST_PRECEDENCE + 90)<br>按需解析 HandlerMethod 执行混合加解密与 Encrypt-then-Sign"]
    ApiCryptoFilter --> Dispatcher["Spring MVC DispatcherServlet"]
```

### 2.2 AOP 切面防护链优先级拓扑

当请求抵达 Spring MVC 调度层后，Controller 业务方法周围构建起纵深防御切面链：

```mermaid
flowchart TD
    Dispatcher["Spring MVC HandlerMapping"] --> IpAspect["1. @IpAccessControl (@Order 100)<br>方法级 IP/CIDR 精准拦截"]
    IpAspect --> RateAspect["2. @RateLimiter (@Order 200)<br>三级自适应令牌桶防刷限流与 reset 重置"]
    RateAspect --> IdempAspect["3. @Idempotent (@Order 300)<br>三级自适应防重幂等与 isLocked 状态探针"]
    IdempAspect --> SignAspect["4. @ApiSign (@Order 400)<br>防篡改防重放验签与双向加签"]
    SignAspect --> AuditAspect["5. @OperateLog (@Order 500)<br>结构化操作审计与出参动态脱敏"]
    AuditAspect --> LogAspect["6. @WebLog (@Order 600)<br>轻量接口调用耗时与出入参日志"]
    LogAspect --> TargetAction["Controller 业务方法执行"]
    TargetAction --> ExceptionHandler["全局异常处理器 GlobalExceptionHandler<br>(因果链追踪、生产脱敏与 SPI 扩展)"]
```

### 2.3 四大核心设计不变量

1. **显式响应契约 (Explicit Result Contract, No `@ResponseBodyAdvice`)**：
   - 遵循 [ADR-0002](../docs/adr/0002-explicit-result-contract-no-response-body-advice.md)，坚决杜绝全局 `@ResponseBodyAdvice` 自动拦截隐式包装；
   - Controller 接口必须显式声明并返回强类型 `Result<T>`，依托强类型契约实现自洽与全链路确定性。
2. **53 位雪花精度防失真 (Long to String Invariant)**：
   - JavaScript `Number` 遵循 IEEE 754 双精度浮点标准，最大安全整数为 $2^{53}-1$（`9007199254740991`）；
   - 后端 64 位雪花算法 ID（如 `1846182948192841920L`）通过 `JacksonCustomizer` 统一序列化为字符串输出，`BigDecimal` 默认启用 `WRITE_BIGDECIMAL_AS_PLAIN` 平铺十进制输出，标准日期时间统一格式化为 `yyyy-MM-dd HH:mm:ss`，且坚决不覆盖底座 `ObjectMapper` Bean。
3. **内存真明文与脱敏收敛于视图 (In-Memory Plaintext Invariant)**：
   - 遵循 [ADR-0012](../docs/adr/0012-lifecycle-separated-data-security.md)，业务层与实体对象在 JVM 内存中 100% 保持真实原始明文，严禁在业务逻辑中直接对实体属性打星号；
   - 敏感数据脱敏展示（如 `@FieldSensitive`）统一收敛于视图序列化与操作审计切面，彻底杜绝掩码脏数据写回数据库。
4. **分层双防校验体系 (Fail-Fast First Line of Defense Validation)**：
   - 遵循 [ADR-0027](../docs/adr/0027-defense-in-depth-validation-and-standardized-primitives.md)，传输边界（Controller）作为第一道防线，统一采用 JSR-303 注解声明语法与格式校验以实现 Fail-Fast；
   - 批量列表入参强制使用 `ValidList<E>` 杜绝 Spring 默认漏检，分组校验统一使用 `ValidationGroups` 标准标记。

---

## 3. 传输契约、序列化规范与全局异常防御体系

### 3.1 显式强类型契约与分层防卫校验

#### 场景痛点与设计原则
- 杜绝隐式 `@ResponseBodyAdvice` 导致的 Swagger 契约失真、文件下载/第三方接口被误包装次生灾难；
- 杜绝 ORM 实体（Entity）直接暴露在 Controller 传输边界引发的信息泄露与无权限字段篡改；
- 解决 Spring MVC 默认对 `List<UserDTO>` 批量入参直接忽略 `@Valid` 级联校验的隐蔽漏检缺陷；
- 通过 `ValidationGroups.Create` 与 `ValidationGroups.Update` 实现单 DTO 复用与差分校验。

#### 1:1 实测业务代码范式

```java
package io.github.atengk.boot.sample.web.dto;

import io.github.atengk.boot.core.validation.ValidationGroups;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import lombok.Data;

/**
 * 用户注册与更新传输载荷对象
 */
@Data
public class UserRegisterDTO {

    @NotNull(groups = ValidationGroups.Update.class, message = "更新操作用户ID不能为空")
    private Long id;

    @NotBlank(message = "用户姓名不能为空")
    private String name;

    @NotNull(message = "年龄不能为空")
    @Min(value = 1, message = "年龄必须大于0")
    @Max(value = 150, message = "年龄不能超过150岁")
    private Integer age;

    @NotBlank(message = "邮箱不能为空")
    @Email(message = "邮箱格式不正确")
    private String email;

    @NotBlank(message = "手机号不能为空")
    @Pattern(regexp = "^1[3-9]\\d{9}$", message = "手机号格式不正确")
    private String phone;

    private String password;
}
```

```java
package io.github.atengk.boot.sample.web.vo;

import io.github.atengk.boot.core.annotation.FieldSensitive;
import io.github.atengk.boot.core.enums.SensitiveType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 用户注册成功返回视图对象
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UserRegisterVO {

    // 64 位雪花算法主键 ID（由 Jackson 序列化为 String 防失真）
    private Long id;

    private String name;

    private Integer age;

    private String email;

    // 手机号码（出库动态脱敏掩码呈现，如 138****5678）
    @FieldSensitive(SensitiveType.MOBILE_PHONE)
    private String phone;
}
```

```java
package io.github.atengk.boot.sample.web.controller;

import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.core.validation.ValidList;
import io.github.atengk.boot.core.validation.ValidationGroups;
import io.github.atengk.boot.sample.web.dto.UserRegisterDTO;
import io.github.atengk.boot.sample.web.vo.UserRegisterVO;
import jakarta.validation.Valid;
import jakarta.validation.groups.Default;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/sample/web/contract")
public class WebContractAndExceptionController {

    // 1. 会员实名注册（第一道防线 JSR-303 格式校验）
    @PostMapping("/user")
    public Result<UserRegisterVO> createUser(@Valid @RequestBody UserRegisterDTO dto) {
        UserRegisterVO vo = UserRegisterVO.builder()
                .id(1846182948192841920L)
                .name(dto.getName())
                .age(dto.getAge())
                .email(dto.getEmail())
                .phone(dto.getPhone())
                .build();
        return Result.success(vo);
    }

    // 2. 渠道商批量入驻（依托 ValidList 实现 Fail-Fast 级联校验）
    @PostMapping("/users/batch")
    public Result<Integer> batchCreateUsers(@Valid @RequestBody ValidList<UserRegisterDTO> users) {
        return Result.success(users.size());
    }

    // 3. 会员信息更新（演示 ValidationGroups.Update 分组校验，必须校验 id 非空）
    @PutMapping("/user")
    public Result<UserRegisterVO> updateUser(@Validated({Default.class, ValidationGroups.Update.class}) @RequestBody UserRegisterDTO dto) {
        UserRegisterVO vo = UserRegisterVO.builder()
                .id(dto.getId())
                .name(dto.getName())
                .age(dto.getAge())
                .email(dto.getEmail())
                .phone(dto.getPhone())
                .build();
        return Result.success(vo);
    }
}
```

#### 真实 HTTP 响应报文验证

##### (1) 会员注册成功响应 (`POST /sample/web/contract/user`)
```json
{
  "code": 200,
  "msg": "操作成功",
  "data": {
    "id": "1846182948192841920",
    "name": "张三",
    "age": 25,
    "email": "zhangsan@example.com",
    "phone": "138****5678"
  },
  "success": true,
  "traceId": "c8a14b0365734fb4864f7bdf753b890a"
}
```

##### (2) 校验失败快速阻断响应 (入参手机号格式错误)
```json
{
  "code": 400,
  "msg": "手机号格式不正确",
  "data": null,
  "success": false,
  "traceId": "d1e2f3a4b5c6d7e8"
}
```

---

### 3.2 53 位雪花精度防失真、`BigDecimal` 平铺与时间标准化

#### 专属 YAML 配置片段
```yaml
ateng:
  boot:
    web:
      # 是否将 Long/BigInteger 序列化为 String（防前端 JS 53 位雪花 ID 精度截断，默认 true）
      long-to-string: true
      jackson:
        # 是否将 BigDecimal 按平原十进制输出，禁用科学计数法（默认 true）
        write-big-decimal-as-plain: true
```

#### 核心机制
- 挂载 `Jackson2ObjectMapperBuilderCustomizer`，委托 Core `ContextualLongToStringSerializer` 在序列化时默认将 `Long`、`long`、`BigInteger` 自动转为 `String` 输出；
- **非主键数值保真例外机制**：支持在业务字段标注 `@JsonFormat(shape = JsonFormat.Shape.NUMBER)` 或 `NUMBER_INT` 覆写全局转串策略；Core 契约字段（`Result.timestamp`、`PageResult.{total,size,current,pages}`、`PageQuery.{current,size}`、`OperateLogModel.costTime` 等）标注 `@JsonSerialize(using = NumericLongSerializer.class)`，始终输出 JSON `number`；
- 基于 `ateng.boot.web.jackson.write-big-decimal-as-plain`（默认 `true`）启用 `JsonGenerator.Feature.WRITE_BIGDECIMAL_AS_PLAIN`，确保如 `new BigDecimal("1E+7")` 输出为 `10000000` 而非科学计数法；
- 统一格式化时间类型：`LocalDateTime` (`yyyy-MM-dd HH:mm:ss`)、`LocalDate` (`yyyy-MM-dd`)、`LocalTime` (`HH:mm:ss`)；
- **坚决不覆盖底座 `ObjectMapper` Bean**，完美保留下游 Spring Boot 原生定制链条。

#### 1:1 实测业务代码范式
```java
package io.github.atengk.boot.sample.web.vo;

import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DateTimeDemoVO {
    private Long id;
    @JsonFormat(shape = JsonFormat.Shape.NUMBER)
    private Long itemCount;
    private BigDecimal amount;
    private LocalDateTime dateTime;
    private LocalDate date;
    private LocalTime time;
}
```

```java
// Controller 端点：获取日期时间、高精度金额与雪花 ID 序列化视图
@GetMapping("/datetime")
public Result<DateTimeDemoVO> getDateTimeDemo() {
    DateTimeDemoVO vo = DateTimeDemoVO.builder()
            .id(1846182948192841920L)
            .itemCount(42L)
            .amount(new BigDecimal("1E+7"))
            .dateTime(LocalDateTime.of(2026, 10, 19, 14, 30, 0))
            .date(LocalDate.of(2026, 10, 19))
            .time(LocalTime.of(14, 30, 0))
            .build();
    return Result.success(vo);
}
```

#### 真实 HTTP 响应报文验证 (`GET /sample/web/contract/datetime`)
```json
{
  "code": 200,
  "msg": "操作成功",
  "data": {
    "id": "1846182948192841920",
    "itemCount": 42,
    "amount": 10000000,
    "dateTime": "2026-10-19 14:30:00",
    "date": "2026-10-19",
    "time": "14:30:00"
  },
  "timestamp": 1761000000000,
  "success": true,
  "traceId": "e3f4a5b6c7d8e9f0"
}
```

---

### 3.3 全局异常防御体系与因果堆栈双模治理

#### 核心机制与异常边界
1. **业务受控异常双模治理与跨进程 `traceId` 兜底回填 (`BusinessException`)**：
   - **无 `cause` 异常**：属于前置常规业务阻断，记录 INFO 级别日志，返回业务错误码与提示，无须打印巨幅堆栈；
   - **有 `cause` 异常**：属于底层驱动或依赖异常转译，记录 ERROR 级别日志并打印完整因果链调用栈与 `traceId`，对外返回受管提示；
   - **跨进程 `traceId` 兜底回填**：处理 `BusinessException`（含 `GlobalExceptionCustomizer` 定制分支）时优先保留当前线程 MDC `traceId`；若本地 MDC 为空（如非 Web 或脱钩线程）且 `ex.getTraceId()` 非空，自动回填至 `Result.traceId` 与 `[TraceId: {}]` 错误日志。
2. **JSR-303 参数校验失败**：
   - 统一拦截 `MethodArgumentNotValidException`、`HandlerMethodValidationException`（Spring 6.1+）、`ConstraintViolationException` 与 `BindException`，自动提取首个不合规字段的友好提示返回 HTTP 200 + Code 400。
3. **精细化 Web 传输层协议异常拦截**：
   - `MaxUploadSizeExceededException` $\rightarrow$ 413 "上传文件大小超出限制"（作为 `MultipartException` 子类，优先命中并保持最高匹配优先级）；
   - `MultipartException` $\rightarrow$ 先探测 `GlobalExceptionCustomizer` SPI，再按原因链执行白名单三轨分级防卫：
     - **非 multipart 请求 / 缺失或非法 boundary / 截断畸形流**：记录精简 `WARN` 摘要，返回 `400` `"文件上传请求格式不合法或内容解析失败"`；
     - **分片/文件数量超限（`FileCountLimitExceededException`）**：记录精简 `WARN` 摘要，返回 `400` `"上传文件或表单分片数量超出限制"`；
     - **客户端中途断连（依托 `DisconnectedClientHelper` 与常见网络中断特征识别，排除 `MalformedStreamException`）**：降噪记录精简 `WARN` 摘要，返回 `400` `"文件上传传输中断，请检查网络后重试"`；
     - **服务端 Multipart 配置缺失或磁盘/临时目录故障（`no multipart config`、`FileSystemException`、`upload location` / 磁盘满）**：保留 `ERROR` 完整堆栈与 `500` `"系统繁忙，请稍后再试"` 生产脱敏，严防真实服务端故障被掩盖；
   - `HttpMediaTypeNotSupportedException` $\rightarrow$ 415 "不支持的媒体类型"；
   - `HttpMediaTypeNotAcceptableException` $\rightarrow$ 406 直接回写 JSON 契约，彻底杜绝 MVC 内容协商次生死锁；
   - `AsyncRequestTimeoutException` $\rightarrow$ 503 "异步请求处理超时"；
   - `MissingServletRequestPartException` $\rightarrow$ 400 "缺少必要的文件或表单分片"。
4. **未知根异常强制生产脱敏**：
   - 未捕获的系统根异常（如 `NullPointerException`、`SQLException`）统一脱敏返回 `{"code":500, "msg":"系统繁忙，请稍后再试"}`，严防向前端泄露数据表结构、SQL 或私有类名；后端日志全量打印原始堆栈与 MDC `traceId`。

#### 1:1 实测业务代码范式
```java
// 1. 业务受控异常中断（无 cause：轻量级日志记录，返回业务错误码）
@GetMapping("/error/business")
public Result<Void> triggerBusinessException() {
    throw new BusinessException(CommonResultCode.BAD_REQUEST.getCode(), "用户积分余额不足");
}

// 2. 携带底层驱动 cause 根因的因果业务异常（保留完整异常因果链）
@GetMapping("/error/causal")
public Result<Void> triggerCausalException() {
    throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR, "网关代理服务通信异常",
            new IOException("Connection reset by peer"));
}

// 2.1 模拟跨进程 RPC 调用失败后还原 BusinessException 并绑定远端 traceId
@GetMapping("/error/remote-business")
public Result<Void> triggerRemoteBusinessException() {
    Result<Void> remoteResponse = Result.<Void>fail(5002, "下游库存服务锁定失败")
            .traceId("rpc-inventory-trace-502");
    remoteResponse.getOrThrow();
    return Result.success();
}

// 3. 未捕获未知根异常（生产强制脱敏，MDC traceId 闭环溯源）
@GetMapping("/error/unexpected")
public Result<Void> triggerUnexpectedException() {
    throw new NullPointerException("内部系统模拟空指针异常");
}

// 4. 大文件超限异常（MaxUploadSizeExceededException -> 413 Payload Too Large）
@GetMapping("/error/payload-too-large")
public Result<Void> triggerMaxUploadSizeExceeded() {
    throw new MaxUploadSizeExceededException(10485760L);
}

// 5. 异步请求处理超时异常（AsyncRequestTimeoutException -> 503 Service Unavailable）
@GetMapping("/error/async-timeout")
public Result<Void> triggerAsyncTimeout() {
    throw new AsyncRequestTimeoutException();
}

// 6. @RequestParam 文件上传端点（客户端发送非 multipart 请求或畸形 multipart 报文 -> 400）
@PostMapping("/error/upload-param")
public Result<String> uploadFileByParam(@RequestParam("file") MultipartFile file) {
    return Result.success(file.getOriginalFilename());
}
```

#### 真实 HTTP 响应报文验证

##### (1) 业务受控异常 (`GET /sample/web/contract/error/business`)
```json
{
  "code": 400,
  "msg": "用户积分余额不足",
  "data": null,
  "success": false,
  "traceId": "f1a2b3c4d5e6f7a8"
}
```

##### (2) 未知系统异常生产脱敏 (`GET /sample/web/contract/error/unexpected`)
```json
{
  "code": 500,
  "msg": "系统繁忙，请稍后再试",
  "data": null,
  "success": false,
  "traceId": "a9b8c7d6e5f4a3b2"
}
```

##### (3) 上传文件超限拦截 (`GET /sample/web/contract/error/payload-too-large`)
```json
{
  "code": 413,
  "msg": "上传文件大小超出限制",
  "data": null,
  "success": false,
  "traceId": "b1c2d3e4f5a6b7c8"
}
```

##### (4) 非 multipart 或畸形上传请求拦截 (`POST /sample/web/contract/error/upload-param` 或缺 boundary 请求)
```json
{
  "code": 400,
  "msg": "文件上传请求格式不合法或内容解析失败",
  "data": null,
  "timestamp": 1795730006721,
  "traceId": "2c3fe02b7765675aaebdf920e8336da0",
  "success": false
}
```

---

### 3.4 业务领域异常定制扩展点 (`GlobalExceptionCustomizer` SPI)

#### 场景痛点与扩展机制
- 业务系统常需集成第三方 SDK（如微信/支付宝支付 SDK、短信网关、风控云服务），其抛出的专有受检异常需要转译为自定义业务错误码（如 `40020`）；
- 严禁直接侵入修改 Starter 内部的 `GlobalExceptionHandler` 源码；
- 框架提供 `GlobalExceptionCustomizer` SPI 接口，支持通过 `@Order` 声明链式优先级。当转译器识别目标异常时返回非空 `Result<?>` 即完成处理；返回 `null` 则平滑穿透至下一定制器或默认处理器。

#### 1:1 实测业务代码范式

```java
package io.github.atengk.boot.sample.web.exception;

/**
 * 支付通道专有受控异常
 */
public class PaymentChannelException extends RuntimeException {
    private final String channelCode;

    public PaymentChannelException(String channelCode, String message) {
        super(message);
        this.channelCode = channelCode;
    }

    public String getChannelCode() { return channelCode; }
}
```

```java
package io.github.atengk.boot.sample.web.handler;

import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.sample.web.exception.PaymentChannelException;
import io.github.atengk.boot.web.handler.GlobalExceptionCustomizer;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * 支付通道异常自定义转译器
 */
@Component
@Order(10)
public class PaymentExceptionCustomizer implements GlobalExceptionCustomizer {

    @Override
    public Result<?> customize(Throwable throwable) {
        if (throwable instanceof PaymentChannelException pce) {
            // 转译为自定义领域状态码 40020
            return Result.fail(40020, "支付通道异常 [" + pce.getChannelCode() + "]: " + pce.getMessage());
        }
        return null;
    }
}
```

#### 真实 HTTP 响应报文验证 (`GET /sample/web/contract/error/payment`)
```json
{
  "code": 40020,
  "msg": "支付通道异常 [ALIPAY]: 通道账户可用余额不足",
  "data": null,
  "success": false,
  "traceId": "c3d4e5f6a7b8c9d0"
}
```

---

### 3.5 Web 只读枚举字典与 Jackson 强类型双向反序列化

#### 场景痛点
1. **下拉字典割裂**：前端下拉选项依赖零散接口，重复开发且无法随后端枚举变动即时同步；
2. **反射穿透隐患**：传统字典方案往往通过“传类全路径”任意反射枚举，存在严重的安全代码执行漏洞（RCE）与 GC 压力；
3. **入参反序列化断层**：Controller Request DTO 接收枚举参数时，Jackson 原生默认只认常量名，前端传入数字 code（如 `1`）或字符串 code（如 `"1"`）直接反序列化崩溃；
4. **多语言割裂**：国际化应用中，枚举选项文案无法随请求头 `Accept-Language` 动态切换。

#### 专属 YAML 配置片段
```yaml
ateng:
  boot:
    web:
      enum:
        # 是否启用枚举字典扫描注册表与自动装配（默认 false，按需开启）
        enabled: true
        # 是否暴露内置只读 HTTP 控制器（默认 true；设为 false 时仅保留 EnumDictionaryRegistry 交由上游自行接管路由与权限）
        endpoint-enabled: true
        # 枚举字典 HTTP 端点前缀（默认 /api/system/enums）
        path-prefix: /api/system/enums
        # 枚举命名策略（LOWER_CAMEL_CASE / SNAKE_CASE / ORIGINAL，默认 LOWER_CAMEL_CASE）
        naming-strategy: LOWER_CAMEL_CASE
        # 枚举扫描包路径（支持同时扫描业务枚举包与底座核心枚举包）
        scan-packages:
          - io.github.atengk.boot.sample.web.enums
          - io.github.atengk.boot.core.audit
```

#### 核心机制与五维生产模型
- **启动期白名单扫描与 Fail-Fast 阻断**：严格依据 `scan-packages` 白名单扫描，绝不运行时任意类反射；启动期发现同名或别名碰撞立即终止应用启动；
- **只读不可变预热与零 GC 分配**：预编译构建为不可变 Map，运行时提供 $O(1)$ 无锁纯内存检索，零锁争用与零瞬态垃圾对象；
- **三阶只读 HTTP 端点与上游自主接管开关 (`endpoint-enabled`)**：
  - 默认（`endpoint-enabled: true`）自动注册 `EnumDictionaryController`：单枚举查询 `GET /api/system/enums/{name}`、批量聚合查询 `POST/GET /api/system/enums/batch`、全量目录检索 `GET /api/system/enums`；
  - 当需要将接口路由、Sa-Token 细粒度权限控制（如 `@SaCheckPermission`）或按租户/角色裁剪完全交由上游工程处理时，可配置 `ateng.boot.web.enum.endpoint-enabled: false` 物理关闭内置控制器，容器仍保留 `EnumDictionaryRegistry` 供上游 Controller 注入复用；
- **Jackson 强类型双向反序列化**：自动装配 `BaseEnumDeserializer`，Controller DTO 可直接声明强类型枚举字段（如 `private UserStatusEnum status;`），前端无论传入数字 `1`、字符串 `"1"` 还是常量名 `"ACTIVE"`（大小写不敏感），均能精准自动映射为枚举实例；
- **多语言 (i18n) 透明适配与平滑回退**：弱依赖接入 Spring `MessageSource` 与 `LocaleContextHolder`，自动按 `enum.{SimpleName}.{NAME}` 规则提取当前请求区域设置文案；未配置国际化时平滑回退为枚举自带的 `getLabel()`。

#### 1:1 实测业务代码范式

```java
package io.github.atengk.boot.sample.web.enums;

import io.github.atengk.boot.core.annotation.EnumAlias;
import io.github.atengk.boot.core.enums.IBaseEnum;
import java.util.Map;

// 1. 实现 IBaseEnum<Integer>，重写 getDisabled 与 getExtra 携带扩展样式
public enum UserStatusEnum implements IBaseEnum<Integer> {
    ACTIVE(1, "启用"),
    DISABLED(2, "禁用") {
        @Override
        public Boolean getDisabled() { return true; }
        @Override
        public Map<String, Object> getExtra() { return Map.of("color", "red", "reason", "违规停用"); }
    },
    LOCKED(3, "锁定");

    private final Integer code;
    private final String label;

    UserStatusEnum(Integer code, String label) {
        this.code = code;
        this.label = label;
    }

    @Override public Integer getCode() { return code; }
    @Override public String getLabel() { return label; }
}

// 2. 显式标注 @EnumAlias 别名覆盖
@EnumAlias("orderType")
public enum OrderTypeEnum implements IBaseEnum<String> {
    NORMAL("normal", "普通订单"),
    SECKILL("seckill", "秒杀订单"),
    PROMOTION("promotion", "促销订单");

    private final String code;
    private final String label;

    OrderTypeEnum(String code, String label) {
        this.code = code;
        this.label = label;
    }

    @Override public String getCode() { return code; }
    @Override public String getLabel() { return label; }
}
```

```java
package io.github.atengk.boot.sample.web.dto;

import io.github.atengk.boot.core.annotation.InEnum;
import io.github.atengk.boot.sample.web.enums.OrderTypeEnum;
import io.github.atengk.boot.sample.web.enums.UserStatusEnum;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.io.Serializable;
import lombok.Data;

@Data
public class WebEnumUserRequest implements Serializable {
    @NotBlank(message = "用户名不能为空")
    private String username;

    // 第一道防线：校验原始编码合法性
    @NotNull(message = "状态编码不能为空")
    @InEnum(value = UserStatusEnum.class, message = "用户状态编码不合法")
    private Integer statusCode;

    // Jackson 强类型双向反序列化绑定：前端传 1, "1", "ACTIVE" 均可自动解析
    private UserStatusEnum status;

    private OrderTypeEnum orderType;
}
```

```java
// Controller 端点：接收强类型枚举绑定请求
@PostMapping("/enum-bind")
public Result<WebEnumUserResponse> bindEnum(@Valid @RequestBody WebEnumUserRequest request) {
    return Result.success(new WebEnumUserResponse(
            request.getUsername(),
            request.getStatusCode(),
            request.getStatus(),
            request.getOrderType()
    ));
}

// 上游自定义枚举字典接口（关闭内置端点 endpoint-enabled=false 后由上游自行接管路由与权限）
private final ObjectProvider<EnumDictionaryRegistry> enumDictionaryRegistryProvider;

@GetMapping("/enums/custom-catalog")
public Result<Map<String, List<OptionItem<Object>>>> getCustomEnumCatalog(
        @RequestParam(value = "names", required = false) List<String> names) {
    EnumDictionaryRegistry registry = enumDictionaryRegistryProvider.getIfAvailable();
    if (registry == null) {
        return Result.success(Collections.emptyMap());
    }
    if (names == null || names.isEmpty()) {
        return Result.success(registry.getAllOptions());
    }
    return Result.success(registry.getBatchOptions(names));
}
```

#### 真实 HTTP 响应报文验证

##### (1) 查询单枚举字典 (`GET /api/system/enums/userStatus`)
```json
{
  "code": 200,
  "msg": "操作成功",
  "data": [
    {
      "code": 1,
      "label": "启用",
      "disabled": false,
      "extra": {}
    },
    {
      "code": 2,
      "label": "禁用",
      "disabled": true,
      "extra": {
        "color": "red",
        "reason": "违规停用"
      }
    },
    {
      "code": 3,
      "label": "锁定",
      "disabled": false,
      "extra": {}
    }
  ],
  "success": true,
  "traceId": "9b1c2d3e4f5a6b7c"
}
```

##### (2) 批量聚合字典 (`POST /api/system/enums/batch` 入参 `["userStatus", "orderType"]`)
```json
{
  "code": 200,
  "msg": "操作成功",
  "data": {
    "userStatus": [
      { "code": 1, "label": "启用", "disabled": false, "extra": {} },
      { "code": 2, "label": "禁用", "disabled": true, "extra": { "color": "red", "reason": "违规停用" } },
      { "code": 3, "label": "锁定", "disabled": false, "extra": {} }
    ],
    "orderType": [
      { "code": "normal", "label": "普通订单", "disabled": false, "extra": {} },
      { "code": "seckill", "label": "秒杀订单", "disabled": false, "extra": {} },
      { "code": "promotion", "label": "促销订单", "disabled": false, "extra": {} }
    ]
  },
  "success": true,
  "traceId": "a1b2c3d4e5f60718"
}
```

##### (3) Jackson 强类型枚举自动反序列化 (`POST /sample/web/contract/enum-bind`)
入参无论传整型 `1` 还是字符串 `"1"` 亦或常量名 `"ACTIVE"`，后端均能精准映射为强类型枚举：
```json
// 请求体
{
  "username": "张三",
  "statusCode": 1,
  "status": "ACTIVE",
  "orderType": "normal"
}

// 响应体 (HTTP 200)
{
  "code": 200,
  "msg": "操作成功",
  "data": {
    "username": "张三",
    "statusCode": 1,
    "status": "ACTIVE",
    "orderType": "NORMAL"
  },
  "success": true,
  "traceId": "7ebf8152661ffdafc927a86c0646e1d9"
}
```

---

## 4. 全链路追踪、请求体缓存与双向可观测审计

### 4.1 全链路追踪与 MDC 安全流转 (`TraceFilter` & `TraceUtil`)

#### 场景痛点
微服务或高并发单体应用在排查生产异常时，若缺乏唯一的全链路追踪 ID，海量并发日志交织在一起无法还原现场调用上下文；若异步线程池或虚拟线程未透传该上下文，排障链条将在异步边界彻底断裂；若请求出口处未彻底清理 ThreadLocal，将引发线程复用下的上下文脏读与内存泄露。

#### 专属 YAML 配置片段
```yaml
ateng:
  boot:
    web:
      trace:
        # 是否启用全链路追踪过滤器（默认 true）
        enabled: true
        # HTTP 链路追踪请求头/响应头名称（默认 X-Trace-Id）
        header: X-Trace-Id
        # 入站追踪标识最大允许长度（默认 64；超长或含非法字符时重生成安全 UUID 防日志注入）
        max-length: 64
```

#### 核心机制与全链路流转
- **入口安全校验与自洽生成**：提取入站请求头 `X-Trace-Id` 并严格校验长度不超过 `max-length`（默认 `64`）且仅含安全字符集 `[a-zA-Z0-9._:-]`（防御 CRLF 日志注入与超长载荷）；若缺失或非法，则基于无锁 `IdUtil.fastSimpleUUID()` 自动重新生成 32 位安全 UUID；
- **MDC 注入与响应头回写**：将合法 TraceId 注入 SLF4J MDC `traceId`，并在 HTTP 响应头自动回写 `X-Trace-Id`，便于前端与网关协同溯源；
- **控制面与在途自计数隔离**：自动排除优雅停机控制面端点（`/pre-stop`、`/actuator/pre-stop` 及自定义 `mvc-endpoint-path`）的在途请求自计数，防止 `preStop` 请求本身导致 `TraceFilter.getActiveRequestCount()` 永久不为零；
- **确定性出口现场清理**：在 `TraceFilter` 的 `finally` 块中严格执行 `TraceUtil.clear()`（MDC 现场清空），杜绝 Servlet 容器线程池内存泄露或跨请求污染；
- **虚拟线程与异步透传**：配合 Core 模块的 `ContextCopyingTaskDecorator` 与受管线程池，异步任务与虚拟线程可无感透传 `traceId`。

#### 1:1 实测业务代码范式
```java
// Controller 端点：获取当前请求的全局 TraceId 与虚拟线程透传状态
@GetMapping("/trace")
public Result<String> getTraceId() {
    return Result.success(TraceUtil.getTraceId());
}

@GetMapping("/virtual-thread")
public Result<Map<String, Object>> checkVirtualThread() throws Exception {
    Map<String, Object> data = new LinkedHashMap<>();
    Executor executor = taskExecutorProvider.getIfAvailable();
    if (executor != null) {
        CompletableFuture<Boolean> future = CompletableFuture.supplyAsync(
                () -> isVirtualThread(Thread.currentThread()),
                executor
        );
        data.put("isVirtual", future.get(3, TimeUnit.SECONDS));
    } else {
        data.put("isVirtual", isVirtualThread(Thread.currentThread()));
    }
    data.put("threadName", Thread.currentThread().getName());
    data.put("traceId", TraceUtil.getTraceId());
    return Result.success(data);
}
```

#### 真实 HTTP 响应报文验证 (`GET /sample/web/observability/trace`)
```http
HTTP/1.1 200 OK
X-Trace-Id: custom-trace-88889999
Content-Type: application/json

{
  "code": 200,
  "msg": "操作成功",
  "data": "custom-trace-88889999",
  "success": true,
  "traceId": "custom-trace-88889999"
}
```

---

### 4.2 通用请求体可重读管道与载荷防爆 (`ContentCachingFilter`)

#### 场景痛点
Servlet 标准的 `HttpServletRequest.getInputStream()` 属于单向瞬态流，一旦被加签验签切面、操作审计或认证过滤器读取一次后流便耗尽，后续 Controller 将直接抛出 `HttpMessageNotReadableException`；若盲目缓冲所有报文，攻击者投递超大载荷将瞬间引发应用内存溢出（OOM）。

#### 专属 YAML 配置片段
```yaml
ateng:
  boot:
    web:
      body-cache:
        # 单次请求体最大缓存与重读容量限制（超限快速失败截断防 OOM，默认 2MB）
        max-body-size: 2MB
```

#### 核心机制
- **按需条件装配**：仅在开启 API 加签验签或 Payload 采样日志时激活，关闭时零包装开销；
- **安全可重读包装**：自动将 POST/PUT/PATCH 请求升级为 `CachedBodyHttpServletRequest`，支持多次重复调用 `getInputStream()`；
- **智能跳过与载荷截断**：自动跳过 `multipart/form-data` 文件上传与普通表单；
- **413 优雅降级与快速失败屏障**：单次请求体超出 `max-body-size`（强类型 DataSize）时抛出 `PAYLOAD_TOO_LARGE` (413) 业务异常；`ContentCachingFilter` 就近拦截，回写 `X-Trace-Id` 标头并通过 `ServletUtil.writeJson` 直接输出 HTTP 200 + Result 413 JSON 报文并关闭流，杜绝大载荷击穿应用层与打爆堆内存。

#### 1:1 实测业务代码范式
```java
// Controller 端点：多次连续读取输入流验证可重复消费能力
@PostMapping("/body-cache")
public Result<Map<String, Object>> testBodyCache(HttpServletRequest request) throws IOException {
    // 第一次读取
    byte[] firstRead = request.getInputStream().readAllBytes();
    // 第二次在同一次请求中再次读取输入流
    byte[] secondRead = request.getInputStream().readAllBytes();

    boolean isCachedWrapper = request instanceof CachedBodyHttpServletRequest;
    byte[] cachedBodyBytes = isCachedWrapper
            ? ((CachedBodyHttpServletRequest) request).getCachedBody()
            : new byte[0];

    Map<String, Object> map = new LinkedHashMap<>();
    map.put("firstReadLength", firstRead.length);
    map.put("secondReadLength", secondRead.length);
    map.put("isCachedWrapper", isCachedWrapper);
    map.put("cachedLength", cachedBodyBytes.length);
    map.put("contentMatch", firstRead.length == secondRead.length);
    return Result.success(map);
}
```

#### 真实 HTTP 响应报文验证 (`POST /sample/web/observability/body-cache`)
```json
{
  "code": 200,
  "msg": "操作成功",
  "data": {
    "firstReadLength": 47,
    "secondReadLength": 47,
    "isCachedWrapper": true,
    "cachedLength": 47,
    "contentMatch": true
  },
  "success": true,
  "traceId": "a1b2c3d4e5f60718"
}
```

---

### 4.3 HTTP Payload 双向安全采样打印与截断防 OOM (`PayloadLoggingFilter`)

#### 场景痛点
线上排查接口交互纠纷或第三方回调对接时，往往需要完整的请求体与响应体日志。但传统 LogFilter 极易引发三个致命问题：①日志被拆分为多行，在多线程高并发下交织断裂无法检索；②密码、Token、私钥等凭据在日志中裸奔泄露；③文件上传或大报文导致日志巨幅膨胀与内存爆仓。

#### 专属 YAML 配置片段
```yaml
ateng:
  boot:
    web:
      payload-log:
        # 是否启用 HTTP 请求/响应双向安全采样日志（默认 false）
        enabled: true
        # 单次最大采样打印字节上限（超限自动截断防爆，默认 4KB）
        max-payload-size: 4KB
        # 免采样路径白名单（支持 Ant 通配符）
        exclude-urls:
          - "/actuator/**"
          - "/sample/web/observability/payload-excluded"
```

#### 核心机制
- **单行聚合日志**：在请求出口处单行聚合输出包含 `traceId`、`method`、`uri`、`status`、`cost`、`reqBody` 与 `respBody` 的 `[HTTP_PAYLOAD]` 日志；
- **二进制与导出流防 OOM 透传**：`PayloadLoggingFilter.isBinaryOrMultipart` 自动过滤 `multipart/*`、音视频图片、`text/event-stream`、`application/octet-stream`、Office（`.xlsx` / `.xls` / `.docx` / `.doc`）、CSV（`text/csv` / `application/csv`）、PDF 与压缩归档响应，日志以 `[BINARY_STREAM]` 占位，同时联动 `@ApiEncrypt`（`ApiCryptoResponseWrapper`）直接透传导出流避免加密破坏文件；
- **凭据正则掩码**：内建高性能正则过滤器，对 JSON、表单及 XML 格式中的 `password`、`pwd`、`secret`、`token`、`authorization` 等凭据自动打码替换为 `***`；
- **强类型截断防爆**：超出 `max-payload-size`（默认 4KB）的超长报文自动截断并追加 `... [TRUNCATED]` 标识；
- **状态码自适应提升**：正常请求输出 INFO 级别日志；状态码 $\ge 400$ 自动提升为 WARN 级别；并在 `finally` 中确定性调用 `responseWrapper.copyBodyToResponse()`，杜绝丢包。

#### 1:1 实测业务代码范式
```java
// 1. 业务回显端点（自动触发双向采样与凭据打码）
@PostMapping("/payload-echo")
public Result<Map<String, Object>> echoPayload(@RequestBody Map<String, Object> payload) {
    return Result.success(payload);
}

// 2. 免采样白名单端点（匹配 exclude-urls 跳过日志打印）
@PostMapping("/payload-excluded")
public Result<Map<String, Object>> excludedPayload(@RequestBody Map<String, Object> payload) {
    return Result.success(payload);
}
```

#### 后台聚合日志输出范式
```text
2026-11-07 23:43:48.905 INFO  [main] [trace-payload-001] i.g.a.b.web.filter.PayloadLoggingFilter : [HTTP_PAYLOAD] traceId=[trace-payload-001], method=[POST], uri=[/sample/web/observability/payload-echo], status=[200], cost=[4ms], reqBody=[{"username":"audit-admin","password":"***","token":"***","amount":100}], respBody=[{"code":200,"msg":"操作成功","data":{"username":"audit-admin","password":"***","token":"***","amount":100},"traceId":"trace-payload-001","success":true}]
```

---

### 4.4 声明式企业级操作审计切面与存储解耦 SPI (`@OperateLog` & `OperateLogStorageProvider`)

#### 场景痛点
等保合规要求核心业务系统对操作员的重要行为（新增、修改、删除、导出等）留存结构化审计痕迹。然而手写审计日志极易入侵业务代码，且容易在审计日志中遗留密码明文，或在脱敏过程中污染 JVM 内存实体导致写回数据库被二次损坏。

#### 专属 YAML 配置片段
```yaml
ateng:
  boot:
    web:
      operate-log:
        # 是否启用企业级声明式操作审计切面（默认 true）
        enabled: true
        # 是否在异步派发前同步采集 HTTP User-Agent 请求头（默认 true）
        collect-user-agent: true
        # 是否基于 Core UserAgentUtil 解析 browser 与 os 字段（默认 true）
        parse-user-agent: true
        # 采集保存的 User-Agent 最大长度限制（默认 512，防超长恶意头污染存储）
        user-agent-max-length: 512
        # 全局默认请求 URL 采集策略（默认 RAW_URI 保持 100% 向后兼容；可选 BEST_MATCHING_PATTERN 采集 Spring MVC 路由模板）
        url-strategy: RAW_URI
        # 自动启用路由模板采集的 Ant 风格路径列表（当 @OperateLog 未显式覆盖策略时，命中规则的接口自动切换为 BEST_MATCHING_PATTERN）
        template-urls:
          - "/sample/web/observability/audit/tickets/**"
        # 全局默认敏感排除参数基线（与 @OperateLog#excludeParams 合并并忽略大小写递归掩码）
        default-exclude-params:
          - password
          - passwd
          - pwd
          - oldPassword
          - newPassword
          - confirmPassword
          - secret
          - token
          - accessToken
          - refreshToken
          - authorization
```

#### 核心机制与五维生产模型
- **声明式无侵入拦截**：通过 `@OperateLog(module, type, description, excludeParams, urlStrategy)` 标注 Controller 类或方法即可完成审计采集；
- **请求路由模板采集与 URL 脱敏管道（四阶优先级 + SPI）**：
  - 默认全局策略保持 `OperateLogUrlStrategy.RAW_URI`（原样记录 `request.getRequestURI()`，100% 向后兼容）；针对路径参数（`@PathVariable`）携带高熵会话句柄或一次性令牌的接口，支持配置 `OperateLogUrlStrategy.BEST_MATCHING_PATTERN` 优先读取 `HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE`（如 `/sample/web/observability/audit/sessions/{sessionHandle}`，属性缺失或空白时安全回退 `RAW_URI`）；
  - **四阶优先级裁决**：方法级 `@OperateLog#urlStrategy`（非 `DEFAULT`） > 类级 `@OperateLog#urlStrategy`（非 `DEFAULT`） > 全局 `template-urls` Ant 规则命中（兼容带/不带 `context-path`） > 全局 `url-strategy`（兜底 `RAW_URI`）；
  - **轻量链式 SPI 与安全净化**：在请求线程同步阶段按 `@Order` 顺次执行容器中的 `OperateLogUrlCustomizer`（入参为不可变 `OperateLogUrlContext`，任一定制器抛异常或返回 `null` 时记录 WARN 并 Fail-Safe 回退既定 `resolvedUrl`），并对最终落库的 `requestUrl` 过滤 ASCII 控制字符防日志注入；
  - **路径参数联动提示**：`requestParams` 默认受 `excludeParams` 与 11 项 `default-exclude-params` 控制；若需同步掩码敏感 `@PathVariable`（如 `sessionHandle`），请在对应接口将其参数名纳入 `excludeParams`；
- **四维上下文与同步 UA 采集**：在请求线程内同步关联 $\langle\text{MDC traceId}, \text{User}, \text{TenantId}, \text{ClientIp}\rangle$，并在异步派发前经由 `ServletUtil.getUserAgent` 读取 HTTP `User-Agent` 标头，过滤控制字符（`\r`/`\n`/`\t` 防日志注入）并按 `user-agent-max-length`（默认 `512`）截断后填入 `OperateLogModel` 一等字段（`userAgent` 及按 `parse-user-agent` 开关委托 Core `UserAgentUtil` 解析出的 `browser`、`os`），确保异步存储线程不依赖已销毁的 `HttpServletRequest`；
- **全局默认基线 + 嵌套递归脱敏**：即使 `@OperateLog` 未显式指定 `excludeParams`，也自动叠加 `ateng.boot.web.operate-log.default-exclude-params`（内建 11 项密码/令牌/密钥敏感字段基线），通过共享原语 `AuditParamSanitizer` 对方法入参、嵌套实体、`Map` 与集合执行忽略大小写递归替换为 `[EXCLUDED]` 并防御循环引用（`[CIRCULAR_REF]`）；
- **出参动态脱敏与内存真明文守卫**：出参序列化时自动联动 Core 模块的 `@FieldSensitive` 对手机号等敏感字段掩码入库（如 `138****5678`），同时断言 JVM 内存实体中的字段 100% 保持原始真明文；
- **异常捕获与透明重抛**：业务方法异常时，切面捕获并记录错误信息与状态（`status = 1`），保留原始异常因果链原样向外抛出；
- **存储架构解耦 SPI 与事件广播**：`OperateLogStorageProvider` 为 `@FunctionalInterface` SPI，唯一抽象契约为 `store(OperateLogModel)`，默认由 `DefaultOperateLogStorageProvider` 以 SLF4J 格式化 JSON 保底输出，同时发布 `OperateLogEvent` 应用事件，业务系统可轻松扩展投递至 MySQL、Elasticsearch 或 Kafka。

#### 1:1 实测业务代码范式
```java
// 1. 新增操作员审计（排除 password 入参，出参 phone 动态脱敏）
@PostMapping("/audit/operator")
@OperateLog(
        module = "权限中心",
        type = OperateTypeEnum.INSERT,
        description = "新增系统操作员",
        excludeParams = {"password"}
)
public Result<UserRegisterVO> createOperator(@Valid @RequestBody AuditUserDTO dto) {
    UserRegisterVO vo = UserRegisterVO.builder()
            .id(1846182948192841920L)
            .name(dto.getUsername())
            .age(28)
            .email(dto.getEmail() != null ? dto.getEmail() : "operator@example.com")
            .phone(dto.getPhone() != null ? dto.getPhone() : "13812345678")
            .build();
    return Result.success(vo);
}

// 2. 无显式 excludeParams 时的默认 11 项敏感基线递归掩码（password/token/authorization 等自动掩码）
@PostMapping("/audit/default-mask")
@OperateLog(module = "权限中心", type = OperateTypeEnum.OTHER, description = "默认基线操作审计")
public Result<Map<String, Object>> operateLogDefaultMask(@RequestBody Map<String, Object> payload) {
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("account", payload.get("account"));
    data.put("status", "MASKED");
    return Result.success(data);
}

// 3. 查询操作员详情审计
@GetMapping("/audit/operator/{id}")
@OperateLog(
        module = "权限中心",
        type = OperateTypeEnum.QUERY,
        description = "查询操作员详情"
)
public Result<UserRegisterVO> getOperator(@PathVariable Long id) {
    UserRegisterVO vo = UserRegisterVO.builder()
            .id(id)
            .name("系统管理员")
            .age(30)
            .email("admin@example.com")
            .phone("13912345678")
            .build();
    return Result.success(vo);
}

// 4. 业务操作异常审计（记录失败状态并原样重抛）
@GetMapping("/audit/error")
@OperateLog(
        module = "权限中心",
        type = OperateTypeEnum.OTHER,
        description = "异常操作审计"
)
public Result<Void> triggerAuditError() {
    throw new BusinessException(CommonResultCode.BAD_REQUEST.getCode(), "操作员状态已冻结，禁止变更");
}

// 5. 强退在线会话审计（注解显式声明 BEST_MATCHING_PATTERN，requestUrl 落库为 /sample/web/observability/audit/sessions/{sessionHandle}）
@DeleteMapping("/audit/sessions/{sessionHandle}")
@OperateLog(
        module = "在线会话",
        type = OperateTypeEnum.DELETE,
        description = "强退在线会话",
        excludeParams = {"sessionHandle"},
        urlStrategy = OperateLogUrlStrategy.BEST_MATCHING_PATTERN
)
public Result<Map<String, Object>> revokeOnlineSession(@PathVariable String sessionHandle) {
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("revoked", true);
    data.put("handleLength", sessionHandle != null ? sessionHandle.length() : 0);
    return Result.success(data);
}

// 6. 作废临时凭证工单审计（由全局 ateng.boot.web.operate-log.template-urls 命中自动采集路由模板）
@DeleteMapping("/audit/tickets/{ticketNo}")
@OperateLog(
        module = "凭证工单",
        type = OperateTypeEnum.DELETE,
        description = "作废临时凭据",
        excludeParams = {"ticketNo"}
)
public Result<Map<String, Object>> voidSecurityTicket(@PathVariable String ticketNo) {
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("voided", true);
    data.put("ticketLength", ticketNo != null ? ticketNo.length() : 0);
    return Result.success(data);
}

// 7. 吊销个人访问令牌审计（Controller 端点 + OperateLogUrlCustomizer SPI 对路径尾段局部保留首尾掩码）
@DeleteMapping("/audit/tokens/{tokenId}")
@OperateLog(
        module = "个人令牌",
        type = OperateTypeEnum.DELETE,
        description = "吊销访问令牌",
        excludeParams = {"tokenId"}
)
public Result<Map<String, Object>> revokePersonalToken(@PathVariable String tokenId) {
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("revoked", true);
    data.put("tokenLength", tokenId != null ? tokenId.length() : 0);
    return Result.success(data);
}

@Component
public class SampleOperateLogUrlCustomizer implements OperateLogUrlCustomizer {

    private static final String TOKEN_PATH_PREFIX = "/sample/web/observability/audit/tokens/";

    @Override
    public String customize(OperateLogUrlContext context) {
        if (context == null) {
            return null;
        }
        String rawUri = context.rawUri();
        if (rawUri == null || !rawUri.startsWith(TOKEN_PATH_PREFIX)) {
            return context.resolvedUrl();
        }
        String rawToken = rawUri.substring(TOKEN_PATH_PREFIX.length());
        if (rawToken.isEmpty()) {
            return context.resolvedUrl();
        }
        return TOKEN_PATH_PREFIX + DesensitizeUtil.maskKeepHeadTail(rawToken, 4, 2);
    }
}
```

#### 存储模型快照 (`OperateLogModel`)
```json
{
  "traceId": "trace-audit-001",
  "userName": "admin-operator",
  "tenantId": "tenant-888",
  "clientIp": "127.0.0.1",
  "userAgent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36",
  "browser": "Chrome",
  "os": "Windows",
  "module": "权限中心",
  "operateType": "INSERT",
  "description": "新增系统操作员",
  "requestParams": "{\"username\":\"audit-user\",\"password\":\"[EXCLUDED]\",\"email\":\"audit@example.com\",\"phone\":\"13812345678\"}",
  "responseResult": "{\"code\":200,\"msg\":\"操作成功\",\"data\":{\"id\":\"1846182948192841920\",\"name\":\"audit-user\",\"age\":28,\"email\":\"audit@example.com\",\"phone\":\"138****5678\"},\"success\":true}",
  "status": 0,
  "costTime": 4,
  "errorMsg": null
}
```

---

### 4.5 轻量级接口耗时日志与出入参审计 (`@WebLog`)

#### 场景痛点
排查接口偶发慢响应或线上入参复现时，业务开发常常在方法开头与结尾手工编写繁琐且易漏的 `log.info`，不仅产生面条代码，还容易因序列化大文件（如 `MultipartFile`）导致内存 OOM。

#### 专属 YAML 配置片段
```yaml
ateng:
  boot:
    web:
      log:
        # 是否启用接口耗时与出入参审计日志切面（默认 false，按需开启）
        enabled: true
        # 全局默认敏感排除参数基线（与 @WebLog#excludeParams 合并并忽略大小写递归掩码）
        default-exclude-params:
          - password
          - passwd
          - pwd
          - oldPassword
          - newPassword
          - confirmPassword
          - secret
          - token
          - accessToken
          - refreshToken
          - authorization
```

#### 核心机制
- **声明式一行标注**：使用 `@WebLog(value = "...", printParams = true, printResult = true, printCostTime = true)` 即可自动打印请求开始与结束日志；
- **默认基线叠加与嵌套递归脱敏**：与 `@OperateLog` 共享 `AuditParamSanitizer`，默认自动叠加 `ateng.boot.web.log.default-exclude-params`（11 项默认敏感字段）与注解 `excludeParams`，对嵌套对象、`Map`、集合中的对应敏感键忽略大小写递归替换为 `[EXCLUDED]`；
- **防 OOM 占位保护**：自动检测 `MultipartFile`、`HttpServletRequest`、`HttpServletResponse` 等不可序列化或大对象，并以 `[MultipartFile: filename, size]` 自动占位，杜绝内存爆仓。

#### 1:1 实测业务代码范式
```java
// 1. 操作员档案更新耗时审计（显式 excludeParams 叠加默认基线）
@PostMapping("/weblog")
@WebLog(value = "操作员档案更新耗时审计", excludeParams = {"password"}, printCostTime = true)
public Result<Map<String, Object>> webLogDemo(@Valid @RequestBody AuditUserDTO dto) {
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("operator", dto.getUsername());
    data.put("status", "AUDITED");
    data.put("traceId", TraceUtil.getTraceId());
    return Result.success(data);
}

// 2. 无显式 excludeParams 时的默认 11 项敏感基线自动脱敏
@PostMapping("/weblog/default-mask")
@WebLog(value = "默认基线WebLog审计", printCostTime = true)
public Result<Map<String, Object>> webLogDefaultMask(@RequestBody Map<String, Object> payload) {
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("account", payload.get("account"));
    data.put("traceId", TraceUtil.getTraceId());
    return Result.success(data);
}
```

#### 后台日志输出范式
```text
2026-11-07 23:43:48.755 INFO  [main] [8eb3869ffe6423ed77edfd47e3a65d88] i.g.atengk.boot.web.aspect.WebLogAspect : [WebLog] 开始请求: URL=[POST /sample/web/observability/weblog], IP=[127.0.0.1], 操作=[操作员档案更新耗时审计], 目标=[io.github.atengk.boot.sample.web.controller.WebObservabilityAndAuditController#webLogDemo], 入参={"dto":{"username":"weblog-tester","password":"[EXCLUDED]","email":null,"phone":null}}
2026-11-07 23:43:48.757 INFO  [main] [8eb3869ffe6423ed77edfd47e3a65d88] i.g.atengk.boot.web.aspect.WebLogAspect : [WebLog] 结束请求: URL=[POST /sample/web/observability/weblog], 耗时=[2ms], 出参={"code":200,"msg":"操作成功","data":{"operator":"weblog-tester","status":"AUDITED","traceId":"8eb3869ffe6423ed77edfd47e3a65d88"},"success":true}
```

---

### 4.6 长耗时慢请求性能主动告警 (`SlowRequestFilter`)

#### 场景痛点
生产环境中偶发的大报表统计、复杂多表联查或网络调用卡顿容易拖垮容器吞吐量。若依赖排查日志逐条定位，滞后性极大；若无脑拦截所有长连接，又会误伤 WebSocket、SSE 流式推送与大文件下载。

#### 专属 YAML 配置片段
```yaml
ateng:
  boot:
    web:
      slow-request:
        # 是否启用慢请求性能主动告警过滤器（默认 true）
        enabled: true
        # 慢请求耗时判定阈值（超过该时长输出 WARN 告警日志，默认 3s）
        threshold: 3s
        # 慢请求告警豁免白名单路径（支持 Ant 通配符，自动放行免打扰）
        exclude-urls:
          - "/actuator/**"
          - "/sample/web/observability/slow-excluded"
        # 是否跳过文件下载与 Excel/CSV/PDF/ZIP 等导出流响应告警（默认 true）
        skip-download-responses: true
        # 额外自定义跳过告警的响应 Content-Type 列表（支持精确 MIME、前缀或 * 通配）
        skip-content-types: []
```

#### 核心机制
- **出口主动告警**：在请求出口处统计总耗时，超过阈值（强类型 Duration）输出包含 TraceId、URI、Method、耗时与 ClientIp 的 `[SLOW_REQUEST]` 格式化 WARN 日志；
- **智能长连接与导出流放行**：自动放行 WebSocket、SSE、异步挂起请求；开启 `skip-download-responses`（默认 `true`）时，精确识别 `Content-Disposition: attachment`（按分号前指令主类型匹配，防文件名含 `attachment` 误跳过）及 `application/octet-stream`、Excel（`.xlsx`/`.xls`）、Word（`.docx`/`.doc`）、CSV、PDF、ZIP/TAR/GZIP/7Z 等导出 MIME（自动剥离 `;charset=...` 后缀），并支持 `skip-content-types` 扩展；
- **失败回落 JSON 防遮蔽**：若响应已明确输出 `application/json` 等非导出媒体类型（例如导出参数校验失败），即使客户端请求携带 `Accept: application/octet-stream` 仍照常统计并输出 `[SLOW_REQUEST]` 告警；
- **白名单免打扰**：配置 `exclude-urls`（如定时报表跑批端点）实施全局告警豁免。

#### 1:1 实测业务代码范式
```java
// 1. 模拟慢报表查询（耗时超出阈值触发 [SLOW_REQUEST] 告警）
@GetMapping("/slow-query")
public Result<Map<String, Object>> slowQueryDemo(@RequestParam(defaultValue = "60") long delayMs) throws InterruptedException {
    Thread.sleep(delayMs);
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("reportName", "2026年度财务汇总对账单");
    data.put("records", 100000);
    data.put("costMs", delayMs);
    data.put("status", "SUCCESS");
    return Result.success(data);
}

// 2. 慢请求白名单排除（即使耗时超限也不输出告警日志）
@GetMapping("/slow-excluded")
public Result<String> slowExcludedDemo(@RequestParam(defaultValue = "60") long delayMs) throws InterruptedException {
    Thread.sleep(delayMs);
    return Result.success("excluded-ok");
}

// 3. 大数据量 Excel 导出下载（超阈值自动放行；校验失败回落 JSON 时照常触发慢请求告警）
@GetMapping("/slow-export-excel")
public void slowExportExcelDemo(@RequestParam(defaultValue = "60") long delayMs,
                                @RequestParam(defaultValue = "false") boolean invalid,
                                HttpServletResponse response) throws InterruptedException, IOException {
    Thread.sleep(delayMs);
    if (invalid) {
        throw new BusinessException(CommonResultCode.BAD_REQUEST.getCode(), "导出筛选日期范围无效");
    }
    ServletUtil.setDownloadHeader(
            response,
            "financial-summary-2026.xlsx",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
    );
    byte[] mockXlsxBytes = "PK\u0003\u0004mock-xlsx-stream".getBytes(StandardCharsets.UTF_8);
    response.setContentLength(mockXlsxBytes.length);
    try (OutputStream out = response.getOutputStream()) {
        out.write(mockXlsxBytes);
        out.flush();
    }
}
```

#### 后台告警日志范式
```text
2026-11-07 23:43:48.758 WARN  [main] [8eb3869ffe6423ed77edfd47e3a65d88] i.g.a.boot.web.filter.SlowRequestFilter : [SLOW_REQUEST] 检测到慢 HTTP 请求: method=[GET], uri=[/sample/web/observability/slow-query], cost=[68ms], threshold=[50ms], clientIp=[127.0.0.1], traceId=[8eb3869ffe6423ed77edfd47e3a65d88]
```

---

## 5. 接口防刷限流、防重幂等与图形验证码治理套件

### 5.1 三级自适应令牌桶限流防刷引擎 (`@RateLimiter`)

#### 场景痛点
恶意爬虫高频扫库、短信网关遭遇黑产盗刷短信、突发秒杀流量压垮数据库；单体小项目引入 Redis 往往带来额外运维成本，而分布式集群仅用单机内存又无法统管全局配额；多租户 SaaS 架构下若无法按租户实现流量隔离，某一租户的突发流量将直接挤占全站资源引发系统雪崩。

#### 专属 YAML 配置片段
```yaml
ateng:
  boot:
    web:
      ratelimit:
        # 是否启用三级自适应令牌桶限流引擎（默认 true）
        enabled: true
        # 限流键全局缓存前缀（默认 rate_limit:）
        key-prefix: "rate_limit:"
        # 分布式存储故障时是否降级回退单机 InMemoryRateLimiterStore（默认 false：严格抛出异常阻断，杜绝静默失守）
        fail-open: false
        # 是否在 HTTP 响应中自动注入标准限流配额标头 X-RateLimit-Limit 与 X-RateLimit-Remaining（默认 true）
        include-headers: true
        # Redisson 限流键固定空闲过期时间（默认 null = 自适应 max(window*2, minIdleTtl)；<=0s 禁用续期）
        idle-ttl:
        # 自适应空闲 TTL 保底阈值（仅在 idle-ttl 为空时生效，默认 60s）
        min-idle-ttl: 60s
        in-memory:
          # 单机内存限流存储最大令牌桶容量（防 OOM 软上限，默认 100000）
          max-capacity: 100000
          # 内存过期令牌桶后台定时清理周期（强类型 Duration，默认 60s）
          clean-interval: 60s
```

#### Tier 1 $\rightarrow$ Tier 2 $\rightarrow$ Tier 3 三级自适应架构
- **Tier 1 (Redisson 分布式令牌桶)**：检测到类路径存在 `RedissonClient` 时自动装配 `RedissonRateLimiterStore`，依托 Redis 原生 `RRateLimiter` 实施微秒级集群全局分布式精准限流；每次 `tryAcquire` 后按 `max(window * 2, min-idle-ttl)`（默认保底 `60s`，可通过 `idle-ttl` 覆盖或设为 `0s` 关闭）异步调用 `expireAsync` 刷新空闲 TTL，防止 `LimitType.IP` / `USER` 高基数键永不过期泄漏，且对异步续期失败做非致命隔离；
- **Tier 2 (Redis Lua 脚本原子限流)**：仅检测到 `StringRedisTemplate` 时自动装配 `RedisRateLimiterStore`，基于原子 Lua 脚本与 Sliding Window 算法实现分布式限流；
- **Tier 3 (纯原生单机内存令牌桶保底与虚拟线程防 Pinning)**：无任何中间件连接时，平滑降级为 `InMemoryRateLimiterStore`；全面使用 JUC `ReentrantLock` 替代 `synchronized`，彻底规避 JDK 21+ 虚拟线程在同步块内产生的 Carrier Thread Pinning（宿主平台线程挂起），零外部网络依赖与内存泄漏风险；
- **故障边界策略 (`fail-open`)**：默认 `fail-open: false`（Fail-Closed 安全优先，Redis/Redisson 故障时直接抛出异常阻断）；当显式配置 `fail-open: true` 时，主存储故障自动降级切换至单机 `InMemoryRateLimiterStore` 维持本机窗口配额防御并输出 WARN 告警；
- **对称只读探针与运维重置 (`getAvailablePermits` & `reset`)**：`RateLimiterStore` SPI 完备提供原子获取许可（`tryAcquire`）、只读查询当前窗口剩余可用许可（`getAvailablePermits`，绝不扣减配额或重置 TTL）与状态清理重置（`reset`）；当 `include-headers: true` 时，切面同步在响应头回写 `X-RateLimit-Limit` 与 `X-RateLimit-Remaining`；
- **SPI 扩展接管**：支持通过实现 `RateLimiterStore` 并在 Spring 容器注册自定义 Bean，全权接管限流底层存储（如自建 Guava RateLimiter 或 Sentinel 集成）。

#### 多维限流防御模型
- `LimitType.DEFAULT`：方法全局维度统一限流；
- `LimitType.IP`：基于客户端真实 IP（经由 `IpUtil` 穿透多级反向代理）实施联合防刷（如短信验证码防刷）；
- `LimitType.USER`：提取 `UserContextHolder.get()` 实施登录用户配额限流；
- `LimitType.TENANT`：自动提取 `TenantContextHolder.getTenantId()` 实施 SaaS 多租户原生流量隔离，超限返回 `429 Too Many Requests` 并注入 `Retry-After` 响应标头；
- `LimitType.HEADER`：按 `@RateLimiter(limitType = LimitType.HEADER, headerName = "X-Partner-Key")` 提取并归一化请求头实施客户端/合作伙伴隔离；空白 `headerName` 快速失败抛 `500`，特殊字符（空白、冒号、控制符）自动清洗为 `_`，超过 64 字符值自动折叠为 `sha256:<hex>` 防大 Key 膨胀；缺失该请求头时自动回退按 `anonymous_ip:{clientIp}`（无 IP 时为 `anonymous_header`）隔离，避免全量未登录/无头请求挤爆同一桶；
- **SpEL 请求头上下文增强**：所有 `@RateLimiter(key = ...)` SpEL 表达式内置 `#header('X-Header-Name')` 函数与大小写不敏感只读 `#headers['x-header-name']` 映射（仅当目标方法形参未命名 `headers` 时注入 `#headers` 防止覆写业务参数）。
- **SpEL 复合维度**：支持通过 `key = "#tenantId"` 与 `limitType = LimitType.IP` 组合出“IP + 业务租户”双重联合限流键，或 `key = "(#header('X-Channel') ?: 'web') + ':' + #orderNo"`。

#### 1:1 实测业务代码范式
```java
// 1. 全局默认接口限流（10秒内最多允许2次请求）
@GetMapping("/ratelimit/default")
@RateLimiter(count = 2, time = 10, message = "默认接口限流拦截")
public Result<String> testDefaultRateLimit() {
    return Result.success("全局接口访问成功");
}

// 2. 短信验证码客户端 IP 防刷限流（10秒内同一客户端 IP 最多允许2次发送）
@GetMapping("/ratelimit/ip")
@RateLimiter(limitType = LimitType.IP, count = 2, time = 10, message = "短信验证码请求过于频繁，请稍后再试")
public Result<String> testIpRateLimit(HttpServletRequest request) {
    String clientIp = IpUtil.getClientIp(request);
    return Result.success("验证码已发送至客户端 IP: " + clientIp);
}

// 3. 用户维度限流（10秒内同一已登录用户最多允许2次调用）
@GetMapping("/ratelimit/user")
@RateLimiter(limitType = LimitType.USER, count = 2, time = 10, message = "用户操作过于频繁，请稍后再试")
public Result<String> testUserRateLimit() {
    String userName = UserContextHolder.get();
    return Result.success("用户资料操作成功: " + (userName != null ? userName : "anonymous"));
}

// 4. SpEL 与客户端 IP 复合限流（10秒内同一 IP 与同一租户最多允许2次调用）
@GetMapping("/ratelimit/composite")
@RateLimiter(limitType = LimitType.IP, key = "#tenantId", count = 2, time = 10, message = "复合租户限流拦截")
public Result<String> testCompositeRateLimit(@RequestParam String tenantId) {
    return Result.success("租户配额请求成功: " + tenantId);
}

// 5. SaaS 多租户原生流量隔离限流（每个租户 60 秒内最多允许 2 次调用，租户间完全隔离）
@GetMapping("/ratelimit/tenant")
@RateLimiter(limitType = LimitType.TENANT, count = 2, time = 60, timeUnit = TimeUnit.SECONDS, message = "当前租户请求过于频繁，请稍后再试")
public Result<String> testTenantRateLimit() {
    String tenantId = TenantContextHolder.getTenantId();
    return Result.success("tenant=" + (tenantId != null ? tenantId : "default"));
}

// 6. 指定请求头维度限流（按 X-Partner-Key 隔离，未携带请求头时按客户端 IP 兜底隔离）
@GetMapping("/ratelimit/header")
@RateLimiter(limitType = LimitType.HEADER, headerName = "X-Partner-Key", count = 2, time = 60, timeUnit = TimeUnit.SECONDS)
public Result<String> testHeaderRateLimit(@RequestHeader(value = "X-Partner-Key", required = false) String partnerKey) {
    return Result.success("HEADER_RATE_OK:" + (partnerKey != null ? partnerKey : "ANONYMOUS"));
}

// 7. SpEL #header(...) 请求头函数组合限流
@GetMapping("/ratelimit/header-spel")
@RateLimiter(key = "(#header('X-Channel') ?: 'web') + ':' + #orderNo", count = 1, time = 60, timeUnit = TimeUnit.SECONDS)
public Result<String> testHeaderSpelRateLimit(@RequestParam String orderNo) {
    return Result.success("HEADER_SPEL_OK:" + orderNo);
}

// 8. 对称只读剩余许可探针（查询剩余可用许可数，绝不扣减配额）
@GetMapping("/ratelimit/permits")
public Result<Long> getAvailablePermits(@NotBlank(message = "限流业务键不能为空") @RequestParam String key,
                                        @Positive(message = "限流配额必须大于 0") @RequestParam(defaultValue = "2") long count,
                                        @Positive(message = "限流时间窗口必须大于 0") @RequestParam(defaultValue = "10") long time,
                                        @RequestParam(defaultValue = "SECONDS") TimeUnit unit) {
    return Result.success(rateLimiterStore.getAvailablePermits(key, count, time, unit));
}

// 9. 对称运维重置端点（调用 RateLimiterStore.reset 清零指定限流键）
@PostMapping("/ratelimit/reset")
public Result<Void> resetRateLimit(@RequestParam String key) {
    rateLimiterStore.reset(key);
    return Result.success();
}
```

#### 真实 HTTP 响应报文验证

##### (1) 正常放行响应 (`GET /sample/web/traffic/ratelimit/default`)
```http
HTTP/1.1 200 OK
X-RateLimit-Limit: 2
X-RateLimit-Remaining: 1
Content-Type: application/json

{
  "code": 200,
  "msg": "操作成功",
  "data": "全局接口访问成功",
  "success": true,
  "traceId": "9b1c2d3e4f5a6b7c"
}
```

##### (2) 超限熔断拦截响应 (HTTP 200 + Code 429 + 标头注入)
```http
HTTP/1.1 200 OK
Retry-After: 60
X-RateLimit-Limit: 2
X-RateLimit-Remaining: 0
Content-Type: application/json

{
  "code": 429,
  "msg": "当前租户请求过于频繁，请稍后再试",
  "data": null,
  "success": false,
  "traceId": "aba6866f993f3bb5"
}
```

---

### 5.2 三级自适应防重幂等治理引擎 (`@Idempotent`)

#### 场景痛点
用户弱网环境下反复双击提交、网络抖动引发网关自动重发重试，或者前端未做防抖，导致电商系统重复创建订单、重复扣款或生成多笔重复流水；当业务校验发生异常（如库存不足、密码错误）被捕获时，若幂等锁未主动释放，用户将被强制等待数秒锁超时方可再次提交，严重损害交互体验。

#### 专属 YAML 配置片段
```yaml
ateng:
  boot:
    web:
      idempotent:
        # 是否启用三级自适应防重幂等引擎（默认 true）
        enabled: true
        # 幂等锁全局缓存键前缀（默认 idempotent:）
        key-prefix: "idempotent:"
        # 分布式存储故障时是否降级回退单机 InMemoryIdempotentKeyStore（默认 false：严格抛出异常阻断）
        fail-open: false
        in-memory:
          # 单机内存幂等存储最大键容量（防 OOM 软上限，默认 100000）
          max-capacity: 100000
          # 内存过期防重键定时清理周期（强类型 Duration，默认 60s）
          clean-interval: 60s
```

#### Tier 1 $\rightarrow$ Tier 2 $\rightarrow$ Tier 3 自适应抢占架构
- **Tier 1 (Redisson 分布式原子锁)**：类路径存在 `RedissonClient` 时装配 `RedissonIdempotentKeyStore`，通过分布式锁实现精准并发互斥与自动看门狗续期；
- **Tier 2 (Redis SETNX 原子抢占)**：仅存在 `StringRedisTemplate` 时装配 `RedisIdempotentKeyStore`，通过 `setIfAbsent` 带过期时间实现毫秒级轻量分布式防重；
- **Tier 3 (纯原生单机内存防抖与虚拟线程防 Pinning)**：零中间件环境下平滑装配 `InMemoryIdempotentKeyStore`；全面使用 JUC `ReentrantLock` 替代 `synchronized`，彻底规避 JDK 21+ 虚拟线程在同步块内产生的 Carrier Thread Pinning（宿主平台线程挂起），带容量阈值的清理引擎保障单机安全运行；
- **故障边界策略 (`fail-open`)**：默认 `fail-open: false`（安全优先，主存储故障直接抛出异常）；当显式配置 `fail-open: true` 时，主存储故障自动降级切换至单机 `InMemoryIdempotentKeyStore` 完成原子抢占与异常解锁并输出 WARN 告警；
- **对称状态探针 (`IdempotentKeyStore.isLocked`)**：SPI 完备提供原子锁定（`tryLock`）、主动解锁（`unlock`）与状态探针（`isLocked`），支持运维探针与业务前置状态感知；
- **SPI 扩展接管**：提供 `IdempotentKeyStore` SPI，支持自定义第三方存储（如分布式缓存或数据库唯一流水表）。

#### 核心防重机制与参数配置
- **精准 SpEL 业务键锁定**：通过 `key = "#dto.orderNo"` 动态从入参中提取全局唯一业务流水号，配合 `prefix = "order:pay:"` 实现细粒度防重；
- **无参请求特征指纹自动哈希**：未指定 `key` 时，系统自动提取调用方类名、方法名、用户标识及入参哈希值组装为请求指纹，实现通用的防连击防抖；
- **业务异常锁确定性释放 (`delKeyOnException = true`)**：业务方法抛出异常时，切面在 `finally` 块中立即主动释放当前线程持有的幂等键，无需等待 `timeout` 超时即可允许用户修正参数后立即重试。

#### 1:1 实测业务代码范式
```java
// 1. 电商订单支付 SpEL 业务键精准防重（以订单号为业务锁，锁定2秒）
@PostMapping("/idempotent/order")
@Idempotent(key = "#dto.orderNo", prefix = "order:pay:", timeout = 2, message = "订单处理中，请勿重复提交")
public Result<String> createOrder(@Valid @RequestBody TrafficOrderDTO dto) {
    return Result.success(dto.getOrderNo());
}

// 2. 营销领券按钮特征指纹自动哈希防抖（基于入参特征自动生成防抖指纹）
@PostMapping("/idempotent/button")
@Idempotent(timeout = 2, message = "操作过于频繁，请稍后再试")
public Result<String> submitButton(@RequestParam String formToken) {
    return Result.success("表单提交成功: " + formToken);
}

// 3. 优惠券领取精准业务防重
@PostMapping("/idempotent/coupon")
@Idempotent(key = "#couponCode", prefix = "coupon:claim:", timeout = 2, message = "领券操作过于频繁，请稍后再试")
public Result<String> claimCoupon(@RequestParam String couponCode) {
    return Result.success("优惠券领取成功: " + couponCode);
}

// 4. 业务异常时锁自动释放（delKeyOnException = true，业务可恢复异常时立即允许重试）
@PostMapping("/idempotent/fail-retry")
@Idempotent(key = "#bizId", prefix = "biz:retry:", timeout = 5, delKeyOnException = true)
public Result<String> failAndRetry(@RequestParam String bizId, @RequestParam boolean fail) {
    if (fail) {
        throw new BusinessException(CommonResultCode.BAD_REQUEST.getCode(), "可恢复业务校验失败");
    }
    return Result.success("success: " + bizId);
}

// 5. 幂等锁定状态主动探针（调用 IdempotentKeyStore.isLocked 探测当前键是否处于锁定中）
@GetMapping("/idempotent/is-locked")
public Result<Boolean> isLocked(@RequestParam String key) {
    return Result.success(idempotentKeyStore.isLocked(key));
}
```

#### 真实 HTTP 响应报文验证

##### (1) 首次提交成功放行 (`POST /sample/web/traffic/idempotent/order`)
```json
{
  "code": 200,
  "msg": "操作成功",
  "data": "ORD_TRAFFIC_1729000000000",
  "success": true,
  "traceId": "7ebf8152661ffdaf"
}
```

##### (2) 快速重复提交被切面拦截 (Code 40003)
```json
{
  "code": 40003,
  "msg": "订单处理中，请勿重复提交",
  "data": null,
  "success": false,
  "traceId": "9c8b7a6f5e4d3c2b"
}
```

---

### 5.3 纯 JDK 原生轻量图形验证码生成与受管校验 (`CaptchaTemplate`)

#### 场景痛点
登录、注册与敏感业务提交接口需要图形验证码拦截自动化脚本与撞库攻击，并需直接对接前端 `<AtengCaptcha type="image" />` 组件。传统第三方 Captcha 依赖不仅体积臃肿，且基于 AWT `Graphics2D` 的实现一旦部署到精简的 Alpine / Distroless 无头 Linux 容器镜像，极易因缺少 `fontconfig` 或系统字体库抛出运行时崩溃；同时若核验阶段未做到“原子读删”，同一 `captchaKey` 仍可能遭遇并发重放或多次试错爆破。

#### 专属 YAML 配置片段
```yaml
ateng:
  boot:
    web:
      captcha:
        # 是否启用图形验证码自动装配（默认 true）
        enabled: true
        # 验证码存储键前缀（默认 captcha:）
        key-prefix: "captcha:"
        # 渲染引擎类型（SVG 零字体依赖矢量路径 | PNG JDK BufferedImage 位图，默认 SVG）
        renderer: SVG
        # 验证码内容模式（CHAR 随机字符 | MATH 简单算术，默认 CHAR）
        type: CHAR
        # 随机字符集策略（ALPHANUMERIC_SAFE 默认剔除 0/O/o/1/I/l | NUMERIC | ALPHA | ALPHANUMERIC）
        char-type: ALPHANUMERIC_SAFE
        # 随机字符位数（默认 4）
        length: 4
        # 算术模式支持的运算符（默认 +-*）
        math-operators: "+-*"
        # 图像尺寸（默认 130x44）
        width: 130
        height: 44
        # 验证码有效时长（强类型 Duration，默认 2m）
        expire: 2m
        # 核验时是否忽略大小写（默认 true）
        ignore-case: true
        # 干扰线与噪点数量（默认 4 条线、30 个噪点）
        noise-line-count: 4
        noise-dot-count: 30
        # 分布式存储故障时是否降级单机内存存储（默认 false，严格抛出异常阻断防集群裂脑）
        fail-open: false
        in-memory:
          # 单机内存存储容量软上限（默认 100000）
          max-capacity: 100000
          # 内存过期惰性清理触发周期（强类型 Duration，默认 60s）
          clean-interval: 60s
```

#### 核心机制与边界防御
- **零字体依赖 SVG 矢量渲染优先 (`SvgCaptchaRenderer` / `PngCaptchaRenderer`)**：默认采用 `SvgCaptchaRenderer`（`data:image/svg+xml;base64,...`），基于内置字符矢量轮廓 `<path>` 表叠加随机旋转缩放、贝塞尔干扰曲线与噪点，**输出绝对不包含明文 `<text>` 标签**，既防爬虫正则直读答案又 100% 脱离 `java.awt` 与系统字体库；可通过 `renderer: PNG` 一键切换为 `BufferedImage` 位图渲染，或实现 `CaptchaRenderer` SPI 自主接管渲染。
- **严格一次一密防爆破 (`CaptchaStore.getAndDelete`)**：无论调用 `verify(key, code)` 或 `verifyOrThrow(key, code)`，以及用户输入正确或错误，核验均通过 `getAndDelete` 原子读取并立即销毁；输错一次即强制失效需刷新换图，彻底杜绝针对同一 `captchaKey` 的并发重放与多次猜测爆破；同时对称提供 `invalidate(captchaKey)` 主动清理契约。
- **三级自适应存储与故障边界**：按 `RedissonClient`（`RBucket#getAndDelete`）$\rightarrow$ `StringRedisTemplate`（原子 `GET+DEL` Lua 脚本）$\rightarrow$ `InMemoryCaptchaStore`（`ConcurrentHashMap` + `ReentrantLock` 防虚拟线程 Carrier Pinning + 软容量淘汰 + Core 受管线程池异步清理）自动探测装配；默认 `fail-open: false` 在分布式存储故障时抛出带原始 `cause` 链的 `BusinessException`，按需开启 `fail-open: true` 后可降级至单机内存。
- **纯门面安全边界**：Starter 内不默认暴露公共 HTTP 端点，由业务 Controller 自主注入 `CaptchaTemplate` 并按需叠加 `@RateLimiter` 或业务校验逻辑。

#### 1:1 实测业务代码范式
```java
@RestController
@RequestMapping("/sample/web/captcha")
public class WebCaptchaController {

    private final CaptchaTemplate captchaTemplate;

    public WebCaptchaController(CaptchaTemplate captchaTemplate) {
        this.captchaTemplate = captchaTemplate;
    }

    // 1. 生成图形验证码（默认按配置生成 CHAR；支持传入 type=CHAR|MATH 动态切换）
    @GetMapping("/image")
    public Result<CaptchaResult> generateImage(@RequestParam(value = "type", required = false) CaptchaType type) {
        CaptchaResult result = type == null ? captchaTemplate.generate() : captchaTemplate.generate(type);
        return Result.success(result);
    }

    // 2. 生成简单算术图形验证码
    @GetMapping("/math")
    public Result<CaptchaResult> generateMath() {
        return Result.success(captchaTemplate.generate(CaptchaType.MATH));
    }

    // 3. 登录强校验（verifyOrThrow 校验失败或过期直接抛 BusinessException(400) 并烧毁 Key）
    @PostMapping("/login")
    public Result<CaptchaLoginVO> login(@Valid @RequestBody CaptchaLoginDTO dto) {
        captchaTemplate.verifyOrThrow(dto.getCaptchaKey(), dto.getCaptchaCode());
        CaptchaLoginVO vo = CaptchaLoginVO.builder()
                .username(dto.getUsername())
                .accessToken("demo_tok_" + IdUtil.fastSimpleUUID())
                .loginTime(LocalDateTime.now())
                .build();
        return Result.success(vo);
    }

    // 4. 布尔核验与主动失效对称接口
    @PostMapping("/verify")
    public Result<Boolean> verify(@Valid @RequestBody CaptchaVerifyDTO dto) {
        return Result.success(captchaTemplate.verify(dto.getCaptchaKey(), dto.getCaptchaCode()));
    }

    @DeleteMapping("/{captchaKey}")
    public Result<Void> invalidate(@PathVariable("captchaKey") String captchaKey) {
        captchaTemplate.invalidate(captchaKey);
        return Result.success();
    }
}
```

#### 真实 HTTP 响应报文验证

##### (1) 生成图形验证码 (`GET /sample/web/captcha/image`)
```json
{
  "code": 200,
  "msg": "操作成功",
  "data": {
    "captchaKey": "f75add2850872d1575988f73542c8e05",
    "imageBase64": "data:image/svg+xml;base64,PHN2ZyB4bWxucz0iaHR0cDovL3d3dy53My5vcmcvMjAwMC9zdmci...",
    "expireSeconds": 120
  },
  "success": true,
  "traceId": "067f201b1f28d5509989f822c178f2b2"
}
```

##### (2) 输错后防重放被拦截 (`POST /sample/web/captcha/login`)
```json
{
  "code": 400,
  "msg": "图形验证码已失效，请刷新重试",
  "data": null,
  "success": false,
  "traceId": "067f201b1f28d5509989f822c178f2b2"
}
```

---

## 6. 传输安全防护网、双向加签与边界防火墙

### 6.1 双向 API 数据加签验签与防重放 (`@ApiSign` & `ApiSigner`)

#### 场景痛点
开放平台商户 API 与外部 Webhook 回调暴露在公网，面临恶意嗅探、参数篡改（如篡改支付金额、收款账户）以及黑产网络重放攻击（重复扣款、虚假结算）；传统接口签名往往缺少严格待签串拼装规范，极易因 JSON 字段乱序或空格引起哈希漂移，且大多数框架仅支持入站验签而无法保障服务端出站数据的防篡改。

#### 专属 YAML 配置片段
```yaml
ateng:
  boot:
    web:
      sign:
        # 是否启用 API 双向数据加签验签引擎（默认 false）
        enabled: true
        # 默认签名算法（HMAC_SHA256 | RSA | SM2，默认 HMAC_SHA256；可被 @ApiSign(algorithm=...) 按接口覆盖）
        algorithm: HMAC_SHA256
        # 应用系统标识（默认 default；多商户/多应用隔离时按需配置）
        app-id: "YOUR_APP_ID"
        # 对称签名密钥（HMAC-SHA256 对称加验签时使用）
        secret-key: "YOUR_SECRET_KEY"
        # 通用非对称签名公钥/私钥（单算法或回退时使用）
        public-key: "YOUR_PUBLIC_KEY"
        private-key: "YOUR_PRIVATE_KEY"
        # 多算法共存场景下的 RSA 专属公私钥（优先读取，未配时回退读取 public-key/private-key）
        rsa-public-key: "YOUR_RSA_PUBLIC_KEY"
        rsa-private-key: "YOUR_RSA_PRIVATE_KEY"
        # 多算法共存场景下的国密 SM2 专属公私钥（优先读取，未配时回退读取 public-key/private-key）
        sm2-public-key: "YOUR_SM2_PUBLIC_KEY"
        sm2-private-key: "YOUR_SM2_PRIVATE_KEY"
        # 签名时效窗口（强类型 Duration，防重放时间窗口，默认 60s）
        expire: 60s
        # 请求体可重读最大缓存容量（强类型 DataSize，默认 2MB）
        max-body-size: 2MB
        # Nonce 防重放缓存 Key 前缀（默认 ateng:sign:nonce:）
        nonce-prefix: "ateng:sign:nonce:"
        # Nonce 分布式存储异常时是否降级至本地内存锁（默认 false 严格阻断，true 时记录告警后内存降级）
        fail-open: false
        # 是否允许入站请求缺少 appId 头时回退至默认 appId（默认 true；开放平台建议 false，缺失时拒绝 401）
        allow-default-fallback: true
        # 是否强制要求注入 IdempotentKeyStore 分布式防重放存储（默认 false 告警放行；true 时缺失抛 500 阻断）
        require-nonce-store: false
        # 自定义请求头映射规范（支持短名称别名 app-id-header / timestamp-header / nonce-header / signature-header）
        header-app-id: "X-App-Id"
        header-timestamp: "X-Timestamp"
        header-nonce: "X-Nonce"
        header-signature: "X-Signature"
```

#### 核心机制与不变量
- **金融级标准化待签串规范**：严格遵循 `Method\nURI\nTimestamp\nNonce\nSortedQueryString\nBodySha256` 六段拼装协议，消解排版空格与参数乱序引起的签名哈希漂移；
- **全算法矩阵与注解级动态多算法共存**：
  - `HMAC_SHA256`：基于共享对称密钥的高性能对称加验签；
  - `RSA`：基于 2048 位标准公私钥对的金融级非对称数字签名；
  - `SM2`：100% 依托原生标准库实现的纯原生国密 SM2/SM3 算法，零第三方外部依赖；
  - **注解级路由 (`@ApiSign#algorithm`)**：默认 `SignAlgorithm.DEFAULT` 跟随全局配置，也可在单个接口显式声明 `SignAlgorithm.RSA` 或 `SignAlgorithm.SM2` 实现同应用多算法混用共存；
- **开放平台多应用生命周期、主备平滑轮换与 Scope SPI (`SignKeyProvider#getPrincipal`)**：
  - 通过返回不可变 `SignAppPrincipal`（默认返回 `null` 保持向后兼容），在单个 `SignKeyProvider` SPI 内统一支持**启停/过期检查**（403）、**来源 IP/CIDR 白名单**（基于 `IpUtil` 403）、**主备双密钥入站平滑轮换**（先主后次验证，出站响应始终使用主密钥）、**Scope 权限通配校验**（`@ApiSign(scopes, scopeMode)` 支持 `ScopeMode.ALL/ANY` 与 `*`、`order:*` 冒号前缀通配，403）以及**验证后租户/用户上下文透传**（非空 `tenantId` 强制注入 `TenantContextHolder`，`userId` 仅在 `UserContextHolder.get()` 空白时补全，并在 `finally` 精准恢复；在 `Encrypt-then-Sign` 链路由 `ApiCryptoFilter` 通过 `FILTER_CONTEXT_BOUND_ATTRIBUTE` 协调单次透传不重复入栈）；
  - 入站按固定 6 阶顺序快速失败：`(1) resolveAppId`（禁止回退缺头 401） $\rightarrow$ `(2) Principal 状态/过期/IP 白名单`（403） $\rightarrow$ `(3) 必要请求头与时间戳窗口`（400） $\rightarrow$ `(4) Nonce 防重放`（40003，强制缺失存储 500） $\rightarrow$ `(5) 主备密钥验签`（无可用验签密钥 401，签名不匹配 400） $\rightarrow$ `(6) Scope 权限校验`（403）；仅出站加签接口（`verifyRequest=false`）豁免状态/IP/Scope 拦截与禁止默认回退校验；
- **Fail-Closed 响应回签与密钥路由 (`SignKeyProvider` SPI)**：通过 `getPrincipal(appId)` 或 `getVerifyKey(appId, algorithm)` / `getSignKey(appId, algorithm)` 按算法动态选取主密钥（优先匹配 `rsa-*` 或 `sm2-*` 专属密钥）；出站响应加签严格遵守 Fail-Closed 不变量，私钥缺失或加签异常直接抛出 `BusinessException(500)` 阻断，严禁静默跳过响应回签；
- **原子 Nonce 防重放**：基于自适应幂等存储引擎（Tier 1 Redisson $\rightarrow$ Tier 2 Redis $\rightarrow$ Tier 3 In-Memory）与可配置前缀 `nonce-prefix`，在 `expire` 时效窗口内严密防范重放攻击（返回 `40003`）；支持通过 `fail-open` 控制存储异常时的严格阻断或本地内存降级，或开启 `require-nonce-store: true` 强制禁用无存储跳过；
- **开放平台多应用 1:1 实测参考**：详见样例工程 `SampleOpenPlatformSignKeyProvider` 与 `WebOpenPlatformSignController`（`/sample/web/open-platform/orders`、`ScopeMode.ALL/ANY`、`WebOpenPlatformSignControllerTest`）；
- **实时签名请求头预生成辅助端点 (`POST /sample/web/security/sign/prepare-headers`)**：支持按 `algorithm`（`HMAC_SHA256` / `RSA` / `SM2`）动态拼装并计算签名请求头，一键输出开箱可用的 cURL 命令。

#### 1:1 实测业务代码范式
```java
// 1. 开放平台商户提单双向加验签：跟随全局默认算法（HMAC-SHA256），验签入站并回签响应头
@PostMapping({"/sign/orders", "/sign/order"})
@ApiSign(verifyRequest = true, signResponse = true, expireSeconds = 10)
public Result<Map<String, Object>> createOrder(@Valid @RequestBody OrderSignDTO dto) {
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("orderNo", dto.getOrderNo());
    data.put("amount", dto.getAmount());
    data.put("status", "CONFIRMED");
    data.put("message", "商户订单验签通过并建单成功");
    return Result.success(data);
}

// 2. 国密 SM2/SM3 非对称双向加验签（注解显式路由，单应用可与 HMAC/RSA 共存）
@PostMapping("/sign/sm2")
@ApiSign(verifyRequest = true, signResponse = true, expireSeconds = 10, algorithm = SignAlgorithm.SM2)
public Result<Map<String, Object>> createOrderSm2(@Valid @RequestBody OrderSignDTO dto) {
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("orderNo", dto.getOrderNo());
    data.put("amount", dto.getAmount());
    data.put("algorithm", "SM2");
    data.put("status", "CONFIRMED");
    data.put("message", "国密SM2/SM3双向加验签成功");
    return Result.success(data);
}

// 3. RSA 非对称双向加验签（注解显式路由，优先使用 rsa-public-key / rsa-private-key）
@PostMapping("/sign/rsa")
@ApiSign(verifyRequest = true, signResponse = true, expireSeconds = 10, algorithm = SignAlgorithm.RSA)
public Result<Map<String, Object>> createOrderRsa(@Valid @RequestBody OrderSignDTO dto) {
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("orderNo", dto.getOrderNo());
    data.put("amount", dto.getAmount());
    data.put("algorithm", "RSA");
    data.put("status", "CONFIRMED");
    data.put("message", "RSA双向加验签成功");
    return Result.success(data);
}

// 4. GET Query 查询参数防篡改加签验签
@GetMapping("/sign/query")
@ApiSign(verifyRequest = true, signResponse = true, expireSeconds = 10)
public Result<Map<String, Object>> queryData(@RequestParam("code") String code) {
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("merchantCode", code);
    data.put("verified", true);
    data.put("qualificationStatus", "NORMAL");
    return Result.success(data);
}

// 5. 单向验签：仅校验入站数据签名（第三方 Webhook 支付结果异步通知场景）
@PostMapping("/sign/inbound")
@ApiSign(verifyRequest = true, signResponse = false, expireSeconds = 10)
public Result<Map<String, Object>> inboundOnly(@Valid @RequestBody OrderSignDTO dto) {
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("orderNo", dto.getOrderNo());
    data.put("inboundStatus", "RECEIVED");
    data.put("message", "第三方支付通知验签成功");
    return Result.success(data);
}

// 7. 开放平台多应用管理：ScopeMode.ALL / ANY + 租户/用户上下文透传（摘自 WebOpenPlatformSignController）
@ApiSign(scopes = {"order:read", "order:export"}, scopeMode = ScopeMode.ALL)
@GetMapping("/orders")
public Result<OpenPlatformOrderVO> listOpenOrders(HttpServletRequest request) {
    SignAppPrincipal principal = (SignAppPrincipal) request.getAttribute(ApiSignAspect.VERIFIED_PRINCIPAL_ATTRIBUTE);
    return Result.success(new OpenPlatformOrderVO(
            principal != null ? principal.getAppId() : null,
            TenantContextHolder.getTenantId(),
            UserContextHolder.get(),
            principal != null ? principal.getScopes() : Collections.emptySet(),
            "ALL_SCOPES_GRANTED"));
}
@GetMapping("/sign/outbound")
@ApiSign(verifyRequest = false, signResponse = true, expireSeconds = 10)
public Result<Map<String, Object>> outboundOnly() {
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("reportTitle", "2026年第四季度结算报表");
    data.put("settlementAmount", 88888.88);
    data.put("currency", "CNY");
    data.put("securityLevel", "HIGH");
    return Result.success(data);
}

// 7. 实时签名请求头预生成辅助端点（支持按 HMAC_SHA256 / RSA / SM2 动态生成签名头与 cURL 命令）
@PostMapping("/sign/prepare-headers")
public Result<Map<String, Object>> prepareHeaders(@RequestBody(required = false) PrepareSignHeadersDTO dto) {
    // 动态计算标准化待签串，按指定或默认算法调用 ApiSigner 生成签名头与一键体验命令
    return Result.success(result);
}
```

#### 真实 HTTP 响应报文验证

##### (1) 商户提单验签放行并回写签名头 (`POST /sample/web/security/sign/orders`)
```http
HTTP/1.1 200 OK
Content-Type: application/json;charset=UTF-8
X-Timestamp: 1729000000000
X-Nonce: e8d4f0a1c3b2e9d8f7a6b5c4d3e2f1a0
X-Signature: MEQCIA2kQ9v3X8pW1mZ4nR6yT0uB8cD2eF4gH6iJ8kL0mNAiB3vX9yZ1qR5sT7uV9wX1yZ3aB5cD7eF9gH1iJ3kL==
X-Trace-Id: 5d1f8a7e3b9c2a10

{
  "code": 200,
  "msg": "操作成功",
  "data": {
    "orderNo": "ORD_SIGN_001",
    "amount": 99.99,
    "status": "CONFIRMED",
    "message": "商户订单验签通过并建单成功"
  },
  "success": true,
  "traceId": "5d1f8a7e3b9c2a10"
}
```

##### (2) 签名超时或遭篡改拦截 (Code 400)
```json
{
  "code": 400,
  "msg": "请求签名已过期",
  "data": null,
  "success": false,
  "traceId": "9b8a7c6d5e4f3a2b"
}
```

---

### 6.2 XSS 跨站脚本双轨无害化清洗与字段级富文本豁免 (`XssFilter` & `@XssIgnore`)

#### 场景痛点
用户在输入框中提交恶意 `<script>alert('xss')</script>` 或 `<img>` 畸变标签，若未做防护极易在展示时盗取用户 Token、Cookie 凭证甚至篡改页面 DOM；若全量一刀切过滤，会导致 CMS 文章、运营公告等合法富文本编辑器内容中的 HTML 格式被全部破坏；且传统的清洗往往遗漏了 URL Query 与 Form 表单入参。

#### 专属 YAML 配置片段
```yaml
ateng:
  boot:
    web:
      xss:
        # 是否启用全局 XSS 跨站脚本安全清洗（默认 false）
        enabled: true
        # 清洗模式（ESCAPE 实体转义 | STRIP 标签剔除，默认 ESCAPE）
        mode: ESCAPE
        # 是否对 HTTP 请求头实施 XSS 安全清洗（默认 false，按需开启）
        clean-headers: false
        # 豁免 XSS 清洗的请求头白名单（大小写无关）
        exclude-headers:
          - "Authorization"
          - "Cookie"
          - "X-Signature"
          - "Content-Type"
          - "Accept"
          - "X-Encrypt-Key"
          - "X-Encrypt-Iv"
          - "X-Key-Id"
          - "X-Encrypt-Alg"
        # 排除白名单路径列表（Ant 匹配规则，整条路径整体跳过 XSS 清洗）
        exclude-urls:
          - "/sample/web/security/xss/excluded/**"
```

#### 双轨清洗模式与字段级精准豁免
- **`XssMode.ESCAPE`（默认推荐）**：将 `<`、`>`、`"`、`'` 等特殊字符转换为 `&lt;`、`&gt;`、`&quot;`、`&#39;`，既消除执行风险又保留原始文本可视内容；
- **`XssMode.STRIP`**：彻底剔除 HTML 标签与 `<script>` 代码块，保留纯净文本内容；且原生清洗引擎自动识别并剥离 `javascript:` 与 `vbscript:` 等恶意伪协议前缀；
- **全链路三维防线覆盖**：
  - `XssHttpServletRequestWrapper`：负责对 GET Query 参数、POST Form 表单入参及非排除请求头（`clean-headers: true`）做无害化清洗；当同时启用 `ateng.boot.web.sign.enabled=true` 时，自动装配层会将生效的 4 个签名请求头（含自定义别名 `app-id-header` 等）动态合并至 `XssFilter` 排除列表而不修改 `XssProperties` 原集合；
  - `XssStringDeserializer`：注入 Jackson 反序列化管道，深度递归清洗 JSON 请求体中所有字符串属性；
- **声明式富文本豁免 (`@XssIgnore`)**：
  - **字段级豁免**：在 DTO 的特定字段上标注 `@XssIgnore`（如 `private String content;`），仅该富文本属性保留原样 HTML，同对象其他字段（如 `title`、`author`）依然强制安全清洗；
  - **类级豁免**：在 DTO 类头部标注 `@XssIgnore`，整个实体内所有字符串属性均跳过清洗（如内部全站公告发布）。

#### 1:1 实测业务代码范式
```java
// 1. 混合 DTO 资讯发布：普通字段自动清洗，@XssIgnore 标注的 content 字段安全豁免放行
@PostMapping("/xss/article")
public Result<ArticlePublishDTO> publishArticle(@Valid @RequestBody ArticlePublishDTO dto) {
    return Result.success(dto);
}

// 2. 类级别 @XssIgnore 豁免：全站公告实体内所有字符串属性均跳过清洗
@PostMapping("/xss/announcement")
public Result<AnnouncementPublishDTO> publishAnnouncement(@Valid @RequestBody AnnouncementPublishDTO dto) {
    return Result.success(dto);
}

// 3. Query 参数 XSS 清洗（基于 XssHttpServletRequestWrapper 自动转义）
@GetMapping("/xss/query")
public Result<String> searchByQuery(@RequestParam String keyword) {
    return Result.success(keyword);
}

// 4. Form 表单参数 XSS 清洗
@PostMapping("/xss/form")
public Result<Map<String, String>> submitForm(@RequestParam String title, @RequestParam String summary) {
    Map<String, String> map = new LinkedHashMap<>();
    map.put("title", title);
    map.put("summary", summary);
    return Result.success(map);
}

// 5. 白名单 URL 排除：整条路径跳过 XSS 清洗
@PostMapping("/xss/excluded/article")
public Result<ArticlePublishDTO> publishExcludedArticle(@Valid @RequestBody ArticlePublishDTO dto) {
    return Result.success(dto);
}

// 6. 请求头 XSS 清洗验证（拦截自定义请求头并实施安全转义，Authorization 白名单豁免）
@GetMapping("/xss/header")
public Result<Map<String, String>> readHeaders(HttpServletRequest request) {
    Map<String, String> map = new LinkedHashMap<>();
    map.put("X-Custom-Title", request.getHeader("X-Custom-Title"));
    map.put("Authorization", request.getHeader("Authorization"));
    return Result.success(map);
}
```

---

### 6.3 IP 访问控制双重防火墙与 CIDR 子网判定 (`@IpAccessControl` & `IpAccessControlFilter`)

#### 场景痛点
管理后台、内部监控与敏感特许通道暴露在公网，极易遭遇越权探测与黑产爆破；传统硬编码 IP 拦截缺乏 IPv6 与 CIDR 子网掩码支持，无法满足企业混合云专线（如 `172.16.0.0/12`）或 IPv6 集群（如 `2001:db8::/32`）的批量访问控制需求；同时不同场景下需要灵活在“统一业务拦截”与“物理 403 切断”间切换。

#### 专属 YAML 配置片段
```yaml
ateng:
  boot:
    web:
      # 全局授信反向代理 IP / CIDR 网段列表（默认包含 127.0.0.1 与 ::1，启动期与下方列表合并同步至 IpUtil）
      trusted-proxies:
        - "127.0.0.1"
        - "::1"
        - "192.168.1.0/24"
      ip-access-control:
        # 是否启用 IP 访问控制防火墙引擎（默认 true）
        enabled: true
        # 默认模式（WHITE_LIST 白名单 | BLACK_LIST 黑名单，默认 WHITE_LIST）
        mode: WHITE_LIST
        # IP 访问控制专属可信反向代理列表（默认 []；启动期与全局 trusted-proxies 去重合并）
        trusted-proxies:
          - "10.0.0.0/8"
          - "192.168.0.0/16"
        # 全局默认规则列表（支持单 IP、CIDR 子网掩码与 IPv6）
        rules:
          - "127.0.0.1"
          - "192.168.1.0/24"
        # 全局拦截是否强制切断为物理 HTTP 403 状态码（默认 false，遵循统一 HTTP 200 + Result 403）
        http-status-403: false
        filter:
          # 是否启用 URL 路径级 IP 防火墙过滤器（默认 false）
          enabled: true
          mode: WHITE_LIST
          rules:
            - "192.168.1.0/24"
          url-patterns:
            - "/sample/web/security/ip/filter-admin/**"
          exclude-urls:
            - "/sample/web/security/ip/filter-admin/public-ping"
```

#### 双重防火墙与核心机制
- **第一道防线：URL 路径级过滤器 (`IpAccessControlFilter`)**：在 Servlet 容器最外层实施路径阻断，不经过 Spring MVC HandlerMapping 调度，高效拦截恶意流量，保护管理员控制台；
- **第二道防线：方法级声明式切面 (`@IpAccessControl`)**：精准贴附于 Controller 方法，为特定高危操作配置专属独立黑白名单与自定义拦截文案；
- **可信反向代理多跳清洗防伪造**：全局支持配置 `ateng.boot.web.trusted-proxies`（默认 `127.0.0.1`、`::1`），模块支持配置 `ip-access-control.trusted-proxies`（默认 `[]`）；容器启动后自动去重合并并同步至 `IpUtil` 默认防伪造基线，对直连非授信源直接取 `remoteAddr` 免疫 XFF 伪造，对授信代理链执行逆向倒序清洗；
- **纯原生 CIDR 位运算无 DNS 依赖**：依托 `IpUtil.isInRange()` 支持 IPv4 CIDR、IPv6 CIDR 与本地环回（`::1`），杜绝因 DNS 解析引发的性能卡顿与超时；
- **双模响应治理**：
  - **默认业务优雅拦截**：遵循 ADR-0004 统一返回 HTTP 200 + `Result.fail(403)`，并注入 `X-Denied-Reason: IP_BLOCKED` 响应标头供前端与网关快速识别；
  - **物理 403 切断**：配置 `httpStatus403 = true` 时，直接响应物理 HTTP 403 Forbidden 状态码。

#### 1:1 实测业务代码范式
```java
// 1. 方法级白名单控制：仅允许 127.0.0.1 及 192.168.1.0/24 访问
@GetMapping("/ip/whitelist")
@IpAccessControl(mode = IpAccessMode.WHITE_LIST, rules = {"127.0.0.1", "192.168.1.0/24"})
public Result<String> whitelistEndpoint() {
    return Result.success("白名单放行成功");
}

// 2. 方法级黑名单控制：拒绝 10.0.0.0/8 与 203.0.113.100 访问
@GetMapping("/ip/blacklist")
@IpAccessControl(mode = IpAccessMode.BLACK_LIST, rules = {"10.0.0.0/8", "203.0.113.100"})
public Result<String> blacklistEndpoint() {
    return Result.success("黑名单未命中，放行成功");
}

// 3. CIDR 子网掩码与 IPv6 网段白名单
@GetMapping("/ip/cidr-ipv6")
@IpAccessControl(mode = IpAccessMode.WHITE_LIST, rules = {"172.16.0.0/12", "2001:db8::/32", "::1"})
public Result<Map<String, String>> cidrIpv6Endpoint() {
    return Result.success(Map.of("network", "CIDR-IPv6-Allowed"));
}

// 4. 自定义拒绝文案（HTTP 200 + Result 403 + X-Denied-Reason）
@GetMapping("/ip/custom-message")
@IpAccessControl(
        mode = IpAccessMode.WHITE_LIST,
        rules = {"192.168.1.200"},
        message = "内部核心机房特许通道，当前 IP 无权访问"
)
public Result<String> customMessageEndpoint() {
    return Result.success("特许通道放行成功");
}

// 5. 物理 403 切断模式（直接返回 HTTP 403 状态码）
@GetMapping("/ip/http-403")
@IpAccessControl(
        mode = IpAccessMode.WHITE_LIST,
        rules = {"192.168.1.200"},
        httpStatus403 = true
)
public Result<String> http403Endpoint() {
    return Result.success("特许通道放行成功");
}
```

---

### 6.4 等保三级安全响应头防御与 Server 容器特征剥离 (`SecurityHeadersFilter`)

#### 场景痛点
网络安全等保三级基线与 OWASP ASVS 强制要求生产环境必须注入防 MIME 嗅探、防点击劫持等安全标头，且严禁泄露 Undertow/Tomcat 等底层容器指纹特征；传统在各个 Controller 中手动设置容易遗漏，且若框架粗暴覆盖业务已声明的头会导致特定业务定制失效。

#### 专属 YAML 配置片段
```yaml
ateng:
  boot:
    web:
      security-headers:
        # 是否启用安全响应头自动注入与容器指纹剥离（默认 true）
        enabled: true
        # 是否注入 X-Content-Type-Options: nosniff 防 MIME 嗅探标头（默认 true）
        content-type-options: true
        # 防点击劫持 iframe 嵌套标头（DENY | SAMEORIGIN，默认 SAMEORIGIN）
        frame-options: "SAMEORIGIN"
        # 浏览器内置 XSS 拦截标头（默认 1; mode=block）
        xss-protection: "1; mode=block"
        # 跨域引用策略（默认 strict-origin-when-cross-origin）
        referrer-policy: "strict-origin-when-cross-origin"
        # 内容安全策略 CSP（可选，默认空）
        content-security-policy: ""
        # 浏览器权限策略（可选，默认空）
        permissions-policy: ""
        # 是否强制剥离底层容器 Server 特征标识头（默认 true）
        remove-server-header: true
```

#### 核心机制与防覆盖保护
- **等保三级基准全覆盖**：无感自动为全站外发响应注入合规安全响应标头；
- **容器指纹剥离**：拦截并移除 `Server` 响应头，隐藏底座运行时版本特征；
- **`containsHeader` 防覆盖保护**：注入前优先执行 `response.containsHeader()`，若业务方法或网关已主动设置特定安全头（如 `X-Frame-Options: DENY`），框架绝对保持开发者设定值，绝不覆盖。

#### 1:1 实测业务代码范式
```java
// 业务自定义响应头：验证 SecurityHeadersFilter 的 containsHeader 防覆盖保护机制
@GetMapping("/headers/custom")
public Result<String> getCustomSecurityHeaders(HttpServletResponse response) {
    // 业务主动设置 DENY，框架不强制覆盖为全局默认的 SAMEORIGIN
    response.setHeader("X-Frame-Options", "DENY");
    return Result.success("自定义安全响应头已设置");
}
```

---

### 6.5 ETag 304 协商缓存加速 (`ShallowEtagHeaderFilter`)

#### 场景痛点
高频调用的静态配置、枚举字典或系统元数据，客户端每次请求服务端都全量生成并传输相同 JSON 报文，浪费网络出口带宽与客户端渲染时间；客户端若缺乏有效的服务端协商校验机制，容易引发重复渲染或数据陈旧。

#### 专属 YAML 配置片段
```yaml
ateng:
  boot:
    web:
      etag:
        # 是否启用 Spring 原生 ShallowEtagHeaderFilter 协商缓存（默认 false）
        enabled: true
        # 是否生成 W/ 弱 ETag 标记（默认 false 生成强 ETag；兼容别名 write-weak-e-tag）
        write-weak-etag: false
```

#### 核心机制与不变量
- **内容哈希摘要自动计算**：基于响应载荷内容哈希自动计算 `ETag: "0123456789abcdef"` 响应头；
- **标准 304 协商**：当客户端二次请求携带 `If-None-Match` 时，若摘要匹配则直接响应 `HTTP 304 Not Modified`，响应体大小降为 0 字节，大幅节省网络带宽。

#### 1:1 实测业务代码范式
```java
// 配合 ShallowEtagHeaderFilter 验证 ETag 协商缓存与 304 Not Modified
@GetMapping("/etag/dict")
public Result<Map<String, String>> getCachedDict() {
    Result<Map<String, String>> result = Result.success(
            Map.of("status", "ACTIVE", "locale", "zh_CN", "app", "ateng-boot-sample-web")
    );
    // 固定时间戳保证内容摘要一致
    result.setTimestamp(1700000000000L);
    return result;
}
```

---

### 6.6 安全动态 CORS 跨域凭证反射 (`CorsOriginProvider` & `DynamicCorsConfigurationSource`)

#### 场景痛点
在跨域预检与允许携带 Cookie 凭证（`allow-credentials: true`）场景下，W3C 规范严禁将 `Access-Control-Allow-Origin` 设为通配符 `*`；传统做法直接反射所有客户端请求的 `Origin`，极易导致任何恶意网站跨站读取用户的受限数据（CORS 凭证盗取漏洞）；多租户微服务架构下租户域名动态增加，静态配置难以维系。

#### 专属 YAML 配置片段
```yaml
ateng:
  boot:
    web:
      cors:
        # 是否启用安全动态跨域过滤器（默认 false）
        enabled: true
        # 允许跨域的白名单来源列表（支持精确域名、通配符 *.example.com 与 *，默认 ["*"]）
        allowed-origins:
          - "https://atengk.github.io"
          - "https://*.example.com"
        # 允许的 HTTP 方法列表（默认 GET, POST, PUT, DELETE, OPTIONS, PATCH）
        allowed-methods:
          - "GET"
          - "POST"
          - "PUT"
          - "DELETE"
          - "OPTIONS"
          - "PATCH"
        # 允许的请求头列表（默认 ["*"]）
        allowed-headers:
          - "*"
        # 是否允许携带安全凭证（Cookie/Authorization，默认 false；开启时严格动态反射 Origin）
        allow-credentials: false
        # 是否允许本地开发环境环回放行（http://localhost:* 与 http://127.0.0.1:*，默认 true）
        allow-localhost: true
        # 允许暴露给浏览器的自定义响应头列表（默认含 Trace、限流、加签与传输层加密响应头）
        exposed-headers:
          - "X-Trace-Id"
          - "Retry-After"
          - "X-Signature"
          - "X-Timestamp"
          - "X-Nonce"
          - "X-Encrypt-Key"
          - "X-Encrypt-Iv"
          - "X-Key-Id"
          - "X-Encrypt-Alg"
        # 预检请求 OPTIONS 浏览器缓存时长（强类型 Duration，默认 3600s）
        max-age: 3600s
```

#### 核心机制与不变量
- **安全动态反射**：仅当请求 `Origin` 匹配 `allowed-origins` 白名单或为 localhost 环回时，才动态将当前请求 Origin 写入响应头，杜绝通配符漏洞与任意来源反射；非法来源直接返回 `null` 拒绝跨域；
- **`CorsOriginProvider` SPI 扩展点**：支持实现 `CorsOriginProvider` 并在 Spring 容器注册 Bean，动态接管 Origin 合法性校验。

#### 1:1 实测业务代码范式
```java
// 1. Sample 实测端点：动态跨域调用体验端点（WebSecurityAndSignController）
@GetMapping("/cors/ping")
public Result<String> testCorsPing() {
    return Result.success("CORS 动态跨域凭证校验成功");
}

// 2. 可选 SPI 扩展：注册自定义 CorsOriginProvider Bean 动态校验租户来源
@Bean
public CorsOriginProvider customCorsOriginProvider() {
    Set<String> trustedTenants = Set.of("https://portal.ateng.com", "https://admin.ateng.com");
    return origin -> origin != null && trustedTenants.contains(origin);
}
```

---

### 6.7 API 传输层混合加解密与 Encrypt-then-Sign 协同 (`@ApiDecrypt` & `@ApiEncrypt`)

#### 场景痛点
1. **链路安全日志与反向代理明文暴露风险**：即便开启了外部 HTTPS，经 API 网关、CDN、SLB 卸载 TLS 后，HTTP 请求/响应明文在内部网关抓包、审计日志或前端 DevTools 中仍一览无余；而全局挂载 Spring MVC `ResponseBodyAdvice` 违反架构 `Result<T>` 显式强类型契约，且全接口拦截加密会导致普通接口或文件流产生无谓内存缓冲；
2. **仅使用非对称加密或缺乏密文完整性防篡改**：直接用 RSA/SM2 加密大载荷 JSON 极其缓慢且受明文长度限制；若使用传统 CBC 模式则面临 Padding Oracle 与密文篡改隐患；
3. **混用签名与加密时顺序错位引发 CPU-DoS 与签名失效**：若直接先签明文后加密，服务端被迫先消耗昂贵私钥解密后才能验签，恶意伪造包极易打满非对称解密线程池（CPU-DoS），且无法对最终出站密文包体加签。

#### 专属 YAML 配置片段
```yaml
ateng:
  boot:
    web:
      crypto:
        # 是否启用 API 传输层混合加解密引擎（默认 false，按需开启）
        enabled: true
        # 全局默认混合套件（RSA_AES_GCM | SM2_SM4_GCM，默认 RSA_AES_GCM）
        algorithm: RSA_AES_GCM
        # 全局默认出站响应加密密钥来源模式（CLIENT_PUBLIC_KEY 默认客户端公钥 | REQUEST_SESSION_KEY 纯 Web SPA 会话密钥回包）
        response-key-mode: CLIENT_PUBLIC_KEY
        # 默认应用标识（单应用缺省配置，默认 default）
        app-id: "demo-app"
        # 当前出站加密活跃密钥版本标识（默认 v1）
        active-key-id: "v1"
        # 最大允许加密载荷体字节上限（强类型 DataSize，默认 2MB；入站超限返回 413）
        max-body-size: 2MB
        # 是否开启 AEAD AAD 元数据绑定（默认 false；开启后绑定 appId|keyId|algorithm 防头部替换）
        bind-aad: false
        # 加解密失败/超限时是否同步映射物理 HTTP 状态码（默认 false 遵循 HTTP 200 + Result；设为 true 输出 413/400/500）
        use-http-status: false
        # 顶层单应用默认公私钥（生产环境建议通过 KMS/环境变量注入，禁止硬编码）
        rsa-server-private-key: "YOUR_RSA_SERVER_PKCS8_PRIVATE_KEY"
        rsa-client-public-key: "YOUR_RSA_CLIENT_X509_PUBLIC_KEY"
        sm2-server-private-key: "YOUR_SM2_SERVER_PRIVATE_KEY_HEX"
        sm2-client-public-key: "YOUR_SM2_CLIENT_PUBLIC_KEY_HEX"
        # 多版本密钥平滑轮换表（支持新版本加密出站与历史启用版本并行解密入站，停用版本立即拒绝）
        keys:
          v1:
            enabled: true
            rsa-server-private-key: "YOUR_RSA_V1_SERVER_PRIVATE_KEY"
            rsa-client-public-key: "YOUR_RSA_V1_CLIENT_PUBLIC_KEY"
          v2:
            enabled: true
            rsa-server-private-key: "YOUR_RSA_V2_SERVER_PRIVATE_KEY"
            rsa-client-public-key: "YOUR_RSA_V2_CLIENT_PUBLIC_KEY"
```

#### 核心架构、双算法套件与物理 Encrypt-then-Sign 协同
- **严格零 `ResponseBodyAdvice` 与按需介入机制**：`ApiCryptoFilter`（`Ordered.HIGHEST_PRECEDENCE + 90`）置于 `ContentCachingFilter (+30)`、`PayloadLoggingFilter (+40)` 与 `XssFilter (+80)` 之后；通过 Spring MVC `HandlerMapping` 精准解析当前请求的 `HandlerMethod`，仅对标注 `@ApiDecrypt` 或 `@ApiEncrypt`（类级或方法级，支持 `enabled = false` 覆盖）的接口缓冲与加解密，普通接口与流式下载/上传零开销透传；
- **标准传输协议与双向非对称密钥对模型**：
  - **加密信封体**：`{"cipherText":"<Base64(CipherBytes || 16B GCM Tag)>"}`（对应 `ApiEncryptedPayload`）；
  - **加密安全头**：`X-Encrypt-Key`（经非对称公钥封装的一次性随机对称会话密钥）、`X-Encrypt-Iv`（12 字节随机 GCM IV）、`X-Key-Id`（密钥版本标识）、`X-Encrypt-Alg`（套件标识）；并已预置纳入 `CorsProperties.exposedHeaders` 默认白名单；
  - **双向非对称密钥隔离（默认 `CLIENT_PUBLIC_KEY`）**：入站使用服务端私钥（`serverPrivateKey`）解封，出站使用客户端公钥（`clientPublicKey`）封包，即使 `GET`/`DELETE` 无加密入参接口亦可独立加密出站响应，彻底杜绝服务端私钥签发可预测密文；
  - **纯 Web SPA 无静态私钥回包模式（`REQUEST_SESSION_KEY`）**：面向无长期静态私钥的浏览器 SPA 场景，可通过全局 `response-key-mode: REQUEST_SESSION_KEY` 或端点 `@ApiEncrypt(keyMode = CryptoResponseKeyMode.REQUEST_SESSION_KEY)` 显式切换（Fail-Closed，无隐式降级）：
    - **双向与无体 `GET` 密钥握手统一支持**：既支持 `@ApiDecrypt + @ApiEncrypt` 复用入站解封出的对称会话密钥，也支持无体 `GET`（及仅标 `@ApiEncrypt` 的非解密接口）在请求头携带 `X-Encrypt-Key` 完成单次密钥握手，并在进入 Controller 前前置 Fail-Fast 解封（同时激活 `@ApiSign` 时先验签与 Nonce 防重放再解封）；
    - **线缆响应与安全边界**：出站生成全新随机 12 字节 `X-Encrypt-Iv`（杜绝 GCM Nonce 重用），**省略（不写入）** `X-Encrypt-Key` 响应头，`X-Key-Id` 回写本次入站实际生效的 `effectiveKeyId`（保障轮换期与 `bind-aad=true` 前后端一致），解封后的会话密钥仅在过滤器栈帧局部变量持有并在 `finally` 强制抹零（不存入请求属性）；若入站与出站显式声明冲突算法或缺失 `X-Encrypt-Key`（含搭配 `required = false` 的明文请求）均在前置阶段拦截；
    - **`ApiCipher` 向后兼容扩展**：通过 `unwrapSessionKey`、`decryptWithSessionKey`、`encryptWithSessionKey` 三个带 `default` 实现的 SPI 方法拓展支持，已有自定义 `ApiCipher` 实现保持零编译破坏；
- **纯 JDK 17 原生双算法套件（零 Bouncy Castle 依赖）**：
  - **`RSA_AES_GCM`**：`RSA/ECB/OAEPWithSHA-256AndMGF1Padding`（显式绑定 `MGF1ParameterSpec.SHA256` 对齐前端 WebCrypto/OpenSSL）封装 256 位一次性 `AES-256-GCM` 会话密钥；
  - **`SM2_SM4_GCM`**：基于纯 JDK 原生 `Sm2KeyCipher`（兼容 C1C3C2 与 ASN.1 DER 会话密钥封包，以及 Hex/Base64/PEM 公私钥）封装 Core 原生 `CryptoUtil` 纯 JDK `SM4-GCM` 密钥（16 字节密钥 + 12 字节 IV + NIST SP 800-38D GHASH 标签）；
- **正交可独立、组合物理 Encrypt-then-Sign 协同机制**：
  - **`@ApiSign` + `@ApiDecrypt` + `@ApiEncrypt` 组合链路**：入站阶段 `ApiCryptoFilter` 先触发 `ApiSignAspect#verifyInboundFromFilter` 对**原始密文信封字节流**验签并消费 Nonce 防重放（伪造/重放请求直接阻断，杜绝未认证请求消耗非对称私钥算力），验证通过后再解密并通过 `DecryptedBodyHttpServletRequest` 替换为明文 JSON 供下游 `@RequestBody`、`@Valid` 校验、`XssStringDeserializer` 清洗及 `@Idempotent` SpEL 取值；
  - **出站延后加签**：`ApiSignAspect` 感知密文链路标记后挂起响应加签，待 `ApiCryptoFilter` 完成密文信封加密并写入 `X-Encrypt-*` 头后，再调用 `ApiSignAspect#signDeferredResponse` 对**最终密文信封 JSON 字节流**计算回包签名；
  - **`PayloadLoggingFilter` 明文零泄露**：日志过滤器位于上游（`+40`），入站与出站采集到的载荷均为标准加密信封 `{"cipherText":"..."}`；
- **防线边界与异常处理**：
  - **类级自动豁免与流旁路**：类级 `@ApiDecrypt` 自动跳过 `GET`/`HEAD`/`OPTIONS`/`TRACE` 及无体 `DELETE`；自动识别 `multipart/*`、`application/octet-stream` 与 `text/event-stream`（SSE）并切换透传；
  - **错误响应控制与灰度回退**：`@ApiEncrypt` 默认 `encryptError = false`（识别 `GlobalExceptionHandler.ERROR_RESPONSE_ATTRIBUTE` 保证业务异常明文排障，按需设 `true` 加密异常体）；`@ApiDecrypt(required = false)` 支持灰度期兼容未携带加密头的明文请求。

#### 1:1 实测业务代码范式（摘自 Sample `WebSecurityAndCryptoController` & `WebSecurityCryptoVaultController`）
```java
// 1. 独立模式：RSA/AES-GCM 双向支付结算（透明解密 + @Valid + XSS 清洗 + 加密回执）
@ApiDecrypt(algorithm = CryptoAlgorithm.RSA_AES_GCM)
@ApiEncrypt(algorithm = CryptoAlgorithm.RSA_AES_GCM)
@PostMapping("/rsa/payment")
public Result<CryptoReceiptVO> rsaPayment(@RequestBody @Valid CryptoTransferDTO dto) {
    return Result.success(CryptoReceiptVO.builder()
            .orderNo(dto.getOrderNo())
            .accountNo(dto.getAccountNo())
            .amount(dto.getAmount())
            .remark(dto.getRemark())
            .securityChannel("RSA_AES_GCM")
            .build());
}

// 2. 独立模式：国密 SM2 + SM4-GCM 涉密归档 + 仅响应加密 GET 报表
@ApiDecrypt(algorithm = CryptoAlgorithm.SM2_SM4_GCM)
@ApiEncrypt(algorithm = CryptoAlgorithm.SM2_SM4_GCM)
@PostMapping("/sm2/archive")
public Result<CryptoReceiptVO> sm2Archive(@RequestBody @Valid CryptoTransferDTO dto) {
    return Result.success(CryptoReceiptVO.builder()
            .orderNo(dto.getOrderNo())
            .accountNo(dto.getAccountNo())
            .amount(dto.getAmount())
            .remark(dto.getRemark())
            .securityChannel("SM2_SM4_GCM")
            .build());
}

@ApiEncrypt
@GetMapping("/report")
public Result<String> encryptedReport(@RequestParam("bizNo") String bizNo) {
    return Result.success("CONFIDENTIAL_REPORT:" + bizNo);
}

// 3. 混合模式（Encrypt-then-Sign）：密文前置验签 + 解密 + SpEL 幂等 + 出站密文回签
@ApiSign
@ApiDecrypt
@ApiEncrypt
@Idempotent(key = "#dto.orderNo", timeout = 30)
@PostMapping("/mixed/transfer")
public Result<CryptoReceiptVO> mixedTransfer(@RequestBody @Valid CryptoTransferDTO dto) {
    return Result.success(CryptoReceiptVO.builder()
            .orderNo(dto.getOrderNo())
            .accountNo(dto.getAccountNo())
            .amount(dto.getAmount())
            .remark(dto.getRemark())
            .securityChannel("ENCRYPT_THEN_SIGN")
            .build());
}

// 4. 类级注解、方法覆盖与灰度兼容（GET 自动跳过解密、enabled=false 豁免、required=false 灰度放行）
@ApiDecrypt
@ApiEncrypt
@RestController
@RequestMapping("/sample/web/crypto/vault")
public class WebSecurityCryptoVaultController {

    @GetMapping("/summary")
    public Result<String> summary() {
        return Result.success("VAULT_CONFIDENTIAL_SUMMARY");
    }

    @ApiDecrypt(enabled = false)
    @ApiEncrypt(enabled = false)
    @PostMapping("/plain-ping")
    public Result<String> plainPing(@RequestBody CryptoTransferDTO dto) {
        return Result.success("PLAIN_PING:" + dto.getOrderNo());
    }
}

// 5. 纯 Web SPA 无静态私钥模式：POST 双向会话密钥回包与 GET 无体密钥握手（零 clientPublicKey 配置）
@ApiDecrypt
@ApiEncrypt(keyMode = CryptoResponseKeyMode.REQUEST_SESSION_KEY)
@PostMapping("/spa/checkout")
public Result<CryptoReceiptVO> spaCheckout(@RequestBody @Valid CryptoTransferDTO dto) {
    return Result.success(CryptoReceiptVO.builder()
            .orderNo(dto.getOrderNo())
            .accountNo(dto.getAccountNo())
            .amount(dto.getAmount())
            .remark(dto.getRemark())
            .securityChannel("SPA_REQUEST_SESSION_KEY")
            .build());
}

@ApiEncrypt(keyMode = CryptoResponseKeyMode.REQUEST_SESSION_KEY)
@GetMapping("/spa/profile")
public Result<Map<String, Object>> spaProfile(@RequestParam("memberId") String memberId) {
    Map<String, Object> profile = new LinkedHashMap<>();
    profile.put("memberId", memberId);
    profile.put("tier", "VIP_BLACK");
    profile.put("securityChannel", "SPA_REQUEST_SESSION_KEY_HANDSHAKE");
    return Result.success(profile);
}

// 6. 多租户/KMS 动态密钥 SPI 扩展点（替换 DefaultApiCryptoKeyProvider）
@Bean
public ApiCryptoKeyProvider kmsApiCryptoKeyProvider() {
    return new ApiCryptoKeyProvider() {
        @Override
        public String getServerPrivateKey(String appId, String keyId, CryptoAlgorithm alg) {
            return "YOUR_KMS_SERVER_PRIVATE_KEY";
        }

        @Override
        public String getClientPublicKey(String appId, String keyId, CryptoAlgorithm alg) {
            return "YOUR_KMS_CLIENT_PUBLIC_KEY";
        }
    };
}
```


---

## 7. API 多版本路由分流与 Servlet 运行时工具集

### 7.1 声明式 API 多版本控制与动态分流 (`@ApiVersion`)

#### 场景痛点
1. **多端平滑灰度演进困难**：随着业务迭代演进，移动端旧 App、三方开放平台旧商户需继续使用老接口（如 V1 标准版），而新前端需接入增强版接口（如 V2 VIP 版）；传统硬编码 Controller URL 前缀导致代码臃肿、版本割裂且无法支持通过 Header 优雅平滑升级；
2. **缺省版本回退缺失**：当客户端未传递任何版本标识时，系统缺乏统一优雅的缺省默认版本保底回退机制；
3. **分流维度单一**：需要同时兼顾 URL 路径前缀（如 `/v1/...`, `/v2/...`）与请求头（`X-API-Version: 2`）双向自动路由分流，且要求方法级能够优先覆盖类级别版本。

#### 专属 YAML 配置片段
```yaml
ateng:
  boot:
    web:
      api-version:
        # 是否启用声明式 API 多版本控制（默认 true）
        enabled: true
        # 缺省兜底版本号（客户端未传版本标识时生效，默认 "1"）
        default-version: "1"
        # 自定义版本请求头名称（默认 X-API-Version）
        header: "X-API-Version"
        # 是否启用 URL 路径前缀模式识别 /v{version}/（默认 true）
        path-prefix-enabled: true
```

#### 核心机制与不变量
- **Spring MVC 原生 `RequestCondition` 优雅扩展**：依托 `ApiVersionCondition` 深度融入 HandlerMapping 路由匹配管道，在保留基础路径的同时，自动扩展注册 `/v{version}/` 路径前缀模式，零额外 Servlet Filter 性能开销；
- **双向智能分流算法**：
  1. **URL 路径前缀优先**：若请求 URL 以 `/v{version}/` 开头（如 `/v1/sample/web/routing/member/info`），优先提取路径版本并剥离前缀后进行映射分流；
  2. **请求头次级分流**：若 URL 无版本前缀，系统自动提取 `X-API-Version` 请求头（如 `X-API-Version: 2`）；
  3. **缺省版本保底**：若路径与 Header 均未指定版本标识，平滑回退至配置的 `default-version`（默认 `"1"`）；
- **方法级优先覆盖原则**：方法上显式声明的 `@ApiVersion("2.1")` 绝对优先覆盖 Controller 类级别声明的 `@ApiVersion("2")`。

#### 1:1 实测业务代码范式
```java
// 1. 会员档案 V1 版本控制器（基础标准契约）
@RestController
@RequestMapping("/sample/web/routing/member")
@ApiVersion("1")
public class WebVersionV1Controller {

    @GetMapping("/info")
    public Result<UserVersionInfoVO> getUserInfo() {
        return Result.success(UserVersionInfoVO.builder()
                .version("1")
                .name("张三")
                .contract("standard_v1")
                .build());
    }
}

// 2. 会员档案 V2 增强版本控制器（返回 VIP 等级与拓展字段）及 2.1 特性覆盖
@RestController
@RequestMapping("/sample/web/routing/member")
@ApiVersion("2")
public class WebVersionV2Controller {

    @GetMapping("/info")
    public Result<UserVersionInfoVO> getUserInfo() {
        return Result.success(UserVersionInfoVO.builder()
                .version("2")
                .name("张三")
                .level("VIP")
                .contract("enhanced_v2")
                .build());
    }

    // 方法级显式指定 2.1 专有特性版本（覆盖类级别 "2"）
    @GetMapping("/feature")
    @ApiVersion("2.1")
    public Result<String> getV21Feature() {
        return Result.success("feature_v2.1");
    }
}
```

#### 多维调用与路由分流矩阵
- **URL 路径前缀分流访问**：
  - `GET /v1/sample/web/routing/member/info` $\rightarrow$ 路由至 `WebVersionV1Controller.getUserInfo()` (返回 V1 基础数据)
  - `GET /v2/sample/web/routing/member/info` $\rightarrow$ 路由至 `WebVersionV2Controller.getUserInfo()` (返回 V2 增强数据)
  - `GET /v2.1/sample/web/routing/member/feature` $\rightarrow$ 路由至 `WebVersionV2Controller.getV21Feature()` (返回 2.1 特性数据)
- **请求头智能分流访问**：
  - `GET /sample/web/routing/member/info` 携带请求头 `X-API-Version: 2` $\rightarrow$ 路由至 V2
  - `GET /sample/web/routing/member/info` 携带请求头 `X-API-Version: 1` $\rightarrow$ 路由至 V1
- **缺省版本保底访问**：
  - `GET /sample/web/routing/member/info`（未携带任何版本标识） $\rightarrow$ 自动回退至默认版本 V1

---

### 7.2 客户端真实 IP 安全穿透提取 (`IpUtil`)

#### 场景痛点
生产应用通常部署在 Nginx、HAProxy、SLB、K8s Ingress 等多级反向代理之后；直接调用 `request.getRemoteAddr()` 仅能获取上一跳反向代理服务器的内网 IP；而恶意攻击者极易在请求头中伪造虚假 IP（如通过伪造的 `X-Forwarded-For` 注入假 IP 绕过防火墙或污染风控日志）。

#### 核心机制与不变量
- **穿透多级反向代理标准头**：依次按安全优先级探测 `X-Forwarded-For`、`X-Real-IP`、`Proxy-Client-IP`、`WL-Proxy-Client-IP`、`HTTP_CLIENT_IP`、`HTTP_X_FORWARDED_FOR`；
- **可信反向代理逆向清洗防伪造**：支持传入 `Collection<String> trustedProxies`，算法自右向左逆向跳过所有受信任的反向代理 IP，取第一个不受信任的外部跳点作为真实客户端 IP，彻底免疫伪造 `X-Forwarded-For` 绕过安全控制；
- **首个外网真实 IP 提取**：在多级代理以逗号分隔的 IP 链路中（如 `203.0.113.195, 10.0.0.1, 192.168.1.1`），自动提取首个有效客户端真实 IP 并剔除内网跳数；
- **本地环回安全标准化**：`IpUtil.normalizeIp(ip)` 自动将 IPv6 本地环回地址 `0:0:0:0:0:0:0:1` 与 `::1` 规整化为标准的 `127.0.0.1`；
- **纯 JDK 原生无 DNS 依赖 CIDR 子网判定**：提供 `IpUtil.isInRange(ip, cidr)` 工具方法，基于位运算高效支持 IPv4 与 IPv6 网段判定，杜绝域名递归解析。

#### 1:1 实测业务代码范式
```java
// 1. 穿透多级反向代理提取真实客户端 IP（WebRoutingAndUtilityController）
@GetMapping("/client-ip")
public Result<String> getClientIp(HttpServletRequest request) {
    String clientIp = IpUtil.getClientIp(request);
    return Result.success(clientIp);
}

// 2. 纯内存位运算快速校验客户端 IP 是否位于授权 CIDR 网段
@GetMapping("/ip-check")
public Result<Map<String, Object>> checkIpCidr(@RequestParam(defaultValue = "192.168.1.50") String ip,
                                               @RequestParam(defaultValue = "192.168.1.0/24") String cidr) {
    boolean inRange = IpUtil.isInRange(ip, cidr);
    Map<String, Object> map = new LinkedHashMap<>();
    map.put("ip", ip);
    map.put("cidr", cidr);
    map.put("inRange", inRange);
    return Result.success(map);
}

// 3. 基于受信代理列表（trustedProxies）逆向多跳清洗提取客户端真实 IP（防 XFF 伪造）
@GetMapping("/client-ip/trusted")
public Result<String> getClientIpTrusted(HttpServletRequest request,
                                         @RequestParam(required = false) List<String> trustedProxies) {
    String clientIp = IpUtil.getClientIp(request, trustedProxies);
    return Result.success(clientIp);
}
```

---

### 7.3 RFC 6266 双重文件名编码防乱码流式下载与响应输出 (`ServletUtil`)

#### 场景痛点
传统文件流式下载在设置 `Content-Disposition` 响应头时，若直接使用中文字符，Chrome、Edge、Firefox 与 Safari 各主流浏览器因编码实现标准不一（URL 编码、ISO-8859-1、UTF-8 原生），极易出现文件扩展名丢失或文件名变成乱码（如 `%E8%B4%A2%E5%8A%A1` 或下划线）；在 Filter 或拦截器中需要向客户端直接写出统一 JSON 响应时，往往因缺乏安全可靠的静态辅助而不得不重复手写模板代码。

#### 核心机制与不变量
- **RFC 6266 & RFC 5987 双重文件名编码标准**：自动组装 `filename="fallback.txt"` 与 `filename*=UTF-8''%E4%B8%AD%E6%96%87.txt`，兼顾老旧浏览器回退与现代浏览器无损解析；
- **零拷贝高性能写出**：支持直接接收字节数组 `byte[]` 或 `InputStream`，在 `try-with-resources` 中确保流句柄安全关闭，防止连接悬挂；
- **全能 Servlet 静态门面**：提供无状态的 `ServletUtil.getRequest()`、`getResponse()`、`getHeader()`、`getUserAgent([request])`（`HEADER_USER_AGENT`）、`getCookieValue()` 及 `isJsonRequest()`，方便非 Controller 边界安全访问当前上下文；
- **统一 JSON 响应写出 (`writeJson`)**：提供 `ServletUtil.writeJson(response, status, object)`，自动设置 `Content-Type: application/json;charset=UTF-8`、设置 HTTP 状态码并使用 Core `JsonUtil` 序列化输出，为 Filter 快速失败降级提供核心支撑。

#### 1:1 实测业务代码范式
```java
// 1. Sample 实测端点：财务对账单 RFC 6266 防乱码双重编码安全流式下载（WebRoutingAndUtilityController）
@GetMapping("/download")
public void downloadSampleFile(HttpServletResponse response) throws IOException {
    byte[] data = "ateng-boot 企业级运行时对账单文件下载内容 (RFC 6266 标准编码)".getBytes(StandardCharsets.UTF_8);
    // 自动设置 Content-Disposition 响应头与 MIME 类型并刷出流
    ServletUtil.writeDownload(response, "财务对账月度报表-202611.txt", data);
}

// 2. Sample 实测端点：提取请求头 User-Agent 并结合 Core UserAgentUtil 零依赖解析
@GetMapping("/user-agent")
public Result<UserAgentInfo> getUserAgentInfo(HttpServletRequest request) {
    String rawUa = ServletUtil.getUserAgent(request);
    return Result.success(UserAgentUtil.parse(rawUa));
}

// 3. Filter / 拦截器边界降级直接回写统一 JSON 结构（工具 API 用法示例）
ServletUtil.writeJson(response, HttpServletResponse.SC_OK, Result.fail(403, "IP 访问受限"));
```

---

## 8. 云原生优雅停机排空与生产启动自检

### 8.1 K8s 就绪探针流量排空与优雅停机治理 (`AtengGracefulShutdownHandler` & `PreStopController`)

#### 场景痛点
Kubernetes 在滚动发布、金丝雀发布或 Pod 缩容销毁时，默认并行向 Pod 发送 `SIGTERM` 信号并将 Pod 从 Service Endpoints 中摘除。然而，由于 kube-proxy、CoreDNS 与 Ingress 网关路由表同步存在客观延迟（通常需 1~5 秒），若容器在收到信号后立即关闭端口停止监听，极易导致上游在途请求遭遇连接重置、HTTP 502 Bad Gateway 或 504 超时。

#### 专属 YAML 配置片段
```yaml
ateng:
  boot:
    web:
      shutdown:
        # 是否启用云原生就绪探针排空与优雅停机治理（默认 true）
        enabled: true
        # 就绪探针主动拒绝后的在途请求排空等待总上限（强类型 Duration，默认 10s；本地开发建议设为 0s）
        drain-timeout: 10s
        # 第一阶段：K8s 路由摘除传播静默等待期（强类型 Duration，未配置默认与 drain-timeout 一致保向后兼容）
        quiet-period: null
        # 第二阶段：剩余窗口内在途请求自适应轮询探测步长（强类型 Duration，默认 100ms）
        poll-interval: 100ms
        # 是否启用 SmartLifecycle 兜底保护（未配 preStop 收到 SIGTERM 时自动排空，默认 true）
        smart-lifecycle-enabled: true
        # 是否启用 Actuator preStop 端点（默认 true，当类路径存在 Actuator 时生效）
        actuator-endpoint-enabled: true
        # 是否启用 Spring MVC preStop 降级端点（默认 null 自动判定：无 Actuator 时自动启用）
        mvc-endpoint-enabled: null
        # MVC 降级端点访问路径（默认 /pre-stop）
        mvc-endpoint-path: "/pre-stop"
```

#### 核心机制与不变量
- **就绪探针主动拒绝**：收到下线信号时，自动调用 Spring 核心事件 `AvailabilityChangeEvent.publish(publisher, this, ReadinessState.REFUSING_TRAFFIC)`，使就绪探针即刻失效，驱动 K8s 网关与负载均衡主动切断新流量；
- **两阶段自适应排空与在途请求感知 (`DrainResult`)**：结合 `TraceFilter` 实时跟踪在途业务请求数（已自动剔除 `/pre-stop`、`/actuator/pre-stop` 与 `mvc-endpoint-path` 控制面自计数）：
  - **阶段 1（路由摘除静默期 `quiet-period`）**：确保上游 kube-proxy/Ingress 完成 Pod 摘除；未配置 `quiet-period` 时等价于等待完整 `drain-timeout`；
  - **阶段 2（在途轮询提前退出 `poll-interval`）**：若配置了小于 `drain-timeout` 的 `quiet-period`（如总超时 `10s`、静默期 `2s`），在剩余窗口内按 `poll-interval`（默认 `100ms`）探测 `TraceFilter.getActiveRequestCount()`，一旦在途归零立即提前结束等待；返回 `inFlightRequestsAtStart` 与 `inFlightRequestsRemaining` 快照；
- **Actuator 与轻量 MVC 双模端点自适应**：
  - **Actuator 环境**：自动注册 `@Endpoint(id = "preStop")`，暴露 `/actuator/pre-stop`（支持 GET 与 POST）；
  - **无 Actuator 环境**：条件降级自动注册轻量级 MVC 控制器 `PreStopController`，暴露 `/pre-stop`（支持 GET 与 POST）；
- **`SmartLifecycle` SIGTERM 信号兜底**：实现 `SmartLifecycle`（优先级 `Integer.MAX_VALUE`，早于 WebServer 停机执行），在未配置 K8s preStop 脚本直接收到终止信号时也能自动触发排空保护；
- **原子布尔幂等防重入**：内部基于 `AtomicBoolean` 状态机抢占，保证无论是 preStop 钩子还是 SIGTERM 信号触发，多次调用仅执行一次排空等待，绝不叠加延迟。

#### 真实 HTTP 响应报文验证 (`POST /pre-stop`，按默认 `drain-timeout: 10s` 示意)
```json
{
  "code": 200,
  "msg": "操作成功",
  "data": {
    "status": "REFUSING_TRAFFIC",
    "executed": true,
    "drainTimeout": "PT10S",
    "message": "Traffic drain completed successfully.",
    "inFlightRequestsAtStart": "0",
    "inFlightRequestsRemaining": "0"
  },
  "success": true,
  "traceId": "4f8b2c1d9e0a7b3c"
}
```
> 注：若如 `sample-web` 将 `drain-timeout` 配为 `0s`，则响应中 `drainTimeout` 返回 `"PT0S"`。

#### K8s Deployment 生产配置范式
```yaml
apiVersion: apps/v1
kind: Deployment
metadata:
  name: ateng-web-app
spec:
  template:
    spec:
      containers:
        - name: app
          image: ateng-web-app:1.2.0
          lifecycle:
            preStop:
              httpGet:
                path: /actuator/pre-stop  # 无 Actuator 环境时平滑配置为 /pre-stop
                port: 8080
          # 容器终止宽限期（建议大于 drain-timeout）
          terminationGracePeriodSeconds: 30
```

---

### 8.2 一体化启动就绪总览卡片 (`ApplicationReadyCardListener`)

#### 场景痛点
Spring Boot 启动后输出海量框架初始化与组件日志，开发者需要向上大幅翻滚才能找到应用实际绑定的端口；多网卡环境下不清楚哪个物理局域网 IP 可供外部设备访问；在线接口文档（如 Swagger / Knife4j / SpringDoc）路径多样，各项目配置不同，测试人员或前端同学反复询问文档地址。

#### 专属 YAML 配置片段
```yaml
ateng:
  boot:
    web:
      ready-card:
        # 是否启用启动就绪总览卡片打印（默认 true）
        enabled: true
```

#### 核心机制与不变量
当 Spring Boot 容器完全就绪并触发 `ApplicationReadyEvent` 时，`ApplicationReadyCardListener` 自动计算并输出统一且美观的双线 ASCII 卡片：
- **自适应地址探测**：
  - **Local URL**：准确获取 `server.port`（支持动态随机端口 `0`）与 `server.servlet.context-path` 拼接完整本地访问 URL；
  - **Network URL**：联动 `ateng-boot-core` 的 `NetUtil.getLocalIpv4()`，智能过滤虚拟与容器网卡，输出真实宿主机内网物理 IPv4 访问 URL；
  - **Doc URL**：自动嗅探 SpringDoc（`/swagger-ui/index.html`）、Knife4j（`/doc.html`）或原生 Swagger 接口文档端点，探测存在即自动展示直达超链接；
- **环境与运行时快照**：展示当前激活 Profile、操作系统进程 PID、Java 运行版本（含供应商）、JVM 初始堆与最大堆容量，以及精确到毫秒的秒级启动耗时。

#### 控制台真实呈现效果
```text
╔════════════════════════════════════════════════════════════════════════════╗
║     ___  _____ _____ _   _  ____                                           ║
║    / _ \_   _| ____| \ | |/ ___|   :: Ateng Boot :: (v1.2.1)               ║
║   / /_\ \| | |  _| |  \| | |  _                                            ║
║  / /   \ \ | | |___| |\  | |_| |                                           ║
║ /_/     \_\_| |_____|_| \_|\____|                                          ║
╠════════════════════════════════════════════════════════════════════════════╣
║ Application   : ateng-boot-sample-web                                      ║
║ Active Profile: default                                                    ║
║ Startup Time  : 1.25 s                                                     ║
║ Local URL     : http://localhost:8080                                      ║
║ Network URL   : http://192.168.3.41:8080                                   ║
║ Doc URL       : http://192.168.3.41:8080/swagger-ui/index.html             ║
╠════════════════════════════════════════════════════════════════════════════╣
║ Process PID   : 18276                                                      ║
║ OS / Arch     : Windows 11 (amd64)                                         ║
║ Java Runtime  : 21.0.11 (Eclipse Adoptium)                                 ║
║ Heap Memory   : 267MB / 10176MB                                            ║
╚════════════════════════════════════════════════════════════════════════════╝
```

---

### 8.3 生产环境高危安全防呆自检 (`ProductionSanityChecker`)

#### 场景痛点
在开发或测试环境开启的 H2 Web Console（`spring.h2.console.enabled=true`）、Druid 默认弱口令监控页、未授权暴露的敏感 Actuator 端点或 Swagger 在线调试文档，一旦被误带上生产环境直接构成重大等保合规漏洞。

#### 专属 YAML 配置片段
```yaml
ateng:
  boot:
    web:
      sanity-check:
        # 是否启用生产环境安全防呆自检（默认 true）
        enabled: true
```

#### 核心防呆策略
在生产环境（激活 `prod`、`production`、`prod-*` 或 `prod_*` Profile，忽略大小写）下，`ProductionSanityChecker` 在就绪事件中主动执行红线安全自检：
1. **Swagger / OpenAPI / Knife4j 公网暴露拦截**：检测在线接口文档是否被意外暴露于公网，输出 `[SECURITY-WARN]` 告警提示关闭；
2. **HTTP Payload 采样日志防呆**：检测 `ateng.boot.web.payload-log.enabled` 是否在生产环境误开启，避免高并发性能损耗与敏感凭据全量落盘；
3. **H2 控制台泄露拦截**：检测 `spring.h2.console.enabled` 是否在生产环境误开启，防御数据库管理控制台公网暴露风险；
4. **短信通道 Mock 与沙箱多维巡检（支持纯 DB 通道豁免）**：通过类存在性与容器 `BeanFactoryUtils` 动态探测 `io.github.atengk.boot.sms.registry.SmsChannelProvider` Bean；仅当已存在 `SmsChannelProvider` 注册表 Bean 且未显式配置静态 `mock` 渠道、`sandbox.enabled=false`、`sandbox.log-only=false`、`allow-mock-in-prod=false` 时豁免 `default-channel=mock` 提示；其余场景严格巡检静态 `mock` 绑定、`allow-mock-in-prod=true`、`sandbox.enabled=true` 与 `sandbox.log-only=true`；
5. **邮件沙箱与仅日志模式巡检**：当启用邮件能力（未显式设 `ateng.boot.mail.enabled=false`）时，检测 `ateng.boot.mail.sandbox.enabled=true` 或 `ateng.boot.mail.sandbox.log-only=true`，避免真实客户邮件在生产环境被静默拦截或重定向；
6. **防御策略**：发现违规配置时，控制台输出醒目的 `[SECURITY-WARN]` 警示日志并打印危险配置项，指引运维与开发快速排查隐患。

#### 1:1 实测业务代码范式
```java
// 一体化获取启动就绪总览卡片与生产环境高危配置防呆自检综合报告
@GetMapping("/ready-and-sanity")
public Result<Map<String, Object>> getReadyCardAndSanityReport() {
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("readyCard", readyCardListener.buildCard(applicationContext, environment, Duration.ofMillis(1200)));
    data.put("isProductionProfile", sanityChecker.isProductionProfile(environment));
    data.put("sanityWarnings", sanityChecker.checkSanity(environment, applicationContext));
    return Result.success(data);
}
```

---

## 9. 完整 YAML 配置属性清单 (全量速查附录)

```yaml
ateng:
  boot:
    web:
      # 是否启用 Web 模块整体增强（默认 true）
      enabled: true
      # 是否将 Long 序列化为 String（防前端雪花丢失精度，默认 true）
      long-to-string: true
      # 全局授信反向代理 IP / CIDR 网段列表（默认包含 127.0.0.1 与 ::1，启动期与 ip-access-control.trusted-proxies 去重合并同步至 IpUtil）
      trusted-proxies:
        - "127.0.0.1"
        - "::1"
      jackson:
        # 是否将 BigDecimal 按平原十进制输出，禁用科学计数法（默认 true）
        write-big-decimal-as-plain: true
      trace:
        # 是否启用 TraceFilter 链路追踪与 MDC 自动流转（默认 true）
        enabled: true
        # 链路追踪头名称（默认 X-Trace-Id；兼容别名 header-name）
        header: "X-Trace-Id"
        # 入站链路追踪标识最大允许长度（默认 64；超长或含非法字符时丢弃并重生成 UUID）
        max-length: 64
      security-headers:
        # 是否启用安全响应头防御（默认 true）
        enabled: true
        # 是否注入 X-Content-Type-Options: nosniff（默认 true）
        content-type-options: true
        # X-Frame-Options 配置（默认 SAMEORIGIN）
        frame-options: "SAMEORIGIN"
        # X-XSS-Protection 配置（默认 1; mode=block）
        xss-protection: "1; mode=block"
        # Referrer-Policy 配置（默认 strict-origin-when-cross-origin）
        referrer-policy: "strict-origin-when-cross-origin"
        # Content-Security-Policy 策略（默认 null）
        content-security-policy: null
        # Permissions-Policy 权限策略（默认 null）
        permissions-policy: null
        # 是否剥离容器 Server 响应头（默认 true）
        remove-server-header: true
      etag:
        # 是否启用基于 ShallowEtagHeaderFilter 的 ETag 协商缓存（默认 false）
        enabled: false
        # 是否生成弱 ETag（默认 false 为强 ETag；兼容别名 write-weak-e-tag）
        write-weak-etag: false
      xss:
        # 是否启用 XSS 跨站脚本安全清洗（默认 false，按需开启）
        enabled: false
        # XSS 清洗模式（默认 ESCAPE 实体转义；可选 STRIP 标签剔除）
        mode: ESCAPE
        # 是否对 HTTP 请求头实施 XSS 安全清洗（默认 false，按需开启）
        clean-headers: false
        # 豁免 XSS 清洗的请求头白名单（大小写无关）
        exclude-headers:
          - "Authorization"
          - "Cookie"
          - "X-Signature"
          - "Content-Type"
          - "Accept"
          - "X-Encrypt-Key"
          - "X-Encrypt-Iv"
          - "X-Key-Id"
          - "X-Encrypt-Alg"
        # XSS 排除路径白名单（Ant 风格匹配）
        exclude-urls:
          - "/sample/web/security/xss/excluded/**"
      slow-request:
        # 是否启用慢请求性能告警过滤器（默认 true）
        enabled: true
        # 慢请求判定阈值（强类型 Duration，默认 3s）
        threshold: 3s
        # 慢请求监控排除路径白名单（Ant 风格匹配）
        exclude-urls:
          - "/actuator/**"
        # 是否跳过文件下载与 Excel/CSV/PDF/ZIP 等导出流响应告警（默认 true）
        skip-download-responses: true
        # 额外自定义需跳过慢请求告警的响应 Content-Type 列表（支持精确 MIME、前缀或 * 通配）
        skip-content-types: []
      shutdown:
        # 是否启用云原生流量排空与生命周期治理（默认 true）
        enabled: true
        # 就绪探针置为拒绝后静默排空等待总上限（强类型 Duration，默认 10s）
        drain-timeout: 10s
        # 第一阶段：K8s 路由摘除传播静默等待期（强类型 Duration；未配置时默认与 drain-timeout 一致保向后兼容）
        quiet-period: null
        # 第二阶段：剩余窗口内在途请求轮询探测步长（强类型 Duration，默认 100ms）
        poll-interval: 100ms
        # 是否启用 SmartLifecycle 兜底保护（未配 preStop 收到 SIGTERM 时自动排空，默认 true）
        smart-lifecycle-enabled: true
        # 是否启用 Actuator preStop 端点（默认 true，当类路径存在 Actuator 时生效）
        actuator-endpoint-enabled: true
        # 是否启用 Spring MVC preStop 控制器（为 null 时自动判定：无 Actuator 时自动降级启用）
        mvc-endpoint-enabled: null
        # Spring MVC 降级端点路径（默认 /pre-stop）
        mvc-endpoint-path: "/pre-stop"
      operate-log:
        # 是否启用结构化操作审计切面（默认 true）
        enabled: true
        # 是否在异步派发前同步采集 HTTP User-Agent 请求头（默认 true）
        collect-user-agent: true
        # 是否基于 Core UserAgentUtil 解析 browser 与 os 字段（默认 true）
        parse-user-agent: true
        # 采集保存的 User-Agent 最大长度限制（默认 512，防超长恶意头污染存储）
        user-agent-max-length: 512
        # 全局默认请求 URL 采集策略（RAW_URI 默认 / BEST_MATCHING_PATTERN 路由模板）
        url-strategy: RAW_URI
        # 自动启用路由模板采集的 Ant 风格路径规则列表（命中时自动采用 BEST_MATCHING_PATTERN）
        template-urls:
          - "/sample/web/observability/audit/tickets/**"
        # 全局默认敏感排除参数基线（11 项默认基线，与 @OperateLog#excludeParams 合并并忽略大小写递归掩码）
        default-exclude-params:
          - "password"
          - "passwd"
          - "pwd"
          - "oldPassword"
          - "newPassword"
          - "confirmPassword"
          - "secret"
          - "token"
          - "accessToken"
          - "refreshToken"
          - "authorization"
      body-cache:
        # 通用请求体可重读最大缓存载荷上限（强类型 DataSize 防 OOM，默认 2MB）
        max-body-size: 2MB
      payload-log:
        # 是否启用 HTTP Payload 双向采样安全日志过滤器（默认 false，按需开启）
        enabled: false
        # 单次最大采样截断字节数上限（强类型 DataSize，默认 4KB）
        max-payload-size: 4KB
        # 采样日志排除路径白名单（Ant 风格匹配）
        exclude-urls:
          - "/actuator/**"
      log:
        # 是否装配 @WebLog 接口审计切面（默认 false，按需开启）
        enabled: false
        # 全局默认敏感排除参数基线（11 项默认基线，与 @WebLog#excludeParams 合并并忽略大小写递归掩码）
        default-exclude-params:
          - "password"
          - "passwd"
          - "pwd"
          - "oldPassword"
          - "newPassword"
          - "confirmPassword"
          - "secret"
          - "token"
          - "accessToken"
          - "refreshToken"
          - "authorization"
      cors:
        # 是否开启通用跨域支持（默认 false）
        enabled: false
        # 允许跨域请求的源域名模式列表（支持精确域名、*.domain.com 通配与 *，默认 ["*"]）
        allowed-origins:
          - "*"
        # 允许的 HTTP 方法列表（默认 GET, POST, PUT, DELETE, OPTIONS, PATCH）
        allowed-methods:
          - "GET"
          - "POST"
          - "PUT"
          - "DELETE"
          - "OPTIONS"
          - "PATCH"
        # 允许携带的请求头列表（默认 ["*"]）
        allowed-headers:
          - "*"
        # 是否允许携带凭证（默认 false；开启时自动安全反射请求源 Origin）
        allow-credentials: false
        # 是否自动放行本地 localhost 与 127.0.0.1 跨域调试（默认 true）
        allow-localhost: true
        # 允许暴露给浏览器的自定义响应头列表（默认含 Trace、限流、加签与传输层加密响应头）
        exposed-headers:
          - "X-Trace-Id"
          - "Retry-After"
          - "X-Signature"
          - "X-Timestamp"
          - "X-Nonce"
          - "X-Encrypt-Key"
          - "X-Encrypt-Iv"
          - "X-Key-Id"
          - "X-Encrypt-Alg"
        # 跨域预检请求缓存有效时间（强类型 Duration 格式，支持 3600s, 1h 等，默认 3600s）
        max-age: 3600s
      idempotent:
        # 是否启用接口防重幂等切面与存储引擎（默认 true）
        enabled: true
        # 存储全局 Key 前缀（默认 idempotent:）
        key-prefix: "idempotent:"
        # 分布式存储故障时是否降级回退单机 InMemoryIdempotentKeyStore（默认 false：严格抛出异常阻断）
        fail-open: false
        in-memory:
          # 单机内存存储软上限（防爆防 OOM，默认 100000）
          max-capacity: 100000
          # 定时清理过期 Key 周期（强类型 Duration，默认 60s）
          clean-interval: 60s
      ratelimit:
        # 是否启用接口限流防刷切面与存储引擎（默认 true）
        enabled: true
        # 限流键全局缓存前缀（默认 rate_limit:）
        key-prefix: "rate_limit:"
        # 分布式存储故障时是否降级回退单机 InMemoryRateLimiterStore（默认 false：严格抛出异常阻断）
        fail-open: false
        # 是否在 HTTP 响应中注入标准限流配额响应头（X-RateLimit-Limit、X-RateLimit-Remaining，默认 true）
        include-headers: true
        # Redisson 分布式限流键族显式固定空闲 TTL（默认 null 表示自适应 max(window * 2, min-idle-ttl)；设为 0s 禁用过期）
        idle-ttl:
        # Redisson 自适应空闲 TTL 保底时长（默认 60s；设为 0s 时退化为纯 window * 2）
        min-idle-ttl: 60s
        in-memory:
          # 单机内存令牌桶最大容量软上限（默认 100000）
          max-capacity: 100000
          # 过期淘汰扫描周期（强类型 Duration，默认 60s）
          clean-interval: 60s
      sign:
        # 是否启用 API 接口双向加签验签与防重放引擎（默认 false，按需开启）
        enabled: false
        # 全局默认签名算法（支持 HMAC_SHA256、RSA、SM2，默认 HMAC_SHA256；可被 @ApiSign(algorithm=...) 按接口覆盖）
        algorithm: HMAC_SHA256
        # 默认应用 ID（单应用缺省配置，默认 default）
        app-id: "default"
        # 对称密钥（HMAC_SHA256 算法下使用）
        secret-key: "YOUR_SECRET_KEY"
        # 通用非对称算法公钥（RSA X.509 Base64 或 SM2 Hex/Base64，用于入站验签或回退）
        public-key: "YOUR_PUBLIC_KEY"
        # 通用非对称算法私钥（RSA PKCS#8 Base64 或 SM2 Hex/Base64，用于出站加签或回退）
        private-key: "YOUR_PRIVATE_KEY"
        # 多算法共存场景 RSA 专属公钥（优先读取，未配时回退读取 public-key）
        rsa-public-key: "YOUR_RSA_PUBLIC_KEY"
        # 多算法共存场景 RSA 专属私钥（优先读取，未配时回退读取 private-key）
        rsa-private-key: "YOUR_RSA_PRIVATE_KEY"
        # 多算法共存场景国密 SM2 专属公钥（优先读取，未配时回退读取 public-key）
        sm2-public-key: "YOUR_SM2_PUBLIC_KEY"
        # 多算法共存场景国密 SM2 专属私钥（优先读取，未配时回退读取 private-key）
        sm2-private-key: "YOUR_SM2_PRIVATE_KEY"
        # 全局签名时效窗口（强类型 Duration，默认 60s）
        expire: 60s
        # 请求体缓存最大载荷大小（强类型 DataSize 防 OOM，支持 2MB, 10MB 等，默认 2MB）
        max-body-size: 2MB
        # Nonce 防重放缓存 Key 前缀（默认 ateng:sign:nonce:）
        nonce-prefix: "ateng:sign:nonce:"
        # 分布式 Nonce 存储异常时是否降级至本地内存锁（默认 false 强安全阻断；true 时内存降级）
        fail-open: false
        # 是否允许缺少 appId 请求头时回退至默认 appId（默认 true；设为 false 时入站验签缺失 appId 返回 401）
        allow-default-fallback: true
        # 是否强制要求注入 IdempotentKeyStore 分布式 Nonce 存储（默认 false 告警跳过；true 时缺失抛出 500 阻断）
        require-nonce-store: false
        # 应用标识请求头名称（默认 X-App-Id，支持短名称别名 app-id-header）
        header-app-id: "X-App-Id"
        # 时间戳请求头/响应头名称（默认 X-Timestamp，支持短名称别名 timestamp-header）
        header-timestamp: "X-Timestamp"
        # 随机防重放串请求头/响应头名称（默认 X-Nonce，支持短名称别名 nonce-header）
        header-nonce: "X-Nonce"
        # 签名串请求头/响应头名称（默认 X-Signature，支持短名称别名 signature-header）
        header-signature: "X-Signature"
      crypto:
        # 是否启用 API 传输层请求/响应体混合加解密引擎（默认 false，按需 Opt-in 开启）
        enabled: false
        # 全局默认混合套件（RSA_AES_GCM | SM2_SM4_GCM，默认 RSA_AES_GCM；可被 @ApiDecrypt/@ApiEncrypt 覆盖）
        algorithm: RSA_AES_GCM
        # 全局默认出站响应加密密钥来源模式（CLIENT_PUBLIC_KEY 默认客户端公钥 | REQUEST_SESSION_KEY 纯 Web SPA 无私钥回包）
        response-key-mode: CLIENT_PUBLIC_KEY
        # 默认应用标识（默认 default）
        app-id: "default"
        # 当前出站加密默认使用的活跃密钥版本标识（默认 v1，支持多版本平滑轮换）
        active-key-id: "v1"
        # 加密请求/响应体最大允许载荷字节上限（强类型 DataSize，默认 2MB；入站超限返回 413）
        max-body-size: 2MB
        # 是否开启 AEAD AAD 附加认证数据绑定（默认 false；开启后绑定 appId|keyId|algorithm 防头部替换）
        bind-aad: false
        # 超限或加解密校验失败时是否同步输出物理 HTTP 状态码（默认 false 输出 HTTP 200 + Result；设为 true 输出 413/400/500）
        use-http-status: false
        # 通用服务端解密私钥（未配算法专属密钥时回退）
        server-private-key: ""
        # 通用服务端加密公钥（辅助生成/自检用途，非运行时强制）
        server-public-key: ""
        # 通用客户端加密公钥（未配算法专属公钥时回退）
        client-public-key: ""
        # RSA 算法专属公私钥（PKCS#8 私钥 / X.509 公钥 Base64 或 PEM）
        rsa-server-private-key: "YOUR_RSA_SERVER_PKCS8_PRIVATE_KEY"
        rsa-server-public-key: "YOUR_RSA_SERVER_X509_PUBLIC_KEY"
        rsa-client-public-key: "YOUR_RSA_CLIENT_X509_PUBLIC_KEY"
        # 国密 SM2 算法专属公私钥（Hex/Base64/PEM，多算法共存优先使用）
        sm2-server-private-key: "YOUR_SM2_SERVER_PRIVATE_KEY_HEX"
        sm2-server-public-key: "YOUR_SM2_SERVER_PUBLIC_KEY_HEX"
        sm2-client-public-key: "YOUR_SM2_CLIENT_PUBLIC_KEY_HEX"
        # 多版本密钥平滑轮换表（keyId -> 版本配置，支持历史版本并行解密与 enabled=false 即时停用）
        keys:
          v1:
            enabled: true
            rsa-server-private-key: "YOUR_RSA_V1_SERVER_PRIVATE_KEY"
            rsa-client-public-key: "YOUR_RSA_V1_CLIENT_PUBLIC_KEY"
        # 传输层加密自定义标头名称
        header-app-id: "X-App-Id"
        header-encrypt-key: "X-Encrypt-Key"
        header-encrypt-iv: "X-Encrypt-Iv"
        header-key-id: "X-Key-Id"
        header-encrypt-alg: "X-Encrypt-Alg"
      ip-access-control:
        # 是否启用 IP 访问控制模块（默认 true）
        enabled: true
        # IP 访问控制专属可信反向代理列表（默认 []；启动期与全局 ateng.boot.web.trusted-proxies 去重合并）
        trusted-proxies:
          - "10.0.0.0/8"
          - "192.168.0.0/16"
        # 是否启用 HTTP 403 物理切断模式（默认 false，遵循 ADR-0004 返回 HTTP 200 + Result.fail(403)）
        http-status-403: false
        # 全局默认拒绝提示文案
        default-denied-message: "IP 访问受限，拒绝访问"
        # 全局校验模式（默认 WHITE_LIST）
        mode: WHITE_LIST
        # 全局 IP / CIDR 规则清单
        rules:
          - "127.0.0.1"
          - "192.168.1.0/24"
        filter:
          # 是否启用 URL 路径级全局过滤器（默认 false，按需开启）
          enabled: false
          # 过滤器校验模式（为空时回退继承全局 mode）
          mode: WHITE_LIST
          # 过滤器专属规则清单（为空时回退继承全局 rules）
          rules: []
          # 过滤器拦截匹配的 URL 路径模式列表（Ant 风格匹配）
          url-patterns:
            - "/admin/**"
          # 过滤器排除放行的 URL 路径模式列表（Ant 风格匹配）
          exclude-urls:
            - "/admin/public/**"
      api-version:
        # 是否启用 API 多版本控制与分流（默认 true）
        enabled: true
        # 缺省默认版本（当请求未携带版本时回退，默认 "1"）
        default-version: "1"
        # 提取版本的 HTTP 请求头名称（默认 X-API-Version）
        header: "X-API-Version"
        # 是否启用 URL 路径前缀版本匹配（如 /v1/...，默认 true）
        path-prefix-enabled: true
      enum:
        # 是否启用枚举字典扫描注册表与自动装配（默认 false，按需开启）
        enabled: false
        # 是否自动暴露内置只读枚举字典 HTTP 控制器（默认 true；设为 false 时仅装配 EnumDictionaryRegistry 交由上游接管）
        endpoint-enabled: true
        # 枚举字典 HTTP 端点统一路径前缀（默认 /api/system/enums）
        path-prefix: "/api/system/enums"
        # 枚举别名自动推导命名策略（默认 LOWER_CAMEL_CASE；可选 SNAKE_CASE、ORIGINAL）
        naming-strategy: "LOWER_CAMEL_CASE"
        # 待扫描的枚举类基础包路径列表（启动期白名单扫描，为空时保持空注册表）
        scan-packages:
          - "io.github.atengk.boot.sample.web.enums"
          - "io.github.atengk.boot.core.audit"
      ready-card:
        # 是否启用服务启动就绪一体化 ASCII 卡片输出（默认 true）
        enabled: true
      sanity-check:
        # 是否启用生产环境高危配置安全防呆自检（默认 true）
        enabled: true
      captcha:
        # 是否启用纯 JDK 原生图形验证码自动装配（默认 true）
        enabled: true
        # 存储全局 Key 前缀（默认 captcha:）
        key-prefix: "captcha:"
        # 图像渲染引擎类型（默认 SVG；可选 PNG）
        renderer: SVG
        # 默认验证码内容模式（默认 CHAR；可选 MATH）
        type: CHAR
        # 随机字符模式字符集策略（默认 ALPHANUMERIC_SAFE；可选 NUMERIC、ALPHA、ALPHANUMERIC）
        char-type: ALPHANUMERIC_SAFE
        # 随机字符位数（默认 4）
        length: 4
        # 算术模式允许的运算符（默认 +-*）
        math-operators: "+-*"
        # 图像宽度（像素，默认 130）
        width: 130
        # 图像高度（像素，默认 44）
        height: 44
        # 验证码有效时长（强类型 Duration，默认 2m）
        expire: 2m
        # 核验时是否忽略大小写（默认 true）
        ignore-case: true
        # 干扰线数量（默认 4）
        noise-line-count: 4
        # 干扰噪点数量（默认 30）
        noise-dot-count: 30
        # 分布式存储故障时是否降级至单机内存存储（默认 false：严格抛出异常阻断）
        fail-open: false
        in-memory:
          # 单机内存存储软上限（默认 100000）
          max-capacity: 100000
          # 后台惰性过期清理扫描周期（强类型 Duration，默认 60s）
          clean-interval: 60s
```
