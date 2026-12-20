# ateng-boot-webhook 企业级安全出站 Webhook Starter

> 基于 **JDK 17 + Spring Boot `3.3.13` + 物理隔离 Apache HttpClient 5** 纯原生构建的企业级对外 Webhook 出站基础设施底座。零 `ateng-boot-http` 与 `spring-web` 耦合，开箱提供 **标准化事件信封与双密钥轮换 HMAC-SHA256 对称签验**、**原子 DNS 解析与 TCP 连接期真 IP Pinning**、**禁 `3xx` 重定向与 `16KB` 流式恶意响应截断**、**无状态单次物理投递与 `rawPayload` 原文无损重放**、**抖动指数退避与有界 `Retry-After` 计算器**、**可重试/监听/死信 SPI 与零凭据领域事件**、**无内部头外泄的异步/事务后/并发扇出投递** 及 **可选低基数 Micrometer 指标**，全面适配生产级开放平台、SaaS 多租户事件通知与外部补偿调度体系。

---

## 0. 特性与公共 API 全景速查矩阵

| 特性分类 | 特性名称 | 核心门面 / 模型 / SPI | 关键配置项 (`ateng.boot.webhook.*`) | 关键 API 签名 / 核心行为 | 锚定验证源头 (`*Test` / Sample) |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **标准化事件信封** | 事件级幂等与显式租户信封 | `WebhookEventEnvelope<T>` | 无 | 封装 `eventId`（跨重试不变，`X-Webhook-Id`）、`eventType`、`timestamp`（ISO-8601 UTC）、显式 `tenantId`（绝不偷读 `TenantContextHolder`）、`apiVersion`、`data`、`metadata` | `WebhookTemplateDeliveryTest` / `WebhookDeliveryController` |
| **单次投递门面** | 非异常单次与严苛抛出投递 | `WebhookTemplate` / `WebhookDeliveryResult` | `user-agent`, `pool.*`, `retry.*` | `deliver(endpoint, envelope)` / `deliver(request)` / `deliverOrThrow(...)`（返回 `SUCCESS` / `RETRYABLE_FAILURE` / `DEAD_LETTERED`；失败转译保留 `cause`） | `WebhookTemplateDeliveryTest` / `WebhookDeliveryController#deliverOrderPaid` |
| **预序列化无损重放** | 持久化流水零反序列化重放 | `WebhookDeliveryRequest` | `security.max-payload-bytes` | `of(endpoint, envelope)` / `ofRaw(endpoint, eventId, eventType, rawPayload)`（保持精确字节与 `eventId` 恒定，每次重放生成新 `deliveryId`） | `WebhookTemplateDeliveryTest` / `WebhookRetryController#replay` |
| **高熵密钥生成** | 256-bit `whsec_` 随机密钥 | `WebhookTemplate` | 无 | `generateSecret()`（基于 `SecureRandom` 生成 `whsec_` 前缀 Base64URL 密钥） | `WebhookSignerTest` / `WebhookVerifyController#generateSecret` |
| **双密钥线缆签名** | 主副双密钥轮换 HMAC-SHA256 | `WebhookTemplate` / `WebhookSecret` / `WebhookSignatureHeaders` | `security.require-secret` | `sign(webhookId, deliveryId, rawBody, secret)`（固定待签原文 `<ts>.<webhookId>.<rawBody>`，输出 `t=<ts>,v1=<hex>[,v0=<hex>]`） | `WebhookSignerTest` / `WebhookVerifyController#signDual` |
| **对称无状态验签** | 防重放与全量常量时间验签 | `WebhookTemplate` / `WebhookVerifyResult` / `WebhookVerifyFailureReason` | `security.signature-tolerance` | `verify(rawBody, webhookId, timestampHeader, signatureHeader, candidateSecrets[, tolerance])` / `verifyOrThrow(...)`（全量扫描防时序侧信道） | `WebhookSignerTest` / `WebhookVerifyController#verify` |
| **订阅入驻预检** | 保存前合规与实时 DNS 预检 | `WebhookTemplate` / `WebhookSecurityPolicy` | `security.require-https`, `security.block-private-addresses`, `security.*-hosts`, `security.allowed-ports` | `validateEndpoint(endpoint)` / `validateEndpoint(endpoint, resolveDns)`（阻断明文 HTTP、`userinfo`、非法端口、未授权主机及私网 DNS 解析） | `WebhookSecurityHardeningTest` / `WebhookSecurityController#validateEndpoint` |
| **SSRF 与 IP Pinning** | 原子域名校验与流式中止内核 | `WebhookSafeApacheDnsResolver` / `WebhookHttpTransport` / `WebhookBlockedHostException` | `security.max-response-bytes`, `pool.*` | 联动 Core `NetUtil` 多记录 Fail-Closed；连接期 IP Pinning + 原域名 SNI；禁 `3xx` 自动跳转；响应读满 `16KB` 立即 `httpPost.abort()` | `WebhookSecurityHardeningTest` / `WebhookSecurityController` |
| **出口正向代理** | 企业出口代理与绕过清单 | `WebhookProperties.ProxyProperties` | `proxy.enabled`, `proxy.host`, `proxy.port`, `proxy.username`, `proxy.password`, `proxy.non-proxy-hosts` | 仅豁免代理节点自身内网拦截，目标地址仍做前置策略检验与日志提示 | `WebhookSecurityHardeningTest` |
| **抖动指数退避** | 退避计算器与有界 `Retry-After` | `WebhookBackoffCalculator` / `WebhookJitterMode` | `retry.max-attempts`, `retry.initial-delay`, `retry.multiplier`, `retry.max-delay`, `retry.max-retry-after-delay`, `retry.jitter-mode`, `retry.schedule` | `calculateDelay(attempt[, retryAfter])` / `parseRetryAfter(header[, now])` / `nextRetryAt(...)` / `getMaxAttempts()`（兼容秒数与 HTTP-Date，上限硬钳位，耗尽返回 `Optional.empty()`） | `WebhookBackoffCalculatorTest` / `WebhookRetryController#backoffPlan` |
| **异步与事务后投递** | 四维隔离受管异步与事务同步 | `WebhookTemplate` | 无 | `deliverAsync(endpoint, envelope)` / `deliverAsync(request)` / `deliverAfterCommit(...)`（四维上下文仅限本地日志/回调，绝不写入外部 HTTP 头；事务回滚零发包） | `WebhookGovernanceAndFanoutTest` / `WebhookDeliveryController#deliverAfterCommit` |
| **并发批量扇出** | 单次序列化多端点受控扇出 | `WebhookTemplate` | `batch.max-endpoints`, `batch.max-concurrency` | `deliverBatch(endpoints, envelope)`（单次序列化、超限抛 `64019`、`Semaphore` + `BatchSliceUtil` 控流、保序与单点故障隔离） | `WebhookGovernanceAndFanoutTest` / `WebhookDeliveryController#deliverBatch` |
| **重试与传输 SPI** | 可扩展判定与客户端定制接口 | `WebhookRetryPolicy` / `WebhookDnsResolver` / `WebhookHostAddressValidator` / `WebhookHttpClientCustomizer` | 无 | 自定义失败可重试裁决、域名解析器、IP 校验器与 Apache HttpClient 5 逃生舱定制（标配 `@ConditionalOnMissingBean`） | `AtengWebhookAutoConfigurationTest` / `SampleWebhookConfig` |
| **回执、死信与事件** |  Ordered 监听、死信快照与领域事件 | `WebhookDeliveryListener` / `WebhookDeadLetterHandler` / `WebhookDeadLetter` / `WebhookDeliveredEvent` / `WebhookDeadLetterEvent` | `events.enabled` | 多 Bean `@Order` 回调且单点异常隔离；死信附带 `payloadJson` 与脱敏 URL；默认日志兜底，领域事件零密钥 | `WebhookGovernanceAndFanoutTest` / `SampleWebhookAuditStore` |
| **低基数度量与错误码** | 可选 Micrometer 指标与专属号段 | `WebhookMetricsRecorder` / `WebhookMetrics` / `WebhookResultCode` | `metrics.enabled` | 注册 `ateng.webhook.deliveries`（Counter）与 `ateng.webhook.delivery.duration`（Timer），Tag 仅限 `status`、`failure_category`；号段 `64001 ~ 64020` | `AtengWebhookAutoConfigurationTest` |

