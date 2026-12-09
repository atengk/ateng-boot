# 72. 协同机器人通知底座官方API权威对齐、全场景加固、高可用容灾演进与样例闭环架构决策 (Notification Full-Scenario Hardening, Official API Alignment, High-Availability Failover & Sample Closed-Loop Architecture)

## 状态
`Accepted`

---

## 背景与痛点 (Context & Problem Statement)

在现代企业协同办公与云原生微服务监控运维中，机器人通知是系统异常触达、审批流转、CI/CD 构建与里程碑通报的关键枢纽。`ateng-boot-notification` 基于纯原生 JDK 17 与 Spring 6 基础设施，构建了涵盖钉钉（DingTalk）、企业微信（WeCom）、飞书（Feishu）与 Generic 自定义 Webhook 的多渠道通知底座。

然而，在对标三大主流协同办公平台官方最新开放 API 契约与大规模生产环境高并发、高可用容灾演进中，原底座暴露出以下深度场景痛点：

1. **企业微信与钉钉凭据签名治理隐患 (Credential & Signing Vulnerabilities)**：
   - 企业微信机器人 Webhook 仅使用 URL 中的 `key` 鉴权，官方原生不支持任何 `secret` URL 签名；历史代码中若误配 `secret` 会被盲目拼接到 URL 导致企微底层返回 `40058 (bad parameter)` 拒绝服务；
   - 钉钉安全设置中的加签参数（`timestamp` 与 `sign`）在采用标准 Java `URLEncoder` 进行百分号编码时，由于未做 RFC 3986 字符清洗（如空格转换为 `+` 而非 `%20`、`*` 未转译为 `%2A`、`~` 误转为 `%7E` 等），在极端边界签名计算下会导致钉钉鉴权签名校验失败（`310000 sign not match`）。
2. **飞书突发流控刚性硬编码与官方颜色契约残缺 (Feishu Burst Rate Limit & Palette Gap)**：
   - 飞书官方机器人对突发请求具有严格的并发令牌桶限制；原框架中飞书渠道的突发令牌桶容量硬编码为 5，高并发批量分发或业务突发报警时无法按业务实际配额弹性调整；
   - 飞书最新交互式卡片官方规范已全面支持 `wathet`（浅蓝色），而原底座 `CardColor` 枚举未对齐该官方主视觉色彩，影响卡片视觉层次表现。
3. **卡片按钮排版方向缺失与跨平台图文链接契约空白 (Layout & LinkMessage Missing)**：
   - 钉钉独立跳转 ActionCard 原生支持 `btnOrientation`（0-按钮竖直排列，1-按钮横向并排），原底座缺失该排版控制，导致长短按钮无法自适应并排；
   - 钉钉 `link` 消息、企业微信 `news` 图文消息与飞书交互式卡片均原生支持图文链接卡片（Title + Text/Description + MessageUrl + PicUrl），原底座缺乏一等公民 `LinkMessage` 模型与跨端自适应转译。
4. **单点网络抖动与单渠道瘫痪缺乏高可用容灾 (Single Point of Failure & Disaster Recovery)**：
   - 原架构中单次通知仅针对指定单一渠道发起呼叫。当目标平台发生 DNS 故障、网络抖动、HTTP 5xx 网关瘫痪或服务宕机时，报警或重要审批通知将直接丢失或抛出异常，缺乏声明式多渠道顺延故障转移（Cascade Failover）机制。
5. **本地图片资源防卫与样例工程场景覆盖不全 (Resource Safety & Sample Gap)**：
   - `ImageMessage` 缺乏直接接收本地 `File` 或 `Path` 的工业级卫语句防卫（防范零字节空文件与不存在路径）；样例工程缺少图文链接、卡片排版与故障转移的端到端集成用例。

---

## 决策内容与架构拓扑 (Decision & Architecture)

经由深度场景推演与设计树决策收敛，正式确立并落地 **“协同机器人通知底座官方API权威对齐、全场景加固、高可用容灾演进与样例闭环”** 架构演进：

