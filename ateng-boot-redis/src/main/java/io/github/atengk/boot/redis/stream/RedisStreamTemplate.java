package io.github.atengk.boot.redis.stream;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.constant.MessageHeaderConstants;
import io.github.atengk.boot.core.context.MessageContextPropagator;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.TransactionUtil;
import io.github.atengk.boot.redis.metrics.RedisMetricsRecorder;
import io.github.atengk.boot.redis.properties.RedisProperties;
import io.github.atengk.boot.redis.serializer.RedisSerializerFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.Limit;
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
import org.springframework.data.redis.serializer.RedisSerializer;
import org.springframework.util.Assert;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 生产级 Redis 5.0+ Stream 流式消息操作门面
 * <p>
 * 提供流消息投递（支持 {@code XADD MAXLEN ~} 近似上限裁剪与 {@code sendAfterCommit} 事务提交后发信）、
 * 消费组与消费者生命周期治理（建组/删组/删消费者/{@code XINFO} 巡检）、确认应答 ({@code XACK})、
 * 带 {@code maxDeliveryCount} 毒丸熔断识别的 PEL 孤儿认领、有界 {@code Limit} 死信检视与游标跳过超限死信的受控重放能力；
 * 统一接入 Core {@link MessageContextPropagator} 规范头与四维上下文兼容元字段。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-27
 */
public class RedisStreamTemplate {

    private static final Logger log = LoggerFactory.getLogger(RedisStreamTemplate.class);

    public static final String META_TENANT_ID = "__ateng_tenant_id";
    public static final String META_IGNORE_TENANT = "__ateng_ignore_tenant";
    public static final String META_USER_CTX = "__ateng_user_ctx";
    public static final String META_REPLAY_COUNT = "__ateng_replay_count";

    private static final int REPLAY_SCAN_PAGE_SIZE = 50;
    private static final int REPLAY_MAX_SCAN_ROUNDS = 200;

    private final RedisTemplate<String, Object> redisTemplate;
    private final ObjectMapper objectMapper;
    private final RedisProperties redisProperties;
    private final RedisMetricsRecorder metricsRecorder;

    public RedisStreamTemplate(RedisTemplate<String, Object> redisTemplate) {
        this(redisTemplate, null, null, RedisMetricsRecorder.NOOP);
    }

    public RedisStreamTemplate(RedisTemplate<String, Object> redisTemplate,
                               ObjectMapper objectMapper,
                               RedisProperties redisProperties) {
        this(redisTemplate, objectMapper, redisProperties, RedisMetricsRecorder.NOOP);
    }

    public RedisStreamTemplate(RedisTemplate<String, Object> redisTemplate,
                               ObjectMapper objectMapper,
                               RedisProperties redisProperties,
                               RedisMetricsRecorder metricsRecorder) {
        Assert.notNull(redisTemplate, "redisTemplate must not be null");
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper != null ? objectMapper : RedisSerializerFactory.sharedSafeObjectMapper();
        this.redisProperties = redisProperties;
        this.metricsRecorder = metricsRecorder != null ? metricsRecorder : RedisMetricsRecorder.NOOP;
    }

    // ==================== 1. 消息生产与事务提交后发信 ====================

    /**
     * 向指定 Stream 发送业务载荷消息（若配置了 {@code stream.max-len > 0} 自动应用近似裁剪）
     *
     * @param stream  Stream 键名
     * @param payload 业务载荷对象（支持 Map 或任意 POJO）
     * @return 自动生成的 RecordId
     */
    public RecordId send(String stream, Object payload) {
        long configuredMaxLen = (redisProperties != null && redisProperties.getStream() != null)
                ? redisProperties.getStream().getMaxLen()
                : 0L;
        if (configuredMaxLen > 0L) {
            return send(stream, payload, configuredMaxLen, true);
        }
        return doSend(stream, payload, 0L, true, true);
    }

    /**
     * 向指定 Stream 发送业务载荷消息并附带 {@code XADD MAXLEN} 长度裁剪上限
     *
     * @param stream      Stream 键名
     * @param payload     业务载荷对象
     * @param maxLen      流最大保留条数（必须大于 0）
     * @param approximate 是否采用近似裁剪（{@code ~}，推荐 true 以获 O(1) 吞吐）
     * @return 自动生成的 RecordId
     */
    public RecordId send(String stream, Object payload, long maxLen, boolean approximate) {
        Assert.isTrue(maxLen > 0, "maxLen must be greater than 0");
        return doSend(stream, payload, maxLen, approximate, true);
    }

    /**
     * 向指定 Stream 发送 Map 结构体消息
     */
    public RecordId send(String stream, Map<String, Object> content) {
        return send(stream, (Object) content);
    }