---

## 1. 模块定位与快速起步

`ateng-boot-webhook` 聚焦解决微服务向外部客户回调通知时的核心痛点：彻底摆脱内网 `HttpTemplate` 带来的全局内部头泄漏和 DNS Rebinding TOCTOU 风险，消除缺少 3xx 重定向阻断与超大响应 OOM 带来的生产隐患，并以零数据库实体绑定方式无缝融入任意补偿调度架构。模块故意不纳入 `ateng-boot-all`，供需要开放平台事件出站能力的服务按需独立接入。

### Maven 依赖引入

**方式一：已导入 `ateng-boot-bom`（推荐，免写版本号）**

```xml
<dependency>
    <groupId>io.github.atengk</groupId>
    <artifactId>ateng-boot-webhook</artifactId>
</dependency>
```

**方式二：独立引入（显式声明当前稳定版本号）**

```xml
<dependency>
    <groupId>io.github.atengk</groupId>
    <artifactId>ateng-boot-webhook</artifactId>
    <version>1.2.1</version>
</dependency>
```

> **可选扩展依赖说明**：若容器引入了 Spring Boot Actuator 与 `io.micrometer:micrometer-core`（提供 `MeterRegistry`），模块将自动装配低基数指标记录器 `WebhookMetrics`；未引入 `micrometer-core` 时保持零类加载异常与零额外依赖传递。运行期绝对不依赖 `ateng-boot-http` 与 `spring-web`。

