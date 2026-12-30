package io.github.atengk.boot.redis.lock.util;

import io.github.atengk.boot.redis.lock.enums.LockMode;
import io.github.atengk.boot.redis.lock.template.DistributedLockTemplate;
import io.github.atengk.boot.redis.lock.template.FencedLockFunction;
import io.github.atengk.boot.redis.lock.template.LockAction;
import io.github.atengk.boot.redis.lock.template.LockSupplier;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * 生产级编程式分布式锁静态操作门面
 * 底层统一委托 {@link DistributedLockTemplate}，支持在静态上下文或无需依赖注入的场景下一键安全加锁与状态运维
 *
 * @author Ateng
 * @since 2026-10-16
 */
public final class RedisLockUtil {

    private static volatile DistributedLockTemplate lockTemplate;

    private RedisLockUtil() {
    }

    /**
     * 初始化模板单例（由自动装配生命周期调用）
     *
     * @param template 分布式锁模板
     */
    public static void init(DistributedLockTemplate template) {
        RedisLockUtil.lockTemplate = template;
    }

    /**
     * 清理并解绑静态门面模板引用（由容器销毁期对称调用）
     */
    public static void reset() {
        RedisLockUtil.lockTemplate = null;
    }

    private static DistributedLockTemplate getTemplate() {
        DistributedLockTemplate template = lockTemplate;
        if (template == null) {
            throw new IllegalStateException("DistributedLockTemplate尚未初始化，请确保应用已启用分布式锁自动装配");
        }
        return template;
    }

    public static <T, E extends Throwable> T execute(String key, LockSupplier<T, E> supplier) throws E {
        return getTemplate().execute(key, supplier);
    }

    public static <E extends Throwable> void execute(String key, LockAction<E> action) throws E {
        getTemplate().execute(key, action);
    }

    public static <T, E extends Throwable> T execute(String key, LockSupplier<T, E> supplier, LockSupplier<T, E> fallback) throws E {
        return getTemplate().execute(key, supplier, fallback);
    }

    public static <E extends Throwable> void execute(String key, LockAction<E> action, LockAction<E> fallback) throws E {
        getTemplate().execute(key, action, fallback);
    }

    public static <T, E extends Throwable> T execute(String key, LockMode mode, long waitTime, long leaseTime,
                                                     TimeUnit timeUnit, LockSupplier<T, E> supplier) throws E {
        return getTemplate().execute(key, mode, waitTime, leaseTime, timeUnit, supplier);
    }

    public static <T, E extends Throwable> T execute(String key, LockMode mode, Duration waitTime, Duration leaseTime,
                                                     LockSupplier<T, E> supplier) throws E {
        return getTemplate().execute(key, mode, waitTime, leaseTime, supplier);
    }

    public static <E extends Throwable> void execute(String key, LockMode mode, long waitTime, long leaseTime,
                                                     TimeUnit timeUnit, LockAction<E> action) throws E {
        getTemplate().execute(key, mode, waitTime, leaseTime, timeUnit, action);
    }

    public static <E extends Throwable> void execute(String key, LockMode mode, Duration waitTime, Duration leaseTime,
                                                     LockAction<E> action) throws E {
        getTemplate().execute(key, mode, waitTime, leaseTime, action);
    }

    public static <T, E extends Throwable> T execute(List<String> keys, LockMode mode, long waitTime, long leaseTime,
                                                     TimeUnit timeUnit, LockSupplier<T, E> supplier) throws E {
        return getTemplate().execute(keys, mode, waitTime, leaseTime, timeUnit, supplier);
    }

    public static <T, E extends Throwable> T execute(List<String> keys, LockMode mode, Duration waitTime, Duration leaseTime,
                                                     LockSupplier<T, E> supplier) throws E {
        return getTemplate().execute(keys, mode, waitTime, leaseTime, supplier);
    }

    public static <T, E extends Throwable> T execute(List<String> keys, LockMode mode, Duration waitTime, Duration leaseTime,
                                                     LockSupplier<T, E> supplier, LockSupplier<T, E> fallback) throws E {
        return getTemplate().execute(keys, mode, waitTime, leaseTime, supplier, fallback);
    }

    public static <E extends Throwable> void execute(List<String> keys, LockMode mode, long waitTime, long leaseTime,
                                                     TimeUnit timeUnit, LockAction<E> action) throws E {
        getTemplate().execute(keys, mode, waitTime, leaseTime, timeUnit, action);
    }

    public static <E extends Throwable> void execute(List<String> keys, LockMode mode, Duration waitTime, Duration leaseTime,
                                                     LockAction<E> action) throws E {
        getTemplate().execute(keys, mode, waitTime, leaseTime, action);
    }

    /**
     * 栅栏锁受管执行，向闭包传递单调递增 Fencing Token
     */
    public static <T, E extends Throwable> T executeFenced(String key, FencedLockFunction<T, E> function) throws E {
        return getTemplate().executeFenced(key, function);
    }

    /**
     * 栅栏锁自定义超时与降级受管执行
     */
    public static <T, E extends Throwable> T executeFenced(String key, Duration waitTime, Duration leaseTime,
                                                           FencedLockFunction<T, E> function,
                                                           LockSupplier<T, E> fallback) throws E {
        return getTemplate().executeFenced(key, waitTime, leaseTime, function, fallback);
    }

    public static <E extends Throwable> boolean tryExecute(String key, LockAction<E> action) throws E {
        return getTemplate().tryExecute(key, action);
    }

    public static <E extends Throwable> boolean tryExecute(String key, long waitTime, TimeUnit timeUnit, LockAction<E> action) throws E {
        return getTemplate().tryExecute(key, waitTime, timeUnit, action);
    }

    public static <E extends Throwable> boolean tryExecute(String key, Duration waitTime, LockAction<E> action) throws E {
        return getTemplate().tryExecute(key, waitTime, action);
    }

    public static <E extends Throwable> boolean tryExecute(List<String> keys, LockMode mode, long waitTime, long leaseTime,
                                                           TimeUnit timeUnit, LockAction<E> action) throws E {
        return getTemplate().tryExecute(keys, mode, waitTime, leaseTime, timeUnit, action);
    }

    public static <E extends Throwable> boolean tryExecute(List<String> keys, LockMode mode, Duration waitTime, Duration leaseTime,
                                                           LockAction<E> action) throws E {
        return getTemplate().tryExecute(keys, mode, waitTime, leaseTime, action);
    }

    /**
     * 带返回值的非阻塞试探加锁执行
     */
    public static <T, E extends Throwable> Optional<T> tryExecute(String key, LockSupplier<T, E> supplier) throws E {
        return getTemplate().tryExecute(key, supplier);
    }

    /**
     * 带返回值的自定义超时试探加锁执行
     */
    public static <T, E extends Throwable> Optional<T> tryExecute(String key, Duration waitTime, LockSupplier<T, E> supplier) throws E {
        return getTemplate().tryExecute(key, waitTime, supplier);
    }

    /**
     * 查询指定锁键是否已被持有
     */
    public static boolean isLocked(String key) {
        return getTemplate().isLocked(key);
    }

    /**
     * 查询当前线程是否持有指定锁键
     */
    public static boolean isHeldByCurrentThread(String key) {
        return getTemplate().isHeldByCurrentThread(key);
    }

    /**
     * 查询指定锁键剩余存活租约时长
     */
    public static Duration remainTimeToLive(String key) {
        return getTemplate().remainTimeToLive(key);
    }

    /**
     * 运维紧急强拆指定锁键
     */
    public static boolean forceUnlock(String key) {
        return getTemplate().forceUnlock(key);
    }
}