```mermaid
flowchart TD
    subgraph ClientLayer["应用调用接入层 (Service / Controller / AOP / Alert)"]
        direction TB
        MSG_TEXT["TextMessage (文本 + @提醒)"]
        MSG_MD["MarkdownMessage (富文本渲染)"]
        MSG_CARD["CardMessage (卡片 + btnOrientation + WATHET)"]
        MSG_IMG["ImageMessage (Base64/File/Path 零字节防卫)"]
        MSG_LINK["LinkMessage (一等公民图文链接)"]
        ALERT_AOP["@NotifyAlert (声明式防风暴异常拦截)"]
    end

    subgraph TemplateFacade["NotificationTemplate 统一分发门面"]
        direction TB
        CHANNEL_RESOLVER["多渠道注册中心 (NotificationChannelRegistry)"]
        TRANSIENT_CHECK["临时/致命异常分类器 (isTransientException)"]
        FAILOVER_LOOP["多级主备故障转移引擎 (backupChannels 顺延降级)"]
        RATELIMIT_GUARD["本地并发/飞书突发令牌桶 (defaultFeishuBurstPermits)"]
    end

    subgraph ChannelAdapters["平台适配与协议转译层 (Payload Builders)"]
        direction TB
        DINGTALK["DingTalk (RFC 3986 加签 + link + ActionCard btnOrientation)"]
        WECOM["WeCom (secret 纯净化脱敏 + news 图文转译)"]
        FEISHU["Feishu (wathet 浅蓝卡片 + interactive 图文转译)"]
        GENERIC["Generic (通用开放 Webhook 规范转译)"]
    end

    subgraph NetworkLayer["物理外呼与远端协同平台"]
        DINGTALK_SVR["钉钉开放平台"]
        WECOM_SVR["企业微信开放平台"]
        FEISHU_SVR["飞书开放平台"]
    end

    ClientLayer --> TemplateFacade
    TemplateFacade --> CHANNEL_RESOLVER
    CHANNEL_RESOLVER --> FAILOVER_LOOP
    FAILOVER_LOOP --> RATELIMIT_GUARD
    RATELIMIT_GUARD --> ChannelAdapters
    ChannelAdapters --> NetworkLayer
```

### 1. 凭据治理与 RFC 3986 权威签名对齐
- **企业微信 Secret 纯净脱敏**：
  - 在 `NotificationChannelProperties` 与 `WeComPayloadBuilder` 中明确企微 Webhook 凭据边界：企微官方 Webhook 鉴权仅依赖 URL 中的 `key`，严禁拼接 `secret` 签名参数；
  - 自动在入参及注释中净化误配的 `secret`，彻底消除 `40058 (bad parameter)` 异常。
- **钉钉签名 RFC 3986 权威转译**：
  - 钉钉官方 HMAC-SHA256 签名计算后经 Base64 生成密文，必须采用严格符合 RFC 3986 的百分号转译（`+` 替换为 `%20`、`*` 替换为 `%2A`、`%7E` 替换为 `~`）；
  - 确保极端字符集与特殊字符在钉钉鉴权时 100% 通过校验，彻底消除 `310000 sign not match` 隐患。

### 2. 飞书令牌桶弹性治理与官方视觉色彩扩展
- **飞书突发令牌桶弹性配置 (`defaultFeishuBurstPermits`)**：
  - 新增 `ateng.boot.notification.default-feishu-burst-permits` 配置项（默认 5），允许生产高负载场景根据企业飞书机器人配额平滑上调突发令牌容量，防范瞬时报警被本地令牌桶熔断。
- **飞书官方浅蓝配色 (`CardColor.WATHET`)**：
  - `CardColor` 新增 `WATHET("wathet", "wathet", "#1E88E5", "wathet")`；
  - 针对飞书卡片权威映射为官方 `wathet`，针对钉钉与企微自动平滑降级为对应浅蓝 HEX 十六进制与经典蓝，保障跨平台视觉一致性。

### 3. 排版方向受控与一等公民图文链接
- **卡片按钮方向 (`CardButtonOrientation`)**：
  - 引入枚举 `CardButtonOrientation`（`VERTICAL("0")`、`HORIZONTAL("1")`）；
  - `CardMessage` 增加 `btnOrientation` 属性与链式构造，1:1 精确映射钉钉 ActionCard `btnOrientation`。
- **图文链接消息 (`LinkMessage`)**：
  - 继承 `NotificationMessage`，封装 `title`、`text`、`messageUrl`、`picUrl` 与 `@提醒` 契约；
  - 跨平台自适应构建：
    - **钉钉**：转译为官方 `{"msgtype":"link","link":{...}}` 原生图文；
    - **企业微信**：转译为官方 `{"msgtype":"news","news":{"articles":[{...}]}}` 单图文；
    - **飞书**：转译为官方 `{"msgtype":"interactive","card":{...}}` 交互式卡片（图文并茂 + 跳转按钮）；
    - **Generic**：构建标准 JSON `{"msgtype":"link",...}` 载荷。