### 60 秒最小起步（1:1 提取自 Sample）

```yaml
ateng:
  boot:
    webhook:
      enabled: true
      pool:
        connect-timeout: 3s
        read-timeout: 5s
      security:
        require-https: true
        block-private-addresses: true
```

```java
@RestController
@RequestMapping("/sample/webhook/delivery")
@RequiredArgsConstructor
public class WebhookDeliveryController {

    private final WebhookTemplate webhookTemplate;

    @PostMapping("/order-paid")
    public Result<WebhookDeliveryVO> deliverOrderPaid(@Valid @RequestBody OrderPaidDeliveryRequest request) {
        WebhookEndpoint endpoint = WebhookEndpoint.builder()
                .endpointId("ep-order-gateway")
                .url(request.getTargetUrl())
                .secret(request.getSecret())
                .customHeader("Authorization", "Bearer " + request.getPartnerAuthToken())
                .build();

        WebhookEventEnvelope<Map<String, Object>> envelope = WebhookEventEnvelope.<Map<String, Object>>builder()
                .eventType("order.paid")
                .tenantId(request.getTenantId())
                .apiVersion("2026-12-01")
                .data(Map.of("orderNo", request.getOrderNo(), "amountFen", request.getAmountFen()))
                .build();

        WebhookDeliveryResult result = webhookTemplate.deliver(endpoint, envelope);
        return Result.success(WebhookDeliveryVO.from(result));
    }
}
```

---

## 2. 核心架构与设计不变量

```mermaid
flowchart TB
    APP["宿主业务 Service / 补偿调度器"] --> FACADE["WebhookTemplate（无状态主门面）"]

    subgraph WIRE["协议与密码学层"]
        SER["WebhookJsonSerializer<br/>单次固化精确 UTF-8 JSON 字节"]
        SIGN["WebhookSigner<br/>HMAC-SHA256 · 双密钥 v1/v0 · 常量时间验签"]
        HDR["WebhookHeaderValidator<br/>拦截保留头 / 内部上下文头 / CRLF"]
    end

    subgraph TRANSPORT["物理隔离传输与 SSRF 纵深防线"]
        POL["WebhookSecurityPolicy<br/>HTTPS · 端口 · 三类正交主机列表 · 禁 userinfo"]
        DNS["WebhookSafeApacheDnsResolver<br/>NetUtil 全记录 Fail-Closed · IP Pinning"]
        HC["Apache HttpClient 5 专属连接池<br/>严格 TLS · 禁 3xx · 16KB 流式 abort"]
    end

    subgraph GOVERNANCE["补偿、扩展与可观测治理"]
        RETRY["WebhookRetryPolicy + WebhookBackoffCalculator"]
        SPI["Ordered Listeners · WebhookDeadLetterHandler<br/>Spring 零凭据事件 · WebhookMetrics"]
    end

    FACADE --> WIRE
    WIRE --> TRANSPORT
    TRANSPORT --> GOVERNANCE
```

### 核心设计不变量

1. **物理连接池与依赖双重隔离**：独占 Apache HttpClient 5 实例与独立池化连接管理器，与微服务内部调用的 `ateng-boot-http` / `RestClient` 物理隔离，运行期零 `spring-web` 污染。
2. **签名载荷单次固化**：先序列化得到不可变 `byte[]`，再同时用于 HMAC 签名计算与 HTTP 请求体发出，彻底消除因多次 JSON 序列化排序差异导致的验签失败。
3. **事件幂等键与尝试标识正交分离**：`eventId`（`X-Webhook-Id`）跨重试保持一致供接收端幂等去重；`deliveryId`（`X-Webhook-Delivery-Id`）每次物理请求及原文重放重新生成便于单次排障。
4. **内部四维上下文绝不越界**：`TenantId`、`UserId`、`traceId` 与 `Sa-Same-Token` 永远禁止进入出站 HTTP 请求头，仅允许在 `deliverAsync` / `deliverAfterCommit` 本进程线程日志与本地 SPI 回调中还原感知；信封内的 `tenantId` 只接收显式传入。
5. **所有数据结构 `toString()` 零明文凭据**：`WebhookSecret`、`WebhookEndpoint`、`WebhookDeliveryRequest`、`WebhookDeliveryResult`、`WebhookDeadLetter` 与领域事件均强制掩码密码、密钥、URL `userinfo` 与查询参数。

---

## 3. 标准化事件信封、双密钥轮换签名与对称验签

### 3.1 事件信封契约与 `whsec_` 高熵密钥生成

#### 专属 YAML 配置

