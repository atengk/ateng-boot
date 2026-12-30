# ADR-0123: Web 运行时安全协议、并发治理、虚拟线程合规与自动装配全面加固架构

- **状态 (Status)**: `Accepted`
- **日期 (Date)**: `2026-12-25`
- **关联模块 (Modules)**: `ateng-boot-web`、`ateng-boot-samples/ateng-boot-sample-web`（严格守护 `ateng-boot-i18n` / `satoken` / `openapi` / `oauth2-server` / `observability` 跨模块契约，零修改 `ateng-boot-core`）
- **演进溯源 (Extends / Relates to)**: 全面深化 [ADR-0004](./0004-http-200-with-business-code-and-exception-masking.md)、[ADR-0005](./0005-jackson-customizer-over-objectmapper-override.md)、[ADR-0013](./0013-spi-based-hybrid-idempotent-engine.md)、[ADR-0014](./0014-three-tier-adaptive-rate-limiter-engine.md)、[ADR-0015](./0015-dynamic-cors-and-credentials-safe-origin-reflection.md)、[ADR-0016](./0016-dual-direction-api-signature-and-anti-replay-engine.md)、[ADR-0032](./0032-web-runtime-audit-payload-and-traffic-governance.md)、[ADR-0060](./0060-distributed-enum-contract-and-web-dictionary-architecture.md) 与 [ADR-0112](./0112-api-transport-hybrid-crypto-and-encrypt-then-sign-architecture.md)，对标 [ADR-0122](./0122-core-security-concurrency-and-reliability-hardening-architecture.md)（Core 全量安全与并发基线加固）。

---

## 1. 背景与痛点 (Context)

`ateng-boot-web` 作为全部 HTTP 业务服务、开放平台接口与 5 大下游生态模块（`i18n` / `satoken` / `openapi` / `oauth2-server` / `observability`）共同依赖的 Web 接入底座，已涵盖 17 个核心子域、131 个主干源文件。经全量逐文件深度体检，发现以下架构级安全脆弱点、并发隐患与协议缺口：

1. **过滤器与切面秩序倒挂及早退缺口**：
   - `SecurityHeadersFilter` 原排在 `+60`，位于 IP 防火墙（`+10`）、CORS（`+20`）与 `ContentCachingFilter`（`+30`）之后，导致所有前置短路响应（403 / 413 / CORS 拒绝）均缺失等保安全响应头；且默认下发已废弃的 `X-XSS-Protection: 1; mode=block`；
   - `ApiSignAspect`（`+400`）排在限流（`+200`）与幂等（`+300`）之后，未认证伪造流量可先消耗正常业务的限流配额与幂等锁；
   - `AtengWebAutoConfiguration#corsConfigurationSource` 使用 `@ConditionalOnMissingBean(CorsConfigurationSource.class)`，在完整 Spring MVC 环境下被 Spring 内置 `mvcHandlerMappingIntrospector`（实现 `CorsConfigurationSource`）遮蔽，导致开启 `cors.enabled=true` 时 `corsFilterRegistration` 注入失败。
2. **协议与密码学边界存在对抗绕过面**：
   - **API 签名**：原流程先消耗 Nonce 后验签，攻击者可用伪造签名提前烧毁合法 Nonce 实施 DoS；`V1` 规范串未绑定 `appId` 且未执行 RFC 3986 编码；`DELETE` 带体未纳入摘要；`forward` 场景跳过 Scope 复检；`DefaultSignKeyProvider` 对未知 `appId` 存在静默回退隐患；
   - **API 传输加密**：400 失败分支原样透出底层解密明细（暴露 Padding/Length Oracle）；客户端 `X-Encrypt-Alg` 可覆盖服务端预期算法；`STANDARD` AAD 使用 `|` 拼接存在分隔符碰撞与跨接口/跨方向密文移植风险；`DecryptedBodyHttpServletRequest` 未覆写 `Content-Length` 请求头且明文体未清零；`ApiCryptoResponseWrapper` 中途切透传可能丢失已缓冲字节且未抑制 `ETag`；
   - **XSS / CORS / IP / PreStop / Captcha**：`XssCleaner` 未防带空格闭合标签（`</script >`）、`--!>`、XML PI/CDATA、未闭合 `<` 与实体编码伪协议，且全局 `XssStringDeserializer` 易污染非 MVC 序列化；CORS 未按严格 URI 解析 `scheme+host+port`（存在 `https://localhost.attacker.com` 与 `userinfo@trusted.com` 绕过）；`IpUtil` 未合并多行 XFF 且未解包 `::ffff:a.b.c.d`；`/pre-stop` 默认不校验直连来源 IP 且 `GET` 即可直接摘流触发 DoS；`SvgCaptchaRenderer` 固定路径易被模板匹配。
