package io.github.atengk.boot.realtime.properties;

import io.github.atengk.boot.realtime.auth.RealtimeHandshakeContext;
import io.github.atengk.boot.realtime.enums.BufferOverflowPolicy;
import io.github.atengk.boot.realtime.enums.ClusterMode;
import io.github.atengk.boot.realtime.enums.CoalesceOverflowPolicy;
import io.github.atengk.boot.realtime.enums.EvictionPolicy;
import io.github.atengk.boot.realtime.enums.SubprotocolEchoMode;
import lombok.Data;
import org.springframework.beans.InvalidPropertyException;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.NestedConfigurationProperty;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.Errors;
import org.springframework.validation.Validator;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 实时双向通信与流式事件底座配置属性
 * <p>
 * 实现纯 Spring 原生 {@link Validator} 契约，在配置属性绑定阶段零三方校验依赖地对激活组件的超时、容量上界、
 * 路径唯一性、控制字符及时间区间倒置执行 Fail-Fast 强校验，防止非法配置导致运行期溢出或静默故障。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-21
 */
@Data
@ConfigurationProperties(prefix = "ateng.boot.realtime")
public class RealtimeProperties implements Validator {

    /**
     * 是否启用实时底座模块基础设施
     */
    private boolean enabled = true;

    /**
     * 集群协作模式，默认 AUTO（探测到 RedissonClient 时自动升级为 Redis Pub/Sub 广播，否则纯内存单机自洽运行）
     */
    private ClusterMode clusterMode = ClusterMode.AUTO;

    /**
     * 集群分布式协同配置
     */
    @NestedConfigurationProperty
    private ClusterProperties cluster = new ClusterProperties();

    /**
     * 握手鉴权与凭据解析配置
     */
    @NestedConfigurationProperty
    private AuthProperties auth = new AuthProperties();

    /**
     * WebSocket 传输引擎参数配置
     */
    @NestedConfigurationProperty
    private WebSocketProperties websocket = new WebSocketProperties();

    /**
     * SSE (Server-Sent Events) 传输引擎参数配置
     */
    @NestedConfigurationProperty
    private SseProperties sse = new SseProperties();

    /**
     * 连接生命周期探针与心跳保活配置
     */
    @NestedConfigurationProperty
    private HeartbeatProperties heartbeat = new HeartbeatProperties();

    /**
     * 会话配额与单端多 Tab 治理配置
     */
    @NestedConfigurationProperty
    private SessionProperties session = new SessionProperties();

    /**
     * 跨域安全配置
     */
    @NestedConfigurationProperty
    private CorsProperties cors = new CorsProperties();

    /**
     * 离线消息暂存与防 OOM 配额治理配置
     */
    @NestedConfigurationProperty
    private OfflineProperties offline = new OfflineProperties();

    /**
     * 云原生优雅停机排空治理配置
     */
    @NestedConfigurationProperty
    private ShutdownProperties shutdown = new ShutdownProperties();

    /**
     * 客户端群组订阅控制与只读订阅治理配置
     */
    @NestedConfigurationProperty
    private GroupProperties group = new GroupProperties();

    /**
     * 高频群组推流窗口合流与微批聚合配置
     */
    @NestedConfigurationProperty
    private CoalesceProperties coalesce = new CoalesceProperties();

    /**
     * 低基数 Micrometer 可观测性指标配置
     */
    @NestedConfigurationProperty
    private MetricsProperties metrics = new MetricsProperties();

    /**
     * 独立模式内置健康探针配置
     */
    @NestedConfigurationProperty
    private HealthProperties health = new HealthProperties();

    // ==================== Spring 原生 Fail-Fast 强校验 ====================

    @Override
    public boolean supports(Class<?> clazz) {
        return RealtimeProperties.class.isAssignableFrom(clazz);
    }