```yaml
ateng:
  boot:
    webhook:
      security:
        require-secret: true          # 强制端点配置主签名密钥（兼容旧无签端点可显式设为 false）
        max-payload-bytes: 1MB        # 出站 UTF-8 JSON 字节硬上限
```

#### 实战业务示例（提取自 Sample）

```java
// 1. 为租户生成 256-bit whsec_ 高熵随机密钥
String newSecret = webhookTemplate.generateSecret();

// 2. 构建标准化事件信封（显式指定 tenantId 与 ISO-8601 UTC 时间戳）
WebhookEventEnvelope<Map<String, Object>> envelope = WebhookEventEnvelope.<Map<String, Object>>builder()
        .eventType("order.paid")
        .tenantId(request.getTenantId())
        .apiVersion("2026-12-01")
        .data(Map.of("orderNo", request.getOrderNo(), "amountFen", request.getAmountFen(), "currency", "CNY"))
        .metadata(Map.of("source", "checkout-service"))
        .build();
```

#### 机制与边界说明

- `WebhookEventEnvelope.timestamp` 序列化固定输出标准 ISO-8601 UTC 字符串，便于跨语言对接方统一解析；
- 若调用方未设置 `tenantId`，该字段序列化自动省略且**绝不会**隐式读取 `TenantContextHolder`；
- 载荷大小超出 `security.max-payload-bytes`（默认 `1MB`）或在 `require-secret=true` 时缺少主密钥，均在发包前立即 Fail-Fast 抛出语义化 `BusinessException`。

### 3.2 双密钥零停机轮换与无状态对称验签

#### 专属 YAML 配置

```yaml
ateng:
  boot:
    webhook:
      security:
        signature-tolerance: 5m       # 防重放与未来时钟偏移允许窗口（设 0s 可跳过时间窗检查）
```

#### 实战业务示例（提取自 Sample `WebhookVerifyController` / `WebhookScenarioService`）

```java
// 1. 密钥轮换过渡期：同时配置新主密钥（v1）与旧副密钥（v0）执行加签
WebhookSecret rotatedSecret = WebhookSecret.of(request.getPrimarySecret(), request.getSecondarySecret());
WebhookSignatureHeaders signed = webhookTemplate.sign(
        request.getEventId(), IdUtil.fastSimpleUUID(), request.getPayloadJson(), rotatedSecret);
// signed.signatureHeader() 形如：t=1765276800,v1=<hex64>,v0=<hex64>

// 2. 接收端无状态对称验签：支持新旧双密钥平滑验证
WebhookVerifyResult probe = webhookTemplate.verify(
        request.getRawBody(),
        request.getWebhookId(),
        request.getTimestampHeader(),
        request.getSignatureHeader(),
        List.of(currentPrimarySecret, previousSecondarySecret)
);
// 失败即阻断模式（抛出 64009 ~ 64012 业务异常）
WebhookVerifyResult verified = webhookTemplate.verifyOrThrow(
        request.getRawBody(),
        request.getWebhookId(),
        request.getTimestampHeader(),
        request.getSignatureHeader(),
        request.getCandidateSecrets(),
        Duration.ofMinutes(5)
);
```

#### 机制与边界说明

- 线缆待签原文锁定为 `<unixSeconds>.<webhookId>.<rawBody>`，摘要算法为 `HMAC-SHA256` 小写十六进制（复用 Core `HmacUtil`）；
- `verify` 强制验证 `X-Webhook-Timestamp` 与签名头内的 `t=<ts>` 完全等价，并对所有候选密钥及 `v1`/`v0` 标签执行无早退恒定时间比对，命中后返回 `matchedVersion`（`"v1"` 或 `"v0"`）；
- 自定义出站请求头若尝试覆写 `X-Webhook-*`、`Host`、`Content-Type`、`Content-Length`、`Transfer-Encoding` 或注入 `X-Trace-Id`/`X-Tenant-Id`/`X-User-Id`/`Sa-Same-Token` 及控制字符（CR/LF），立即抛出 `64005`（`HEADER_FORBIDDEN`），但允许租户合规携带 `Authorization`、`X-Api-Key` 等业务鉴权头。

---

## 4. 物理隔离传输内核与 SSRF 纵深安全防线

### 4.1 订阅入驻安全预检与正交三类主机列表

#### 专属 YAML 配置

```yaml
ateng:
  boot:
    webhook:
      security:
        require-https: true                  # 生产默认强制 HTTPS
        block-private-addresses: true        # 默认拦截回环、RFC1918 私网、云元数据与保留地址
        allowed-hosts: []                    # 严格目标白名单（支持精确域名与 .suffix 后缀；为空不限公网）
        http-allowed-hosts: []               # 仅例外放行明文 HTTP（不绕过私网 IP 阻断）
        private-address-allowed-hosts: []    # 仅例外放行私有地址（供内网私有化部署或本地联调）
        allowed-ports: []                    # 可选端口白名单（为空允许全部 1~65535 合法端口）
```

