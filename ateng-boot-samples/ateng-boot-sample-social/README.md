# ateng-boot-sample-social 第三方社会化登录与 OIDC 体验工程

> 专注于演示与自验 `ateng-boot-social` 基于纯 Spring 6 `RestClient` 与 JDK 17 在真实业务场景下的默认非直签纯换码、七大内置平台集成、多 `loginType` 治理、全生命周期账号绑定与深 SPI 定制。

---

## 1. 快速启动与服务端口

- **默认 HTTP 端口**：`8080`（可在 `src/main/resources/application.yml` 中修改）
- **启动方式**：
  ```bash
  # 方式一：IDE 中运行 SampleSocialApplication.java 的 main 方法
  # 方式二：命令行启动
  mvn spring-boot:run -pl ateng-boot-samples/ateng-boot-sample-social
  ```

---

## 2. 运行环境与双模切换

- **默认/CI 模式**：内置基于 OkHttp `MockWebServer`（测试期注入 `SocialHttpClient` URL 重写器）与纯 JDK 17 有界内存状态存储，无需任何外网或真实凭据即可 100% 离线自洽启动运行并覆盖全量端到端测试；
- **Local 真实模式**：如需直连真实第三方平台（GitHub、Gitee、企业微信、钉钉、飞书、微信开放平台、企业 OIDC IdP 或微信小程序），复制 `src/main/resources/application-local.example.yml` 为 `application-local.yml` 并填入真实凭据，系统将通过 `spring.config.import` 自动加载（该文件已被 `.gitignore` 忽略，CI 零风险）。

---

## 3. 核心 Controller 接口与一键体验

应用按业务领域拆分为 **4 大高内聚场景控制器** 与 **1 个按需激活的内置控制器**：

### 3.1 领域一：纯协议换码与七大平台 (`SocialExchangeController`)

| 功能场景 | 请求方式与路径 | 快速体验 cURL 命令 |
| :--- | :--- | :--- |
| **查看已注册全部平台** | `GET /sample/social/exchange/providers` | `curl "http://localhost:8080/sample/social/exchange/providers"` |
| **生成纯换码授权跳转 URL (支持回调覆写)** | `GET /sample/social/exchange/render/{appKey}` | `curl "http://localhost:8080/sample/social/exchange/render/github_app?redirectUrl=%2Fworkspace%2Fhome&tenantId=t_spa&callbackRedirectUri=https%3A%2F%2Ftenant-a.example.com%2Foauth%2Fcallback"` |
| **纯协议回调换码（不签发会话）** | `GET/POST /sample/social/exchange/callback/{appKey}` | `curl "http://localhost:8080/sample/social/exchange/callback/github_app?code=MOCK_CODE&state=MOCK_STATE"` |

### 3.2 领域二：显式会话直签、多 `loginType` 与令牌生命周期 (`SocialOAuthLoginController`)

| 功能场景 | 请求方式与路径 | 快速体验 cURL 命令 |
| :--- | :--- | :--- |
| **授权跳转与白名单校验 (`7008`)** | `GET /sample/social/login/render/{appKey}` | `curl "http://localhost:8080/sample/social/login/render/dingtalk_app?redirectUrl=https%3A%2F%2Fateng.example.com%2Fadmin&callbackRedirectUri=https%3A%2F%2Ftenant-c.example.com%2Flogin%2Fcb"` |
| **探测四级生效 `loginType`** | `GET /sample/social/login/effective-login-type/{appKey}` | `curl "http://localhost:8080/sample/social/login/effective-login-type/dingtalk_app?loginType=VIP"` |
| **Web 回调多账号体系登录** | `GET/POST /sample/social/login/callback/{appKey}` | `curl "http://localhost:8080/sample/social/login/callback/dingtalk_app?authCode=MOCK_AUTH_CODE&state=MOCK_STATE&loginType=VIP"` |
| **刷新第三方访问令牌** | `POST /sample/social/login/refresh-token/{appKey}` | `curl -X POST "http://localhost:8080/sample/social/login/refresh-token/gitee_app" -H "Content-Type: application/json" -d "{\"refreshToken\":\"MOCK_REFRESH_TOKEN\"}"` |
| **吊销第三方授权（不支持抛出 `7011`）** | `POST /sample/social/login/revoke-token/{appKey}` | `curl -X POST "http://localhost:8080/sample/social/login/revoke-token/oidc_keycloak_app" -H "Content-Type: application/json" -d "{\"accessToken\":\"MOCK_ACCESS_TOKEN\"}"` |

### 3.3 领域三：账号绑定、跨号防卫与孤儿解绑 (`SocialAccountBindController`)