    @Override
    public void validate(Object target, Errors errors) {
        RealtimeProperties props = (RealtimeProperties) target;
        if (!props.enabled) {
            return;
        }

        // 1. 会话配额校验
        if (props.session != null) {
            if (props.session.getMaxConnectionsPerUser() < 0) {
                reject(errors, "session.maxConnectionsPerUser", "realtime.session.maxConnectionsPerUser.invalid",
                        "ateng.boot.realtime.session.max-connections-per-user 不能为负数");
            }
            if (props.session.getMaxTotalConnections() < 0) {
                reject(errors, "session.maxTotalConnections", "realtime.session.maxTotalConnections.invalid",
                        "ateng.boot.realtime.session.max-total-connections 不能为负数");
            }
            if (props.session.getEvictionPolicy() == null) {
                reject(errors, "session.evictionPolicy", "realtime.session.evictionPolicy.null",
                        "ateng.boot.realtime.session.eviction-policy 不能为空");
            }
        }

        // 2. 心跳与空闲超时校验
        if (props.heartbeat != null) {
            boolean intervalOk = validatePositiveDuration(props.heartbeat.getInterval(), "heartbeat.interval",
                    "ateng.boot.realtime.heartbeat.interval", errors);
            boolean idleOk = validatePositiveDuration(props.heartbeat.getIdleTimeout(), "heartbeat.idleTimeout",
                    "ateng.boot.realtime.heartbeat.idle-timeout", errors);
            if (intervalOk && idleOk
                    && props.heartbeat.getInterval().compareTo(props.heartbeat.getIdleTimeout()) >= 0) {
                reject(errors, "heartbeat.interval", "realtime.heartbeat.interval.geIdleTimeout",
                        "ateng.boot.realtime.heartbeat.interval 必须严格小于 idle-timeout");
            }
        }

        // 3. WebSocket 引擎、缓冲区上界、限流与端点校验
        Set<String> wsNormalizedPaths = new LinkedHashSet<>();
        if (props.websocket != null && props.websocket.isEnabled()) {
            validatePathField(props.websocket.getPath(), "websocket.path",
                    "ateng.boot.realtime.websocket.path", errors);
            validateIntBoundDataSize(props.websocket.getMaxTextMessageBufferSize(),
                    "websocket.maxTextMessageBufferSize",
                    "ateng.boot.realtime.websocket.max-text-message-buffer-size", errors);
            validateIntBoundDataSize(props.websocket.getMaxBinaryMessageBufferSize(),
                    "websocket.maxBinaryMessageBufferSize",
                    "ateng.boot.realtime.websocket.max-binary-message-buffer-size", errors);
            validatePositiveDuration(props.websocket.getAsyncSendTimeout(),
                    "websocket.asyncSendTimeout", "ateng.boot.realtime.websocket.async-send-timeout", errors);
            validateIntBoundDataSize(props.websocket.getSendBufferLimit(),
                    "websocket.sendBufferLimit", "ateng.boot.realtime.websocket.send-buffer-limit", errors);
            validatePositiveDuration(props.websocket.getSendTimeout(),
                    "websocket.sendTimeout", "ateng.boot.realtime.websocket.send-timeout", errors);

            if (props.websocket.getRateLimit() != null && props.websocket.getRateLimit().isEnabled()) {
                RateLimitProperties rl = props.websocket.getRateLimit();
                if (rl.getMaxRequestsPerSecond() < 1) {
                    reject(errors, "websocket.rateLimit.maxRequestsPerSecond",
                            "realtime.websocket.rateLimit.maxRequestsPerSecond.invalid",
                            "ateng.boot.realtime.websocket.rate-limit.max-requests-per-second 必须大于等于 1");
                }
                if (rl.getConsecutiveViolationsBeforeClose() < 0) {
                    reject(errors, "websocket.rateLimit.consecutiveViolationsBeforeClose",
                            "realtime.websocket.rateLimit.consecutiveViolationsBeforeClose.invalid",
                            "ateng.boot.realtime.websocket.rate-limit.consecutive-violations-before-close 不能为负数");
                }
                if (rl.getMaxPingsPerSecond() < 0) {
                    reject(errors, "websocket.rateLimit.maxPingsPerSecond",
                            "realtime.websocket.rateLimit.maxPingsPerSecond.invalid",
                            "ateng.boot.realtime.websocket.rate-limit.max-pings-per-second 不能为负数");
                }
                validateNonNegativeDuration(rl.getViolationDecayWindow(),
                        "websocket.rateLimit.violationDecayWindow",
                        "ateng.boot.realtime.websocket.rate-limit.violation-decay-window", errors);
            }

            if (props.websocket.getPath() != null && !props.websocket.getPath().isBlank()) {
                wsNormalizedPaths.add(normalizePathForCheck(props.websocket.getPath()));
            }
            if (props.websocket.getEndpoints() != null && !props.websocket.getEndpoints().isEmpty()) {
                for (Map.Entry<String, WebSocketEndpointProperties> entry : props.websocket.getEndpoints().entrySet()) {
                    String rawId = entry.getKey();
                    if (rawId == null || rawId.isBlank()) {
                        reject(errors, "websocket.endpoints", "realtime.websocket.endpoints.id.blank",
                                "ateng.boot.realtime.websocket.endpoints 端点 ID 不能为空白");
                        continue;
                    }
                    String trimmedId = rawId.trim();
                    if (RealtimeHandshakeContext.DEFAULT_SSE_ENDPOINT_ID.equalsIgnoreCase(trimmedId)) {
                        reject(errors, "websocket.endpoints", "realtime.websocket.endpoints.id.reserved",
                                "ateng.boot.realtime.websocket.endpoints 不能使用保留端点 ID: sse");
                    }
                    if (containsControlChars(trimmedId)) {
                        reject(errors, "websocket.endpoints", "realtime.websocket.endpoints.id.control",
                                "ateng.boot.realtime.websocket.endpoints 端点 ID 不能包含控制字符");
                    }
                    WebSocketEndpointProperties ep = entry.getValue();
                    if (ep == null) {
                        continue;
                    }
                    String fieldPrefix = "websocket.endpoints[" + rawId + "]";
                    String propPrefix = "ateng.boot.realtime.websocket.endpoints." + trimmedId;
                    if (ep.getPath() != null && !ep.getPath().isBlank()) {
                        if (containsControlChars(ep.getPath())) {
                            reject(errors, fieldPrefix + ".path", "realtime.websocket.endpoints.path.control",
                                    propPrefix + ".path 不能包含控制字符");
                        } else {
                            wsNormalizedPaths.add(normalizePathForCheck(ep.getPath()));
                        }
                    }
                    if (ep.getLoginType() != null && containsControlChars(ep.getLoginType())) {
                        reject(errors, fieldPrefix + ".loginType", "realtime.websocket.endpoints.loginType.control",
                                propPrefix + ".login-type 不能包含控制字符");
                    }
                    if (ep.getMaxConnectionsPerUser() != null && ep.getMaxConnectionsPerUser() < 0) {
                        reject(errors, fieldPrefix + ".maxConnectionsPerUser",
                                "realtime.websocket.endpoints.maxConnectionsPerUser.invalid",
                                propPrefix + ".max-connections-per-user 不能为负数");
                    }
                }
            }
        }

        // 4. SSE 引擎及与 WebSocket 路径冲突校验
        if (props.sse != null && props.sse.isEnabled()) {
            validatePathField(props.sse.getPath(), "sse.path", "ateng.boot.realtime.sse.path", errors);
            validateNonNegativeDuration(props.sse.getDefaultTimeout(), "sse.defaultTimeout",
                    "ateng.boot.realtime.sse.default-timeout", errors);
            if (props.sse.getPath() != null && !props.sse.getPath().isBlank()) {
                String normalizedSse = normalizePathForCheck(props.sse.getPath());
                if (wsNormalizedPaths.contains(normalizedSse)) {
                    reject(errors, "sse.path", "realtime.sse.path.conflict",
                            "ateng.boot.realtime.sse.path [" + normalizedSse + "] 与 WebSocket 端点路径冲突");
                }
            }
        }

        // 5. 握手短票据校验
        if (props.auth != null && props.auth.getTicket() != null && props.auth.getTicket().isEnabled()) {
            TicketProperties ticket = props.auth.getTicket();
            boolean defOk = validatePositiveDuration(ticket.getDefaultTtl(), "auth.ticket.defaultTtl",
                    "ateng.boot.realtime.auth.ticket.default-ttl", errors);
            boolean maxOk = validatePositiveDuration(ticket.getMaxTtl(), "auth.ticket.maxTtl",
                    "ateng.boot.realtime.auth.ticket.max-ttl", errors);
            if (defOk && maxOk && ticket.getDefaultTtl().compareTo(ticket.getMaxTtl()) > 0) {
                reject(errors, "auth.ticket.defaultTtl", "realtime.auth.ticket.defaultTtl.gtMax",
                        "ateng.boot.realtime.auth.ticket.default-ttl 不能大于 max-ttl");
            }
            if (ticket.getMaxLocalEntries() < 1) {
                reject(errors, "auth.ticket.maxLocalEntries", "realtime.auth.ticket.maxLocalEntries.invalid",
                        "ateng.boot.realtime.auth.ticket.max-local-entries 必须大于等于 1");
            }
            validateNonBlankKey(ticket.getTokenPrefix(), "auth.ticket.tokenPrefix",
                    "ateng.boot.realtime.auth.ticket.token-prefix", errors);
            validateNonBlankKey(ticket.getRedisKeyPrefix(), "auth.ticket.redisKeyPrefix",
                    "ateng.boot.realtime.auth.ticket.redis-key-prefix", errors);
        }

        // 6. 集群协同配置校验
        if (props.cluster != null) {
            validateNonBlankKey(props.cluster.getTopic(), "cluster.topic",
                    "ateng.boot.realtime.cluster.topic", errors);
            validateNonBlankKey(props.cluster.getNodesHashKey(), "cluster.nodesHashKey",
                    "ateng.boot.realtime.cluster.nodes-hash-key", errors);
            validateNonBlankKey(props.cluster.getGroupKeyPrefix(), "cluster.groupKeyPrefix",
                    "ateng.boot.realtime.cluster.group-key-prefix", errors);
            validateNonBlankKey(props.cluster.getSessionGroupsKeyPrefix(), "cluster.sessionGroupsKeyPrefix",
                    "ateng.boot.realtime.cluster.session-groups-key-prefix", errors);
            validatePositiveDuration(props.cluster.getMetricsInterval(), "cluster.metricsInterval",
                    "ateng.boot.realtime.cluster.metrics-interval", errors);
            validateIntBoundDataSize(props.cluster.getMaxPacketSize(), "cluster.maxPacketSize",
                    "ateng.boot.realtime.cluster.max-packet-size", errors);
        }

        // 7. 离线消息配置校验（仅启用时校验）
        if (props.offline != null && props.offline.isEnabled()) {
            if (props.offline.getMaxMessagesPerUser() < 1) {
                reject(errors, "offline.maxMessagesPerUser", "realtime.offline.maxMessagesPerUser.invalid",
                        "ateng.boot.realtime.offline.max-messages-per-user 必须大于等于 1");
            }
            validatePositiveDuration(props.offline.getTtl(), "offline.ttl",
                    "ateng.boot.realtime.offline.ttl", errors);
            validateNonBlankKey(props.offline.getKeyPrefix(), "offline.keyPrefix",
                    "ateng.boot.realtime.offline.key-prefix", errors);
            if (props.offline.getMaxLocalUsers() < 1) {
                reject(errors, "offline.maxLocalUsers", "realtime.offline.maxLocalUsers.invalid",
                        "ateng.boot.realtime.offline.max-local-users 必须大于等于 1");
            }
            validateIntBoundDataSize(props.offline.getMaxMessageSize(), "offline.maxMessageSize",
                    "ateng.boot.realtime.offline.max-message-size", errors);
        }

        // 8. 群组与合流配置校验
        if (props.group != null) {
            if (props.group.getMaxGroupsPerSession() < 0) {
                reject(errors, "group.maxGroupsPerSession", "realtime.group.maxGroupsPerSession.invalid",
                        "ateng.boot.realtime.group.max-groups-per-session 不能为负数");
            }
            if (props.group.getMaxBatchSubscribeSize() < 1) {
                reject(errors, "group.maxBatchSubscribeSize", "realtime.group.maxBatchSubscribeSize.invalid",
                        "ateng.boot.realtime.group.max-batch-subscribe-size 必须大于等于 1");
            }
            if (props.group.getMaxGroupIdLength() < 1) {
                reject(errors, "group.maxGroupIdLength", "realtime.group.maxGroupIdLength.invalid",
                        "ateng.boot.realtime.group.max-group-id-length 必须大于等于 1");
            }
        }
        if (props.coalesce != null) {
            validatePositiveDuration(props.coalesce.getWindow(), "coalesce.window",
                    "ateng.boot.realtime.coalesce.window", errors);
            if (props.coalesce.getMaxBatchSize() < 1) {
                reject(errors, "coalesce.maxBatchSize", "realtime.coalesce.maxBatchSize.invalid",
                        "ateng.boot.realtime.coalesce.max-batch-size 必须大于等于 1");
            }
            if (props.coalesce.getMaxPendingKeys() < 1) {
                reject(errors, "coalesce.maxPendingKeys", "realtime.coalesce.maxPendingKeys.invalid",
                        "ateng.boot.realtime.coalesce.max-pending-keys 必须大于等于 1");
            }
            if (props.coalesce.getOverflowPolicy() == null) {
                reject(errors, "coalesce.overflowPolicy", "realtime.coalesce.overflowPolicy.null",
                        "ateng.boot.realtime.coalesce.overflow-policy 不能为空");
            }
        }

        // 9. 停机与健康探针配置校验
        if (props.shutdown != null && props.shutdown.isEnabled()) {
            validateNonNegativeDuration(props.shutdown.getDrainTimeout(), "shutdown.drainTimeout",
                    "ateng.boot.realtime.shutdown.drain-timeout", errors);
            validateNonNegativeDuration(props.shutdown.getQuietPeriod(), "shutdown.quietPeriod",
                    "ateng.boot.realtime.shutdown.quiet-period", errors);
        }
        if (props.health != null) {
            validateNonNegativeDuration(props.health.getCacheTtl(), "health.cacheTtl",
                    "ateng.boot.realtime.health.cache-ttl", errors);
        }
    }

