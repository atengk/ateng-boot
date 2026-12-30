package io.github.atengk.boot.redis.metrics;

import java.time.Duration;

/**
 * Redis 模块低基数指标记录 SPI
 * <p>
 * 用于隔离对 Micrometer 的可选依赖：缺类或关闭指标时自动退化为无开销 {@link #NOOP} 空实现；
 * 所有维度标签均严格限定为低基数枚举值，严禁传入动态业务键（Key）、租户 ID 或用户 ID 防止监控系统高基数爆炸。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
public interface RedisMetricsRecorder {

    /**
     * 零开销默认空实现
     */
    RedisMetricsRecorder NOOP = new RedisMetricsRecorder() {
    };

    /**
     * 记录分布式锁获取与持锁耗时
     *
     * @param mode         锁模式（reentrant / fair / read / write / fenced / spin）
     * @param outcome      结果（acquired / timeout / fallback / error）
     * @param slow         是否命中慢锁告警阈值
     * @param holdDuration 持锁耗时（可为 null）
     */
    default void recordLock(String mode, String outcome, boolean slow, Duration holdDuration) {
    }

    /**
     * 记录分布式防重幂等执行结果
     *
     * @param outcome 结果（acquired / duplicate_trying / duplicate_success / replayed / skipped / error）
     */
    default void recordIdempotent(String outcome) {
    }

    /**
     * 记录分布式信号量许可获取结果
     *
     * @param mode    模式（expirable / classic）
     * @param outcome 结果（acquired / timeout / fallback / error）
     */
    default void recordSemaphore(String mode, String outcome) {
    }

    /**
     * 记录分布式限流判定结果
     *
     * @param outcome 结果（allowed / rejected / fallback / error）
     */
    default void recordRateLimit(String outcome) {
    }

    /**
     * 记录缓存读写与命中情况（仅低基数维度，不记录动态 Key）
     *
     * @param tier   缓存层级（l1 / l2 / template / broadcast）
     * @param result 命中结果（hit / miss / null_hit / evict / clear / fallback / error）
     */
    default void recordCache(String tier, String result) {
    }

    /**
     * 记录布隆过滤器操作与容量预警
     *
     * @param action 动作（add / contains / warn / rebuild）
     * @param result 结果（hit / miss / triggered / success / error）
     */
    default void recordBloom(String action, String result) {
    }

    /**
     * 记录延时队列投递、消费、重试、取消与死信流转
     *
     * @param event 事件（offer / consume_success / retry / cancelled / dlq / replay / error）
     */
    default void recordDelayQueue(String event) {
    }

    /**
     * 记录 Stream 消息流生产、消费、重试、PEL 认领与死信流转
     *
     * @param event 事件（send / consume_success / retry / claim / poison_dlq / dlq / replay / error）
     */
    default void recordStream(String event) {
    }

    /**
     * 记录 Pub/Sub 广播发布与消费
     *
     * @param event 事件（publish / receive / self_ignored / error）
     */
    default void recordPubSub(String event) {
    }
}