    /**
     * 发送原生 Spring Data Redis Record
     */
    public RecordId send(Record<String, ?> record) {
        Assert.notNull(record, "record must not be null");
        try {
            RecordId recordId = redisTemplate.opsForStream().add(record);
            metricsRecorder.recordStream("send");
            return recordId;
        } catch (Exception ex) {
            metricsRecorder.recordStream("error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "投递 Redis Stream 原生 Record 底层异常: stream=" + record.getStream() + ", error=" + ex.getMessage(), ex);
        }
    }

    /**
     * 在数据库物理事务成功提交后向指定 Stream 投递消息（无活跃事务时平滑降级为立即投递）
     *
     * @param stream  Stream 键名
     * @param payload 业务载荷对象
     */
    public void sendAfterCommit(String stream, Object payload) {
        Assert.hasText(stream, "stream must not be blank");
        Assert.notNull(payload, "payload must not be null");
        TransactionUtil.executeAfterCommit(() -> send(stream, payload));
    }

    private RecordId doSend(String stream, Object payload, long maxLen, boolean approximate, boolean injectCallerContext) {
        Assert.hasText(stream, "stream must not be blank");
        Assert.notNull(payload, "payload must not be null");

        String fullStreamKey = formatStreamKey(stream);
        Map<String, Object> content = new LinkedHashMap<>();

        if (payload instanceof Map<?, ?> map) {
            map.forEach((k, v) -> {
                if (k != null && v != null) {
                    content.put(String.valueOf(k), v);
                }
            });
        } else {
            content.put("payload", payload);
        }

        if (injectCallerContext) {
            injectContextMetadata(content);
        }
        // 使用 putIfAbsent，避免覆盖业务 Map 显式传入的 timestamp
        content.putIfAbsent("timestamp", System.currentTimeMillis());

        try {
            RecordId recordId;
            if (maxLen > 0L) {
                recordId = executeXAddWithMaxLen(fullStreamKey, content, maxLen, approximate);
            } else {
                recordId = redisTemplate.opsForStream().add(fullStreamKey, content);
            }
            metricsRecorder.recordStream("send");
            log.debug("[RedisStream] 成功投递消息至流: stream={}, recordId={}, maxLen={}", fullStreamKey, recordId, maxLen);
            return recordId;
        } catch (Exception ex) {
            metricsRecorder.recordStream("error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "投递 Redis Stream 消息底层异常: stream=" + fullStreamKey + ", error=" + ex.getMessage(), ex);
        }
    }

    private void injectContextMetadata(Map<String, Object> content) {
        // 1. 接入 Core 统一 MessageContextPropagator（自动清洗 CRLF 与超长截断）
        Map<String, Object> propagated = new LinkedHashMap<>(8);
        MessageContextPropagator.inject(propagated);
        propagated.forEach(content::putIfAbsent);

        // 2. 兼容保留 traceId 与 __ateng_* 四维元字段，且不覆写业务 Map 已有 traceId
        String traceId = MDC.get("traceId");
        if (StringUtils.hasText(traceId)) {
            content.putIfAbsent("traceId", traceId);
        } else {
            Object headerTrace = propagated.get(MessageHeaderConstants.TRACE_ID);
            if (headerTrace != null) {
                content.putIfAbsent("traceId", String.valueOf(headerTrace));
            }
        }
        String tenantId = TenantContextHolder.getTenantId();
        if (StringUtils.hasText(tenantId)) {
            content.putIfAbsent(META_TENANT_ID, tenantId);
        }
        if (TenantContextHolder.isIgnoreTenant()) {
            content.putIfAbsent(META_IGNORE_TENANT, "true");
        }
        String user = UserContextHolder.get();
        if (StringUtils.hasText(user)) {
            content.putIfAbsent(META_USER_CTX, user);
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private RecordId executeXAddWithMaxLen(String fullStreamKey, Map<String, Object> content,
                                           long maxLen, boolean approximate) {
        return redisTemplate.execute((RedisCallback<RecordId>) connection -> {
            Assert.state(connection != null, "Redis connection must not be null");
            Assert.state(connection.streamCommands() != null, "Redis streamCommands must not be null");
            byte[] rawKey = serializeStringKey(fullStreamKey);
            RedisSerializer hashKeySerializer = redisTemplate.getHashKeySerializer() != null
                    ? redisTemplate.getHashKeySerializer()
                    : redisTemplate.getStringSerializer();
            RedisSerializer hashValSerializer = redisTemplate.getHashValueSerializer() != null
                    ? redisTemplate.getHashValueSerializer()
                    : redisTemplate.getValueSerializer();

            Map<byte[], byte[]> rawBody = new LinkedHashMap<>(content.size());
            for (Map.Entry<String, Object> entry : content.entrySet()) {
                byte[] kBytes = (hashKeySerializer != null)
                        ? hashKeySerializer.serialize(entry.getKey())
                        : entry.getKey().getBytes(StandardCharsets.UTF_8);
                byte[] vBytes = serializeStreamFieldValue(entry.getValue(), hashValSerializer);
                if (kBytes != null && vBytes != null) {
                    rawBody.put(kBytes, vBytes);
                }
            }
            MapRecord<byte[], byte[], byte[]> rawRecord = MapRecord.create(rawKey, rawBody);
            RedisStreamCommands.XAddOptions options = RedisStreamCommands.XAddOptions.maxlen(maxLen)
                    .approximateTrimming(approximate);
            return connection.streamCommands().xAdd(rawRecord, options);
        });
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private byte[] serializeStreamFieldValue(Object value, RedisSerializer serializer) {
        if (value == null) {
            return null;
        }
        if (serializer != null) {
            return serializer.serialize(value);
        }
        if (value instanceof byte[] bytes) {
            return bytes;
        }
        if (value instanceof String str) {
            return str.getBytes(StandardCharsets.UTF_8);
        }
        try {
            return objectMapper.writeValueAsBytes(value);
        } catch (Exception ex) {
            return String.valueOf(value).getBytes(StandardCharsets.UTF_8);
        }
    }

    // ==================== 2. 消费组、消费者与流元信息运维 ====================

    /**
     * 幂等自愈创建消费组（默认 MKSTREAM 自动创建流，从 0 位点起始）
     */
    public void createGroup(String stream, String group) {
        createGroup(stream, group, ReadOffset.from("0"), true);
    }

    /**
     * 全参数创建消费组（完整穿透异常原因链识别 BUSYGROUP 幂等自愈）
     */
    public void createGroup(String stream, String group, ReadOffset readOffset, boolean mkStream) {
        Assert.hasText(stream, "stream must not be blank");
        Assert.hasText(group, "group must not be blank");

        String fullStreamKey = formatStreamKey(stream);
        try {
            redisTemplate.execute((RedisCallback<Void>) connection -> {
                Assert.state(connection != null, "Redis connection must not be null");
                Assert.state(connection.streamCommands() != null, "Redis streamCommands must not be null");
                byte[] rawKey = serializeStringKey(fullStreamKey);
                connection.streamCommands().xGroupCreate(
                        rawKey,
                        group,
                        readOffset != null ? readOffset : ReadOffset.from("0"),
                        mkStream
                );
                return null;
            });
            log.info("[RedisStream] 成功创建消费组: stream={}, group={}, mkStream={}", fullStreamKey, group, mkStream);
        } catch (Exception ex) {
            if (containsErrorKeyword(ex, "BUSYGROUP")) {
                log.debug("[RedisStream] 消费组已存在，跳过自愈创建: stream={}, group={}", fullStreamKey, group);
            } else {
                metricsRecorder.recordStream("error");
                throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                        "创建 Redis Stream 消费组失败: stream=" + fullStreamKey + ", group=" + group, ex);
            }
        }
    }

    /**
     * 销毁指定消费组 (XGROUP DESTROY)
     */
    public Boolean destroyGroup(String stream, String group) {
        Assert.hasText(stream, "stream must not be blank");
        Assert.hasText(group, "group must not be blank");

        String fullStreamKey = formatStreamKey(stream);
        try {
            return redisTemplate.execute((RedisCallback<Boolean>) connection -> {
                Assert.state(connection != null, "Redis connection must not be null");
                Assert.state(connection.streamCommands() != null, "Redis streamCommands must not be null");
                return connection.streamCommands().xGroupDestroy(serializeStringKey(fullStreamKey), group);
            });
        } catch (Exception ex) {
            metricsRecorder.recordStream("error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "销毁 Redis Stream 消费组失败: stream=" + fullStreamKey + ", group=" + group, ex);
        }
    }

    /**
     * 从消费组中注销并清理指定消费者元数据 (XGROUP DELCONSUMER)，防止滚动发版堆积僵尸 Consumer
     *
     * @param stream   Stream 键名
     * @param group    消费组名称
     * @param consumer 消费者名称
     * @return 是否成功删除
     */
    public Boolean deleteConsumer(String stream, String group, String consumer) {
        Assert.hasText(stream, "stream must not be blank");
        Assert.hasText(group, "group must not be blank");
        Assert.hasText(consumer, "consumer must not be blank");

        String fullStreamKey = formatStreamKey(stream);
        try {
            return redisTemplate.opsForStream().deleteConsumer(fullStreamKey, Consumer.from(group, consumer));
        } catch (Exception ex) {
            metricsRecorder.recordStream("error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "清理 Redis Stream 消费者失败: stream=" + fullStreamKey + ", group=" + group + ", consumer=" + consumer, ex);
        }
    }

    /**
     * 查询 Stream 运行时元信息 (XINFO STREAM)
     */
    public StreamInfo.XInfoStream info(String stream) {
        Assert.hasText(stream, "stream must not be blank");
        String fullStreamKey = formatStreamKey(stream);
        try {
            return redisTemplate.opsForStream().info(fullStreamKey);
        } catch (Exception ex) {
            metricsRecorder.recordStream("error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "查询 Redis Stream 元信息失败: stream=" + fullStreamKey, ex);
        }
    }

    /**
     * 查询 Stream 下全部消费组运行状态 (XINFO GROUPS)
     */
    public StreamInfo.XInfoGroups groups(String stream) {
        Assert.hasText(stream, "stream must not be blank");
        String fullStreamKey = formatStreamKey(stream);
        try {
            return redisTemplate.opsForStream().groups(fullStreamKey);
        } catch (Exception ex) {
            metricsRecorder.recordStream("error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "查询 Redis Stream 消费组列表失败: stream=" + fullStreamKey, ex);
        }
    }

    /**
     * 查询指定消费组下全部消费者列表与积压数 (XINFO CONSUMERS)
     */
    public StreamInfo.XInfoConsumers consumers(String stream, String group) {
        Assert.hasText(stream, "stream must not be blank");
        Assert.hasText(group, "group must not be blank");
        String fullStreamKey = formatStreamKey(stream);
        try {
            return redisTemplate.opsForStream().consumers(fullStreamKey, group);
        } catch (Exception ex) {
            metricsRecorder.recordStream("error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "查询 Redis Stream 消费者清单失败: stream=" + fullStreamKey + ", group=" + group, ex);
        }
    }

    // ==================== 3. 确认应答、拉取、裁剪与 PEL 认领 ====================

    /**
     * 确认应答消息 (XACK)
     */
    public Long acknowledge(String stream, String group, RecordId... recordIds) {
        Assert.hasText(stream, "stream must not be blank");
        Assert.hasText(group, "group must not be blank");
        Assert.notEmpty(recordIds, "recordIds must not be empty");

        String fullStreamKey = formatStreamKey(stream);
        try {
            Long count = redisTemplate.opsForStream().acknowledge(fullStreamKey, group, recordIds);
            log.debug("[RedisStream] 消息确认完成 (XACK): stream={}, group={}, count={}", fullStreamKey, group, count);
            return count;
        } catch (Exception ex) {
            metricsRecorder.recordStream("error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "确认 Redis Stream 消息失败: stream=" + fullStreamKey + ", group=" + group, ex);
        }
    }

    /**
     * 基于字符串 ID 确认应答消息 (XACK)
     */
    public Long acknowledge(String stream, String group, String... recordIds) {
        Assert.notEmpty(recordIds, "recordIds must not be empty");
        RecordId[] ids = Arrays.stream(recordIds).map(RecordId::of).toArray(RecordId[]::new);
        return acknowledge(stream, group, ids);
    }

    /**
     * 查询指定消费组的 Pending 积压消息概要统计 (XPENDING key group)
     */
    public PendingMessagesSummary pendingSummary(String stream, String group) {
        Assert.hasText(stream, "stream must not be blank");
        Assert.hasText(group, "group must not be blank");
        String fullStreamKey = formatStreamKey(stream);
        try {
            return redisTemplate.opsForStream().pending(fullStreamKey, group);
        } catch (Exception ex) {
            metricsRecorder.recordStream("error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "查询 Redis Stream Pending 积压概要失败: stream=" + fullStreamKey + ", group=" + group, ex);
        }
    }

    /**
     * 分页范围查询指定消费组的 Pending 积压消息详细清单 (XPENDING key group [ID-start ID-end count])
     */
    public PendingMessages pending(String stream, String group, Range<?> range, long count) {
        Assert.hasText(stream, "stream must not be blank");
        Assert.hasText(group, "group must not be blank");
        Assert.isTrue(count > 0, "count must be greater than 0");
        String fullStreamKey = formatStreamKey(stream);
        try {
            Range<?> safeRange = range != null ? range : Range.unbounded();
            return redisTemplate.opsForStream().pending(fullStreamKey, group, safeRange, count);
        } catch (Exception ex) {
            metricsRecorder.recordStream("error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "查询 Redis Stream Pending 积压明细失败: stream=" + fullStreamKey + ", group=" + group, ex);
        }
    }

    /**
     * 孤儿消息认领转移 (XCLAIM)
     */
    public List<MapRecord<String, Object, Object>> claim(String stream, String group, String newConsumer,
                                                         Duration minIdleTime, RecordId... recordIds) {
        Assert.hasText(stream, "stream must not be blank");
        Assert.hasText(group, "group must not be blank");
        Assert.hasText(newConsumer, "newConsumer must not be blank");
        Assert.notNull(minIdleTime, "minIdleTime must not be null");
        Assert.isTrue(!minIdleTime.isNegative(), "minIdleTime must not be negative");
        Assert.notEmpty(recordIds, "recordIds must not be empty");
        String fullStreamKey = formatStreamKey(stream);
        try {
            List<MapRecord<String, Object, Object>> claimed = redisTemplate.opsForStream()
                    .claim(fullStreamKey, group, newConsumer, minIdleTime, recordIds);
            if (!CollectionUtils.isEmpty(claimed)) {
                metricsRecorder.recordStream("claim");
            }
            return claimed != null ? claimed : Collections.emptyList();
        } catch (Exception ex) {
            metricsRecorder.recordStream("error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "认领 Redis Stream 孤儿消息失败: stream=" + fullStreamKey + ", group=" + group + ", newConsumer=" + newConsumer, ex);
        }
    }

    /**
     * 从 Stream 中物理删除一条或多条消息
     */
    public Long delete(String stream, RecordId... recordIds) {
        Assert.hasText(stream, "stream must not be blank");
        Assert.notEmpty(recordIds, "recordIds must not be empty");

        String fullStreamKey = formatStreamKey(stream);
        try {
            return redisTemplate.opsForStream().delete(fullStreamKey, recordIds);
        } catch (Exception ex) {
            metricsRecorder.recordStream("error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "删除 Redis Stream 消息失败: stream=" + fullStreamKey, ex);
        }
    }

    /**
     * 基于字符串 ID 从 Stream 中删除一条或多条消息
     */
    public Long delete(String stream, String... recordIds) {
        Assert.notEmpty(recordIds, "recordIds must not be empty");
        RecordId[] ids = Arrays.stream(recordIds).map(RecordId::of).toArray(RecordId[]::new);
        return delete(stream, ids);
    }

    /**
     * 精确截断修剪 Stream 长度 (XTRIM)
     */
    public Long trim(String stream, long count) {
        return trim(stream, count, false);
    }

    /**
     * 截断修剪 Stream 长度 (XTRIM)
     */
    public Long trim(String stream, long count, boolean approximateTrimming) {
        Assert.hasText(stream, "stream must not be blank");
        Assert.isTrue(count >= 0, "count must be greater than or equal to 0");
        String fullStreamKey = formatStreamKey(stream);
        try {
            return redisTemplate.opsForStream().trim(fullStreamKey, count, approximateTrimming);
        } catch (Exception ex) {
            metricsRecorder.recordStream("error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "修剪 Redis Stream 失败: stream=" + fullStreamKey, ex);
        }
    }

    /**
     * 获取指定 Stream 当前消息总条数 (XLEN)
     */
    public Long size(String stream) {
        Assert.hasText(stream, "stream must not be blank");
        String fullStreamKey = formatStreamKey(stream);
        try {
            return redisTemplate.opsForStream().size(fullStreamKey);
        } catch (Exception ex) {
            metricsRecorder.recordStream("error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "获取 Redis Stream 长度失败: stream=" + fullStreamKey, ex);
        }
    }

    /**
     * 消费组拉取消息 (XREADGROUP)，自动对齐全局 keyPrefix（幂等不重复拼接）
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public List<MapRecord<String, Object, Object>> read(Consumer consumer,
                                                        StreamReadOptions readOptions,
                                                        StreamOffset<String> streamOffset) {
        Assert.notNull(consumer, "consumer must not be null");
        Assert.notNull(readOptions, "readOptions must not be null");
        Assert.notNull(streamOffset, "streamOffset must not be null");

        String effectiveKey = formatStreamKey(streamOffset.getKey());
        StreamOffset<String> effectiveOffset = effectiveKey.equals(streamOffset.getKey())
                ? streamOffset
                : StreamOffset.create(effectiveKey, streamOffset.getOffset());

        try {
            List records = redisTemplate.opsForStream()
                    .read(consumer, readOptions, effectiveOffset);
            return records != null ? (List<MapRecord<String, Object, Object>>) records : new ArrayList<>();
        } catch (Exception ex) {
            metricsRecorder.recordStream("error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "消费拉取 Redis Stream 异常: stream=" + effectiveKey + ", error=" + ex.getMessage(), ex);
        }
    }

    /**
     * 消费组便捷拉取消息 (XREADGROUP)
     */
    public List<MapRecord<String, Object, Object>> readGroup(String stream, String group, String consumer,
                                                            int count, Duration blockTimeout) {
        Assert.hasText(stream, "stream must not be blank");
        Assert.hasText(group, "group must not be blank");
        Assert.hasText(consumer, "consumer must not be blank");
        Assert.isTrue(count > 0, "count must be greater than 0");
        if (blockTimeout != null) {
            Assert.isTrue(!blockTimeout.isNegative(), "blockTimeout must not be negative");
        }

        StreamReadOptions readOptions = StreamReadOptions.empty().count(count);
        if (blockTimeout != null && !blockTimeout.isZero()) {
            readOptions = readOptions.block(blockTimeout);
        }
        String fullStreamKey = formatStreamKey(stream);
        return read(Consumer.from(group, consumer), readOptions,
                StreamOffset.create(fullStreamKey, ReadOffset.lastConsumed()));
    }

    public Long ack(String stream, String group, String... recordIds) {
        return acknowledge(stream, group, recordIds);
    }

    public Long ack(String stream, String group, RecordId... recordIds) {
        return acknowledge(stream, group, recordIds);
    }

    public PendingMessages getPendingMessages(String stream, String group, int count) {
        return pending(stream, group, Range.unbounded(), count);
    }

    /**
     * 自动巡检并认领闲置超时的 PEL 孤儿待决消息 (XPENDING + XCLAIM)
     */
    public List<MapRecord<String, Object, Object>> claimPendingMessages(String stream,
                                                                        String group,
                                                                        String consumer,
                                                                        Duration minIdleTime,
                                                                        int count) {
        return inspectAndClaimPendingMessages(stream, group, consumer, minIdleTime, count, 0).recoverableRecords();
    }

    /**
     * 巡检并分级认领闲置超时的 PEL 孤儿消息：
     * 自动将投递次数已达到 {@code maxDeliveryCount} 的毒丸消息分流至 {@code poisonRecords} 以便熔断直转死信，
     * 杜绝毒丸消息在节点间无限认领导致连环炸机。
     *
     * @param stream           Stream 键名
     * @param group            消费组名称
     * @param consumer         接管消费者名称
     * @param minIdleTime      最小闲置超时时长
     * @param count            单次检查最大条数
     * @param maxDeliveryCount 毒丸投递次数熔断阈值（{@code <= 0} 表示不启用毒丸分流）
     * @return 认领分流结果（含正常可恢复消息与超限毒丸消息）
     */
    public PendingClaimResult inspectAndClaimPendingMessages(String stream,
                                                             String group,
                                                             String consumer,
                                                             Duration minIdleTime,
                                                             int count,
                                                             int maxDeliveryCount) {
        Assert.hasText(stream, "stream must not be blank");
        Assert.hasText(group, "group must not be blank");
        Assert.hasText(consumer, "consumer must not be blank");
        Assert.notNull(minIdleTime, "minIdleTime must not be null");
        Assert.isTrue(!minIdleTime.isNegative(), "minIdleTime must not be negative");
        Assert.isTrue(count > 0, "count must be greater than 0");

        PendingMessages pending = pending(stream, group, Range.unbounded(), count);
        if (pending == null || pending.isEmpty()) {
            return PendingClaimResult.EMPTY;
        }

        List<RecordId> recoverableIds = new ArrayList<>();
        List<RecordId> poisonIds = new ArrayList<>();
        Map<String, Long> deliveryCounts = new HashMap<>();
        long minIdleMs = minIdleTime.toMillis();

        for (PendingMessage pm : pending) {
            Duration idle = pm.getElapsedTimeSinceLastDelivery();
            if (idle != null && idle.toMillis() >= minIdleMs) {
                long deliveries = pm.getTotalDeliveryCount();
                deliveryCounts.put(pm.getIdAsString(), deliveries);
                if (maxDeliveryCount > 0 && deliveries >= maxDeliveryCount) {
                    poisonIds.add(pm.getId());
                } else {
                    recoverableIds.add(pm.getId());
                }
            }
        }

        List<MapRecord<String, Object, Object>> recoverableRecords = recoverableIds.isEmpty()
                ? Collections.emptyList()
                : claim(stream, group, consumer, minIdleTime, recoverableIds.toArray(RecordId[]::new));
        List<MapRecord<String, Object, Object>> poisonRecords = poisonIds.isEmpty()
                ? Collections.emptyList()
                : claim(stream, group, consumer, minIdleTime, poisonIds.toArray(RecordId[]::new));

        return new PendingClaimResult(recoverableRecords, poisonRecords, deliveryCounts);
    }

    // ==================== 4. 死信流转、有界检视与游标重放 ====================

    /**
     * 将消费失败的毒丸消息转移至死信流 ({stream}:dlq)，裁剪死信流防 OOM，并从原始消费组执行 XACK 释放
     */
    public RecordId transferToDeadLetter(String stream,
                                         String group,
                                         String consumer,
                                         MapRecord<String, ?, ?> record,
                                         int retryCount,
                                         Throwable lastException) {
        Assert.hasText(stream, "stream must not be blank");
        Assert.notNull(record, "record must not be null");

        String dlqStream = resolveDeadLetterStream(stream);

        Map<String, Object> dlqContent = new LinkedHashMap<>();
        dlqContent.put("stream", stream);
        dlqContent.put("group", group);
        dlqContent.put("consumer", consumer);
        dlqContent.put("recordId", record.getId().getValue());
        dlqContent.put("payload", record.getValue());
        dlqContent.put("retryCount", retryCount);
        dlqContent.put("failedTime", LocalDateTime.now().toString());

        if (lastException != null) {
            dlqContent.put("exceptionClass", lastException.getClass().getName());
            dlqContent.put("exceptionMessage", lastException.getMessage());
        }

        int replayCount = extractReplayCount(record.getValue());
        dlqContent.put("replayCount", replayCount);

        // 1. 写入死信队列（按配置近似裁剪死信流防撑爆内存）
        RecordId dlqId = doSend(dlqStream, dlqContent, 0L, true, true);
        trimDeadLetterIfNecessary(dlqStream);
        metricsRecorder.recordStream("dlq");

        // 2. 确认原消息以从原 PEL 列表中安全移出
        if (StringUtils.hasText(group)) {
            try {
                acknowledge(stream, group, record.getId());
            } catch (Exception ex) {
                log.warn("[RedisStream] 死信转移后确认原消息失败: stream={}, group={}, id={}",
                        stream, group, record.getId(), ex);
            }
        }

        return dlqId;
    }

    /**
     * 解析死信流名称（未附加全局 keyPrefix，幂等防重复追加后缀）
     */
    public String resolveDeadLetterStream(String stream) {
        Assert.hasText(stream, "stream must not be blank");
        String dlqSuffix = (redisProperties != null && redisProperties.getStream() != null
                && StringUtils.hasText(redisProperties.getStream().getDlqSuffix()))
                ? redisProperties.getStream().getDlqSuffix()
                : ":dlq";
        return stream.endsWith(dlqSuffix) ? stream : stream + dlqSuffix;
    }

    /**
     * 格式化生成包含全局 KeyPrefix 的死信流完整 Key
     */
    public String formatDeadLetterStreamKey(String stream) {
        return formatStreamKey(resolveDeadLetterStream(stream));
    }

    /**
     * 获取死信流当前消息总条数 (XLEN)
     */
    public Long deadLetterSize(String stream) {
        return size(resolveDeadLetterStream(stream));
    }

    /**
     * 有界非破坏性检视死信流中的消息记录 ({@code XRANGE key - + COUNT count})，彻底杜绝全量扫描 OOM
     */
    public List<MapRecord<String, Object, Object>> peekDeadLetters(String stream, int count) {
        Assert.hasText(stream, "stream must not be blank");
        Assert.isTrue(count > 0, "count must be greater than 0");
        String fullDlqKey = formatDeadLetterStreamKey(stream);
        try {
            List<MapRecord<String, Object, Object>> records = redisTemplate.opsForStream()
                    .range(fullDlqKey, Range.unbounded(), Limit.limit().count(count));
            return CollectionUtils.isEmpty(records) ? Collections.emptyList() : records;
        } catch (Exception ex) {
            metricsRecorder.recordStream("error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "检视 Redis Stream 死信消息失败: stream=" + fullDlqKey, ex);
        }
    }

    /**
     * 单条受控重放死信消息至原始业务流（完整保留原消息四维上下文并自增 {@code replayCount} 防雪崩）
     */
    public boolean replayDeadLetter(String stream, String deadLetterRecordId) {
        Assert.hasText(stream, "stream must not be blank");
        Assert.hasText(deadLetterRecordId, "deadLetterRecordId must not be blank");

        String fullDlqKey = formatDeadLetterStreamKey(stream);
        RecordId dlqId = RecordId.of(deadLetterRecordId);

        List<MapRecord<String, Object, Object>> records;
        try {
            records = redisTemplate.opsForStream().range(fullDlqKey, Range.closed(deadLetterRecordId, deadLetterRecordId));
        } catch (Exception ex) {
            metricsRecorder.recordStream("error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "查询待重放死信消息异常: stream=" + fullDlqKey + ", id=" + deadLetterRecordId, ex);
        }

        if (records == null || records.isEmpty()) {
            log.warn("[RedisStream] 待重放死信消息不存在: stream={}, id={}", fullDlqKey, deadLetterRecordId);
            return false;
        }

        return replaySingleDeadLetterRecord(stream, fullDlqKey, records.get(0));
    }

    /**
     * 批量受控重放死信流中的消息（游标分页自动跳过已超限的队头毒丸死信，彻底消除队头阻塞死锁）
     */
    public int replayDeadLetters(String stream, int maxCount) {
        Assert.hasText(stream, "stream must not be blank");
        Assert.isTrue(maxCount > 0, "maxCount must be greater than 0");

        String fullDlqKey = formatDeadLetterStreamKey(stream);
        int maxAttempts = resolveMaxReplayAttempts();
        int pageSize = Math.min(Math.max(maxCount, 10), REPLAY_SCAN_PAGE_SIZE);
        String lastScannedId = null;
        int successCount = 0;

        for (int round = 0; round < REPLAY_MAX_SCAN_ROUNDS && successCount < maxCount; round++) {
            Range<String> range = (lastScannedId == null)
                    ? Range.unbounded()
                    : Range.rightUnbounded(Range.Bound.exclusive(lastScannedId));

            List<MapRecord<String, Object, Object>> page;
            try {
                page = redisTemplate.opsForStream().range(fullDlqKey, range, Limit.limit().count(pageSize));
            } catch (Exception ex) {
                metricsRecorder.recordStream("error");
                throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                        "分页扫描待重放死信消息失败: stream=" + fullDlqKey, ex);
            }

            if (CollectionUtils.isEmpty(page)) {
                break;
            }

            String pageLastId = null;
            for (MapRecord<String, Object, Object> record : page) {
                if (successCount >= maxCount) {
                    break;
                }
                String recId = record.getId().getValue();
                pageLastId = recId;

                int replayCount = extractReplayCount(record.getValue());
                if (replayCount >= maxAttempts) {
                    log.warn("[RedisStream] 批量重放游标跳过已达上限死信: stream={}, id={}, replayCount={}, maxAttempts={}",
                            stream, recId, replayCount, maxAttempts);
                    continue;
                }
                try {
                    if (replaySingleDeadLetterRecord(stream, fullDlqKey, record)) {
                        successCount++;
                    }
                } catch (BusinessException ex) {
                    log.warn("[RedisStream] 批量重放跳过受限死信: id={}, msg={}", recId, ex.getMessage());
                } catch (Exception ex) {
                    log.error("[RedisStream] 批量重放死信异常: id={}, error={}", recId, ex.getMessage());
                }
            }

            if (page.size() < pageSize || pageLastId == null || pageLastId.equals(lastScannedId)) {
                break;
            }
            lastScannedId = pageLastId;
        }
        return successCount;
    }

    private boolean replaySingleDeadLetterRecord(String stream,
                                                 String fullDlqKey,
                                                 MapRecord<String, Object, Object> dlqRecord) {
        String deadLetterRecordId = dlqRecord.getId().getValue();
        Map<Object, Object> valMap = dlqRecord.getValue();
        int replayCount = extractReplayCount(valMap);
        int maxAttempts = resolveMaxReplayAttempts();

        if (replayCount >= maxAttempts) {
            log.warn("[RedisStream] 死信消息重放次数已达上限，触发防雪崩熔断: stream={}, id={}, replayCount={}, maxAttempts={}",
                    stream, deadLetterRecordId, replayCount, maxAttempts);
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "死信消息重放次数已达上限 (" + replayCount + " >= " + maxAttempts + ")，拒绝重放以防雪崩");
        }

        // 提取原始业务载荷与原始四维上下文（优先保留原始业务上下文，不被重放操作人覆盖）
        Object rawPayload = valMap != null ? valMap.get("payload") : null;
        Map<String, Object> replayContent = new LinkedHashMap<>();
        if (rawPayload instanceof Map<?, ?> pMap) {
            pMap.forEach((k, v) -> {
                if (k != null && v != null) {
                    replayContent.put(String.valueOf(k), v);
                }
            });
        } else if (rawPayload != null) {
            replayContent.put("payload", rawPayload);
        } else if (valMap != null) {
            valMap.forEach((k, v) -> {
                if (k != null && v != null) {
                    replayContent.put(String.valueOf(k), v);
                }
            });
        }

        // 若死信顶层携带上下文但载荷内缺失，自动回填保留原始上下文
        if (valMap != null) {
            preserveOriginalHeaderIfAbsent(valMap, replayContent, "traceId");
            preserveOriginalHeaderIfAbsent(valMap, replayContent, META_TENANT_ID);
            preserveOriginalHeaderIfAbsent(valMap, replayContent, META_IGNORE_TENANT);
            preserveOriginalHeaderIfAbsent(valMap, replayContent, META_USER_CTX);
            preserveOriginalHeaderIfAbsent(valMap, replayContent, MessageHeaderConstants.TRACE_ID);
            preserveOriginalHeaderIfAbsent(valMap, replayContent, MessageHeaderConstants.TENANT_ID);
            preserveOriginalHeaderIfAbsent(valMap, replayContent, MessageHeaderConstants.USER_ID);
            preserveOriginalHeaderIfAbsent(valMap, replayContent, MessageHeaderConstants.IGNORE_TENANT);
        }
        replayContent.put(META_REPLAY_COUNT, replayCount + 1);

        // 投递回原 Stream（不覆盖已保留的原业务上下文）
        long configuredMaxLen = (redisProperties != null && redisProperties.getStream() != null)
                ? redisProperties.getStream().getMaxLen()
                : 0L;
        RecordId newId = doSend(stream, replayContent, configuredMaxLen > 0 ? configuredMaxLen : 0L, true, false);
        metricsRecorder.recordStream("replay");
        log.info("[RedisStream] 成功受控重放死信消息: stream={}, dlqId={}, newRecordId={}, nextReplayCount={}",
                stream, deadLetterRecordId, newId, replayCount + 1);

        // 从死信流中移出该消息
        try {
            redisTemplate.opsForStream().delete(fullDlqKey, dlqRecord.getId());
        } catch (Exception ex) {
            log.warn("[RedisStream] 重放后删除死信记录失败: dlqKey={}, id={}", fullDlqKey, deadLetterRecordId, ex);
        }
        return true;
    }

    private void preserveOriginalHeaderIfAbsent(Map<Object, Object> source, Map<String, Object> target, String key) {
        if (!target.containsKey(key) && source.containsKey(key) && source.get(key) != null) {
            target.put(key, source.get(key));
        }
    }

    private void trimDeadLetterIfNecessary(String dlqStream) {
        long dlqMaxLen = (redisProperties != null && redisProperties.getStream() != null)
                ? redisProperties.getStream().getDlqMaxLen()
                : 10_000L;
        if (dlqMaxLen <= 0L) {
            return;
        }
        try {
            redisTemplate.opsForStream().trim(formatStreamKey(dlqStream), dlqMaxLen, true);
        } catch (Exception ex) {
            log.debug("[RedisStream] 死信流近似裁剪跳过: dlqStream={}, maxLen={}, error={}",
                    dlqStream, dlqMaxLen, ex.getMessage());
        }
    }

    /**
     * 清空死信流中的全部消息
     */
    public Boolean clearDeadLetters(String stream) {
        Assert.hasText(stream, "stream must not be blank");
        String fullDlqKey = formatDeadLetterStreamKey(stream);
        try {
            return redisTemplate.delete(fullDlqKey);
        } catch (Exception ex) {
            metricsRecorder.recordStream("error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "清空 Redis Stream 死信队列失败: stream=" + fullDlqKey, ex);
        }
    }

    /**
     * 格式化生成包含全局 KeyPrefix 的完整 Stream Key
     */
    public String formatStreamKey(String stream) {
        Assert.hasText(stream, "stream must not be blank");
        return redisProperties != null ? redisProperties.buildKey(stream) : stream;
    }

    public RedisTemplate<String, Object> getRedisTemplate() {
        return redisTemplate;
    }

    public ObjectMapper getObjectMapper() {
        return objectMapper;
    }

    public RedisProperties getRedisProperties() {
        return redisProperties;
    }

    private byte[] serializeStringKey(String key) {
        RedisSerializer<String> stringSerializer = redisTemplate.getStringSerializer();
        return stringSerializer != null
                ? stringSerializer.serialize(key)
                : key.getBytes(StandardCharsets.UTF_8);
    }

    private int resolveMaxReplayAttempts() {
        return (redisProperties != null && redisProperties.getStream() != null)
                ? redisProperties.getStream().getMaxReplayAttempts()
                : 3;
    }

    public static int extractReplayCount(Map<?, ?> valMap) {
        if (valMap == null) {
            return 0;
        }
        Object rc = valMap.get(META_REPLAY_COUNT);
        if (rc == null) {
            rc = valMap.get("replayCount");
        }
        if (rc != null) {
            try {
                return Math.max(0, Integer.parseInt(String.valueOf(rc)));
            } catch (Exception ignored) {
                return 0;
            }
        }
        return 0;
    }

    /**
     * 沿完整异常原因链检索 Redis 服务端错误关键字（如 BUSYGROUP / NOGROUP），防止多层包装漏判
     */
    public static boolean containsErrorKeyword(Throwable ex, String keyword) {
        Throwable cursor = ex;
        int depth = 0;
        while (cursor != null && depth < 16) {
            String msg = cursor.getMessage();
            if (msg != null && msg.contains(keyword)) {
                return true;
            }
            cursor = cursor.getCause();
            depth++;
        }
        return false;
    }

    /**
     * PEL 巡检分级认领结果：区分正常可恢复待决消息与达到 {@code maxDeliveryCount} 熔断阈值的毒丸消息
     */
    public record PendingClaimResult(
            List<MapRecord<String, Object, Object>> recoverableRecords,
            List<MapRecord<String, Object, Object>> poisonRecords,
            Map<String, Long> deliveryCounts
    ) {
        public static final PendingClaimResult EMPTY = new PendingClaimResult(
                Collections.emptyList(), Collections.emptyList(), Collections.emptyMap());
    }
}