    private static boolean validatePositiveDuration(Duration duration, String field, String propName, Errors errors) {
        if (duration == null || duration.isZero() || duration.isNegative()) {
            reject(errors, field, "realtime.duration.positive", propName + " 必须大于 0");
            return false;
        }
        return true;
    }

    private static void validateNonNegativeDuration(Duration duration, String field, String propName, Errors errors) {
        if (duration == null || duration.isNegative()) {
            reject(errors, field, "realtime.duration.nonNegative", propName + " 不能为空或负数");
        }
    }

    private static void validateIntBoundDataSize(DataSize size, String field, String propName, Errors errors) {
        if (size == null) {
            reject(errors, field, "realtime.dataSize.null", propName + " 不能为空");
            return;
        }
        long bytes = size.toBytes();
        if (bytes <= 0L || bytes > Integer.MAX_VALUE) {
            reject(errors, field, "realtime.dataSize.range",
                    propName + " 必须大于 0 且不超过 " + Integer.MAX_VALUE + " 字节");
        }
    }

    private static void validatePathField(String path, String field, String propName, Errors errors) {
        if (path == null || path.isBlank()) {
            reject(errors, field, "realtime.path.blank", propName + " 不能为空白");
            return;
        }
        if (containsControlChars(path)) {
            reject(errors, field, "realtime.path.control", propName + " 不能包含空字符或换行控制字符");
        }
    }

