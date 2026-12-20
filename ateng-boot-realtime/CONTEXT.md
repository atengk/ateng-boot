# Realtime Context

`ateng-boot-realtime` 负责提供全双工交互（WebSocket）与轻量长连接流（SSE）双规合一的现代化实时通信底座，支持多端多 Tab 精准路由、单机极速自洽及 Redis Pub/Sub 跨节点集群自动升级。

## Language

**RealtimeTemplate**:
实时通信统一业务推送门面具体类，提供自适应多通道智能路由、按用户/按租户/全员广播、协议定向单播、组播、基于 `PreparedRealtimeMessage` / `sendRawText*` 的预序列化推流、基于 `RealtimeCoalescer` 的时间窗合流组播（`sendToGroupCoalesced`）、强制踢人（含 `tenantId` / `originTenantId` 双租户匹配）及在线度量能力。
_Avoid_: WebSocketTemplate, SseTemplate, PushUtil, RealtimeService

**RealtimeSession**:
跨传输协议的受管统一会话抽象，封装底层物理连接（WebSocketSession 或 SseEmitter）、通道类型、所属端点（`endpointId`）、工作租户与原始归属租户（`originTenantId`）、认证方式（`authType`）、只读标记（`readOnly`）、权限范围快照（`scopes` / `roles` / `permissions` 及其零 Servlet 依赖查询方法）、最后活跃时间及会话唯一坐标。
_Avoid_: UserSession, ClientConnection, SocketSession, ConnectionHolder

**RealtimeSessionManager**:
实时通信统一受管会话管理器，基于无锁并发哈希表统一纳管 WebSocket 与 SSE 双通道会话，提供基于 SessionKey、userId、channelType 与 tenantId 的多维极速索引与连接配额治理。
_Avoid_: SessionRegistry, ConnectionPool, SessionStore, WsSessionManager

**AtengSseController**:
实时通信原生 Server-Sent Events 长连接端点控制器，对外暴露 `/sse/realtime` HTTP GET 端点，托管 SseEmitter 生命周期并纳管至 RealtimeSessionManager；通过 `ServletServerHttpRequest` 适配 `RealtimeHandshakeContext` 共享有序复合鉴权链，非匿名且存在鉴权提供者时强制执行凭据鉴权并拒绝未授权的冲突查询参数覆写（403），仅在匿名兜底或无鉴权提供者内部透传场景兼容备用身份来源。
_Avoid_: SseEndpoint, RealtimeSseHandler, SseResource, SsePushController

**SessionKey**:
用户端点会话唯一路由标识对象，由用户标识（userId）、设备类型（deviceType）与客户端会话标识（clientId）构成的确定性三维坐标。
_Avoid_: SessionId, ConnectionId, ChannelKey

**RealtimeMessage**:
跨通道统一数据下发强类型契约载荷，规范化封装消息唯一编号（id）、业务事件名（event，含 `$subscribe` / `$unsubscribe` 等内置系统动作常量）、泛型数据（data）、发送时间戳（timestamp）、四维 TraceId（traceId）与 `@JsonIgnore` 慢连接可丢弃降级标记（`droppable`）。
_Avoid_: SocketMessage, WsPayload, EventMessage, PushData

**ChannelType**:
实时通信底层物理通道协议类型枚举，明确定义为 WEBSOCKET（全双工）与 SSE（单向流）。
_Avoid_: ProtocolType, ConnType, SocketType

**RealtimeAuthPayload**:
实时通信握手身份认证解析载荷实体，规范化承载用户唯一标识（userId）、设备类型（deviceType）、工作租户标识（tenantId）、原始归属租户标识（`originTenantId`）、认证方式标识（`authType`）、只读标记（`readOnly`）、不可变范围/角色/权限集合（`scopes` / `roles` / `permissions`）、匿名标记与扩展属性。
_Avoid_: AuthResult, UserPrincipal, AuthToken, RealtimeUser

