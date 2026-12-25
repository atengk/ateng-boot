package io.github.atengk.boot.core.helper;

import com.fasterxml.jackson.core.JsonProcessingException;
import io.github.atengk.boot.core.util.ExceptionUtil;
import jakarta.validation.ValidationException;

import java.time.format.DateTimeParseException;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 跨中间件消息消费毒丸与不可自愈致命异常标准判定器
 * 集中收敛全反应堆（RabbitMQ、Kafka、RocketMQ、MQTT）对不可自愈异常的判定标准，
 * 凡反序列化失败、JSR-303 参数校验失败、类型转换失败或非法参数等异常，统一判定为 Fatal，
 * 指导消费端拦截器 0 次重试快速送入死信队列或丢弃，坚决阻断无界重试打爆 Broker 与网络。
 * <p>
 * 同时提供对称的自定义注册/注销与非致命白名单（{@link #registerTransient}）逃生舱，
 * 支持将特定驱动层的瞬态 {@link IllegalStateException} 等子类从默认毒丸分类中精确豁免。
 *
 * @author Ateng
 * @since 2026-10-21
 */
public final class FatalExceptionClassifier {

    private static final Set<Class<? extends Throwable>> CUSTOM_FATAL_CLASSES = ConcurrentHashMap.newKeySet();

    private static final Set<Class<? extends Throwable>> CUSTOM_TRANSIENT_CLASSES = ConcurrentHashMap.newKeySet();

    /**
     * 禁止直接注册为自定义分类的宽泛顶层异常基类
     */
    private static final Set<Class<? extends Throwable>> FORBIDDEN_BASE_CLASSES = Set.of(
            Throwable.class,
            Exception.class,
            RuntimeException.class,
            Error.class
    );

    /**
     * 知名不可自愈致命异常类名集合 (用于解耦下游可选依赖如 spring-messaging, spring-web 等)
     */
    private static final Set<String> FATAL_CLASS_NAMES = Set.of(
            "org.springframework.messaging.converter.MessageConversionException",
            "org.springframework.http.converter.HttpMessageConversionException",
            "org.springframework.core.convert.ConversionException",
            "org.springframework.web.bind.MethodArgumentNotValidException",
            "org.springframework.validation.BindException",
            "org.springframework.core.codec.DecodingException",
            "org.apache.kafka.common.errors.SerializationException",
            "com.fasterxml.jackson.core.JsonParseException",
            "com.fasterxml.jackson.databind.JsonMappingException",
            "com.fasterxml.jackson.databind.exc.MismatchedInputException"
    );

    private FatalExceptionClassifier() {
    }

    /**
     * 注册自定义致命不可自愈异常类型（拒绝过宽基类 Throwable / Exception / RuntimeException / Error）
     *
     * @param fatalClass 致命异常类
     * @throws IllegalArgumentException 当尝试注册顶层宽泛基类时抛出
     */
    public static void registerFatal(Class<? extends Throwable> fatalClass) {
        if (fatalClass == null) {
            return;
        }
        validateSpecificExceptionClass(fatalClass, "致命异常");
        CUSTOM_TRANSIENT_CLASSES.remove(fatalClass);
        CUSTOM_FATAL_CLASSES.add(fatalClass);
    }

    /**
     * 注销已注册的自定义致命异常类型
     *
     * @param fatalClass 待注销的致命异常类
     * @return 若成功移除返回 true
     */
    public static boolean unregisterFatal(Class<? extends Throwable> fatalClass) {
        return fatalClass != null && CUSTOM_FATAL_CLASSES.remove(fatalClass);
    }

    /**
     * 清空全部自定义注册的致命异常类型
     */
    public static void clearCustomFatals() {
        CUSTOM_FATAL_CLASSES.clear();
    }

    /**
     * 获取当前自定义注册的致命异常只读视图
     *
     * @return 不可变异常类型集合
     */
    public static Set<Class<? extends Throwable>> getCustomFatals() {
        return Collections.unmodifiableSet(Set.copyOf(CUSTOM_FATAL_CLASSES));
    }

    /**
     * 注册自定义可自愈（非致命）异常白名单类型，优先于内置默认分类生效（如豁免特定驱动层的瞬态 IllegalStateException 子类）
     *
     * @param transientClass 可自愈异常类
     * @throws IllegalArgumentException 当尝试注册顶层宽泛基类时抛出
     */
    public static void registerTransient(Class<? extends Throwable> transientClass) {
        if (transientClass == null) {
            return;
        }
        validateSpecificExceptionClass(transientClass, "非致命异常");
        CUSTOM_FATAL_CLASSES.remove(transientClass);
        CUSTOM_TRANSIENT_CLASSES.add(transientClass);
    }

    /**
     * 注销已注册的自定义非致命异常白名单类型
     *
     * @param transientClass 待注销的可自愈异常类
     * @return 若成功移除返回 true
     */
    public static boolean unregisterTransient(Class<? extends Throwable> transientClass) {
        return transientClass != null && CUSTOM_TRANSIENT_CLASSES.remove(transientClass);
    }

    /**
     * 清空全部自定义注册的非致命异常白名单类型
     */
    public static void clearCustomTransients() {
        CUSTOM_TRANSIENT_CLASSES.clear();
    }

    /**
     * 获取当前自定义注册的非致命异常白名单只读视图
     *
     * @return 不可变异常类型集合
     */
    public static Set<Class<? extends Throwable>> getCustomTransients() {
        return Collections.unmodifiableSet(Set.copyOf(CUSTOM_TRANSIENT_CLASSES));
    }

    private static void validateSpecificExceptionClass(Class<? extends Throwable> exClass, String role) {
        if (FORBIDDEN_BASE_CLASSES.contains(exClass)) {
            throw new IllegalArgumentException("禁止将顶层宽泛基类 [" + exClass.getName() + "] 注册为自定义" + role);
        }
    }

    /**
     * 判断给定异常是否属于不可自愈的毒丸异常
     * 广度优先遍历整个 Cause 因果链及 Suppressed 压制异常链，只要任一节点命中毒丸特征且未被非致命白名单豁免即判定为 true
     *
     * @param throwable 待判定异常
     * @return true 表示属于不可自愈异常，应快速失败或进入死信；false 表示可自愈，可安全重试
     */
    public static boolean isFatal(Throwable throwable) {
        if (throwable == null) {
            return false;
        }

        // 避免异常环形引用或深层嵌套导致死循环，限制总访问节点数
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Deque<Throwable> queue = new ArrayDeque<>();
        queue.add(throwable);
        int inspected = 0;
        final int maxNodes = 64;

        while (!queue.isEmpty() && inspected < maxNodes) {
            Throwable current = queue.poll();
            if (current == null || !visited.add(current)) {
                continue;
            }
            inspected++;
            if (isSingleFatal(current)) {
                return true;
            }
            Throwable cause = current.getCause();
            if (cause != null && !visited.contains(cause)) {
                queue.add(cause);
            }
            Throwable[] suppressed = current.getSuppressed();
            if (suppressed != null) {
                for (Throwable s : suppressed) {
                    if (s != null && !visited.contains(s)) {
                        queue.add(s);
                    }
                }
            }
        }

        return false;
    }

    /**
     * 判定单层异常对象是否命中致命毒丸特征
     *
     * @param t 单层异常
     * @return true 表示命中
     */
    private static boolean isSingleFatal(Throwable t) {
        Class<?> clazz = t.getClass();

        // 0. 显式注册的可自愈白名单具有最高豁免优先级
        for (Class<? extends Throwable> transientClass : CUSTOM_TRANSIENT_CLASSES) {
            if (transientClass.isAssignableFrom(clazz)) {
                return false;
            }
        }

        // 1. 显式注册的自定义致命异常
        for (Class<? extends Throwable> fatalClass : CUSTOM_FATAL_CLASSES) {
            if (fatalClass.isAssignableFrom(clazz)) {
                return true;
            }
        }

        // 2. 强类型已知类层级判定
        if (t instanceof ValidationException
                || t instanceof JsonProcessingException
                || t instanceof IllegalArgumentException
                || t instanceof IllegalStateException
                || t instanceof ClassCastException
                || t instanceof NullPointerException
                || t instanceof IndexOutOfBoundsException
                || t instanceof ArithmeticException
                || t instanceof UnsupportedOperationException
                || t instanceof DateTimeParseException
                || t instanceof ClassNotFoundException
                || t instanceof LinkageError
                || t instanceof SecurityException) {
            return true;
        }

        // 3. 基于类名及其继承树类名匹配 (支持下游中间件专有异常解耦判定)
        Class<?> walk = clazz;
        while (walk != null && walk != Throwable.class && walk != Object.class) {
            String name = walk.getName();
            if (FATAL_CLASS_NAMES.contains(name)) {
                return true;
            }
            if (name.endsWith("ValidationException")
                    || name.endsWith("ConstraintViolationException")
                    || name.endsWith("MessageConversionException")
                    || name.endsWith("SerializationException")) {
                return true;
            }
            walk = walk.getSuperclass();
        }

        return false;
    }

    /**
     * 获取异常链的最深层根因异常 (Root Cause)，底层复用 {@link ExceptionUtil#getRootCause(Throwable)}
     *
     * @param throwable 原始异常
     * @return 最深层根因异常，入参为 null 时返回 null
     */
    public static Throwable getRootCause(Throwable throwable) {
        return ExceptionUtil.getRootCause(throwable);
    }
}
