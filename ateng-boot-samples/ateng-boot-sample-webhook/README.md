# ateng-boot-sample-webhook 企业级安全出站 Webhook 体验工程

> 专注于演示与自验 `ateng-boot-webhook` 在真实开放平台与业务事件订阅场景下的全生命周期出站安全投递、双密钥线缆签验、SSRF 纵深拦截、抖动退避演算、死信原文重放及多合作方有界并发扇出能力。

---

## 1. 快速启动与服务端口

- **默认 HTTP 端口**：`8080`（可在 `src/main/resources/application.yml` 中修改）
- **启动方式**：
  ```bash
  # 方式一：IDE 中运行 SampleWebhookApplication.java 的 main 方法
  # 方式二：命令行启动
  mvn spring-boot:run -pl ateng-boot-samples/ateng-boot-sample-webhook
  ```

---

## 2. 运行环境与双模切换

- **默认/CI 模式**：内置 `@Profile("!local")` 嵌入式 JDK 原生回环服务端 `EmbeddedWebhookReceiverServer`（模拟 200 正常接收、302 恶意内网跳转、429 `Retry-After`、503 维护、400 失败及 64KB 超大响应流）与 `rebind-demo.invalid` 离线混合 DNS 解析器，仅放行本地 `127.0.0.1`/`localhost`，对其余内网/云元数据地址维持真阻断，无需外部环境即可 100% 离线跑通全部接口；
- **Local 真实模式**：如需直连真实外部回调服务，复制 `src/main/resources/application-local.example.yml` 为 `application-local.yml` 并填入真实 HTTPS 目标与密钥（已被 `.gitignore` 忽略，CI 零风险），附加 `-Dspring-boot.run.profiles=local` 启动即可。

---

## 3. 核心 Controller 接口与一键体验

应用按业务领域拆分为 **4 大高内聚场景控制器**（全部遵循 `Result<T>` 显式响应与 JSR-303 DTO 入参防卫）：

### 3.1 领域一：Webhook 投递与并发扇出 (`WebhookDeliveryController`)

| 功能场景 | 请求方式与路径 | 快速体验 cURL 命令 |
| :--- | :--- | :--- |
| **订单支付单次投递 (`deliver`)** | `POST /sample/webhook/delivery/order-paid` | `curl -X POST "http://localhost:8080/sample/webhook/delivery/order-paid" -H "Content-Type: application/json" -d "{\"orderNo\":\"ORD-20261209-001\",\"amountFen\":29900,\"partnerAuthToken\":\"partner_tok_1\"}"` |
| **严苛投递失败转译抛出 (`deliverOrThrow`)** | `POST /sample/webhook/delivery/order-paid-strict` | `curl -X POST "http://localhost:8080/sample/webhook/delivery/order-paid-strict" -H "Content-Type: application/json" -d "{\"orderNo\":\"ORD-20261209-002\",\"amountFen\":1000}"` |
| **受管线程池异步投递 (`deliverAsync`)** | `POST /sample/webhook/delivery/async` | `curl -X POST "http://localhost:8080/sample/webhook/delivery/async" -H "Content-Type: application/json" -d "{\"orderNo\":\"ORD-ASYNC-003\",\"amountFen\":15800}"` |
| **本地事务提交/回滚投递对比 (`deliverAfterCommit`)** | `POST /sample/webhook/delivery/after-commit` | `curl -X POST "http://localhost:8080/sample/webhook/delivery/after-commit" -H "Content-Type: application/json" -d "{\"orderNo\":\"ORD-TX-004\",\"amountFen\":5000,\"simulateRollback\":false}"` |
| **多合作方并发扇出 (`deliverBatch`，含 SSRF 故障隔离)** | `POST /sample/webhook/delivery/batch` | `curl -X POST "http://localhost:8080/sample/webhook/delivery/batch" -H "Content-Type: application/json" -d "{\"shipmentNo\":\"SHIP-8801\",\"carrierCode\":\"SF\",\"tenantId\":\"t-vip\"}"` |
| **查询本地监听审计流水与零凭据领域事件计数** | `GET /sample/webhook/delivery/audit-trail` | `curl "http://localhost:8080/sample/webhook/delivery/audit-trail"` |

### 3.2 领域二：双密钥轮换签名与对称验签 (`WebhookVerifyController`)

