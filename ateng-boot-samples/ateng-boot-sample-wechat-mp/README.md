# ateng-boot-sample-wechat-mp 微信小程序协议底座双模体验工程

> 专注于演示与自验 `ateng-boot-wechat-mp` 在多应用防串号路由、登录换码、手机号换取与脱敏、无限制小程序码生成、订阅消息发送、受管通用逃生舱、访问令牌治理及多租户动态 `WechatMpConfigProvider` SPI 热驱逐下的全链路闭环。

---

## 1. 快速启动与服务端口

- **默认 HTTP 端口**：`8080`（可在 `src/main/resources/application.yml` 中修改）
- **启动方式**：
  ```bash
  # 方式一：IDE 中运行 SampleWechatMpApplication.java 的 main 方法
  # 方式二：命令行启动
  mvn spring-boot:run -pl ateng-boot-samples/ateng-boot-sample-wechat-mp
  ```

---

## 2. 运行环境与双模切换

- **默认/CI 模式**：内置 `@Profile("!local")` 排除 `RedisAutoConfiguration` 与 `RedisRepositoriesAutoConfiguration`，并自动在随机空闲端口启动基于 JDK 17 `HttpServer` 的离线微信协议模拟服务（`OfflineMockWechatMpServer`），搭配内存多租户配置源 `InMemoryTenantWechatMpConfigProvider`（预置 `tenant-retail` 与 `tenant-clinic`）与静态 YAML 应用 `mall`，实现 100% 零外网离线自洽运行；
- **Local 真实模式**：如需直连真实微信开放平台接口及真实 Redis 分布式令牌存储与 Pub/Sub 集群热驱逐广播，复制 `src/main/resources/application-local.example.yml` 为 `application-local.yml` 并填入真实凭据（已被 `.gitignore` 忽略，CI 零风险），附加 `-Dspring-boot.run.profiles=local` 启动即可。

---

## 3. 核心 Controller 接口与一键体验

应用按业务领域拆分为 **4 大高内聚场景控制器**（全部遵循 `Result<T>` 显式响应、JSR-303 DTO 校验与零敏感明文出参）：

### 3.1 领域一：登录换码与手机号换取 (`WechatMpAuthController`)

| 功能场景 | 请求方式与路径 | 快速体验 cURL 命令 |
| :--- | :--- | :--- |
| **默认静态应用登录换码（隐藏 `sessionKey`）** | `POST /sample/wechat-mp/auth/code2session` | `curl -X POST "http://localhost:8080/sample/wechat-mp/auth/code2session" -H "Content-Type: application/json" -d "{\"jsCode\":\"demo_code_01\"}"` |
| **指定动态租户应用登录换码** | `POST /sample/wechat-mp/auth/code2session` | `curl -X POST "http://localhost:8080/sample/wechat-mp/auth/code2session" -H "Content-Type: application/json" -d "{\"appKey\":\"tenant-retail\",\"jsCode\":\"retail_code\"}"` |
| **新版手机号换取（`@FieldSensitive` 脱敏展示）** | `POST /sample/wechat-mp/auth/phone-number` | `curl -X POST "http://localhost:8080/sample/wechat-mp/auth/phone-number" -H "Content-Type: application/json" -d "{\"phoneCode\":\"valid_phone_code\"}"` |

### 3.2 领域二：营销小程序码与订阅消息 (`WechatMpMarketingController`)

| 功能场景 | 请求方式与路径 | 快速体验 cURL 命令 |
| :--- | :--- | :--- |
| **生成无限制小程序码（返回 Data URI）** | `POST /sample/wechat-mp/marketing/qrcode` | `curl -X POST "http://localhost:8080/sample/wechat-mp/marketing/qrcode" -H "Content-Type: application/json" -d "{\"scene\":\"camp_2026\",\"page\":\"pages/index/index\",\"envVersion\":\"release\",\"width\":430,\"lineColorR\":16,\"lineColorG\":120,\"lineColorB\":255}"` |
| **发送订单发货订阅消息** | `POST /sample/wechat-mp/marketing/subscribe-message` | `curl -X POST "http://localhost:8080/sample/wechat-mp/marketing/subscribe-message" -H "Content-Type: application/json" -d "{\"toUser\":\"oDemo_user_1\",\"templateId\":\"TMPL_ORDER_SHIPPED_001\",\"page\":\"pages/order/detail\",\"miniprogramState\":\"formal\",\"orderNo\":\"ORD20261224001\",\"expressCompany\":\"顺丰速运\",\"trackingNo\":\"SF1234567890\"}"` |