3. **高并发、虚拟线程合规与有界资源防线不足**：
   - `PayloadLoggingFilter` 基于全量无界缓冲的 `ContentCachingResponseWrapper`，大文件下载易 OOM 且阻断 SSE 实时推送；
   - `InMemoryIdempotentKeyStore` / `InMemoryRateLimiterStore` / `InMemoryCaptchaStore` 依赖墙上时钟（怕 NTP 回拨）、满容无单并发淘汰门闩易爆发排序风暴，幂等解锁无持有者令牌（`ownerToken`）防超时跨请求误删，`@RateLimiters` 多规则同维度易共用同一桶相互覆盖，自动指纹序列化易被 `@FieldSensitive` 脱敏引发哈希碰撞；
   - `EnumDictionaryRegistry` 无界缓存 `Locale` 易遭 `Accept-Language` 投毒且共享可变 `OptionItem`；`AtengGracefulShutdownHandler` 并发 `SmartLifecycle#stop()` 与 `drain()` 缺少同步等待闭锁；7 大 `*Properties` 缺乏零 `hibernate-validator` 依赖的启动期 Fail-Fast 校验。

---

## 2. 决策内容与落地设计 (Decision)

### 2.1 10 层 Filter 与 6 层 AOP 防御秩序重构

```mermaid
flowchart TD
    subgraph Filters["10 层 Servlet Filter 防线 (HIGHEST_PRECEDENCE + N)"]
        F0["+0 TraceFilter<br/>无锁 MDC / 动态 Header / 在途计数"] --> F5["+5 SecurityHeadersFilter<br/>OWASP 2024+ 安全头 (覆盖 403/413/CORS)"]
        F5 --> F10["+10 IpAccessControlFilter<br/>路径级 IP/CIDR 防火墙"]
        F10 --> F20["+20 CorsFilter<br/>精确 Origin URI 校验与凭证反射"]
        F20 --> F30["+30 ContentCachingFilter<br/>可重读流与 413 防爆屏障"]
        F30 --> F40["+40 PayloadLoggingFilter<br/>BoundedPayloadCaptureResponseWrapper 直通旁路"]
        F40 --> F50["+50 SlowRequestFilter<br/>nanoTime 计时 + SlowRequestEvent"]
        F50 --> F70["+70 ShallowEtagHeaderFilter<br/>弱/强 ETag 协商 (@ApiEncrypt 自动禁用)"]
        F70 --> F80["+80 XssFilter<br/>Query/Form/Header 清洗 + 框架头自动豁免"]
        F80 --> F90["+90 ApiCryptoFilter<br/>路由预索引 + 密文前置验签 + AEAD 混合加解密"]
    end

    subgraph Aspects["6 层 Controller AOP 防线 (HIGHEST_PRECEDENCE + N)"]
        A100["+100 @IpAccessControl<br/>方法级 IP/CIDR"] --> A150["+150 @ApiSign<br/>防篡改/防重放 (先验签后扣 Nonce)"]
        A150 --> A200["+200 @RateLimiter / @RateLimiters<br/>多规则原子令牌桶与槽位隔离"]
        A200 --> A300["+300 @Idempotent<br/>ownerToken 原子防重与 Idempotency-Key"]
        A300 --> A500["+500 @OperateLog<br/>四维上下文 + 路由模板/SPI 脱敏"]
        A500 --> A600["+600 @WebLog<br/>轻量接口耗时与默认敏感基线"]
    end

    Filters --> Aspects
```

- **CORS 自动装配隔离**：`AtengWebAutoConfiguration#corsConfigurationSource` 改用 `@ConditionalOnMissingBean(name = "corsConfigurationSource")`，彻底避免被 Spring MVC `mvcHandlerMappingIntrospector` 遮蔽。
- **7 大 `*Properties` 启动期 Fail-Fast 校验**：`WebProperties`、`ApiVersionProperties`、`CaptchaProperties`、`EnumDictionaryProperties`、`IdempotentProperties`、`IpAccessControlProperties`、`RateLimiterProperties` 全部实现纯 Spring 原生 `org.springframework.validation.Validator`（移除 `@Validated`，零 `hibernate-validator` 依赖），在属性绑定阶段阻断负超时、超限体大小、CRLF 头注入、非法 CIDR、`allow-credentials=true` 配 `*`/`null` 等高危配置。

