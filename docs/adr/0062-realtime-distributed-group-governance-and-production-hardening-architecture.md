# 62. 实时通信分布式群组治理、离线消息可靠重放、会话级限流防刷与双向契约架构决策 (Realtime Distributed Group Governance, Offline Reliable Replay, Session-Level Rate Limiting & Bidirectional Contract Architecture)

## 状态
`Accepted`

> **演进注记**：在本文档确立的分布式群组、离线消息、限流与 `#1224` 多端点/短票据/合流架构之上，后续围绕全量安全协议加固、高并发分段锁与单调时钟限流、集群 `StringCodec`/前缀隔离/纯只读 CQS 心跳 CAS/死节点群组级联清场、离线 Lua 原子拉删、`RealtimeTemplate` 全对称门面以及 10 项低基数 Micrometer 指标与双轨健康探针的工业级深度演进，请一并参阅 [ADR-0130](./0130-realtime-security-concurrency-cluster-and-observability-hardening-architecture.md)。

---

## 背景与痛点 (Context & Problem Statement)

在 [ADR-0036](./0036-realtime-cluster-and-distributed-coordination.md) 中，`ateng-boot-realtime` 确立了全双工 WebSocket 与半双工 SSE 双规合一底座，以及基于 Redis Pub/Sub 的防反射广播和优雅停机机制。但在深入高频交互、大规模在线群聊、大模型打字机流式重连以及长连接安全防御等企业级真实场景中，暴露出以下关键系统瓶颈与功能盲区：

1. **分布式群组与房间成员感知盲区 (Distributed Group & Presence Blindspots)**：
   原 `RealtimeGroupManager` 仅在本地 JVM 内存中维护群组映射。虽然通过 Redis Pub/Sub 实现了跨节点下发，但当调用 `getGroupMemberCount(groupId)` 或 `getGroupSessions(groupId)` 时，仅能获取当前单实例的连接，无法感知集群全域房间总人数与在线成员清单；且缺少集群全域房间解散通知契约。
2. **多节点离线消息孤岛与 SSE 断点重放缺失 (Offline Message Silos & SSE Resumption Gap)**：
   默认离线消息提供者仅有内存实现（`InMemoryRealtimeOfflineMessageProvider`）。在微服务集群部署时，用户 A 离线在节点 1 接收暂存，上线连接到节点 2 时由于内存隔离无法拉取；且 W3C 原生 EventSource 客户端重连携带的 `Last-Event-ID` 标头未被利用，无法实现断线增量事件的无损重放。
3. **上行无界泛洪与长连接 DoS 攻击风险 (Upstream Message Flood & DoS Vulnerability)**：
   外层网关（如 Nginx）仅能在握手阶段限流。一旦长连接建立，客户端可以不受频控地每秒发送成千上万个数据帧，直接穿透至 JSON 解析与反射路由，极易造成服务实例 CPU 耗尽与线程饥饿。
4. **上行路由单向限制与 RPC 回执样板代码 (One-Way Action Limitation & RPC Boilerplate)**：
   `@RealtimeAction` 方法的返回值被直接丢弃，若业务需要向请求方回执应答（如 ACK 或业务结果 `Result<T>`），必须手动注入 `RealtimeTemplate` 显式调用 `sendToSession`，缺乏标准化的 Request-Response 双向通信机制。
5. **长连接上下文断层与 MDC 追踪断流 (Context Disconnect & Lost TraceId)**：
   握手阶段解析出的用户与租户身份未在分发器调度时自动挂载至当前执行线程，导致 `@RealtimeAction` 业务方法无法直接使用 `UserContextHolder`、`TenantContextHolder` 与结构化日志 `MDC.get("traceId")`。
6. **多模态二进制帧处理空白 (Binary Message Routing Void)**：
   原生 `handleBinaryMessage` 仅作为活跃时间刷新存根，面对现代语音大模型流式输入（ASR）、Protobuf 工业协议与文件切片上行缺乏轻量解耦的专职 SPI。

---

## 决策内容与架构拓扑 (Decision & Architecture)

