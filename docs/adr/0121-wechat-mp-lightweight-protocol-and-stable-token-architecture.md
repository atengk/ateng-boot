# ADR-0121: 轻量零重依赖微信小程序协议底座 ateng-boot-wechat-mp（动静隔离注册表、双层令牌解耦与 CAS 防风暴）架构决策

- **状态 (Status)**: `Accepted`（设计与孵化跟踪 GitHub Issue [`#1285`](https://github.com/atengk/ateng-boot/issues/1285)）
- **日期 (Date)**: `2026-12-24`
- **作者 (Author)**: `Ateng`
- **关联模块 (Modules)**: `ateng-boot-wechat-mp`、`ateng-boot-core`、`ateng-boot-bom`、`ateng-boot-samples/ateng-boot-sample-wechat-mp`
- **演进溯源 (Relates to)**: 继承并践行 [ADR-0003](./0003-dependency-management-via-bom-import.md)（BOM 统管）、[ADR-0006](./0006-dependency-baseline-and-upgrade-strategy.md)（JDK 17 编译基线）、[ADR-0011](./0011-zero-bloat-and-co-located-utilities.md)（纯原生零膨胀）、[ADR-0012](./0012-lifecycle-separated-data-security.md)（内存真明文与展示脱敏分离）、[ADR-0029](./0029-virtual-threads-and-adaptive-async-runtime.md)（`ReentrantLock` 防虚拟线程 Pinning）、[ADR-0060](./0060-distributed-enum-contract-and-web-dictionary-architecture.md)（`IBaseEnum` 强类型枚举契约）、[ADR-0114](./0114-social-native-restclient-providers-and-non-auto-issue-architecture.md)（纯 Spring 6 `RestClient` 驱动边界）及 [ADR-0120](./0120-i18n-dynamic-hierarchical-message-source-and-invalidation-architecture.md)（可选 `StringRedisTemplate` Fail-Open 降级与防自回环集群广播范式）。

---

## 1. 背景与痛点 (Context & Problem Statement)

在企业级应用与多租户 SaaS 后端对接微信小程序时，服务端需要稳定承接多应用动态配置、`stable_token` 分布式缓存刷新、`jscode2session` 登录换码、新版 `getPhoneNumber` 手机号换取、无限制小程序码生成与轻量订阅消息推送等高频协议能力。既有架构存在以下结构性缺口：

1. `ateng-boot-social` 专注标准 Web OAuth2 / OIDC 重定向授权体系，不宜强行纳入 `stable_token` 生命周期管理、手机号换取、小程序码二进制流与订阅消息等微信专有服务端接口；
2. 社区重型第三方微信 SDK 普遍携带大量传递依赖（Apache HttpClient、Guava、历史 XML/加密库），且对多租户动态加密配置按需加载、跨节点热驱逐、JDK 21+ 虚拟线程锁安全与防默认应用串号回退支持不足；
3. 框架缺少基于 Spring 6 `RestClient` 与 JDK 17 `java.net.http.HttpClient` 纯原生构建、可独立按需引入且与 `ateng-boot` 异常体系、配置量纲、脱敏规范和可选 Redis 降级完全一致的微信小程序纯技术协议 Starter。

为此，决定孵化独立按需 Starter **`ateng-boot-wechat-mp`**（包名 `io.github.atengk.boot.wechat.mp`，配置前缀 `ateng.boot.wechat.mp`，独占 `WechatMpResultCode` **`70001 ~ 70999`**）。

---

## 2. 决策内容与落地设计 (Decision & Architecture)

```mermaid
flowchart LR
    CALLER["业务服务"] --> FACADE["WechatMpTemplate (对称门面与受管逃生舱)"]
    FACADE --> REG["WechatMpConfigRegistry (动静隔离注册表)"]
    REG --> YAML["静态 YAML apps (appId 启动唯一校验)"]
    REG --> SPI["WechatMpConfigProvider SPI (LRU+TTL 正负缓存)"]
    REG -->|"可选 Pub/Sub (nodeId 防自回环)"| EVICT["WechatMpConfigEvictedEvent 集群驱逐广播"]
    FACADE --> TP["WechatMpAccessTokenProvider (分片 ReentrantLock 单飞与 CAS 重刷)"]
    TP --> COOLDOWN["force_refresh 30s 独立冷却防配额打爆"]
    TP --> TS["WechatMpAccessTokenStore (内存 / StringRedisTemplate Fail-Open 降级)"]
    FACADE --> HTTP["WechatMpHttpClient (JDK 17 HttpClient Redirect.NEVER)"]
    HTTP --> WX["微信开放接口 (stable_token / code2Session / phone / qrcode / subscribe)"]
    FACADE -.->|"可选类隔离"| METRICS["低基数 Micrometer 指标"]
```

### 核心架构支柱与真实权衡 (Design & Trade-offs)

1. **按需独立 Starter 定位、纯 JDK 17 传输内核与强类型量纲契约**：
   - **模块与依赖边界**：仅纳入根 `pom.xml` 与 `ateng-boot-bom/pom.xml`，不纳入 `ateng-boot-all`（维持核心骨干聚合包精简定位）。强依赖仅保留 `ateng-boot-core`、`spring-boot-autoconfigure` 与 `spring-web`；`spring-data-redis`、`micrometer-core`、`ateng-boot-web`、`spring-boot-configuration-processor` 与 `lombok` 全部声明为 `<optional>true</optional>`，严禁引入第三方微信 SDK、Guava 或 Apache HttpClient 等重型传递依赖。
   - **强类型配置量纲**：时间、超时与 TTL 字段强制使用 `java.time.Duration`（`connectTimeout=5s`、`readTimeout=10s`、`token.refreshAhead=5m`、`token.lockTimeout=15s`、`token.lockWait=3s`、`token.forceRefreshCooldown=30s`、`token.redisFailureCooldown=5s`、`registry.dynamicCacheTtl=5m`、`registry.negativeCacheTtl=30s`），响应体积阈值强制使用 `org.springframework.util.unit.DataSize`（`qrcode.maxResponseSize=2MB`），子配置对象统一标注 `@NestedConfigurationProperty`。
   - **纯 JDK 17 传输内核与代理**：HTTP 执行器固定采用 `java.net.http.HttpClient`（强制 `HttpClient.Redirect.NEVER`）结合 Spring 6 `JdkClientHttpRequestFactory`，遇到任何 `3xx` 响应立即抛出 `HTTP_INVOCATION_FAILED` 且严禁输出 `Location` 头；`ateng.boot.wechat.mp.proxy` 支持 `enabled`（默认 `false`）、`host`、`port` 及可选 `username`/`password`（经 JDK `Authenticator` 支持企业 HTTP 正向代理 Basic 鉴权，不支持 SOCKS，`toString()` 屏蔽密码）。
   - **基址合法性与生产启动守卫**：全环境校验 `apiBaseUrl` 仅允许 `http`/`https` 协议、禁止 `userinfo` 以及 Query/Fragment 并自动归一化尾部斜杠；当激活 `prod` Profile 且 `apiBaseUrl` 非 `https://` 且未显式开启 `allowInsecureBaseUrlInProd=true` 时，启动期立即 Fail-Fast 阻断启动。

2. **零歧义三段式多应用路由、动静隔离缓存与跨节点集群驱逐**：
   - **三段式路由防串号契约**：
     1. 显式传入非空 `appKey` 时，无论 `fallbackToDefault` 取值如何，均严格精确查找；未命中抛 `APP_NOT_FOUND`，已停用抛 `APP_DISABLED`，绝不静默回退至默认应用；
     2. 单参默认应用便捷重载（如 `code2Session(jsCode)`）明确表达路由至默认应用语义，只要配置了 `defaultAppKey` 即直接生效，不受 `fallbackToDefault` 阻断；
     3. `fallbackToDefault`（默认 `false`）仅控制调用双参方法但传入 `null` 或空白 `appKey` 时是否允许兜底路由至 `defaultAppKey`（关闭时 Fail-Closed 直接阻断）。
   - **动静隔离与标识唯一性**：动态 `WechatMpConfigProvider` 优先查询，未命中再回退静态 YAML `apps`；启动期若静态 YAML 中存在多个 `appKey` 指向同一 `appId`，立即抛出 `CONFIG_INVALID` 阻断启动（杜绝 `resolveAppConfigByAppId` 二义性与同 `appId` 密钥冲突）。动态配置启用纯 JDK 有界 LRU+TTL 正缓存（默认容量 `1024`、`5m`）、独立短 TTL 负缓存（默认 `30s`）与按 `appKey` Single-Flight `ReentrantLock` 防穿透；`evictAll()` 仅清空动态缓存与负缓存而保留静态 YAML。运行期补齐对称 `register(WechatMpAppConfig)` 与 `unregister(String appKey)`。`WechatMpAppConfig` 前置校验 `appKey`/`appId`/`appSecret` 非空，且 `appKey`/`appId` 严禁包含空白、控制字符或冒号 `:`（防止破坏 Redis 键结构与日志注入，不硬编码 `wx` 前缀以便兼容离线测试桩）。
   - **级联与集群驱逐**：`evict(appKey)` 与 `evictByAppId(appId)` 默认同步失效对应 `appId` 的本地及 Redis 访问令牌（同时提供 `evict(String appKey, boolean evictAccessToken)` 重载供按需保留令牌），同步清理 `appKey`/`appId` 双向缓存索引并发布零凭据 `WechatMpConfigEvictedEvent`；当容器存在可选 `StringRedisTemplate` 时，默认装配基于 Redis Pub/Sub 的集群驱逐广播（携带 `IdUtil.fastSimpleUUID()` 生成的 `nodeId` 过滤自回环，支持配置开关关闭），确保多节点集群同步失效本地配置缓存。

3. **访问令牌供给与底层存储双层解耦契约**：
   - 将令牌体系拆分为职责正交的两层 SPI：高阶 **`WechatMpAccessTokenProvider`**（`getAccessToken`、`refreshIfMatches`、`invalidate`，默认实现 `DefaultWechatMpAccessTokenProvider` 编排分片 `ReentrantLock` 单飞、`stable_token` HTTP 拉取与冷却防线）以及底层 **`WechatMpAccessTokenStore`**（纯 KV 存取、分布式刷新互斥锁与冷却键原语，内置 `InMemoryWechatMpAccessTokenStore` 与基于 `StringRedisTemplate` 的 `RedisWechatMpAccessTokenStore`）。
   - **权衡考量**：相比将 HTTP 拉取与缓存存储揉入单个 `*Store` 接口，双层拆解既对齐全仓 `*Store` 命名纯度，又让“对接企业统一微信中控服务（直接替换 Provider）”与“仅替换存储介质（替换 Store）”两类扩展彼此解耦、互不掣肘。

4. **`stable_token` CAS 防风暴重刷、临期 TTL 钳制与 Redis Fail-Open 降级**：
   - 默认对接微信官方推荐的 `POST /cgi-bin/stable_token`（支持按需切回 `GET /cgi-bin/token`），本地采用按 `appId` 分片 `ReentrantLock` 实现虚拟线程友好单飞防击穿。
   - **CAS 代际比对与强刷冷却**：业务接口命中 `40001`/`40014`/`42001` 自动重试（严格上限 1 次）时，强制携带失败调用所用的 `failedToken` 执行 `refreshIfMatches(config, failedToken)`；持锁 Double-Check 若当前缓存令牌已更新且不等于 `failedToken`，直接复用新令牌而不再触发 `force_refresh=true`。针对微信每日最多 20 次 `force_refresh=true` 的硬配额限制，Redis 侧主令牌键 `{keyPrefix}{appId}` 保持纯 String 便于运维核查，另设独立短键 `{keyPrefix}cooldown:{appId}`（`SET NX PX`，默认 `30s`；单机模式使用本地时间戳等价实现）实施跨节点原子冷却，冷却期内降级为普通 `force_refresh=false` 拉取。
   - **临期 TTL 钳制**：微信返回 `expires_in <= refreshAhead` 时（含短寿命测试令牌），不放弃缓存而是将有效写入 TTL 钳制为 `max(1s, expiresIn / 2)`（仅 `expiresIn <= 0` 抛 `ACCESS_TOKEN_FETCH_FAILED`），防止窗口期内退化为无缓存风暴。
   - **分布式锁与超时分流**：Redis 刷新互斥锁采用 `SET NX PX` 唯一随机令牌与 Lua 脚本原子比对释锁。等待超过 `lockWait` 且仍无有效缓存时按模式分流：当 `useStableToken=true` 且非强刷时（`stable_token(force_refresh=false)` 天然幂等不踢旧令牌），允许兜底直连拉取一次并回写缓存；若为 `forceRefresh=true` 或旧版 `/cgi-bin/token`（会立即令旧令牌失效），直接抛出 `ACCESS_TOKEN_FETCH_FAILED` 防止并发互踢。
   - **Redis Fail-Open 冷却降级**：运行期 Redis 读写或加锁发生故障时，记录脱敏告警并启用带冷却窗口（默认 `5s`）的 Fail-Open 降级，平滑切换至本地分片 `ReentrantLock` 内存单飞缓存，避免缓存抖动中断全站小程序登录与核心链路。

5. **核心业务契约、受管逃生舱安全护栏与内存真明文/零泄密防线**：
   - **四大高频协议与强类型枚举**：一等公民覆盖 `code2Session`、`getPhoneNumber`、`getUnlimitedQrCode` 与 `sendSubscribeMessage`，配套实现 `IBaseEnum<String>` 的 `WechatMpEnvVersion`（`RELEASE`/`TRIAL`/`DEVELOP`）与 `WechatMpMiniprogramState`（`DEVELOPER`/`TRIAL`/`FORMAL`）。
   - **小程序码前置防卫与响应双嗅探**：`WechatMpQrCodeRequest` 校验 `scene`（`1~32` 可见合法字符）、`width`（`280~1280`）、`page`（非空禁止 `/` 开头或包含 `?`）及 `RgbColor(0~255)`；响应体先按 `qrcode.maxResponseSize` 有界流式读取（触顶立即中止防 OOM），再基于 `Content-Type` 为 JSON/Text 或首非空白字节为 `'{'` 进行双嗅探解析，发现非零 `errcode` 即转译 `WechatMpException`（遇 `40001`/`40014`/`42001` 自动执行 1 次 CAS 重试）；`WechatMpQrCodeResult` 提供 `toBase64()`/`toDataUri()`，其 `toString()` 仅输出 `contentType` 与字节长度。
   - **订阅消息便捷载体**：`WechatMpSubscribeMessageRequest` 对外提供 `Map<String, String> data` 与链式 `addData(key, value)`，序列化时自动封装为微信协议要求的 `{"key": {"value": "..."}}` 结构。
   - **受管通用调用逃生舱**：在 `WechatMpTemplate` 中补充 `postJsonWithAccessToken` 与 `getWithAccessToken`，统一复用多应用路由、令牌注入、单次 CAS 重试、禁 3xx 与错误码转译，并前置强制校验 `path` 必须以 `/` 开头、严禁绝对 URL（`://`）、路径穿越（`..`）及调用方手动传入 `access_token` Query 参数，杜绝借逃生舱引发 SSRF 或凭据外泄。
   - **内存真明文与脱敏底线**：严格遵循 [ADR-0012](./0012-lifecycle-separated-data-security.md)，`WechatMpSessionResult` 与 `WechatMpPhoneInfo` 内存中保留原始明文，但 `toString()` 分别强制掩码 `sessionKey`（`***`）和手机号（复用 Core `DesensitizeUtil.mobilePhone`）。当 `phone.verifyWatermarkAppId=true`（默认开启）时，响应缺失 `watermark`、`watermark.appid` 或与当前 `appId` 不一致均 Fail-Closed 抛出 `PHONE_NUMBER_FETCH_FAILED`。
   - **零泄密因果异常链与错码映射**：捕获 `ResourceAccessException`（其原始 message 常包含带 `secret`/`access_token` 的完整 URL）时，外层 `WechatMpException.message` 统一走脱敏摘要，并优先挂载底层不含敏感 URL 的真实网络根因（如 `ConnectException`/`HttpTimeoutException`）作为 `cause`，兼顾因果异常链保留与日志堆栈零泄密。`WechatMpResultCode`（`70001 ~ 70999`）将微信 `45009`/`45011`/`40243` 统一映射 `70012 RATE_LIMITED`，四大业务接口其余非零 `errcode` 归入各自专属业务错码，通用逃生舱归入 `70010 WECHAT_API_ERROR`。本期明确不包含旧版 `sessionKey` 的 `encryptedData` AES-CBC 解密及消息推送服务器加解密回调。

6. **模块内低基数可观测与跨模块演进边界**：
   - 通过 `@ConditionalOnClass(name = "io.micrometer.core.instrument.MeterRegistry")` 与 `@ConditionalOnBean(type = "io.micrometer.core.instrument.MeterRegistry")` 物理类加载隔离装配可选低基数 Micrometer 指标（标签严格收敛于 `operation`、`outcome`、`app_source(static|dynamic)`，严禁将 `appId`、`openId` 打入 Tag），配合零凭据 `WechatMpConfigEvictedEvent` 支撑观测与审计。
   - 保持本次孵化范围严格收敛于 `ateng-boot-wechat-mp`、根 `pom.xml`/`ateng-boot-bom` 与 1:1 沙箱 `ateng-boot-sample-wechat-mp`；跨模块 `ateng-boot-observability` 的 `WechatMpSafeHealthIndicator` 按正交单向依赖原则留待后续独立演进。

---

## 3. 后果与权衡 (Consequences & Trade-offs)

- **正向收益**：
  - 彻底摆脱重型第三方微信 SDK 传递依赖，开箱即具备虚拟线程安全、多租户防串号、跨节点热驱逐、`stable_token` CAS 防风暴与全链路凭据零泄漏防线；
  - 依托 `apiBaseUrl` 与纯 JDK `com.sun.net.httpserver.HttpServer` 可实现 100% 离线全契约验证，无需外网与真实密钥即可守卫全量边界。
- **妥协成本**：
  - 固定采用纯 JDK `java.net.http.HttpClient` 意味着正向代理仅支持 HTTP 代理与 Basic 鉴权，不支持 SOCKS 代理（如遇 SOCKS 需求可通过后续扩展请求工厂策略演化）；
  - 拆分 `WechatMpAccessTokenProvider` 与 `WechatMpAccessTokenStore` 略微增加核心抽象数量，但清晰分离了“中控协议供给”与“底层存储互斥”两类正交扩展面；
  - 独立的 Redis `force_refresh` 冷却键在强刷场景会多一次短 TTL 写入，但从机制上守住了微信每日 20 次 `force_refresh=true` 的硬配额边界，避免了并发互踢雪崩。