### 2.2 响应缓冲、异常治理与网络工具零信任加固

- **直通旁路响应捕获 (`BoundedPayloadCaptureResponseWrapper`)**：替代全量缓冲，所有写流与 `flush` 零延迟直通底层响应流；内部使用 `ReentrantLock`（零虚拟线程 Carrier Pinning）旁路捕获至多 `maxCaptureBytes` 字节；探测到二进制、导出流、SSE 或 `Content-Disposition: attachment` 时立即中止旁路捕获，根治 OOM 与 SSE 阻塞。
- **慢请求事件与异常治理**：`SlowRequestFilter` 改用单调时钟 `System.nanoTime()` 并发布不可变 `SlowRequestEvent`；`GlobalExceptionHandler` 放行 JVM 致命 Error（`VirtualMachineError` / `LinkageError`，零 `ThreadDeath` 警告）、原样放行 `ResponseStatusException`（保留原始 HTTP 状态码不降级 500 并支持 `GlobalExceptionCustomizer` SPI 接管）、支持 `exception.include-validation-details=true` 返回 `List<FieldValidationError>`、客户端断连降噪为 DEBUG 静默，并保留 `ErrorMessageResolver` 与非 JSON Accept 直写兜底。
- **零信任网络与 Servlet 设施**：`IpUtil` 支持多行 `X-Forwarded-For` 合并、选配 RFC 7239 `Forwarded` 解析（`trust-rfc-forwarded-header`）、`normalizeIp` 自动解包 IPv4-mapped IPv6（`::ffff:a.b.c.d`）与剥离 Zone ID、纯字节零 DNS 校验及非授信直连 Fail-Closed；`ServletUtil` 强化 `normalizePath`（清洗 `//`/`;`/`..` 与精确 `contextPath` 边界）、下载异常确定性关流、新增 `writeInline` 在线预览重载与遵循 RFC 6265 的精确大小写 `getCookie` + 显式 `getCookieIgnoreCase`。
- **等保安全头与精确 CORS**：`SecurityHeadersFilter` 前移至 `+5`、默认 `X-XSS-Protection: "0"`（OWASP 2024+ 推荐）、扩展 HSTS / COOP / CORP / COEP 选配头；`DefaultCorsOriginProvider` 基于严格 `scheme + host + port` 解析，彻底拦截 `localhost.attacker.com`、`evil@trusted.com` 与 `null`；并通过 Opt-in `cors.allowed-custom-schemes`（默认空集合 Fail-Closed）支持桌面/混合壳自定义协议（如 `tauri`/`capacitor`/`app`）——启动期 `WebProperties` 校验器与运行期 `parseStrictOrigin` 双层强制拒绝非法 RFC 3986 协议名及永久危险协议黑名单（`javascript`/`data`/`file`/`blob`/`vbscript`/`about`/`mailto`/`tel`/`sms`/`filesystem`/`ftp`/`ftps`/`ws`/`wss`/`jar`/`jndi`/`ldap`/`ldaps`/`rmi`/`gopher`/`dict`，对冗余 `http`/`https` 静默兼容）；`allow-localhost` 严格限定仅作用于 `http`/`https`，且自定义协议在 `DefaultCorsOriginProvider` 中须显式声明 `scheme://` 前缀（不被 `*`/`*://...`/无协议规则隐式吸收）且不套用默认端口 `80`，同时由 `DynamicCorsConfigurationSource` 前置透传白名单支撑自定义 `CorsOriginProvider`。

### 2.3 XSS、优雅停机、版本控制与枚举字典加固