#### 实战业务示例（提取自 Sample `WebhookSecurityController` / `WebhookScenarioService`）

```java
// 租户在控制台保存 Webhook 回调地址前执行入驻预检（开启实时 DNS 安全校验）
WebhookEndpoint endpoint = WebhookEndpoint.builder()
        .endpointId("ep-onboarding-check")
        .url(request.getUrl())
        .secret(request.getSecret())
        .build();
// 若 URL 含 userinfo、非法端口、未授权明文 HTTP 或解析出内网/云元数据 IP，立即抛出 BusinessException(64007)
webhookTemplate.validateEndpoint(endpoint, true);
```

#### 机制与边界说明

- 三类主机列表与三开关完全正交：`http-allowed-hosts` 仅放行 HTTP 协议而依然阻断私网 IP，`private-address-allowed-hosts` 仅放行解析至私网地址而不放行未授权公网主机；
- 禁止通过单次投递参数覆盖或旁路全局 SSRF 策略；一旦在入驻预检或运行期投递发现多记录 DNS 混入任一私网/云元数据 IP，整批 Fail-Closed 阻断并返回 `WebhookFailureCategory.SECURITY_BLOCKED`。

### 4.2 连接期真 IP Pinning、禁 `3xx` 重定向与 `16KB` 流式截断

#### 专属 YAML 配置

```yaml
ateng:
  boot:
    webhook:
      security:
        max-response-bytes: 16KB             # 远端响应读取硬上限，触顶立即 abort 底层 HTTP 流
```

#### 实战业务示例（提取自 Sample `WebhookSecurityController`）

```java
// 1. 远端恶意返回 302 Location: http://169.254.169.254/latest/meta-data/ 时绝不二次跟随跳转
WebhookDeliveryResult redirectResult = webhookTemplate.deliver(
        WebhookEndpoint.of(receiverUrl + "/redirect-302", secret),
        WebhookEventEnvelope.of("security.redirect.drill", "ok"));
// redirectResult.getStatus() == DEAD_LETTERED, failureCategory == REDIRECT_BLOCKED

// 2. 远端返回 64KB 垃圾响应体时，严格读满 16KB 即调用 httpPost.abort() 中断传输并标记 responseTruncated=true
WebhookDeliveryResult oversizedResult = webhookTemplate.deliver(
        WebhookEndpoint.of(receiverUrl + "/oversized", secret),
        WebhookEventEnvelope.of("security.response.oversized", "ok"));
```

#### 机制与边界说明

- 底层通过 `WebhookSafeApacheDnsResolver` 桥接 Apache HttpClient 5 原生 `DnsResolver`，将合法通过校验的 `InetAddress` 直接绑定到底层 TCP Socket，同时保留原域名 TLS SNI 校验证书与主机名；
- 遇 `application/octet-stream`、图片等二进制响应内容时自动跳过字符解码并记录安全占位文本，防止乱码与无效内存拷贝。

### 4.3 出口正向代理与连接池超时治理

#### 专属 YAML 配置

```yaml
ateng:
  boot:
    webhook:
      pool:
        connect-timeout: 3s
        connection-request-timeout: 2s
        read-timeout: 10s
        max-read-timeout: 30s                # 单端点或单次请求覆写超时硬封顶上限
        max-connections: 200
        max-per-route: 20
        idle-timeout: 30s
        validate-after-inactivity: 5s
      proxy:
        enabled: false
        host: YOUR_PROXY_HOST
        port: 8080
        non-proxy-hosts:
          - "*.internal.example.com"
```

#### 机制与边界说明

- `pool.*` 全部超时与容量采用强类型 `Duration` / 整数校验（如 `max-read-timeout >= read-timeout`、`max-per-route <= max-connections`）；
- 当显式开启正向出口代理（`proxy.enabled=true`）时，仅对代理节点自身豁免本地私网 DNS 解析拦截，并在启动日志显式提醒由出口代理网关侧同步实施目的地址 ACL 管控；所有非代理目标仍受前导协议、端口、`userinfo` 与字面量私网拦截约束。

---

## 5. 无状态单次投递、退避计算、死信原语与并发扇出

### 5.1 失败状态机、退避抖动与有界 `Retry-After`

#### 专属 YAML 配置

```yaml
ateng:
  boot:
    webhook:
      retry:
        max-attempts: 8                      # 最大尝试次数上限（含首次投递）
        initial-delay: 15s                   # 默认第 1 次失败初始退避延迟
        multiplier: 3.0                      # 指数退避乘数
        max-delay: 1h                        # 指数计算上限
        max-retry-after-delay: 1h            # 限流响应 Retry-After 钳位上限（不配时回退 max-delay）
        jitter-mode: EQUAL                   # EQUAL([0.5d, 1.0d]) / FULL([0, d]) / NONE
        # schedule: [15s, 1m, 5m, 15m, 1h]   # 可选显式离散时间阶梯，非空时覆盖指数公式
```

