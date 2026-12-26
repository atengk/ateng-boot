package io.github.atengk.boot.redis.semaphore;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.concurrent.ConcurrentLruCache;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.redis.metrics.RedisMetricsRecorder;
import io.github.atengk.boot.redis.properties.RedisProperties;
import io.github.atengk.boot.redis.semaphore.enums.SemaphoreMode;
import org.redisson.api.RFuture;
import org.redisson.api.RPermitExpirableSemaphore;
import org.redisson.api.RScript;
import org.redisson.api.RSemaphore;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.Assert;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * 生产级受管分布式信号量执行模板
 * <p>
 * 全面支持双模运行：
 * <ul>
 *     <li><b>租约型模式（{@link SemaphoreMode#EXPIRABLE}，默认）</b>：基于 Redisson {@link RPermitExpirableSemaphore}，
 *         每次获取分配唯一 {@code permitId} 并绑定租约时长，节点宕机或 OOM 强制退出后到期自动回收许可，彻底根治永久死锁；</li>
 *     <li><b>经典型模式（{@link SemaphoreMode#CLASSIC}）</b>：基于 Redisson {@link RSemaphore}，兼容传统配额调配与长期占用场景。</li>
 * </ul>
 * 内置有界初始化缓存减少热路径冗余 {@code trySetPermits} RTT（支持键过期自愈）、原子配额重置、增减配额、动态空闲 TTL 清理与低基数指标采集。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-27
 */
public class RedisSemaphoreTemplate {

    private static final Logger log = LoggerFactory.getLogger(RedisSemaphoreTemplate.class);
    private static final int INIT_CACHE_CAPACITY = 4096;
    private static final String CLASSIC_RESET_SCRIPT = "redis.call('SET', KEYS[1], ARGV[1]); return 1";

    private final RedissonClient redissonClient;
    private final RedisProperties redisProperties;
    private final RedisMetricsRecorder metricsRecorder;
    private final ConcurrentLruCache<String, Integer> initializedSemaphores = new ConcurrentLruCache<>(INIT_CACHE_CAPACITY);

    public RedisSemaphoreTemplate(RedissonClient redissonClient, RedisProperties redisProperties) {
        this(redissonClient, redisProperties, RedisMetricsRecorder.NOOP);
    }

    public RedisSemaphoreTemplate(RedissonClient redissonClient,
                                  RedisProperties redisProperties,
                                  RedisMetricsRecorder metricsRecorder) {
        Assert.notNull(redissonClient, "redissonClient must not be null");
        Assert.notNull(redisProperties, "redisProperties must not be null");
        this.redissonClient = redissonClient;
        this.redisProperties = redisProperties;
        this.metricsRecorder = metricsRecorder != null ? metricsRecorder : RedisMetricsRecorder.NOOP;
    }

    // ==================== 1. 带返回值受管执行闭包 ====================

    public <T, E extends Throwable> T execute(String name, int totalPermits, SemaphoreSupplier<T, E> supplier) throws E {
        return execute(name, totalPermits, 1, Duration.ZERO, null, null, null, supplier, null);
    }

    public <T, E extends Throwable> T execute(String name, int totalPermits, Duration waitTimeout,
                                              SemaphoreSupplier<T, E> supplier) throws E {
        return execute(name, totalPermits, 1, waitTimeout, null, null, null, supplier, null);
    }

    public <T, E extends Throwable> T execute(String name, int totalPermits, Duration waitTimeout,
                                              SemaphoreSupplier<T, E> supplier,
                                              SemaphoreSupplier<T, E> fallback) throws E {
        return execute(name, totalPermits, 1, waitTimeout, null, null, null, supplier, fallback);
    }

    public <T, E extends Throwable> T execute(String name, int totalPermits, int acquirePermits,
                                              Duration waitTimeout,
                                              SemaphoreSupplier<T, E> supplier) throws E {
        return execute(name, totalPermits, acquirePermits, waitTimeout, null, null, null, supplier, null);
    }

    public <T, E extends Throwable> T execute(String name, int totalPermits, int acquirePermits,
                                              Duration waitTimeout,
                                              SemaphoreSupplier<T, E> supplier,
                                              SemaphoreSupplier<T, E> fallback) throws E {
        return execute(name, totalPermits, acquirePermits, waitTimeout, null, null, null, supplier, fallback);
    }

    /**
     * 全参数带返回值受管信号量执行闭包（支持显式指定模式、租约时长与自定义超时文案）
     *
     * @param name           信号量名称
     * @param totalPermits   总许可证配额（必须大于 0）
     * @param acquirePermits 申请许可证数量（{@code 1 <= acquirePermits <= totalPermits}）
     * @param waitTimeout    最大等待时长（null、0 或负数表示非阻塞快速失败）
     * @param leaseTime      租约时长（仅 EXPIRABLE 模式生效；null 时继承全局 defaultLeaseTime）
     * @param mode           信号量模式（null 时继承全局 semaphore.mode，默认 EXPIRABLE）
     * @param message        自定义超时提示文案（可为 null）
     * @param supplier       受保护业务闭包
     * @param fallback       争用超时降级闭包（为 null 时抛出 429 业务异常）
     * @param <T>            返回值类型
     * @param <E>            业务异常类型
     * @return 业务计算结果或降级结果
     * @throws E 业务受控异常
     */
    public <T, E extends Throwable> T execute(String name, int totalPermits, int acquirePermits,
                                              Duration waitTimeout, Duration leaseTime,
                                              SemaphoreMode mode, String message,
                                              SemaphoreSupplier<T, E> supplier,
                                              SemaphoreSupplier<T, E> fallback) throws E {
        Assert.hasText(name, "semaphore name must not be blank");
        Assert.isTrue(totalPermits > 0, "totalPermits must be greater than 0");
        Assert.isTrue(acquirePermits > 0, "acquirePermits must be greater than 0");
        Assert.isTrue(acquirePermits <= totalPermits, "acquirePermits must not exceed totalPermits");
        Assert.notNull(supplier, "supplier must not be null");
        if (leaseTime != null) {
            Assert.isTrue(!leaseTime.isZero() && !leaseTime.isNegative(), "leaseTime must be positive");
        }

        SemaphoreMode effectiveMode = resolveMode(mode);
        if (effectiveMode == SemaphoreMode.EXPIRABLE) {
            return executeExpirable(name, totalPermits, acquirePermits, waitTimeout,
                    resolveLeaseTime(leaseTime), message, supplier, fallback);
        }
        return executeClassic(name, totalPermits, acquirePermits, waitTimeout, message, supplier, fallback);
    }

    // ==================== 2. 无返回值受管执行闭包 ====================

    public <E extends Throwable> void execute(String name, int totalPermits, SemaphoreAction<E> action) throws E {
        execute(name, totalPermits, 1, Duration.ZERO, action, null);
    }

    public <E extends Throwable> void execute(String name, int totalPermits, Duration waitTimeout,
                                              SemaphoreAction<E> action) throws E {
        execute(name, totalPermits, 1, waitTimeout, action, null);
    }

    public <E extends Throwable> void execute(String name, int totalPermits, Duration waitTimeout,
                                              SemaphoreAction<E> action,
                                              SemaphoreAction<E> fallback) throws E {
        execute(name, totalPermits, 1, waitTimeout, action, fallback);
    }

    public <E extends Throwable> void execute(String name, int totalPermits, int acquirePermits,
                                              Duration waitTimeout,
                                              SemaphoreAction<E> action) throws E {
        execute(name, totalPermits, acquirePermits, waitTimeout, action, null);
    }

    public <E extends Throwable> void execute(String name, int totalPermits, int acquirePermits,
                                              Duration waitTimeout,
                                              SemaphoreAction<E> action,
                                              SemaphoreAction<E> fallback) throws E {
        Assert.notNull(action, "action must not be null");
        execute(name, totalPermits, acquirePermits, waitTimeout, null, null, null, () -> {
            action.run();
            return null;
        }, fallback != null ? () -> {
            fallback.run();
            return null;
        } : null);
    }

    // ==================== 3. 租约型原语操作 (EXPIRABLE) ====================

    /**
     * 尝试获取单枚带租约的许可证，返回唯一 permitId（超时返回 null）
     */
    public String tryAcquireExpirable(String name, Duration waitTimeout, Duration leaseTime) {
        Assert.hasText(name, "semaphore name must not be blank");
        Duration effectiveLease = resolveLeaseTime(leaseTime);
        long waitMs = (waitTimeout == null || waitTimeout.isNegative()) ? 0L : waitTimeout.toMillis();
        try {
            RPermitExpirableSemaphore sem = getExpirableSemaphore(name);
            String permitId = sem.tryAcquire(waitMs, effectiveLease.toMillis(), TimeUnit.MILLISECONDS);
            if (permitId != null) {
                refreshIdleTtl(sem, formatSemaphoreKey(name));
            }
            return permitId;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "获取租约型分布式信号量线程被中断: name=" + name, e);
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "获取租约型分布式信号量底层异常: name=" + name + ", error=" + e.getMessage(), e);
        }
    }

    /**
     * 按 permitId 精准释放单枚租约许可证（幂等安全，已过期时返回 false 不抛错）
     */
    public boolean releaseExpirable(String name, String permitId) {
        Assert.hasText(name, "semaphore name must not be blank");
        Assert.hasText(permitId, "permitId must not be blank");
        try {
            return getExpirableSemaphore(name).tryRelease(permitId);
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "释放租约型分布式信号量底层异常: name=" + name + ", error=" + e.getMessage(), e);
        }
    }

    /**
     * 查询租约型信号量当前已被占用的许可证数量
     */
    public int acquiredPermits(String name) {
        Assert.hasText(name, "semaphore name must not be blank");
        try {
            return getExpirableSemaphore(name).acquiredPermits();
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "查询分布式信号量已占配额底层异常: name=" + name + ", error=" + e.getMessage(), e);
        }
    }

    /**
     * 获取底层原生租约型 RPermitExpirableSemaphore 句柄
     */
    public RPermitExpirableSemaphore getExpirableSemaphore(String name) {
        Assert.hasText(name, "semaphore name must not be blank");
        return redissonClient.getPermitExpirableSemaphore(formatSemaphoreKey(name));
    }

    // ==================== 4. 经典型原语操作 (CLASSIC) ====================

    public boolean tryAcquire(String name, int permits, Duration waitTimeout) {
        Assert.hasText(name, "semaphore name must not be blank");
        Assert.isTrue(permits > 0, "permits must be greater than 0");
        try {
            RSemaphore semaphore = getSemaphore(name);
            boolean acquired;
            if (waitTimeout == null || waitTimeout.isZero() || waitTimeout.isNegative()) {
                acquired = semaphore.tryAcquire(permits);
            } else {
                acquired = semaphore.tryAcquire(permits, waitTimeout);
            }
            if (acquired) {
                refreshIdleTtl(semaphore, formatSemaphoreKey(name));
            }
            return acquired;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "获取分布式信号量线程被中断: name=" + name, e);
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "获取分布式信号量底层异常: name=" + name + ", error=" + e.getMessage(), e);
        }
    }

    public boolean tryAcquire(String name, int permits) {
        return tryAcquire(name, permits, Duration.ZERO);
    }

    public boolean tryAcquire(String name, Duration waitTimeout) {
        return tryAcquire(name, 1, waitTimeout);
    }

    public boolean tryAcquire(String name) {
        return tryAcquire(name, 1, Duration.ZERO);
    }

    public void release(String name, int permits) {
        Assert.hasText(name, "semaphore name must not be blank");
        Assert.isTrue(permits > 0, "permits must be greater than 0");
        try {
            getSemaphore(name).release(permits);
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "释放分布式信号量底层异常: name=" + name + ", error=" + e.getMessage(), e);
        }
    }

    public void release(String name) {
        release(name, 1);
    }

    /**
     * 排空经典型信号量当前所有剩余可用许可证
     *
     * @param name 信号量名称
     * @return 被排空的许可证数量
     */
    public int drainPermits(String name) {
        Assert.hasText(name, "semaphore name must not be blank");
        try {
            return getSemaphore(name).drainPermits();
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "排空分布式信号量配额底层异常: name=" + name + ", error=" + e.getMessage(), e);
        }
    }

    // ==================== 5. 模式感知配额运维门面 ====================

    public boolean trySetPermits(String name, int totalPermits) {
        return trySetPermits(name, totalPermits, resolveMode(null));
    }

    public boolean trySetPermits(String name, int totalPermits, SemaphoreMode mode) {
        Assert.hasText(name, "semaphore name must not be blank");
        Assert.isTrue(totalPermits > 0, "totalPermits must be greater than 0");
        SemaphoreMode effectiveMode = resolveMode(mode);
        String key = formatSemaphoreKey(name);
        try {
            boolean ok;
            if (effectiveMode == SemaphoreMode.EXPIRABLE) {
                RPermitExpirableSemaphore sem = redissonClient.getPermitExpirableSemaphore(key);
                ok = sem.trySetPermits(totalPermits);
                if (ok) {
                    refreshIdleTtl(sem, key);
                }
            } else {
                RSemaphore sem = redissonClient.getSemaphore(key);
                ok = sem.trySetPermits(totalPermits);
                if (ok) {
                    refreshIdleTtl(sem, key);
                }
            }
            initializedSemaphores.put(cacheKey(effectiveMode, key), totalPermits);
            return ok;
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "初始化分布式信号量配额底层异常: name=" + name + ", error=" + e.getMessage(), e);
        }
    }

    /**
     * 动态增减信号量许可证配额（支持正数扩容与负数缩容，禁止传入 0）
     */
    public void addPermits(String name, int permits) {
        addPermits(name, permits, resolveMode(null));
    }

    public void addPermits(String name, int permits, SemaphoreMode mode) {
        Assert.hasText(name, "semaphore name must not be blank");
        Assert.isTrue(permits != 0, "permits must not be 0");
        SemaphoreMode effectiveMode = resolveMode(mode);
        try {
            if (effectiveMode == SemaphoreMode.EXPIRABLE) {
                getExpirableSemaphore(name).addPermits(permits);
            } else {
                getSemaphore(name).addPermits(permits);
            }
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "调整分布式信号量配额底层异常: name=" + name + ", error=" + e.getMessage(), e);
        }
    }

    /**
     * 显式扣减信号量配额（语义化缩容入口，底层委托 {@code addPermits(name, -permits)}）
     */
    public void reducePermits(String name, int permits) {
        reducePermits(name, permits, resolveMode(null));
    }

    public void reducePermits(String name, int permits, SemaphoreMode mode) {
        Assert.isTrue(permits > 0, "permits to reduce must be greater than 0");
        addPermits(name, -permits, mode);
    }

    /**
     * 原子重置信号量配额（消除历史 delete + trySetPermits 竞态窗口）
     */
    public boolean resetPermits(String name, int totalPermits) {
        return resetPermits(name, totalPermits, resolveMode(null));
    }

    public boolean resetPermits(String name, int totalPermits, SemaphoreMode mode) {
        Assert.hasText(name, "semaphore name must not be blank");
        Assert.isTrue(totalPermits > 0, "totalPermits must be greater than 0");
        SemaphoreMode effectiveMode = resolveMode(mode);
        String key = formatSemaphoreKey(name);
        try {
            if (effectiveMode == SemaphoreMode.EXPIRABLE) {
                RPermitExpirableSemaphore sem = redissonClient.getPermitExpirableSemaphore(key);
                sem.setPermits(totalPermits);
                refreshIdleTtl(sem, key);
            } else {
                // Classic RSemaphore 无原生 setPermits，采用单命令原子 SET 消除 delete 竞态间隙
                redissonClient.getScript(StringCodec.INSTANCE).eval(
                        RScript.Mode.READ_WRITE,
                        CLASSIC_RESET_SCRIPT,
                        RScript.ReturnType.INTEGER,
                        Collections.singletonList(key),
                        String.valueOf(totalPermits)
                );
                refreshIdleTtl(redissonClient.getSemaphore(key), key);
            }
            initializedSemaphores.put(cacheKey(effectiveMode, key), totalPermits);
            return true;
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "重置分布式信号量配额底层异常: name=" + name + ", error=" + e.getMessage(), e);
        }
    }

    public int availablePermits(String name) {
        return availablePermits(name, resolveMode(null));
    }

    public int availablePermits(String name, SemaphoreMode mode) {
        Assert.hasText(name, "semaphore name must not be blank");
        SemaphoreMode effectiveMode = resolveMode(mode);
        try {
            if (effectiveMode == SemaphoreMode.EXPIRABLE) {
                return getExpirableSemaphore(name).availablePermits();
            }
            return getSemaphore(name).availablePermits();
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "查询分布式信号量可用配额底层异常: name=" + name + ", error=" + e.getMessage(), e);
        }
    }

    public boolean delete(String name) {
        return delete(name, resolveMode(null));
    }

    public boolean delete(String name, SemaphoreMode mode) {
        Assert.hasText(name, "semaphore name must not be blank");
        SemaphoreMode effectiveMode = resolveMode(mode);
        String key = formatSemaphoreKey(name);
        initializedSemaphores.remove(cacheKey(effectiveMode, key));
        try {
            if (effectiveMode == SemaphoreMode.EXPIRABLE) {
                return redissonClient.getPermitExpirableSemaphore(key).delete();
            }
            return redissonClient.getSemaphore(key).delete();
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "删除分布式信号量底层异常: name=" + name + ", error=" + e.getMessage(), e);
        }
    }

    public RSemaphore getSemaphore(String name) {
        Assert.hasText(name, "semaphore name must not be blank");
        return redissonClient.getSemaphore(formatSemaphoreKey(name));
    }

    // ==================== 6. 内部双模核心实现 ====================

    private <T, E extends Throwable> T executeExpirable(String name, int totalPermits, int acquirePermits,
                                                        Duration waitTimeout, Duration leaseTime, String message,
                                                        SemaphoreSupplier<T, E> supplier,
                                                        SemaphoreSupplier<T, E> fallback) throws E {
        String key = formatSemaphoreKey(name);
        String initCacheKey = cacheKey(SemaphoreMode.EXPIRABLE, key);
        RPermitExpirableSemaphore sem = redissonClient.getPermitExpirableSemaphore(key);
        String modeTag = SemaphoreMode.EXPIRABLE.name().toLowerCase(Locale.ROOT);
        long waitMs = (waitTimeout == null || waitTimeout.isNegative()) ? 0L : waitTimeout.toMillis();
        long leaseMs = Math.max(1L, leaseTime.toMillis());

        List<String> permitIds;
        try {
            if (initializedSemaphores.get(initCacheKey) == null) {
                sem.trySetPermits(totalPermits);
                initializedSemaphores.put(initCacheKey, totalPermits);
                refreshIdleTtl(sem, key);
            }
            permitIds = acquireExpirablePermits(sem, acquirePermits, waitMs, leaseMs);
            // 若键因 idleTtl 过期被驱逐，自愈重建后重试一次
            if (CollectionUtils.isEmpty(permitIds) && !sem.isExists()) {
                sem.trySetPermits(totalPermits);
                initializedSemaphores.put(initCacheKey, totalPermits);
                refreshIdleTtl(sem, key);
                permitIds = acquireExpirablePermits(sem, acquirePermits, waitMs, leaseMs);
            }
            if (!CollectionUtils.isEmpty(permitIds)) {
                refreshIdleTtl(sem, key);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            metricsRecorder.recordSemaphore(modeTag, "error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "获取分布式信号量线程被中断: name=" + name, e);
        } catch (Exception e) {
            metricsRecorder.recordSemaphore(modeTag, "error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "获取分布式信号量底层异常: name=" + name + ", error=" + e.getMessage(), e);
        }

        if (CollectionUtils.isEmpty(permitIds)) {
            log.warn("[RedisSemaphore] 获取租约型信号量许可证超时: name={}, totalPermits={}, acquirePermits={}, waitTimeout={}",
                    name, totalPermits, acquirePermits, waitTimeout);
            if (fallback != null) {
                metricsRecorder.recordSemaphore(modeTag, "fallback");
                return fallback.get();
            }
            metricsRecorder.recordSemaphore(modeTag, "timeout");
            String errorMsg = StringUtils.hasText(message) ? message : "当前系统并发过高，获取信号量许可证超时: " + name;
            throw new BusinessException(CommonResultCode.TOO_MANY_REQUESTS, errorMsg);
        }

        metricsRecorder.recordSemaphore(modeTag, "acquired");
        try {
            return supplier.get();
        } finally {
            releaseExpirableSafely(sem, name, permitIds);
        }
    }

    private List<String> acquireExpirablePermits(RPermitExpirableSemaphore sem, int acquirePermits,
                                                 long waitMs, long leaseMs) throws InterruptedException {
        if (acquirePermits == 1) {
            String permitId = sem.tryAcquire(waitMs, leaseMs, TimeUnit.MILLISECONDS);
            return permitId != null ? Collections.singletonList(permitId) : Collections.emptyList();
        }
        List<String> ids = sem.tryAcquire(acquirePermits, waitMs, leaseMs, TimeUnit.MILLISECONDS);
        return ids != null ? ids : Collections.emptyList();
    }

    private void releaseExpirableSafely(RPermitExpirableSemaphore sem, String name, List<String> permitIds) {
        if (permitIds.size() == 1) {
            String permitId = permitIds.get(0);
            try {
                boolean released = sem.tryRelease(permitId);
                if (!released) {
                    log.warn("[RedisSemaphore] 租约型信号量许可证释放未命中（可能租约已提前到期自动回收）: name={}, permitId={}",
                            name, permitId);
                }
            } catch (Exception e) {
                log.error("[RedisSemaphore] 释放租约型信号量许可证异常: name={}, permitId={}", name, permitId, e);
            }
            return;
        }
        try {
            int released = sem.tryRelease(permitIds);
            if (released < permitIds.size()) {
                log.warn("[RedisSemaphore] 批量释放租约型信号量部分许可已提前到期回收: name={}, expected={}, released={}",
                        name, permitIds.size(), released);
            }
        } catch (Exception e) {
            // 批量释放失败时逐个隔离释放兜底
            for (String permitId : permitIds) {
                try {
                    sem.tryRelease(permitId);
                } catch (Exception subEx) {
                    log.error("[RedisSemaphore] 逐个兜底释放租约型许可证异常: name={}, permitId={}", name, permitId, subEx);
                }
            }
        }
    }

    private <T, E extends Throwable> T executeClassic(String name, int totalPermits, int acquirePermits,
                                                      Duration waitTimeout, String message,
                                                      SemaphoreSupplier<T, E> supplier,
                                                      SemaphoreSupplier<T, E> fallback) throws E {
        String key = formatSemaphoreKey(name);
        String initCacheKey = cacheKey(SemaphoreMode.CLASSIC, key);
        RSemaphore semaphore = redissonClient.getSemaphore(key);
        String modeTag = SemaphoreMode.CLASSIC.name().toLowerCase(Locale.ROOT);

        boolean acquired;
        try {
            if (initializedSemaphores.get(initCacheKey) == null) {
                semaphore.trySetPermits(totalPermits);
                initializedSemaphores.put(initCacheKey, totalPermits);
                refreshIdleTtl(semaphore, key);
            }
            acquired = acquireClassicPermits(semaphore, acquirePermits, waitTimeout);
            if (!acquired && !semaphore.isExists()) {
                semaphore.trySetPermits(totalPermits);
                initializedSemaphores.put(initCacheKey, totalPermits);
                refreshIdleTtl(semaphore, key);
                acquired = acquireClassicPermits(semaphore, acquirePermits, waitTimeout);
            }
            if (acquired) {
                refreshIdleTtl(semaphore, key);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            metricsRecorder.recordSemaphore(modeTag, "error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "获取分布式信号量线程被中断: name=" + name, e);
        } catch (Exception e) {
            metricsRecorder.recordSemaphore(modeTag, "error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "获取分布式信号量底层异常: name=" + name + ", error=" + e.getMessage(), e);
        }

        if (!acquired) {
            log.warn("[RedisSemaphore] 获取信号量许可证超时: name={}, totalPermits={}, acquirePermits={}, waitTimeout={}",
                    name, totalPermits, acquirePermits, waitTimeout);
            if (fallback != null) {
                metricsRecorder.recordSemaphore(modeTag, "fallback");
                return fallback.get();
            }
            metricsRecorder.recordSemaphore(modeTag, "timeout");
            String errorMsg = StringUtils.hasText(message) ? message : "当前系统并发过高，获取信号量许可证超时: " + name;
            throw new BusinessException(CommonResultCode.TOO_MANY_REQUESTS, errorMsg);
        }

        metricsRecorder.recordSemaphore(modeTag, "acquired");
        try {
            return supplier.get();
        } finally {
            try {
                semaphore.release(acquirePermits);
            } catch (Exception e) {
                log.error("[RedisSemaphore] 释放信号量许可证异常: name={}, permits={}", name, acquirePermits, e);
            }
        }
    }

    private boolean acquireClassicPermits(RSemaphore semaphore, int acquirePermits, Duration waitTimeout)
            throws InterruptedException {
        if (waitTimeout == null || waitTimeout.isZero() || waitTimeout.isNegative()) {
            return semaphore.tryAcquire(acquirePermits);
        }
        return semaphore.tryAcquire(acquirePermits, waitTimeout);
    }

    private void refreshIdleTtl(org.redisson.api.RExpirable expirable, String key) {
        Duration idleTtl = (redisProperties.getSemaphore() != null)
                ? redisProperties.getSemaphore().getIdleTtl()
                : Duration.ofHours(24);
        if (idleTtl == null || idleTtl.isZero() || idleTtl.isNegative()) {
            return;
        }
        try {
            RFuture<Boolean> future = expirable.expireAsync(idleTtl);
            if (future != null) {
                future.whenComplete((res, ex) -> {
                    if (ex != null) {
                        log.debug("[RedisSemaphore] 异步刷新信号量空闲 TTL 失败: key={}, error={}", key, ex.getMessage());
                    }
                });
            }
        } catch (Exception ex) {
            log.debug("[RedisSemaphore] 触发异步刷新信号量空闲 TTL 失败: key={}, error={}", key, ex.getMessage());
        }
    }

    private SemaphoreMode resolveMode(SemaphoreMode explicitMode) {
        if (explicitMode != null) {
            return explicitMode;
        }
        if (redisProperties.getSemaphore() != null && redisProperties.getSemaphore().getMode() != null) {
            return redisProperties.getSemaphore().getMode();
        }
        return SemaphoreMode.EXPIRABLE;
    }

    private Duration resolveLeaseTime(Duration explicitLeaseTime) {
        if (explicitLeaseTime != null) {
            return explicitLeaseTime;
        }
        if (redisProperties.getSemaphore() != null && redisProperties.getSemaphore().getDefaultLeaseTime() != null) {
            return redisProperties.getSemaphore().getDefaultLeaseTime();
        }
        return Duration.ofSeconds(30);
    }

    private String formatSemaphoreKey(String name) {
        Assert.hasText(name, "semaphore name must not be blank");
        String prefix = redisProperties.getSemaphore() != null
                ? redisProperties.getSemaphore().getPrefix()
                : RedisProperties.SemaphoreProperties.DEFAULT_PREFIX;
        return redisProperties.buildKey(prefix, name.trim());
    }

    private static String cacheKey(SemaphoreMode mode, String fullKey) {
        return mode.name() + ":" + fullKey;
    }
}
