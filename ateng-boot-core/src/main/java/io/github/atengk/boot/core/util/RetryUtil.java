package io.github.atengk.boot.core.util;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * 纯函数式指数退避重试执行器
 * 100% 原生 JDK 实现，支持动态异常谓词断言、指数退避因子、Equal Jitter 随机抖动打散、onRetry 回调监听与 Fallback 降级兜底，
 * 无需引入 Spring Retry 或 Resilience4j 等重型 AOP 框架
 *
 * @author Ateng
 * @since 2026-10-17
 */
public final class RetryUtil {

    private static final Logger log = LoggerFactory.getLogger(RetryUtil.class);

    private RetryUtil() {
    }

    /**
     * 重试监听器函数式接口
     */
    @FunctionalInterface
    public interface RetryListener {
        /**
         * 发生可重试异常并在休眠等待前触发
         *
         * @param attempt 当前已失败的尝试序号（从 1 开始，1 表示第 1 次执行失败，准备第 1 次重试）
         * @param error   当前捕获的异常对象
         */
        void onRetry(int attempt, Throwable error);
    }

    /**
     * 重试行为配置模型
     *
     * @param maxAttempts    最大尝试总次数（包含首次执行，如 3 表示首次 + 2 次重试）
     * @param delay          初始重试等待时长
     * @param multiplier     退避倍数因子（1.0 为固定间隔，2.0 为指数退避）
     * @param maxDelay       单次重试等待时长上限（防止指数爆炸）
     * @param retryPredicate 判定发生异常时是否需要重试的谓词（返回 true 表示重试，false 表示立即终止重试并抛出或降级）
     * @param jitter         是否启用 Equal Jitter 平滑随机抖动（打散重试洪峰，公式：delay/2 + random(0, delay/2)）
     * @param onRetry        重试监听器（在休眠等待前被调度，可用于度量打点与告警）
     * @param delayFunction  动态延迟计算函数（根据抛出的异常动态返回重试等待时长，返回非空且非负 Duration 时将覆盖退避休眠时长；若返回 null 或负数则回退默认退避策略）
     */
    public record RetryConfig(
            int maxAttempts,
            Duration delay,
            double multiplier,
            Duration maxDelay,
            Predicate<Throwable> retryPredicate,
            boolean jitter,
            RetryListener onRetry,
            Function<Throwable, Duration> delayFunction
    ) {
        public RetryConfig {
            if (maxAttempts < 1) {
                throw new IllegalArgumentException("maxAttempts 必须大于或等于 1");
            }
            Objects.requireNonNull(delay, "delay 不能为空");
            if (delay.isNegative()) {
                throw new IllegalArgumentException("delay 不能为负数");
            }
            if (!Double.isFinite(multiplier) || multiplier < 1.0) {
                throw new IllegalArgumentException("multiplier 必须为大于或等于 1.0 的有限数值");
            }
            Objects.requireNonNull(maxDelay, "maxDelay 不能为空");
            if (maxDelay.isNegative()) {
                throw new IllegalArgumentException("maxDelay 不能为负数");
            }
            Objects.requireNonNull(retryPredicate, "retryPredicate 不能为空");
        }

        /**
         * 兼容 7 参数构造器，保持向后二进制与源码兼容（delayFunction 为 null）
         */
        public RetryConfig(int maxAttempts, Duration delay, double multiplier, Duration maxDelay, Predicate<Throwable> retryPredicate, boolean jitter, RetryListener onRetry) {
            this(maxAttempts, delay, multiplier, maxDelay, retryPredicate, jitter, onRetry, null);
        }

        /**
         * 兼容既有 5 参数构造器，保持 100% 向后二进制与源码兼容（默认禁用 jitter，onRetry 为 null，delayFunction 为 null）
         */
        public RetryConfig(int maxAttempts, Duration delay, double multiplier, Duration maxDelay, Predicate<Throwable> retryPredicate) {
            this(maxAttempts, delay, multiplier, maxDelay, retryPredicate, false, null, null);
        }

        /**
         * 默认重试配置：最多尝试 3 次（首次执行 + 最多 2 次重试），初始间隔 100ms，指数退避倍数 2.0，最大上限 5000ms，无抖动，所有非致命异常均重试
         */
        public static final RetryConfig DEFAULT = builder().build();

        public static Builder builder() {
            return new Builder();
        }

        public static class Builder {
            private int maxAttempts = 3;
            private Duration delay = Duration.ofMillis(100);
            private double multiplier = 2.0;
            private Duration maxDelay = Duration.ofMillis(5000);
            private Predicate<Throwable> retryPredicate = ex -> !(ex instanceof Error);
            private boolean jitter = false;
            private RetryListener onRetry = null;
            private Function<Throwable, Duration> delayFunction = null;

            public Builder maxAttempts(int maxAttempts) {
                if (maxAttempts < 1) {
                    throw new IllegalArgumentException("maxAttempts 必须大于或等于 1");
                }
                this.maxAttempts = maxAttempts;
                return this;
            }

            public Builder delay(Duration delay) {
                Objects.requireNonNull(delay, "delay 不能为空");
                if (delay.isNegative()) {
                    throw new IllegalArgumentException("delay 不能为负数");
                }
                this.delay = delay;
                return this;
            }

            public Builder multiplier(double multiplier) {
                if (!Double.isFinite(multiplier) || multiplier < 1.0) {
                    throw new IllegalArgumentException("multiplier 必须为大于或等于 1.0 的有限数值");
                }
                this.multiplier = multiplier;
                return this;
            }

            public Builder maxDelay(Duration maxDelay) {
                Objects.requireNonNull(maxDelay, "maxDelay 不能为空");
                if (maxDelay.isNegative()) {
                    throw new IllegalArgumentException("maxDelay 不能为负数");
                }
                this.maxDelay = maxDelay;
                return this;
            }

            public Builder retryPredicate(Predicate<Throwable> retryPredicate) {
                Objects.requireNonNull(retryPredicate, "retryPredicate 不能为空");
                this.retryPredicate = retryPredicate;
                return this;
            }

            /**
             * 快捷配置：仅在抛出指定异常类型（或其子类）时触发重试
             *
             * @param exceptionTypes 允许重试的异常类型列表
             * @return 当前构建器
             */
            @SafeVarargs
            public final Builder retryOn(Class<? extends Throwable>... exceptionTypes) {
                Objects.requireNonNull(exceptionTypes, "exceptionTypes 不能为空");
                Class<? extends Throwable>[] copy = exceptionTypes.clone();
                this.retryPredicate = ex -> {
                    for (Class<? extends Throwable> type : copy) {
                        if (type != null && type.isInstance(ex)) {
                            return true;
                        }
                    }
                    return false;
                };
                return this;
            }

            /**
             * 快捷配置：在当前重试谓词基础上排除指定不可重试异常类型（或其子类）
             *
             * @param exceptionTypes 禁止重试的异常类型列表
             * @return 当前构建器
             */
            @SafeVarargs
            public final Builder abortOn(Class<? extends Throwable>... exceptionTypes) {
                Objects.requireNonNull(exceptionTypes, "exceptionTypes 不能为空");
                Class<? extends Throwable>[] copy = exceptionTypes.clone();
                Predicate<Throwable> previous = this.retryPredicate;
                this.retryPredicate = ex -> {
                    for (Class<? extends Throwable> type : copy) {
                        if (type != null && type.isInstance(ex)) {
                            return false;
                        }
                    }
                    return previous.test(ex);
                };
                return this;
            }

            public Builder jitter(boolean jitter) {
                this.jitter = jitter;
                return this;
            }

            public Builder onRetry(RetryListener onRetry) {
                this.onRetry = onRetry;
                return this;
            }

            public Builder delayFunction(Function<Throwable, Duration> delayFunction) {
                this.delayFunction = delayFunction;
                return this;
            }

            public RetryConfig build() {
                return new RetryConfig(maxAttempts, delay, multiplier, maxDelay, retryPredicate, jitter, onRetry, delayFunction);
            }
        }
    }