#### 实战业务示例（提取自 Sample `WebhookRetryController` / `WebhookScenarioService`）

```java
// 通过注入同配置的 WebhookBackoffCalculator 计算外部补偿调度器的全阶梯退避计划
WebhookBackoffCalculator calculator = webhookTemplate.getBackoffCalculator();
Instant now = Instant.now();
Duration retryAfterHint = calculator.parseRetryAfter(result.getRetryAfterHeader(), now).orElse(null);

// 第 attempt 次失败后的计划下次调度时间（达到或超出 maxAttempts 返回 Optional.empty()）
Optional<Instant> nextRetryAt = calculator.nextRetryAt(result.getAttempt(), result.getMaxAttempts(), now, retryAfterHint);
```

#### 机制与边界说明

- 默认 `WebhookRetryPolicy` 将 `2xx` 归为 `SUCCESS`；将 `3xx`（`REDIRECT_BLOCKED`）、`SECURITY_BLOCKED` 及非 `408`/`429` 之 `4xx`（`CLIENT_ERROR`）直接判定不可重试落入 `DEAD_LETTERED`；将 `408`/`429`/`5xx`/超时/网络/TLS 异常判为可重试（`attempt < maxAttempts` 输出 `RETRYABLE_FAILURE` 与计算后的 `nextRetryDelay`，`attempt >= maxAttempts` 进入 `DEAD_LETTERED`）；
- 当收到 `429` 或 `503` 且响应含 `Retry-After`（兼容整数秒与 RFC 7231 HTTP-Date 三种日期格式）时优先采纳其建议时长，并硬钳位到 `[Duration.ZERO, maxRetryAfterDelay]` 区间内防止恶意头拖死补偿队列。

### 5.2 死信不可变快照与 `rawPayload` 原文无损重放

#### 实战业务示例（提取自 Sample `WebhookRetryController#replay`）

```java
// 1. 从死信回调或审计表取出死信记录（payloadJson 已固化出站时严格一致的 UTF-8 JSON 原文）
WebhookDeadLetter dlq = auditStore.findDeadLetter(request.getDeliveryId());

// 2. 构造新端点（支持无损切换目标地址及平滑轮换双密钥），原封重放
WebhookDeliveryRequest replayRequest = WebhookDeliveryRequest.builder()
        .endpoint(recoveryEndpoint)
        .eventId(dlq.getEventId())
        .eventType(dlq.getEventType())
        .tenantId(dlq.getTenantId())
        .rawPayload(dlq.getPayloadJson())
        .attempt(dlq.getAttempt() + 1)
        .maxAttempts(dlq.getMaxAttempts() + 1)
        .build();

WebhookDeliveryResult replayed = webhookTemplate.deliver(replayRequest);
```

#### 机制与边界说明

- 通过 `rawPayload` 模式重放免除了反序列化回领域对象的精度或字段顺序漂移，保证 `X-Webhook-Id` 与载荷字节恒定，同时每次重放刷新全新 `X-Webhook-Delivery-Id`、当前 `X-Webhook-Timestamp` 与最新签名。

### 5.3 异步、事务后投递与多端点有界并发扇出

#### 专属 YAML 配置

```yaml
ateng:
  boot:
    webhook:
      batch:
        max-endpoints: 200                   # 单次 deliverBatch 端点上限（超限抛 64019 Fail-Fast）
        max-concurrency: 16                  # 单次 deliverBatch 受 Semaphore 控制的最大并发数
```

#### 实战业务示例（提取自 Sample `WebhookDeliveryController` / `WebhookScenarioService`）

```java
// 1. 事务提交后异步投递（本地事务回滚时自动跳过；提交后在 Core 受管线程池异步执行）
webhookTemplate.deliverAfterCommit(endpoint, envelope);

// 2. 多合作方端点广播扇出：同信封仅序列化一次，受 max-concurrency 控流且单端点 SSRF/超时故障隔离
List<WebhookDeliveryResult> results = webhookTemplate.deliverBatch(endpoints, shipmentEnvelope);
```

#### 机制与边界说明

- `deliverAsync` 与 `deliverAfterCommit` 分别复用 Core `AsyncContext` 与 `TransactionUtil.executeAfterCommitAsync`，确保四维上下文仅在本进程内监听/死信回调与日志中可见，出站失败异常完全受控隔离，绝不回滚已提交本地事务；
- `deliverBatch` 对超 `max-endpoints` 立即抛出 `BATCH_LIMIT_EXCEEDED`（`64019`）；内部配合 Core `BatchSliceUtil` 与 `Semaphore` 控制真实并发窗口并按原始输入顺序返回不可变结果列表。

---

