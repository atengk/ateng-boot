# ateng-boot-realtime 实时通信底座 Starter

> 依托 Spring 6 与 Tomcat 10 原生底层构建的零臃肿全双工与流式双模实时通信底座，统一融通全双工 WebSocket 与半双工流式 Server-Sent Events (SSE)，提供纯 Spring 原生 `Validator` 配置启动强校验、64 条带分段锁与全局/单用户配额治理（`FIFO`/`LRU`/`REJECT` + 实例 CAS）、`OriginHandshakeInterceptor` 前置防短票据盗销与 Sa-Token 白名单自动豁免、一次性短票据对称撤销与撤销水位、`SaToken` 封禁拦截与单端令牌指纹精准强退、声明式双向路由（`@RealtimeAction(async=true)` + 泛型 `JavaType` + 级联 `@Valid` + 五维上下文透传）、单调不污染滑窗限流（含独立 `ping` 频控与违规衰减窗）、`AtengSseEmitter` 反代防缓冲与写锁、`StringCodec` 全局前缀隔离与 64 条带保序集群广播、纯只读 CQS + Redis `TIME` Lua CAS 心跳与死节点群组级联清场、双刻度单调评分与单键 Lua 原子拉删离线消息、`ReadinessState.REFUSING_TRAFFIC` 幂等停机排空、10 项低基数 Micrometer 指标及双轨 Actuator 健康探针。

---

## 0. 特性与公共 API 全景速查矩阵 (Feature & API Panorama Matrix)

| 特性分类 | 特性名称 | 核心门面 / 注解 / SPI | 关键配置项 (`ateng.boot.*`) | 关键 API 签名 / 核心行为 | 锚定验证源头 (*Test / Sample) |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **统一推送与预序列化/合流门面** | 全对称推送、单次预序列化、窗口合流与会话治理门面 | `RealtimeTemplate`<br>`PreparedRealtimeMessage`<br>`RealtimeCoalescer`<br>`CoalesceMode`<br>`CoalesceOverflowPolicy` | `ateng.boot.realtime.enabled`<br>`ateng.boot.realtime.coalesce.window`<br>`ateng.boot.realtime.coalesce.max-batch-size`<br>`ateng.boot.realtime.coalesce.max-pending-keys`<br>`ateng.boot.realtime.coalesce.overflow-policy` | `prepareMessage` / `prepareRawText` / `sendToSession\|User\|Users\|Group\|Endpoint\|Tenant\|All`（含 `*Except`、`*AfterCommit`、`sendRawTextTo*`、`sendBinary` / `sendBinaryToUser` / `sendBinaryToGroup`、`sendViaWebSocket` / `sendViaSse` 集群化）、`sendToGroupCoalesced`（`LATEST_ONLY` / `MICRO_BATCH` null 安全、`DROP_OLDEST` / `FLUSH_OLDEST`）、`kickoutSession\|User\|UserByToken\|Endpoint\|Tenant`、`getOnlineCountByEndpoint` / `getSessionsByEndpoint`；单会话异常隔离不中断批量扇出 | `RealtimeTemplateTest` / `PreparedRealtimeMessageTest` / `RealtimeCoalescerTest` / `RealtimeClusterShutdownMetricsHealthHardeningTest` / `RealtimePushController` / `RealtimeSessionController` |
| **集群分布式协同** | 多节点 `StringCodec` 分条保序广播与全局前缀隔离 | `RealtimeClusterBroadcaster`<br>`StandaloneRealtimeClusterBroadcaster`<br>`RedissonRealtimeClusterBroadcaster`<br>`StripedClusterPacketDispatcher`<br>`RealtimeRedisKeyResolver`<br>`ClusterBroadcastType` | `ateng.boot.realtime.cluster-mode`<br>`ateng.boot.realtime.cluster.topic`<br>`ateng.boot.realtime.cluster.apply-redis-key-prefix`<br>`ateng.boot.realtime.cluster.max-packet-size` | `broadcast(packet)` / `addConsumer` / `removeConsumer` / `getNodeId()` / `isClusterEnabled()` / `isUserOnline(userId[, tenantId])` / `isHealthy()`；`StringCodec` + 幂等拼接 `ateng.boot.redis.key-prefix`、Redis 服务端 `TIME` 统一时钟、冷启动宽限防首包竞态、64 条带单线程保序消费解耦 Netty EventLoop、单包体积上限防爆、14 类 `ClusterBroadcastType` 覆盖单会话/单会话二进制/端点/多端二进制/单端强退 | `RealtimeClusterBroadcasterTest` / `RealtimeClusterAntiReflectionTest` / `RealtimeClusterShutdownMetricsHealthHardeningTest` / `RealtimeClusterDualModeScenarioTest` |
| **集群在线度量** | 纯只读 CQS 聚合与 Redis `TIME` Lua CAS 死节点清场 | `RealtimeClusterMetricsProvider`<br>`StandaloneClusterMetricsProvider`<br>`RedissonClusterMetricsReporter` | `ateng.boot.realtime.cluster.nodes-hash-key`<br>`ateng.boot.realtime.cluster.metrics-interval` | `getClusterOnlineCount()` 纯只读零写删；`reportMetrics()` 通过 Redis 服务端 `TIME` Lua 校准时钟并原子 CAS 剔除失联死节点，回调级联清理死节点用户在线表与分布式群组 Set，全程零 `SCAN` | `RealtimeClusterMetricsTest` / `RealtimeClusterShutdownMetricsHealthHardeningTest` / `RealtimeSessionController` / `RealtimeClusterDualModeScenarioTest` |
| **分布式群组治理** | Redisson 三向 Set 索引与 `RBatch` 级联清场 | `RealtimeGroupManager`<br>`RedissonRealtimeGroupManager` | `ateng.boot.realtime.cluster.group-key-prefix`<br>`ateng.boot.realtime.cluster.session-groups-key-prefix` | `joinGroup` / `leaveGroup` / `leaveAllGroups` / `dismissGroup` / `dismissGroupLocally` / `cleanupDeadNodeGroups` / `getClusterGroupMembers` / `getClusterGroupMemberCount` / `getGroupSessions` / `getGroupMemberCount` / `getSessionGroups` / `getAllGroupIds` / `clear()`；三向 Set + `RBatch` Pipeline + `DisposableBean`，远端 `dismissGroupLocally` 护键不误删并发重建群组 | `RealtimeGroupManagerTest` / `RedissonRealtimeGroupManagerTest` / `RealtimeClusterShutdownMetricsHealthHardeningTest` / `RealtimeGroupController` / `RealtimeClusterDualModeScenarioTest` |
| **离线消息存储与补发** | 双刻度单调 ZSet、单键 Lua 原子拉删与多租户隔离 | `RealtimeOfflineMessageProvider`<br>`RedissonRealtimeOfflineMessageProvider`<br>`InMemoryRealtimeOfflineMessageProvider`<br>`NoOpRealtimeOfflineMessageProvider` | `ateng.boot.realtime.offline.enabled`<br>`ateng.boot.realtime.offline.max-messages-per-user`<br>`ateng.boot.realtime.offline.ttl`<br>`ateng.boot.realtime.offline.key-prefix`<br>`ateng.boot.realtime.offline.auto-push-on-connect`<br>`ateng.boot.realtime.offline.max-local-users`<br>`ateng.boot.realtime.offline.max-message-size`<br>`ateng.boot.realtime.offline.tenant-isolated` | `saveOfflineMessage(userId[, tenantId], message)` / `pullAndClearOfflineMessages(userId[, tenantId])` / `getOfflineMessages(userId[, tenantId])` / `getOfflineMessagesSince(userId[, tenantId], fromTimestamp\|lastEventId)` / `clearOfflineMessages(userId[, tenantId])` / `getOfflineMessageCount(userId[, tenantId])`；`ts*1024+seq` 双刻度同毫秒保序、单键 Lua `ZRANGE+DEL` 原子拉删防并发重投、18 位 Snowflake 游标兜底、体积防爆与实名非只读重连异步补发回存 | `RealtimeOfflineMessageProviderTest` / `RedissonRealtimeOfflineMessageProviderTest` / `AtengWebSocketOfflineAutoPushTest` / `RealtimeClusterShutdownMetricsHealthHardeningTest` / `RealtimeOfflineController` / `RealtimeClusterDualModeScenarioTest` |
| **会话级限流防刷** | 单调时钟不污染滑窗、独立 Ping 频控与衰减窗 | `SessionRateLimiter`<br>`RateLimitDecision` | `ateng.boot.realtime.websocket.rate-limit.enabled`<br>`ateng.boot.realtime.websocket.rate-limit.max-requests-per-second`<br>`ateng.boot.realtime.websocket.rate-limit.consecutive-violations-before-close`<br>`ateng.boot.realtime.websocket.rate-limit.max-pings-per-second`<br>`ateng.boot.realtime.websocket.rate-limit.violation-decay-window` | `tryAcquire()` / `tryAcquirePing()` / `getConsecutiveViolations()` / `reset()`；前置至 JSON 解析前执行，基于 `System.nanoTime()`、超限不污染窗口、违规需跨 `violation-decay-window` 归零、独立宽松 `max-pings-per-second` 防心跳洪泛、超限 429 警告与 `4005 (RATE_LIMIT_EXCEEDED)` 阶梯切断 | `SessionRateLimiterTest` / `RealtimeSessionTransportHardeningTest` / `AtengWebSocketHandlerTest` / `WebSocketActionScenarioTest` |
| **声明式双向路由与异步执行** | 泛型级联校验、异步 Action 与五维上下文透传 | `@RealtimeAction`<br>`RealtimeMessageDispatcher`<br>`RealtimeSessionAsyncContextSnapshotProvider` | `ateng.boot.realtime.websocket.reply-on-system-error` | `@RealtimeAction(value="event", async=false)` 支持组合元注解与代理接口透穿、启动期 `$` 系统前缀与冲突 Fail-Fast、参数/拦截器预编译缓存、Jackson `JavaType` 泛型与递归 `@Valid` 校验、零信任 `tenantId` 与 CRLF 清洗 `traceId`、`async=true` 交 Core 受管线程池并透传五维上下文、系统异常携带 `id` 自动回发脱敏 500 应答 | `RealtimeActionDispatcherTest` / `RealtimeSessionTransportHardeningTest` / `ChatActionHandler` / `WebSocketActionScenarioTest` |
| **上行动作拦截器 SPI** | 上行 `@RealtimeAction` 责任链拦截扩展点 | `RealtimeActionInterceptor` | - | `preHandle(session, message, targetBean, targetMethod, args)` / `afterCompletion(session, message, targetBean, targetMethod, result, ex)`，按 `@Order` 启动期预排序编排，`afterCompletion` 逆序且早于五维上下文 `clear()` 执行 | `RealtimeActionDispatcherTest` / `SampleActionAuditInterceptor` / `WebSocketActionScenarioTest` |
| **原始与二进制监听 SPI** | 上行文本兜底与原生二进制帧消费 SPI | `RealtimeMessageListener`<br>`RealtimeBinaryMessageListener` | `ateng.boot.realtime.websocket.max-binary-message-buffer-size` | `RealtimeMessageListener#onMessage(session, message)`；`RealtimeBinaryMessageListener#onBinaryMessage(session, payload)`（对称 `sendBinary` / `sendBinaryToUser` / `sendBinaryToGroup`） | `RealtimeActionDispatcherTest` / `AtengWebSocketHandlerTest` / `AudioBinaryStreamListener` |
| **SSE 流式引擎与反代防缓冲** | `AtengSseEmitter` 防缓冲、每会话写锁与 Fail-Closed 端点 | `AtengSseEmitter`<br>`SseStreamHelper`<br>`AtengSseController` | `ateng.boot.realtime.sse.enabled`<br>`ateng.boot.realtime.sse.path`<br>`ateng.boot.realtime.sse.default-timeout`<br>`ateng.boot.realtime.sse.allowed-auth-types` | `AtengSseEmitter` 自动写 `X-Accel-Buffering: no` 与 `Cache-Control: no-cache, no-transform`；`SseStreamHelper` 提供 `create` / `sendChunk` / `sendEvent` / `sendComment` / `complete` / `completeWithError` / `isClientAbortException` 并清洗 `\r\n` 帧注入；每会话 `sseWriteLock` 串行写出；端点支持匿名 Fail-Closed、认证白名单与配额超限先返 `429` | `SseStreamHelperTest` / `AtengSseControllerTest` / `RealtimeSessionTransportHardeningTest` / `RealtimeSseStreamController` / `SseSubscriptionScenarioTest` / `SseKeepaliveSurvivalScenarioTest` |
| **多端点隔离与自订阅群组鉴权** | 多 WS 端点独立 `loginType`、只读防护、`$subscribe` 配额与零 Servlet 权限 | `WebSocketEndpointProperties`<br>`RealtimeGroupAuthProvider`<br>`RealtimeSessionContextHolder`<br>`$subscribe` / `$unsubscribe` | `ateng.boot.realtime.websocket.endpoints.*`（含 `login-type`）<br>`ateng.boot.realtime.group.client-subscribe-enabled`<br>`ateng.boot.realtime.group.allow-subscribe-on-read-only`<br>`ateng.boot.realtime.group.max-groups-per-session`<br>`ateng.boot.realtime.group.max-batch-subscribe-size`<br>`ateng.boot.realtime.group.max-group-id-length` | `endpoints.<id>` 独立配置 `path` / `login-type` / `allowed-auth-types` / `read-only` / `max-connections-per-user` / `subprotocol` / `cors`；`$subscribe`/`$unsubscribe` 强制单会话群数、单批大小、群 ID 长度与控制字符校验及 `RealtimeGroupAuthProvider` Fail-Closed 原子鉴权 | `WebSocketEndpointIsolationTest` / `RealtimeGroupAuthAndReadOnlyTest` / `RealtimePropertiesAndCorsHardeningTest` / `SampleGroupAuthProvider` / `RealtimeMultiEndpointAndCoalesceScenarioTest` |
| **并发写安全与分级背压装饰器** | 模块原生 `ReentrantLock` 装饰器与慢消费丢帧保护 | `ConcurrentWebSocketHandlerDecorator`<br>`AtengWebSocketSessionDecorator`<br>`BufferOverflowPolicy` | `ateng.boot.realtime.websocket.enabled`<br>`ateng.boot.realtime.websocket.path`<br>`ateng.boot.realtime.websocket.max-text-message-buffer-size`<br>`ateng.boot.realtime.websocket.async-send-timeout`<br>`ateng.boot.realtime.websocket.send-buffer-limit`<br>`ateng.boot.realtime.websocket.send-timeout`<br>`ateng.boot.realtime.websocket.overflow-policy` | `getConcurrentSession(session)`，建连装配 `ReentrantLock` 驱动 `AtengWebSocketSessionDecorator`（字节计数非负守恒 + `sendTimeLimit` 超时熔断），支持 `CLOSE` 与 `DROP_OLDEST_DROPPABLE`，彻底消除 `TEXT_PARTIAL_WRITING` 与 Carrier Pinning | `AtengWebSocketSessionDecoratorTest` / `ConcurrentWebSocketSessionDecoratorTest` / `RealtimeSessionTransportHardeningTest` |
| **死链心跳探针** | 仅上行活跃判定与延迟首拍探测 | `GhostConnectionDetector` | `ateng.boot.realtime.heartbeat.interval`<br>`ateng.boot.realtime.heartbeat.idle-timeout` | 基于延迟首拍 `SmartLifecycle` 周期发 WS Ping 与 SSE `:keepalive`；WS 严格按 `lastInboundActiveTime` 判定 `idle-timeout`（`4004` 排空，避免高频下推掩盖死链）；SSE 豁免误杀且写失败即回收 | `GhostConnectionDetectorTest` / `RealtimeSessionTransportHardeningTest` / `SseKeepaliveSurvivalScenarioTest` |
| **复合鉴权链、短票据撤销水位与子协议清洗** | 有序复合链、`rtkt_` 对称撤销/水位、通道绑定与防反射协商 | `RealtimeHandshakeAuthChain`<br>`RealtimeHandshakeContext`<br>`RealtimeAuthRejectedException`<br>`RealtimeHandshakeTicketService`<br>`RealtimeHandshakeTicketStore`<br>`RealtimeTenantResolver`<br>`SubprotocolEchoMode` | `ateng.boot.realtime.auth.ticket.*`<br>`ateng.boot.realtime.auth.tenant-header-name`<br>`ateng.boot.realtime.auth.allow-query-tenant-switch`<br>`ateng.boot.realtime.auth.allow-cookie-auth`<br>`ateng.boot.realtime.auth.query-ticket-only`<br>`ateng.boot.realtime.websocket.subprotocol.*` | `issueTicket` / `consumeTicket` / `revokeTicket` / `revokeTokenTickets` / `isTicketRevoked`（Lua 原子核销与撤销高水位、`channelType` & `loginType` 强绑定、Redis 故障显式 `503`）；`allow-cookie-auth=false` 阻断 CSWSH、`query-ticket-only=true` 禁止 URL 传长效令牌；`Sec-WebSocket-Protocol` 鉴权后按白名单清洗回写 | `RealtimeHandshakeAuthChainTest` / `RealtimeHandshakeTicketTest` / `RealtimeAuthSecurityHardeningTest` / `RealtimeTicketController` / `RealtimeClusterDualModeScenarioTest` |
| **三阶握手鉴权、跨域前置与 Sa-Token 白名单豁免** | Origin 前置防盗销、多账号体系隔离、封禁拦截与原生配置校验 | `AtengHandshakeInterceptor`<br>`RealtimeTokenExtractor`<br>`RealtimeAuthHandshakeProvider`<br>`SaTokenRealtimeAuthProvider`<br>`RealtimeStpLogicResolver`<br>`RealtimeUserIdResolver`<br>`RealtimeUserIdentity`<br>`RealtimeCorsSupport`<br>`RealtimeSaTokenWhitelistConfiguration`<br>`RealtimeProperties` (`Validator`) | `ateng.boot.realtime.auth.login-type`<br>`ateng.boot.realtime.auth.token-name`<br>`ateng.boot.realtime.auth.allow-anonymous`<br>`ateng.boot.realtime.auth.auto-register-satoken-whitelist`<br>`ateng.boot.realtime.auth.token-query-param-names`<br>`ateng.boot.realtime.auth.header-name`<br>`ateng.boot.realtime.auth.token-prefix`<br>`ateng.boot.realtime.auth.cookie-name`<br>`ateng.boot.realtime.cors.*` | `OriginHandshakeInterceptor` 索引 `0` 前置拦截非法跨域；`RealtimeSaTokenWhitelistConfiguration` 自动豁免已配置 WS/SSE 路径；`SaTokenRealtimeAuthProvider` 拦截封禁账号 `403`、回退 Account-Session 权限且禁 Cookie 跨主体提权；`RealtimeProperties` 启动期原生 `Validator` 强校验；`RealtimeCorsSupport` 阻断非法通配符并输出 CSWSH 风险 `WARN` | `RealtimePropertiesAndCorsHardeningTest` / `RealtimeAuthSecurityHardeningTest` / `AtengHandshakeInterceptorTest` / `RealtimeMultiAccountAndCorsScenarioTest` |
| **权限事件联动单端精准强退** | `doBefore*` 前置捕获、不可逆指纹单端踢退与跨节点同步 | `RealtimeSaTokenListener`<br>`RealtimeClusterSecuritySyncListener`<br>`RealtimeTokenFingerprintUtil` | `ateng.boot.realtime.auth.login-type`<br>`ateng.boot.realtime.auth.kickout-disable-services`<br>`ateng.boot.realtime.websocket.endpoints.*.login-type` | `doBeforeLogout` / `doBeforeKickout` / `doBeforeReplaced` 前置捕获上下文与 SHA-256 `tokenFingerprint`，单端登出仅切断目标令牌不误伤其余设备并推进票据撤销水位；`doDisable` 仅响应 `kickout-disable-services`（默认 `login`）；`DisposableBean` 反注册防泄漏；跨节点安全事件同步 | `RealtimeSaTokenSecurityTest` / `RealtimeAuthSecurityHardeningTest` / `RealtimeClusterDualModeScenarioTest` / `RealtimeMultiAccountAndCorsScenarioTest` |
| **云原生优雅停机排空** | `REFUSING_TRAFFIC` 联动与 0 会话快路径 | `RealtimeGracefulShutdownHandler` | `ateng.boot.realtime.shutdown.enabled`<br>`ateng.boot.realtime.shutdown.drain-timeout`<br>`ateng.boot.realtime.shutdown.quiet-period`<br>`ateng.boot.realtime.shutdown.close-on-refusing-traffic` | 订阅 `AvailabilityChangeEvent<ReadinessState>`（`REFUSING_TRAFFIC` 立即幂等排空）+ `SmartLifecycle`；0 连接毫秒级退出；有连接时拒新握手 → 排空合流桶 → 发 `1012` 并等待在途缓冲刷出 → 物理关闭与注销集群 | `RealtimeGracefulShutdownTest` / `RealtimeClusterShutdownMetricsHealthHardeningTest` |
| **会话治理、配额与生命周期事件 SPI** | 64 条带分段锁、全局上限、`LRU` 驱逐与实例 CAS | `RealtimeSessionManager`<br>`RealtimeSessionListener`<br>`RealtimeSessionEventPublisher`<br>`RealtimeConnectedEvent`<br>`RealtimeDisconnectedEvent` | `ateng.boot.realtime.session.max-connections-per-user`<br>`ateng.boot.realtime.session.max-total-connections`<br>`ateng.boot.realtime.session.eviction-policy` | 64 条带 `ReentrantLock` 原子配额治理，支持 `FIFO`/`LRU`/`REJECT` 与 `max-total-connections` 全局上限；`removeSession` 实例 CAS 防旧回调误删新连接；`endpointId`/`originTenantId`/`tokenFingerprint` O(1) 索引；发布 `RealtimeConnectedEvent` / `RealtimeDisconnectedEvent` | `RealtimeSessionManagerTest` / `RealtimeSessionTransportHardeningTest` / `RealtimeSessionEventPublisherTest` |
| **云原生指标与双轨健康探针** | 10 项低基数 Micrometer 指标与独立/Observability 双轨探针 | `RealtimeMetricsRecorder`<br>`RealtimeMetrics`<br>`realtime.health.RealtimeHealthIndicator`<br>`observability.health.RealtimeHealthIndicator` | `ateng.boot.realtime.metrics.enabled`<br>`ateng.boot.realtime.health.enabled`<br>`ateng.boot.realtime.health.cache-ttl` | 暴露 `ateng.realtime.connections.active` 等 10 项低基数指标（严禁高基数标签）；独立健康探针支持 `health.enabled` 开关、全程 O(1) 计数、排空态绕过缓存返 `OUT_OF_SERVICE`、集群探测 `isHealthy()` 并脱敏异常凭据、支持 `cache-ttl` 防刷；引入 `ateng-boot-observability` 时平滑切换异步超时熔断版 | `RealtimeClusterShutdownMetricsHealthHardeningTest` / `RealtimeHealthIndicatorTest` / `RealtimeControllersScenarioTest` / `RealtimeClusterDualModeScenarioTest` |
| **基础契约与状态码** | 强类型消息、防注入三维坐标与 RFC 6455 状态码 | `` `RealtimeMessage<T>` ``<br>`SessionKey`<br>`RealtimeCloseStatus` | - | `RealtimeMessage.of` / `ofPersistent` / `ofDroppable` / `freezeContextMetadata` / `ping` / `pong` / `EVENT_SUBSCRIBE` / `EVENT_UNSUBSCRIBE`；`SessionKey.of` / `anonymous` / `format` / `parse`（构造期前置拦截控制字符防 CRLF 注入）；`RealtimeCloseStatus` (`1000/1012/4001~4005`) | `RealtimeMessageTest` / `SessionKeyTest` / `RealtimeCloseStatusTest` / `RealtimeSessionTransportHardeningTest` |