### 4. 高可用顺延故障转移 (Cascade Failover)
- **多级备用渠道契约 (`backupChannels`)**：
  - `NotificationChannel` 与 `NotificationChannelProperties` 新增 `backupChannels` 列表配置；
  - 允许主渠道绑定多个候选备用渠道（如 `backupChannels: ["dingtalk-backup", "feishu-ops"]`）。
- **智能因果故障判定 (`isTransientException`)**：
  - 严格区分瞬态网络/服务异常与致命配置异常：
    - **瞬态异常（触发顺延转移）**：网络超时（`SocketTimeoutException`、`ConnectTimeoutException`）、连接拒绝、HTTP 5xx 网关与平台服务不可用；
    - **致命异常（立即熔断拦截）**：渠道未注册、参数语法校验失败、企业凭据非法（HTTP 4xx 业务鉴权失败），严禁无脑轮询备用渠道以防污染下游。
- **完整因果链保留**：故障转移若全链路耗尽，以链式异常抛出带有所有尝试渠道名称的 `NotificationException`，绝不吞咽任何异常。

### 5. 资源防卫与 1:1 端到端样例闭环
- **本地图片零字节与非法路径前置防卫**：
  - `ImageMessage.fromFile(File)` 与 `ImageMessage.fromPath(Path)` 标配严格卫语句（非空、存在性、非目录、正向大小 `> 0` 强校验），防止空文件导致平台解析崩溃；
- **1:1 场景集成测试与纯内存沙箱**：
  - `ateng-boot-sample-notification` 新增 `LinkMessageRequest`、`btnOrientation` 与 `backupChannels` 全场景 REST 接入点；
  - `SampleNotificationIntegrationTest` 依托纯内存 `MockWebServer` 100% 覆盖图文链接跨端转译、卡片横向排版、浅蓝主视觉与主备渠道故障转移集成测试。

---

## 架构细则与演进矩阵 (Detailed Specifications)

### 1. 特性与公共 API 演进矩阵

| 特性分类 | 特性名称 | 核心门面 / 注解 / 枚举 | 关键配置项 | 核心行为 / 契约说明 | 验证源头 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **消息模型** | 图文链接消息 | `LinkMessage` | - | 跨端自适应转译钉钉 link、企微 news 与飞书卡片 | `LinkMessageTest` / `SampleNotificationIntegrationTest` |
| **卡片排版** | 卡片按钮方向 | `CardButtonOrientation` | - | 映射钉钉 ActionCard `btnOrientation`（0-竖直/1-横向） | `CardMessageTest` / `SampleNotificationIntegrationTest` |
| **色彩契约** | 官方浅蓝主视觉 | `CardColor.WATHET` | - | 权威对齐飞书官方 `wathet`，跨端平滑降级 | `CardMessageTest` / `SampleNotificationIntegrationTest` |
| **高可用容灾** | 多渠道故障转移 | `NotificationTemplate` | `ateng.boot.notification.channels.<name>.backup-channels` | 主渠道瞬态网络/5xx 异常时顺延降级至备用渠道 | `NotificationTemplateTest` / `SampleNotificationIntegrationTest` |
| **流量治理** | 飞书突发令牌桶 | `NotificationProperties` | `ateng.boot.notification.default-feishu-burst-permits` | 飞书机器人突发令牌桶容量参数化（默认 5） | `NotificationPropertiesTest` |
| **资源安全** | 本地图片防卫 | `ImageMessage` | - | `fromFile` / `fromPath` 零字节与文件存在性前置拦截 | `ImageMessageTest` |
| **签名安全** | 钉钉 RFC 3986 签名 | `DingTalkPayloadBuilder` | - | 加签百分号编码遵循 RFC 3986（`%20` / `%2A` / `~`） | `DingTalkPayloadBuilderTest` |
| **凭据安全** | 企微 Secret 纯净化 | `NotificationChannelProperties` | - | 废除企微误配 `secret` 签名，彻底杜绝 40058 异常 | `NotificationChannelPropertiesTest` |

---

## 效果与收益 (Consequences & Benefits)

1. **官方开放平台 100% 契约自洽**：
   钉钉 RFC 3986 签名与 ActionCard 横向排版对齐官方规范；飞书 `wathet` 浅蓝色卡片与突发令牌桶弹性调优；企微 Secret 脱敏杜绝参数非法异常。
2. **企业级高可用与告警零丢失**：
   引入主备渠道顺延故障转移体系，防御单公网服务商瘫痪或内网网关抖动，确保生产高危监控告警必达。
3. **零臃肿与纯原生一致性**：
   全部基于 JDK 17 与 Spring 6 原生设施构建，无第三方重型工具包污染，100% 保持内存真明文与受管生命周期安全。

---