### 3.3 领域三：受管通用逃生舱与令牌管理 (`WechatMpGatewayController`)

| 功能场景 | 请求方式与路径 | 快速体验 cURL 命令 |
| :--- | :--- | :--- |
| **受管 POST 逃生舱生成 URL Scheme** | `POST /sample/wechat-mp/gateway/url-scheme` | `curl -X POST "http://localhost:8080/sample/wechat-mp/gateway/url-scheme" -H "Content-Type: application/json" -d "{\"jumpPath\":\"pages/activity/index\",\"jumpQuery\":\"id=88\",\"envVersion\":\"trial\",\"expireDays\":7}"` |
| **受管 GET 逃生舱查询订阅模板** | `GET /sample/wechat-mp/gateway/templates` | `curl "http://localhost:8080/sample/wechat-mp/gateway/templates"` |
| **查询当前访问令牌脱敏摘要** | `GET /sample/wechat-mp/gateway/token` | `curl "http://localhost:8080/sample/wechat-mp/gateway/token?appKey=mall"` |
| **强制刷新访问令牌（受冷却窗保护）** | `POST /sample/wechat-mp/gateway/token/refresh` | `curl -X POST "http://localhost:8080/sample/wechat-mp/gateway/token/refresh?appKey=mall"` |

### 3.4 领域四：多应用路由、动态 SPI 与热驱逐 (`WechatMpTenantAppController`)

| 功能场景 | 请求方式与路径 | 快速体验 cURL 命令 |
| :--- | :--- | :--- |
| **判断逻辑 `appKey` 是否存在** | `GET /sample/wechat-mp/apps/exists` | `curl "http://localhost:8080/sample/wechat-mp/apps/exists?appKey=mall"` |
| **按微信 `appId` 反向解析元数据** | `GET /sample/wechat-mp/apps/resolve-by-appid` | `curl "http://localhost:8080/sample/wechat-mp/apps/resolve-by-appid?appId=wx_tenant_clinic_001"` |
| **新增/更新动态租户配置并可选驱逐缓存** | `POST /sample/wechat-mp/apps/dynamic/upsert` | `curl -X POST "http://localhost:8080/sample/wechat-mp/apps/dynamic/upsert" -H "Content-Type: application/json" -d "{\"appKey\":\"tenant-vip\",\"appId\":\"wx_tenant_vip_001\",\"appSecret\":\"DEMO_VIP_SECRET\",\"enabled\":true,\"evictCache\":true}"` |
| **按 `appKey` 热驱逐并联动失效令牌** | `POST /sample/wechat-mp/apps/evict` | `curl -X POST "http://localhost:8080/sample/wechat-mp/apps/evict" -H "Content-Type: application/json" -d "{\"appKey\":\"tenant-vip\",\"evictAccessToken\":true}"` |
| **按 `appId` 反向热驱逐** | `POST /sample/wechat-mp/apps/evict-by-appid` | `curl -X POST "http://localhost:8080/sample/wechat-mp/apps/evict-by-appid" -H "Content-Type: application/json" -d "{\"appId\":\"wx_tenant_vip_001\"}"` |
| **全量清空动态缓存（保留静态 YAML 配置）** | `POST /sample/wechat-mp/apps/evict-all` | `curl -X POST "http://localhost:8080/sample/wechat-mp/apps/evict-all"` |
| **查看最近零凭据驱逐领域事件** | `GET /sample/wechat-mp/apps/evict-events` | `curl "http://localhost:8080/sample/wechat-mp/apps/evict-events"` |

---

## 4. 全真自动化回归命令

```bash
mvn test -pl ateng-boot-wechat-mp,ateng-boot-samples/ateng-boot-sample-wechat-mp -am -T 1C -nsu -B
```

> 详细架构原理、全景 API 速查矩阵与完整配置属性附录，请参阅核心 Starter 文档：[ateng-boot-wechat-mp README](../../ateng-boot-wechat-mp/README.md)。
