# Webhook 企业级安全出站事件推送底座

`ateng-boot-webhook` 是基于 JDK 17、Spring Boot 3 与物理隔离 Apache HttpClient 5 纯原生构建的通用对外安全出站 Webhook 基础设施底座（严禁引入 `ateng-boot-http` 与 `spring-web`），提供标准化事件信封、双密钥零停机轮换 HMAC-SHA256 线缆加签与无状态对称验签、全链路 SSRF 纵深防线与连接期 IP Pinning、单次物理投递与预序列化原文无损重放、抖动指数退避计算与死信回调 SPI、有界并发扇出及可选低基数 Micrometer 指标，并严格与业务持久化及定时调度载体解耦。

## Language

**WebhookTemplate**:
Webhook 安全出站基础设施对外唯一无状态编程主操作门面，对称提供单次投递（`deliver` / `deliverOrThrow`）、受管异步与事务提交后投递（`deliverAsync` / `deliverAfterCommit`）、并发扇出（`deliverBatch`）、订阅端点入驻预检（`validateEndpoint`）、高熵密钥生成（`generateSecret`）、双密钥线缆签名（`sign`）及无状态对称验签（`verify` / `verifyOrThrow`）。
_Avoid_: WebhookService, WebhookClient, WebhookManager, WebhookUtil, CallbackTemplate

**WebhookEndpoint**:
不可变订阅端点配置值对象，封装目标回调 URL、双密钥凭据 `WebhookSecret`、可选端点业务标识、合规自定义出站请求头与单端点读取超时覆写，并在 `toString()` 中强制掩码 URL 凭据/查询参数与屏蔽签名密钥。
_Avoid_: WebhookSubscriber, CallbackTarget, HookDestination

**WebhookSecret**:
不可变双密钥轮换签名凭据载体，同时承载当前主签名密钥（输出 `v1`）与可选过渡副密钥（输出 `v0`），在 `toString()` 中严格遮蔽明文以防日志外泄。
_Avoid_: SecretPair, SigningKeys, WebhookCredential

**WebhookEventEnvelope**:
标准化对外业务事件信封，清晰封装跨重试恒定的事件级幂等标识 `eventId`、事件类型 `eventType`、ISO-8601 UTC 时间戳、仅显式指定的 `tenantId`、`apiVersion`、强类型载荷 `data` 与扩展元数据。
_Avoid_: WebhookPayload, EventBody, HookMessage

**WebhookDeliveryRequest**:
不可变双态投递请求载体，同时兼容强类型事件信封与已持久化预序列化 `rawPayload` 字节/文本无损重放，并携带当前重试序号 `attempt`、尝试上限 `maxAttempts`、单次覆盖请求头与单次读取超时。
_Avoid_: SendCommand, ReplayParam, DeliveryTask

**WebhookDeliveryResult**:
不可变单次物理投递结构化回执模型，完整表征事件标识 `eventId`、单次尝试标识 `deliveryId`、终态 `WebhookDeliveryStatus`、失败分类 `WebhookFailureCategory`、HTTP 状态码、建议下次退避延迟、截断响应片段、实际建连 IP、耗时及保留因果链。
_Avoid_: DeliveryResponse, HookReceipt, SendOutcome

**WebhookDeliveryStatus**:
单次物理投递终态枚举（`SUCCESS` / `RETRYABLE_FAILURE` / `DEAD_LETTERED`，实现 `IBaseEnum<String>`），用于界定投递成功、待外部补偿重试或已进入死信终态。
_Avoid_: HookStatus, SendState, DeliveryPhase

**WebhookFailureCategory**:
投递失败细粒度分类枚举（`NONE` / `CLIENT_ERROR` / `SERVER_ERROR` / `RATE_LIMITED` / `REDIRECT_BLOCKED` / `SECURITY_BLOCKED` / `TIMEOUT` / `NETWORK_ERROR` / `TLS_ERROR`，实现 `IBaseEnum<String>`）。
_Avoid_: FailureType, ErrorKind, RejectReason

**WebhookSignatureHeaders**:
标准化出站线缆签名请求头集合，包含 `X-Webhook-Id`、`X-Webhook-Delivery-Id`、Unix 秒级 `X-Webhook-Timestamp` 及双密钥轮换格式 `X-Webhook-Signature`（`t=<ts>,v1=<hex>[,v0=<hex>]`）。
_Avoid_: SignHeaders, WebhookAuthHeaders, WireHeaders