---

## 1. 模块定位与快速起步 (Positioning & Quick Start)

### 1.1 模块定位与 Maven 坐标
`ateng-boot-realtime` 是面向生产就绪的工业级实时通信基础设施模块：
- **纯原生零臃肿**：坚守 JDK 17 与 Spring 6 / Tomcat 10 原生能力，不引入 Netty、Socket.IO 等重型外部通信引擎；
- **双模全双工/流式合一**：全双工 WebSocket 与半双工流式 SSE 深度融合，统一由 `RealtimeSessionManager` 纳管；
- **开箱即用调度门面**：通过 `RealtimeTemplate` 统一抹平单播、排除发送方组播（`*Except`）、事务提交后感知推送（`*AfterCommit`）、群组治理、离线暂存与集群度量；
- **全链路企业级防线**：内置并发写缓冲保护、DTO JSR-303 校验与拦截器链、滑窗限流防刷、Lua 原子离线存储、死节点心跳淘汰与 Sa-Token 强退联动。

**方式一：通过 `ateng-boot-bom` 统一纳管版本（推荐）**

```xml
<dependencyManagement>
    <dependencies>
        <dependency>
            <groupId>io.github.atengk</groupId>
            <artifactId>ateng-boot-bom</artifactId>
            <version>1.2.2</version>
            <type>pom</type>
            <scope>import</scope>
        </dependency>
    </dependencies>
</dependencyManagement>

<dependencies>
    <dependency>
        <groupId>io.github.atengk</groupId>
        <artifactId>ateng-boot-realtime</artifactId>
    </dependency>
    <!-- 可选：开启多节点 Redis Pub/Sub 集群广播、分布式群组与 ZSet 离线消息存储 -->
    <dependency>
        <groupId>io.github.atengk</groupId>
        <artifactId>ateng-boot-redis</artifactId>
    </dependency>
    <!-- 可选：开启 Sa-Token 握手自动鉴权与封禁/踢退实时断链联动 -->
    <dependency>
        <groupId>io.github.atengk</groupId>
        <artifactId>ateng-boot-satoken</artifactId>
    </dependency>
</dependencies>
```

**方式二：独立引入（显式声明版本号）**

```xml
<dependency>
    <groupId>io.github.atengk</groupId>
    <artifactId>ateng-boot-realtime</artifactId>
    <version>1.2.2</version>
</dependency>
```

### 1.2 最小可用配置 (application.yml)
```yaml
ateng:
  boot:
    realtime:
      enabled: true                     # 是否启用实时通信底座自动装配
      cluster-mode: auto                # AUTO: 自动探测 Redisson 启用集群广播，缺省降级为单机内存模式
      cors:
        allowed-origins:                # 允许跨域握手来源列表（默认：["*"]）
          - "*"
      websocket:
        enabled: true                   # 开启 WebSocket 传输引擎
        path: /ws/realtime              # 端点路径
      sse:
        enabled: true                   # 开启 SSE 传输引擎
        path: /sse/realtime             # 端点路径
```

### 1.3 极简实战体验（Happy Path）
业务组件标记 `@RealtimeAction` 处理强类型上行请求，通过 `RealtimeTemplate` 实现单播与事务后推送：

```java
// 1. 上行强类型 DTO 校验与双向应答 (逆向提取自 ChatActionHandler.java)
@Component
public class ChatActionHandler {
    @RealtimeAction("order:confirm")
    public Result<String> handleOrderConfirm(OrderConfirmActionRequest payload) {
        return Result.success("已确认订单 [" + payload.getOrderId() + "]，数量 " + payload.getQuantity());
    }
}

// 2. 下行消息单播与事务后推送 (逆向提取自 RealtimePushController.java)
@RestController
@RequestMapping("/sample/realtime/push")
@RequiredArgsConstructor
public class RealtimePushController {
    private final RealtimeTemplate realtimeTemplate;

    @PostMapping("/user")
    public Result<Integer> sendToUser(@Valid @RequestBody PushUserMessageRequest request) {
        RealtimeMessage<String> message = RealtimeMessage.of(request.getEvent(), request.getContent());
        int count = realtimeTemplate.sendToUser(request.getUserId(), message);
        return Result.success(count);
    }
}
```

---

## 2. 核心架构与设计不变量 (Core Architecture & Design Invariants)

```mermaid
flowchart TD
    subgraph ClientLayer["客户端接入层 (Client Layer)"]
        WSClient["WebSocket Client<br>(Browser / Mobile / wscat)"]
        SSEClient["SSE Client<br>(EventSource / curl)"]
    end

    subgraph SecurityLayer["接入安全与装饰层 (Handshake & Security)"]
        Handshake["AtengHandshakeInterceptor (多端点 / 复合链 / 子协议清洗)"]
        AuthBridge["SaToken & Ticket 鉴权链 (ws_ticket / share_ticket / 租户同步)"]
        RateLimiter["SessionRateLimiter (滑窗限流 429 / 4005)"]
        HandlerDeco["ConcurrentWebSocketHandlerDecorator (AtengWebSocketSessionDecorator)"]
    end

    subgraph CoreEngine["实时调度与会话中枢 (Realtime Core Engine)"]
        SessionMgr["RealtimeSessionManager<br>(SessionKey 三维坐标多维索引)"]
        Dispatcher["RealtimeMessageDispatcher<br>(DTO JSR-303 校验 + Interceptor 拦截链 + @RealtimeAction)"]
        Template["RealtimeTemplate<br>(单播 / *Except / *AfterCommit / 群组与治理)"]
        GhostDetector["GhostConnectionDetector<br>(25s Ping/Keepalive / 60s 排空)"]
    end

    subgraph DistributedLayer["去中心化集群协同 (Distributed Coordination)"]
        PubSubBus["RealtimeClusterBroadcaster<br>(Redis Pub/Sub + sourceNodeId 防反射)"]
        Metrics["RedissonClusterMetricsReporter<br>(count:ts 心跳租约 + 死节点惰性淘汰)"]
        GroupMgr["RedissonRealtimeGroupManager<br>(Redis Set 正反向双索引)"]
        OfflineStore["RedissonRealtimeOfflineMessageProvider<br>(Redis ZSet Lua 原子裁切 + 重连补发)"]
    end

    WSClient -->|ws://.../ws/realtime| Handshake
    SSEClient -->|http://.../sse/realtime| Handshake
    Handshake --> AuthBridge
    Handshake --> HandlerDeco
    HandlerDeco --> RateLimiter
    RateLimiter --> SessionMgr
    RateLimiter --> Dispatcher
    Template --> SessionMgr
    Template --> PubSubBus
    Template --> Metrics
    Template --> GroupMgr
    Template --> OfflineStore
    GhostDetector --> SessionMgr
```

### 核心设计不变量：
1. **并发写安全、防 Pinning 与慢消费分级降级不变量**：`ConcurrentWebSocketHandlerDecorator` 为每个物理 `WebSocketSession` 装配模块自研 `ReentrantLock` 有界写装饰器 `AtengWebSocketSessionDecorator`（彻底零 `synchronized`，完美适配 JDK 21+ 虚拟线程防 Carrier Pinning），内置 `512KB` 发送队列消除 `TEXT_PARTIAL_WRITING`，并支持 `DROP_OLDEST_DROPPABLE` 策略在拥塞时仅丢弃 `droppable=true` 旧帧以保活关键消息与在线连接。
2. **多端点硬隔离与握手安全清洗不变量**：所有 WebSocket 端点路径（默认 `default` `/ws/realtime` 及自定义如 `screen` `/ws/screen`）共享有序复合 `RealtimeAuthHandshakeProvider` 鉴权链（含内置一次性 `rtkt_` 短票据），强制校验 `allowedAuthTypes`，并在鉴权成功后方按 `SubprotocolEchoMode`（默认 `WHITELIST`）协商 `Sec-WebSocket-Protocol` 且绝不反射提取 Token。
3. **集群防反射、单次预序列化与死节点不变量**：节点启动生成不可变 `sourceNodeId` 阻断 Redis Pub/Sub 自发自收；多端派发与远端接收节点均经 `PreparedRealtimeMessage` 实现消息仅序列化一次而不膨胀 `RealtimeClusterPacket` 体积；节点在线度量采用 `count:timestampMillis` 租约与惰性淘汰，根除实例崩溃后的幽灵在线统计漂移。
4. **上下文贯通、双租户协同与确定性清理不变量**：`@RealtimeAction`、`RealtimeMessageListener` 与 `$subscribe` 分发在调度前后严格装配与清理 `RealtimeSessionContextHolder`（零 Servlet 权限视图）、MDC `traceId`、`UserContextHolder` 与 `TenantContextHolder`；`*AfterCommit` 事务提交后推送则通过 Core `AsyncContext` 捕获并恢复完整四维上下文并在 `finally` 中清理；`RealtimeTemplate.kickoutUserLocally` 同时匹配激活 `tenantId` 与原始 `originTenantId`，防止超管切换工作租户后逃逸强退。
5. **传输契约解耦与离线零丢失不变量**：Controller 与动作入参统一使用 DTO/VO 与 `Result<T>`；Redisson 离线存储与一次性短票据核销均依托单次 Lua 原子脚本（`ZADD+ZREMRANGEBYRANK+PEXPIRE` / `GET+DEL`），WebSocket 重连自动补发遇异常即时回存未投递消息。

