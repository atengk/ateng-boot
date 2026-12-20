# ateng-boot-sample-oauth2-server OAuth 2.0 / OIDC 授权服务器体验工程

> 专注于演示与自验 `ateng-boot-oauth2-server` 在真实企业统一身份认证（IdP）场景下的 OIDC Discovery / 多公钥 JWKS 轮换、PKCE `S256`、SPA 同意页桥接、RT 一次一密家族吊销、RFC 7009 Revoke、RP-Initiated Logout、Sa-Token 共存及 `ateng-boot-social` 零修改 OIDC 互操作闭环。

---

## 1. 快速启动与服务端口

- **默认 HTTP 端口**：`8080`（可在 `src/main/resources/application.yml` 中修改）
- **启动方式**：
  ```bash
  # 方式一：IDE 中运行 SampleOAuth2ServerApplication.java 的 main 方法
  # 方式二：命令行启动
  mvn spring-boot:run -pl ateng-boot-samples/ateng-boot-sample-oauth2-server
  ```

---

## 2. 运行环境与双模切换

- **默认/CI 模式**：内置 `@Profile("!local")` 排除 `RedisAutoConfiguration`、`RedisReactiveAutoConfiguration` 与 `RedisRepositoriesAutoConfiguration`，自动降级为纯 JDK 17 虚拟线程安全的 `InMemoryOAuth2TokenStore` / `InMemoryOAuth2ConsentStore`，无需启动 Redis 即可 100% 离线自洽启动与跑通端到端互操作测试；
- **Local 真实模式**：如需联调真实 Redis Lua 原子轮换与分布式重放防卫，复制 `src/main/resources/application-local.example.yml` 为 `application-local.yml` 并填入真实 Redis 连接参数（已被 `.gitignore` 忽略，CI 零风险），附加 `-Dspring-boot.run.profiles=local` 启动即可自动切换为 `RedisOAuth2TokenStore` 与 `RedisOAuth2ConsentStore`。

---

## 3. 核心 Controller 接口与一键体验

应用内置 **7 个标准 RFC/OIDC 协议端点**，同时按业务领域拆分为 **3 大高内聚场景控制器**（全部遵循 `Result<T>` 显式响应、Zero-Entity-Leakage 与 JSR-303 DTO 入参校验）：

### 3.1 领域一：内置标准 OAuth 2.0 / OIDC 协议端点

| 功能场景 | 请求方式与路径 | 快速体验 cURL 命令 |
| :--- | :--- | :--- |
| **OIDC Discovery 元数据** | `GET /.well-known/openid-configuration` | `curl "http://localhost:8080/.well-known/openid-configuration"` |
| **RFC 7517 JWKS 公钥集** | `GET /.well-known/jwks.json` | `curl "http://localhost:8080/.well-known/jwks.json"` |
| **授权码 + PKCE 入口** | `GET /oauth2/authorize` | `curl -i "http://localhost:8080/oauth2/authorize?client_id=erp-spa-portal&redirect_uri=http://localhost:3000/auth/callback&response_type=code&scope=openid%20dept&state=st1&code_challenge=E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM&code_challenge_method=S256"` |
| **换取 / 刷新 / M2M 令牌** | `POST /oauth2/token` | `curl -X POST "http://localhost:8080/oauth2/token" -u "billing-sync-worker:DEMO_BILLING_CLIENT_SECRET" -d "grant_type=client_credentials&scope=billing:read"` |
| **OIDC UserInfo 用户声明** | `GET /oauth2/userinfo` | `curl "http://localhost:8080/oauth2/userinfo" -H "Authorization: Bearer <ACCESS_TOKEN>"` |
| **RFC 7009 令牌主动吊销** | `POST /oauth2/revoke` | `curl -X POST "http://localhost:8080/oauth2/revoke" -u "corp-social-rp:DEMO_OIDC_RP_SECRET" -d "token=<TOKEN>"` |
| **OIDC RP-Initiated 登出** | `GET /oauth2/logout` | `curl -i "http://localhost:8080/oauth2/logout?client_id=erp-spa-portal&post_logout_redirect_uri=http://localhost:3000/logout-complete&state=bye"` |

### 3.2 领域二：门户登录与 SPA 同意页桥接 (`OAuth2ConsentBridgeController`)