    private static void validateNonBlankKey(String key, String field, String propName, Errors errors) {
        if (key == null || key.isBlank()) {
            reject(errors, field, "realtime.key.blank", propName + " 不能为空白");
            return;
        }
        if (containsControlChars(key)) {
            reject(errors, field, "realtime.key.control", propName + " 不能包含空字符或换行控制字符");
        }
    }

    private static String normalizePathForCheck(String rawPath) {
        String trimmed = rawPath.trim();
        if (!trimmed.startsWith("/")) {
            trimmed = "/" + trimmed;
        }
        while (trimmed.length() > 1 && trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static boolean containsControlChars(String value) {
        if (value == null || value.isEmpty()) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                return true;
            }
        }
        return false;
    }

    private static void reject(Errors errors, String field, String code, String message) {
        if (field == null || field.isBlank()) {
            errors.reject(code, message);
            return;
        }
        try {
            errors.rejectValue(field, code, message);
        } catch (InvalidPropertyException ex) {
            errors.reject(code, message);
        }
    }

    // ==================== 嵌套强类型属性分组 ====================

    /**
     * 握手鉴权与凭据解析属性
     */
    @Data
    public static class AuthProperties {

        /**
         * 是否允许匿名访客连接（默认 false，非法凭据直接拒绝握手；开启后为匿名访客生成临时坐标）
         */
        private boolean allowAnonymous = false;