    /**
     * 在默认配置下执行带返回值的任务
     *
     * @param supplier 业务执行体
     * @param <T>      返回值泛型
     * @return 执行结果
     */
    public static <T> T execute(Supplier<T> supplier) {
        return execute(supplier, RetryConfig.DEFAULT, null);
    }

    /**
     * 在自定义配置下执行带返回值的重试任务
     *
     * @param supplier 业务执行体
     * @param config   重试配置
     * @param <T>      返回值泛型
     * @return 执行结果
     */
    public static <T> T execute(Supplier<T> supplier, RetryConfig config) {
        return execute(supplier, config, null);
    }

    /**
     * 在默认配置下执行带返回值的重试任务并提供 Fallback 降级回调
     *
     * @param supplier 业务执行体
     * @param fallback 重试耗尽或异常终止时的降级回调（接收最终抛出的异常并返回兜底值）
     * @param <T>      返回值泛型
     * @return 执行结果或降级结果
     */
    public static <T> T execute(Supplier<T> supplier, Function<Throwable, T> fallback) {
        return execute(supplier, RetryConfig.DEFAULT, fallback);
    }

    /**
     * 在自定义配置下执行带返回值的重试任务并提供 Fallback 降级回调
     *
     * @param supplier 业务执行体
     * @param config   重试配置
     * @param fallback 重试耗尽或异常终止时的降级回调（若为 null 则保持既有行为抛出根异常）
     * @param <T>      返回值泛型
     * @return 执行结果或降级结果
     */
    public static <T> T execute(Supplier<T> supplier, RetryConfig config, Function<Throwable, T> fallback) {
        Objects.requireNonNull(supplier, "supplier 不能为空");
        Objects.requireNonNull(config, "config 不能为空");
        return executeCallable(supplier::get, config, fallback);
    }