基于纯原生、零臃肿与分层防卫原则，我们在 `ateng-boot-realtime` 中全面构建 **分布式群组治理、离线存储闭环、会话级限流防刷与双向契约架构**：

```mermaid
flowchart TD
    subgraph ClientLayer["多端客户端接入层"]
        WsClient["WebSocket 客户端 (多端/多Tab)"]
        SseClient["EventSource 客户端 (支持 Last-Event-ID)"]
    end

    subgraph EdgeGuard["传输边界与会话级流量防卫"]
        SessionRateLimiter["SessionRateLimiter (无锁纳秒级滑动窗口限流器)"]
        WsDecorator["ConcurrentWebSocketHandlerDecorator (512KB 缓冲区)"]
    end

    subgraph CoreEngine["实时调度与上下文生命周期引擎"]
        WsHandler["AtengWebSocketHandler"]
        Dispatcher["RealtimeMessageDispatcher (MDC + User/TenantContext 自动绑定与清理)"]
        ActionEngine["@RealtimeAction 路由引擎 (支持返回值自动打包 {event}:reply 与异常转译)"]
        BinarySPI["RealtimeBinaryMessageListener SPI (二进制流正交路由)"]
        SseController["AtengSseController (增量重放与只读窥探)"]
    end

    subgraph StorageAndCluster["分布式状态协同与存储底座 (ateng-boot-redis 可选协作)"]
        RedissonGroupManager["RedissonRealtimeGroupManager<br>(双向 Redis Set: group:{id} & session:{key}:groups)"]
        RedissonOfflineProvider["RedissonRealtimeOfflineMessageProvider<br>(Redis ZSet: 有界时间序存储与 TTL 淘汰)"]
        PubSubBus["Redis Pub/Sub 广播总线 (带 sourceNodeId 防反射风暴)"]
    end

    WsClient -->|文本/JSON 上行| SessionRateLimiter
    SessionRateLimiter -- "超限警告 429 / 恶意熔断 4005" --> WsClient
    SessionRateLimiter -- "放行" --> WsHandler
    WsClient -->|二进制上行| WsHandler
    WsHandler -->|二进制帧| BinarySPI
    WsHandler -->|JSON 文本帧| Dispatcher
    Dispatcher --> ActionEngine
    ActionEngine -->|自动回执 {event}:reply| WsDecorator
    WsDecorator --> WsClient

    SseClient -->|GET /sse/realtime?Last-Event-ID=...| SseController
    SseController -->|ZRANGEBYSCORE 只读窥探重放| RedissonOfflineProvider

    CoreEngine --> RedissonGroupManager
    CoreEngine --> RedissonOfflineProvider
    CoreEngine --> PubSubBus
```

---

## 核心设计与防线展开 (Core Design & Safeguards)

### 1. `ateng-boot-redis` 可选协作与依赖零臃肿
- **依赖声明契约**：在 `ateng-boot-realtime/pom.xml` 中将裸 `org.redisson:redisson` 升级为 `ateng-boot-redis`（标记为 `<optional>true</optional>`），统一复用已纳管的 `RedissonClient`、`RedisUtil` 与原子执行能力；
- **优雅自适应降级**：通过 `@ConditionalOnClass(RedissonClient.class)` 与 `@ConditionalOnBean` 守卫，无 Redis 依赖时 100% 平滑退回单机纯内存自洽（`StandaloneRealtimeClusterBroadcaster`、`RealtimeGroupManager`、`InMemoryRealtimeOfflineMessageProvider`），保证底座零膨胀。

### 2. 双向 Set 分布式群组治理与全域解散协议 (`RedissonRealtimeGroupManager`)
- **双向 Redis Set 索引结构**：
  - 正向成员索引：`ateng:realtime:cluster:group:{groupId}`，集合内存储 `SessionKey.toString()`；
  - 反向所属索引：`ateng:realtime:cluster:session:{sessionKey}:groups`，集合内存储该会话加入的全部 `groupId`；