| 功能场景 | 请求方式与路径 | 快速体验 cURL 命令 |
| :--- | :--- | :--- |
| **门户员工登录签发 Sa-Token** | `POST /sample/oauth2-server/consent/login` | `curl -X POST "http://localhost:8080/sample/oauth2-server/consent/login" -H "Content-Type: application/json" -d "{\"employeeId\":\"emp-10086\",\"displayName\":\"林知秋\",\"tenantId\":\"tenant-corp\"}"` |
| **查询当前主会话登录态** | `GET /sample/oauth2-server/consent/session` | `curl "http://localhost:8080/sample/oauth2-server/consent/session" -H "satoken: <SA_TOKEN>"` |
| **只读查询待决授权请求详情** | `GET /sample/oauth2-server/consent/request/{authReqId}` | `curl "http://localhost:8080/sample/oauth2-server/consent/request/<AUTH_REQ_ID>" -H "satoken: <SA_TOKEN>"` |
| **登录后恢复授权决策** | `POST /sample/oauth2-server/consent/resume` | `curl -X POST "http://localhost:8080/sample/oauth2-server/consent/resume" -H "satoken: <SA_TOKEN>" -H "Content-Type: application/json" -d "{\"authReqId\":\"<AUTH_REQ_ID>\"}"` |
| **SPA 同意页批准 (Scope 裁剪)** | `POST /sample/oauth2-server/consent/approve` | `curl -X POST "http://localhost:8080/sample/oauth2-server/consent/approve" -H "satoken: <SA_TOKEN>" -H "Content-Type: application/json" -d "{\"authReqId\":\"<AUTH_REQ_ID>\",\"approvedScopes\":[\"openid\",\"dept\"]}"` |
| **SPA 同意页拒绝授权** | `POST /sample/oauth2-server/consent/deny` | `curl -X POST "http://localhost:8080/sample/oauth2-server/consent/deny" -H "satoken: <SA_TOKEN>" -H "Content-Type: application/json" -d "{\"authReqId\":\"<AUTH_REQ_ID>\",\"reason\":\"user_cancelled\"}"` |

### 3.3 领域三：客户端注册与密钥轮换治理 (`OAuth2GovernanceController`)

| 功能场景 | 请求方式与路径 | 快速体验 cURL 命令 |
| :--- | :--- | :--- |
| **查看已注册客户端零秘钥清单** | `GET /sample/oauth2-server/governance/clients` | `curl "http://localhost:8080/sample/oauth2-server/governance/clients"` |
| **运行期动态注册客户端** | `POST /sample/oauth2-server/governance/clients` | `curl -X POST "http://localhost:8080/sample/oauth2-server/governance/clients" -H "Content-Type: application/json" -d "{\"clientId\":\"hr-sync-service\",\"clientName\":\"人事同步服务\",\"clientType\":\"CONFIDENTIAL\",\"rawClientSecret\":\"DEMO_HR_SECRET\",\"authorizedGrantTypes\":[\"CLIENT_CREDENTIALS\"],\"allowedScopes\":[\"hr:read\"]}"` |
| **对称注销客户端** | `DELETE /sample/oauth2-server/governance/clients/{clientId}` | `curl -X DELETE "http://localhost:8080/sample/oauth2-server/governance/clients/hr-sync-service"` |
| **查看签名公钥环状态** | `GET /sample/oauth2-server/governance/jwks` | `curl "http://localhost:8080/sample/oauth2-server/governance/jwks"` |
| **触发 RSA 公钥平滑轮换** | `POST /sample/oauth2-server/governance/keys/rotate` | `curl -X POST "http://localhost:8080/sample/oauth2-server/governance/keys/rotate" -H "Content-Type: application/json" -d "{\"keepPreviousAsRetired\":true}"` |
| **降级指定公钥为仅验签状态** | `POST /sample/oauth2-server/governance/keys/{kid}/retire` | `curl -X POST "http://localhost:8080/sample/oauth2-server/governance/keys/<KID>/retire"` |
| **移除已过宽限期公钥** | `DELETE /sample/oauth2-server/governance/keys/{kid}` | `curl -X DELETE "http://localhost:8080/sample/oauth2-server/governance/keys/<KID>"` |

### 3.4 领域四：令牌探测、同意撤销与事件审计 (`OAuth2AuditAndTokenController`)

| 功能场景 | 请求方式与路径 | 快速体验 cURL 命令 |
| :--- | :--- | :--- |
| **进程内访问令牌探测校验** | `POST /sample/oauth2-server/audit/validate-token` | `curl -X POST "http://localhost:8080/sample/oauth2-server/audit/validate-token" -H "Content-Type: application/json" -d "{\"accessToken\":\"<ACCESS_TOKEN>\"}"` |
| **撤销用户历史授权同意记忆** | `DELETE /sample/oauth2-server/audit/consents` | `curl -X DELETE "http://localhost:8080/sample/oauth2-server/audit/consents" -H "Content-Type: application/json" -d "{\"subjectId\":\"emp-10086\",\"tenantId\":\"tenant-corp\",\"clientId\":\"erp-spa-portal\"}"` |
| **查看六类零凭据领域审计事件** | `GET /sample/oauth2-server/audit/events` | `curl "http://localhost:8080/sample/oauth2-server/audit/events"` |
| **清空审计事件快照** | `DELETE /sample/oauth2-server/audit/events` | `curl -X DELETE "http://localhost:8080/sample/oauth2-server/audit/events"` |

---

## 4. 全真自动化回归命令

```bash
mvn test -pl ateng-boot-oauth2-server,ateng-boot-samples/ateng-boot-sample-oauth2-server -am -T 1C -nsu -B
```

> 详细原理机制、全景 API 速查矩阵与完整配置属性清单，请参阅核心 Starter 文档：[ateng-boot-oauth2-server README](../../ateng-boot-oauth2-server/README.md)。