    /**
     * 在默认配置下执行支持受检异常的 Callable 任务
     *
     * @param callable 业务执行体
     * @param <T>      返回值泛型
     * @return 执行结果
     */
    public static <T> T executeCallable(Callable<T> callable) {
        return executeCallable(callable, RetryConfig.DEFAULT, null);
    }

    /**
     * 在自定义配置下执行支持受检异常的 Callable 任务
     *
     * @param callable 业务执行体
     * @param config   重试配置
     * @param <T>      返回值泛型
     * @return 执行结果
     */
    public static <T> T executeCallable(Callable<T> callable, RetryConfig config) {
        return executeCallable(callable, config, null);
    }

    /**
     * 在自定义配置下执行支持受检异常的 Callable 任务并提供 Fallback 降级回调
     * 致命 JVM {@link Error}（如 {@link VirtualMachineError}/{@link LinkageError}）永不重试、永不进入 fallback，直接重抛
     *
     * @param callable 业务执行体
     * @param config   重试配置
     * @param fallback 重试耗尽或异常终止时的降级回调（null 时直接重抛根异常）
     * @param <T>      返回值泛型
     * @return 执行结果或降级结果
     */
    public static <T> T executeCallable(Callable<T> callable, RetryConfig config, Function<Throwable, T> fallback) {
        Objects.requireNonNull(callable, "callable 不能为空");
        Objects.requireNonNull(config, "config 不能为空");

        int maxAttempts = config.maxAttempts();
        long maxDelayMs = safeDurationToMillis(config.maxDelay());
        long currentDelayMs = Math.min(safeDurationToMillis(config.delay()), maxDelayMs);
        double multiplier = config.multiplier();
        Predicate<Throwable> predicate = config.retryPredicate();
        boolean jitter = config.jitter();
        RetryListener onRetry = config.onRetry();
        Function<Throwable, Duration> delayFunction = config.delayFunction();

        int attempt = 0;
        while (true) {
            attempt++;
            try {
                return callable.call();
            } catch (Throwable ex) {
                // 致命 JVM Error 永不重试、永不被 fallback 吞咽
                if (isFatalJvmError(ex)) {
                    throw (Error) ex;
                }
                if (attempt >= maxAttempts || !predicate.test(ex)) {
                    if (fallback != null) {
                        log.warn("重试终止（已尝试 {}/{} 次），触发 Fallback 降级处理: {}", attempt, maxAttempts, ex.getMessage());
                        return fallback.apply(ex);
                    }
                    sneakyThrow(ex);
                }

                // 调度 onRetry 监听器（受控隔离普通异常，但透传致命 JVM Error）
                if (onRetry != null) {
                    try {
                        onRetry.onRetry(attempt, ex);
                    } catch (Throwable t) {
                        if (isFatalJvmError(t)) {
                            throw (Error) t;
                        }
                        log.warn("重试监听器 onRetry 执行异常，已受控隔离: {}", t.getMessage(), t);
                    }
                }

                // 计算本次休眠实际时长（优先采用动态 delayFunction，否则按指数退避与 Equal Jitter 计算）
                long actualSleepMs = currentDelayMs;
                boolean customDelayApplied = false;
                if (delayFunction != null) {
                    try {
                        Duration customDelay = delayFunction.apply(ex);
                        if (customDelay != null && !customDelay.isNegative()) {
                            // 防御性上限拦截：动态延迟受 maxDelayMs 强行保底约束，严防远端极端大时延导致工作线程无限挂起
                            actualSleepMs = Math.min(safeDurationToMillis(customDelay), maxDelayMs);
                            customDelayApplied = true;
                        }
                    } catch (Throwable t) {
                        if (isFatalJvmError(t)) {
                            throw (Error) t;
                        }
                        log.warn("动态重试延迟函数 delayFunction 执行异常，回退默认退避策略: {}", t.getMessage(), t);
                    }
                }

                if (!customDelayApplied && jitter) {
                    long half = currentDelayMs / 2L;
                    if (half > 0L) {
                        long bound = (half == Long.MAX_VALUE) ? Long.MAX_VALUE : half + 1L;
                        long jitterOffset = ThreadLocalRandom.current().nextLong(bound);
                        actualSleepMs = (half > Long.MAX_VALUE - jitterOffset) ? Long.MAX_VALUE : half + jitterOffset;
                    }
                }

                log.warn("第 {} 次尝试执行失败（上限 {} 次），捕获异常: {}，将在 {}ms 后进行第 {} 次重试...",
                        attempt, maxAttempts, ex.getMessage(), actualSleepMs, attempt);

                if (Thread.currentThread().isInterrupted()) {
                    throw new IllegalStateException("重试等待被中断", ex);
                }
                if (actualSleepMs > 0L) {
                    try {
                        Thread.sleep(actualSleepMs);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException("重试等待被中断", ie);
                    }
                }

                double scaled = currentDelayMs * multiplier;
                long nextDelayMs = (!Double.isFinite(scaled) || scaled >= (double) maxDelayMs)
                        ? maxDelayMs
                        : Math.min((long) scaled, maxDelayMs);
                currentDelayMs = nextDelayMs;
            }
        }
    }

