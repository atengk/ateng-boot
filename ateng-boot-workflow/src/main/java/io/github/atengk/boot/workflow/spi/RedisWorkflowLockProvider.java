package io.github.atengk.boot.workflow.spi;

import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.workflow.exception.WorkflowException;
import io.github.atengk.boot.workflow.exception.WorkflowResultCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.util.Collections;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * 基于 Redis 单键 Lua 脚本的分布式流程实例短锁实现
 * <p>
 * 加锁采用 {@code SET NX PX} 保证原子性并绑定随机属主令牌，解锁采用 {@code GET == ownerToken -> DEL}
 * Lua 脚本严格防止租约到期后的误删他人锁风险。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class RedisWorkflowLockProvider implements WorkflowLockProvider {

    private static final Logger log = LoggerFactory.getLogger(RedisWorkflowLockProvider.class);
    private static final String DEFAULT_KEY_PREFIX = "ateng:wf:lock:";
    private static final long RETRY_SLEEP_MILLIS = 25L;

    private static final DefaultRedisScript<Long> LOCK_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('set', KEYS[1], ARGV[1], 'NX', 'PX', ARGV[2]) then return 1 end return 0",
            Long.class
    );

    private static final DefaultRedisScript<Long> UNLOCK_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) end return 0",
            Long.class
    );

    private final StringRedisTemplate redisTemplate;
    private final String keyPrefix;

    /**
     * 使用默认键前缀构造 Redis 分布式短锁提供者
     *
     * @param redisTemplate Spring StringRedisTemplate
     */
    public RedisWorkflowLockProvider(StringRedisTemplate redisTemplate) {
        this(redisTemplate, DEFAULT_KEY_PREFIX);
    }

    /**
     * 使用自定义键前缀构造 Redis 分布式短锁提供者
     *
     * @param redisTemplate Spring StringRedisTemplate
     * @param keyPrefix     分布式锁键前缀
     */
    public RedisWorkflowLockProvider(StringRedisTemplate redisTemplate, String keyPrefix) {
        this.redisTemplate = Objects.requireNonNull(redisTemplate, "redisTemplate 不能为空");
        this.keyPrefix = StringUtils.hasText(keyPrefix) ? keyPrefix.trim() : DEFAULT_KEY_PREFIX;
    }

    @Override
    public WorkflowLockHandle tryLock(String tenantId, Long instanceId, Duration waitTimeout, Duration leaseTime) {
        Objects.requireNonNull(instanceId, "instanceId 不能为空");
        String safeTenant = StringUtils.hasText(tenantId) ? tenantId.trim() : "_";
        String lockKey = keyPrefix + safeTenant + ":" + instanceId;
        String ownerToken = IdUtil.fastSimpleUUID();
        long waitMillis = waitTimeout == null ? 0L : Math.max(0L, waitTimeout.toMillis());
        long leaseMillis = (leaseTime == null || leaseTime.isNegative() || leaseTime.isZero())
                ? 30_000L
                : Math.max(1L, leaseTime.toMillis());
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(waitMillis);

        while (true) {
            try {
                Long acquired = redisTemplate.execute(
                        LOCK_SCRIPT,
                        Collections.singletonList(lockKey),
                        ownerToken,
                        String.valueOf(leaseMillis)
                );
                if (Long.valueOf(1L).equals(acquired)) {
                    return new WorkflowLockHandle(lockKey, ownerToken, -1);
                }
            } catch (RuntimeException ex) {
                throw new WorkflowException(WorkflowResultCode.LOCK_ACQUIRE_FAILED,
                        "获取 Redis 流程实例并发锁失败: instanceId=" + instanceId, ex);
            }

            long remainingNanos = deadlineNanos - System.nanoTime();
            if (remainingNanos <= 0L) {
                throw new WorkflowException(WorkflowResultCode.LOCK_ACQUIRE_FAILED,
                        "获取 Redis 流程实例并发锁超时: instanceId=" + instanceId);
            }
            long sleepMillis = Math.min(RETRY_SLEEP_MILLIS, Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remainingNanos)));
            try {
                Thread.sleep(sleepMillis);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new WorkflowException(WorkflowResultCode.LOCK_ACQUIRE_FAILED,
                        "等待 Redis 流程实例并发锁被中断: instanceId=" + instanceId, ex);
            }
        }
    }

    @Override
    public void unlock(WorkflowLockHandle handle) {
        if (handle == null || !StringUtils.hasText(handle.getLockKey()) || !StringUtils.hasText(handle.getOwnerToken())) {
            return;
        }
        try {
            redisTemplate.execute(
                    UNLOCK_SCRIPT,
                    Collections.singletonList(handle.getLockKey()),
                    handle.getOwnerToken()
            );
        } catch (RuntimeException ex) {
            // 释放锁异常仅记警告日志，避免掩盖主事务已抛出的业务异常
            log.warn("释放 Redis 工作流实例并发锁失败: lockKey={}", handle.getLockKey(), ex);
        }
    }
}