**RealtimeAuthHandshakeProvider**:
握手连接身份认证与凭据解析 SPI 扩展点（维持 `@FunctionalInterface`），支持通过 `getOrder()` 与 `supports(RealtimeHandshakeContext, token)` 组成有序复合鉴权链（返回 `null` 回落下一提供者，显式拒绝抛出 `RealtimeAuthRejectedException`），并将认证结果映射绑定至会话。
_Avoid_: HandshakeInterceptor, AuthProvider, TokenParser

**SaTokenRealtimeAuthProvider**:
基于 Sa-Token 框架的实时通信握手鉴权具体实现，按单实例可配 `loginType` 经由 `RealtimeStpLogicResolver` 动态解析 `StpLogic`，通过 `RealtimeUserIdResolver` 对称归一 `userId` 与原始归属租户 `originTenantId`，结合 `RealtimeTenantResolver` 解析受控切换后的工作租户 `tenantId`，并自适应提取 `deviceType` 及 `LoginUser` 会话实体与角色权限快照。
_Avoid_: SaTokenAuthService, SaTokenHandshakeHandler

**RealtimeSaTokenListener**:
基于 Sa-Token `SaTokenListener` 的安全下线联动侦听器，按当前实时域配置的 `loginType` 严格过滤 `doLogout` / `doKickout` / `doReplaced` / `doDisable` 事件，并借助 `RealtimeUserIdResolver` 对称归一身份触发本地及集群 `4002` 精准断连。
_Avoid_: SaTokenKickoutListener, RealtimeAuthEventListener, SessionEvictionListener

**RealtimeStpLogicResolver**:
实时通信多账号体系 `StpLogic` 动态解析 SPI 扩展点，负责按配置的 `loginType` 在自定义解析器、Spring 容器 `StpLogic` Bean、`SaManager` 与 `LoginHelper` 间动态定位目标鉴权逻辑。
_Avoid_: StpLogicProvider, LoginTypeResolver, AccountLogicFactory

**RealtimeTokenExtractor**:
面向 WebSocket 握手与 SSE 建连的统一三阶凭据提取组件，按 Query -> Header -> Cookie 优先级解析显式 `token-name`、目标 `StpLogic.getTokenName()` 及兼容回退凭据键。
_Avoid_: TokenParser, HandshakeTokenReader, CredentialExtractor

**RealtimeUserIdResolver**:
实时通信复合 `loginId` 身份归一化函数式 SPI 扩展点，在握手鉴权与安全下线事件两端共享同一套映射规则，将多租户复合标识或自定义账号标识对称归一为会话用户键与可选租户标识。
_Avoid_: LoginIdNormalizer, UserKeyMapper, PrincipalResolver

**RealtimeUserIdentity**:
实时通信身份归一化不可变值对象，规范化承载经由 `RealtimeUserIdResolver` 解析出的会话用户主键（`userId`）与可选多租户归属标识（`tenantId`）。
_Avoid_: NormalizedUser, ResolvedAccount, AuthIdentityTuple

**AtengHandshakeInterceptor**:
实时通信原生 WebSocket 握手拦截器，按当前端点策略执行 `RealtimeTokenExtractor` 三阶凭据提取、有序复合鉴权链裁决与 `allowedAuthTypes` 门禁，支持匿名放行，并在鉴权通过后依据 `SubprotocolProperties` 执行防 Token 泄露的 `Sec-WebSocket-Protocol` 协议回执。
_Avoid_: RealtimeHandshakeInterceptor, WebSocketAuthInterceptor, WsHandshakeFilter

**RealtimeSessionEventPublisher**:
实时会话 Spring 原生应用事件发布监听器，监听会话建立与销毁，解耦发布 RealtimeConnectedEvent 与 RealtimeDisconnectedEvent。
_Avoid_: SessionEventDispatcher, RealtimeEventBroadcaster