- **全域在线感知**：提供 `getClusterGroupMemberCount(groupId)` 与 `getClusterGroupMembers(groupId)`，通过 Redis SCARD 与 SMEMBERS 获取全集群跨节点房间实时总人数与完整成员坐标；
- **级联清理与解散通知**：
  - 会话注销、心跳超时或节点停机时，依据反向索引原子清除其所在的所有群组成员记录；
  - `RealtimeTemplate.dismissGroup(groupId)`：原子删除 Redis 正向群组 Set，并通过 Redis Pub/Sub 广播 `RealtimeClusterPacket.DISMISS_GROUP`，全集群各节点本地解散该房间并向下游连接推送标准 `group_dismissed` 系统事件。

### 3. Redis ZSet 有界离线存储与 SSE `Last-Event-ID` 只读重放 (`RedissonRealtimeOfflineMessageProvider`)
- **有序存储与时间序索引**：采用 Redis ZSet `ateng:realtime:offline:{userId}`，以消息创建毫秒级时间戳作为 `score`，确保时序严格单调递增；
- **双重有界防爆仓防线**：单次写入原子执行 `ZREMRANGEBYRANK 0 -(maxMessages)` 保障 FIFO 淘汰，结合 Redis 键级 `EXPIRE` 注入强类型 `ttl`（默认 7 天），从物理根源防御存储泄漏；
- **W3C SSE 断点续传**：`AtengSseController` 接收 `Last-Event-ID`，通过 `ZRANGEBYSCORE (lastTimestamp, +inf)` 执行**只读窥探（Read-Only Peek）**推流重放，既支持多端同时接入重放，又规避了破坏性读取导致的消息丢失。

### 4. 会话级内存滑动窗口限流与两阶梯防御 (`SessionRateLimiter`)
- **零网络延迟频控**：在每个 `RealtimeSession` 内部维护无锁原子滑动计数器，纯在本地易失性内存执行，吞吐超数十万次/秒且对 Redis 零压力；
- **阶梯式惩罚处置**：
  - **第 1 阶（超限丢弃与警告）**：超出 `ateng.boot.realtime.websocket.rate-limit.max-requests-per-second` 时直接丢弃当前请求帧，原路返回 `event: "error", code: 429` 警告通知；
  - **第 2 阶（恶意熔断与强制排空）**：同一连接连续 3 次触发超限或瞬时超过阈值 3 倍时，服务端判定为恶意泛洪或代码死循环，主动发送 RFC 6455 应用层专用关闭码 `4005 (RATE_LIMIT_EXCEEDED)` 并物理切断长连接。

### 5. `@RealtimeAction` 双向契约与因果异常转译
- **透明 Request-Response 回发**：客户端上行携带 `id`（请求序列号）与 `event`；当业务方法返回非 `null`/非 `void` 结果时，分发器自动组装下行 `RealtimeMessage`，保持原 `id`，事件名默认为 `{event}:reply`，原路推回发送方；
- **受管业务异常保底**：当业务方法抛出 `BusinessException` 时，分发器就地捕获并转译为 `Result.failure(e.getResultCode(), e.getMessage())` 下发给客户端，杜绝未捕获异常引发长连接崩溃。

### 6. 四维上下文确定性装配与优雅停机清场
- **分发器全链路透传**：`RealtimeMessageDispatcher` 在调度前，提取消息 `traceId` 注入 MDC，并将 `RealtimeSession` 的 `userId` 与 `tenantId` 填充至 `UserContextHolder` 与 `TenantContextHolder`；执行后在 `finally` 中严格调用 `clear()`，彻底杜绝跨长连接复用线程池时的脏读；
- **优雅停机反向批量注销**：在 `SmartLifecycle` Phase 1~2 停机阶段，`RedissonRealtimeGroupManager` 批量反注册本节点纳管的全部群组成员，消除停机遗留的幽灵节点成员。