---

## 3. 全双工 WebSocket 与声明式双向交互 (Full-Duplex WebSocket)

### 3.1 并发写安全、512KB 发送缓冲与分级背压降级治理 (Buffer Overflow Governance)

#### 专属 YAML 配置
```yaml
ateng:
  boot:
    realtime:
      websocket:
        enabled: true                   # 启用 WebSocket 传输引擎（默认：true）
        path: /ws/realtime              # 端点路径（默认：/ws/realtime）
        send-buffer-limit: 512KB        # AtengWebSocketSessionDecorator 发送缓冲上限（默认：512KB）
        send-timeout: 10s               # 单次写阻塞超时熔断阈值（默认：10s）
        overflow-policy: drop_oldest_droppable # 溢出策略：CLOSE（默认关闭）/ DROP_OLDEST_DROPPABLE（驱逐可丢弃旧帧）
        max-text-message-buffer-size: 64KB # 底层容器文本帧接收缓冲区上限（默认：64KB）
```

#### 实战业务代码 (逆向提取自 RealtimePushController.java 与 AtengWebSocketConfigurer.java)
```java
// 1. 自动装配层 (AtengWebSocketConfigurer) 自动包装处理器：
//    new ConcurrentWebSocketHandlerDecorator(rawHandler, sendTimeoutMillis, sendBufferLimitBytes, overflowPolicy)
//    每当物理 WebSocketSession 建连时，底层自动生成 ReentrantLock 驱动的 AtengWebSocketSessionDecorator

// 2. 标记高频行情/大屏瞬态快照为可丢弃（不输出 droppable 字段至客户端 JSON），慢消费时优先让路关键指令（提取自 RealtimePushController.java）
@PostMapping("/group-droppable")
public Result<Integer> sendDroppableToGroup(@Valid @RequestBody PushGroupMessageRequest request) {
    RealtimeMessage<String> droppableMsg = RealtimeMessage.ofDroppable(request.getEvent(), request.getContent());
    return Result.success(realtimeTemplate.sendToGroup(request.getGroupId(), droppableMsg));
}
```

#### 核心机制与生产边界
- **无 Pinning 并发写保序**：`ConcurrentWebSocketHandlerDecorator` 内层使用模块原生 `AtengWebSocketSessionDecorator`，队列与写出路径全面采用 `ReentrantLock`（`queueLock` 与 `flushLock` 分离），零 `synchronized` 关键字彻底杜绝 JDK 21+ 虚拟线程 Carrier Pinning 与 `TEXT_PARTIAL_WRITING` 崩溃；
- **智能分级丢帧与集群隔离**：在 `DROP_OLDEST_DROPPABLE` 策略下，缓冲区紧张时仅从队头淘汰 `droppable=true` 旧帧并计数（关键业务帧始终保活、长连接不断）；若关键帧自身击穿 `send-buffer-limit` 或触发 `CLOSE` 熔断，群组推流循环自动捕获 `SessionLimitExceededException` 隔离剔除慢连接，确保不拖垮同群其余健康成员。

---

### 3.2 声明式双向路由、DTO JSR-303 校验与拦截器链 (`@RealtimeAction` / `RealtimeActionInterceptor`)

#### 专属 YAML 配置
```yaml
ateng:
  boot:
    realtime:
      websocket:
        enabled: true                   # 启用 WebSocket 传输引擎（默认：true）
        path: /ws/realtime              # 端点路径（默认：/ws/realtime）
        reply-on-system-error: true     # 非业务未预期异常且携带 id 时是否回发脱敏 500 应答防客户端挂死（默认：true）
```

#### 实战业务代码 (逆向提取自 OrderConfirmActionRequest.java、ChatActionHandler.java 与 SampleActionAuditInterceptor.java)
```java
// 1. 上行强类型 DTO 与 JSR-303 约束（提取自 OrderConfirmActionRequest.java）
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OrderConfirmActionRequest implements Serializable {
    @NotBlank(message = "订单编号不能为空")
    private String orderId;

    @NotNull(message = "购买数量不能为 null")
    @Min(value = 1, message = "购买数量至少为 1")
    private Integer quantity;

    private String remark;
}

// 2. 上行双向处理与异常语义转译（提取自 ChatActionHandler.java）
@Slf4j
@Component
@RequiredArgsConstructor
public class ChatActionHandler {

    @RealtimeAction("order:query")
    public Result<Map<String, Object>> handleOrderQuery(Map<String, Object> payload) {
        String orderId = payload != null ? String.valueOf(payload.get("orderId")) : "ORD-001";
        return Result.success(Map.of("orderId", orderId, "status", "PAID", "amount", 199.9));
    }

    @RealtimeAction("order:cancel")
    public Result<Void> handleOrderCancel(Map<String, Object> payload) {
        String orderId = payload != null ? String.valueOf(payload.get("orderId")) : "ORD-001";
        throw new BusinessException(40001, "订单 [" + orderId + "] 已锁定不可取消");
    }

    @RealtimeAction("order:confirm")
    public Result<String> handleOrderConfirm(OrderConfirmActionRequest payload) {
        log.info("[Sample] 收到订单确认请求: orderId={}, quantity={}", payload.getOrderId(), payload.getQuantity());
        return Result.success("已确认订单 [" + payload.getOrderId() + "]，数量 " + payload.getQuantity());
    }
}

// 3. 责任链前置与收尾审计拦截器（提取自 SampleActionAuditInterceptor.java）
@Slf4j
@Order(100)
@Component
public class SampleActionAuditInterceptor implements RealtimeActionInterceptor {

    @Override
    public boolean preHandle(RealtimeSession session,
                             RealtimeMessage<?> message,
                             Object targetBean,
                             Method targetMethod,
                             Object[] args) {
        log.info("[Sample-Interceptor] 前置放行动作: event={}, sessionKey={}, method={}, traceId={}",
                message.getEvent(), session.getSessionKey(), targetMethod.getName(), MDC.get("traceId"));
        return true;
    }

    @Override
    public void afterCompletion(RealtimeSession session,
                                RealtimeMessage<?> message,
                                Object targetBean,
                                Method targetMethod,
                                Object result,
                                Throwable ex) {
        log.info("[Sample-Interceptor] 动作执行收尾: event={}, sessionKey={}, traceId={}, hasException={}",
                message.getEvent(), session.getSessionKey(), MDC.get("traceId"), ex != null);
    }
}
```

#### 核心机制与生产边界
- **泛型 DTO 反序列化与级联 `@Valid` 校验**：`RealtimeMessageDispatcher` 启动期校验事件唯一性并拒绝 `$` 系统保留前缀，预编译方法参数与排序拦截器缓存，兼容组合元注解与代理接口透穿；运行时通过 Jackson `JavaType` 完整还原泛型入参（如 `List<OrderItem>`）并递归执行 `ValidatorUtil.validate`，校验失败直接以 `{event}:reply` 回发 400 错误帧且保持长连接存活；
- **异步 Action 与五维上下文自动透传**：在慢 I/O 或耗时动作上声明 `@RealtimeAction(value = "report:export", async = true)`，调度器将任务派发至 Core 受管线程池并经 `RealtimeSessionAsyncContextSnapshotProvider` 自动透传五维上下文（`MDC`、`UserContextHolder`、`TenantContextHolder`、`IgnoreTenant` 与 `RealtimeSessionContextHolder`），结束时在 `finally` 确定性清理；
- **零信任身份隔离与异常兜底**：调度器忽略客户端消息体伪造的 `tenantId`（始终锁定握手认证态）并清洗 `traceId` 中的 `\r\n` 控制字符；`BusinessException` 原地转译为 `Result.failure(code, msg)`，非业务系统异常在 `reply-on-system-error=true` 且请求携带非空 `id` 时回发脱敏 500 帧防前端 Promise 永久挂起。

---

### 3.3 会话级自适应滑动窗口限流防刷与 4005 阶梯断开

#### 专属 YAML 配置
```yaml
ateng:
  boot:
    realtime:
      websocket:
        rate-limit:
          enabled: true                 # 开启会话级上行流量限制（默认：false）
          max-requests-per-second: 50   # 单会话每秒最大允许上行请求数（默认：50）
          consecutive-violations-before-close: 3 # 连续违规触发 4005 断开的次数阈值（默认：3；设为 0 表示仅警告不强断）
          max-pings-per-second: 30      # 应用层心跳 ping 独立宽松限流阈值（默认：30，0 表示不限，防心跳洪泛）
          violation-decay-window: 10s   # 连续违规计数衰减归零所需的静默合规时长（默认：10s，防卡节奏洗白）
```

#### 实战业务代码 (逆向提取自 RealtimeSessionManager.java 与 AtengWebSocketHandler.java)
```java
// 1. 开启配置后，RealtimeSessionManager#registerSession 自动为每条 WebSocket 会话装配独立限流器：
//    session.setRateLimiter(new SessionRateLimiter(properties.getWebsocket().getRateLimit()));

// 2. AtengWebSocketHandler#handleTextMessage 在 JSON 反序列化之前先执行频控（防恶意大 JSON 消耗 CPU）：
//    - 放行：RateLimitDecision.ALLOWED（正常进入 JSON 解析与 RealtimeMessageDispatcher）
//    - 首次/偶发超限：RateLimitDecision.WARNING -> 回发 429 警告帧，保持长连接存活且不污染当前滑窗
//      {"event":"error","data":{"code":429,"message":"Rate limit exceeded. Please slow down."}}
//    - 连续超限达阈值：RateLimitDecision.CLOSE -> 推送 429 熔断帧并以 4005 关闭连接
//      realtimeSession.close(RealtimeCloseStatus.RATE_LIMIT_EXCEEDED);
```

#### 核心机制与生产边界
- **单调时钟、不污染计数与独立 Ping 防洪泛**：`SessionRateLimiter` 基于 `System.nanoTime()` 单调时钟（免疫 NTP 校时回拨），超限请求直接拒绝而不挤占有效窗口配额；应用层 `ping` 文本帧走独立宽松的 `max-pings-per-second`（默认 30/s）限流通道，既不误杀正常心跳又防止心跳帧 DoS；
- **衰减窗与两阶梯精准惩戒**：违规计数须持续静默合规满 `violation-decay-window`（默认 `10s`）才衰减归零，杜绝攻击者卡点穿插单条合法包洗白计数；连续超限达 `consecutiveViolationsBeforeClose`（默认 3 次）即下发 `RealtimeCloseStatus.RATE_LIMIT_EXCEEDED (4005)` 物理切断。

---

### 3.4 原生二进制音视频流上行监听 SPI (`RealtimeBinaryMessageListener`)

#### 专属 YAML 配置
```yaml
ateng:
  boot:
    realtime:
      websocket:
        max-binary-message-buffer-size: 64KB # 底层容器单次二进制缓冲区上限（默认：64KB）
```

#### 实战业务代码 (逆向提取自 AudioBinaryStreamListener.java)
```java
@Slf4j
@Component
public class AudioBinaryStreamListener implements RealtimeBinaryMessageListener {

    @Override
    public void onBinaryMessage(RealtimeSession session, byte[] payload) {
        log.info("[Sample] 收到客户端原生二进制音频流分片: sessionKey={}, byteCount={}",
                session.getSessionKey(), payload != null ? payload.length : 0);
        // 直接交付语音识别 ASR 引擎或推入音频流队列，彻底规避 JSON 序列化损耗
    }
}
```

#### 核心机制与生产边界
- **正交双流与对称二进制跨集群回写**：二进制消息绕过 JSON 解析直达 `RealtimeBinaryMessageListener`；配合 `session.sendBinary(byte[])`、`realtimeTemplate.sendBinary(sessionKey, bytes)`、`sendBinaryToUser(userId, bytes)` 与 `sendBinaryToGroup(groupId, bytes)`，实现单会话、多端用户与群组的纯二进制跨节点双向流式交互；对 SSE 通道安全返回 `false` 且绝不误关健康会话。

---

### 3.5 多 WebSocket 端点隔离、只读大屏端与 `$subscribe` 群组鉴权

#### 专属 YAML 配置
```yaml
ateng:
  boot:
    realtime:
      websocket:
        endpoints:
          screen:                       # 逻辑端点标识（默认主端点保留 "default" -> /ws/realtime）
            path: /ws/screen            # 端点路径（启动期 Fail-Fast 校验唯一性）
            read-only: true             # 只读端点：放行 ping 与允许的自订阅，阻断业务写指令与二进制帧
            allow-anonymous: false      # 覆盖全局匿名开关，强制仅限授权共享票据接入
            allowed-auth-types:         # 仅允许认证类型 share_ticket（携带普通 Sa-Token 立即 403）
              - share_ticket
            token-query-param-names:    # 端点专属凭据参数名覆盖
              - shareToken
              - ticket
            max-connections-per-user: 0 # 0 表示单共享账号不限制大屏并发数
      group:
        client-subscribe-enabled: true  # 允许客户端发送 $subscribe / $unsubscribe（默认 false）
        allow-subscribe-on-read-only: true # 允许只读会话在群组鉴权通过后主动订阅目标看板群组
        max-groups-per-session: 100     # 单会话客户端主动订阅最大群组数上限（默认：100，0 表示不限）
        max-batch-subscribe-size: 50    # 单次批量订阅/退订指令最大群组数（默认：50）
        max-group-id-length: 128        # 单个群组 ID 最大长度（默认：128，且禁止控制字符）
```

#### 实战业务代码 (逆向提取自 SampleGroupAuthProvider.java 与 ChatActionHandler.java)
```java
// 1. 实现客户端主动订阅 Fail-Closed 权限裁判 SPI（提取自 SampleGroupAuthProvider.java）
@Component
public class SampleGroupAuthProvider implements RealtimeGroupAuthProvider {

    @Override
    public boolean canJoin(RealtimeSession session, String groupId) {
        if (groupId.startsWith("admin:") || groupId.startsWith("secret:")) {
            return false; // 拒绝订阅高敏内部群组，回执 $subscribe:reply (code=403)
        }
        if (groupId.startsWith("screen:")) {
            // 基于 Zero-Servlet 权限快照验证大屏分享票据作用域
            return session.hasScope("screen:view")
                    && (session.hasScope("screen:all") || session.hasScope(groupId));
        }
        return !session.isReadOnly();
    }
}

// 2. 在业务 @RealtimeAction 中零 Servlet 依赖读取当前会话作用域与只读视图（提取自 ChatActionHandler.java）
@RealtimeAction("screen:inspect-context")
public Result<Map<String, Object>> inspectSessionContext() {
    RealtimeSession current = RealtimeSessionContextHolder.getSession();
    return Result.success(Map.of(
            "userId", String.valueOf(current.getUserId()),
            "authType", String.valueOf(current.getAuthType()),
            "readOnly", current.isReadOnly(),
            "scopes", current.getScopes()
    ));
}
```