**RealtimeClusterBroadcaster**:
跨节点分布式集群广播门面组件，单机模式下内存自洽，探测到 RedissonClient 时自动无缝升级为 Redis Pub/Sub 广播并附带源节点防反射过滤。
_Avoid_: MessageBroadcaster, ClusterManager, RedisBroadcaster

**GhostConnectionDetector**:
幽灵连接与死链安全排空探针组件，对双工 WebSocket 周期发起 Ping 探测并在超过 `idleTimeout` 无上行应答时强制排空关闭，对单向 SSE 豁免 `idleTimeout` 误杀并周期下发 `:keepalive` 保活注释、在写失败时立即回收死链会话。
_Avoid_: HeartbeatScheduler, IdleChecker, PingPongTask

**RealtimeAction**:
声明式客户端上行消息业务处理动作注解，绑定特定业务事件标识（event），由分发引擎自动路由调用对应 Spring Bean 业务方法。
_Avoid_: MessageMapping, SocketAction, OnMessage, ActionHandler

**RealtimeMessageDispatcher**:
客户端上行消息统一分发路由调度引擎，优先匹配声明式动作注解方法，缺省回退至函数式监听器。
_Avoid_: MessageRouter, ActionDispatcher, EventRouter

**RealtimeMessageListener**:
客户端上行原始消息编程式消费监听 SPI 扩展点，面向底层透传或无特定注解绑定的消息消费。
_Avoid_: SocketListener, MessageReceiver, WebSocketHandler

**RealtimeConnectedEvent**:
客户端成功建立物理连接并通过握手认证后发布的 Spring 原生应用事件，携带会话详情与用户信息。
_Avoid_: ConnectionOpenEvent, OnlineEvent, SessionCreatedEvent

**RealtimeDisconnectedEvent**:
客户端物理连接断开、网络异常闪断或被服务端主动安全排空后发布的 Spring 原生应用事件。
_Avoid_: ConnectionCloseEvent, OfflineEvent, SessionDestroyedEvent

**RealtimeOfflineMessageProvider**:
用户离线未读消息暂存与补偿重放 SPI 扩展点，默认提供无操作丢弃实现，允许下游扩展 Redis 或数据库存储。
_Avoid_: OfflineStore, MessageQueueStore, OfflineBuffer

**SseStreamHelper**:
面向单次 HTTP 请求的轻量流式推流助手组件，提供大模型 Token 打字机输出、生命周期回调及客户端主动中止静默捕获。
_Avoid_: SseHelper, StreamUtil, SseFactory

**RealtimeGroupManager**:
客户端会话分组与频道订阅受管注册表组件，提供多端会话加入、退出与组播映射的确定性维护。
_Avoid_: RoomManager, ChannelManager, GroupService

**RedissonRealtimeGroupManager**:
基于 Redisson 与 Redis Set 双向索引构建的分布式群组协同受管管理器，在集群模式下纳管群组全域成员三维坐标与会话所属群组，提供集群全域房间人数与在线成员查询，并在会话断线或群组解散时执行原子级联清理。
_Avoid_: RedisGroupService, DistributedRoomManager, ClusterGroupRegistry

**RedissonRealtimeOfflineMessageProvider**:
基于 Redisson 与 Redis ZSet 构建的企业级分布式离线消息暂存提供者，以毫秒时间戳作为有序分值，受单用户最大保留配额与 TTL 严格治理，支持跨节点上线增量拉取与 W3C SSE Last-Event-ID 断点重放。
_Avoid_: RedisOfflineStore, DistributedMessageQueue, RedisOfflineBuffer

**SessionRateLimiter**:
长连接端点会话级内存无锁滑动窗口流量限制器，在会话内部执行纳秒级吞吐频控，支持超限 429 丢弃警告与持续恶意刷量 4005 状态码强制切断两阶惩罚治理。
_Avoid_: WsRateLimiter, TokenBucketFilter, MessageThrottle