### 7. 生产级增量巩固演进（#969 专题）
1. **事务提交后感知推送（`*AfterCommit`）与排除发送方组播（`*Except`）**：
   - `RealtimeTemplate` 新增 `sendToSessionAfterCommit`、`sendToUserAfterCommit`、`sendToGroupAfterCommit`、`sendToTenantAfterCommit`、`sendToAllAfterCommit`：基于 `TransactionSynchronizationManager` 在活跃事务期间冻结消息上下文元数据并捕获 Core 四维上下文快照，待 `COMMIT` 成功后于 `afterCommit` 恢复并下发，末尾 `finally` 确定性清理（事务回滚不触发，无活跃事务自动同步降级立即执行）；
   - 新增 `sendToUserExcept`、`sendToGroupExcept`、`sendToAllExcept` 重载及 `RealtimeClusterPacket.excludeSessionKeys`，在单机与 Redis Pub/Sub 跨节点下发全链路中精确跳过排除会话集合，配套 `SessionKey.format()` / `SessionKey.parse()` 支持含冒号用户坐标的安全反序列化，彻底避免群聊/多端协同的自身回显。
2. **上行强类型 DTO 校验与 `RealtimeActionInterceptor` 责任链拦截**：
   - `RealtimeMessageDispatcher` 在绑定 `@RealtimeAction` 业务 DTO 后，经静态辅助方法封装自动执行 `ValidatorUtil.validate(arg)` Fail-Fast 校验，违规时原地回发 HTTP 400 语义 `{event}:reply` 错误帧并保持连接存活；
   - 引入支持 Spring `@Order` 编排的 `RealtimeActionInterceptor` SPI（`preHandle` / `afterCompletion`），保障已放行链路的 `afterCompletion` 以逆序执行且早于四维上下文 `finally { clear(); }`。
3. **集群节点心跳租约、防崩溃幽灵在线与分布式群组级联清理（`RedissonClusterMetricsReporter` / `RedissonRealtimeClusterBroadcaster` / `RedissonRealtimeGroupManager`）**：
   - `RedissonClusterMetricsReporter` 节点度量 Redis Hash 值格式从纯数字升级为 `"{count}:{timestampMillis}"`（`ClusterNodeHeartbeatSupport`，向下兼容旧版纯数字条目），以 `max(3 * metricsInterval, 15s)` 作为失联租约上限，在 `reportMetrics()` 与 `getClusterOnlineCount()` 巡检期间惰性 `remove` 崩溃/强制 `kill -9` 死节点，并同步清理死节点关联的 `ateng:realtime:cluster:nodes:users:{userId}` 残留（基于 `node-users:{nodeId}` 反向索引与 `RKeys` 扫描兜底）；
   - `RedissonRealtimeClusterBroadcaster` 摒弃跨节点加减计数器，改用 `ReentrantLock` 分段锁与 `localUserSessions` 幂等维护节点维度的用户在线连接数，并在 `isUserOnline(userId)` 关联校验节点心跳存活状态及自动剔除失联死节点记录，彻底根除节点硬崩溃后的幽灵在线（确保无存活连接的用户恢复离线态并触发 `RealtimeOfflineMessageProvider`）；
   - 重写 `RedissonRealtimeGroupManager#clear()`，在清空本地映射前逐一调用 `leaveAllGroups(sessionKey)` 级联清理本节点会话在 Redis 中的正反向群组 Set 索引（保留其余集群节点成员不受影响）。
4. **离线消息 ZSet 单次 Lua 原子裁切、重连自动补发与虚拟线程防 Pinning（ADR-0029）**：
   - `RedissonRealtimeOfflineMessageProvider#saveOfflineMessage` 合并为单次 `RScript#eval`（`StringCodec.INSTANCE`）Lua 原子脚本，按序完成 `ZADD`、`ZREMRANGEBYRANK key 0 -(maxMessages + 1)` 与 `PEXPIRE key ttlMillis`，彻底消除多 RTT 窗口并发竞态与游离永生 Key；
   - `InMemoryRealtimeOfflineMessageProvider` 彻底移除全部 `synchronized` 关键字，改为每用户独立 `UserMailbox` + `ReentrantLock` 保护与 `retired` 状态重试闭环，严格在 `finally` 中判定 `isHeldByCurrentThread()` 后解锁，契合 JDK 21+ 虚拟线程防 Carrier Pinning 契约；
   - 新增配置开关 `ateng.boot.realtime.offline.auto-push-on-connect`（默认 `false`），在 `AtengWebSocketHandler#afterConnectionEstablished` 注册成功后针对实名认证用户自动拉取并按序补发离线消息；若下发中途异常，立即将失败项及后续未投递项按序回存以保障零丢消息。