#### 核心机制与生产边界
- **端点级 Fail-Fast 与配额覆盖**：`RealtimeWebSocketEndpointSupport` 在启动阶段校验所有 `endpoints.*.path` 唯一性，并将逻辑 `endpointId`（兼容 `server.servlet.context-path`）、`allowedAuthTypes`、`readOnly` 与 `maxConnectionsPerUser` 隔离映射至对应路径；`maxConnectionsPerUser = 0` 时不限制多屏同主体并发数，且仅在同一 `endpointId` 维度独立计数。
- **`$subscribe`/`$unsubscribe` Fail-Closed 护栏**：默认关闭客户端自订阅（`client-subscribe-enabled=false`）；支持单组 `groupId` 与批量 `groupIds` 列表，若任一目标群组未经 `RealtimeGroupAuthProvider` 放行则整批原子拒绝（返回 `403`）杜绝部分入群泄露；未注册 `RealtimeGroupAuthProvider` Bean 仍严格返回 `403`，而服务端 `RealtimeTemplate.joinGroup/leaveGroup` 保持受信任直通；只读连接（`readOnly=true`）在处理器与调度器双层拦截所有非心跳、非允许订阅的业务写入及二进制帧。
- **Zero-Servlet 权限上下文清理**：`RealtimeSessionContextHolder` 绑定于调度执行期并严格在 `finally` 中 `clear()`，彻底杜绝线程池及虚拟线程上的 ThreadLocal 残留。

---

## 4. 轻量半双工 SSE 与打字机流式推流 (Server-Sent Events)

### 4.1 原生 `AtengSseController` 长连接托管与生命周期

#### 专属 YAML 配置
```yaml
ateng:
  boot:
    realtime:
      sse:
        enabled: true                   # 是否开启 SSE 传输引擎（默认：true）
        path: /sse/realtime             # SSE 长连接端点路径（默认：/sse/realtime）
        default-timeout: 30m            # SSE 长连接默认超时（默认：30m，0 表示容器永不超时）
        allowed-auth-types: []          # 允许接入 SSE 端点的认证方式白名单（空表示不限；非空拦截返回 403）
```

#### 实战业务代码 (逆向提取自 RealtimePushController.java 与 AtengSseController.java)
```java
// 1. 客户端接入：GET /sse/realtime?token=...&clientId=sse-01（支持 HTTP Header Last-Event-ID 断点续传）
//    由 AtengSseController#connect 自动完成鉴权、注册至 RealtimeSessionManager，并纳入心跳保活探针

// 2. 服务端向指定 SSE 端点定向推送（逆向提取自 RealtimePushController.java）
@PostMapping("/sse")
public Result<Boolean> sendViaSse(@RequestParam String userId,
                                  @RequestParam(defaultValue = "default") String clientId,
                                  @RequestParam String message) {
    log.info("[Sample] 触发 SSE 专线单播: userId={}, clientId={}", userId, clientId);
    boolean success = sendViaDedicatedChannel(userId, clientId, "notice:sse", false, message);
    return Result.success(success);
}

private boolean sendViaDedicatedChannel(String userId, String clientId, String event, boolean isWebSocket, String content) {
    SessionKey key = SessionKey.of(userId, clientId);
    RealtimeMessage<String> realtimeMessage = RealtimeMessage.of(event, content);
    return isWebSocket ? realtimeTemplate.sendViaWebSocket(key, realtimeMessage) : realtimeTemplate.sendViaSse(key, realtimeMessage);
}
```

#### 核心机制与生产边界
- **双通道统一索引、防反代缓冲与每会话写锁**：`AtengSseController` 底层创建 `AtengSseEmitter` 自动写入 `X-Accel-Buffering: no` 与 `Cache-Control: no-cache, no-transform` 响应头，杜绝 Nginx/ALB 缓冲滞留；`RealtimeSession` 配备每会话 `ReentrantLock sseWriteLock` 保障并发推流与 `:keepalive` 严格串行；当 `eviction-policy=reject` 触及配额上限时，在重放历史消息之前即拦截返回 `429 Too Many Requests`；
- **单向保活防误杀与死链即时回收**：`GhostConnectionDetector` 周期向 SSE 会话下发标准 `:keepalive\n\n` 注释帧（由 `SseStreamHelper.sendComment(emitter, "keepalive")` 驱动），避免 Nginx/ALB 因 `proxy_read_timeout` 静默掐断空闲连接；由于 SSE 为纯服务端下行通道无客户端 Pong 应答，SSE 豁免 `heartbeat.idle-timeout` 误杀（生命周期受 `sse.default-timeout` 默认 `30m` 托管），且当 `:keepalive` 写失败时立即清理失效会话。

---

### 4.2 `SseStreamHelper` 大模型打字机流与客户端中止静默拦截

#### 专属 YAML 配置
```yaml
ateng:
  boot:
    realtime:
      sse:
        enabled: true                   # 开启 SSE 传输基础设施（默认：true）
        default-timeout: 30m            # 默认 SseEmitter 超时阈值（默认：30m）
```

#### 实战业务代码 (逆向提取自 RealtimeSseStreamController.java)
```java
@Slf4j
@RestController
@RequestMapping("/sample/realtime/sse")
public class RealtimeSseStreamController {

    private static final String SSE_UTF8_MEDIA_TYPE = MediaType.TEXT_EVENT_STREAM_VALUE + ";charset=UTF-8";

    private final ObjectProvider<Executor> taskExecutorProvider;
    private final ObjectProvider<Executor> applicationTaskExecutorProvider;

    public RealtimeSseStreamController(
            @Qualifier("taskExecutor") ObjectProvider<Executor> taskExecutorProvider,
            @Qualifier("applicationTaskExecutor") ObjectProvider<Executor> applicationTaskExecutorProvider) {
        this.taskExecutorProvider = taskExecutorProvider;
        this.applicationTaskExecutorProvider = applicationTaskExecutorProvider;
    }

    @GetMapping(value = "/stream-llm", produces = SSE_UTF8_MEDIA_TYPE)
    public SseEmitter streamLlm(@RequestParam(defaultValue = "Explain realtime architecture") String prompt) {
        log.info("[Sample] 触发 LLM 打字机流式推流: prompt={}", prompt);
        SseEmitter emitter = SseStreamHelper.create(60_000L);
        Runnable task = AsyncContext.wrap(() -> {
            try {
                String[] words = {"[Prompt: ", prompt, "] ", "Hello", " ", "World", "!", " ", "This", " ", "is", " ", "ateng-boot-realtime", " ", "streaming."};
                for (String word : words) {
                    Thread.sleep(30);
                    // 若客户端主动断开连接，sendChunk 内部静默拦截并立即返回 false，及时停止下游推理算力消耗
                    boolean sent = SseStreamHelper.sendChunk(emitter, word);
                    if (!sent) {
                        log.debug("[Sample] 客户端已断开打字机推流，终止任务");
                        return;
                    }
                }
                SseStreamHelper.complete(emitter);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                SseStreamHelper.complete(emitter);
            }
        });

        Executor executor = resolveManagedExecutor();
        if (executor != null) {
            executor.execute(task);
        } else {
            task.run();
        }
        return emitter;
    }

    private Executor resolveManagedExecutor() {
        Executor executor = taskExecutorProvider.getIfAvailable();
        return executor != null ? executor : applicationTaskExecutorProvider.getIfAvailable();
    }
}
```

#### 核心机制与生产边界
- **防反代缓冲与 CRLF 帧防注入**：`SseStreamHelper.create` 默认返回 `AtengSseEmitter`（注入 `X-Accel-Buffering: no` 与 `Cache-Control: no-cache, no-transform`），同时在发送事件名、事件 ID 与注释前自动清洗 `\r`/`\n` 控制字符防止 SSE 协议帧注入；
- **零日志风暴熔断**：当浏览器取消 `fetch` 或关闭标签触发 `ClientAbortException` / `Broken pipe` / `async request timed out` 时，`sendChunk` / `sendEvent` / `completeWithError` 自动降级静默关闭，并返回 `false` 通知 AI 推理线程即时退出。

---

## 5. 分布式集群协同与群组广播治理 (Distributed Coordination)

### 5.1 去中心化 Redis Pub/Sub 广播总线与 `sourceNodeId` 防反射

#### 专属 YAML 配置
```yaml
ateng:
  boot:
    realtime:
      cluster-mode: auto                # AUTO (探测到 Redisson 自动启用集群广播，默认), STANDALONE (强制单机模式)
      cluster:
        topic: ateng:realtime:broadcast # 跨节点广播 Redis Topic 名称（默认：ateng:realtime:broadcast）
        apply-redis-key-prefix: true    # 是否自动幂等拼接全局 ateng.boot.redis.key-prefix 隔离多环境（默认：true）
        max-packet-size: 1MB            # 单次集群 Pub/Sub 广播报文体积上限（默认：1MB）
```

#### 实战业务代码 (逆向提取自 RealtimePushController.java)
```java
@PostMapping("/tenant")
public Result<Integer> sendToTenant(@RequestParam Long tenantId, @RequestParam String message) {
    int count = realtimeTemplate.sendToTenant(tenantId, RealtimeMessage.of("notice:tenant", message));
    return Result.success(count);
}

@PostMapping("/broadcast")
public Result<Integer> broadcast(@Valid @RequestBody PushBroadcastRequest request) {
    RealtimeMessage<String> message = RealtimeMessage.of(request.getEvent(), request.getContent());
    int count = request.getTenantId() != null
            ? realtimeTemplate.sendToTenant(request.getTenantId(), message)
            : realtimeTemplate.sendToAll(message);
    return Result.success(count);
}
```

#### 核心机制与生产边界
- **`StringCodec`、全局前缀隔离与分条保序消费**：集群通道统一采用 `StringCodec.INSTANCE` 并经 `RealtimeRedisKeyResolver` 自动幂等拼接 `ateng.boot.redis.key-prefix`（同 Redis 实例多环境物理隔离）；广播前拦截超 `max-packet-size` 大包防 OOM，接收侧通过 64 条带单线程 `StripedClusterPacketDispatcher` 保序解耦 Redisson Netty EventLoop；冷启动提供订阅宽限期，且停机销毁仅取消本节点监听而绝不 `topic.delete()` 误伤同集群活跃节点；
- **`sourceNodeId` 防反射环路**：每条跨节点 `RealtimeClusterPacket` 自动携带发布者节点不可变 UUID（`sourceNodeId`），订阅侧在第一行卫语句丢弃来自自身的包，彻底根除 Pub/Sub 广播风暴。

---

### 5.2 Redisson Set 正反向双索引群组纳管、排除发送方组播与解散通知

#### 专属 YAML 配置
```yaml
ateng:
  boot:
    realtime:
      cluster:
        group-key-prefix: ateng:realtime:cluster:group:       # 正向成员索引 Redis Set 前缀
        session-groups-key-prefix: ateng:realtime:cluster:session: # 反向群组索引 Redis Set 前缀
```

#### 实战业务代码 (逆向提取自 RealtimeGroupController.java)
```java
@RestController
@RequestMapping("/sample/realtime/group")
@RequiredArgsConstructor
public class RealtimeGroupController {

    private final RealtimeTemplate realtimeTemplate;

    @PostMapping("/send")
    public Result<Integer> sendToGroup(@Valid @RequestBody PushGroupMessageRequest request) {
        int count = realtimeTemplate.sendToGroup(request.getGroupId(),
                RealtimeMessage.of(request.getEvent(), request.getContent()));
        return Result.success(count);
    }

    @PostMapping("/send-except")
    public Result<Integer> sendToGroupExcept(@Valid @RequestBody PushGroupMessageRequest request) {
        List<SessionKey> excludeKeys = parseSessionKeys(request.getExcludeSessionKeys());
        int count = realtimeTemplate.sendToGroupExcept(request.getGroupId(),
                RealtimeMessage.of(request.getEvent(), request.getContent()), excludeKeys);
        return Result.success(count);
    }

    private List<SessionKey> parseSessionKeys(List<String> rawKeys) {
        if (CollectionUtils.isEmpty(rawKeys)) {
            return Collections.emptyList();
        }
        List<SessionKey> keys = new ArrayList<>(rawKeys.size());
        for (String raw : rawKeys) {
            if (StringUtils.hasText(raw)) {
                try {
                    keys.add(SessionKey.parse(raw.trim()));
                } catch (IllegalArgumentException e) {
                    throw new BusinessException(CommonResultCode.BAD_REQUEST,
                            "会话坐标格式非法，需符合 userId:deviceType:clientId 规范: " + raw, e);
                }
            }
        }
        return keys;
    }

    @PostMapping("/join")
    public Result<Void> joinGroup(@RequestParam String groupId, @RequestParam String userId) {
        realtimeTemplate.joinGroup(groupId, userId);
        return Result.success();
    }

    @PostMapping("/leave")
    public Result<Void> leaveGroup(@RequestParam String groupId, @RequestParam String userId) {
        realtimeTemplate.leaveGroup(groupId, userId);
        return Result.success();
    }

    @PostMapping("/dismiss")
    public Result<Integer> dismissGroup(@RequestParam String groupId) {
        int localEjected = realtimeTemplate.dismissGroup(groupId);
        return Result.success(localEjected);
    }

    @GetMapping("/members")
    public Result<GroupMembersVo> getGroupMembers(@RequestParam String groupId) {
        return Result.success(GroupMembersVo.builder()
                .groupId(groupId)
                .clusterCount(realtimeTemplate.getClusterGroupMemberCount(groupId))
                .clusterMembers(realtimeTemplate.getClusterGroupMembers(groupId))
                .localCount(realtimeTemplate.getGroupMemberCount(groupId))
                .localMembers(realtimeTemplate.getGroupSessions(groupId))
                .build());
    }
}
```

#### 核心机制与生产边界
- **三向 Set 索引与 `RBatch` 批处理**：除群组正向索引与会话反向索引外，新增节点归属 Set（`node-group-sessions:{nodeId}`）支撑节点 `kill -9` 宕机后的群组级联清场；加入、退出与批清场均使用 `RBatch` Pipeline 降低网络 RTT，并实现 `DisposableBean` 优雅释放；
- **远端 `dismissGroupLocally` 护键**：`dismissGroup` 仅由发起节点原子清除 Redis Set 并广播 `DISMISS_GROUP`，远端消费节点调用 `dismissGroupLocally` 仅清空本节点内存并下发 `group_dismissed` 事件，绝不二次删除 Redis 键误伤并发重建的同名群组；
- **排除发送方组播 (`sendToGroupExcept`) & `SessionKey.parse`**：`SessionKey` 在构造期前置阻断控制字符并支持含冒号 `userId` 的安全反向还原；多端协同在本地与跨节点全链路跳过排除列表。

---

### 5.3 集群在线连接度量上报与失联死节点惰性剔除

#### 专属 YAML 配置
```yaml
ateng:
  boot:
    realtime:
      cluster:
        nodes-hash-key: ateng:realtime:cluster:nodes # 节点在线度量 Redis Hash 键名
        metrics-interval: 5s            # 心跳上报周期（默认：5s；失联租约阈值为 max(3 * metrics-interval, 15s)）
```

#### 实战业务代码 (逆向提取自 RealtimeSessionController.java)
```java
@RestController
@RequestMapping("/sample/realtime/session")
@RequiredArgsConstructor
public class RealtimeSessionController {

    private final RealtimeTemplate realtimeTemplate;

    @GetMapping("/metrics")
    public Result<LocalMetricsVo> getLocalMetrics() {
        return Result.success(LocalMetricsVo.builder()
                .onlineCount(realtimeTemplate.getOnlineCount())
                .onlineUserCount(realtimeTemplate.getOnlineUserCount())
                .websocketCount(realtimeTemplate.getOnlineCountByChannel(ChannelType.WEBSOCKET))
                .sseCount(realtimeTemplate.getOnlineCountByChannel(ChannelType.SSE))
                .build());
    }

    @GetMapping("/cluster-metrics")
    public Result<Integer> getClusterOnlineCount() {
        return Result.success(realtimeTemplate.getClusterOnlineCount());
    }
}
```

