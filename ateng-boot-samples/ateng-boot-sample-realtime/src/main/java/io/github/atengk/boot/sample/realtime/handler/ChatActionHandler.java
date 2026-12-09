package io.github.atengk.boot.sample.realtime.handler;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.realtime.annotation.RealtimeAction;
import io.github.atengk.boot.realtime.model.RealtimeMessage;
import io.github.atengk.boot.realtime.model.SessionKey;
import io.github.atengk.boot.realtime.session.RealtimeSession;
import io.github.atengk.boot.realtime.session.RealtimeSessionContextHolder;
import io.github.atengk.boot.realtime.template.RealtimeTemplate;
import io.github.atengk.boot.sample.realtime.dto.OrderConfirmActionRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.Map;

/**
 * 实时上行消息声明式处理组件
 * <p>
 * 演示使用 @RealtimeAction 声明式拦截客户端上行业务事件，
 * 并支持自适应注入 RealtimeSession、SessionKey 以及业务载荷参数。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-21
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ChatActionHandler {

    private final RealtimeTemplate realtimeTemplate;

    /**
     * 处理客户端点对点聊天互动
     *
     * @param session 当前上行会话
     * @param message 完整上行消息契约
     */
    @RealtimeAction("chat")
    public void handleChatMessage(RealtimeSession session, RealtimeMessage<Map<String, Object>> message) throws IOException {
        Map<String, Object> data = message.getData();
        log.info("[Sample] 收到客户端聊天消息: fromUser={}, data={}", session.getUserId(), data);

        // 回执当前用户已收到
        RealtimeMessage<String> receipt = RealtimeMessage.of("chat:ack", "Message received from " + session.getUserId());
        session.sendMessage(receipt);

        // 若携带目标用户，则通过 RealtimeTemplate 单播转发
        if (data != null && data.containsKey("targetUser")) {
            String targetUser = String.valueOf(data.get("targetUser"));
            realtimeTemplate.sendToUser(targetUser, RealtimeMessage.of("chat:received", data.get("content")));
        }
    }

    /**
     * 处理客户端加入房间/群组请求
     *
     * @param sessionKey 上行会话坐标
     * @param payload    载荷数据
     */
    @RealtimeAction("join-room")
    public void handleJoinRoom(SessionKey sessionKey, Map<String, Object> payload) {
        String roomId = payload != null ? String.valueOf(payload.get("roomId")) : "default-room";
        log.info("[Sample] 收到加入房间请求: sessionKey={}, roomId={}", sessionKey, roomId);

        realtimeTemplate.joinGroup(roomId, sessionKey);
        realtimeTemplate.sendToSession(sessionKey, RealtimeMessage.of("room:joined", "Joined room: " + roomId));
    }

    /**
     * 处理房间组播互动
     *
     * @param payload 载荷数据
     */
    @RealtimeAction("room-broadcast")
    public void handleRoomBroadcast(Map<String, Object> payload) {
        if (payload == null) {
            return;
        }
        String roomId = String.valueOf(payload.get("roomId"));
        Object content = payload.get("content");
        log.info("[Sample] 房间组播转发: roomId={}, content={}", roomId, content);

        realtimeTemplate.sendToGroup(roomId, RealtimeMessage.of("room:message", content));
    }

    /**
     * 演示双向 Request-Response 自动应答回发
     *
     * @param payload 订单查询参数
     * @return 强类型 Result 结果，框架自动回发为 order:query:reply
     */
    @RealtimeAction("order:query")
    public Result<Map<String, Object>> handleOrderQuery(Map<String, Object> payload) {
        String orderId = payload != null ? String.valueOf(payload.get("orderId")) : "ORD-001";
        log.info("[Sample] 收到订单查询请求: orderId={}", orderId);
        return Result.success(Map.of("orderId", orderId, "status", "PAID", "amount", 199.9));
    }

    /**
     * 演示业务异常拦截并语义化转译为 Result.failure 响应帧
     *
     * @param payload 订单取消参数
     */
    @RealtimeAction("order:cancel")
    public Result<Void> handleOrderCancel(Map<String, Object> payload) {
        String orderId = payload != null ? String.valueOf(payload.get("orderId")) : "ORD-001";
        log.info("[Sample] 收到订单取消请求: orderId={}", orderId);
        throw new BusinessException(40001, "订单 [" + orderId + "] 已锁定不可取消");
    }

    /**
     * 演示上行强类型 DTO 入参自动执行 JSR-303 校验（未通过时框架自动回发 400 错误应答帧）
     *
     * @param payload 订单确认强类型载荷
     * @return 强类型确认结果
     */
    @RealtimeAction("order:confirm")
    public Result<String> handleOrderConfirm(OrderConfirmActionRequest payload) {
        log.info("[Sample] 收到订单确认请求: orderId={}, quantity={}", payload.getOrderId(), payload.getQuantity());
        return Result.success("已确认订单 [" + payload.getOrderId() + "]，数量 " + payload.getQuantity());
    }

    /**
     * 验证 Zero-Servlet 上行调度上下文与权限视图读取（仅非只读端点的实名/短票据会话可执行）
     */
    @RealtimeAction("screen:inspect-context")
    public Result<Map<String, Object>> inspectSessionContext() {
        RealtimeSession current = RealtimeSessionContextHolder.getSession();
        if (current == null) {
            return Result.failure(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(), "SessionContextHolder missing");
        }
        return Result.success(Map.of(
                "userId", String.valueOf(current.getUserId()),
                "authType", String.valueOf(current.getAuthType()),
                "readOnly", current.isReadOnly(),
                "scopes", current.getScopes()
        ));
    }
}