**RealtimeActionInterceptor**:
客户端上行 `@RealtimeAction` 业务动作方法责任链拦截器 SPI 扩展点，支持在反射调用目标动作方法前后执行统一权限校验、租户准入裁决或耗时审计。
_Avoid_: ActionFilter, WsInterceptor, MessageAspect, ActionHook

**RealtimeCloseStatus**:
RFC 6455 标准扩展关闭状态码契约常量类，统一定义 4001（鉴权失败）、4002（被踢下线）、4003（连接配额超限）、4004（空闲超时排空）、4005（上行流量超限熔断）与 1012（服务优雅停机排空）语义。
_Avoid_: WsStatus, CloseCode, DisconnectReason

**RealtimeGracefulShutdownHandler**:
实时底座优雅停机受管处理器，接入 Spring SmartLifecycle 体系，执行拒绝新连接握手、广播 1012 状态码与存量发送缓冲队列安全排空。
_Avoid_: ShutdownManager, RealtimeCloser, WsShutdown

**RealtimeBinaryMessageListener**:
原生二进制帧上行消费扩展 SPI，支持直接接收 WebSocket 原始字节数组（如音视频分片流 ASR/TTS、Protobuf、文件块），绕过 JSON 反序列化开销并贯通四维追踪上下文。
_Avoid_: BinaryListener, WsBinaryHandler, StreamByteReceiver

**RateLimitDecision**:
会话级滑动窗口限流器判定结果枚举，明确区分正常放行（`ALLOWED`）、超出阈值丢弃警告（`WARNING`）与持续违规强制熔断关闭（`CLOSE`）三种状态。
_Avoid_: LimitResult, RateStatus, QuotaDecision

**RedissonClusterMetricsReporter**:
基于 Redisson Hash 与节点心跳租约（`count:timestampMillis`）的集群在线连接数上报与聚合统计器，在周期心跳及查询聚合期间自动惰性淘汰超时失联的崩溃节点。
_Avoid_: ClusterStatsService, NodeCounter, OnlineMetricsStore

**WebSocketEndpointProperties**:
附加 WebSocket 端点隔离策略配置属性（配置于 `ateng.boot.realtime.websocket.endpoints.<endpointId>`），独立定义 `path`、`allowedAuthTypes`、`allowAnonymous`、`tokenName`、`tokenQueryParamNames`、`readOnly`、`maxConnectionsPerUser` 覆盖及跨域/子协议策略。
_Avoid_: WsEndpointConfig, ExtraEndpointConfig, MultiPathConfig

**RealtimeHandshakeContext**:
传输中立的实时建连握手上下文值对象，统一封装 WebSocket `ServerHttpRequest`（SSE 由 `ServletServerHttpRequest` 适配）、目标 `endpointId`、端点路径、Query 参数、只读标记与端点安全策略。
_Avoid_: HandshakeRequestWrapper, WsAuthContext, ConnectContext

**RealtimeAuthRejectedException**:
握手复合鉴权链中的显式安全拒绝异常，用于区分“当前提供者凭据不适用需回落下一提供者”与“明确越权或违规凭据应立即阻断握手”。
_Avoid_: HandshakeDeniedException, AuthRejectError, TokenRefusedException

**RealtimeTenantResolver**:
握手期工作租户动态解析 SPI 扩展点，默认对齐 `ateng-boot-satoken` 平台超管切租户安全校验链，受控识别网关或请求头切换的目标工作租户并隔离普通用户越权伪造。
_Avoid_: TenantSwitchHandler, WsTenantExtractor, TenantHeaderParser

**SubprotocolProperties**:
WebSocket 握手 `Sec-WebSocket-Protocol` 响应协商安全配置属性，通过 `echoMode`（`WHITELIST` / `NONE` / `LEGACY`）与 `allowedProtocols` 防止将认证令牌原样回显至 `101` 响应头。
_Avoid_: ProtocolEchoConfig, WsSubprotocolSetting, SubprotocolWhitelistConfig