## 6. 生产扩展接管、低基数度量与核心非功能边界

### 专属 YAML 配置

```yaml
ateng:
  boot:
    webhook:
      events:
        enabled: true                        # 是否发布零凭据 Spring 领域事件
      metrics:
        enabled: true                        # 当类路径与容器均存在 MeterRegistry 时上报低基数指标
```

### 全量 SPI 扩展接入点

| SPI / 扩展类型 | 默认行为 | 生产接管方式（`@Bean` 注册即生效，均含 `@ConditionalOnMissingBean`） |
| :--- | :--- | :--- |
| `WebhookRetryPolicy` | `408`/`429`/`5xx`/超时/网络/TLS 可重试 | 按业务 HTTP 状态码精准覆写可重试规则（例如将特定 `422` 视为可重试） |
| `WebhookDeliveryListener` | 无默认 Bean | 支持注册多个并发监听组件并按 `@Order` 序回调落库流水；单监听器异常严格隔离记 `WARN` |
| `WebhookDeadLetterHandler` | 默认结构化告警日志兜底 | 落地业务死信表、告警通道或死信队列（接收不可变且脱敏的 `WebhookDeadLetter`） |
| `WebhookDnsResolver` | 系统 DNS (`InetAddress.getAllByName`) | 接入私有 DNS、DoH 或离线模拟解析（详见 Sample `SampleWebhookConfig`） |
| `WebhookHostAddressValidator` | 联动 Core `NetUtil` 拦截内网/保留地址 | 叠加自定义企业黑名单网段判定 |
| `WebhookHttpClientCustomizer` | 无 | 高级协议定制逃生舱（如需附加额外连接监控或底层参数微调） |
| Spring 领域事件 | 发布 `WebhookDeliveredEvent` 与 `WebhookDeadLetterEvent` | 使用 `@EventListener` 无侵入监听零凭据脱敏审计事件 |

### Micrometer 低基数指标与非功能红线

- **暴露指标**：`ateng.webhook.deliveries`（`Counter`）与 `ateng.webhook.delivery.duration`（`Timer`）。
- **低基数防线**：Tag 严格且唯一收敛于枚举维度 `status` 与 `failure_category`，**严禁**将目标 URL、`endpointId`、`tenantId` 或 `eventType` 注入指标 Tag。
- **虚拟线程与并发安全**：全模块零 `new Thread()` 与 `Executors` 野线程，共享结构全程采用 `ReentrantLock` / `Semaphore` 护卫，完全消除 JDK 21+ 虚拟线程 Carrier Pinning。

---

## 7. 完整 YAML 配置属性清单与错误码字典

### 7.1 `ateng.boot.webhook.*` 全量配置参考

