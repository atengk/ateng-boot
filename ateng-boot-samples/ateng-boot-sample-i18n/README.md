# ateng-boot-sample-i18n 国际化多语言与多租户体验工程

> 专注于演示与自验 `ateng-boot-i18n` 在企业级多语言与多租户 SaaS 场景下的动态词条叠加、语言协商优先级、`ETag` 增量导出、在线热失效与枚举字典联动、异常与校验占位符转译、受管异步上下文透传及 Excel 国际化表头导出全链路闭环。

---

## 1. 快速启动与服务端口

- **默认 HTTP 端口**：`8080`（可在 `src/main/resources/application.yml` 中修改）
- **启动方式**：
  ```bash
  # 方式一：IDE 中运行 SampleI18nApplication.java 的 main 方法
  # 方式二：命令行启动
  mvn spring-boot:run -pl ateng-boot-samples/ateng-boot-sample-i18n
  ```

---

## 2. 运行环境与双模切换

- **默认/CI 模式**：内置 `@Profile("!local")` 排除 `RedisAutoConfiguration` 与 `RedisRepositoriesAutoConfiguration`，自动启用 `DynamicMessageSource` 本地 Caffeine L1 缓存与 `LocalI18nInvalidationBroadcaster` 单机事件广播，搭配 `InMemoryTenantI18nStore` 内存多租户词库桩即可 100% 离线自洽运行；
- **Local 真实模式**：如需联调真实 Redis Hash L2 缓存（含空值哨兵与熔断冷却）及 Redis Pub/Sub 跨实例广播，复制 `src/main/resources/application-local.example.yml` 为 `application-local.yml` 并填入真实 Redis 连接参数（已被 `.gitignore` 忽略，CI 零风险），附加 `-Dspring-boot.run.profiles=local` 启动即可自动切换为 `RedisI18nL2CacheStore` + `RedisI18nInvalidationBroadcaster`。

---

## 3. 核心 Controller 接口与一键体验

应用按业务领域拆分为 **3 大高内聚场景控制器**（全部遵循 `Result<T>` 显式响应与 JSR-303 DTO 入参防卫），并自动挂载 `ateng-boot-web` 枚举字典端点：

### 3.1 领域一：动态词条检索、多租户叠加与 ETag 热更新 (`I18nMessageController`)

| 功能场景 | 请求方式与路径 | 快速体验 cURL 命令 |
| :--- | :--- | :--- |
| **查询平台基线或租户覆写词条** | `GET /sample/i18n/messages/lookup` | `curl "http://localhost:8080/sample/i18n/messages/lookup?code=console.brand&tenantId=tenant-vip&lang=en-US"` |
| **验证静态 ResourceBundle 保底回退** | `GET /sample/i18n/messages/lookup` | `curl "http://localhost:8080/sample/i18n/messages/lookup?code=static.platform.copyright&lang=en-US"` |
| **导出全量生效词典与 ETag 摘要** | `GET /sample/i18n/messages/effective` | `curl "http://localhost:8080/sample/i18n/messages/effective?tenantId=tenant-vip" -H "X-Locale: zh-CN"` |
| **在线改词条并触发 L1/L2/广播失效** | `POST /sample/i18n/messages/update` | `curl -X POST "http://localhost:8080/sample/i18n/messages/update" -H "Content-Type: application/json" -d "{\"scope\":\"default\",\"locale\":\"en-US\",\"code\":\"enum.OrderPaymentStatusEnum.PENDING\",\"message\":\"Awaiting Settlement\"}"` |
| **全量清理 L1/L2 缓存并群发通知** | `POST /sample/i18n/messages/invalidate-all` | `curl -X POST "http://localhost:8080/sample/i18n/messages/invalidate-all"` |

### 3.2 领域二：全局异常、自定义防覆盖与校验占位符 (`I18nErrorController`)

| 功能场景 | 请求方式与路径 | 快速体验 cURL 命令 |
| :--- | :--- | :--- |
| **状态码默认 `IResultCode#getMessageKey()` 转译** | `GET /sample/i18n/errors/bad-request` | `curl "http://localhost:8080/sample/i18n/errors/bad-request" -H "X-Locale: en-US"` |
| **显式 `messageKey` 与 `{0}` 占位符替换** | `GET /sample/i18n/errors/stock-conflict` | `curl "http://localhost:8080/sample/i18n/errors/stock-conflict?sku=SKU-9527&lang=en-US"` |
| **显式自定义文案防覆盖验证 (`customMessage`)** | `GET /sample/i18n/errors/custom-lock` | `curl "http://localhost:8080/sample/i18n/errors/custom-lock" -H "X-Locale: en-US"` |
| **Bean Validation `{i18n:...}` 校验消息透传** | `POST /sample/i18n/errors/checkout` | `curl -X POST "http://localhost:8080/sample/i18n/errors/checkout" -H "X-Locale: en-US" -H "Content-Type: application/json" -d "{}"` |

### 3.3 领域三：语言协商、异步透传、枚举联动与 Excel 表头 (`I18nIntegrationController` + `EnumDictionaryController`)

| 功能场景 | 请求方式与路径 | 快速体验 cURL 命令 |
| :--- | :--- | :--- |
| **探测 Query > Header > Accept-Language 优先级** | `GET /sample/i18n/integration/locale-probe` | `curl "http://localhost:8080/sample/i18n/integration/locale-probe?lang=en-US" -H "X-Locale: zh-CN"` |
| **验证 Core 线程池异步 Locale + 租户双维度透传** | `GET /sample/i18n/integration/async-lookup` | `curl "http://localhost:8080/sample/i18n/integration/async-lookup?code=console.brand&tenantId=tenant-vip" -H "X-Locale: en-US"` |
| **导出并检验 Excel 动态国际化表头** | `GET /sample/i18n/integration/excel-headers` | `curl "http://localhost:8080/sample/i18n/integration/excel-headers" -H "X-Locale: en-US"` |
| **查询支持动态刷新失效的本地化枚举字典** | `GET /api/system/enums/orderPaymentStatus` | `curl "http://localhost:8080/api/system/enums/orderPaymentStatus" -H "X-Locale: en-US"` |

---

## 4. 全真自动化回归命令

```bash
mvn test -pl ateng-boot-i18n,ateng-boot-samples/ateng-boot-sample-i18n -am -T 1C -nsu -B
```

> 详细原理机制、全景 API 速查矩阵与完整配置属性清单，请参阅核心 Starter 文档：[ateng-boot-i18n README](../../ateng-boot-i18n/README.md)。
