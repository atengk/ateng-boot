package io.github.atengk.boot.sample.realtime.controller;

import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.realtime.enums.CoalesceMode;
import io.github.atengk.boot.realtime.model.PreparedRealtimeMessage;
import io.github.atengk.boot.realtime.model.RealtimeMessage;
import io.github.atengk.boot.realtime.model.SessionKey;
import io.github.atengk.boot.realtime.template.RealtimeTemplate;
import io.github.atengk.boot.sample.realtime.dto.PushBroadcastRequest;
import io.github.atengk.boot.sample.realtime.dto.PushGroupCoalescedRequest;
import io.github.atengk.boot.sample.realtime.dto.PushGroupMessageRequest;
import io.github.atengk.boot.sample.realtime.dto.PushUserMessageRequest;
import io.github.atengk.boot.sample.realtime.dto.PushUsersMessageRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;

/**
 * 实时通信消息推送与多通道单播/广播控制器
 *
 * @author Ateng
 * @since 2026-11-09
 */
@Slf4j
@RestController
@RequestMapping("/sample/realtime/push")
@RequiredArgsConstructor
public class RealtimePushController {

    private final RealtimeTemplate realtimeTemplate;

    /**
     * 向指定用户单播消息（目标多端在线时自适应扇出，离线时若配置开启则转入离线箱）
     */
    @PostMapping("/user")
    public Result<Integer> sendToUser(@Valid @RequestBody PushUserMessageRequest request) {
        log.info("[Sample] 触发用户单播推送: userId={}, event={}", request.getUserId(), request.getEvent());
        RealtimeMessage<String> message = RealtimeMessage.of(request.getEvent(), request.getContent());
        if (StringUtils.hasText(request.getDeviceType()) && StringUtils.hasText(request.getClientId())) {
            SessionKey key = SessionKey.of(request.getUserId(), request.getDeviceType(), request.getClientId());
            boolean success = realtimeTemplate.sendToSession(key, message);
            return Result.success(success ? 1 : 0);
        }
        int count = realtimeTemplate.sendToUser(request.getUserId(), message);
        return Result.success(count);
    }

    /**
     * 事务提交后向指定用户推送消息（若当前存在活跃 Spring 事务则于提交成功后执行并清理上下文，否则立即同步下发）
     */
    @PostMapping("/user-after-commit")
    public Result<Void> sendToUserAfterCommit(@Valid @RequestBody PushUserMessageRequest request) {
        log.info("[Sample] 触发事务提交后用户推送: userId={}, event={}", request.getUserId(), request.getEvent());
        RealtimeMessage<String> message = RealtimeMessage.of(request.getEvent(), request.getContent());
        if (StringUtils.hasText(request.getDeviceType()) && StringUtils.hasText(request.getClientId())) {
            SessionKey key = SessionKey.of(request.getUserId(), request.getDeviceType(), request.getClientId());
            realtimeTemplate.sendToSessionAfterCommit(key, message);
        } else {
            realtimeTemplate.sendToUserAfterCommit(request.getUserId(), message);
        }
        return Result.success();
    }

