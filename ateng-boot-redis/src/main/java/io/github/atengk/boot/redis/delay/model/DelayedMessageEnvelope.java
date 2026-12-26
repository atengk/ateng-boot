package io.github.atengk.boot.redis.delay.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.Map;

/**
 * 延时队列内部传输信封模型
 * <p>
 * 仅在携带 {@code taskId}（支持 O(1) 墓碑取消）、执行非阻塞重入队退避重试、携带死信重放计数
 * 或显式开启 {@code ateng.boot.redis.delay-queue.propagate-context=true} 透传四维上下文时封装使用；
 * 普通无元数据投递保持零信封纯净载荷，全程不写入 {@code @class}。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class DelayedMessageEnvelope implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 内部信封唯一哨兵字段名（用于与普通业务 JSON 无歧义区分）
     */
    public static final String ENVELOPE_MARKER_FIELD = "__atengDelayEnv";

    /**
     * 哨兵标识，恒为 {@code true}
     */
    @JsonProperty(ENVELOPE_MARKER_FIELD)
    private boolean envelope = true;

    /**
     * 可选业务任务唯一标识（供 {@code cancelByTaskId} O(1) 逻辑取消比对）
     */
    private String taskId;

    /**
     * 原始业务载荷
     */
    private Object payload;

    /**
     * 当前已重试次数（非阻塞重入队时逐次递增）
     */
    private int retryCount;

    /**
     * 死信受控重放次数（从死信队列重放回主队列时保持传递防雪崩）
     */
    private int replayCount;

    /**
     * 可选上下文透传头（仅开启 {@code propagateContext=true} 时由 Core {@code MessageContextPropagator} 注入）
     */
    private Map<String, Object> headers;

    /**
     * 构建标准延时消息信封
     *
     * @param taskId      业务任务唯一标识（可为 null）
     * @param payload     原始业务载荷
     * @param retryCount  当前已重试次数
     * @param replayCount 已受控重放次数
     * @param headers     可选透传上下文头
     * @return 信封实例
     */
    public static DelayedMessageEnvelope of(String taskId,
                                            Object payload,
                                            int retryCount,
                                            int replayCount,
                                            Map<String, Object> headers) {
        return new DelayedMessageEnvelope(true, taskId, payload, Math.max(0, retryCount), Math.max(0, replayCount), headers);
    }

    /**
     * 判定反序列化 Map 是否为受管延时信封
     *
     * @param map 候选 Map 对象
     * @return true 表示为内部信封
     */
    public static boolean isEnvelopeMap(Map<?, ?> map) {
        return map != null && Boolean.TRUE.equals(map.get(ENVELOPE_MARKER_FIELD));
    }
}
