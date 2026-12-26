package io.github.atengk.boot.redis.pubsub.spi;

/**
 * Redis Pub/Sub 广播消息消费失败扩展处理 SPI
 * <p>
 * 当声明式 {@code @ChannelTopicListener} 或受管广播监听器在反序列化或业务消费阶段抛出异常时回调，
 * 供业务方接入自定义告警、指标或异常落库审计；默认实现为 {@link LoggingPubSubFailureHandler}。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
@FunctionalInterface
public interface PubSubFailureHandler {

    /**
     * 广播消息消费异常回调
     *
     * @param channel 实际投递的 Redis 频道名称（可能为 null）
     * @param pattern 匹配的通配模式名称（精确频道订阅时为 null）
     * @param body    原始消息字节载荷（可能为 null）
     * @param cause   导致消费失败的根因异常
     */
    void onFailure(String channel, String pattern, byte[] body, Throwable cause);
}
