package io.github.atengk.boot.webhook.retry;

import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.webhook.enums.WebhookJitterMode;
import io.github.atengk.boot.webhook.exception.WebhookResultCode;
import io.github.atengk.boot.webhook.properties.WebhookProperties;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.DoubleSupplier;

/**
 * Webhook 外部补偿退避延迟计算器与限流 {@code Retry-After} 解析器
 * <p>
 * 支持默认指数退避、离散阶梯 {@code retry.schedule} 覆盖、{@link WebhookJitterMode} 三态随机抖动
 * 及 RFC 7231 秒数与 HTTP-Date 格式 {@code Retry-After} 解析钳位，与具体调度器或持久化载体完全解耦。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
public class WebhookBackoffCalculator {

    private static final DateTimeFormatter RFC_850_DATE_TIME =
            DateTimeFormatter.ofPattern("EEEE, dd-MMM-yy HH:mm:ss zzz", Locale.US);
    private static final DateTimeFormatter ASCTIME_SINGLE_SPACE =
            DateTimeFormatter.ofPattern("EEE MMM d HH:mm:ss yyyy", Locale.US).withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter ASCTIME_DOUBLE_SPACE =
            DateTimeFormatter.ofPattern("EEE MMM  d HH:mm:ss yyyy", Locale.US).withZone(ZoneOffset.UTC);

    private final WebhookProperties.RetryProperties retryProperties;
    private final Clock clock;
    private final DoubleSupplier randomDoubleSupplier;

    /**
     * 基于全量 Webhook 配置构建退避计算器（使用系统 UTC 时钟）
     *
     * @param properties Webhook 强类型配置属性
     */
    public WebhookBackoffCalculator(WebhookProperties properties) {
        this(properties, Clock.systemUTC());
    }

    /**
     * 基于全量 Webhook 配置与自定义时钟构建退避计算器
     *
     * @param properties Webhook 强类型配置属性
     * @param clock      时钟源（为空时回退 {@link Clock#systemUTC()}）
     */
    public WebhookBackoffCalculator(WebhookProperties properties, Clock clock) {
        this(extractRetryProperties(properties), clock);
    }

    /**
     * 基于退避子配置与自定义时钟构建退避计算器
     *
     * @param retryProperties 退避重试配置
     * @param clock           时钟源（为空时回退 {@link Clock#systemUTC()}）
     */
    public WebhookBackoffCalculator(WebhookProperties.RetryProperties retryProperties, Clock clock) {
        this(retryProperties, clock, () -> ThreadLocalRandom.current().nextDouble());
    }

    /**
     * 基于退避子配置、自定义时钟与可控随机源构建退避计算器（便于确定性测试）
     *
     * @param retryProperties      退避重试配置
     * @param clock                时钟源（为空时回退 {@link Clock#systemUTC()}）
     * @param randomDoubleSupplier 单位区间 [0.0, 1.0] 随机数提供器
     */
    public WebhookBackoffCalculator(WebhookProperties.RetryProperties retryProperties,
                                    Clock clock,
                                    DoubleSupplier randomDoubleSupplier) {
        if (retryProperties == null) {
            throw new BusinessException(WebhookResultCode.CONFIG_INVALID, "WebhookProperties.RetryProperties 不能为空");
        }
        retryProperties.validate();
        this.retryProperties = retryProperties;
        this.clock = clock != null ? clock : Clock.systemUTC();
        this.randomDoubleSupplier = randomDoubleSupplier != null
                ? randomDoubleSupplier
                : () -> ThreadLocalRandom.current().nextDouble();
    }

    private static WebhookProperties.RetryProperties extractRetryProperties(WebhookProperties properties) {
        if (properties == null) {
            throw new BusinessException(WebhookResultCode.CONFIG_INVALID, "WebhookProperties 不能为空");
        }
        return properties.getRetry();
    }

    /**
     * 获取配置的最大物理尝试总次数
     *
     * @return 最大尝试次数
     */
    public int getMaxAttempts() {
        return retryProperties.getMaxAttempts();
    }

    /**
     * 计算第 {@code attempt} 次尝试失败后的下次重试等待间隔
     *
     * @param attempt 本次尝试序号（从 1 开始）
     * @return 建议退避等待间隔
     */
    public Duration calculateDelay(int attempt) {
        return calculateDelay(attempt, (Duration) null);
    }

    /**
     * 结合远端原始 {@code Retry-After} 响应头计算第 {@code attempt} 次失败后的下次重试等待间隔
     *
     * @param attempt          本次尝试序号（从 1 开始）
     * @param retryAfterHeader 远端返回的原始 Retry-After 响应头（可为 null 或非法值）
     * @return 建议退避等待间隔
     */
    public Duration calculateDelay(int attempt, String retryAfterHeader) {
        Duration hint = parseRetryAfter(retryAfterHeader, clock.instant()).orElse(null);
        return calculateDelay(attempt, hint);
    }

    /**
     * 结合远端 {@code Retry-After} 建议时长计算第 {@code attempt} 次失败后的下次重试等待间隔
     * <p>
     * 若 {@code retryAfterHint} 非空则优先采纳并硬钳位至 {@code [0, maxRetryAfterDelay]}；
     * 否则优先选用 {@code retry.schedule} 离散阶梯或指数退避公式，并按 {@link WebhookJitterMode} 施加抖动。
     * </p>
     *
     * @param attempt        本次尝试序号（从 1 开始）
     * @param retryAfterHint 远端限流建议延迟（可为 null）
     * @return 建议退避等待间隔
     */
    public Duration calculateDelay(int attempt, Duration retryAfterHint) {
        if (attempt < 1) {
            throw new BusinessException(WebhookResultCode.INVALID_PARAMETER,
                    "attempt 必须大于或等于 1，实际值: " + attempt);
        }
        if (retryAfterHint != null) {
            return clampDuration(retryAfterHint, Duration.ZERO, retryProperties.resolveMaxRetryAfterDelay());
        }
        Duration baseDelay = computeBaseDelay(attempt);
        return applyJitter(baseDelay);
    }

    /**
     * 基于注入时钟解析 {@code Retry-After} 响应头（兼容整数秒与 RFC 7231 HTTP-Date）
     *
     * @param retryAfterHeader 原始 Retry-After 请求/响应头文本
     * @return 解析并钳位至 {@code [0, maxRetryAfterDelay]} 的时长；缺失或格式非法返回 {@link Optional#empty()}
     */
    public Optional<Duration> parseRetryAfter(String retryAfterHeader) {
        return parseRetryAfter(retryAfterHeader, clock.instant());
    }

    /**
     * 基于指定基准时刻解析 {@code Retry-After} 响应头（兼容整数秒与 RFC 7231 HTTP-Date）
     *
     * @param retryAfterHeader 原始 Retry-After 响应头文本
     * @param now              当前基准 UTC 时刻（为空时回退注入时钟）
     * @return 解析并钳位至 {@code [0, maxRetryAfterDelay]} 的时长；缺失或格式非法返回 {@link Optional#empty()}
     */
    public Optional<Duration> parseRetryAfter(String retryAfterHeader, Instant now) {
        if (retryAfterHeader == null || retryAfterHeader.isBlank()) {
            return Optional.empty();
        }
        String trimmed = retryAfterHeader.trim();
        Duration maxCap = retryProperties.resolveMaxRetryAfterDelay();

        if (isSignedInteger(trimmed)) {
            if (trimmed.charAt(0) == '-') {
                return Optional.of(Duration.ZERO);
            }
            try {
                long seconds = Long.parseLong(trimmed);
                if (seconds <= 0L) {
                    return Optional.of(Duration.ZERO);
                }
                return Optional.of(clampDuration(Duration.ofSeconds(seconds), Duration.ZERO, maxCap));
            } catch (NumberFormatException overflow) {
                return Optional.of(maxCap);
            }
        }

        Instant targetInstant = parseHttpDate(trimmed);
        if (targetInstant == null) {
            return Optional.empty();
        }
        Instant refNow = now != null ? now : clock.instant();
        Duration delta = Duration.between(refNow, targetInstant);
        return Optional.of(clampDuration(delta, Duration.ZERO, maxCap));
    }

    /**
     * 基于默认最大尝试次数与当前注入时钟计算下一次计划重试时刻
     *
     * @param attempt 本次尝试序号（从 1 开始）
     * @return 下次计划重试 UTC 时刻；当达到或超过 {@code maxAttempts} 时返回 {@link Optional#empty()}
     */
    public Optional<Instant> nextRetryAt(int attempt) {
        return nextRetryAt(attempt, clock.instant(), null);
    }

    /**
     * 基于默认最大尝试次数与 {@code Retry-After} 建议计算下一次计划重试时刻
     *
     * @param attempt        本次尝试序号（从 1 开始）
     * @param retryAfterHint 远端限流建议延迟（可为 null）
     * @return 下次计划重试 UTC 时刻；耗尽尝试上限返回 {@link Optional#empty()}
     */
    public Optional<Instant> nextRetryAt(int attempt, Duration retryAfterHint) {
        return nextRetryAt(attempt, clock.instant(), retryAfterHint);
    }

    /**
     * 基于指定基准时刻计算下一次计划重试时刻
     *
     * @param attempt 本次尝试序号（从 1 开始）
     * @param now     当前参考时刻（为空时回退注入时钟）
     * @return 下次计划重试 UTC 时刻；耗尽尝试上限返回 {@link Optional#empty()}
     */
    public Optional<Instant> nextRetryAt(int attempt, Instant now) {
        return nextRetryAt(attempt, now, null);
    }

    /**
     * 基于指定基准时刻与 {@code Retry-After} 建议计算下一次计划重试时刻
     *
     * @param attempt        本次尝试序号（从 1 开始）
     * @param now            当前参考时刻（为空时回退注入时钟）
     * @param retryAfterHint 远端限流建议延迟（可为 null）
     * @return 下次计划重试 UTC 时刻；耗尽尝试上限返回 {@link Optional#empty()}
     */
    public Optional<Instant> nextRetryAt(int attempt, Instant now, Duration retryAfterHint) {
        return nextRetryAt(attempt, retryProperties.getMaxAttempts(), now, retryAfterHint);
    }

    /**
     * 基于显式最大尝试次数、基准时刻与 {@code Retry-After} 建议计算下一次计划重试时刻
     *
     * @param attempt        本次尝试序号（从 1 开始）
     * @param maxAttempts    允许的最大尝试次数上限（必须 >= 1）
     * @param now            当前参考时刻（为空时回退注入时钟）
     * @param retryAfterHint 远端限流建议延迟（可为 null）
     * @return 下次计划重试 UTC 时刻；当 {@code attempt >= maxAttempts} 时返回 {@link Optional#empty()}
     */
    public Optional<Instant> nextRetryAt(int attempt, int maxAttempts, Instant now, Duration retryAfterHint) {
        if (attempt < 1) {
            throw new BusinessException(WebhookResultCode.INVALID_PARAMETER,
                    "attempt 必须大于或等于 1，实际值: " + attempt);
        }
        if (maxAttempts < 1) {
            throw new BusinessException(WebhookResultCode.INVALID_PARAMETER,
                    "maxAttempts 必须大于或等于 1，实际值: " + maxAttempts);
        }
        if (attempt >= maxAttempts) {
            return Optional.empty();
        }
        Instant refNow = now != null ? now : clock.instant();
        Duration delay = calculateDelay(attempt, retryAfterHint);
        return Optional.of(refNow.plus(delay));
    }

    private Duration computeBaseDelay(int attempt) {
        List<Duration> schedule = retryProperties.getSchedule();
        if (schedule != null && !schedule.isEmpty()) {
            int index = Math.min(attempt - 1, schedule.size() - 1);
            return schedule.get(index);
        }
        Duration maxDelay = retryProperties.getMaxDelay();
        long initialMs = retryProperties.getInitialDelay().toMillis();
        long maxMs = maxDelay.toMillis();
        double multiplier = retryProperties.getMultiplier();
        double rawMs = (attempt == 1) ? initialMs : initialMs * Math.pow(multiplier, attempt - 1);
        if (!Double.isFinite(rawMs) || rawMs >= maxMs) {
            return maxDelay;
        }
        return Duration.ofMillis(Math.min(maxMs, Math.round(rawMs)));
    }

    private Duration applyJitter(Duration baseDelay) {
        if (baseDelay == null || baseDelay.isZero() || baseDelay.isNegative()) {
            return Duration.ZERO;
        }
        WebhookJitterMode mode = retryProperties.getJitterMode();
        if (mode == WebhookJitterMode.NONE) {
            return baseDelay;
        }
        long baseMs = baseDelay.toMillis();
        if (baseMs <= 0L) {
            return Duration.ZERO;
        }
        double unit = nextUnitDouble();
        if (mode == WebhookJitterMode.FULL) {
            long jitteredMs = clampLong(Math.round(baseMs * unit), 0L, baseMs);
            return Duration.ofMillis(jitteredMs);
        }
        // EQUAL 模式严格收敛于 [0.5 * baseDelay, 1.0 * baseDelay]
        long lowerMs = Math.round(baseMs * 0.5d);
        long jitteredMs = clampLong(Math.round(baseMs * (0.5d + 0.5d * unit)), lowerMs, baseMs);
        return Duration.ofMillis(jitteredMs);
    }

    private double nextUnitDouble() {
        double value = randomDoubleSupplier.getAsDouble();
        if (Double.isNaN(value) || value <= 0.0d) {
            return 0.0d;
        }
        if (value >= 1.0d) {
            return 1.0d;
        }
        return value;
    }

    private static Duration clampDuration(Duration target, Duration min, Duration max) {
        if (target.compareTo(min) < 0) {
            return min;
        }
        if (target.compareTo(max) > 0) {
            return max;
        }
        return target;
    }

    private static long clampLong(long value, long min, long max) {
        return Math.max(min, Math.min(max, value));
    }

    private static boolean isSignedInteger(String text) {
        if (text.isEmpty()) {
            return false;
        }
        int start = 0;
        char first = text.charAt(0);
        if (first == '-' || first == '+') {
            if (text.length() == 1) {
                return false;
            }
            start = 1;
        }
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }

    private static Instant parseHttpDate(String text) {
        for (DateTimeFormatter formatter : new DateTimeFormatter[]{
                DateTimeFormatter.RFC_1123_DATE_TIME,
                RFC_850_DATE_TIME,
                ASCTIME_DOUBLE_SPACE,
                ASCTIME_SINGLE_SPACE
        }) {
            try {
                return ZonedDateTime.parse(text, formatter).toInstant();
            } catch (DateTimeParseException ignored) {
                // 依次尝试标准 HTTP-Date 三种兼容格式
            }
        }
        return null;
    }
}