## 演进注记 (Spec #1041 Evolution Note, 2026-11-17)

1. **配置路径勘误与归位**：原 2.1 节所述 `ateng.boot.notification.default-feishu-burst-permits` 实为嵌套属性路径，正式对外契约统一归位至 `ateng.boot.notification.rate-limit.default-feishu-burst-permits`（归属 `NotificationRateLimitProperties`）；异步发信统一复用 Core 底座受管 `taskExecutor`（`ateng.boot.async.*`）与 `AsyncUtil.getExecutor()`，模块自身不设 `async` 配置节。
2. **三端协议权威加固与通用防重放升级**：
   - 钉钉/飞书/企微/通用出站全面采用 `URI.create` 传入不可变 URI 严防 RestClient 二次编码；补齐钉钉 `singleURL` 非空保底、企微 `card_action` 必填对齐与三端官方业务错误码精准分类；
   - `GenericWebhookNotificationProvider` 废弃并移除明文头 `X-Webhook-Secret`，升级为 `X-Webhook-Timestamp` + `X-Signature-SHA256` HMAC 防重放头，配合 `NotificationSignUtil.verifyGenericWebhook` 常量时间比对验签；
   - `AbstractNotificationProvider` 定制超时 `RestClient` 缓存引入基于 `ReentrantLock` 的容量 256 LRU 与 `NotificationChannelEvictEvent` 渠道热更新驱逐联动。
3. **跨端图片防 OOM 与分布式双滑窗限流**：
   - `ImageMessage` 扩展 `imageKey` 与公网 `imageUrl` 跨端自适应降级，并基于 `ateng.boot.notification.max-image-size` 在 Base64 解码分配堆内存前执行长度预检防 OOM；
   - 基于 `<optional>true</optional>` 引入 Spring Data Redis 并在 `AtengNotificationAutoConfiguration` 中通过 `NoneNestedConditions` 互斥装配 `RedisNotificationRateLimiter`（单次原子 Lua 脚本同时校验分钟窗与秒级突发窗，支持 `redis-key-prefix` 与 `fail-open-on-redis-error`）。
4. **受管调度、并发广播与离线自洽体验闭环**：
   - 清除主源码全部 `Executors` / `new Thread` / `ForkJoinPool.commonPool()`，改由 Spring 受管 `notificationAlertTaskScheduler`（`ThreadPoolTaskScheduler`）驱动防风暴聚合与四维 `AsyncContext` 快照跨窗还原，并支持 `@NotifyAlert.detailUrl` 与 `alert.detail-url` `${traceId}` 插值跳转；
   - `NotificationOperations` / `NotificationTemplate` 新增 `sendBroadcast` / `sendBroadcastAsync` 对称并发广播门面，实现 Fail-Fast 校验、去重保序与单点故障隔离；
   - `ateng-boot-sample-notification` 新增 `@Profile("!local")` 离线仿真网关 `NotificationMockGatewayController` 与 `MockWebhookRecordStore`，默认指向本机端口仿真端点实现零外部依赖端到端体验。

---

## 演进注记 (Spec #1225 Evolution Note, 2026-12-10)

针对企业多租户动态渠道试发、集群密钥轮换热失效、多 Pod 防风暴协同与消息体防注入合规缺口（对应 GitHub Issue `#1225`），经设计推演确立以下不可逆接口契约与架构权衡（将在实施阶段同步落地并由 `ateng-boot-sample-notification` 闭环验证）：

1. **门面直传 `NotificationChannel` 重载与执行边界**：
   - 在 `NotificationOperations` 与 `NotificationTemplate` 中直接补充 `NotificationChannel` 重载（覆盖 `send`、`sendAsync`、`sendAfterCommit` 与 `sendTemplate`），保持既有多参数重载风格而非另起 `sendWithChannel` 同义方法（同时保留既有 5 参/9 参 `NotificationTemplate` 构造器，确保 `ateng-boot-sample-admin` 的 `RecordingNotificationTemplate` 零破坏兼容）；
   - 直传模式严禁将临时 `NotificationChannel` 写入全局 `NotificationChannelRegistry`，并**跳过 `backupChannels` 顺延故障转移**以暴露单渠道试发真实状态，同时保留 `NotificationRateLimiter` 频控与 `NotificationSendEvent` 生命周期事件发布。