### 8. 多账号鉴权隔离、对称身份归一化与跨域防呆演进（#1199 专题）
1. **单实例单域 `loginType` 隔离与动态 `StpLogic` 解析**：
   - `ateng.boot.realtime.auth.login-type` 未配置或为 `"login"` 时严格回退默认 `StpUtil`，不隐式继承 `ateng.boot.satoken.primary-login-type`，保障存量单体系应用 100% 向后兼容与 `SessionKey` 三维坐标纯净；
   - 配置自定义 `login-type` 时，每次握手鉴权按 `RealtimeStpLogicResolver`（可选 SPI）> Spring 容器 `StpLogic` Bean > `SaManager.getStpLogic(loginType, false)` > `LoginHelper.getStpLogic(loginType)`（仅当类路径存在 `ateng-boot-satoken`）顺序动态解析目标 `StpLogic`；仅引入纯 `sa-token-core` 且目标 `loginType` 未注册时直接拒绝握手并打印 `WARN` 日志，严禁私自实例化污染 `SaManager`。
2. **统一三阶令牌提取（`RealtimeTokenExtractor`）与 `StpLogic.getTokenName()` 自动感知**：
   - 将原分散在 `AtengHandshakeInterceptor` 与 `AtengSseController` 的 Query -> Header -> Cookie 凭据提取收敛至 `RealtimeTokenExtractor`，新增可选配置 `ateng.boot.realtime.auth.token-name` 作为三阶最高优先级统一令牌名（Cookie 阶段替换默认 `"satoken"` 兜底，Query `tokenQueryParamNames` 与 Header `headerName` 保留为安全次级回退，Header 兼容裸值与 `tokenPrefix`）；
   - 未显式配置 `auth.token-name` 且引入 Sa-Token 时，自动探测目标 `StpLogic.getTokenName()` 并纳入三阶优先提取候选，既消除自定义 `tokenName` 体系的重复配置，又修复默认 `Header: satoken` 握手盲区。
3. **对称复合 `loginId` 归一化（`RealtimeUserIdResolver` / `RealtimeUserIdentity`）与租户作用域强退**：
   - 引入 `@FunctionalInterface` SPI `RealtimeUserIdResolver`（单抽象方法 `resolveUserId(loginType, loginId)` + `default resolveTenantId` + `default resolve(loginType, loginId, loginUser)` 返回不可变 `RealtimeUserIdentity(userId, tenantId)`），使 `SaTokenRealtimeAuthProvider` 握手与 `RealtimeSaTokenListener` 下线事件共享同一归一化规则，并在配置自定义 Bean 时以业务映射为绝对优先；
   - 默认实现 `DefaultRealtimeUserIdResolver` 在无 `LoginUser` 回退场景下仅当首个 `_` 前缀可解析为合法 `Long` 时拆分为 `(userId, tenantId)`，避免无租户含下划线用户名（如 `user_abc`）在强退侧被误拆；
   - `RealtimeSaTokenListener` 严格校验事件 `loginType` 匹配后再联动强退，保持按用户+租户维度切断全部长连接的轻量契约，并同步补齐 `RealtimeTemplate.kickoutUser(userId, tenantId, status)` 与集群 `KICKOUT` 信令 `tenantId` 过滤（`tenantId == null` 保持既有全租户踢人语义）。
