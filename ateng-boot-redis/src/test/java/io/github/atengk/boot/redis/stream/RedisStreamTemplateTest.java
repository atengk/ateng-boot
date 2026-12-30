package io.github.atengk.boot.redis.stream;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.constant.MessageHeaderConstants;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.redis.properties.RedisProperties;
import io.github.atengk.boot.redis.serializer.RedisSerializerFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.MDC;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.Limit;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisStreamCommands;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.PendingMessage;
import org.springframework.data.redis.connection.stream.PendingMessages;
import org.springframework.data.redis.connection.stream.PendingMessagesSummary;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.Record;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamInfo;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.serializer.StringRedisSerializer;

import java.time.Duration;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * RedisStreamTemplate 单元测试
 *
 * @author Ateng
 * @since 2026-10-27
 */
@DisplayName("RedisStreamTemplate 单元测试")
class RedisStreamTemplateTest {

    @SuppressWarnings("unchecked")
    private final RedisTemplate<String, Object> redisTemplate = mock(RedisTemplate.class);
    @SuppressWarnings("unchecked")
    private final StreamOperations<String, Object, Object> streamOps = mock(StreamOperations.class);
    private final ObjectMapper objectMapper = RedisSerializerFactory.createSafeObjectMapper();

    private RedisProperties properties;
    private RedisStreamTemplate template;