        /**
         * 绑定的 Sa-Token 多账号体系类型（为空或 "login" 时回退默认 StpUtil）
         */
        private String loginType;

        /**
         * 统一鉴权令牌名称（配置后在 Query / Header / Cookie 三阶提取中作为最高优先级名称；Cookie 阶段替换默认 "satoken" 兜底）
         */
        private String tokenName;

        /**
         * Query URL 参数中凭据提取参数名列表（按序匹配）
         */
        private List<String> tokenQueryParamNames = new ArrayList<>(List.of("token", "satoken", "access_token"));

        /**
         * HTTP 请求头凭据名称
         */
        private String headerName = "Authorization";

        /**
         * 可选租户切换请求头覆盖名（为空时自动回退 SaToken TenantProperties#headerName，最终兜底 "X-Tenant-Id"）
         */
        private String tenantHeaderName;

        /**
         * 是否允许通过 Query URL 参数 ?tenantId=... 进行跨租户受控切换（默认 false，仅超管且通过校验器时生效）
         */
        private boolean allowQueryTenantSwitch = false;

        /**
         * HTTP 请求头凭据前缀（如 Bearer ）
         */
        private String tokenPrefix = "Bearer ";

        /**
         * Cookie 凭据名称
         */
        private String cookieName = "satoken";

        /**
         * 是否允许通过 Cookie 提取握手凭据（默认 true；关闭可消除跨站 WebSocket 劫持 CSWSH 风险）
         */
        private boolean allowCookieAuth = true;

        /**
         * 是否限制 URL Query 参数仅接受一次性短票据（默认 false；生产开启后拒绝通过 URL 传递长效 Token）
         */
        private boolean queryTicketOnly = false;

        /**
         * 当类路径存在 ateng-boot-satoken 时，是否自动注册 SaTokenWhitelistProvider 放行全部已配置 WS/SSE 路径（默认 true）
         */
        private boolean autoRegisterSatokenWhitelist = true;

        /**
         * 触发实时会话强退的 Sa-Token 封禁 service 集合（默认仅拦截 "login" 登录封禁，避免子业务禁言误踢长连接）
         */
        private Set<String> kickoutDisableServices = new LinkedHashSet<>(Set.of("login"));

        /**
         * 一次性 WebSocket 握手短票据治理配置
         */
        @NestedConfigurationProperty
        private TicketProperties ticket = new TicketProperties();
    }

    /**
     * 一次性 WebSocket 握手短票据配置属性
     */
    @Data
    public static class TicketProperties {

        /**
         * 是否启用内置一次性短票据签发与核销门面（默认 true）
         */
        private boolean enabled = true;

        /**
         * 默认短票据有效期（默认 30s）
         */
        private Duration defaultTtl = Duration.ofSeconds(30);

        /**
         * 允许签发的最大短票据有效期上限（默认 5m）
         */
        private Duration maxTtl = Duration.ofMinutes(5);

        /**
         * 非 Redis 单机兜底内存容器最大容量上限（默认 10000，防 OOM）
         */
        private int maxLocalEntries = 10_000;

        /**
         * 分布式 Redis 短票据键前缀（默认 ateng:realtime:ticket:）
         */
        private String redisKeyPrefix = "ateng:realtime:ticket:";

        /**
         * 短票据凭据前缀（默认 rtkt_，用于 O(1) 快速识别避免穿透查询）
         */
        private String tokenPrefix = "rtkt_";
    }

    /**
     * WebSocket 引擎参数配置
     */
    @Data
    public static class WebSocketProperties {