| 功能场景 | 请求方式与路径 | 快速体验 cURL 命令 |
| :--- | :--- | :--- |
| **生成 256-bit `whsec_` 高熵随机签名密钥** | `POST /sample/webhook/verify/generate-secret` | `curl -X POST "http://localhost:8080/sample/webhook/verify/generate-secret"` |
| **双密钥零停机轮换线缆加签 (`v1`/`v0`)** | `POST /sample/webhook/verify/sign-dual` | `curl -X POST "http://localhost:8080/sample/webhook/verify/sign-dual" -H "Content-Type: application/json" -d "{\"eventId\":\"evt-verify-1\",\"payloadJson\":\"{\\\"orderNo\\\":\\\"ORD-1\\\"}\",\"primarySecret\":\"whsec_sample_new_key\",\"secondarySecret\":\"whsec_sample_old_key\"}"` |
| **接收端无状态对称验签（新旧双密钥平滑兼容）** | `POST /sample/webhook/verify/check` | `curl -X POST "http://localhost:8080/sample/webhook/verify/check" -H "Content-Type: application/json" -d "{\"rawBody\":\"{\\\"orderNo\\\":\\\"ORD-1\\\"}\",\"webhookId\":\"evt-verify-1\",\"timestampHeader\":\"1765276800\",\"signatureHeader\":\"t=1765276800,v1=<hex>\",\"candidateSecrets\":[\"whsec_sample_new_key\",\"whsec_sample_old_key\"]}"` |
| **严苛对称验签（失败抛 `64009~64012`）** | `POST /sample/webhook/verify/check-strict` | `curl -X POST "http://localhost:8080/sample/webhook/verify/check-strict" -H "Content-Type: application/json" -d "{\"rawBody\":\"{\\\"orderNo\\\":\\\"ORD-1\\\"}\",\"webhookId\":\"evt-verify-1\",\"timestampHeader\":\"1765276800\",\"signatureHeader\":\"t=1765276800,v1=<hex>\",\"candidateSecrets\":[\"whsec_sample_new_key\"]}"` |

### 3.3 领域三：SSRF 纵深防线、预检与流式截断 (`WebhookSecurityController`)

| 功能场景 | 请求方式与路径 | 快速体验 cURL 命令 |
| :--- | :--- | :--- |
| **订阅端点保存期合规与 DNS 安全预检 (`validateEndpoint`)** | `POST /sample/webhook/security/validate-endpoint` | `curl -X POST "http://localhost:8080/sample/webhook/security/validate-endpoint" -H "Content-Type: application/json" -d "{\"url\":\"https://rebind-demo.invalid/webhook\",\"resolveDns\":true}"` |
| **演练 `302` 重定向至云元数据拦截（仅 1 请求）** | `POST /sample/webhook/security/drill-redirect` | `curl -X POST "http://localhost:8080/sample/webhook/security/drill-redirect"` |
| **演练元数据/内网/明文 HTTP/DNS Rebinding 拦截** | `POST /sample/webhook/security/drill-ssrf` | `curl -X POST "http://localhost:8080/sample/webhook/security/drill-ssrf" -H "Content-Type: application/json" -d "{\"scenario\":\"DNS_REBINDING\"}"` |
| **演练 `64KB` 超大响应流式 `16KB` 截断与连接 `abort`** | `POST /sample/webhook/security/drill-oversized` | `curl -X POST "http://localhost:8080/sample/webhook/security/drill-oversized"` |

### 3.4 领域四：退避演算与死信原文重放 (`WebhookRetryController`)

| 功能场景 | 请求方式与路径 | 快速体验 cURL 命令 |
| :--- | :--- | :--- |
| **演算 `WebhookBackoffCalculator` 阶梯与 `Retry-After`** | `POST /sample/webhook/retry/backoff-plan` | `curl -X POST "http://localhost:8080/sample/webhook/retry/backoff-plan" -H "Content-Type: application/json" -d "{\"maxAttempts\":8,\"retryAfterHeader\":\"45\"}"` |
| **模拟 `429` 限流、`503`、`400` 或耗尽重试落死信池** | `POST /sample/webhook/retry/simulate-failure` | `curl -X POST "http://localhost:8080/sample/webhook/retry/simulate-failure" -H "Content-Type: application/json" -d "{\"scenario\":\"EXHAUSTED_DLQ\",\"orderNo\":\"ORD-DLQ-1\"}"` |
| **查询死信池脱敏快照列表（含精确 `payloadJson`）** | `GET /sample/webhook/retry/dead-letters` | `curl "http://localhost:8080/sample/webhook/retry/dead-letters"` |
| **提取死信 `payloadJson` 执行 `ofRaw` 原文无损重放** | `POST /sample/webhook/retry/replay` | `curl -X POST "http://localhost:8080/sample/webhook/retry/replay" -H "Content-Type: application/json" -d "{}"` |

---

## 4. 全真自动化回归命令

```bash
mvn test -pl ateng-boot-webhook,ateng-boot-samples/ateng-boot-sample-webhook -am -T 1C -nsu -B
```

> 详细原理机制、全景 API 速查矩阵与完整配置属性清单，请参阅核心 Starter 文档：[ateng-boot-webhook README](../../ateng-boot-webhook/README.md)。
