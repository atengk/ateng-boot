package io.github.atengk.boot.redis.idempotent;

import io.github.atengk.boot.redis.idempotent.enums.DuplicateStrategy;
import io.github.atengk.boot.redis.idempotent.enums.IdempotentStatus;
import org.springframework.util.Assert;

import java.time.Duration;

/**
 * 分布式防重幂等全局静态操作门面工具类
 * 静态委托给受管单例 {@link RedisIdempotentTemplate}，提供无侵入快速调用与状态运维范式
 *
 * @author Ateng
 * @since 2026-10-27
 */
public final class RedisIdempotentUtil {

    private static volatile RedisIdempotentTemplate staticTemplate;

    private RedisIdempotentUtil() {
    }

    /**
     * 容器初始化绑定受管模板实例
     *
     * @param template 受管幂等模板
     */
    public static void init(RedisIdempotentTemplate template) {
        Assert.notNull(template, "RedisIdempotentTemplate must not be null");
        staticTemplate = template;
    }

    /**
     * 容器销毁时对称复位静态门面引用
     */
    public static void reset() {
        staticTemplate = null;
    }

    public static <T, E extends Throwable> T execute(String key, IdempotentSupplier<T, E> supplier) throws E {
        return getTemplate().execute(key, supplier);
    }

    public static <T, E extends Throwable> T execute(String key, Duration ttl, IdempotentSupplier<T, E> supplier) throws E {
        return getTemplate().execute(key, ttl, supplier);
    }

    public static <T, E extends Throwable> T execute(String key, Duration ttl, boolean deleteOnFailure,
                                                     IdempotentSupplier<T, E> supplier) throws E {
        return getTemplate().execute(key, ttl, deleteOnFailure, supplier);
    }

    public static <T, E extends Throwable> T execute(String key, Duration ttl, boolean deleteOnFailure,
                                                     String message, IdempotentSupplier<T, E> supplier) throws E {
        return getTemplate().execute(key, ttl, deleteOnFailure, message, supplier);
    }

    public static <T, E extends Throwable> T execute(String prefix, String key, Duration ttl,
                                                     boolean deleteOnFailure, String message,
                                                     IdempotentSupplier<T, E> supplier) throws E {
        return getTemplate().execute(prefix, key, ttl, deleteOnFailure, message, supplier);
    }

    /**
     * 全参数带两阶段 TTL 与重复策略的幂等执行闭包
     */
    public static <T, E extends Throwable> T execute(String prefix, String key, Duration expire, Duration lockExpire,
                                                     boolean deleteOnFailure, DuplicateStrategy strategy,
                                                     String message, IdempotentSupplier<T, E> supplier) throws E {
        return getTemplate().execute(prefix, key, expire, lockExpire, deleteOnFailure, strategy, message, supplier);
    }

    public static <E extends Throwable> void execute(String key, IdempotentAction<E> action) throws E {
        getTemplate().execute(key, action);
    }

    public static <E extends Throwable> void execute(String key, Duration ttl, IdempotentAction<E> action) throws E {
        getTemplate().execute(key, ttl, action);
    }

    public static <E extends Throwable> void execute(String key, Duration ttl, boolean deleteOnFailure,
                                                     IdempotentAction<E> action) throws E {
        getTemplate().execute(key, ttl, deleteOnFailure, action);
    }

    public static <E extends Throwable> void execute(String key, Duration ttl, boolean deleteOnFailure,
                                                     String message, IdempotentAction<E> action) throws E {
        getTemplate().execute(key, ttl, deleteOnFailure, message, action);
    }

    public static <E extends Throwable> void execute(String prefix, String key, Duration ttl,
                                                     boolean deleteOnFailure, String message,
                                                     IdempotentAction<E> action) throws E {
        getTemplate().execute(prefix, key, ttl, deleteOnFailure, message, action);
    }

    public static boolean tryAcquire(String key, Duration ttl) {
        return getTemplate().tryAcquire(key, ttl);
    }

    public static boolean tryAcquire(String prefix, String key, Duration ttl) {
        return getTemplate().tryAcquire(prefix, key, ttl);
    }

    public static void setSuccess(String key, Duration ttl) {
        getTemplate().setSuccess(key, ttl);
    }

    public static void setSuccess(String prefix, String key, Duration ttl) {
        getTemplate().setSuccess(prefix, key, ttl);
    }

    public static void setFailed(String key, Duration ttl) {
        getTemplate().setFailed(key, ttl);
    }

    public static void setFailed(String prefix, String key, Duration ttl) {
        getTemplate().setFailed(prefix, key, ttl);
    }

    public static boolean delete(String key) {
        return getTemplate().delete(key);
    }

    public static boolean delete(String prefix, String key) {
        return getTemplate().delete(prefix, key);
    }

    public static IdempotentStatus getStatus(String key) {
        return getTemplate().getStatus(key);
    }

    public static IdempotentStatus getStatus(String prefix, String key) {
        return getTemplate().getStatus(prefix, key);
    }

    public static boolean isSuccess(String key) {
        return getTemplate().isSuccess(key);
    }

    public static boolean isSuccess(String prefix, String key) {
        return getTemplate().isSuccess(prefix, key);
    }

    public static boolean isTrying(String key) {
        return getTemplate().isTrying(key);
    }

    public static boolean isTrying(String prefix, String key) {
        return getTemplate().isTrying(prefix, key);
    }

    public static boolean isFailed(String key) {
        return getTemplate().isFailed(key);
    }

    public static boolean isFailed(String prefix, String key) {
        return getTemplate().isFailed(prefix, key);
    }

    public static String formatKey(String key) {
        return getTemplate().formatKey(key);
    }

    public static String formatKey(String prefix, String key) {
        return getTemplate().formatKey(prefix, key);
    }

    public static RedisIdempotentTemplate getTemplate() {
        RedisIdempotentTemplate template = staticTemplate;
        Assert.state(template != null,
                "RedisIdempotentTemplate has not been initialized. Ensure Spring context has loaded.");
        return template;
    }
}