        /**
         * 是否开启 WebSocket 端点（默认: true）
         */
        private boolean enabled = true;

        /**
         * WebSocket 统一接入端点路径（默认: /ws/realtime）
         */
        private String path = "/ws/realtime";

        /**
         * 底层容器单次文本消息缓冲区上限（默认: 64KB）
         */
        private DataSize maxTextMessageBufferSize = DataSize.ofKilobytes(64);

        /**
         * 底层容器单次二进制消息缓冲区上限（默认: 64KB）
         */
        private DataSize maxBinaryMessageBufferSize = DataSize.ofKilobytes(64);

        /**
         * 底层容器异步发送超时阈值（默认: 10s）
         */
        private Duration asyncSendTimeout = Duration.ofSeconds(10);

        /**
         * 并发安全装饰器发送缓冲队列上限（默认: 512KB）
         */
        private DataSize sendBufferLimit = DataSize.ofKilobytes(512);

        /**
         * 并发安全装饰器单次写超时阈值（默认: 10s）
         */
        private Duration sendTimeout = Duration.ofSeconds(10);

        /**
         * 并发安全装饰器发送缓冲区溢出治理策略（默认 CLOSE：超出上限触发切断；可选 DROP_OLDEST_DROPPABLE 智能分级保活）
         */
        private BufferOverflowPolicy overflowPolicy = BufferOverflowPolicy.CLOSE;

        /**
         * {@code @RealtimeAction} 发生非业务未预期系统异常且请求携带非空 {@code id} 时，是否回发脱敏 500 应答防客户端挂死（默认: true）
         */
        private boolean replyOnSystemError = true;

        /**
         * 上行消息会话级流量限制与防 DoS 配置
         */
        @NestedConfigurationProperty
        private RateLimitProperties rateLimit = new RateLimitProperties();

        /**
         * WebSocket 子协议（Sec-WebSocket-Protocol）安全协商与防 Token 反射配置
         */
        @NestedConfigurationProperty
        private SubprotocolProperties subprotocol = new SubprotocolProperties();

        /**
         * 多 WebSocket 端点隔离策略配置（Key 为逻辑 endpointId，例如 screen / admin；默认主端点为 default，禁止使用保留名 sse）
         */
        private Map<String, WebSocketEndpointProperties> endpoints = new LinkedHashMap<>();
    }

    /**
     * WebSocket 子协议（Sec-WebSocket-Protocol）回写清洗策略配置
     */
    @Data
    public static class SubprotocolProperties {

        /**
         * 子协议响应头回写策略（默认 WHITELIST：仅鉴权通过后按白名单回写且绝不回显提取 Token）
         */
        private SubprotocolEchoMode echoMode = SubprotocolEchoMode.WHITELIST;

        /**
         * 白名单模式下允许回写的子协议名称列表（忽略大小写，默认包含 bearer 与 realtime.v1）
         */
        private List<String> allowedProtocols = new ArrayList<>(List.of("bearer", "realtime.v1"));
    }

    /**
     * 单个 WebSocket 端点的独立接入与安全策略配置
     */
    @Data
    public static class WebSocketEndpointProperties {

        /**
         * 端点映射路径（非 default 附加端点必填且不可与既有端点重复，例如 /ws/screen）
         */
        private String path;

        /**
         * 允许接入该端点的认证方式白名单（为空时表示不限；非空时如 [share_ticket] 将拦截其他认证方式返回 403）
         */
        private Set<String> allowedAuthTypes = new LinkedHashSet<>();

        /**
         * 是否允许匿名连接覆盖（为空时继承全局 ateng.boot.realtime.auth.allow-anonymous）
         */
        private Boolean allowAnonymous;

        /**
         * 端点专属 Sa-Token 多账号体系类型覆盖（为空时继承全局 ateng.boot.realtime.auth.login-type）
         */
        private String loginType;

        /**
         * 端点专属鉴权令牌名称覆盖（为空时继承全局配置）
         */
        private String tokenName;

        /**
         * 端点专属 Query 参数提取名称列表覆盖（为空时继承全局配置）
         */
        private List<String> tokenQueryParamNames;

        /**
         * 是否为只读连接端点（默认 false；开启后自动放行心跳，拦截业务写上行动作与二进制帧）
         */
        private boolean readOnly = false;

        /**
         * 端点维度单用户最大并发连接数覆盖（为空时继承全局配置；0 表示不限制，适合多屏共享主体场景）
         */
        private Integer maxConnectionsPerUser;

        /**
         * 端点专属跨域配置覆盖（为空时继承全局 ateng.boot.realtime.cors）
         */
        @NestedConfigurationProperty
        private CorsProperties cors;

        /**
         * 端点专属子协议协商策略覆盖（为空时继承全局 ateng.boot.realtime.websocket.subprotocol）
         */
        @NestedConfigurationProperty
        private SubprotocolProperties subprotocol;
    }