| 配置键 | 默认值 | 说明 |
| :--- | :--- | :--- |
| `ateng.boot.webhook.enabled` | `true` | 模块自动装配总开关 |
| `ateng.boot.webhook.user-agent` | `ateng-boot-webhook/<version>` | 自定义出站 `User-Agent`（禁控制字符） |
| `ateng.boot.webhook.pool.connect-timeout` | `3s` | TCP 建连超时（`Duration`） |
| `ateng.boot.webhook.pool.connection-request-timeout` | `2s` | 连接池租借超时（`Duration`） |
| `ateng.boot.webhook.pool.read-timeout` | `10s` | 默认 Socket 读取超时（`Duration`） |
| `ateng.boot.webhook.pool.max-read-timeout` | `30s` | 单次/单端点覆写读取超时硬上限 |
| `ateng.boot.webhook.pool.max-connections` | `200` | 连接池最大总连接数 |
| `ateng.boot.webhook.pool.max-per-route` | `20` | 单目标路由最大并发连接数 |
| `ateng.boot.webhook.pool.idle-timeout` | `30s` | 空闲连接驱逐时间（`Duration`） |
| `ateng.boot.webhook.pool.validate-after-inactivity` | `5s` | 借连前空闲探活阈值（`Duration`） |
| `ateng.boot.webhook.security.require-secret` | `true` | 是否强制要求主签名密钥 |
| `ateng.boot.webhook.security.signature-tolerance` | `5m` | 对称验签时间窗防重放容差 |
| `ateng.boot.webhook.security.max-payload-bytes` | `1MB` | 出站 JSON 字节载荷硬上限（`DataSize`） |
| `ateng.boot.webhook.security.max-response-bytes` | `16KB` | 响应流最大读取上限，超限立即 `abort`（`DataSize`） |
| `ateng.boot.webhook.security.require-https` | `true` | 是否默认强制目标使用 HTTPS |
| `ateng.boot.webhook.security.block-private-addresses` | `true` | 是否默认阻断私网/回环/元数据及混合地址 |
| `ateng.boot.webhook.security.allowed-hosts` | `[]` | 严格允许出站主机列表（精确或 `.suffix`） |
| `ateng.boot.webhook.security.http-allowed-hosts` | `[]` | 明文 HTTP 例外主机列表 |
| `ateng.boot.webhook.security.private-address-allowed-hosts` | `[]` | 私网/回环地址例外主机列表 |
| `ateng.boot.webhook.security.allowed-ports` | `[]` | 允许出站目标端口白名单 |
| `ateng.boot.webhook.proxy.enabled` | `false` | 是否启用出口正向代理 |
| `ateng.boot.webhook.proxy.host` | `null` | 代理主机名或 IP |
| `ateng.boot.webhook.proxy.port` | `8080` | 代理端口（`1~65535`） |
| `ateng.boot.webhook.proxy.username` / `password` | `null` | 可选代理 Basic 凭据 |
| `ateng.boot.webhook.proxy.non-proxy-hosts` | `[]` | 直连绕过代理的主机模式 |
| `ateng.boot.webhook.retry.max-attempts` | `8` | 最大尝试总次数上限 |
| `ateng.boot.webhook.retry.initial-delay` | `15s` | 首次失败退避基准时间 |
| `ateng.boot.webhook.retry.multiplier` | `3.0` | 指数退避乘数（`>= 1.0`） |
| `ateng.boot.webhook.retry.max-delay` | `1h` | 指数退避最大值上限 |
| `ateng.boot.webhook.retry.max-retry-after-delay` | `null` | `Retry-After` 上界上限（空时回退 `max-delay`） |
| `ateng.boot.webhook.retry.jitter-mode` | `EQUAL` | 随机抖动模式（`EQUAL` / `FULL` / `NONE`） |
| `ateng.boot.webhook.retry.schedule` | `[]` | 可选显式离散时间阶梯列表 |
| `ateng.boot.webhook.batch.max-endpoints` | `200` | 单次 `deliverBatch` 最大端点上限 |
| `ateng.boot.webhook.batch.max-concurrency` | `16` | 单次 `deliverBatch` 最大受控并发度 |
| `ateng.boot.webhook.events.enabled` | `true` | 是否发布 Spring 领域事件 |
| `ateng.boot.webhook.metrics.enabled` | `true` | 是否开启低基数 Micrometer 指标 |

### 7.2 专属业务错误码字典 (`WebhookResultCode`: `64001 ~ 64020`)

| 错误码 | 枚举常量 | 默认提示信息 |
| :---: | :--- | :--- |
| `64001` | `INVALID_PARAMETER` | Webhook 请求参数非法 |
| `64002` | `CONFIG_INVALID` | Webhook 参数配置非法 |
| `64003` | `SECRET_INVALID` | Webhook 签名密钥缺失或格式非法 |
| `64004` | `ENDPOINT_URL_INVALID` | Webhook 目标端点 URL 格式非法 |
| `64005` | `HEADER_FORBIDDEN` | Webhook 自定义请求头包含受限或非法内容 |
| `64006` | `PAYLOAD_TOO_LARGE` | Webhook 出站载荷超过最大允许字节上限 |
| `64007` | `SSRF_BLOCKED` | Webhook 目标地址被 SSRF 安全策略拦截 |
| `64008` | `REDIRECT_BLOCKED` | Webhook 目标端点返回 3xx 重定向，已禁止跟随跳转 |
| `64009` | `SIGNATURE_HEADER_INVALID` | Webhook 签名请求头缺失或格式非法 |
| `64010` | `TIMESTAMP_MISMATCH` | Webhook 时间戳头与签名内时间戳不一致 |
| `64011` | `TIMESTAMP_EXPIRED` | Webhook 时间戳超出允许防重放时间窗口 |
| `64012` | `SIGNATURE_INVALID` | Webhook 签名校验未通过 |
| `64013` | `DELIVERY_TIMEOUT` | Webhook 远端投递超时 |
| `64014` | `DELIVERY_NETWORK_ERROR` | Webhook 远端网络通信异常 |
| `64015` | `DELIVERY_TLS_ERROR` | Webhook 远端 TLS 握手或证书校验失败 |
| `64016` | `DELIVERY_CLIENT_ERROR` | Webhook 目标端点返回 4xx 客户端错误 |
| `64017` | `DELIVERY_SERVER_ERROR` | Webhook 目标端点返回 5xx 服务端错误 |
| `64018` | `DELIVERY_RATE_LIMITED` | Webhook 目标端点触发限流 (HTTP 429) |
| `64019` | `BATCH_LIMIT_EXCEEDED` | Webhook 批量投递端点数量超过最大上限 |
| `64020` | `DELIVERY_FAILED` | Webhook 投递执行失败 |

> 完整交互式 Web 演示工程与全场景 cURL 体验清单请参阅：[ateng-boot-sample-webhook README](../ateng-boot-samples/ateng-boot-sample-webhook/README.md)。
