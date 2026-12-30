package io.github.atengk.boot.redis.pubsub;

import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.listener.Topic;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 动态 Redis Pub/Sub 订阅句柄
 * <p>
 * 实现 {@link AutoCloseable} 契约，支持编程式动态订阅后按句柄幂等精确注销（含函数式 Lambda 订阅），
 * 彻底消除动态订阅无法精准退订导致的监听器内存泄漏。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
public final class SubscriptionHandle implements AutoCloseable {

    private final Topic topic;
    private final MessageListener listener;
    private final Runnable unsubscribeAction;
    private final AtomicBoolean active = new AtomicBoolean(true);

    public SubscriptionHandle(Topic topic, MessageListener listener, Runnable unsubscribeAction) {
        this.topic = Objects.requireNonNull(topic, "topic must not be null");
        this.listener = Objects.requireNonNull(listener, "listener must not be null");
        this.unsubscribeAction = Objects.requireNonNull(unsubscribeAction, "unsubscribeAction must not be null");
    }

    /**
     * 幂等取消当前订阅（多次调用仅首次生效）
     */
    public void unsubscribe() {
        if (active.compareAndSet(true, false)) {
            unsubscribeAction.run();
        }
    }

    /**
     * 释放订阅句柄（委托 {@link #unsubscribe()}，免受检异常）
     */
    @Override
    public void close() {
        unsubscribe();
    }

    /**
     * 查询当前订阅是否仍处于活跃状态
     *
     * @return true 表示仍处于订阅中，false 表示已退订
     */
    public boolean isActive() {
        return active.get();
    }

    /**
     * 获取订阅的最终解析 Topic（包含生效的全局前缀规则）
     *
     * @return 订阅主题
     */
    public Topic getTopic() {
        return topic;
    }

    /**
     * 获取底层注册的 {@link MessageListener} 实例
     *
     * @return 底层监听器
     */
    public MessageListener getListener() {
        return listener;
    }
}