**RealtimeHandshakeTicket**:
一次性 WebSocket 握手短票据不可变载荷模型，绑定用户主键、工作租户、原始归属租户、`loginType`、`deviceType`、`authType`、`scopes`、角色权限快照、可选目标 `endpointId` 与扩展属性。
_Avoid_: WsTicketDTO, OneTimeTicketPayload, HandshakeTokenVO

**RealtimeHandshakeTicketService**:
带 `rtkt_` 前缀的短效一次性 WebSocket 握手短票据签发与原子消费服务门面，依托 `RealtimeHandshakeTicketStore` SPI（单机有界 `ReentrantLock`、集群 Redisson 原子 `GETDEL`/Lua）并可选协同 `ateng-boot-satoken` 快捷签发，不自动暴露公共 HTTP 端点。
_Avoid_: TicketManager, WsTicketIssuer, HandshakeTicketFacade

**RealtimeHandshakeTicketStore**:
一次性 WebSocket 握手短票据底层存储与单次原子消费 SPI 扩展点，支持有界本地内存兜底、Redisson 分布式存储及可选 Sa-Token 令牌原语适配。
_Avoid_: TicketRepository, WsTicketCache, HandshakeTicketDao

**RealtimeGroupAuthProvider**:
客户端主动群组订阅与退订动作鉴权 SPI 扩展点，对上行 `$subscribe` / `$unsubscribe` 执行 Fail-Closed 准入与退出校验（未配置自定义实现时默认拒绝加入），而服务端 `RealtimeTemplate.joinGroup` 维持可信编排直通。
_Avoid_: RoomAuthService, GroupPermissionChecker, SubscribeGuard

**PreparedRealtimeMessage**:
面向一对多高频广播的预序列化实时消息不可变包装，在单次扇出周期内缓存 WebSocket 文本帧与 SSE 数据载荷 JSON 字符串并携带 `droppable` 标记，消除 N 个会话下的重复序列化开销。
_Avoid_: CachedRealtimeMessage, PreEncodedPayload, SerializedFrame

**RealtimeCoalescer**:
发送节点本地基于 `(groupId, coalesceKey)` 的有界时间窗合流调度器，受 `maxPendingKeys` 与 `maxBatchSize` 约束，在窗口到期、达批上限或停机排空时触发单次本地下发与集群 `RTopic` 广播。
_Avoid_: MessageAggregator, DebounceBuffer, CoalesceScheduler

**CoalesceMode**:
时间窗合流策略枚举，明确区分仅保留最新快照的 `LATEST_ONLY` 与按序聚合成单条 `RealtimeMessage<List<Object>>` 的 `MICRO_BATCH`。
_Avoid_: MergeStrategy, ThrottleMode, BatchStrategy

**AtengWebSocketSessionDecorator**:
替代 Spring 原生装饰器的模块自研 `ReentrantLock` 有界写缓冲会话装饰器，保留 `sendTimeout` 与 `sendBufferLimit` 并发写保护，并按 `BufferOverflowPolicy` 治理慢客户端缓冲溢出。
_Avoid_: CustomWsDecorator, BoundedSessionWrapper, DropFrameSessionDecorator

**BufferOverflowPolicy**:
WebSocket 发送缓冲区溢出治理策略枚举，明确区分默认超限立即断开的 `CLOSE` 与优先淘汰旧 `droppable` 帧、保护关键控制帧不断连的 `DROP_OLDEST_DROPPABLE`。
_Avoid_: DropPolicy, BackpressureMode, QueueOverflowAction

**RealtimeSessionContextHolder**:
`@RealtimeAction` 与 `RealtimeMessageListener` 调度执行期间的线程局部上下文持有器（`Zero-Servlet` 访问 `RealtimeSession` 与 `scopes`/`roles`/`permissions`/`authType`/`readOnly` 视图），严格在调度器 `finally` 块中确定性清理。
_Avoid_: WsContextHolder, SessionThreadLocal, RealtimePrincipalHolder