4. **WebSocket/SSE 跨域配置统一与高危通配符防呆**：
   - 保持 `ateng.boot.realtime.cors.allowed-origins` 默认 `["*"]` 100% 向后兼容，新增 `allow-credentials`（默认 `false`），修复 `AtengWebSocketConfigurer` 空列表 `[]` 静默回退 `"*"` 缺陷；移除 `AtengSseController` 硬编码 `@CrossOrigin`，改由 `AtengSseConfiguration` 注册 `WebMvcConfigurer` 统一消费 `RealtimeProperties.CorsProperties`（精准作用于 `sse.path`）；
   - 启动期校验：当 `allow-credentials=true` 且 `allowed-origins` 包含无边界全局通配符（`"*"`、`"http://*"`、`"https://*"`）时直接 Fail-Fast 抛出 `IllegalStateException`，对受限子域模式（如 `"https://*.example.com"`）合法放行；当 `allow-credentials=false` 且包含无边界 `"*"` 时打印生产安全提醒 `WARN` 日志。

### 9. 单向 SSE 心跳保活豁免与非匿名鉴权防越权巩固（#1202 专题）
1. **`GhostConnectionDetector` 双通道差异化探测**：
   - `idleTimeout`（默认 `60s`）仅作用于需要客户端上行应答的双工 `ChannelType.WEBSOCKET`；
   - `ChannelType.SSE` 为纯服务端单向下行流，豁免 `idleTimeout` 强杀（最大生命周期由 `ateng.boot.realtime.sse.default-timeout` 默认 `30m` 托管），且不因 `:keepalive` 注释保活刷新 `RealtimeSession.getLastActiveTime()`，保障单用户连接配额 FIFO 淘汰排序真实反映业务活跃度，并避免 `heartbeat.interval >= heartbeat.idleTimeout` 时误杀 SSE；
   - 当 `SseStreamHelper.sendComment(emitter, "keepalive")` 返回 `false`（客户端断连或传输写失败）时，立即调用 `sessionManager.removeAndClose(sessionKey, RealtimeCloseStatus.IDLE_TIMEOUT)` 回收死链索引与发布下线事件，不被动等待 Servlet 异步回调。
2. **`AtengSseController` 非匿名鉴权权威性与防参数篡改边界**：
   - 只要容器存在 `RealtimeAuthHandshakeProvider` 且请求携带 Token（无论 `allowAnonymous` 取何值），强制执行 `authProvider.authenticate(token)`：无效令牌返回 `401 Unauthorized`；有效令牌下若 URL 传入与 `RealtimeAuthPayload` 冲突的 `?userId=` 或 `?tenantId=`，直接 Fail-Fast 返回 `403 Forbidden`，严格以令牌载荷身份为准（`?deviceType=` 维持多端坐标覆盖语义）；
   - `allowAnonymous = false` 且存在 `authProvider` 时，未携带 Token 一律返回 `401`（禁止通过 `?userId=` 或 `request.getAttribute("userId")` 绕过）；
   - `allowAnonymous = false` 且无 `authProvider` 时，忽略客户端不可信 URL `?userId=` / `?tenantId=`，仅信任服务端内部注入的 `request.getAttribute("userId")` 与可选 `request.getAttribute("tenantId")`，缺失则返回 `401`；
   - 仅当 `allowAnonymous = true` 且未携带 Token（或无 `authProvider`）时，保持向后兼容允许 `?userId=` / `?tenantId=` 或服务端 Attribute 兜底，缺省生成 `anon:<clientId>`。

### 10. 复合握手鉴权、多端点策略隔离、群组订阅鉴权与高频推流合流演进（#1224 已实施落地）

> 本节记录针对 Issue `#1224` 经设计收敛并完成全栈实现与验证的演进架构决策。