#### 核心机制与生产边界
- **纯只读 CQS 与 Redis 服务端 `TIME` Lua CAS**：`getClusterOnlineCount()` 恪守严格只读（绝不写删 Redis）；心跳上报 `reportMetrics()` 通过 Redis 服务端 `TIME` 校准时间消除多 Pod 时钟漂移，以原子 Lua CAS 摘除超过 `max(3 * metricsInterval, 15s)` 未续期的失联死节点，并触发回调同步清理死节点用户在线表与分布式群组三向索引，全程零 `SCAN`；
- **异常降级保底**：Redis 不可用或读超时时安全回退 `sessionManager.getOnlineCount()`，不影响业务请求链路。

---

## 6. 可靠消息递送与离线暂存断点续传 (Reliable Delivery & Offline)

### 6.1 统一业务推送门面、事务提交后推送与排除会话单播 (`RealtimeTemplate`)

#### 专属 YAML 配置
```yaml
ateng:
  boot:
    realtime:
      enabled: true                     # 开启 RealtimeTemplate 自动装配（默认：true）
      cluster-mode: auto                # 推送自适应本地直发或跨节点广播（默认：AUTO）
```

#### 实战业务代码 (逆向提取自 RealtimePushController.java)
```java
@RestController
@RequestMapping("/sample/realtime/push")
@RequiredArgsConstructor
public class RealtimePushController {

    private final RealtimeTemplate realtimeTemplate;

    @PostMapping("/user-after-commit")
    public Result<Void> sendToUserAfterCommit(@Valid @RequestBody PushUserMessageRequest request) {
        RealtimeMessage<String> message = RealtimeMessage.of(request.getEvent(), request.getContent());
        if (StringUtils.hasText(request.getDeviceType()) && StringUtils.hasText(request.getClientId())) {
            SessionKey key = SessionKey.of(request.getUserId(), request.getDeviceType(), request.getClientId());
            realtimeTemplate.sendToSessionAfterCommit(key, message);
        } else {
            realtimeTemplate.sendToUserAfterCommit(request.getUserId(), message);
        }
        return Result.success();
    }

    @PostMapping("/user-except")
    public Result<Integer> sendToUserExcept(@Valid @RequestBody PushUserMessageRequest request) {
        RealtimeMessage<String> message = RealtimeMessage.of(request.getEvent(), request.getContent());
        List<SessionKey> excludeKeys = CollectionUtils.isEmpty(request.getExcludeClientIds())
                ? Collections.emptyList()
                : request.getExcludeClientIds().stream()
                .filter(StringUtils::hasText)
                .map(clientId -> SessionKey.of(request.getUserId(), request.getDeviceType(), clientId))
                .toList();
        int count = realtimeTemplate.sendToUserExcept(request.getUserId(), message, excludeKeys);
        return Result.success(count);
    }
    @PostMapping("/users")
    public Result<Integer> sendToUsers(@Valid @RequestBody PushUsersMessageRequest request) {
        RealtimeMessage<String> message = RealtimeMessage.of(request.getEvent(), request.getContent());
        int count = realtimeTemplate.sendToUsers(request.getUserIds(), request.getTenantId(), message);
        return Result.success(count);
    }

    @PostMapping("/endpoint")
    public Result<Integer> sendToEndpoint(@RequestParam String endpointId,
                                          @RequestParam(defaultValue = "endpoint:notice") String event,
                                          @RequestParam String content) {
        int count = realtimeTemplate.sendToEndpoint(endpointId, RealtimeMessage.of(event, content));
        return Result.success(count);
    }

    @PostMapping("/binary-user")
    public Result<Integer> sendBinaryToUser(@RequestParam String userId, @RequestParam String text) {
        int count = realtimeTemplate.sendBinaryToUser(userId, text.getBytes(StandardCharsets.UTF_8));
        return Result.success(count);
    }
}
```

#### 核心机制与生产边界
- **全对称多维投递与单会话异常隔离**：除单播/组播外，完整对称提供批量多用户去重推送（`sendToUsers`，单次预序列化复用）、逻辑端点广播与强退（`sendToEndpoint` / `kickoutEndpoint`）、单/多用户/群组二进制推送（`sendBinary*`，对 SSE 通道安全返回 `false` 绝不误关健康连接）以及 `sendToSession` / `sendViaWebSocket` / `sendViaSse` / `kickoutSession` 全跨节点集群路由；单条会话写出抛异常时原地隔离，绝不中断同批次其余健康会话的扇出；
- **全谱系事务提交后感知推送（`*AfterCommit`）**：通过 Spring `TransactionSynchronizationManager.isSynchronizationActive()` 检测活跃事务（覆盖 `sendToSession*` / `sendToUser*` / `sendToUsers*` / `sendToGroup*` / `sendToGroupCoalesced*` / `sendToEndpoint*` / `sendToTenant*` / `sendToAll*`）：
  - **存在活跃事务**：先冻结当前 `RealtimeMessage` 上下文元数据并捕获 Core 四维上下文快照（`MDC`/`User`/`Tenant`/`IgnoreTenant`），待数据库 `COMMIT` 成功后在 `afterCommit` 回调中恢复上下文并触发推送，末尾在 `finally` 清理上下文；若事务回滚，消息绝不发出；
  - **无活跃事务**：自动降级为立即同步发送，调用方无需编写 `if (tx)` 分支。
- **排除自身的多端定向推送（`sendToUserExcept`）**：面向同一账号多设备/多浏览器 Tab 状态同步，在本地投递与跨节点 Redis Pub/Sub 广播全链路中精确跳过 `excludeSessionKeys` 后扇出给其余设备；当目标用户在对应租户作用域下仍保有任何活跃打开会话或跨节点仍在线时视为在线不落盘，仅当全集群均无活跃会话且消息为持久化消息时才按需转存离线。

---

### 6.2 Redisson ZSet Lua 原子裁切、防 Pinning 并发安全与重连自动补发

#### 专属 YAML 配置
```yaml
ateng:
  boot:
    realtime:
      offline:
        enabled: true                   # 是否开启离线消息暂存（默认：false）
        max-messages-per-user: 100      # 单用户离线消息保留上限（默认：100，超出按 FIFO 淘汰防 OOM）
        ttl: 7d                         # 离线消息保留时间（默认：7d）
        key-prefix: ateng:realtime:offline: # 离线消息 Redis ZSet 键前缀
        auto-push-on-connect: true      # WebSocket 实名非只读重连建连时是否异步拉取并顺序补发（默认：false）
        max-local-users: 10000          # 单机内存离线邮箱允许缓存的最大用户数上限（默认：10000）
        max-message-size: 64KB          # 单条离线消息 JSON 体积上限（默认：64KB，防大包打爆 Redis）
        tenant-isolated: false          # 是否开启多租户离线邮箱键隔离（默认：false）
```

#### 实战业务代码 (逆向提取自 RealtimeOfflineController.java)
```java
@RestController
@RequestMapping("/sample/realtime/offline")
@RequiredArgsConstructor
public class RealtimeOfflineController {

    private final RealtimeTemplate realtimeTemplate;

    @PostMapping("/send-persistent")
    public Result<Integer> sendPersistent(@Valid @RequestBody SendOfflineMessageRequest request) {
        // 标记 persistent=true，当全集群均无该用户在线会话时自动写入离线暂存箱
        RealtimeMessage<String> message = RealtimeMessage.ofPersistent(request.getEvent(), request.getContent());
        int sent = realtimeTemplate.sendToUser(request.getUserId(), message);
        return Result.success(sent);
    }

    @GetMapping("/messages")
    public Result<List<RealtimeMessage<?>>> getOfflineMessages(@RequestParam String userId) {
        return Result.success(realtimeTemplate.getOfflineMessages(userId));
    }

    @PostMapping("/pull")
    public Result<List<RealtimeMessage<?>>> pullOfflineMessages(@RequestParam String userId) {
        return Result.success(realtimeTemplate.pullAndClearOfflineMessages(userId));
    }

    @GetMapping("/count")
    public Result<Integer> getOfflineMessageCount(@RequestParam String userId) {
        return Result.success(realtimeTemplate.getOfflineMessageCount(userId));
    }

    @DeleteMapping("/messages")
    public Result<Void> clearOfflineMessages(@RequestParam String userId) {
        realtimeTemplate.clearOfflineMessages(userId);
        return Result.success();
    }
}
```

#### 核心机制与生产边界
- **双刻度单调评分与单键 Lua 原子拉删**：`RedissonRealtimeOfflineMessageProvider` 写入采用 `ts * 1024 + seq` 双刻度单调 score（兼容历史毫秒 score 并彻底根除同毫秒乱序）+ 单次 Lua 原子 `ZADD + ZREMRANGEBYRANK + PEXPIRE`；拉取采用单键 Lua `PULL_AND_CLEAR_LUA` 原子执行 `ZRANGE + DEL`，彻底根除多端并发上线重复拉取同一批离线消息；超 `max-message-size` 直接前置拦截；支持 `tenant-isolated=true` 按租户物理隔离离线邮箱；
- **18 位 Snowflake `Last-Event-ID` 兜底与虚拟线程防 Pinning**：`getOfflineMessagesSince` 遇已被 FIFO 淘汰的 18 位 Snowflake 消息 ID 时安全兜底返回全部未过期消息防丢增量；单机降级 `InMemoryRealtimeOfflineMessageProvider` 受 `max-local-users` 约束且全 `ReentrantLock` 零 `synchronized`；
- **WebSocket 建连异步补发与零丢失补偿**：当 `offline.enabled=true` 且 `offline.auto-push-on-connect=true` 时，自动跳过匿名与只读会话，对实名认证用户在建连后异步拉取并按序下发；**若发送途中发生连接断开异常，框架立即将当前失败条及后续所有未投递消息逐条回存**，确保弱网闪断零丢失。

---

### 6.3 W3C SSE `Last-Event-ID` 只读断点续传

#### 专属 YAML 配置
```yaml
ateng:
  boot:
    realtime:
      sse:
        enabled: true                   # 开启原生 SSE /sse/realtime 端点（默认：true）
      offline:
        enabled: true                   # 开启离线存储以支撑历史事件断点查询（默认：false）
```

#### 实战业务代码 (逆向提取自 AtengSseController.java)
```java
// 1. 客户端断线重连携带 W3C 标准 Last-Event-ID 请求头或 Query 参数：
//    curl -N -H "Last-Event-ID: 1700000001000" "http://localhost:8080/sse/realtime?token=YOUR_TOKEN"

// 2. AtengSseController#replayMissedEventsIfNecessary 按断点只读窥探重放（不清除 ZSet，保障多端同时重连互不覆盖）：
String lastEventId = request.getHeader("Last-Event-ID");
List<RealtimeMessage<?>> missed = provider.getOfflineMessagesSince(userId, lastEventId);
if (!missed.isEmpty()) {
    for (RealtimeMessage<?> msg : missed) {
        SseStreamHelper.sendEvent(emitter, msg);
    }
}
```

#### 核心机制与生产边界
- **只读非破坏性重放**：`getOfflineMessagesSince` 基于 Redis ZSet `valueRange` / score 时间戳过滤，仅只读推流增量事件而不删除队列，保证同一用户多个浏览器标签或手机端并发重连时均可完整回放断点后事件。

---

### 6.4 高频推流单次预序列化 (`PreparedRealtimeMessage` / `sendRawText*`) 与有界窗口合流 (`RealtimeCoalescer`)

#### 专属 YAML 配置
```yaml
ateng:
  boot:
    realtime:
      coalesce:
        window: 80ms                    # 合流时间窗定频冲刷周期（默认：100ms）
        max-batch-size: 50              # MICRO_BATCH 单批最大合并条数（默认：100，达到即刻提前冲刷）
        max-pending-keys: 5000          # 待冲刷合流桶键数量上限（默认：10000）
        overflow-policy: drop_oldest    # 超限溢出策略：DROP_OLDEST（默认丢弃最旧桶）/ FLUSH_OLDEST（立即冲刷最旧桶防丢数据）
```

#### 实战业务代码 (逆向提取自 RealtimePushController.java)
```java
// 1. 预序列化复用推流：仅对 WS / SSE 载荷分别至多计算 1 次 JSON（集群跨节点同样不膨胀 Redis 报文）
@PostMapping("/group-prepared")
public Result<Integer> sendPreparedToGroup(@Valid @RequestBody PushGroupMessageRequest request) {
    PreparedRealtimeMessage prepared = realtimeTemplate.prepareMessage(
            RealtimeMessage.of(request.getEvent(), request.getContent()));
    return Result.success(realtimeTemplate.sendToGroup(request.getGroupId(), prepared));
}

// 2. 原始 JSON 零反序列化/再序列化透传（适合上游已序列化完行情报文广播）
@PostMapping("/group-raw")
public Result<Integer> sendRawTextToGroup(@Valid @RequestBody PushGroupMessageRequest request) {
    String rawJson = request.getContent().trim().startsWith("{")
            ? request.getContent()
            : JsonUtil.toJsonString(RealtimeMessage.of(request.getEvent(), request.getContent()));
    return Result.success(realtimeTemplate.sendRawTextToGroup(request.getGroupId(), rawJson));
}

// 3. 窗口合流群组推送：支持 LATEST_ONLY（最新快照覆盖）与 MICRO_BATCH（List<Object> 微批聚合并保留原始 event）
@PostMapping("/group-coalesced")
public Result<Void> sendCoalescedToGroup(@Valid @RequestBody PushGroupCoalescedRequest request) {
    CoalesceMode mode = request.getMode() != null ? request.getMode() : CoalesceMode.LATEST_ONLY;
    realtimeTemplate.sendToGroupCoalesced(
            request.getGroupId(),
            request.getCoalesceKey(),
            RealtimeMessage.of(request.getEvent(), request.getContent()),
            mode
    );
    return Result.success();
}
```

#### 核心机制与生产边界
- **$O(N) \to O(1)$ 单次序列化与空安全微批**：直接调用 `realtimeTemplate.sendToGroup`、`sendToUsers`、`sendToTenant`、`sendToAll` 或经由远端扩散时自动懒创建 `PreparedRealtimeMessage` 按通道单次序列化；`MICRO_BATCH` 完整容忍 `null` 载荷并仅当批次全部元素均标记 `droppable` 时才传递可丢弃标记；
- **延迟首拍、可控溢出与停机排空**：`RealtimeCoalescer` 采用 `Instant.now().plus(window)` 延迟首拍避免 `t=0` 提前冲刷；桶数触及 `max-pending-keys` 时按 `overflow-policy`（`DROP_OLDEST` 或 `FLUSH_OLDEST`）治理；并在停机阶段抢先排空全部挂起合流桶。

---

## 7. 全链路握手安全、会话生命周期与停机治理 (Security & Lifecycle)

### 7.1 三阶自适应握手鉴权、多账号体系与自定义令牌桥接

#### 专属 YAML 配置
```yaml
ateng:
  boot:
    realtime:
      auth:
        login-type: admin               # 实时通道绑定的 Sa-Token 账号体系标识（默认：null，回落为 "login" 主体系）
        token-name: X-Admin-Token       # 最高优先级统一令牌名（未配置时优先动态探测目标 StpLogic.getTokenName()）
        allow-anonymous: false          # 是否允许未携带凭据的匿名访客连接（默认：false）
        allow-cookie-auth: true         # 是否允许 Cookie 凭据提取（默认：true；生产建议关闭以消除 CSWSH）
        query-ticket-only: false        # 是否限制 URL Query 仅接收 rtkt_ 短票据（默认：false）
        auto-register-satoken-whitelist: true # 自动向 Sa-Token 路由拦截器放行已配置 WS/SSE 路径（默认：true）
        token-query-param-names:        # 次级回退：URL Query 参数凭据名称列表（按序匹配）
          - token
          - satoken
          - access_token
        header-name: Authorization      # 次级回退：HTTP 请求头凭据名称（默认：Authorization）
        token-prefix: "Bearer "         # HTTP 请求头凭据前缀（默认：Bearer ）
        cookie-name: satoken            # Cookie 凭据名称（默认：satoken；显式设置 token-name 时优先读取 token-name）
```