2. **注册中心动静物理隔离、有界 LRU+TTL 与 Redis 集群热驱逐**：
   - `NotificationChannelRegistry` 将静态 YAML 配置池与 `NotificationChannelProvider` 懒加载动态缓存物理隔离：`getAll()` / `size()` 严格仅返回静态池（根治 `ateng-boot-observability` 中 `NotificationSafeHealthIndicator` 误把动态租户渠道纳入健康探测的泄漏隐患）；`has()` 兼容检查静态池与未过期动态缓存；动态缓存依托本模块内聚的 `ReentrantLock` 有界 LRU+TTL 容器实现（`ateng.boot.notification.registry.*`，默认 `dynamic-cache-max-size=1024`、`dynamic-cache-ttl=30m`，TTL `<= 0` 或 `null` 仅走容量淘汰，不做负缓存），保持变更聚焦于通知模块而不横向修改 `ateng-boot-core`/`ateng-boot-sms`；
   - `NotificationOperations` / `NotificationTemplate` 新增 `evictChannelCache` / `evictAllChannelCache`（注册中心对称暴露 `evictDynamic` / `evictAllDynamic` / `dynamicSize`）；扩展 `NotificationChannelEvictEvent`（保留既有 3 参构造器向后兼容，新增 `fromCluster` 与 `clearAll` 标记），引入 `NotificationChannelEvictBroadcaster` / `RedisNotificationChannelEvictBroadcaster`（携带 `nodeId` 防回环）与 `NotificationChannelEvictListener`，仅由动态缓存驱逐动作触发跨节点广播（本地静态 `register`/`unregister` 保持单机作用域），并修复 `AbstractNotificationProvider` 对 `clearAll=true` 联动清空定制超时 `RestClient` 缓存。
3. **分布式 `@NotifyAlert` Leader-Pod 防风暴协同与向后兼容默认开关**：
   - 权衡“Redis ZSet 持久化快照 + 全集群定时轮询”与“Leader-Pod 抢窗调度”后，采用 **Leader-Pod 调度 + Cluster Hash Tag 双键原子消费**方案：通过 `{fingerprint}:active`（`PX = windowMs`，存放 `windowId`）原子竞选首发 Leader Pod，其余 Pod 原子累加 `{fingerprint}:count:{windowId}`（`PX = windowMs + 60s` 宽限期防 Leader 调度微延迟丢数并保障宕机自动 TTL 回收），Window 到期后由 Leader Pod 的受管 `TaskScheduler` 原子读取并清理计数发送 `【告警汇总】`（`reset()` 仅清理本节点持有窗口关联键，严禁 `KEYS *`）；
   - `NotificationAlertProperties` 新增 `distributed=false`、`redis-key-prefix="ateng:notification:alert:storm:"` 与 `fail-open-on-redis-error=true`（Redis 异常时平滑降级为单机内存窗口抑制）；为严守向后兼容，`rate-limit.distributed` 与 `alert.distributed` 均保持默认 `false`，当容器存在 `StringRedisTemplate` 且未开启分布式模式时输出明确的集群风险启动提示。
4. **无按钮卡片降级 Markdown、未授权提及中和与 `TemplateRenderUtil` 统一**：
   - 鉴于企微 `template_card` 与钉钉 `actionCard` 在开放平台协议层强制校验 `card_action` / `singleURL` 非空（直接删字段会导致真实平台网关拒收），新增 `ateng.boot.notification.card-action-fallback-strategy` 与枚举 `CardActionFallbackStrategy`（`DOWNGRADE_TO_MARKDOWN` [默认] / `FALLBACK_DEFAULT_URL` / `OMIT_ACTION`）：仅当存在非空 `singleActionUrl` 或有效非空 `url` 按钮时才输出交互卡片，否则默认降级为原生 `markdown`（企微保留 `<font color>` 标题色与 `@`、钉钉保留标题/主图与 `@`），彻底消除向用户静默注入 `https://work.weixin.qq.com` 与 `https://open.dingtalk.com` 假链接的痛点；
   - 在 `WeComMarkdownSanitizer` 与 `FeishuPayloadBuilder` 中，于 `MentionTarget` 显式授权注入**之前**对原始正文内未授权 `<@all>` / `<@userId>` 中和为 `@\u200B$1`、对飞书 `<at ...>...</at>` 去标签中和为纯文本（空标签转 `@\u200Ball`），受 `ateng.boot.notification.sanitize-untrusted-mentions`（默认 `true`）控制；
   - `NotificationTemplateRenderer` 新增向后兼容的 `default render(content, vars, ChannelEscapeMode)` 默认方法，`SimpleNotificationTemplateRenderer` 底层收敛委托至 Core `TemplateRenderUtil`（默认 `MissingVariableStrategy.KEEP` 保向后兼容，对 `MarkdownMessage`/`CardMessage` 正文按 `ChannelEscapeMode.MARKDOWN` 执行防注入转义）。
