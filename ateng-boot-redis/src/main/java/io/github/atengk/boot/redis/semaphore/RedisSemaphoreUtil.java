package io.github.atengk.boot.redis.semaphore;

import io.github.atengk.boot.redis.semaphore.enums.SemaphoreMode;
import org.redisson.api.RPermitExpirableSemaphore;
import org.redisson.api.RSemaphore;
import org.springframework.util.Assert;

import java.time.Duration;

/**
 * 分布式信号量全局静态操作门面工具类
 * 静态委托给受管单例 {@link RedisSemaphoreTemplate}，提供无侵入快速调用与配额调配范式
 *
 * @author Ateng
 * @since 2026-10-27
 */
public final class RedisSemaphoreUtil {

    private static volatile RedisSemaphoreTemplate staticTemplate;

    private RedisSemaphoreUtil() {
    }

    /**
     * 容器初始化绑定受管模板实例
     *
     * @param template 受管信号量模板
     */
    public static void init(RedisSemaphoreTemplate template) {
        Assert.notNull(template, "RedisSemaphoreTemplate must not be null");
        staticTemplate = template;
    }

    /**
     * 容器销毁时对称复位静态门面引用
     */
    public static void reset() {
        staticTemplate = null;
    }

    public static <T, E extends Throwable> T execute(String name, int totalPermits, SemaphoreSupplier<T, E> supplier) throws E {
        return getTemplate().execute(name, totalPermits, supplier);
    }

    public static <T, E extends Throwable> T execute(String name, int totalPermits, Duration waitTimeout,
                                                     SemaphoreSupplier<T, E> supplier) throws E {
        return getTemplate().execute(name, totalPermits, waitTimeout, supplier);
    }

    public static <T, E extends Throwable> T execute(String name, int totalPermits, Duration waitTimeout,
                                                     SemaphoreSupplier<T, E> supplier,
                                                     SemaphoreSupplier<T, E> fallback) throws E {
        return getTemplate().execute(name, totalPermits, waitTimeout, supplier, fallback);
    }

    public static <T, E extends Throwable> T execute(String name, int totalPermits, int acquirePermits,
                                                     Duration waitTimeout,
                                                     SemaphoreSupplier<T, E> supplier) throws E {
        return getTemplate().execute(name, totalPermits, acquirePermits, waitTimeout, supplier);
    }

    public static <T, E extends Throwable> T execute(String name, int totalPermits, int acquirePermits,
                                                     Duration waitTimeout,
                                                     SemaphoreSupplier<T, E> supplier,
                                                     SemaphoreSupplier<T, E> fallback) throws E {
        return getTemplate().execute(name, totalPermits, acquirePermits, waitTimeout, supplier, fallback);
    }

    public static <T, E extends Throwable> T execute(String name, int totalPermits, int acquirePermits,
                                                     Duration waitTimeout, Duration leaseTime,
                                                     SemaphoreMode mode, String message,
                                                     SemaphoreSupplier<T, E> supplier,
                                                     SemaphoreSupplier<T, E> fallback) throws E {
        return getTemplate().execute(name, totalPermits, acquirePermits, waitTimeout, leaseTime, mode, message, supplier, fallback);
    }

    public static <E extends Throwable> void execute(String name, int totalPermits, SemaphoreAction<E> action) throws E {
        getTemplate().execute(name, totalPermits, action);
    }

    public static <E extends Throwable> void execute(String name, int totalPermits, Duration waitTimeout,
                                                     SemaphoreAction<E> action) throws E {
        getTemplate().execute(name, totalPermits, waitTimeout, action);
    }

    public static <E extends Throwable> void execute(String name, int totalPermits, Duration waitTimeout,
                                                     SemaphoreAction<E> action,
                                                     SemaphoreAction<E> fallback) throws E {
        getTemplate().execute(name, totalPermits, waitTimeout, action, fallback);
    }

    public static <E extends Throwable> void execute(String name, int totalPermits, int acquirePermits,
                                                     Duration waitTimeout,
                                                     SemaphoreAction<E> action) throws E {
        getTemplate().execute(name, totalPermits, acquirePermits, waitTimeout, action);
    }

    public static <E extends Throwable> void execute(String name, int totalPermits, int acquirePermits,
                                                     Duration waitTimeout,
                                                     SemaphoreAction<E> action,
                                                     SemaphoreAction<E> fallback) throws E {
        getTemplate().execute(name, totalPermits, acquirePermits, waitTimeout, action, fallback);
    }

    public static String tryAcquireExpirable(String name, Duration waitTimeout, Duration leaseTime) {
        return getTemplate().tryAcquireExpirable(name, waitTimeout, leaseTime);
    }

    public static boolean releaseExpirable(String name, String permitId) {
        return getTemplate().releaseExpirable(name, permitId);
    }

    public static int acquiredPermits(String name) {
        return getTemplate().acquiredPermits(name);
    }

    public static RPermitExpirableSemaphore getExpirableSemaphore(String name) {
        return getTemplate().getExpirableSemaphore(name);
    }

    public static boolean tryAcquire(String name, int permits, Duration waitTimeout) {
        return getTemplate().tryAcquire(name, permits, waitTimeout);
    }

    public static boolean tryAcquire(String name, int permits) {
        return getTemplate().tryAcquire(name, permits);
    }

    public static boolean tryAcquire(String name, Duration waitTimeout) {
        return getTemplate().tryAcquire(name, waitTimeout);
    }

    public static boolean tryAcquire(String name) {
        return getTemplate().tryAcquire(name);
    }

    public static void release(String name, int permits) {
        getTemplate().release(name, permits);
    }

    public static void release(String name) {
        getTemplate().release(name);
    }

    public static int drainPermits(String name) {
        return getTemplate().drainPermits(name);
    }

    public static boolean trySetPermits(String name, int totalPermits) {
        return getTemplate().trySetPermits(name, totalPermits);
    }

    public static boolean trySetPermits(String name, int totalPermits, SemaphoreMode mode) {
        return getTemplate().trySetPermits(name, totalPermits, mode);
    }

    public static void addPermits(String name, int permits) {
        getTemplate().addPermits(name, permits);
    }

    public static void addPermits(String name, int permits, SemaphoreMode mode) {
        getTemplate().addPermits(name, permits, mode);
    }

    public static void reducePermits(String name, int permits) {
        getTemplate().reducePermits(name, permits);
    }

    public static void reducePermits(String name, int permits, SemaphoreMode mode) {
        getTemplate().reducePermits(name, permits, mode);
    }

    public static boolean resetPermits(String name, int totalPermits) {
        return getTemplate().resetPermits(name, totalPermits);
    }

    public static boolean resetPermits(String name, int totalPermits, SemaphoreMode mode) {
        return getTemplate().resetPermits(name, totalPermits, mode);
    }

    public static int availablePermits(String name) {
        return getTemplate().availablePermits(name);
    }

    public static int availablePermits(String name, SemaphoreMode mode) {
        return getTemplate().availablePermits(name, mode);
    }

    public static boolean delete(String name) {
        return getTemplate().delete(name);
    }

    public static boolean delete(String name, SemaphoreMode mode) {
        return getTemplate().delete(name, mode);
    }

    public static RSemaphore getSemaphore(String name) {
        return getTemplate().getSemaphore(name);
    }

    private static RedisSemaphoreTemplate getTemplate() {
        RedisSemaphoreTemplate template = staticTemplate;
        Assert.state(template != null,
                "RedisSemaphoreUtil has not been initialized. Please ensure AtengRedisAutoConfiguration is loaded.");
        return template;
    }
}
