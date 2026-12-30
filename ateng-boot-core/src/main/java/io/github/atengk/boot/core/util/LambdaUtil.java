package io.github.atengk.boot.core.util;

import io.github.atengk.boot.core.concurrent.ConcurrentLruCache;

import java.lang.invoke.SerializedLambda;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Lambda 表达式与属性方法引用解析工具
 * 纯 JDK 17 原生实现，基于 {@link ClassValue} 与 {@link SerializedLambda} 推导强类型实体字段名：
 * <ul>
 *     <li>Lambda 元数据依托 JVM 原生 {@link ClassValue} 随类卸载自动回收，彻底杜绝动态类加载器内存泄漏；</li>
 *     <li>字段名映射采用有界并发 LRU 缓存，支持动态容量与 TTL 配置；</li>
 *     <li>兼容 JavaBean Getter/Setter 与 Java 17 Record 访问器（避免误剥离 {@code issue}/{@code settings}/{@code getaway} 等前缀）。</li>
 * </ul>
 *
 * @author Ateng
 * @since 2026-10-17
 */
public final class LambdaUtil {

    private static final int DEFAULT_CACHE_CAPACITY = 1024;
    private static final ReentrantLock CACHE_CONFIG_LOCK = new ReentrantLock();

    /**
     * 线程局部暂存当前正在执行 writeReplace 解析的 PropertyFunc 实例，供 ClassValue.computeValue 读取后在 finally 立即清理
     */
    private static final ThreadLocal<PropertyFunc<?, ?>> RESOLVING_FUNC = new ThreadLocal<>();

    private static volatile AtomicInteger lambdaCacheCount = new AtomicInteger(0);
    private static volatile ClassValue<SerializedLambda> lambdaCache = createLambdaClassValue(lambdaCacheCount);
    private static volatile ConcurrentLruCache<String, String> fieldNameCache = new ConcurrentLruCache<>(DEFAULT_CACHE_CAPACITY);

    private LambdaUtil() {
    }

    private static ClassValue<SerializedLambda> createLambdaClassValue(AtomicInteger counter) {
        return new ClassValue<>() {
            @Override
            protected SerializedLambda computeValue(Class<?> type) {
                PropertyFunc<?, ?> func = RESOLVING_FUNC.get();
                if (func == null || func.getClass() != type) {
                    throw new IllegalStateException("无法解析未绑定的 Lambda 元数据: " + type.getName());
                }
                try {
                    Method method = type.getDeclaredMethod("writeReplace");
                    method.setAccessible(true);
                    SerializedLambda resolved = (SerializedLambda) method.invoke(func);
                    counter.incrementAndGet();
                    return resolved;
                } catch (Exception e) {
                    throw new IllegalArgumentException("无法解析 Lambda 表达式方法引用，请确保传入合法的实体方法引用", e);
                }
            }
        };
    }

    /**
     * 重新配置字段名映射 LRU 缓存规格并重置 Lambda ClassValue 缓存（支持容量上限与 TTL 存活时间）
     * 前置校验容量与 TTL 合法性，并线程安全重建底层缓存
     *
     * @param maxCapacity 最大缓存条目容量（必须大于 0）
     * @param ttl         缓存条目存活时间（可为 null 或 Duration.ZERO 表示永不过期，不能为负数）
     * @throws IllegalArgumentException 当 maxCapacity <= 0 或 ttl 为负数时抛出
     */
    public static void configureCache(int maxCapacity, Duration ttl) {
        if (maxCapacity <= 0) {
            throw new IllegalArgumentException("maxCapacity 必须大于 0: " + maxCapacity);
        }
        if (ttl != null && ttl.isNegative()) {
            throw new IllegalArgumentException("ttl 不能为负数: " + ttl);
        }
        CACHE_CONFIG_LOCK.lock();
        try {
            AtomicInteger nextCounter = new AtomicInteger(0);
            lambdaCacheCount = nextCounter;
            lambdaCache = createLambdaClassValue(nextCounter);
            fieldNameCache = new ConcurrentLruCache<>(maxCapacity, ttl);
        } finally {
            if (CACHE_CONFIG_LOCK.isHeldByCurrentThread()) {
                CACHE_CONFIG_LOCK.unlock();
            }
        }
    }

    /**
     * 获取当前 Lambda 解析缓存条目数（近似统计，随 {@link #clearCache()} / {@link #configureCache(int, Duration)} 重置）
     *
     * @return 缓存条目数
     */
    public static int getLambdaCacheSize() {
        return lambdaCacheCount.get();
    }