- **状态机 XSS 与 MVC 隔离**：`XssCleaner` 升级线性多轮收敛清洗（上限 6 轮防嵌套 DoS），彻底剔除带空格闭合标签、`--!>`、XML PI、CDATA、未闭合 `<`、`data:` 与十进制/十六进制 HTML 实体伪协议；`XssStringDeserializer` 严格注册于 MVC `MappingJackson2HttpMessageConverter`，绝不污染 Core 全局 `JsonUtil`。
- **PreStop 最小权限守卫与并发排空闭锁**：新增 `PreStopAccessGuard` 强校验直连 `request.getRemoteAddr()`（绝不读 XFF，默认 `allowed-ips: [127.0.0.1, ::1]`）及可选恒定时间 `X-Pre-Stop-Token`；`GET /pre-stop` 默认升级为只读状态快照（`allow-get-trigger=false`），仅 `POST` 触发摘流；`AtengGracefulShutdownHandler` 维护 `CountDownLatch` 同步并发 `drain()` 与 `SmartLifecycle#stop()`，并在未装配 `TraceFilter` 时保守等满排空窗口。
- **API 版本语义匹配与 RFC 8594 废弃治理**：`ApiVersionCondition` 支持多段语义版本号等价（`"1" == "1.0"`）、畸形长 Header 零异常安全拒绝、`ApiVersionMatchMode`（`EXACT` / `COMPATIBLE` 向下兼容择优）、`pathPlaceholder`（`{version}`）原地展开与 `keepUnprefixedPath` 消除双路由；新增 `ApiVersionDeprecationInterceptor` 自动注入 `Deprecation: true` 与 `Sunset` 响应头。
- **Jackson 与枚举字典防投毒**：`JacksonCustomizer`（`ORDER = -100`）严格校验数字整型范围防 32 位截断溢出、支持 `Map<IBaseEnum, V>` 键反序列化与 ISO-8601 `T` 时间、自动退让用户自定义 `@JsonCreator`（保留 `OperateTypeEnum` 严格 Web 行为）；`EnumDictionaryRegistry` 切换 Core `ConcurrentLruCache(64)` 防 `Accept-Language` 缓存投毒、派发 `OptionItem#copy()` 防御副本、拒绝保留别名 `batch`，`EnumDictionaryController` 强制 `max-batch-size`（默认 50）并输出 `Vary: Accept-Language` 与可选 `Cache-Control`。

### 2.4 审计、三级流量治理与验证码加固

- **审计与脱敏收敛**：`OperateLogAspect` / `WebLogAspect` 复用 `AuditParamSanitizer` 并配置最大截断长度（`max-param-length`/`max-result-length`/`max-error-msg-length`），通过 `AsyncContext.ContextSnapshot#openScope()` 零残留透传四维上下文。
- **防重幂等 (`@Idempotent`)**：`IdempotentKeyStore` 新增 `ownerToken` 原子释放契约（`InMemory` / Redis Lua / Redisson 均校验持有者防超时后误删新锁）；支持 `Idempotency-Key` 标准头（`header` / `headerRequired`）与 `delKeyOnSuccess`；SpEL 收敛 Core `SpelUtil` 只读沙箱；自动指纹克隆独立 `ObjectMapper` 并通过显式 `StringSerializer` 阻断 `AnnotationIntrospectorPair` 回落 `@FieldSensitive`，彻底消除脱敏碰撞与原始数组漏判。
- **多规则自适应限流 (`@RateLimiter` / `@RateLimiters`)**：支持 `@Repeatable` 多规则叠加，对同维度重复基础键自动附加规则槽位后缀避免共用同一令牌桶相互覆盖；`RateLimiterStore` 新增单次原子返回 `RateLimitResult`（含精确 `remaining` 与 `retryAfterMillis`）；路由键纳入 HTTP Method（`GET:/path`）防跨方法串桶（可选 `globalScope=true` 跨路由共享）；SpEL `#header`/`#headers` 强制过滤 `Authorization`/`Cookie`；支持 `use-http-status=true` 物理 429；单机存储全面切换 `System.nanoTime()` 与 `AtomicBoolean` 单并发淘汰门闩。
- **图形验证码 (`CaptchaTemplate`)**：`InMemoryCaptchaStore` 迁移至 Core `ConcurrentLruCache`（O(1) LRU + 单调时钟 + `ReentrantLock` 零 Pinning）；`SvgCaptchaRenderer` 对字符轮廓引入随机仿射缩放/旋转/微位移抖动防模板匹配；新增 `scene` 与 `tenant-isolated` 键空间隔离、`max-attempts`（1~10）受限重试及 CSPRNG Key。

### 2.5 API 加签与传输层混合加解密纵深加固

- **双向加签 (`@ApiSign`)**：
  - 引入 `SignCanonicalVersion`（`V1` 向后兼容 / `V2` 绑定 `appId` + RFC 3986 百分号编码）；
  - 调整入站执行顺序为 **验签先于原子 Nonce 扣减**，杜绝伪造签名耗尽合法 Nonce DoS；Nonce TTL 扩展为 `expire + futureSkew + 5s` 覆盖未来时钟偏斜窗口；时间戳校验防 `Long.MIN_VALUE` / `Long.MAX_VALUE` 溢出；
  - 支持 `DELETE` 请求体摘要、原始未 XSS 转义 Query 验签、`forward` 请求强制重检 Scope、`ResponseEntity`/`String`/`byte[]`/`@JsonView` 出站回签、`sign.apps.<appId>` 静态多应用配置、未知 `appId` 严格 Fail-Closed 拒绝；底层 HMAC 委托 Core `HmacUtil`，RSA/SM2 解析密钥采用 Core `ConcurrentLruCache(256)` 缓存。
