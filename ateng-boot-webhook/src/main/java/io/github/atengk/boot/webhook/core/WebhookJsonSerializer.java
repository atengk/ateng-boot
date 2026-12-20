package io.github.atengk.boot.webhook.core;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.webhook.exception.WebhookResultCode;
import io.github.atengk.boot.webhook.model.WebhookEventEnvelope;

/**
 * Webhook 确定性 UTF-8 JSON 字节序列化器
 * <p>
 * 基于 {@link JsonUtil#createDefaultObjectMapper()} 独立副本关闭时间戳数字输出，
 * 确保事件信封内 {@code Instant} 严格按 ISO-8601 UTC 字符串序列化且单次固化精确字节流，杜绝二次序列化签名漂移。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
public class WebhookJsonSerializer {

    private final ObjectMapper objectMapper;

    /**
     * 构造默认确定性 JSON 序列化器
     */
    public WebhookJsonSerializer() {
        ObjectMapper mapper = JsonUtil.createDefaultObjectMapper();
        mapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        this.objectMapper = mapper;
    }

    /**
     * 将事件信封一次性序列化为确定性 UTF-8 JSON 字节数组
     *
     * @param envelope 事件信封（非空）
     * @return UTF-8 JSON 字节数组
     */
    public byte[] serializeToUtf8Bytes(WebhookEventEnvelope<?> envelope) {
        if (envelope == null) {
            throw new BusinessException(WebhookResultCode.INVALID_PARAMETER, "Webhook 事件信封不能为空");
        }
        try {
            return objectMapper.writeValueAsBytes(envelope);
        } catch (JsonProcessingException e) {
            throw new BusinessException(WebhookResultCode.INVALID_PARAMETER,
                    "Webhook 事件信封 JSON 序列化失败: " + e.getOriginalMessage(), e);
        }
    }
}