1. **多 WS 端点隔离策略与有序复合握手鉴权链**：
   - 在维持 `ateng.boot.realtime.websocket.path`（默认 `/ws/realtime`，逻辑 `endpointId="default"`）100% 向后兼容的基础上，在 `WebSocketProperties` 新增 `Map<String, WebSocketEndpointProperties> endpoints`（如管理端与免登录只读投屏端点隔离）；每个附加端点独立配置 `path`、`allowedAuthTypes`、`allowAnonymous`、`tokenName`、`tokenQueryParamNames`、`readOnly`、`maxConnectionsPerUser`（`null` 继承全局、`0` 不限制）及子协议/跨域覆盖，并在启动期对重复或空白路径执行 Fail-Fast（`IllegalStateException`）；SSE 维持单端点 `/sse/realtime`；
   - 解除 `AtengRealtimeAutoConfiguration` 中 `saTokenRealtimeAuthProvider` 的 `@ConditionalOnMissingBean(RealtimeAuthHandshakeProvider.class)` 互斥限制，改为 `@ConditionalOnMissingBean(SaTokenRealtimeAuthProvider.class)`，使业务自定义 Provider（如只读投屏票据、短票据）与默认 Sa-Token Provider 共存；
   - `RealtimeAuthHandshakeProvider` 保留 `authenticate(String token)` 为唯一抽象方法以维持 `@FunctionalInterface` 兼容，新增 `default int getOrder()` 与基于传输中立上下文 `RealtimeHandshakeContext`（WS 传 `ServerHttpRequest`，SSE 通过 `ServletServerHttpRequest` 适配）的 `supports(RealtimeHandshakeContext, token)`（兼容 `supports(ServerHttpRequest, token)`）；复合链按序执行匹配 Provider：返回 `null` 继续向下回落，显式安全拒绝抛出 `RealtimeAuthRejectedException` 立即阻断（`401`），而鉴权成功但 `authType` 未命中当前端点 `allowedAuthTypes` 白名单则直接阻断返回 `403`。
2. **自洽一次性 WS 握手短票据原语（`RealtimeHandshakeTicketService`）**：
   - 在 `ateng-boot-realtime` 内定义不强绑 `ateng-boot-satoken` 的 `RealtimeHandshakeTicketService` 与 `RealtimeHandshakeTicketStore` SPI（带 `rtkt_` 前缀实现 $O(1)$ 识别防穿透、默认 `30s` TTL、单机 `ReentrantLock` 有界 `10_000` 容量与集群 Redisson `GETDEL`/Lua 原子消费），并在存在 `ateng-boot-satoken` 时提供可选快捷签发助手与 `ChallengeTokenHelper` / `TempTokenHelper` 弱依赖协同；
   - `RealtimeHandshakeTicket` 绑定 `userId`、`tenantId`、`originTenantId`、`loginType`、`deviceType`、`authType`、`scopes`/`roles`/`permissions` 及可选目标 `endpointId`（握手时强制核验端点归属防止跨端点重放）；底座不自动暴露公共 HTTP `/ws/ticket` 控制器，由业务系统在鉴权与限流后自主签发。
3. **受控超管切租户同步、`originTenantId` 强退一致性与 `Sec-WebSocket-Protocol` 防泄露**：
   - 新增 `RealtimeTenantResolver` SPI，默认对齐 `ateng-boot-satoken` 的 `SaTokenProperties.TenantProperties` 安全链（仅当平台超管、`allowSuperAdminSwitch=true`、`platformTenantIds` 命中且 `TenantHeaderSwitchValidator` 通过时，才采信网关/请求头 `X-Tenant-Id`；短票据直传已切好的 `tenantId`；默认不采信 URL `?tenantId=` 切租户，SSE 对未授权 `?tenantId` 冲突维持 `403` 防护）；
   - 在维持 `RealtimeSession.tenantId` 为 `Long` 兼容性的前提下，新增 `originTenantId` 记录用户原始归属租户；`RealtimeTemplate.kickoutUserLocally` 改为同时匹配 `tenantId` 或 `originTenantId`，彻底消除超管切租户后原租户登出/被踢时的集群漏踢盲区；
   - 新增 `SubprotocolProperties`（`echoMode`：`WHITELIST` / `NONE` / `LEGACY`，默认 `WHITELIST`、`allowedProtocols` 默认 `["bearer", "realtime.v1"]`），并将子协议响应头协商移至鉴权通过之后执行，绝不原样回显提取出的 `token` 字面量。