- **传输层混合加解密 (`@ApiDecrypt` / `@ApiEncrypt`)**：
  - 删除冗余薄壳 `Sm2KeyCipher`，统一直调 Core `Sm2Util`；
  - 客户端 400 解密失败消息统一折叠为泛型 `@ApiDecrypt.message()`（关闭 Padding/Length Oracle）；默认禁止客户端 `X-Encrypt-Alg` 降级覆盖（`allow-client-algorithm-override=false`）；
  - 新增 `CryptoAadMode`（`NONE` / `STANDARD` / `STRICT`，`STRICT` 采用无歧义 UTF-8 字节定长前缀 `v2:<len>:<val>;...` 绑定方向/方法/路径/应用/密钥版本/算法，杜绝分隔符碰撞与跨接口/跨方向密文移植）；
  - `REQUEST_SESSION_KEY` 模式支持 `derive-direction-keys=true` 基于 Core `HkdfUtil` 派生独立入出站方向密钥，并强制校验 `respIv != reqIv`；
  - `DecryptedBodyHttpServletRequest` 同步覆写 `Content-Length` 头并提供 `clearSensitiveBody()` 抹零；`ApiCryptoResponseWrapper` 中途切透传先无损刷出已缓冲字节、自动识别 `Content-Disposition: attachment` / `sendError` / `sendRedirect`、遵守 Servlet 流/Writer 互斥并抑制 `ETag`；
  - `ApiCryptoFilter` 启动/懒预索引加解密路由（明文零查表开销）、加密路由自动禁用 `ShallowEtagHeaderFilter`、`finally` 确定性清理会话密钥与全部 6 项请求属性，支持 `crypto.apps.<appId>` 静态多应用配置。

---

## 3. 后果与权衡 (Consequences & Trade-offs)

### 正向收益
1. **纵深安全面全域闭环**：从最外层 `+5` 安全头、防绕过 CORS/XSS/IP/PreStop，到签名先验后扣 Nonce、防 Oracle 与 `STRICT` AAD 密文防移植、再到防脱敏碰撞的幂等与防凭据泄露的限流，17 个子域均补齐对抗级防线；
2. **虚拟线程与高并发零卡点**：全模块核心有状态并发路径零 `synchronized` I/O 阻塞、零野线程、单调时钟免疫 NTP 跳变、直通旁路捕获彻底消除大文件与 SSE 内存隐患；
3. **100% 跨模块向后兼容与全真回归**：零修改 `ateng-boot-core`，严格守护 `i18n` / `satoken` / `openapi` / `oauth2-server` / `observability` 全部集成契约；`ateng-boot-web` 扩充至 68 个测试类（489 用例，含属性校验、10 层过滤器链集成、JDK 21+ 真实虚拟线程压测与全域对抗安全回归），配套 `ateng-boot-sample-web` 拆分胖控制器并全量实测通过。

### 妥协与迁移注意事项
1. **`X-XSS-Protection` 默认值更新**：默认响应头由已废弃的 `"1; mode=block"` 升级为 OWASP 2024+ 基线 `"0"`，若旧合规扫描器强制要求旧值可通过 `ateng.boot.web.security-headers.xss-protection` 显式覆写；
2. **`GET /pre-stop` 默认变为只读与来源 IP 守卫**：默认仅允许本机环回（`127.0.0.1` / `::1`）访问且 `GET` 仅返回状态快照（`POST` 触发排空）；若 K8s 仍依赖 `httpGet` 触发排空且非环回探活，需显式配置 `ateng.boot.web.shutdown.allow-get-trigger=true` 与 `allowed-ips`（并建议配合 `token`）；
3. **限流键引入 HTTP Method 隔离**：默认限流键升级为 `rate_limit:<type>:<METHOD>:<pattern>...`（消除同路径不同动词串桶）；运维手工调用 `RateLimiterStore#reset(key)` / `getAvailablePermits(key, ...)` 时需同步使用新键格式，跨路由共享场景可显式声明 `@RateLimiter(globalScope = true)`；
4. **未知 `appId` 与算法覆盖收紧**：`DefaultSignKeyProvider` / `DefaultApiCryptoKeyProvider` 对显式传入的未知 `appId` 严格拒绝（不再静默回退默认单应用密钥）；`ApiCryptoFilter` 默认 `allow-client-algorithm-override=false`，动态切换算法需在服务端注解或开启该配置项显式授权。