| 功能场景 | 请求方式与路径 | 快速体验 cURL 命令 |
| :--- | :--- | :--- |
| **消费 `BindTicket` 两阶段绑定 (`7005`)** | `POST /sample/social/bind/two-phase/{appKey}` | `curl -X POST "http://localhost:8080/sample/social/bind/two-phase/github_app" -H "Content-Type: application/json" -d "{\"bindTicket\":\"MOCK_BIND_TICKET\",\"userId\":\"user_brand_new_555\",\"loginType\":\"USER\"}"` |
| **个人中心直接绑定与跨号拦截 (`7007`)** | `POST /sample/social/bind/direct/{appKey}` | `curl -X POST "http://localhost:8080/sample/social/bind/direct/wechat_mp_app" -H "Content-Type: application/json" -d "{\"userId\":\"user_bound_1001\",\"code\":\"mock_wx_code\"}"` |
| **孤儿账号防卫解绑 (`7002`)** | `POST /sample/social/bind/unbind/{appKey}` | `curl -X POST "http://localhost:8080/sample/social/bind/unbind/github_app" -H "Content-Type: application/json" -d "{\"userId\":\"user_orphan_2002\"}"` |
| **已绑定列表与多 `loginType` 查询** | `GET /sample/social/bind/bindings` | `curl "http://localhost:8080/sample/social/bind/bindings?userId=user_bound_1001&loginType=USER"` |

### 3.4 领域四：自定义 SPI 扩展、多租户热更新与审计 (`SocialCustomProviderController`)

| 功能场景 | 请求方式与路径 | 快速体验 cURL 命令 |
| :--- | :--- | :--- |
| **小程序凭据直传纯换码** | `POST /sample/social/custom/miniapp/direct-exchange/{appKey}` | `curl -X POST "http://localhost:8080/sample/social/custom/miniapp/direct-exchange/wechat_mp_app" -H "Content-Type: application/json" -d "{\"code\":\"mock_js_code\"}"` |
| **小程序直传登录与快照拦截 (`7009`)** | `POST /sample/social/custom/miniapp/direct-login/{appKey}` | `curl -X POST "http://localhost:8080/sample/social/custom/miniapp/direct-login/wechat_snapshot_guard_app" -H "Content-Type: application/json" -d "{\"code\":\"wx_snapshot_code\",\"deviceType\":\"MINI_PROGRAM\"}"` |
| **查询脱敏多租户动态配置视图** | `GET /sample/social/custom/tenant/app-config` | `curl "http://localhost:8080/sample/social/custom/tenant/app-config?appKey=saas_github&tenantId=tenant_saas_01"` |
| **热更新代理与超时客户端指纹** | `POST /sample/social/custom/tenant/update-network` | `curl -X POST "http://localhost:8080/sample/social/custom/tenant/update-network" -H "Content-Type: application/json" -d "{\"appKey\":\"saas_github\",\"tenantId\":\"tenant_saas_01\",\"connectTimeoutSeconds\":12,\"readTimeoutSeconds\":20,\"proxyHost\":\"127.0.0.1\",\"proxyPort\":18080}"` |
| **自定义企业 SSO 授权跳转与回调** | `GET /sample/social/custom/sso/render` | `curl "http://localhost:8080/sample/social/custom/sso/render?redirectUrl=%2Fportal%2Fhome&tenantId=tenant_sso&callbackRedirectUri=https%3A%2F%2Fsso-portal.example.com%2Fsso%2Fcb"` |
| **查询领域事件审计流水** | `GET /sample/social/custom/audit-events` | `curl "http://localhost:8080/sample/social/custom/audit-events"` |

### 3.5 Starter 内置控制器 (`SocialAuthController`)

| 功能场景 | 请求方式与路径 | 快速体验 cURL 命令 |
| :--- | :--- | :--- |
| **开箱生成授权跳转 (含 `callbackRedirectUri`)** | `GET /auth/social/render/{appKey}` | `curl "http://localhost:8080/auth/social/render/github_app?redirectUrl=%2Fwelcome&callbackRedirectUri=https%3A%2F%2Ftenant-b.example.com%2Fauth%2Fcb"` |
| **开箱纯协议回调换码** | `GET/POST /auth/social/exchange/{appKey}` | `curl "http://localhost:8080/auth/social/exchange/github_app?code=MOCK_CODE&state=MOCK_STATE"` |
| **开箱 Web 回调认证 (支持 `loginType`)** | `GET/POST /auth/social/callback/{appKey}` | `curl "http://localhost:8080/auth/social/callback/github_app?code=MOCK_CODE&state=MOCK_STATE&loginType=USER"` |
| **开箱直传、绑定、解绑、续期、吊销与绑定查询** | `POST /auth/social/{direct-login\|bind\|bind-direct\|unbind\|refresh-token\|revoke-token}/{appKey}` / `GET /auth/social/bindings` | `curl "http://localhost:8080/auth/social/bindings?userId=user_bound_1001&loginType=USER"` |

---

## 4. 全真自动化回归命令

```bash
mvn test -pl ateng-boot-social,ateng-boot-samples/ateng-boot-sample-social -am -T 1C -nsu -B
```

> 详细原理机制、全景 API 速查矩阵与五道 OIDC 安全防线说明，请参阅核心 Starter 文档：[ateng-boot-social README](../../ateng-boot-social/README.md)。
