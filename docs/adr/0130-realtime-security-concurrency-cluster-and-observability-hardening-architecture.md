# 130. Realtime 实时通信安全协议、并发传输、分布式集群韧性与可观测性全面加固架构

## 状态
`Accepted`

---

## 1. 背景与痛点 (Context & Problem Statement)

在 [ADR-0036](./0036-realtime-cluster-and-distributed-coordination.md) 与 [ADR-0062](./0062-realtime-distributed-group-governance-and-production-hardening-architecture.md) 落地后，`ateng-boot-realtime` 已形成覆盖全双工 WebSocket、半双工 SSE、多端点隔离、一次性短票据、有界窗口合流与 Redisson 集群协同的完备功能版图。但在面向高并发生产压测与纵深安全对抗的全面健康体检中，仍暴露出跨配置、安全、传输并发、集群存储与可观测五大维度的深层隐患：

1. **配置防呆与跨域/拦截器接缝隐患**：
   - `RealtimeProperties` 缺乏启动期原生强校验，负数/零值超时、超 `int` 上限 `DataSize`、`heartbeat.interval >= idle-timeout`、控制字符路径或 WS/SSE 路径冲突均会在运行期延迟爆雷；
   - `OriginHandshakeInterceptor` 注册位于鉴权拦截器之后，恶意跨域请求仍能先触发一次性短票据核销（票据盗销 DoS）；`allowed-origins: ["*"]` 配合 Cookie 鉴权存在跨站 WebSocket 劫持（CSWSH）盲区；
   - 同时引入 `ateng-boot-satoken` 开启全域路由鉴权时，业务端易遗漏将 `/ws/**`、`/sse/**` 手动加入 Sa-Token 白名单导致非标准 Token 握手被前置拦截。
2. **认证、短票据与单端强退精度缺陷**：
   - 一次性 `rtkt_` 短票据缺乏对称主动撤销（`revokeTicket`）与源令牌撤销水位（封禁/强退后已签发未消费的短票据仍能建连），且未绑定目标通道与 `loginType`；Redis 异常易被伪装成 401；
   - `SaTokenRealtimeAuthProvider` 未显式拦截封禁态账号（`isDisable`）、单令牌未载入 Account-Session 权限、在特定路径下存在 Cookie 跨主体风险；
   - `RealtimeSaTokenListener` 事后监听无法取得已注销 Token 关联的 `LoginUser` / 令牌指纹，同账号多端登录时单端登出会误杀其余健康设备，子业务 `doDisable` 亦会误踢全局长连接，且容器销毁未反注册监听器。
3. **高并发会话、SSE 反代缓冲与调度器边界隐患**：
   - `RealtimeSessionManager` 缺少全局连接总上限与 `LRU` 驱逐，普通 `remove` 存在旧实例误删重连新会话的竞态，缺少按端点/原始租户/令牌指纹的 O(1) 索引；
   - `SessionRateLimiter` 依赖墙上时钟、超限污染窗口计数、无违规衰减窗口，且 `ping` 无限流存在心跳洪泛风险；
   - `AtengSseController` 匿名模式未 Fail-Closed、配额超限状态码不规范且未先拦截就触发 `Last-Event-ID` 重放，同时缺少 `X-Accel-Buffering: no` 抗反代缓冲头与每会话 SSE 并发写锁；
   - `RealtimeMessageDispatcher` 仅按字面 `Class` 反序列化不支持泛型 DTO、未校验嵌套 `@Valid`、不支持 `@RealtimeAction(async = true)` 卸载慢业务、未强制隔离客户端上行伪造的 `tenantId`、未对非 `$` 保留事件与系统异常 500 应答做好兜底；
   - `GhostConnectionDetector` 依赖双向 `lastActiveTime`（服务端频繁下推会掩盖客户端假死），且 `ThreadPoolTaskScheduler.scheduleAtFixedRate(task, period)` 首拍在 `t=0` 立即触发。
4. **集群编解码、前缀隔离、死节点清场与离线消息竞态**：
   - 集群广播默认使用 Redisson 通用编解码器而非 `StringCodec`，未幂等拼接 `ateng.boot.redis.key-prefix`，Pub/Sub 回调直接在 Netty EventLoop 同步发包易阻塞网络线程，单包无体积上限；
   - `RedissonClusterMetricsReporter` 的 `getClusterOnlineCount()` 夹带写删破坏 CQS、依赖节点本地时钟而非 Redis `TIME`、存在 `RKeys` 扫描风险且未级联清理崩溃死节点的分布式群组索引；
   - `RedissonRealtimeGroupManager` 远端收到 `DISMISS_GROUP` 若重复删 Redis 键会误杀并发重建的群组；
   - `RedissonRealtimeOfflineMessageProvider` 毫秒时间戳作为 ZSet score 在同毫秒多条写入时无法保序、`pullAndClear` 非原子两步执行存在并发重发、`Last-Event-ID` 遇到 18 位 Snowflake ID 已被淘汰时会误判为未来时间戳导致增量丢失。