    /**
     * 获取当前实体属性字段名映射缓存条目数
     *
     * @return 缓存条目数
     */
    public static int getFieldNameCacheSize() {
        return fieldNameCache.size();
    }

    /**
     * 基于方法引用解析实体字段名（如 User::getName -> "name"，User::isDeleted -> "deleted"，Record::issue -> "issue"）
     *
     * @param func 属性提取函数
     * @param <T>  实体类型
     * @param <R>  属性类型
     * @return 实体属性字段名
     */
    public static <T, R> String getFieldName(PropertyFunc<T, R> func) {
        Objects.requireNonNull(func, "func 函数不能为空");
        SerializedLambda lambda = resolve(func);
        String implMethodName = lambda.getImplMethodName();
        String implClass = lambda.getImplClass();
        String cacheKey = implClass + "#" + implMethodName;

        return fieldNameCache.computeIfAbsent(cacheKey, k -> methodToProperty(implMethodName));
    }

    /**
     * 解析 PropertyFunc 为 SerializedLambda 元数据
     *
     * @param func 属性提取函数
     * @return SerializedLambda 实例
     */
    public static SerializedLambda resolve(PropertyFunc<?, ?> func) {
        Objects.requireNonNull(func, "func 函数不能为空");
        PropertyFunc<?, ?> previous = RESOLVING_FUNC.get();
        RESOLVING_FUNC.set(func);
        try {
            return lambdaCache.get(func.getClass());
        } finally {
            if (previous == null) {
                RESOLVING_FUNC.remove();
            } else {
                RESOLVING_FUNC.set(previous);
            }
        }
    }

    /**
     * 将 getter / is / setter 或 Java 17 Record 访问器方法名转换为属性名
     * <p>
     * 遵循标准 JavaBean 规范（仅当前缀后紧跟大写字母时才剥离 {@code is}/{@code get}/{@code set}），
     * 避免误伤 {@code issue}/{@code settings}/{@code getaway} 等 Record 组件名；
     * 同时对编译器生成的匿名/内联 Lambda 合成方法（{@code lambda$*}）快速失败。
     * </p>
     *
     * @param methodName 方法名
     * @return 属性名
     * @throws IllegalArgumentException 当传入合成匿名 Lambda 方法名时抛出
     */
    public static String methodToProperty(String methodName) {
        Objects.requireNonNull(methodName, "methodName 不能为空");
        if (methodName.startsWith("lambda$")) {
            throw new IllegalArgumentException("不支持解析匿名或内联 Lambda 表达式，请传入实体属性方法引用: " + methodName);
        }
        String name = methodName;
        if (name.startsWith("is") && name.length() > 2 && Character.isUpperCase(name.charAt(2))) {
            name = name.substring(2);
        } else if (name.startsWith("get") && name.length() > 3 && Character.isUpperCase(name.charAt(3))) {
            name = name.substring(3);
        } else if (name.startsWith("set") && name.length() > 3 && Character.isUpperCase(name.charAt(3))) {
            name = name.substring(3);
        }

        return decapitalize(name);
    }

    /**
     * 字符串首字母小写转换算法（标准 JavaBean 命名规范实现）
     * 若字符串为空或前两位均为大写字母（如 "URL", "ID"），保持原样；否则将首字母转为小写
     *
     * @param name 待转换字符串
     * @return 转换后的属性名
     */
    private static String decapitalize(String name) {
        if (name == null || name.isEmpty()) {
            return name;
        }
        if (name.length() > 1 && Character.isUpperCase(name.charAt(1)) && Character.isUpperCase(name.charAt(0))) {
            return name;
        }
        char[] chars = name.toCharArray();
        chars[0] = Character.toLowerCase(chars[0]);
        return new String(chars);
    }

    /**
     * 清空当前所有缓存的 Lambda 与字段名元数据
     */
    public static void clearCache() {
        CACHE_CONFIG_LOCK.lock();
        try {
            AtomicInteger nextCounter = new AtomicInteger(0);
            lambdaCacheCount = nextCounter;
            lambdaCache = createLambdaClassValue(nextCounter);
            fieldNameCache.clear();
        } finally {
            if (CACHE_CONFIG_LOCK.isHeldByCurrentThread()) {
                CACHE_CONFIG_LOCK.unlock();
            }
        }
    }

    /**
     * 获取当前字段名缓存条目数
     *
     * @return 当前缓存大小
     */
    public static int getCacheSize() {
        return fieldNameCache.size();
    }
}