    @BeforeEach
    void setUp() {
        when(redisTemplate.opsForStream()).thenReturn(streamOps);
        when(redisTemplate.getStringSerializer()).thenReturn(new StringRedisSerializer());

        properties = new RedisProperties();
        properties.setKeyPrefix("sample:");
        template = new RedisStreamTemplate(redisTemplate, objectMapper, properties);
    }

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
        UserContextHolder.clear();
        MDC.clear();
    }

    @Test
    @DisplayName("测试发送消息自动注入四维上下文且不覆盖业务 Map 已有 traceId/timestamp")
    @SuppressWarnings("unchecked")
    void testSendWithContextAndPreserveBusinessKeys() {
        RecordId mockId = RecordId.of("1700000000002-0");
        when(streamOps.add(eq("sample:context-stream"), any(Map.class))).thenReturn(mockId);

        MDC.put("traceId", "trace-xyz-888");
        TenantContextHolder.setTenantId("tenant-007");
        TenantContextHolder.setIgnoreTenant(true);
        UserContextHolder.set("user-operator-99");

        Map<String, Object> bizMap = new HashMap<>();
        bizMap.put("action", "testContext");
        bizMap.put("timestamp", 123456789L);

        template.send("context-stream", bizMap);

        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(streamOps).add(eq("sample:context-stream"), captor.capture());

        Map<String, Object> captured = captor.getValue();
        assertThat(captured.get("traceId")).isEqualTo("trace-xyz-888");
        assertThat(captured.get(MessageHeaderConstants.TENANT_ID)).isEqualTo("tenant-007");
        assertThat(captured.get(RedisStreamTemplate.META_TENANT_ID)).isEqualTo("tenant-007");
        assertThat(captured.get(RedisStreamTemplate.META_IGNORE_TENANT)).isEqualTo("true");
        assertThat(captured.get(RedisStreamTemplate.META_USER_CTX)).isEqualTo("user-operator-99");
        assertThat(captured.get("timestamp")).isEqualTo(123456789L);
    }

    @Test
    @DisplayName("测试 send(..., maxLen, approximate) 执行原子 XADD MAXLEN ~ 与 sendAfterCommit")
    @SuppressWarnings("unchecked")
    void testSendWithMaxLenAndAfterCommit() {
        RecordId mockId = RecordId.of("1700000000010-0");
        doAnswer(inv -> {
            RedisCallback<RecordId> cb = inv.getArgument(0);
            RedisConnection conn = mock(RedisConnection.class);
            RedisStreamCommands commands = mock(RedisStreamCommands.class);
            when(conn.streamCommands()).thenReturn(commands);
            when(commands.xAdd(any(MapRecord.class), any(RedisStreamCommands.XAddOptions.class))).thenReturn(mockId);
            return cb.doInRedis(conn);
        }).when(redisTemplate).execute(any(RedisCallback.class));

        RecordId id = template.send("capped-stream", Map.of("k", "v"), 1000L, true);
        assertThat(id).isEqualTo(mockId);

        when(streamOps.add(eq("sample:after-commit-stream"), any(Map.class))).thenReturn(mockId);
        template.sendAfterCommit("after-commit-stream", Map.of("k", "v"));
        verify(streamOps).add(eq("sample:after-commit-stream"), any(Map.class));
    }

    @Test
    @DisplayName("测试嵌套原因链 BUSYGROUP 自愈吸收与 deleteConsumer / XINFO 运维方法")
    void testBusyGroupCauseChainAndGovernanceApis() {
        doAnswer(inv -> {
            RedisCallback<?> cb = inv.getArgument(0);
            RedisConnection conn = mock(RedisConnection.class);
            RedisStreamCommands commands = mock(RedisStreamCommands.class);
            when(conn.streamCommands()).thenReturn(commands);
            when(commands.xGroupCreate(any(), eq("order-group"), any(ReadOffset.class), anyBoolean()))
                    .thenThrow(new RuntimeException("outer wrapper",
                            new InvalidDataAccessApiUsageException("BUSYGROUP Consumer Group name already exists")));
            return cb.doInRedis(conn);
        }).when(redisTemplate).execute(any(RedisCallback.class));

        template.createGroup("order-stream", "order-group");

        when(streamOps.deleteConsumer("sample:order-stream", Consumer.from("order-group", "c1"))).thenReturn(true);
        assertThat(template.deleteConsumer("order-stream", "order-group", "c1")).isTrue();

        StreamInfo.XInfoStream infoMock = mock(StreamInfo.XInfoStream.class);
        StreamInfo.XInfoGroups groupsMock = mock(StreamInfo.XInfoGroups.class);
        StreamInfo.XInfoConsumers consumersMock = mock(StreamInfo.XInfoConsumers.class);
        when(streamOps.info("sample:order-stream")).thenReturn(infoMock);
        when(streamOps.groups("sample:order-stream")).thenReturn(groupsMock);
        when(streamOps.consumers("sample:order-stream", "order-group")).thenReturn(consumersMock);

        assertThat(template.info("order-stream")).isSameAs(infoMock);
        assertThat(template.groups("order-stream")).isSameAs(groupsMock);
        assertThat(template.consumers("order-stream", "order-group")).isSameAs(consumersMock);
    }

    @Test
    @DisplayName("测试 peekDeadLetters 强制使用 Limit 防 OOM 与游标重放跳过队头超限毒丸并保留原上下文")
    @SuppressWarnings("unchecked")
    void testPeekWithLimitAndCursorReplaySkippingPoison() {
        MapRecord<String, Object, Object> poison = createMapRecord("sample:re-stream:dlq", RecordId.of("1-0"),
                Map.of("replayCount", 3, "payload", Map.of("orderId", "POISON")));
        MapRecord<String, Object, Object> valid = createMapRecord("sample:re-stream:dlq", RecordId.of("2-0"),
                Map.of("replayCount", 0, "payload", Map.of("orderId", "GOOD-1",
                        RedisStreamTemplate.META_TENANT_ID, "orig-tenant",
                        RedisStreamTemplate.META_USER_CTX, "orig-user")));

        when(streamOps.range(eq("sample:re-stream:dlq"), any(Range.class), any(Limit.class)))
                .thenReturn(List.of(poison, valid));
        when(streamOps.add(eq("sample:re-stream"), any(Map.class))).thenReturn(RecordId.of("10-0"));
        when(streamOps.delete("sample:re-stream:dlq", RecordId.of("2-0"))).thenReturn(1L);

        // 1. peekDeadLetters 必须传 Limit
        List<MapRecord<String, Object, Object>> peeked = template.peekDeadLetters("re-stream", 2);
        assertThat(peeked).hasSize(2);
        ArgumentCaptor<Limit> limitCaptor = ArgumentCaptor.forClass(Limit.class);
        verify(streamOps).range(eq("sample:re-stream:dlq"), eq(Range.unbounded()), limitCaptor.capture());
        assertThat(limitCaptor.getValue().getCount()).isEqualTo(2);

        // 2. 操作员切换为其他租户执行批量重放，验证跳过队头毒丸且不覆盖原始租户上下文
        TenantContextHolder.setTenantId("admin-tenant");
        UserContextHolder.set("admin-op");
        int replayed = template.replayDeadLetters("re-stream", 1);
        assertThat(replayed).isEqualTo(1);

        ArgumentCaptor<Map<String, Object>> addCaptor = ArgumentCaptor.forClass(Map.class);
        verify(streamOps).add(eq("sample:re-stream"), addCaptor.capture());
        assertThat(addCaptor.getValue().get("orderId")).isEqualTo("GOOD-1");
        assertThat(addCaptor.getValue().get(RedisStreamTemplate.META_TENANT_ID)).isEqualTo("orig-tenant");
        assertThat(addCaptor.getValue().get(RedisStreamTemplate.META_USER_CTX)).isEqualTo("orig-user");
        assertThat(addCaptor.getValue().get(RedisStreamTemplate.META_REPLAY_COUNT)).isEqualTo(1);
    }

    @Test
    @DisplayName("测试 inspectAndClaimPendingMessages 按 maxDeliveryCount 分流正常孤儿与毒丸消息")
    void testInspectAndClaimSplitsPoisonFromRecoverable() {
        RecordId okId = RecordId.of("100-0");
        RecordId poisonId = RecordId.of("101-0");

        PendingMessage pmOk = mock(PendingMessage.class);
        when(pmOk.getId()).thenReturn(okId);
        when(pmOk.getIdAsString()).thenReturn("100-0");
        when(pmOk.getElapsedTimeSinceLastDelivery()).thenReturn(Duration.ofSeconds(120));
        when(pmOk.getTotalDeliveryCount()).thenReturn(2L);

        PendingMessage pmPoison = mock(PendingMessage.class);
        when(pmPoison.getId()).thenReturn(poisonId);
        when(pmPoison.getIdAsString()).thenReturn("101-0");
        when(pmPoison.getElapsedTimeSinceLastDelivery()).thenReturn(Duration.ofSeconds(120));
        when(pmPoison.getTotalDeliveryCount()).thenReturn(5L);

        PendingMessages mockPending = new PendingMessages("g1", Range.unbounded(), List.of(pmOk, pmPoison));
        when(streamOps.pending(eq("sample:claim-stream"), eq("g1"), any(Range.class), eq(10L))).thenReturn(mockPending);

        MapRecord<String, Object, Object> okRecord = createMapRecord("sample:claim-stream", okId, Map.of("k", "ok"));
        MapRecord<String, Object, Object> poisonRecord = createMapRecord("sample:claim-stream", poisonId, Map.of("k", "poison"));
        when(streamOps.claim(eq("sample:claim-stream"), eq("g1"), eq("c2"), eq(Duration.ofSeconds(60)), eq(new RecordId[]{okId})))
                .thenReturn(List.of(okRecord));
        when(streamOps.claim(eq("sample:claim-stream"), eq("g1"), eq("c2"), eq(Duration.ofSeconds(60)), eq(new RecordId[]{poisonId})))
                .thenReturn(List.of(poisonRecord));

        RedisStreamTemplate.PendingClaimResult result = template.inspectAndClaimPendingMessages(
                "claim-stream", "g1", "c2", Duration.ofSeconds(60), 10, 5);
        assertThat(result.recoverableRecords()).hasSize(1);
        assertThat(result.recoverableRecords().get(0).getId()).isEqualTo(okId);
        assertThat(result.poisonRecords()).hasSize(1);
        assertThat(result.poisonRecords().get(0).getId()).isEqualTo(poisonId);
    }

    @Test
    @DisplayName("测试常规操作（原生 Record、ack、trim、size、read、死信转移与单条重放熔断）")
    void testStandardStreamOperationsAndValidation() {
        RecordId mockId = RecordId.of("1700000000001-0");
        Record<String, ?> record = Record.of(Collections.singletonMap("msg", "hello")).withStreamKey("test-stream");
        when(streamOps.add(record)).thenReturn(mockId);
        assertThat(template.send(record)).isEqualTo(mockId);

        RecordId id1 = RecordId.of("100-0");
        when(streamOps.acknowledge("sample:event-stream", "event-group", id1)).thenReturn(1L);
        assertThat(template.ack("event-stream", "event-group", "100-0")).isEqualTo(1L);

        when(streamOps.trim("sample:log-stream", 1000L, true)).thenReturn(50L);
        when(streamOps.size("sample:log-stream")).thenReturn(1000L);
        assertThat(template.trim("log-stream", 1000L, true)).isEqualTo(50L);
        assertThat(template.size("log-stream")).isEqualTo(1000L);

        // read 自动补齐全局 keyPrefix
        Consumer consumer = Consumer.from("grp", "c1");
        StreamReadOptions options = StreamReadOptions.empty().count(5);
        StreamOffset<String> unprefixedOffset = StreamOffset.create("in-stream", ReadOffset.lastConsumed());
        when(streamOps.read(eq(consumer), eq(options), eq(StreamOffset.create("sample:in-stream", ReadOffset.lastConsumed()))))
                .thenReturn(List.of(createMapRecord("sample:in-stream", id1, Map.of("k", "v"))));
        assertThat(template.read(consumer, options, unprefixedOffset)).hasSize(1);

        // transferToDeadLetter 幂等解析 :dlq 防双后缀并自动触发死信流近似裁剪
        MapRecord<String, Object, Object> failedRec = createMapRecord("sample:task-stream", id1, Map.of("k", "v"));
        when(streamOps.add(eq("sample:task-stream:dlq"), any(Map.class))).thenReturn(RecordId.of("600-0"));
        when(streamOps.acknowledge("sample:task-stream", "task-group", id1)).thenReturn(1L);
        assertThat(template.transferToDeadLetter("task-stream", "task-group", "c1", failedRec, 3, new RuntimeException("err")))
                .isEqualTo(RecordId.of("600-0"));
        verify(streamOps).trim("sample:task-stream:dlq", 10_000L, true);

        // 单条超限熔断
        MapRecord<String, Object, Object> exhausted = createMapRecord("sample:re:dlq", RecordId.of("777-0"), Map.of("replayCount", 3));
        when(streamOps.range("sample:re:dlq", Range.closed("777-0", "777-0"))).thenReturn(List.of(exhausted));
        assertThatThrownBy(() -> template.replayDeadLetter("re", "777-0"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("死信消息重放次数已达上限");

        // 负参数防卫
        assertThatThrownBy(() -> template.trim("s", -1L)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> template.claim("s", "g", "c", Duration.ofSeconds(-1), id1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @SuppressWarnings("unchecked")
    private static MapRecord<String, Object, Object> createMapRecord(String stream, RecordId id, Map<?, ?> map) {
        return (MapRecord<String, Object, Object>) (MapRecord<?, ?, ?>) MapRecord.create(stream, map).withId(id);
    }
}