5. **门面API对称性、优雅停机与云原生可观测盲区**：
   - `RealtimeTemplate` 缺少批量多用户去重推送（`sendToUsers`）、多端二进制推送（`sendBinaryToUser`/`sendBinaryToGroup`）、端点定向推踢（`sendToEndpoint`/`kickoutEndpoint`）、单令牌强退（`kickoutUserByToken`）及单会话/定向通道的跨集群路由；
   - `RealtimeGracefulShutdownHandler` 未订阅 Spring `ReadinessState.REFUSING_TRAFFIC`、0 连接停机仍空等静默期；
   - 缺乏独立低基数 Micrometer 指标体系与不强绑 `ateng-boot-observability` 的内置 Actuator 健康探针。

---

## 2. 决策内容与落地设计 (Decision & Design)

### 2.1 配置纯原生启动校验、跨域纵深防呆与 Sa-Token 白名单自动豁免
- **`RealtimeProperties` 实现 Spring 原生 `Validator`**：零 Hibernate Validator 依赖，在属性绑定期对激活组件的 `Duration`、`DataSize`（`0 < bytes <= Integer.MAX_VALUE`）、`heartbeat.interval < idle-timeout`、`default-ttl <= max-ttl`、端点 ID 保留字（禁止 `sse`）与控制字符、WS/SSE 路径唯一性执行 Fail-Fast；新增 23 项强类型配置项（含 `health.enabled` 与 `health.cache-ttl`），全部保持向后兼容默认值。
- **CORS 结构化通配符校验与 CSWSH 风险预警**：`RealtimeCorsSupport` 对 `allow-credentials=true` 阻断无边界通配符，并对 `allowed-origins=["*"]` 且 `allow-cookie-auth=true` 输出高危 CSWSH 告警日志；新增 `auth.allow-cookie-auth` 与 `auth.query-ticket-only` 生产加固开关。
- **Origin 校验前置**：`AtengWebSocketConfigurer` 强制将 `OriginHandshakeInterceptor` 排在索引 `0`（先于 `AtengHandshakeInterceptor`），彻底阻断非法跨域请求消耗一次性短票据。
- **Sa-Token 自动白名单协同**：新增 `RealtimeSaTokenWhitelistConfiguration`（受 `ateng.boot.realtime.auth.auto-register-satoken-whitelist=true` 控制），自动注册 `SaTokenWhitelistProvider` 放行全部已配置的 WS 端点（主端点及 `endpoints.*`）与 SSE 路径，交由 `ateng-boot-realtime` 自身复合鉴权链精准仲裁。

### 2.2 短票据撤销水位、Sa-Token 封禁拦截与单端指纹精准强退
- **短票据全生命周期闭环**：`RealtimeHandshakeTicketService` 与 `RealtimeHandshakeTicketStore` 补齐对称 `revokeTicket(token)`、源令牌撤销水位（`revokeTokenTickets` / `isTicketRevoked`，Redisson 侧通过原子 Lua 写高水位）、`channelType` 与 `loginType` 强绑定；Redis 故障时抛出明确 `503` 异常而非伪装 `401`。
- **Sa-Token 鉴权加固**：`SaTokenRealtimeAuthProvider` 显式检查 `isDisable`（拒绝返回 `403`）、按端点专属 `endpoints.<id>.login-type` 优先解析目标 `StpLogic`、Token-Session 缺失角色权限时自动回退 Account-Session，且严禁在请求未显式匹配当前体系时借 Cookie 触发跨主体超管提权。
- **单端令牌指纹强退与服务级封禁过滤**：引入不可逆 SHA-256 `RealtimeTokenFingerprintUtil`；`RealtimeSaTokenListener` 升级至 `doBeforeLogout` / `doBeforeKickout` / `doBeforeReplaced` 前置捕获上下文与令牌指纹，单令牌登出/顶号精准调用 `kickoutUserByToken` 不误伤同账号其余在线设备，并同步推进短票据撤销水位；`doDisable` 严格按 `auth.kickout-disable-services`（默认 `["login"]`）过滤子业务禁言；实现 `DisposableBean` 容器销毁自动摘除；`RealtimeClusterSecuritySyncListener` 修正纯数字前缀 `loginId` 解析完成跨节点协同。