#### 实战业务代码 (逆向提取自 RealtimeAuthController.java)
```java
@RestController
@RequestMapping("/sample/realtime/auth")
@RequiredArgsConstructor
public class RealtimeAuthController {

    @PostMapping("/login")
    public Result<String> login(@RequestParam String userId,
                                @RequestParam(required = false) Long tenantId,
                                @RequestParam(required = false) String loginType,
                                @RequestParam(required = false) String deviceType) {
        String loginId = buildLoginId(userId, tenantId);
        StpLogic logic = resolveStpLogic(loginType);
        if (deviceType != null && !deviceType.isBlank()) {
            logic.login(loginId, deviceType.trim());
        } else {
            logic.login(loginId);
        }
        return Result.success(logic.getTokenValue());
    }

    @PostMapping("/logout")
    public Result<Void> logout(@RequestParam String userId,
                               @RequestParam(required = false) Long tenantId,
                               @RequestParam(required = false) String loginType) {
        String loginId = buildLoginId(userId, tenantId);
        resolveStpLogic(loginType).logout(loginId);
        return Result.success();
    }

    private StpLogic resolveStpLogic(String loginType) {
        if (loginType == null || loginType.isBlank() || StpUtil.TYPE.equals(loginType.trim())) {
            return StpUtil.getStpLogic();
        }
        String normalized = loginType.trim();
        StpLogic logic = SaManager.getStpLogic(normalized, false);
        if (logic == null) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST, "未注册的 Sa-Token 账号体系: " + normalized);
        }
        return logic;
    }
}
```

#### 核心机制与生产边界
- **端点级多账号体系隔离、封禁拦截与白名单自动豁免**：主端点及每个附加端点（`endpoints.<id>.login-type`）均可独立绑定 Sa-Token `loginType`；`SaTokenRealtimeAuthProvider` 显式拦截已封禁账号（`isDisable` 返回 `403`）、在 Token-Session 缺失角色权限时安全回退 Account-Session，并杜绝跨主体 Cookie 超管提权；引入 `ateng-boot-satoken` 时默认通过 `RealtimeSaTokenWhitelistConfiguration` 自动豁免全部已配置 WS/SSE 路径免遭全局路由拦截器前置误拦；
- **三阶统一提取、CSWSH 防卫与动态 TokenName 感知**：WebSocket 与 SSE 共用 `RealtimeTokenExtractor`，按 `URL Query -> HTTP Header -> Cookie` 顺序提取；配置 `allow-cookie-auth=false` 可阻断跨站 Cookie 劫持，配置 `query-ticket-only=true` 强制 URL 参数仅接受一次性 `rtkt_` 短票据；
- **严格安全拦截与防查询参数越权覆写**：非法/跨体系 Token 或非匿名缺凭据返回 `401`；SSE 携带有效 Token 时若 URL 传入冲突 `?userId=` / `?tenantId=` 返回 `403`；`DefaultRealtimeUserIdResolver` 兼容 `LoginUser` 上下文与复合 `loginId`（仅当首个 `_` 前缀为合法 `Long` 且后缀非空时拆分）。

---

### 7.2 Sa-Token 账号封禁 / 踢退与租户级 4002 强退切断联动

#### 专属 YAML 与启用前提
```yaml
# 引入 Sa-Token 后自动激活事件监听；多节点广播需确保 Redisson 可用且 cluster-mode 未禁用
ateng:
  boot:
    realtime:
      cluster-mode: auto                # 多节点集群自动广播 Sa-Token 强退切断指令（默认：AUTO）
      auth:
        login-type: admin               # 仅响应与当前实时通道（及 endpoints.*.login-type）匹配的账号体系
        kickout-disable-services:       # 触发实时强退的 Sa-Token 封禁 service 集合（默认：["login"]，避免子业务禁言误踢）
          - login
```

#### 实战业务代码 (逆向提取自 RealtimeAuthController.java 与 RealtimeSessionController.java)
```java
// 1. Sa-Token 账号强退与封禁（RealtimeAuthController）
@PostMapping("/kickout")
public Result<Void> kickout(@RequestParam String userId,
                            @RequestParam(required = false) Long tenantId,
                            @RequestParam(required = false) String loginType) {
    String loginId = buildLoginId(userId, tenantId);
    resolveStpLogic(loginType).kickout(loginId);
    return Result.success();
}

@PostMapping("/disable")
public Result<Void> disable(@RequestParam String userId,
                            @RequestParam(defaultValue = "86400") long disableTime,
                            @RequestParam(required = false) Long tenantId,
                            @RequestParam(required = false) String loginType) {
    String loginId = buildLoginId(userId, tenantId);
    resolveStpLogic(loginType).disable(loginId, disableTime);
    return Result.success();
}

// 2. 编程式租户级强退指定用户（RealtimeSessionController）
@PostMapping("/kickout-user")
public Result<Integer> kickoutUser(@RequestParam String userId,
                                   @RequestParam(required = false) Long tenantId) {
    int count = tenantId != null
            ? realtimeTemplate.kickoutUser(userId, tenantId, RealtimeCloseStatus.USER_KICKED_OUT)
            : realtimeTemplate.kickoutUser(userId);
    return Result.success(count);
}
```

#### 核心机制与生产边界
- **`doBefore*` 前置捕获与单端令牌指纹精准强退**：`RealtimeSaTokenListener` 在 `doBeforeLogout`、`doBeforeKickout`、`doBeforeReplaced` 阶段前置捕获未失效前的 `LoginUser` 与不可逆 SHA-256 `tokenFingerprint`；单令牌登出或顶号时调用 `realtimeTemplate.kickoutUserByToken(...)` 仅切断对应设备长连接而不误伤同账号其余健康设备，并同步推进短票据撤销水位；实现 `DisposableBean` 在容器销毁时自动摘除防内存泄漏；
- **`loginType` 与 `kickout-disable-services` 双重防误杀**：仅放行全局 `auth.login-type` 与各端点 `endpoints.*.login-type` 白名单集合；`doDisable` 严格匹配 `kickout-disable-services`（默认仅 `"login"`），确保评论/发帖等子业务禁言不误断长连接；
- **跨节点安全同步与双租户作用域隔离**：配套 `RealtimeClusterSecuritySyncListener` 消费跨节点 Sa-Token 领域事件并准确还原纯数字前缀 `loginId`；按 `(tenantId | originTenantId)` 精准下发 `4002 (USER_KICKED_OUT)` 阻断前端自动重连。

---

### 7.3 幽灵死链 60s 心跳探针排空 (`GhostConnectionDetector`)

#### 专属 YAML 配置
```yaml
ateng:
  boot:
    realtime:
      heartbeat:
        interval: 25s                   # 服务端保底心跳探测间隔（默认：25s）
        idle-timeout: 60s               # 空闲超时阈值（默认：60s，超时强制排空）
```

#### 核心机制与生产边界
- **延迟首拍与双模探测**：探针基于 Spring `SmartLifecycle` 托管生命周期，首拍延迟 `Instant.now().plus(interval)` 避免 `t=0` 误触发，周期性向 WebSocket 下发协议 Ping 帧、向 SSE 会话下发 `:keepalive\n\n` 保活注释；
- **严格基于上行活跃时间的死链排空**：对于双工 WebSocket 连接，探针严格依据 `lastInboundActiveTime`（仅客户端上行帧/心跳 Pong 刷新，绝不被服务端高频推送掩盖假死）判定 `idleTimeout`（默认 `60s`，且启动校验强制 `interval < idleTimeout`），超时即以 `RealtimeCloseStatus.IDLE_TIMEOUT (4004)` 排空释放；单向 SSE 豁免 `idleTimeout` 强杀，写失败即刻回收。

---

### 7.4 Spring `SmartLifecycle` 四阶优雅停机排空

#### 专属 YAML 配置
```yaml
ateng:
  boot:
    realtime:
      shutdown:
        enabled: true                   # 是否启用优雅停机排空（默认：true）
        drain-timeout: 3s               # 在途缓冲冲刷等待超时阈值（默认：3s）
        quiet-period: 500ms             # 握手熔断静默期（默认：500ms）
        close-on-refusing-traffic: true # 收到 ReadinessState.REFUSING_TRAFFIC 时是否立即幂等排空（默认：true）
```

#### 核心机制与生产边界
同时监听 Spring `AvailabilityChangeEvent<ReadinessState>`（`REFUSING_TRAFFIC` 立即幂等触发）与 `SmartLifecycle`（Phase `Integer.MAX_VALUE - 1000`）：
1. **0 会话快路径**：若当前节点无活跃连接且无挂起合流桶，标记 `draining=true` 并毫秒级完成收尾（不空等 `quiet-period` / `drain-timeout`）；
2. **阶段一（熔断新连接与排空合流桶）**：置位 `draining = true` 拒绝新握手（健康探针绕过缓存立即返回 `OUT_OF_SERVICE`），并先排空 `RealtimeCoalescer` 挂起合流桶；
3. **阶段二（广播 1012 重启帧并等待在途缓冲刷出）**：向活跃长连接下发 `RealtimeCloseStatus.SERVICE_RESTART (1012)` 并在 `drainTimeout` 内等待在途写缓冲排空，引导客户端带随机抖动指数退避重连其它健康 Pod；
4. **阶段三（物理切断与集群注销）**：注销集群广播监听（绝不删除共享 Redis Topic）与本节点群组映射，强制切断残留句柄。

---

### 7.5 单用户与全局并发连接配额、64 条带分段锁与驱逐策略 (`FIFO` / `LRU` / `REJECT`)

#### 专属 YAML 配置
```yaml
ateng:
  boot:
    realtime:
      session:
        max-connections-per-user: 10    # 单用户最大并发连接数配额（默认：10；设为 0 表示不限制）
        max-total-connections: 50000    # 单节点全局最大并发连接硬上限（默认：50000；设为 0 表示不限制，防 OOM）
        eviction-policy: fifo           # 超限驱逐策略：FIFO（踢最早创建，默认）/ LRU（踢最久未活跃）/ REJECT（拒绝新连接）
```

#### 实战业务代码 (逆向提取自 AtengSseController.java 与 RealtimeSessionController.java)
```java
// 1. 建连时由 AtengSseController / AtengWebSocketHandler 自动调用 RealtimeSessionManager#registerSession 执行配额治理：
boolean registered = sessionManager.registerSession(session);
if (!registered) {
    // 当 eviction-policy=reject 且连接数已达上限时，registerSession 返回 false 并已向新会话下发 4003 关闭帧
    SseStreamHelper.completeWithError(emitter, new IllegalStateException("Max connections exceeded"));
    return emitter;
}

// 2. 运行期实时查询当前节点会话连接指标（提取自 RealtimeSessionController.java）：
@GetMapping("/metrics")
public Result<LocalMetricsVo> getLocalMetrics() {
    int totalOnline = realtimeTemplate.getOnlineCount();
    int userCount = realtimeTemplate.getOnlineUserCount();
    int wsCount = realtimeTemplate.getOnlineCountByChannel(ChannelType.WEBSOCKET);
    int sseCount = realtimeTemplate.getOnlineCountByChannel(ChannelType.SSE);

    LocalMetricsVo vo = LocalMetricsVo.builder()
            .onlineCount(totalOnline)
            .onlineUserCount(userCount)
            .websocketCount(wsCount)
            .sseCount(sseCount)
            .build();
    return Result.success(vo);
}
```

#### 核心机制与生产边界
- **64 条带 `ReentrantLock`、全局硬上限与实例 CAS**：`RealtimeSessionManager` 采用 64 条带 `ReentrantLock` 保证高并发注册配额准入原子性（零 `synchronized` 契合虚拟线程），先检全局 `max-total-connections` 再按用户维度执行配额治理：
  - `EvictionPolicy.FIFO`：按建连时间踢除最早旧连接并下发 `4003 (MAX_CONNECTIONS_EXCEEDED)`；
  - `EvictionPolicy.LRU`：按最后活跃时间踢除最久未活跃旧连接并下发 `4003`；
  - `EvictionPolicy.REJECT`：拒绝接纳新连接并回发 `4003`（SSE 端点直接返回 HTTP `429 Too Many Requests`）。
- **实例 CAS 防重连竞态误删**：`removeSession` 校验会话对象引用相等性，彻底防止客户端快速闪断重连时旧连接的异步关闭回调误删新注册会话。

---

### 7.6 RFC 6455 生产扩展关闭状态码契约

| 状态码 | 常量定义 | 业务场景语义 | 客户端处理与重连建议 |
| :--- | :--- | :--- | :--- |
| **1000** | `NORMAL` | 正常自愿关闭连接 | 正常结束，无需重连 |
| **1012** | `SERVICE_RESTART` | 服务端优雅停机或应用重启 | **必须重连**：使用带随机抖动（Jitter）的指数退避重连，严防瞬间雪崩 |
| **4001** | `AUTH_FAILED` | Token 过期、无效或鉴权失败 | **严禁自动重连**：应引导用户重新登录或刷新 Token 凭据 |
| **4002** | `USER_KICKED_OUT` | 用户被管理员封禁或踢出下线 | **严禁自动重连**：弹出被踢提示并注销本地会话 |
| **4003** | `MAX_CONNECTIONS_EXCEEDED` | 单用户并发连接数超过配额上限 | **严禁重连**：提示用户关闭其他多余标签页或设备 |
| **4004** | `IDLE_TIMEOUT` | 连接假死或心跳无动静超过 60s 超时 | **允许重连**：延迟数秒后重新发起握手 |
| **4005** | `RATE_LIMIT_EXCEEDED` | 会话持续恶意高频上行刷量超限熔断 | **延迟重连**：提示用户操作过于频繁，冷却后重连 |

---

### 7.7 WebSocket / SSE 统一跨域治理与防呆校验

#### 专属 YAML 配置
```yaml
ateng:
  boot:
    realtime:
      cors:
        allowed-origins:                # 允许跨域的来源或有界子域通配符（WS 与 SSE 统一共享，默认值 ["*"]）
          - "https://app.example.com"
          - "https://*.admin.example.com"
        allow-credentials: true         # 是否允许携带凭据（Cookie / 认证头，默认：false）
```

#### 实测验证调用 (提取自 RealtimeMultiAccountAndCorsScenarioTest.java)
```bash
# 1. 白名单域名发起 SSE CORS 预检（HTTP 200 并回传 Access-Control-Allow-Origin 与 Allow-Credentials: true）
curl -i -X OPTIONS "http://localhost:8080/sse/realtime" \
  -H "Origin: https://app.example.com" \
  -H "Access-Control-Request-Method: GET"

# 2. 非白名单域名发起 SSE CORS 预检（HTTP 403 Invalid CORS request 拦截）
curl -i -X OPTIONS "http://localhost:8080/sse/realtime" \
  -H "Origin: https://evil.example.org" \
  -H "Access-Control-Request-Method: GET"
```

#### 核心机制与生产边界
- **Origin 前置防短票据盗销与 WS/SSE 同源治理**：`AtengWebSocketConfigurer` 强制将 `OriginHandshakeInterceptor` 置于拦截器链索引 `0`（先于 `AtengHandshakeInterceptor`），确保非法跨域请求在触发一次性短票据消费前即被 403 阻断；SSE 由 `AtengSseConfiguration` 统一共享 `RealtimeCorsSupport`；`allowed-origins` 为空列表 `[]` 时严格仅允许同源；
- **启动期防呆与高危 CSWSH 预警**：当 `allow-credentials=true` 且 `allowed-origins` 包含 `*`、`http://*`、`https://*`、`*://*`、`ws://*`、`wss://*` 等无边界通配符时启动阶段 Fail-Fast 抛出 `IllegalStateException`；当 `allowed-origins` 包含 `"*"` 且 `auth.allow-cookie-auth=true` 时，启动阶段输出高危 CSWSH 风险 `WARN` 日志提醒生产收紧白名单或关闭 Cookie 鉴权。

