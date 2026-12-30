package io.github.atengk.boot.sample.realtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.realtime.model.SessionKey;
import io.github.atengk.boot.realtime.session.RealtimeSession;
import io.github.atengk.boot.realtime.session.RealtimeSessionManager;
import io.github.atengk.boot.realtime.template.RealtimeTemplate;
import io.github.atengk.boot.sample.realtime.dto.PushBroadcastRequest;
import io.github.atengk.boot.sample.realtime.dto.PushGroupMessageRequest;
import io.github.atengk.boot.sample.realtime.dto.PushUserMessageRequest;
import io.github.atengk.boot.sample.realtime.dto.PushUsersMessageRequest;
import io.github.atengk.boot.sample.realtime.dto.SendOfflineMessageRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.util.List;

import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * 场景 7：6 大领域 Controller 端到端 HTTP 契约与 JSR-303 双防校验实测
 *
 * @author Ateng
 * @since 2026-11-09
 */
@SpringBootTest
@AutoConfigureMockMvc
@DisplayName("场景 7: 6 大领域 Controller 端到端 HTTP 契约与校验测试")
class RealtimeControllersScenarioTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private RealtimeSessionManager sessionManager;

    @Autowired
    private RealtimeTemplate realtimeTemplate;

    @Test
    @DisplayName("PushController: 单播/定向/广播与 JSR-303 防御测试")
    void testPushController() throws Exception {
        // 1. 正常单播请求
        PushUserMessageRequest validReq = PushUserMessageRequest.builder()
                .userId("user-ctrl-01")
                .event("notice:order")
                .content("Order #1001 paid")
                .deviceType("WEB")
                .clientId("tab-01")
                .build();

        mockMvc.perform(post("/sample/realtime/push/user")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(validReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        // 2. JSR-303 校验拦截 (userId 为空，全局异常转译为 HTTP 200 + Code 400)
        PushUserMessageRequest invalidReq = PushUserMessageRequest.builder()
                .userId("")
                .event("notice:order")
                .content("Order #1001 paid")
                .build();

        mockMvc.perform(post("/sample/realtime/push/user")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(invalidReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.success").value(false));

        // 3. WebSocket 专线单播
        mockMvc.perform(post("/sample/realtime/push/websocket")
                        .param("userId", "user-ctrl-01")
                        .param("clientId", "ws-tab-01")
                        .param("message", "Hello WS"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        // 4. SSE 专线单播
        mockMvc.perform(post("/sample/realtime/push/sse")
                        .param("userId", "user-ctrl-01")
                        .param("clientId", "sse-tab-01")
                        .param("message", "Hello SSE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        // 5. 租户组播
        mockMvc.perform(post("/sample/realtime/push/tenant")
                        .param("tenantId", "1001")
                        .param("message", "Tenant Announcement"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        // 6. 全服广播
        PushBroadcastRequest broadcastReq = PushBroadcastRequest.builder()
                .event("system:broadcast")
                .content("System Maintenance")
                .build();

        mockMvc.perform(post("/sample/realtime/push/broadcast")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(broadcastReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }

    @Test
    @DisplayName("GroupController: 组播/加群/退群/解散/成员列表测试")
    void testGroupController() throws Exception {
        String groupId = "group-ctrl-room-01";
        String userId = "user-ctrl-02";

        // 1. 加入群组
        mockMvc.perform(post("/sample/realtime/group/join")
                        .param("groupId", groupId)
                        .param("userId", userId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        // 2. 群组组播
        PushGroupMessageRequest groupMsgReq = PushGroupMessageRequest.builder()
                .groupId(groupId)
                .event("meeting:message")
                .content("Welcome to meeting")
                .build();

        mockMvc.perform(post("/sample/realtime/group/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(groupMsgReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        // 3. 查询群组成员与统计
        mockMvc.perform(get("/sample/realtime/group/members")
                        .param("groupId", groupId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.groupId").value(groupId));

        // 4. 退出群组
        mockMvc.perform(post("/sample/realtime/group/leave")
                        .param("groupId", groupId)
                        .param("userId", userId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        // 5. 解散群组
        mockMvc.perform(post("/sample/realtime/group/dismiss")
                        .param("groupId", groupId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }

    @Test
    @DisplayName("SessionController: 度量指标/用户在线状态/下线与租户驱逐测试")
    void testSessionController() throws Exception {
        // 1. 本地连接指标
        mockMvc.perform(get("/sample/realtime/session/metrics"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.onlineCount").value(greaterThanOrEqualTo(0)))
                .andExpect(jsonPath("$.data.onlineUserCount").value(greaterThanOrEqualTo(0)));

        // 2. 集群连接指标
        mockMvc.perform(get("/sample/realtime/session/cluster-metrics"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").value(greaterThanOrEqualTo(0)));

        // 3. 用户在线检测
        mockMvc.perform(get("/sample/realtime/session/user-online")
                        .param("userId", "user-ctrl-03"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        // 4. 驱逐用户（全租户与指定租户作用域）
        mockMvc.perform(post("/sample/realtime/session/kickout-user")
                        .param("userId", "user-ctrl-03"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        mockMvc.perform(post("/sample/realtime/session/kickout-user")
                        .param("userId", "user-ctrl-03")
                        .param("tenantId", "1002"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        // 5. 驱逐租户
        mockMvc.perform(post("/sample/realtime/session/kickout-tenant")
                        .param("tenantId", "1002"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }

    @Test
    @DisplayName("OfflineController: 持久化离线消息/计数/拉取清空/删除测试")
    void testOfflineController() throws Exception {
        String userId = "user-ctrl-offline-01";

        // 1. 发送持久化离线消息
        SendOfflineMessageRequest offlineReq = SendOfflineMessageRequest.builder()
                .userId(userId)
                .event("alert:unread")
                .content("Server high load")
                .build();

        mockMvc.perform(post("/sample/realtime/offline/send-persistent")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(offlineReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        // 2. 查询离线消息计数
        mockMvc.perform(get("/sample/realtime/offline/count")
                        .param("userId", userId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").value(greaterThanOrEqualTo(0)));

        // 3. 只读窥探离线消息列表 (保持 GET 幂等)
        mockMvc.perform(get("/sample/realtime/offline/messages")
                        .param("userId", userId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").isArray());

        // 4. 一次性拉取并排空 (POST 语义)
        mockMvc.perform(post("/sample/realtime/offline/pull")
                        .param("userId", userId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").isArray());

        // 5. 清空离线消息箱
        mockMvc.perform(delete("/sample/realtime/offline/messages")
                        .param("userId", userId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }

    @Test
    @DisplayName("SseStreamController: LLM 打字机异步流式推流响应测试")
    void testSseStreamController() throws Exception {
        org.springframework.test.web.servlet.MvcResult mvcResult = mockMvc.perform(get("/sample/realtime/sse/stream-llm")
                        .param("prompt", "Test streaming")
                        .accept(MediaType.TEXT_EVENT_STREAM_VALUE))
                .andExpect(request().asyncStarted())
                .andReturn();
        org.assertj.core.api.Assertions.assertThat(mvcResult.getRequest().isAsyncStarted()).isTrue();
    }

    @Test
    @DisplayName("AuthController: Sa-Token 登录签发/注销/踢退/封禁联动测试")
    void testAuthController() throws Exception {
        String userId = "user-ctrl-auth-01";

        // 1. 模拟登录获取凭据（支持可选 tenantId）
        mockMvc.perform(post("/sample/realtime/auth/login")
                        .param("userId", userId)
                        .param("tenantId", "1001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").isString());

        // 2. 主动注销
        mockMvc.perform(post("/sample/realtime/auth/logout")
                        .param("userId", userId)
                        .param("tenantId", "1001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        // 3. 强制踢退
        mockMvc.perform(post("/sample/realtime/auth/kickout")
                        .param("userId", userId)
                        .param("tenantId", "1001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        // 4. 账号封禁
        mockMvc.perform(post("/sample/realtime/auth/disable")
                        .param("userId", userId)
                        .param("tenantId", "1001")
                        .param("disableTime", "3600"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }

    @Test
    @DisplayName("PushController & GroupController: 事务提交后推送与排除会话广播端到端契约测试")
    void testAfterCommitAndExceptEndpoints() throws Exception {
        String user1 = "user-ctrl-ex-01";
        String user2 = "user-ctrl-ex-02";
        SessionKey k1TabA = SessionKey.of(user1, "WEB", "tab-a");
        SessionKey k1TabB = SessionKey.of(user1, "WEB", "tab-b");
        SessionKey k2TabA = SessionKey.of(user2, "WEB", "tab-a");

        WebSocketSession ws1A = Mockito.mock(WebSocketSession.class);
        WebSocketSession ws1B = Mockito.mock(WebSocketSession.class);
        WebSocketSession ws2A = Mockito.mock(WebSocketSession.class);
        Mockito.when(ws1A.isOpen()).thenReturn(true);
        Mockito.when(ws1B.isOpen()).thenReturn(true);
        Mockito.when(ws2A.isOpen()).thenReturn(true);

        sessionManager.registerSession(RealtimeSession.ofWebSocket(k1TabA, ws1A));
        sessionManager.registerSession(RealtimeSession.ofWebSocket(k1TabB, ws1B));
        sessionManager.registerSession(RealtimeSession.ofWebSocket(k2TabA, ws2A));
        String groupId = "room-ctrl-ex";
        realtimeTemplate.joinGroup(groupId, k1TabA);
        realtimeTemplate.joinGroup(groupId, k1TabB);
        realtimeTemplate.joinGroup(groupId, k2TabA);

        try {
            // 1. 事务提交后推送 (/push/user-after-commit): 无活跃事务时立即同步下发
            PushUserMessageRequest afterCommitReq = PushUserMessageRequest.builder()
                    .userId(user2)
                    .event("order:paid")
                    .content("Order #2026 committed")
                    .build();

            mockMvc.perform(post("/sample/realtime/push/user-after-commit")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(afterCommitReq)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(200));
            Mockito.verify(ws2A, Mockito.times(1)).sendMessage(Mockito.any(TextMessage.class));

            // 2. 指定用户排除会话推送 (/push/user-except): 排除 tab-a，仅 tab-b 收到
            PushUserMessageRequest userExceptReq = PushUserMessageRequest.builder()
                    .userId(user1)
                    .deviceType("WEB")
                    .event("tab:sync")
                    .content("Sync to other tabs")
                    .excludeClientIds(List.of("tab-a"))
                    .build();

            mockMvc.perform(post("/sample/realtime/push/user-except")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(userExceptReq)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(200))
                    .andExpect(jsonPath("$.data").value(1));
            Mockito.verify(ws1A, Mockito.never()).sendMessage(Mockito.any());
            Mockito.verify(ws1B, Mockito.times(1)).sendMessage(Mockito.any(TextMessage.class));

            // 3. 群组排除广播 (/group/send-except): 排除 k1TabA 与 k2TabA，仅 k1TabB 收到
            PushGroupMessageRequest groupExceptReq = PushGroupMessageRequest.builder()
                    .groupId(groupId)
                    .event("chat:msg")
                    .content("Hello excluding sender")
                    .excludeSessionKeys(List.of(k1TabA.format(), k2TabA.format()))
                    .build();

            mockMvc.perform(post("/sample/realtime/group/send-except")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(groupExceptReq)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(200))
                    .andExpect(jsonPath("$.data").value(1));
            Mockito.verify(ws1A, Mockito.never()).sendMessage(Mockito.any());
            Mockito.verify(ws1B, Mockito.times(2)).sendMessage(Mockito.any(TextMessage.class));
            Mockito.verify(ws2A, Mockito.times(1)).sendMessage(Mockito.any(TextMessage.class));
            // 4. 群组排除广播携带非法 SessionKey 格式时应快速失败返回 400
            PushGroupMessageRequest invalidGroupExceptReq = PushGroupMessageRequest.builder()
                    .groupId(groupId)
                    .event("chat:msg")
                    .content("Bad exclude key")
                    .excludeSessionKeys(List.of("invalid-format-without-colons"))
                    .build();

            mockMvc.perform(post("/sample/realtime/group/send-except")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(invalidGroupExceptReq)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(400))
                    .andExpect(jsonPath("$.success").value(false));
        } finally {
            sessionManager.removeAndClose(k1TabA, CloseStatus.NORMAL);
            sessionManager.removeAndClose(k1TabB, CloseStatus.NORMAL);
            sessionManager.removeAndClose(k2TabA, CloseStatus.NORMAL);
        }
    }

    @Test
    @DisplayName("新增对称体验端点与 Actuator 健康/指标端点端到端契约实测")
    void testNewSymmetricEndpointsAndActuator() throws Exception {
        // 1. 批量多用户推送 (/push/users)
        PushUsersMessageRequest usersReq = PushUsersMessageRequest.builder()
                .userIds(List.of("u-batch-1", "u-batch-2", "u-batch-1"))
                .event("notice:batch")
                .content("Batch hello")
                .build();
        mockMvc.perform(post("/sample/realtime/push/users")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(usersReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        // 2. 逻辑端点广播、二进制推送与端点查询/驱逐
        mockMvc.perform(post("/sample/realtime/push/endpoint")
                        .param("endpointId", "screen")
                        .param("event", "screen:refresh")
                        .param("content", "reload"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        mockMvc.perform(post("/sample/realtime/push/binary-user")
                        .param("userId", "u-batch-1")
                        .param("text", "BIN_PAYLOAD"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        mockMvc.perform(get("/sample/realtime/session/endpoint-count")
                        .param("endpointId", "screen"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").value(greaterThanOrEqualTo(0)));

        mockMvc.perform(post("/sample/realtime/session/kickout-endpoint")
                        .param("endpointId", "screen"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        // 3. 票据撤销端点 (/ticket/revoke)
        mockMvc.perform(post("/sample/realtime/ticket/revoke")
                        .param("ticket", "rtkt_nonexistent"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").value(false));

        // 4. 未注册的 Sa-Token 账号体系返回 400 而非 500 NPE
        mockMvc.perform(post("/sample/realtime/auth/login")
                        .param("userId", "u-bad-lt")
                        .param("loginType", "unregistered_type"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.success").value(false));

        // 5. Actuator 健康探针与实时低基数指标端点实测
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.components.realtime.status").value("UP"))
                .andExpect(jsonPath("$.components.realtime.details.draining").value(false));

        mockMvc.perform(get("/actuator/metrics/ateng.realtime.connections.active"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("ateng.realtime.connections.active"));
    }
}