4. **群组订阅鉴权 SPI、内置 `$subscribe` 协议与只读会话零 Servlet 权限治理**：
   - `RealtimeMessage` 新增 `EVENT_SUBSCRIBE = "$subscribe"` 与 `EVENT_UNSUBSCRIBE = "$unsubscribe"`，受 `ateng.boot.realtime.group.client-subscribe-enabled`（默认 `false`）控制；客户端订阅/退订统一通过 `{event}:reply` 回发 `Result`；
   - 新增 `RealtimeGroupAuthProvider` SPI（`canJoin` / `canLeave`），当开启客户端订阅但未注册自定义实现时默认执行 Fail-Closed（`canJoin=false` 拒绝加入、`canLeave=true`），而后端代码直接调用 `RealtimeTemplate.joinGroup` 维持可信编排直通；
   - 将 `authType`、`readOnly`、`scopes`、`roles`、`permissions` 沉淀为 `RealtimeAuthPayload` 与 `RealtimeSession` 一等只读属性（提供 `hasScope` / `hasPermission` / `hasRole` / `isReadOnly` 零 Servlet 依赖辅助方法）；当会话处于 `readOnly` 状态时，`AtengWebSocketHandler` 恒定放行心跳 `ping`，阻断自定义 `@RealtimeAction` / `RealtimeMessageListener` 与二进制上行帧，`$subscribe`/`$unsubscribe` 受 `allowSubscribeOnReadOnly`（默认 `true`）与 `RealtimeGroupAuthProvider` 双重受控。
5. **高频推流预序列化、有界时间窗合流与慢客户端 `DROP_OLDEST_DROPPABLE` 防线**：
   - 新增 `PreparedRealtimeMessage` 与 `sendRawText*` 原语，并在 `RealtimeTemplate.sendToSessions` 内部自动对批量扇出执行单次预序列化（WS `TextMessage` JSON 与 SSE `data` JSON 各自仅编码一次，不在 `RealtimeClusterPacket` 中携带双份冗余 JSON）；
   - 新增发送端本地有界时间窗合流调度器 `RealtimeCoalescer`（显式门面 `sendToGroupCoalesced`，支持 `CoalesceMode.LATEST_ONLY` 覆盖最新值与 `CoalesceMode.MICRO_BATCH` 聚合成同 `event` 的 `RealtimeMessage<List<Object>>`；默认 `window=100ms`、`maxBatchSize=100`、`maxPendingKeys=10_000` 有界防 OOM；优先复用容器 `ThreadPoolTaskScheduler` 并在优雅停机时完成末次刷出），在合流窗口结束时一次性下发本地并发布单次集群 `RTopic` 广播；
   - 权衡 Spring 原生 `ConcurrentWebSocketSessionDecorator` 私有队列无法拦截超限丢帧的约束，自研虚拟线程友好型 `ReentrantLock` 有界队列装饰器 `AtengWebSocketSessionDecorator` 替换之（保留 `ConcurrentWebSocketHandlerDecorator.CONCURRENT_SESSION_ATTR` 兼容）；`RealtimeMessage` 新增 `@JsonIgnore droppable` 标记，配合 `WebSocketProperties.BufferOverflowPolicy`（默认 `CLOSE` 兼容旧行为；`DROP_OLDEST_DROPPABLE` 超限时优先队头淘汰可丢弃旧帧，仅当关键帧仍超限才兜底断连）。

---

## 收益与不变量保证 (Consequences & Invariants)

1. **环境韧性与零臃肿不变量**：保持对 `ateng-boot-redis` 的可选依赖解耦，单机与分布式集群对外 API 100% 保持对称；
2. **集群全域状态一致性保证**：Redis 双向 Set 与 ZSet 提供了确定性的房间成员感知与离线断点重放，杜绝死连接与幽灵成员；
3. **分层安全与防爆防线保证**：会话级轻量限流填补了握手后长连接流量治理空白，4005 状态码与因果异常转译保障系统高吞吐下的平稳运行；
4. **开发体验与链路追踪保障**：双向路由与 MDC/上下文自动贯通使实时长连接开发体验与标准 Spring MVC REST 接口保持高度一致。
