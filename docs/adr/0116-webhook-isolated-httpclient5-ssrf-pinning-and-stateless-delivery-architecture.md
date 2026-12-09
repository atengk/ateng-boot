# ADR-0116: 企业级安全出站 Webhook 底座 ateng-boot-webhook 架构决策

- **状态 (Status)**: `Accepted`（设计与孵化跟踪 GitHub Issue [`#1219`](https://github.com/atengk/ateng-boot/issues/1219)，分阶段子工单 [`#1229`](https://github.com/atengk/ateng-boot/issues/1229) / [`#1230`](https://github.com/atengk/ateng-boot/issues/1230) / [`#1231`](https://github.com/atengk/ateng-boot/issues/1231) / [`#1232`](https://github.com/atengk/ateng-boot/issues/1232)）
- **日期 (Date)**: `2026-12-09`
- **作者 (Author)**: `Ateng`
- **关联模块 (Modules)**: `ateng-boot-webhook`、`ateng-boot-core`、`ateng-boot-bom`、`ateng-boot-samples/ateng-boot-sample-webhook`
- **演进溯源 (Relates to)**: 继承并践行 [ADR-0003](./0003-dependency-management-via-bom-import.md)（BOM 统管）、[ADR-0011](./0011-zero-bloat-and-co-located-utilities.md)（纯原生零膨胀）、[ADR-0025](./0025-core-module-expansion-and-future-proof-middleware-foundations.md) / [ADR-0029](./0029-virtual-threads-and-adaptive-async-runtime.md)（四维异步上下文与受管线程池防 Pinning）及 [ADR-0115](./0115-mfa-pure-jdk-totp-and-replay-guard-architecture.md)（`64001 ~ 64020` 号段无缝衔接）。

---

## 1. 背景与痛点 (Context & Problem Statement)

在多租户 SaaS、开放平台与异步业务事件推送场景中，宿主服务需要向客户自行配置的外部 HTTP(S) 端点安全、可观测、可补偿地发送 Webhook 回调，而既有框架能力存在结构性缺口与安全边界冲突：

1. **内部群机器人通知与微服务 HTTP 客户端存在职责碰撞**：
   - `ateng-boot-notification` 面向内部协同群机器人（企微/钉钉/飞书），采用毫秒级签名与单密钥告警网关模型，不具备标准化对外事件信封、双密钥平滑轮换、精细投递状态机与死信重放体系；
   - `ateng-boot-http` 面向内网微服务通信，会自动装配全局 `RestClient` 与内部上下文透传拦截器（`X-Trace-Id`/`X-Tenant-Id`/`X-User-Id`/`Sa-Same-Token`），且其 JDK 引擎降级路径无法在 TCP 连接期固定解析 IP（IP Pinning），难以完全消除 DNS Rebinding TOCTOU 窗口；
   - `ateng-boot-core` 的 `RetryUtil` 专职调用线程毫秒级阻塞重试，无法承接跨分钟乃至跨小时、由外部 DB/MQ/Job 驱动的异步补偿调度。
2. **自研外呼极易引入高危安全与稳定性漏洞**：未做 `3xx` 禁跟随、DNS 多记录混入云元数据/私网 IP 的原子阻断与 IP Pinning、`userinfo` 拒绝、百 MB 恶意响应流式硬截断、自定义保留头过滤或无早退常量时间验签，极易触发 SSRF 探测内网与云元数据、堆内存 OOM 或签名绕过。
3. **业务持久化高度异构**：不同业务系统的订阅表、租户隔离模型与重放调度载体差异显著，底座不能强绑定固定 ORM 实体表或定时任务表。

为此，孵化独立按需 Starter **`ateng-boot-webhook`**（不纳入 `ateng-boot-all`，由 `ateng-boot-bom` 统管），独占 `WebhookResultCode`（`64001 ~ 64020`）号段，围绕唯一无状态主门面 **`WebhookTemplate`** 提供工业级出站事件基础设施。

---

## 2. 决策内容与落地设计 (Decision & Architecture)

```mermaid
flowchart LR
    CALLER["宿主业务 / 补偿调度器"] --> FACADE["WebhookTemplate<br/>(deliver / Async / AfterCommit / Batch / verify / validateEndpoint)"]
    FACADE --> SIGN["WebhookJsonSerializer + WebhookSigner<br/>(单次 UTF-8 固化 · HMAC-SHA256 双密钥 v1/v0)"]
    FACADE --> POLICY["WebhookSecurityPolicy<br/>(HTTPS / 端口 / 三类正交白名单 / 禁 userinfo)"]
    FACADE --> TRANSPORT["WebhookHttpTransport<br/>(物理隔离 Apache HttpClient 5 · 禁 3xx · 16KB abort)"]
    TRANSPORT --> DNS["WebhookSafeApacheDnsResolver<br/>(NetUtil 全量校验 · Fail-Closed · IP Pinning)"]
    FACADE --> RETRY["WebhookRetryPolicy + WebhookBackoffCalculator<br/>(指数/阶梯/抖动 + 有界 Retry-After)"]
    FACADE --> SPI["WebhookDeliveryListener · WebhookDeadLetterHandler<br/>Spring Events · 可选低基数 WebhookMetrics"]
```

### 核心不可逆架构权衡 (Design & Trade-offs)

1. **物理隔离 Apache HttpClient 5 传输内核与连接期 IP Pinning（零 `ateng-boot-http` 与 `spring-web` 耦合）**
   - **决策**：`ateng-boot-webhook` 直接依托 `ateng-boot-core` 与 Spring Boot 托管的 `org.apache.httpcomponents.client5:httpclient5` 构建专属连接池与传输内核，声明并校验运行期零 `ateng-boot-http`、`spring-web` 依赖（`micrometer-core` 保持 `<optional>true</optional>` 且通过内部静态 `@Configuration` 类隔离类加载）。
   - **原理与权衡**：相比复写 `RestClient`/`HttpTemplate`，独立传输内核从根本上避免将全站内部追踪/鉴权拦截器及内部连接池与第三方不可信端点混用；通过 `WebhookSafeApacheDnsResolver` 桥接 Apache `DnsResolver` 与 Core `NetUtil.isInternalOrReservedAddress`，一旦多记录 DNS 结果中出现任一内网/保留地址即整批 Fail-Closed 拦截，并将核验通过的 IP 直接固定到底层 Socket 连接同时保留原域名 TLS SNI，彻底消除检测-建连间 DNS Rebinding TOCTOU 漏洞，且全程强制严格 TLS 校验证书与主机名（不提供关闭证书校验开关）。
2. **无状态单次物理投递、精细状态机与 `rawPayload` 原文无损重放边界**
   - **决策**：`WebhookTemplate` 聚焦单次物理尝试，不托管持久化表或跨小时内存延迟队列；通过 `WebhookDeliveryRequest` 同时接纳强类型 `WebhookEventEnvelope<T>` 与已持久化 `rawPayload` 字节/文本 + 原 `eventId` + `attempt`/`maxAttempts`，输出结构化回执 `WebhookDeliveryResult`（含 `nextRetryDelay`）与 `WebhookDeadLetter`（含精确 `payloadJson`）。
   - **原理与权衡**：由业务补偿调度器（DB/XXL-Job/SnailJob/MQ）持久化 `payloadJson` 与调度状态，借助 `WebhookBackoffCalculator` 获取建议下次尝试时刻；`2xx` 为 `SUCCESS`，`3xx`（`REDIRECT_BLOCKED`）、SSRF（`SECURITY_BLOCKED`）与非 `408`/`429` 之 `4xx` 首次即落入 `DEAD_LETTERED`，`408`/`429`/`5xx`/超时/网络/TLS 可由外部继续补偿直至耗尽 `maxAttempts` 触发 `WebhookDeadLetterHandler`；虽然将调度职责留给了调用方，但彻底解耦了 ORM 实体与存储中间件，适配所有持久化形态。
3. **双密钥零停机轮换线缆协议与 `eventId`/`deliveryId` 分离不变量**
   - **决策**：请求头锁定 `X-Webhook-Id`（跨重试不变的事件幂等键）、`X-Webhook-Delivery-Id`（每次物理尝试/重放唯一）、`X-Webhook-Timestamp`（Unix 10 位秒级）与 `X-Webhook-Signature`（`t=<ts>,v1=<primaryHex>[,v0=<secondaryHex>]`，待签原文 `<ts>.<webhookId>.<rawBody>`，首期锁定 `HMAC-SHA256` 小写十六进制）。
   - **原理与权衡**：`WebhookEventEnvelope` 内 `timestamp` 使用 ISO-8601 UTC 字符串，仅接收显式 `tenantId`（绝不从 `TenantContextHolder` 偷读）；JSON 序列化在 `deliver`/`deliverBatch` 入口单次固化精确 UTF-8 字节数组后再签名发送，彻底杜绝因字段排序或重复序列化造成的验签漂移；接收端 `verify`/`verifyOrThrow` 对 `v1`/`v0` 与全部候选密钥执行全量无早退常量时间比较（`HmacUtil.verifyHex`），防止时序侧信道；`deliverBatch` 对同信封同样只序列化一次，结合 Core `BatchSliceUtil` 与 `Semaphore` 执行有界并发与单端点故障隔离。
4. **正交 SSRF 三开关、三类无二义主机列表与出口代理边界**
   - **决策**：全局策略拆分正交开关 `require-https`（配例外 `http-allowed-hosts`）、`block-private-addresses`（配例外 `private-address-allowed-hosts`）、严格白名单 `allowed-hosts` 与端口白名单 `allowed-ports`，且严禁单次调用参数旁路全局 SSRF 策略；强制拒绝 `userinfo` URL、禁用 3xx 重定向跟随、按 `maxResponseBytes`（默认 `16KB`）增量读取响应并在触顶时立即 `httpPost.abort()` 中断底层流（二进制跳过解码）。
   - **代理与上下文边界**：开启企业正向代理（`proxy.enabled=true`）时仅豁免代理节点本身内网解析，仍对目标 URL 执行协议、端口、`userinfo`、字面量内网 IP 与白名单校验并启动告警要求代理网关配合 ACL；`deliverAsync` 与 `deliverAfterCommit` 通过 Core `AsyncContext` 与 `TransactionUtil` 透传的四维上下文严格限制于本进程日志链路与本地监听器/死信回调，物理上绝不写入出站 HTTP 请求头。

---

## 3. 后果与演进考量 (Consequences)

- **正向收益**：宿主微服务按需引入单一轻量 Starter 即可立即拥有工业级出站事件推送与对称验签能力，完全免于 `ateng-boot-http` 与 `spring-web` 传毒污染；全部安全防线、流式防爆、退避演算及并发扇出均可依托内存回环与 `MockWebServer` + `Clock` 完成 100% 离线确定性验证。
- **妥协与约束**：
  - 启用出口正向代理时，实际 TCP 建连与目标域名 DNS 解析由代理服务端发起，应用内 DNS Pinning 无法替代代理网关侧的内网出站 ACL 防火墙；
  - 首期仅签发 `HMAC-SHA256`（`v1`/`v0` 标签）；若后续扩展国密 `HMAC-SM3` 或 `HMAC-SHA512`，需通过独立版本标签向后兼容追加字段以保持存量接收端零破坏。
