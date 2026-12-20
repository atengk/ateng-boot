# ateng-boot-sample-mfa 多因素认证体验工程

> 专注于演示与自验 `ateng-boot-mfa` 在真实企业账号安全中心场景下的 RFC 6238 TOTP 开户与绑定 URI 解析、双轨防重放校验、一次性高熵恢复码全量扫描核销、按次策略覆写及零凭据审计治理。

---

## 1. 快速启动与服务端口

- **默认 HTTP 端口**：`8080`（可在 `src/main/resources/application.yml` 中修改）
- **启动方式**：
  ```bash
  # 方式一：IDE 中运行 SampleMfaApplication.java 的 main 方法
  # 方式二：命令行启动
  mvn spring-boot:run -pl ateng-boot-samples/ateng-boot-sample-mfa
  ```

---

## 2. 运行环境与双模切换

- **默认/CI 模式**：内置 `@Profile("!local")` 排除 `RedisAutoConfiguration` 与 `RedisRepositoriesAutoConfiguration`，自动启用纯 JDK 17 虚拟线程安全的 `InMemoryMfaReplayGuard`，无需启动 Redis 即可 100% 离线自洽运行并通过全部端到端测试；
- **Local 真实模式**：如需联调真实 Redis Lua 原子防重放，复制 `src/main/resources/application-local.example.yml` 为 `application-local.yml` 并填入真实 Redis 连接参数（已被 `.gitignore` 忽略，CI 零风险），附加 `-Dspring-boot.run.profiles=local` 启动即可自动切换为 `RedisMfaReplayGuard`。

---

## 3. 核心 Controller 接口与一键体验

应用按业务领域拆分为 **3 大高内聚场景控制器**（全部遵循 `Result<T>` 显式响应与 JSR-303 DTO 入参防卫）：

### 3.1 领域一：TOTP 动态口令与防重放生命周期 (`MfaTotpController`)

| 功能场景 | 请求方式与路径 | 快速体验 cURL 命令 |
| :--- | :--- | :--- |
| **账户 TOTP 开户与生成绑定 URI** | `POST /sample/mfa/totp/enroll` | `curl -X POST "http://localhost:8080/sample/mfa/totp/enroll" -H "Content-Type: application/json" -d "{\"account\":\"ops-alice@ateng.dev\"}"` |
| **对称解析 `otpauth://totp/` 链接** | `POST /sample/mfa/totp/parse-uri` | `curl -X POST "http://localhost:8080/sample/mfa/totp/parse-uri" -H "Content-Type: application/json" -d "{\"uri\":\"otpauth://totp/AtengCloudConsole:ops-alice%40ateng.dev?secret=JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP&issuer=AtengCloudConsole&algorithm=SHA1&digits=6&period=30\"}"` |
| **按密钥与基准时间生成当前动态口令** | `POST /sample/mfa/totp/generate-code` | `curl -X POST "http://localhost:8080/sample/mfa/totp/generate-code" -H "Content-Type: application/json" -d "{\"secret\":\"JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP\"}"` |
| **非异常探测模式校验 (含防重放)** | `POST /sample/mfa/totp/verify` | `curl -X POST "http://localhost:8080/sample/mfa/totp/verify" -H "Content-Type: application/json" -d "{\"subjectKey\":\"user:ops-alice\",\"secret\":\"JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP\",\"code\":\"123456\"}"` |
| **快速失败严苛校验 (`63001`/`63002`/`63003`)** | `POST /sample/mfa/totp/verify-strict` | `curl -X POST "http://localhost:8080/sample/mfa/totp/verify-strict" -H "Content-Type: application/json" -d "{\"subjectKey\":\"user:ops-alice\",\"secret\":\"JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP\",\"code\":\"123456\"}"` |
| **无状态纯算校验 (绑定试算不占水位)** | `POST /sample/mfa/totp/verify-stateless` | `curl -X POST "http://localhost:8080/sample/mfa/totp/verify-stateless" -H "Content-Type: application/json" -d "{\"secret\":\"JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP\",\"code\":\"123456\"}"` |
| **对称清理主体防重放高水位记录** | `DELETE /sample/mfa/totp/replay/{subjectKey}` | `curl -X DELETE "http://localhost:8080/sample/mfa/totp/replay/user:ops-alice"` |

### 3.2 领域二：一次性紧急恢复码签发与原子消费 (`MfaRecoveryCodeController`)

| 功能场景 | 请求方式与路径 | 快速体验 cURL 命令 |
| :--- | :--- | :--- |
| **签发一批恢复码并绑定演示账号池** | `POST /sample/mfa/recovery/generate` | `curl -X POST "http://localhost:8080/sample/mfa/recovery/generate" -H "Content-Type: application/json" -d "{\"subjectKey\":\"user:finance-bob\",\"count\":4}"` |
| **单条恢复码核验与重哈希升级检测** | `POST /sample/mfa/recovery/verify-single` | `curl -X POST "http://localhost:8080/sample/mfa/recovery/verify-single" -H "Content-Type: application/json" -d "{\"rawCode\":\"AB234-CD567\",\"hashedCode\":\"$pbkdf2-sha256$10000$...\"}"` |
| **无早退全量扫描并原子消费核销** | `POST /sample/mfa/recovery/consume` | `curl -X POST "http://localhost:8080/sample/mfa/recovery/consume" -H "Content-Type: application/json" -d "{\"subjectKey\":\"user:finance-bob\",\"rawCode\":\"AB234 CD567\"}"` |

### 3.3 领域三：运行时治理、自定义策略与安全审计 (`MfaGovernanceController`)

| 功能场景 | 请求方式与路径 | 快速体验 cURL 命令 |
| :--- | :--- | :--- |
| **巡检基线配置、守卫实现与主体水位** | `GET /sample/mfa/governance/status` | `curl "http://localhost:8080/sample/mfa/governance/status?subjectKey=tenant-vip:admin-01"` |
| **按次策略覆写闭环 (`SHA256`/8 位/60s)** | `POST /sample/mfa/governance/custom-options-demo` | `curl -X POST "http://localhost:8080/sample/mfa/governance/custom-options-demo" -H "Content-Type: application/json" -d "{\"subjectKey\":\"tenant-vip:admin-01\",\"account\":\"vip-admin@ateng.dev\",\"algorithm\":\"SHA256\",\"digits\":8,\"periodSeconds\":60,\"allowedSkew\":2}"` |
| **查看零凭据 `MfaTotpVerifiedEvent` 审计日志** | `GET /sample/mfa/governance/audit-events` | `curl "http://localhost:8080/sample/mfa/governance/audit-events"` |

---

## 4. 全真自动化回归命令

```bash
mvn test -pl ateng-boot-mfa,ateng-boot-samples/ateng-boot-sample-mfa -am -T 1C -nsu -B
```

> 详细原理机制、全景 API 速查矩阵与完整配置属性清单，请参阅核心 Starter 文档：[ateng-boot-mfa README](../../ateng-boot-mfa/README.md)。