    /**
     * 向指定用户的其余在线会话推送消息，排除请求中声明的发送端会话标识
     */
    @PostMapping("/user-except")
    public Result<Integer> sendToUserExcept(@Valid @RequestBody PushUserMessageRequest request) {
        log.info("[Sample] 触发用户排除会话推送: userId={}, event={}, excludeClientIds={}",
                request.getUserId(), request.getEvent(), request.getExcludeClientIds());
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

    /**
     * 定向专线单播：仅当指定端点为 WebSocket 通道时投递
     */
    @PostMapping("/websocket")
    public Result<Boolean> sendViaWebSocket(@RequestParam String userId,
                                            @RequestParam(defaultValue = "default") String clientId,
                                            @RequestParam String message) {
        log.info("[Sample] 触发 WebSocket 专线单播: userId={}, clientId={}", userId, clientId);
        boolean success = sendViaDedicatedChannel(userId, clientId, "notice:ws", true, message);
        return Result.success(success);
    }

    /**
     * 定向专线单播：仅当指定端点为 Server-Sent Events (SSE) 通道时投递
     */
    @PostMapping("/sse")
    public Result<Boolean> sendViaSse(@RequestParam String userId,
                                      @RequestParam(defaultValue = "default") String clientId,
                                      @RequestParam String message) {
        log.info("[Sample] 触发 SSE 专线单播: userId={}, clientId={}", userId, clientId);
        boolean success = sendViaDedicatedChannel(userId, clientId, "notice:sse", false, message);
        return Result.success(success);
    }

    /**
     * 向指定租户下的全域在线会话组播下发消息
     */
    @PostMapping("/tenant")
    public Result<Integer> sendToTenant(@RequestParam Long tenantId, @RequestParam String message) {
        log.info("[Sample] 触发租户组播推送: tenantId={}", tenantId);
        int count = realtimeTemplate.sendToTenant(tenantId, RealtimeMessage.of("notice:tenant", message));
        return Result.success(count);
    }

    /**
     * 全服跨节点广播公告（由去中心化 Redis Pub/Sub 总线自动跨节点扩散）
     */
    @PostMapping("/broadcast")
    public Result<Integer> broadcast(@Valid @RequestBody PushBroadcastRequest request) {
        log.info("[Sample] 触发跨节点广播: event={}, tenantId={}", request.getEvent(), request.getTenantId());
        RealtimeMessage<String> message = RealtimeMessage.of(request.getEvent(), request.getContent());
        int count;
        if (request.getTenantId() != null) {
            count = realtimeTemplate.sendToTenant(request.getTenantId(), message);
        } else {
            count = realtimeTemplate.sendToAll(message);
        }
        return Result.success(count);
    }

    /**
     * 使用 PreparedRealtimeMessage 单次预序列化向群组高效推流
     */
    @PostMapping("/group-prepared")
    public Result<Integer> sendPreparedToGroup(@Valid @RequestBody PushGroupMessageRequest request) {
        PreparedRealtimeMessage prepared = realtimeTemplate.prepareMessage(
                RealtimeMessage.of(request.getEvent(), request.getContent()));
        return Result.success(realtimeTemplate.sendToGroup(request.getGroupId(), prepared));
    }

    /**
     * 使用 sendRawTextToGroup 直接透传原始 JSON 字符串至群组（零序列化开销）
     */
    @PostMapping("/group-raw")
    public Result<Integer> sendRawTextToGroup(@Valid @RequestBody PushGroupMessageRequest request) {
        String rawJson = request.getContent().trim().startsWith("{")
                ? request.getContent()
                : JsonUtil.toJsonString(RealtimeMessage.of(request.getEvent(), request.getContent()));
        return Result.success(realtimeTemplate.sendRawTextToGroup(request.getGroupId(), rawJson));
    }

    /**
     * 发送标记为可丢弃（droppable=true）的高频快照消息，在慢消费者拥塞时可优先舍弃以保护关键消息
     */
    @PostMapping("/group-droppable")
    public Result<Integer> sendDroppableToGroup(@Valid @RequestBody PushGroupMessageRequest request) {
        RealtimeMessage<String> droppableMsg = RealtimeMessage.ofDroppable(request.getEvent(), request.getContent());
        return Result.success(realtimeTemplate.sendToGroup(request.getGroupId(), droppableMsg));
    }

    /**
     * 通过窗口合流器向群组推送高频行情覆盖（LATEST_ONLY）或微批合流消息（MICRO_BATCH）
     */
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

    /**
     * 批量多用户去重推送（单次预序列化高效扇出，支持可选租户作用域）
     */
    @PostMapping("/users")
    public Result<Integer> sendToUsers(@Valid @RequestBody PushUsersMessageRequest request) {
        log.info("[Sample] 触发批量多用户推送: userCount={}, event={}", request.getUserIds().size(), request.getEvent());
        RealtimeMessage<String> message = RealtimeMessage.of(request.getEvent(), request.getContent());
        int count = realtimeTemplate.sendToUsers(request.getUserIds(), request.getTenantId(), message);
        return Result.success(count);
    }

    /**
     * 向指定逻辑端点（如 default / screen / sse）下的全部在线会话广播消息
     */
    @PostMapping("/endpoint")
    public Result<Integer> sendToEndpoint(@RequestParam String endpointId,
                                          @RequestParam(defaultValue = "endpoint:notice") String event,
                                          @RequestParam String content) {
        log.info("[Sample] 触发逻辑端点广播: endpointId={}, event={}", endpointId, event);
        int count = realtimeTemplate.sendToEndpoint(endpointId, RealtimeMessage.of(event, content));
        return Result.success(count);
    }

    /**
     * 向指定用户的所有在线 WebSocket 会话下发二进制数据帧（不误关健康 SSE 会话，集群模式自动跨节点广播）
     */
    @PostMapping("/binary-user")
    public Result<Integer> sendBinaryToUser(@RequestParam String userId,
                                            @RequestParam String text) {
        log.info("[Sample] 触发用户二进制帧推送: userId={}", userId);
        int count = realtimeTemplate.sendBinaryToUser(userId, text.getBytes(StandardCharsets.UTF_8));
        return Result.success(count);
    }

    private boolean sendViaDedicatedChannel(String userId, String clientId, String event, boolean isWebSocket, String content) {
        SessionKey key = SessionKey.of(userId, clientId);
        RealtimeMessage<String> realtimeMessage = RealtimeMessage.of(event, content);
        return isWebSocket ? realtimeTemplate.sendViaWebSocket(key, realtimeMessage) : realtimeTemplate.sendViaSse(key, realtimeMessage);
    }
}