---

### 7.8 复合握手鉴权链、一次性 `rtkt_` 短票据、受控租户同步与子协议防反射清洗

#### 专属 YAML 配置
```yaml
ateng:
  boot:
    realtime:
      auth:
        tenant-header-name: X-Tenant-Id # 可选租户切换头覆盖（为空回退 SaToken TenantProperties#headerName -> X-Tenant-Id）
        allow-query-tenant-switch: false # 默认禁止通过 URL ?tenantId=... 切换租户（需超管 + 白名单 + 校验器三重授权方生效）
        ticket:
          enabled: true                 # 启用内置 rtkt_ 短票据签发与核销链（默认：true）
          default-ttl: 30s              # 默认短票据有效窗口（默认：30s）
          max-ttl: 5m                   # 允许签发的最大票据寿命上限（默认：5m）
          max-local-entries: 10000      # 单机有界内存票据上限
          redis-key-prefix: "ateng:realtime:ticket:" # Redis 集群票据 Key 前缀
          token-prefix: "rtkt_"         # 短票据凭据前缀（O(1) 快速识别防穿透）
      websocket:
        subprotocol:
          echo-mode: whitelist          # WHITELIST（默认白名单防反射）/ NONE（静默禁用）/ LEGACY（兼容模式）
          allowed-protocols:            # 白名单子协议（绝不反射提取出的认证 Token 字面量）
            - bearer
            - realtime.v1
```

#### 实战业务代码 (逆向提取自 RealtimeTicketController.java)
```java
// 1. 凭当前已认证 Sa-Token 会话兑换绑定 /ws/realtime 的一次性 rtkt_ 握手短票据
@PostMapping("/ws")
public Result<TicketIssueVo> issueWsTicket(@Valid @RequestBody(required = false) IssueWsTicketRequest request) {
    if (!StpUtil.isLogin()) {
        throw new BusinessException(CommonResultCode.UNAUTHORIZED, "当前未登录 Sa-Token 会话，无法签发短票据");
    }
    RealtimeUserIdentity identity = userIdResolver.resolve(StpUtil.TYPE, StpUtil.getLoginIdAsString(), null);
    RealtimeHandshakeTicket ticketPayload = RealtimeHandshakeTicket.builder()
            .userId(identity.userId())
            .tenantId(identity.tenantId())
            .originTenantId(identity.tenantId())
            .loginType(StpUtil.TYPE)
            .authType(RealtimeHandshakeTicket.DEFAULT_AUTH_TYPE)
            .endpointId(request != null ? request.getEndpointId() : null)
            .scopes(request != null && request.getScopes() != null ? request.getScopes() : Collections.emptySet())
            .build();
    String rawTicket = ticketService.issueTicket(ticketPayload); // 返回 rtkt_ 前缀一次性票据
    return Result.success(TicketIssueVo.builder().ticket(rawTicket).authType("ws_ticket").build());
}

// 2. 签发仅限 /ws/screen 只读端点的分享短票据（authType = share_ticket, readOnly = true）
@PostMapping("/screen-share")
public Result<TicketIssueVo> issueScreenShareTicket(@Valid @RequestBody IssueScreenShareTicketRequest request) {
    RealtimeUserIdentity identity = userIdResolver.resolve(StpUtil.TYPE, StpUtil.getLoginIdAsString(), null);
    RealtimeHandshakeTicket sharePayload = RealtimeHandshakeTicket.builder()
            .userId("share:" + identity.userId())
            .tenantId(identity.tenantId())
            .originTenantId(identity.tenantId())
            .authType("share_ticket")
            .readOnly(true)
            .endpointId("screen")
            .scopes(Set.of("screen:view", "screen:" + request.getScreenId().trim()))
            .build();
    return Result.success(TicketIssueVo.builder().ticket(ticketService.issueTicket(sharePayload)).build());
}
// 3. 对称主动撤销尚未核销的短票据（如用户取消投屏或主动退出）
@PostMapping("/revoke")
public Result<Boolean> revokeTicket(@RequestParam String ticket) {
    return Result.success(ticketService.revokeTicket(ticket));
}
```

#### 核心机制与生产边界
- **有序复合链 (`RealtimeHandshakeAuthChain`)**：默认注册 `RealtimeHandshakeTicketAuthProvider`（`order=-100`）、`SaTokenRealtimeAuthProvider`（`order=100`）及业务自定义 `RealtimeAuthHandshakeProvider`。返回 `null` 回落下一匹配者，抛出 `RealtimeAuthRejectedException` 立即中止返回 401/403，Redis 存储不可用时明确返回 `503` 而非伪装 `401`；
- **一次性核销、主动撤销、撤销水位与通道绑定**：`RedissonRealtimeHandshakeTicketStore` 采用原子 Lua `GET+DEL` 单 RTT 核销并支持对称 `revokeTicket` 与源令牌撤销水位（`revokeTokenTickets` / `isTicketRevoked`，封禁或单端登出后使此前签发的待消费短票据瞬间作废）；票据强校验 `endpointId`、`channelType` 与 `loginType` 归属防跨端越权；`RealtimeTenantResolver` 默认对齐 Sa-Token 超管切租户策略并保留 `originTenantId`；
- **`Sec-WebSocket-Protocol` 后置安全协商**：延后至握手鉴权成功后由 `AtengHandshakeInterceptor` 执行，默认仅按 `allowed-protocols` 白名单回写首个非 Token 协议头，绝不回显明文令牌。

---

### 7.9 低基数 Micrometer 可观测指标与双轨 Actuator 健康探针

#### 专属 YAML 配置
```yaml
ateng:
  boot:
    realtime:
      metrics:
        enabled: true                   # 启用 10 项低基数 Micrometer 指标采集（默认：true，存在 MeterRegistry 时生效）
      health:
        enabled: true                   # 是否启用独立模式内置实时健康探针自动装配（默认：true）
        cache-ttl: 5s                   # 独立模式健康探针防刷缓存时长（默认：0s 实时探测；排空态始终绕过缓存）
management:
  endpoints:
    web:
      exposure:
        include: health,metrics,info
```

#### 黄金指标与探针契约 (实测验证自 RealtimeControllersScenarioTest.java 与 RealtimeClusterDualModeScenarioTest.java)
| 指标名 / 探针 | 类型 | 低基数受控标签 | 语义说明 |
| :--- | :--- | :--- | :--- |
| `ateng.realtime.connections.active` | `Gauge` | `channel` (`websocket`/`sse`) | 当前节点活跃长连接实时数量 |
| `ateng.realtime.handshakes.total` | `Counter` | `channel`, `result`, `reason` | 握手建连成功/拒绝计数 |
| `ateng.realtime.sessions.closed.total` | `Counter` | `channel`, `reason` | 会话正常关闭、超时、踢退与限流断开计数 |
| `ateng.realtime.messages.inbound.total` | `Counter` | `channel`, `type` | 上行文本、心跳、二进制与订阅帧计数 |
| `ateng.realtime.messages.outbound.total` | `Counter` | `channel`, `result` | 下行投递成功、背压丢弃与失败计数 |
| `ateng.realtime.actions.duration` | `Timer` | `result` | `@RealtimeAction` 调度执行耗时分布 |
| `ateng.realtime.cluster.packets.total` | `Counter` | `direction`, `type`, `result` | 集群广播报文发布与消费计数 |
| `ateng.realtime.offline.operations.total` | `Counter` | `operation`, `result` | 离线消息写入、拉取、重放与回存计数 |
| `ateng.realtime.tickets.operations.total` | `Counter` | `operation`, `result` | 短票据签发、核销与撤销计数 |
| `ateng.realtime.coalesce.flushes.total` | `Counter` | `mode`, `result` | 合流窗口冲刷与溢出驱逐计数 |
| `GET /actuator/health` (`components.realtime`) | `HealthIndicator` | - | O(1) 计数 + `draining` 绕过缓存返 `OUT_OF_SERVICE` + 集群 `isHealthy()` 实测与凭据脱敏 |

#### 核心机制与生产边界
- **严格防基数爆炸**：`RealtimeMetrics` 禁止将 `userId`、`sessionId`、`groupId`、`clientId` 或动态路径注入标签，并在标签归一化层截断非法长字符串；未引入 Micrometer 时自动降级为 `RealtimeMetricsRecorder.NOOP` 零开销；
- **双轨平滑衔接**：仅引入 `spring-boot-starter-actuator` 时装配 `io.github.atengk.boot.realtime.health.RealtimeHealthIndicator`（支持 `health.cache-ttl` 单调时钟防刷）；同时引入 `ateng-boot-observability` 时由具备异步超时熔断能力的 `observability.health.RealtimeHealthIndicator` 通过 `@AutoConfigureBefore` 自动无缝接管，绝不产生同名 Bean 冲突。

---

## 8. 生产扩展接管与高阶定制 (Customization & SPI Panorama)

### 8.1 自定义握手鉴权提供者 SPI (`RealtimeAuthHandshakeProvider`)
当默认 Sa-Token 鉴权无法满足定制诉求（如私有 JWT、mTLS 证书），声明实现 Bean 并实现核心抽象方法 `authenticate(String token)` 即可无缝接管（亦可按需覆写双参重载 `authenticate(String token, Map<String, Object> attributes)` 读取握手请求上下文）：
```java
@Component
public class CustomRealtimeAuthProvider implements RealtimeAuthHandshakeProvider {

    @Override
    public RealtimeAuthPayload authenticate(String token) {
        if (!"YOUR_VALID_SECRET_TOKEN".equals(token)) {
            return null; // 返回 null 立即触发 401 握手拒绝
        }
        return RealtimeAuthPayload.builder()
                .userId("user-custom-007")
                .deviceType("WEB")
                .tenantId(1001L)
                .build();
    }
}
```

### 8.2 自定义上行 `@RealtimeAction` 拦截器 SPI (`RealtimeActionInterceptor`)
注册多个 `RealtimeActionInterceptor` Bean 并配合 `@Order` 编排责任链，统一拦截上行动作方法执行权限校验或耗时审计（提取自 `SampleActionAuditInterceptor.java`）：
```java
@Slf4j
@Order(100)
@Component
public class CustomActionAuditInterceptor implements RealtimeActionInterceptor {

    @Override
    public boolean preHandle(RealtimeSession session,
                             RealtimeMessage<?> message,
                             Object targetBean,
                             Method targetMethod,
                             Object[] args) {
        log.info("[Audit] 前置校验: event={}, userId={}, traceId={}",
                message.getEvent(), session.getUserId(), MDC.get("traceId"));
        return true; // 返回 false 立即中止目标动作执行
    }

    @Override
    public void afterCompletion(RealtimeSession session,
                                RealtimeMessage<?> message,
                                Object targetBean,
                                Method targetMethod,
                                Object result,
                                Throwable ex) {
        // 早于调度器 finally 中的四维上下文 clear() 执行
        log.info("[Audit] 收尾完成: event={}, hasException={}", message.getEvent(), ex != null);
    }
}
```

### 8.3 自定义离线消息暂存 SPI (`RealtimeOfflineMessageProvider`)
当需将离线消息持久化至关系型数据库或审计库时，声明自定义 Bean 即可覆盖默认的 Redisson/内存实现：
```java
@Component
public class CustomDatabaseOfflineMessageProvider implements RealtimeOfflineMessageProvider {

    @Override
    public void saveOfflineMessage(Object userId, RealtimeMessage<?> message) {
        // 写入数据库离线表
    }

    @Override
    public List<RealtimeMessage<?>> pullAndClearOfflineMessages(Object userId) {
        return Collections.emptyList();
    }

    @Override
    public List<RealtimeMessage<?>> getOfflineMessages(Object userId) {
        return Collections.emptyList();
    }

    @Override
    public List<RealtimeMessage<?>> getOfflineMessagesSince(Object userId, long fromTimestamp) {
        return Collections.emptyList();
    }

    @Override
    public void clearOfflineMessages(Object userId) {}

    @Override
    public int getOfflineMessageCount(Object userId) {
        return 0;
    }
}
```

### 8.4 监听原生连接生命周期事件与会话 SPI (`RealtimeConnectedEvent` / `RealtimeSessionListener`)
```java
@Component
@Slf4j
public class RealtimeAuditEventListener {

    @EventListener
    public void onConnected(RealtimeConnectedEvent event) {
        log.info("[Audit] 客户端上线: sessionKey={}, userId={}, tenantId={}, channel={}",
                event.getSessionKey(), event.getUserId(), event.getTenantId(), event.getChannelType());
    }

    @EventListener
    public void onDisconnected(RealtimeDisconnectedEvent event) {
        log.info("[Audit] 客户端离线: sessionKey={}, channel={}, closeStatus={}",
                event.getSessionKey(), event.getChannelType(), event.getCloseStatus());
    }
}
```

---

### 8.5 自定义复合 `loginId` 归一化与 `StpLogic` 解析 SPI

#### 自定义 Bean 注册示例
```java
@Configuration
public class CustomRealtimeAuthSpiConfig {

    /**
     * 自定义复合 loginId 身份归一化规则（握手鉴权与 Sa-Token 强退监听器两端对称共享）
     */
    @Bean
    public RealtimeUserIdResolver realtimeUserIdResolver() {
        return new RealtimeUserIdResolver() {
            @Override
            public String resolveUserId(String loginType, Object loginId) {
                // 例：解析形如 "sys:100:user01" 的自定义复合账号标识
                String[] parts = String.valueOf(loginId).split(":");
                return parts.length == 3 ? parts[2] : String.valueOf(loginId);
            }

            @Override
            public Long resolveTenantId(String loginType, Object loginId) {
                String[] parts = String.valueOf(loginId).split(":");
                return parts.length == 3 ? Long.parseLong(parts[1]) : null;
            }
        };
    }

    /**
     * 自定义多账号体系 StpLogic 解析策略（替代默认 Spring Bean / SaManager / LoginHelper 链）
     */
    @Bean
    public RealtimeStpLogicResolver realtimeStpLogicResolver() {
        return loginType -> "member".equals(loginType) ? SaManager.getStpLogic("member") : StpUtil.getStpLogic();
    }
}
```

#### 核心机制与生产边界
- **覆盖优先级与对称性**：`RealtimeUserIdResolver` 注入后同时接管 `SaTokenRealtimeAuthProvider` 与 `RealtimeSaTokenListener`（包括内部 `LoginUser` 解析逻辑），保证建连时的 `(userId, tenantId)` 与强退事件完全一致；若只需单维提取也可直接使用 Lambda `(loginType, loginId) -> ...`。
- **安全空值返回**：`RealtimeStpLogicResolver.resolve(loginType)` 返回 `null` 或 `RealtimeUserIdResolver.resolve(...)` 返回空/空白 `userId` 时，握手鉴权安全拒收 401、监听器安全跳过强退，绝不私自向 `SaManager` 注入未声明的匿名体系。

---

### 8.6 受控租户解析、客户端群组鉴权与自定义短票据存储 SPI

```java
@Configuration
public class AdvancedRealtimeSpiConfig {

    /**
     * 1. 自定义租户切换 SPI（覆写默认 Sa-Token 超管/X-Tenant-Id 同步逻辑）
     */
    @Bean
    public RealtimeTenantResolver realtimeTenantResolver() {
        return (context, loginType, loginId, originTenantId, rawLoginUser) -> {
            String headerTenant = context != null ? context.getHeader("X-Tenant-Id") : null;
            return (headerTenant != null && !headerTenant.isBlank()) ? Long.valueOf(headerTenant) : originTenantId;
        };
    }

    /**
     * 2. 客户端 $subscribe / $unsubscribe 权限仲裁 SPI（参考 SampleGroupAuthProvider）
     */
    @Bean
    public RealtimeGroupAuthProvider realtimeGroupAuthProvider() {
        return (session, groupId) -> !groupId.startsWith("admin:") && session.hasScope("screen:view");
    }

    /**
     * 3. 接管一次性短票据持久化介质（如存储至关系库/自定义签名 JWT）
     */
    @Bean
    public RealtimeHandshakeTicketStore realtimeHandshakeTicketStore() {
        return new InMemoryRealtimeHandshakeTicketStore(10_000);
    }
}
```

