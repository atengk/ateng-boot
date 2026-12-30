package io.github.atengk.boot.core.exception;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.code.IResultCode;
import lombok.Getter;

import java.io.Serial;

/**
 * 跨中间件消息出站投递异常
 * 封装消息发送端网络故障、Confirm 超时、Broker NACK 或不可路由等异常，保留原始因果链并解耦底层驱动 SDK
 *
 * @author Ateng
 * @since 2026-10-21
 */
@Getter
public class MessageDeliveryException extends BusinessException {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 消息中间件类型标识 (rabbitmq, kafka, rocketmq, mqtt)
     */
    private final String mqType;

    /**
     * 目标主题或交换机 (topic / exchange)
     */
    private final String topic;

    /**
     * 消息业务唯一标识
     */
    private final String bizKey;

    /**
     * 全参构造消息出站投递异常（保留因果链与完整元数据）
     *
     * @param mqType     消息中间件类型标识
     * @param topic      目标主题或交换机
     * @param bizKey     消息业务主键
     * @param resultCode 响应状态码契约
     * @param message    错误提示文案
     * @param cause      底层驱动原始异常
     */
    public MessageDeliveryException(String mqType, String topic, String bizKey, IResultCode resultCode, String message, Throwable cause) {
        super(resultCode != null ? resultCode : CommonResultCode.INTERNAL_SERVER_ERROR, message, cause, cause != null);
        this.mqType = mqType;
        this.topic = topic;
        this.bizKey = bizKey;
    }

    /**
     * 使用默认 500 状态码与根因异常构造消息投递异常
     *
     * @param mqType  消息中间件类型标识
     * @param topic   目标主题或交换机
     * @param bizKey  消息业务主键
     * @param message 错误提示文案
     * @param cause   底层驱动原始异常
     */
    public MessageDeliveryException(String mqType, String topic, String bizKey, String message, Throwable cause) {
        this(mqType, topic, bizKey, CommonResultCode.INTERNAL_SERVER_ERROR, message, cause);
    }

    /**
     * 使用默认 500 状态码构造无底层根因的消息投递异常
     *
     * @param mqType  消息中间件类型标识
     * @param topic   目标主题或交换机
     * @param bizKey  消息业务主键
     * @param message 错误提示文案
     */
    public MessageDeliveryException(String mqType, String topic, String bizKey, String message) {
        this(mqType, topic, bizKey, CommonResultCode.INTERNAL_SERVER_ERROR, message, null);
    }

    @Override
    public MessageDeliveryException withTraceId(String traceId) {
        super.withTraceId(traceId);
        return this;
    }

    @Override
    public MessageDeliveryException withMessageKey(String messageKey, Object... args) {
        super.withMessageKey(messageKey, args);
        return this;
    }

    @Override
    public MessageDeliveryException withArgs(Object... args) {
        super.withArgs(args);
        return this;
    }

    @Override
    public String toString() {
        return getClass().getName()
                + "[mqType=" + mqType
                + ", topic=" + topic
                + ", bizKey=" + bizKey
                + ", code=" + getCode()
                + "]: " + getMessage();
    }
}