    /**
     * WebSocket 上行流量治理与限流配置
     */
    @Data
    public static class RateLimitProperties {

        /**
         * 是否开启会话级上行流量限制（默认: false）
         */
        private boolean enabled = false;

        /**
         * 单会话每秒最大允许上行请求数（默认: 50）
         */
        private int maxRequestsPerSecond = 50;

        /**
         * 连续超限触发强制断开长连接的违规次数阈值（默认: 3，设为 0 表示不强制断开仅丢弃警告）
         */
        private int consecutiveViolationsBeforeClose = 3;

        /**
         * 单会话每秒允许的最大应用层心跳 ping 帧次数（默认: 30，独立宽松防心跳洪泛 DoS，0 表示不限）
         */
        private int maxPingsPerSecond = 30;

        /**
         * 连续违规计数自动衰减归零所需的静默合规时长窗口（默认: 10s，防止卡节奏洗白违规）
         */
        private Duration violationDecayWindow = Duration.ofSeconds(10);
    }

    /**
     * SSE 引擎参数配置
     */
    @Data
    public static class SseProperties {

        /**
         * 是否开启 SSE 统一端点（默认: true）
         */
        private boolean enabled = true;

        /**
         * SSE 统一长连接端点路径（默认: /sse/realtime）
         */
        private String path = "/sse/realtime";

        /**
         * SSE 默认长连接超时时间（默认: 30 分钟，0 表示容器永不超时）
         */
        private Duration defaultTimeout = Duration.ofMinutes(30);

        /**
         * 允许接入 SSE 端点的认证方式白名单（为空时表示不限；非空时拦截其他认证方式返回 403）
         */
        private Set<String> allowedAuthTypes = new LinkedHashSet<>();
    }

    /**
     * 心跳保活与空闲排空探针配置
     */
    @Data
    public static class HeartbeatProperties {

        /**
         * 服务端保底心跳探测间隔（默认: 25s）
         */
        private Duration interval = Duration.ofSeconds(25);

        /**
         * 连接无任何上行活跃动静的空闲超时阈值（默认: 60s，超时由服务端主动排空并释放物理句柄）
         */
        private Duration idleTimeout = Duration.ofSeconds(60);
    }

    /**
     * 会话配额与生命周期治理配置
     */
    @Data
    public static class SessionProperties {

        /**
         * 单用户最大并发连接数配额（默认: 10，0 表示不作限制）
         */
        private int maxConnectionsPerUser = 10;

        /**
         * 单节点允许承载的全局最大并发连接总数硬上限（默认: 50000，0 表示不作限制，防 OOM）
         */
        private int maxTotalConnections = 50_000;

        /**
         * 连接数超过配额时的驱逐策略（默认: FIFO 按创建时间踢旧留新；可选 LRU / REJECT）
         */
        private EvictionPolicy evictionPolicy = EvictionPolicy.FIFO;
    }

    /**
     * 跨域设置
     */
    @Data
    public static class CorsProperties {

        /**
         * 允许跨域来源列表（默认: *；置空表示仅允许同源）
         */
        private List<String> allowedOrigins = new ArrayList<>(List.of("*"));

        /**
         * 是否允许跨域请求携带凭证（如 Cookie / Authorization，默认: false；严禁与无边界通配符 "*" 组合）
         */
        private boolean allowCredentials = false;
    }

    /**
     * 集群分布式协同配置
     */
    @Data
    public static class ClusterProperties {

        /**
         * 集群广播 Redis Topic 主题名称（默认: ateng:realtime:broadcast）
         */
        private String topic = "ateng:realtime:broadcast";

        /**
         * 集群在线节点度量上报 Redis Hash 键名（默认: ateng:realtime:cluster:nodes）
         */
        private String nodesHashKey = "ateng:realtime:cluster:nodes";

        /**
         * 集群分布式群组正向成员索引 Redis Set 键前缀（默认: ateng:realtime:cluster:group:）
         */
        private String groupKeyPrefix = "ateng:realtime:cluster:group:";

        /**
         * 集群分布式群组反向所属索引 Redis Set 键前缀（默认: ateng:realtime:cluster:session:）
         */
        private String sessionGroupsKeyPrefix = "ateng:realtime:cluster:session:";

        /**
         * 集群节点度量上报心跳周期（默认: 5s）
         */
        private Duration metricsInterval = Duration.ofSeconds(5);

        /**
         * 是否自动幂等拼接全局 ateng.boot.redis.key-prefix 前缀隔离同 Redis 多环境（默认: true）
         */
        private boolean applyRedisKeyPrefix = true;

        /**
         * 单次集群 Pub/Sub 广播报文最大允许体积上限（默认: 1MB，兼顾跨节点二进制 Base64 广播与大包防爆）
         */
        private DataSize maxPacketSize = DataSize.ofMegabytes(1);
    }

    /**
     * 离线消息暂存与防 OOM 配额治理配置
     */
    @Data
    public static class OfflineProperties {