---

## 9. 完整 YAML 配置属性清单 (Configuration Properties Appendix)

| 配置属性路径 | 类型 | 默认值 | 详细说明 | 对应能力章节 |
| :--- | :--- | :--- | :--- | :--- |
| `ateng.boot.realtime.enabled` | `boolean` | `true` | 是否启用实时通信底座自动装配 | 第 1 章 |
| `ateng.boot.realtime.cluster-mode` | `ClusterMode` | `AUTO` | 集群模式：`AUTO` (探测到 Redisson 自动启用集群，默认), `STANDALONE` (强制单机模式) | 第 5 章 |
| `ateng.boot.realtime.cluster.topic` | `String` | `ateng:realtime:broadcast` | 集群跨节点广播 Redis Topic 名称 | 第 5.1 节 |
| `ateng.boot.realtime.cluster.nodes-hash-key` | `String` | `ateng:realtime:cluster:nodes` | 集群在线节点心跳度量上报 Redis Hash 键名 | 第 5.3 节 |
| `ateng.boot.realtime.cluster.group-key-prefix` | `String` | `ateng:realtime:cluster:group:` | 集群分布式群组正向成员索引 Redis Set 键前缀 | 第 5.2 节 |
| `ateng.boot.realtime.cluster.session-groups-key-prefix` | `String` | `ateng:realtime:cluster:session:` | 集群分布式群组反向所属索引 Redis Set 键前缀 | 第 5.2 节 |
| `ateng.boot.realtime.cluster.metrics-interval` | `Duration` | `5s` | 集群节点度量上报心跳周期（死节点失联阈值为 `max(3*interval, 15s)`） | 第 5.3 节 |
| `ateng.boot.realtime.cluster.apply-redis-key-prefix` | `boolean` | `true` | 是否自动幂等拼接全局 `ateng.boot.redis.key-prefix` 隔离同 Redis 多环境 | 第 5.1 节 |
| `ateng.boot.realtime.cluster.max-packet-size` | `DataSize` | `1MB` | 单次集群 Pub/Sub 广播报文最大允许体积上限（防大包打爆总线） | 第 5.1 节 |
| `ateng.boot.realtime.websocket.enabled` | `boolean` | `true` | 是否开启 WebSocket 传输引擎 | 第 3.1 节 |
| `ateng.boot.realtime.websocket.path` | `String` | `/ws/realtime` | WebSocket 统一端点接入路径 | 第 3.1 节 |
| `ateng.boot.realtime.websocket.max-text-message-buffer-size` | `DataSize` | `64KB` | 底层容器单次文本消息缓冲区上限 | 第 3.1 节 |
| `ateng.boot.realtime.websocket.max-binary-message-buffer-size` | `DataSize` | `64KB` | 底层容器单次二进制消息缓冲区上限 | 第 3.4 节 |
| `ateng.boot.realtime.websocket.async-send-timeout` | `Duration` | `10s` | 底层容器异步发送超时阈值 | 第 3.1 节 |
| `ateng.boot.realtime.websocket.send-buffer-limit` | `DataSize` | `512KB` | `AtengWebSocketSessionDecorator` 发送缓冲队列上限 | 第 3.1 节 |
| `ateng.boot.realtime.websocket.send-timeout` | `Duration` | `10s` | `AtengWebSocketSessionDecorator` 单次写超时阈值 | 第 3.1 节 |
| `ateng.boot.realtime.websocket.overflow-policy` | `BufferOverflowPolicy` | `CLOSE` | 慢消费者缓冲区溢出策略（`CLOSE` / `DROP_OLDEST_DROPPABLE`） | 第 3.1 节 |
| `ateng.boot.realtime.websocket.reply-on-system-error` | `boolean` | `true` | `@RealtimeAction` 非业务系统异常且携带 `id` 时是否回发脱敏 500 应答 | 第 3.2 节 |
| `ateng.boot.realtime.websocket.subprotocol.echo-mode` | `SubprotocolEchoMode` | `WHITELIST` | `Sec-WebSocket-Protocol` 回写清洗策略（`WHITELIST` / `NONE` / `LEGACY`） | 第 7.8 节 |
| `ateng.boot.realtime.websocket.subprotocol.allowed-protocols` | `List<String>` | `["bearer", "realtime.v1"]` | 白名单子协议允许列表（忽略大小写） | 第 7.8 节 |
| `ateng.boot.realtime.websocket.endpoints` | `Map<String, WebSocketEndpointProperties>` | `{}` | 多 WebSocket 端点隔离配置（`path`/`login-type`/`allowed-auth-types`/`allow-anonymous`/`token-name`/`token-query-param-names`/`read-only`/`max-connections-per-user`/`subprotocol`/`cors`） | 第 3.5 节 |
| `ateng.boot.realtime.group.client-subscribe-enabled` | `boolean` | `false` | 是否允许客户端主动发送 `$subscribe` / `$unsubscribe` | 第 3.5 节 |
| `ateng.boot.realtime.group.allow-subscribe-on-read-only` | `boolean` | `true` | 是否允许只读会话在鉴权通过后发送订阅指令 | 第 3.5 节 |
| `ateng.boot.realtime.group.max-groups-per-session` | `int` | `100` | 单会话客户端主动订阅允许加入的最大群组数量（0 表示不限） | 第 3.5 节 |
| `ateng.boot.realtime.group.max-batch-subscribe-size` | `int` | `50` | 单次 `$subscribe` / `$unsubscribe` 批量指令最大群组数上限 | 第 3.5 节 |
| `ateng.boot.realtime.group.max-group-id-length` | `int` | `128` | 单个群组 ID 最大允许字符长度（同时禁止控制字符） | 第 3.5 节 |
| `ateng.boot.realtime.coalesce.window` | `Duration` | `100ms` | 有界窗口推流合流冲刷周期 | 第 6.4 节 |
| `ateng.boot.realtime.coalesce.max-batch-size` | `int` | `100` | `MICRO_BATCH` 模式单批最大消息条数（达上限即提前冲刷） | 第 6.4 节 |
| `ateng.boot.realtime.coalesce.max-pending-keys` | `int` | `10000` | 合流缓冲最多容纳键数（超限按 `overflow-policy` 治理） | 第 6.4 节 |
| `ateng.boot.realtime.coalesce.overflow-policy` | `CoalesceOverflowPolicy` | `DROP_OLDEST` | 合流桶满溢出策略（`DROP_OLDEST` / `FLUSH_OLDEST`） | 第 6.4 节 |
| `ateng.boot.realtime.websocket.rate-limit.enabled` | `boolean` | `false` | 是否开启会话级上行流量限制 | 第 3.3 节 |
| `ateng.boot.realtime.websocket.rate-limit.max-requests-per-second` | `int` | `50` | 单会话每秒最大允许上行请求数 | 第 3.3 节 |
| `ateng.boot.realtime.websocket.rate-limit.consecutive-violations-before-close` | `int` | `3` | 连续超限触发强制断开（`4005`）的违规次数阈值（0 表示不强制断开） | 第 3.3 节 |
| `ateng.boot.realtime.websocket.rate-limit.max-pings-per-second` | `int` | `30` | 单会话每秒允许的最大应用层心跳 `ping` 次数（0 表示不限） | 第 3.3 节 |
| `ateng.boot.realtime.websocket.rate-limit.violation-decay-window` | `Duration` | `10s` | 连续违规计数衰减归零所需的静默合规时长窗口 | 第 3.3 节 |
| `ateng.boot.realtime.cors.allowed-origins` | `List<String>` | `["*"]` | WebSocket 与 SSE 共享的允许跨域来源列表（空列表 `[]` 仅允许同源） | 第 1.2 / 7.7 节 |
| `ateng.boot.realtime.cors.allow-credentials` | `boolean` | `false` | 是否允许跨域请求携带凭据；为 `true` 时禁止搭配 `*` 等无边界通配符 | 第 7.7 节 |
| `ateng.boot.realtime.sse.enabled` | `boolean` | `true` | 是否开启 SSE 传输引擎 | 第 4.1 节 |
| `ateng.boot.realtime.sse.path` | `String` | `/sse/realtime` | SSE 统一长连接端点路径 | 第 4.1 节 |
| `ateng.boot.realtime.sse.default-timeout` | `Duration` | `30m` | SSE 默认长连接超时时间（`0` 表示容器永不超时） | 第 4.1 节 |
| `ateng.boot.realtime.sse.allowed-auth-types` | `Set<String>` | `[]` | 允许接入 SSE 端点的认证方式白名单（空表示不限；非空拦截返 403） | 第 4.1 节 |
| `ateng.boot.realtime.session.max-connections-per-user` | `int` | `10` | 单用户最大并发连接数配额（0 表示不限制） | 第 7.5 节 |
| `ateng.boot.realtime.session.max-total-connections` | `int` | `50000` | 单节点全局最大并发连接总数硬上限（0 表示不限制，防 OOM） | 第 7.5 节 |
| `ateng.boot.realtime.session.eviction-policy` | `EvictionPolicy` | `FIFO` | 连接数超过配额时的驱逐策略 (`FIFO` / `LRU` / `REJECT`) | 第 7.5 节 |
| `ateng.boot.realtime.heartbeat.interval` | `Duration` | `25s` | 服务端保底心跳探测间隔（须严格小于 `idle-timeout`） | 第 7.3 节 |
| `ateng.boot.realtime.heartbeat.idle-timeout` | `Duration` | `60s` | WebSocket 连接无上行动静的空闲超时阈值，超时主动排空（`4004`；SSE 单向通道豁免） | 第 7.3 节 |
| `ateng.boot.realtime.auth.login-type` | `String` | `null` | 实时通道绑定的 Sa-Token 账号体系标识（为空或 `"login"` 时回落默认主体系） | 第 7.1 / 7.2 节 |
| `ateng.boot.realtime.auth.token-name` | `String` | `null` | 最高优先级统一令牌名（未配置时优先探测目标 `StpLogic.getTokenName()`） | 第 7.1 节 |
| `ateng.boot.realtime.auth.allow-anonymous` | `boolean` | `false` | 是否允许未携带凭据的匿名访客连接 | 第 7.1 节 |
| `ateng.boot.realtime.auth.allow-cookie-auth` | `boolean` | `true` | 是否允许通过 Cookie 提取握手凭据（关闭可消除 CSWSH 风险） | 第 7.1 / 7.7 节 |
| `ateng.boot.realtime.auth.query-ticket-only` | `boolean` | `false` | 是否限制 URL Query 参数仅接受一次性 `rtkt_` 短票据 | 第 7.1 / 7.8 节 |
| `ateng.boot.realtime.auth.auto-register-satoken-whitelist` | `boolean` | `true` | 存在 `ateng-boot-satoken` 时是否自动注册白名单放行全部已配置 WS/SSE 路径 | 第 7.1 节 |
| `ateng.boot.realtime.auth.kickout-disable-services` | `Set<String>` | `["login"]` | 触发实时会话强退的 Sa-Token 封禁 `service` 集合 | 第 7.2 节 |
| `ateng.boot.realtime.auth.token-query-param-names` | `List<String>` | `["token", "satoken", "access_token"]` | Query URL 参数中凭据提取参数名列表 | 第 7.1 节 |
| `ateng.boot.realtime.auth.header-name` | `String` | `Authorization` | HTTP 请求头凭据名称 | 第 7.1 节 |
| `ateng.boot.realtime.auth.token-prefix` | `String` | `Bearer ` | HTTP 请求头凭据前缀 | 第 7.1 节 |
| `ateng.boot.realtime.auth.cookie-name` | `String` | `satoken` | Cookie 凭据名称 | 第 7.1 节 |
| `ateng.boot.realtime.auth.tenant-header-name` | `String` | `null` | 可选租户切换头覆盖名称（为空回退 SaToken 配置或 `X-Tenant-Id`） | 第 7.8 节 |
| `ateng.boot.realtime.auth.allow-query-tenant-switch` | `boolean` | `false` | 是否允许通过 Query `?tenantId` 联动超级管理员租户切换 | 第 7.8 节 |
| `ateng.boot.realtime.auth.ticket.enabled` | `boolean` | `true` | 是否启用一次性 `rtkt_` 握手短票据签发与核销 | 第 7.8 节 |
| `ateng.boot.realtime.auth.ticket.default-ttl` | `Duration` | `30s` | 一次性握手短票据默认有效时长（须 `<= max-ttl`） | 第 7.8 节 |
| `ateng.boot.realtime.auth.ticket.max-ttl` | `Duration` | `5m` | 签发握手短票据允许的最大生命周期上限 | 第 7.8 节 |
| `ateng.boot.realtime.auth.ticket.max-local-entries` | `int` | `10000` | 单机内存有界短票据最大容量上限 | 第 7.8 节 |
| `ateng.boot.realtime.auth.ticket.redis-key-prefix` | `String` | `ateng:realtime:ticket:` | Redis 集群短票据键前缀 | 第 7.8 节 |
| `ateng.boot.realtime.auth.ticket.token-prefix` | `String` | `rtkt_` | 短票据凭据前缀（$O(1)$ 快速识别防穿透） | 第 7.8 节 |
| `ateng.boot.realtime.offline.enabled` | `boolean` | `false` | 是否启用离线消息暂存 | 第 6.2 节 |
| `ateng.boot.realtime.offline.max-messages-per-user` | `int` | `100` | 单用户离线消息最大保留条数（超出按 FIFO 淘汰防 OOM） | 第 6.2 节 |
| `ateng.boot.realtime.offline.ttl` | `Duration` | `7d` | 离线消息保留时间 | 第 6.2 节 |
| `ateng.boot.realtime.offline.key-prefix` | `String` | `ateng:realtime:offline:` | 离线消息 Redis ZSet 键前缀 | 第 6.2 节 |
| `ateng.boot.realtime.offline.auto-push-on-connect` | `boolean` | `false` | WebSocket 实名非只读重连建连成功时是否异步拉取并顺序下发离线消息（异常自动回存） | 第 6.2 节 |
| `ateng.boot.realtime.offline.max-local-users` | `int` | `10000` | 单机内存离线提供者允许缓存的最大离线用户邮箱数上限 | 第 6.2 节 |
| `ateng.boot.realtime.offline.max-message-size` | `DataSize` | `64KB` | 单条离线消息 JSON 序列化最大体积上限 | 第 6.2 节 |
| `ateng.boot.realtime.offline.tenant-isolated` | `boolean` | `false` | 是否开启多租户离线邮箱键隔离 | 第 6.2 节 |
| `ateng.boot.realtime.shutdown.enabled` | `boolean` | `true` | 是否启用实时底座优雅停机排空机制 | 第 7.4 节 |
| `ateng.boot.realtime.shutdown.drain-timeout` | `Duration` | `3s` | 停机缓冲排空等待超时阈值 | 第 7.4 节 |
| `ateng.boot.realtime.shutdown.quiet-period` | `Duration` | `500ms` | 握手熔断静默期 | 第 7.4 节 |
| `ateng.boot.realtime.shutdown.close-on-refusing-traffic` | `boolean` | `true` | 收到 `ReadinessState.REFUSING_TRAFFIC` 时是否立即幂等排空与 `1012` 断连 | 第 7.4 节 |
| `ateng.boot.realtime.metrics.enabled` | `boolean` | `true` | 是否启用 10 项低基数 Micrometer 指标采集 | 第 7.9 节 |
| `ateng.boot.realtime.health.enabled` | `boolean` | `true` | 是否启用独立模式内置实时健康探针自动装配（引入 `ateng-boot-observability` 时自动让位于增强探针） | 第 7.9 节 |
| `ateng.boot.realtime.health.cache-ttl` | `Duration` | `0s` | 独立模式健康探针探测结果防刷缓存时长（`0s` 表示实时探测） | 第 7.9 节 |