### 2.3 高并发会话治理、单调限流、SSE 反代防缓冲与增强分发引擎
- **64 条带分段锁与全维 O(1) 索引**：`RealtimeSessionManager` 采用 64 条带 `ReentrantLock` 保护单用户配额原子准入与驱逐，新增 `session.max-total-connections`（默认 `50000`）全局护栏与 `EvictionPolicy.LRU` 策略；`removeSession` 执行实例身份 CAS 校验，杜绝旧连接异步回调误删重连新会话；补充 `endpointId`、`originTenantId`、`tokenFingerprint` O(1) 索引。
- **单调时钟不污染限流器**：`SessionRateLimiter` 全面切换至 `System.nanoTime()` 单调时钟，超限拒绝时不污染有效请求窗口，引入 `violation-decay-window`（默认 `10s`）防卡节奏洗白，新增独立宽松 `max-pings-per-second`（默认 `30`）防应用层心跳洪泛，并在 `AtengWebSocketHandler` 中前置至 JSON 解析前执行。
- **SSE 防反代缓冲、写锁与 Fail-Closed**：新增 `AtengSseEmitter` 统一注入 `X-Accel-Buffering: no` 与 `Cache-Control: no-cache, no-transform`；`RealtimeSession` 持有每会话 `ReentrantLock sseWriteLock` 隔离并串行化 SSE 写出；`SseStreamHelper` 清洗事件名/ID/注释中的 `\r\n` 注入字符；`AtengSseController` 强化 `sse.allowed-auth-types`、匿名 Fail-Closed 与配额超限先拦截返回 `429`（不触发重放）。
- **`RealtimeMessageDispatcher` 与异步上下文五维透传**：支持组合元注解与代理接口透穿、启动期 `$` 系统保留前缀与重复事件 Fail-Fast、预编译参数与排序拦截器缓存、Jackson `JavaType` 泛型与递归级联 `@Valid`、新增 `@RealtimeAction(async = true)` 委托 Core 受管线程池并经 `RealtimeSessionAsyncContextSnapshotProvider` 自动透传五维上下文（MDC/User/Tenant/IgnoreTenant + `RealtimeSessionContextHolder`）；强制锁定会话认证身份零信任覆盖客户端伪造 `tenantId`、清洗 `traceId` 控制字符、新增 `websocket.reply-on-system-error`（默认 `true`）在携带 `id` 的系统异常时回发脱敏 500 帧防前端 Promise 永久挂起。
- **死链探针与合流器首拍对齐**：`GhostConnectionDetector` 改按 `lastInboundActiveTime` 判定 WebSocket 空闲超时，避免服务端高频推送掩盖半开假死；`GhostConnectionDetector` 与 `RealtimeCoalescer` 均采用 `Instant.now().plus(period)` 延迟首拍避免 `t=0` 误触发；`RealtimeCoalescer` 修复 `MICRO_BATCH` `null` 载荷 NPE、`allDroppable` 传播并新增 `CoalesceOverflowPolicy.FLUSH_OLDEST` 策略。

### 2.4 集群 `StringCodec`、分条保序消费、纯只读 CQS 心跳与离线 Lua 原子拉删
- **统一编解码与多环境键空间隔离**：集群广播、心跳 Hash、三向群组 Set、离线 ZSet、短票据全部统一为 `StringCodec.INSTANCE` 并经 `RealtimeRedisKeyResolver` 幂等拼接 `ateng.boot.redis.key-prefix`（受 `cluster.apply-redis-key-prefix` 控制）；广播单包受 `cluster.max-packet-size`（默认 `1MB`）前置校验，引入 `StripedClusterPacketDispatcher`（64 条带单线程有序消费）解耦 Redisson Netty EventLoop，冷启动加宽限期消除自订阅首包竞态并移除停机 `topic.delete()` 误杀同集群节点。
- **纯只读 CQS 心跳与死节点群组级联清场**：`RedissonClusterMetricsReporter#getClusterOnlineCount()` 严格纯只读，仅在周期 `reportMetrics()` 通过 Redis 服务端 `TIME` Lua 脚本校准时钟与原子 CAS 摘除失联死节点，并触发 `RedissonRealtimeGroupManager#cleanupDeadNodeGroups` 基于第三向节点归属 Set（`node-group-sessions:{nodeId}`）和 `RBatch` Pipeline 批量清场，全程零 `SCAN`；`RedissonRealtimeGroupManager` 区分 `dismissGroup` 与远端消费专用的 `dismissGroupLocally` 保护并发重建群组。
- **双刻度单调评分与单键 Lua 原子拉删离线消息**：`RedissonRealtimeOfflineMessageProvider` 采用 `ts * 1024 + seq` 双刻度单调分值彻底解决同毫秒写入排序乱序（同时向后兼容历史毫秒级分值），新增单键 Lua `PULL_AND_CLEAR_LUA` 原子执行 `ZRANGE + DEL` 根治多端并发重连重复拉取，兼容 18 位 Snowflake `Last-Event-ID` 淘汰兜底全量重放，并新增 `offline.max-message-size`（`64KB`）、`offline.tenant-isolated` 与单机版 `offline.max-local-users`（`10000`）。