**WebhookVerifyResult**:
对入站 Webhook 签名执行无状态对称验签后的不可变结果记录，明确表征是否通过、失败原因 `WebhookVerifyFailureReason`、解析时间戳及命中的签名密钥版本（`v1` 或 `v0`）。
_Avoid_: VerifyResponse, CheckOutcome, SignatureValidation

**WebhookVerifyFailureReason**:
对称验签结果原因枚举（`NONE` / `HEADER_INVALID` / `TIMESTAMP_MISMATCH` / `TIMESTAMP_EXPIRED` / `SIGNATURE_MISMATCH` / `BODY_MISSING`，实现 `IBaseEnum<String>`）。
_Avoid_: VerifyErrorCode, SignFailReason, AuthRejectEnum

**WebhookBackoffCalculator**:
基于可注入 `Clock` 的抖动指数退避计算器与限流 `Retry-After` 解析器，支持默认指数增长、显式离散阶梯 `retry.schedule`、`WebhookJitterMode` 抖动及 RFC 7231 秒数与 HTTP-Date 硬钳位解析，对外暴露 `calculateDelay` 与 `nextRetryAt`。
_Avoid_: RetryTimer, DelayScheduler, BackoffHelper

**WebhookJitterMode**:
退避时延随机抖动模式枚举（`EQUAL` 默认半区间、`FULL` 全区间、`NONE` 无抖动，实现 `IBaseEnum<String>`）。
_Avoid_: RandomStrategy, JitterType, BackoffMode

**WebhookRetryPolicy**:
可重试判定函数式扩展 SPI，依据失败分类与 HTTP 状态码裁决本次失败应交由外部调度重试抑或立即转入死信终态。
_Avoid_: RetryDecider, FailureFilter, RetryRule

**WebhookDeliveryListener**:
单次物理投递完成回执非侵入式监听 SPI，支持多 Bean 按 `@Order` 顺序回调且单监听器异常严格隔离。
_Avoid_: DeliveryCallback, WebhookObserver, SendHook

**WebhookDeadLetter**:
投递落入 `DEAD_LETTERED` 终态时生成的不可变死信归档快照，携带与出站线缆签名一致的精确 `payloadJson`（支持原文无损重放）、脱敏目标 URL、失败分类与截断响应文本，且 `toString()` 零密钥。
_Avoid_: DeadMessage, FailedRecord, DlqEntity

**WebhookDeadLetterHandler**:
死信归档与告警处理 SPI，默认回退结构化告警日志兜底实现，便于宿主无缝接入数据库死信表、告警通道或死信队列。
_Avoid_: DlqConsumer, FailureFallbackHandler, DeadLetterService

**WebhookDeliveredEvent**:
单次物理投递完成后发布的零凭据 Spring 领域事件，仅承载已脱敏回执与时间戳，可由配置开关控制启停。
_Avoid_: DeliveryNoticeEvent, WebhookSentEvent

**WebhookDeadLetterEvent**:
投递进入死信终态时发布的零凭据 Spring 领域事件，仅承载脱敏死信快照与时间戳，方便解耦告警中心。
_Avoid_: DlqNoticeEvent, WebhookFailedEvent

**WebhookDnsResolver**:
引擎无关的出站域名解析 SPI，隔离业务安全校验逻辑与底层 HTTP 客户端解析实现，默认委托系统 DNS。
_Avoid_: HostLookupSpi, CustomDnsClient

**WebhookHostAddressValidator**:
物理网络地址 SSRF 安全校验 SPI，默认联动 Core `NetUtil` 阻断回环、私网、链路本地（含云元数据）、CGNAT 及混合保留地址。
_Avoid_: IpFilter, AddressGuard, SsrfChecker

**WebhookHttpClientCustomizer**:
面向物理隔离 Apache HttpClient 5 传输内核的高级逃生舱定制 SPI，允许按需微调协议细节而不破坏默认安全守卫。
_Avoid_: HttpBuilderHook, TransportAdapter

**WebhookResultCode**:
Webhook 安全出站领域专属强类型业务错误码枚举（实现 `IResultCode`），独占 `64001 ~ 64020` 号段，精确区分入参配置、密钥签名、URL/头/载荷拦截、SSRF、重定向阻断、验签失效、超时/网络/TLS 及批量超限错误。
_Avoid_: WebhookErrorCode, HookStatusCode, DeliveryErrorEnum