        /**
         * 是否启用离线消息暂存（默认: false）
         */
        private boolean enabled = false;

        /**
         * 单用户离线消息最大保留条数（默认: 100，超出按 FIFO 淘汰防 OOM）
         */
        private int maxMessagesPerUser = 100;

        /**
         * 离线消息保留时间（默认: 7d）
         */
        private Duration ttl = Duration.ofDays(7);

        /**
         * 离线消息 Redis ZSet 键前缀（默认: ateng:realtime:offline:）
         */
        private String keyPrefix = "ateng:realtime:offline:";

        /**
         * WebSocket 重连建连时是否自动拉取并顺序下发离线消息（默认: false，自动跳过只读与匿名会话）
         */
        private boolean autoPushOnConnect = false;

        /**
         * 单机内存离线消息提供者允许缓存的最大离线用户邮箱数量（默认: 10000，超限按最旧淘汰防 OOM）
         */
        private int maxLocalUsers = 10_000;

        /**
         * 单条离线消息 JSON 序列化最大允许体积上限（默认: 64KB，防大对象打爆 Redis 内存）
         */
        private DataSize maxMessageSize = DataSize.ofKilobytes(64);

        /**
         * 是否开启多租户离线邮箱键隔离（默认: false；开启后按 tenantId:userId 隔离存储与拉取）
         */
        private boolean tenantIsolated = false;
    }

    /**
     * 云原生优雅停机排空配置
     */
    @Data
    public static class ShutdownProperties {

        /**
         * 是否启用实时通信底座优雅停机排空机制（默认: true）
         */
        private boolean enabled = true;

        /**
         * 停机缓冲排空等待超时阈值（默认: 3s，供并发写装饰器完成在途数据帧的物理投递）
         */
        private Duration drainTimeout = Duration.ofSeconds(3);

        /**
         * 握手熔断静默期（默认: 500ms）
         */
        private Duration quietPeriod = Duration.ofMillis(500);

        /**
         * 收到 Spring ReadinessState.REFUSING_TRAFFIC 事件时是否立即幂等触发排空与 1012 断连（默认: true）
         */
        private boolean closeOnRefusingTraffic = true;
    }

    /**
     * 客户端群组主动订阅安全策略配置
     */
    @Data
    public static class GroupProperties {

        /**
         * 是否允许客户端主动发送 $subscribe / $unsubscribe 指令管理群组订阅（默认 false；开启后必须匹配 RealtimeGroupAuthProvider）
         */
        private boolean clientSubscribeEnabled = false;

        /**
         * 只读端点会话（readOnly=true）是否允许发送受控的 $subscribe / $unsubscribe 订阅指令（默认 true）
         */
        private boolean allowSubscribeOnReadOnly = true;

        /**
         * 单会话通过客户端主动订阅允许加入的最大群组数量上限（默认: 100，0 表示不限）
         */
        private int maxGroupsPerSession = 100;

        /**
         * 单次 $subscribe / $unsubscribe 批量指令允许携带的最大群组数上限（默认: 50）
         */
        private int maxBatchSubscribeSize = 50;

        /**
         * 单个群组 ID 允许的最大字符长度上限（默认: 128，同时禁止控制字符）
         */
        private int maxGroupIdLength = 128;
    }

    /**
     * 高频群组推流窗口合流配置
     */
    @Data
    public static class CoalesceProperties {

        /**
         * 合流窗口定时冲刷周期（默认: 100ms）
         */
        private Duration window = Duration.ofMillis(100);

        /**
         * MICRO_BATCH 模式下单批最大聚合成员消息条数（默认: 100，达到即触发提前冲刷）
         */
        private int maxBatchSize = 100;

        /**
         * 待冲刷合流桶最大允许键数量（默认: 10000，超限按 overflowPolicy 策略治理防内存溢泄）
         */
        private int maxPendingKeys = 10_000;

        /**
         * 待冲刷合流桶达到 maxPendingKeys 上限时的溢出处理策略（默认: DROP_OLDEST；可选 FLUSH_OLDEST）
         */
        private CoalesceOverflowPolicy overflowPolicy = CoalesceOverflowPolicy.DROP_OLDEST;
    }

    /**
     * 低基数 Micrometer 可观测性指标配置
     */
    @Data
    public static class MetricsProperties {

        /**
         * 是否启用实时通信低基数 Micrometer 指标采集（默认: true，仅当容器中存在 MeterRegistry 时生效）
         */
        private boolean enabled = true;
    }

    /**
     * 独立模式内置健康探针配置
     */
    @Data
    public static class HealthProperties {

        /**
         * 是否启用独立模式内置实时健康探针自动装配（默认: true；存在 ateng-boot-observability 时自动让位给增强探针）
         */
        private boolean enabled = true;

        /**
         * 健康探针探测结果缓存防刷时长（默认: 0s 表示实时探测，生产高频探活建议设 3s~5s）
         */
        private Duration cacheTtl = Duration.ZERO;
    }
}