### 2.5 全对称门面、云原生停机与低基数可观测性双轨闭环
- **`RealtimeTemplate` 全对称扩充**：补齐 `sendToUsers`、`sendBinaryToUser` / `sendBinaryToGroup`（SSE 通道零误关）、`sendToEndpoint`、`kickoutEndpoint`、`kickoutUserByToken`、多租户离线操作重载及全谱系 `*AfterCommit` 变体，并将 `sendToSession` / `sendViaWebSocket` / `sendViaSse` / `kickoutSession` 全面接入集群广播与单会话异常隔离（单连接故障不中断批量扇出）。
- **云原生就绪态停机联动**：`RealtimeGracefulShutdownHandler` 监听 Spring `AvailabilityChangeEvent<ReadinessState>`（`REFUSING_TRAFFIC` 立即幂等排空），0 活跃会话毫秒级快路径跳过等待，有活跃会话时按序排空合流桶、下发 `1012` 并等待在途发送缓冲刷出后再物理断开。
- **10 项低基数 Micrometer 指标与双轨 Actuator 探针**：新增 `RealtimeMetricsRecorder` / `RealtimeMetrics` 暴露 `ateng.realtime.connections.active` 等 10 项指标（严格低基数枚举标签）；新增独立 `io.github.atengk.boot.realtime.health.RealtimeHealthIndicator`（支持 `health.cache-ttl`、排空态绕过缓存返回 `OUT_OF_SERVICE`、凭据脱敏与 `VirtualMachineError` 透传），并同步强化 `ateng-boot-observability` 侧 `RealtimeHealthIndicator` 与 `@AutoConfigureBefore` 优先级衔接。

---

## 3. 后果与权衡 (Consequences & Trade-offs)

### 正向收益
1. **纵深安全无死角**：从跨域前置防票据盗销、CSWSH 告警、短票据撤销水位、封禁拦截、单端指纹精准踢退，到零信任 `tenantId`、`SessionKey` 与 SSE 帧 CRLF 清洗，建立起端到端纵深防御闭环。
2. **高并发与虚拟线程全面合规**：全链路 `ReentrantLock`（64 条带会话锁、每会话 SSE 写锁、装饰器双锁、内存离线邮箱锁、探针缓存锁）、零 `synchronized` 阻塞 I/O、零野线程，完美适配 JDK 21+ 虚拟线程。
3. **分布式一致性与性能双赢**：`StringCodec` + 全局前缀隔离 + 64 条带保序分发 + Redis `TIME` Lua CAS 死节点群组清场 + Lua 原子拉删离线消息，经离线与真机物理 Redis 7 大集群场景双模实测全绿验证。
4. **生产可观测与 K8s 云原生就绪**：10 项低基数指标、O(1) 防刷健康探针与 `REFUSING_TRAFFIC` 零延迟摘流，直接对齐生产监控与滚动发布诉求。

### 权衡与妥协
1. **默认行为向后兼容优先**：`allow-cookie-auth=true`、`query-ticket-only=false`、`offline.tenant-isolated=false`、`health.cache-ttl=0s` 等新开关保持向后兼容默认值；安全敏感生产环境需显式收紧 `cors.allowed-origins` 并开启 `query-ticket-only` / 关闭 `allow-cookie-auth`。
2. **多账号 `endpoints.*.login-type` 与 Sa-Token 监听协作**：当开启多端点独立 `loginType` 时，`RealtimeSaTokenListener` 仅放行全局及已声明端点所涉及的 `loginType` 集合；完全自定义的非 Sa-Token 鉴权体系需通过业务事件显式调用 `RealtimeTemplate.kickoutUser*` 完成强退。
3. **离线单键 Lua 与多租户切换**：切换 `offline.tenant-isolated` 会改变离线邮箱 Redis 键结构（由 `{prefix}{userId}` 变为 `{prefix}t:{tenantId}:{userId}`），应在业务低峰期或新上线阶段一次性确定，避免存量未读键切分。
