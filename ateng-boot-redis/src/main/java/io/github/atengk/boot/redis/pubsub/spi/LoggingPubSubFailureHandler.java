package io.github.atengk.boot.redis.pubsub.spi;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 默认 Redis Pub/Sub 消费失败日志记录处理器
 *
 * @author Ateng
 * @since 2026-12-26
 */
public class LoggingPubSubFailureHandler implements PubSubFailureHandler {

    private static final Logger log = LoggerFactory.getLogger(LoggingPubSubFailureHandler.class);

    @Override
    public void onFailure(String channel, String pattern, byte[] body, Throwable cause) {
        int bodySize = body != null ? body.length : 0;
        log.error("Redis Pub/Sub 广播消息消费异常: channel={}, pattern={}, bodyBytes={}, error={}",
                channel, pattern, bodySize, cause != null ? cause.getMessage() : "Unknown", cause);
    }
}