    /**
     * 在默认配置下执行无返回值的任务
     *
     * @param runnable 业务执行体
     */
    public static void execute(Runnable runnable) {
        execute(runnable, RetryConfig.DEFAULT);
    }

    /**
     * 在自定义配置下执行无返回值的重试任务
     *
     * @param runnable 业务执行体
     * @param config   重试配置
     */
    public static void execute(Runnable runnable, RetryConfig config) {
        Objects.requireNonNull(runnable, "runnable 不能为空");
        execute(() -> {
            runnable.run();
            return null;
        }, config, null);
    }

    /**
     * 在默认配置下执行无返回值的重试任务并提供 Fallback 降级回调
     *
     * @param runnable 业务执行体
     * @param fallback 重试耗尽或异常终止时的降级回调（若为 null 则抛出根异常）
     */
    public static void executeAction(Runnable runnable, Consumer<Throwable> fallback) {
        executeAction(runnable, RetryConfig.DEFAULT, fallback);
    }

    /**
     * 在自定义配置下执行无返回值的重试任务并提供 Fallback 降级回调
     *
     * @param runnable 业务执行体
     * @param config   重试配置
     * @param fallback 重试耗尽或异常终止时的降级回调（若为 null 则抛出根异常）
     */
    public static void executeAction(Runnable runnable, RetryConfig config, Consumer<Throwable> fallback) {
        Objects.requireNonNull(runnable, "runnable 不能为空");
        Function<Throwable, Void> fallbackFn = fallback != null ? ex -> {
            fallback.accept(ex);
            return null;
        } : null;
        execute(() -> {
            runnable.run();
            return null;
        }, config, fallbackFn);
    }

    private static long safeDurationToMillis(Duration duration) {
        try {
            return Math.max(0L, duration.toMillis());
        } catch (ArithmeticException ex) {
            return Long.MAX_VALUE;
        }
    }

    private static boolean isFatalJvmError(Throwable ex) {
        return ex instanceof VirtualMachineError || ex instanceof LinkageError;
    }

    @SuppressWarnings("unchecked")
    private static <E extends Throwable> void sneakyThrow(Throwable e) throws E {
        throw (E) e;
    }
}
