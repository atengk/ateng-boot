package io.github.atengk.boot.webhook.retry;

import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.webhook.enums.WebhookJitterMode;
import io.github.atengk.boot.webhook.exception.WebhookResultCode;
import io.github.atengk.boot.webhook.properties.WebhookProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link WebhookBackoffCalculator} 指数退避、离散阶梯、抖动策略与 {@code Retry-After} 解析单元测试
 *
 * @author Ateng
 * @since 2026-12-09
 */
class WebhookBackoffCalculatorTest {

    private static final Instant FIXED_NOW = Instant.parse("2026-12-09T10:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(FIXED_NOW, ZoneOffset.UTC);

    @Test
    @DisplayName("默认指数退避（NONE 抖动）精确输出并防超大 attempt 数值溢出")
    void shouldCalculateDefaultExponentialBackoffAndPreventOverflow() {
        WebhookProperties props = new WebhookProperties();
        props.getRetry().setJitterMode(WebhookJitterMode.NONE);
        WebhookBackoffCalculator calculator = new WebhookBackoffCalculator(props, FIXED_CLOCK);

        assertThat(calculator.calculateDelay(1)).isEqualTo(Duration.ofSeconds(15));
        assertThat(calculator.calculateDelay(2)).isEqualTo(Duration.ofSeconds(45));
        assertThat(calculator.calculateDelay(3)).isEqualTo(Duration.ofSeconds(135));
        assertThat(calculator.calculateDelay(4)).isEqualTo(Duration.ofSeconds(405));
        assertThat(calculator.calculateDelay(5)).isEqualTo(Duration.ofSeconds(1215));
        assertThat(calculator.calculateDelay(6)).isEqualTo(Duration.ofHours(1));
        assertThat(calculator.calculateDelay(7)).isEqualTo(Duration.ofHours(1));
        assertThat(calculator.calculateDelay(500)).isEqualTo(Duration.ofHours(1));
    }

    @Test
    @DisplayName("配置离散 retry.schedule 时覆盖指数公式且超长尝试封顶取末项")
    void shouldUseDiscreteScheduleAndCapAtLastElement() {
        WebhookProperties.RetryProperties retryProps = new WebhookProperties.RetryProperties();
        retryProps.setJitterMode(WebhookJitterMode.NONE);
        retryProps.setSchedule(List.of(
                Duration.ofSeconds(5),
                Duration.ofSeconds(20),
                Duration.ofMinutes(1)
        ));
        WebhookBackoffCalculator calculator = new WebhookBackoffCalculator(retryProps, FIXED_CLOCK);

        assertThat(calculator.calculateDelay(1)).isEqualTo(Duration.ofSeconds(5));
        assertThat(calculator.calculateDelay(2)).isEqualTo(Duration.ofSeconds(20));
        assertThat(calculator.calculateDelay(3)).isEqualTo(Duration.ofMinutes(1));
        assertThat(calculator.calculateDelay(4)).isEqualTo(Duration.ofMinutes(1));
        assertThat(calculator.calculateDelay(99)).isEqualTo(Duration.ofMinutes(1));
    }

    @Test
    @DisplayName("EQUAL 与 FULL 抖动区间严格收敛且可控随机源与随机采样均满足边界")
    void shouldApplyEqualAndFullJitterWithinBoundedRanges() {
        WebhookProperties.RetryProperties equalProps = new WebhookProperties.RetryProperties();
        equalProps.setInitialDelay(Duration.ofSeconds(10));
        equalProps.setMaxDelay(Duration.ofMinutes(5));
        equalProps.setJitterMode(WebhookJitterMode.EQUAL);

        WebhookBackoffCalculator equalMin = new WebhookBackoffCalculator(equalProps, FIXED_CLOCK, () -> 0.0d);
        WebhookBackoffCalculator equalMid = new WebhookBackoffCalculator(equalProps, FIXED_CLOCK, () -> 0.5d);
        WebhookBackoffCalculator equalMax = new WebhookBackoffCalculator(equalProps, FIXED_CLOCK, () -> 1.0d);
        assertThat(equalMin.calculateDelay(1)).isEqualTo(Duration.ofMillis(5000));
        assertThat(equalMid.calculateDelay(1)).isEqualTo(Duration.ofMillis(7500));
        assertThat(equalMax.calculateDelay(1)).isEqualTo(Duration.ofMillis(10000));

        WebhookBackoffCalculator equalRandom = new WebhookBackoffCalculator(equalProps, FIXED_CLOCK);
        for (int i = 0; i < 100; i++) {
            Duration delay = equalRandom.calculateDelay(1);
            assertThat(delay).isBetween(Duration.ofMillis(5000), Duration.ofMillis(10000));
        }

        WebhookProperties.RetryProperties fullProps = new WebhookProperties.RetryProperties();
        fullProps.setInitialDelay(Duration.ofSeconds(10));
        fullProps.setMaxDelay(Duration.ofMinutes(5));
        fullProps.setJitterMode(WebhookJitterMode.FULL);

        WebhookBackoffCalculator fullMin = new WebhookBackoffCalculator(fullProps, FIXED_CLOCK, () -> 0.0d);
        WebhookBackoffCalculator fullMax = new WebhookBackoffCalculator(fullProps, FIXED_CLOCK, () -> 1.0d);
        assertThat(fullMin.calculateDelay(1)).isEqualTo(Duration.ZERO);
        assertThat(fullMax.calculateDelay(1)).isEqualTo(Duration.ofSeconds(10));

        WebhookBackoffCalculator fullRandom = new WebhookBackoffCalculator(fullProps, FIXED_CLOCK);
        for (int i = 0; i < 100; i++) {
            Duration delay = fullRandom.calculateDelay(1);
            assertThat(delay).isBetween(Duration.ZERO, Duration.ofSeconds(10));
        }
    }

    @Test
    @DisplayName("Retry-After 兼容整数秒与 RFC 7231 HTTP-Date 解析并严格钳位至 [0, maxRetryAfterDelay]")
    void shouldParseAndClampRetryAfterDeltaSecondsAndHttpDates() {
        WebhookProperties.RetryProperties retryProps = new WebhookProperties.RetryProperties();
        retryProps.setInitialDelay(Duration.ofSeconds(15));
        retryProps.setMaxDelay(Duration.ofMinutes(10));
        retryProps.setMaxRetryAfterDelay(Duration.ofMinutes(2));
        retryProps.setJitterMode(WebhookJitterMode.NONE);
        WebhookBackoffCalculator calculator = new WebhookBackoffCalculator(retryProps, FIXED_CLOCK);

        // 整数秒：正常、零、负数、超大溢出
        assertThat(calculator.parseRetryAfter("45")).contains(Duration.ofSeconds(45));
        assertThat(calculator.parseRetryAfter("0")).contains(Duration.ZERO);
        assertThat(calculator.parseRetryAfter("-20")).contains(Duration.ZERO);
        assertThat(calculator.parseRetryAfter("36000")).contains(Duration.ofMinutes(2));
        assertThat(calculator.parseRetryAfter("9999999999999999999999999")).contains(Duration.ofMinutes(2));

        // HTTP-Date：未来 30 秒、过去时间钳位 0、超长未来时间钳位上限、CRLF/空白与非法头
        assertThat(calculator.parseRetryAfter("Wed, 09 Dec 2026 10:00:30 GMT")).contains(Duration.ofSeconds(30));
        assertThat(calculator.parseRetryAfter("Wed, 09 Dec 2026 09:59:00 GMT")).contains(Duration.ZERO);
        assertThat(calculator.parseRetryAfter("Wed, 09 Dec 2026 15:00:00 GMT")).contains(Duration.ofMinutes(2));
        assertThat(calculator.parseRetryAfter("invalid-retry-header")).isEmpty();
        assertThat(calculator.parseRetryAfter("   ")).isEmpty();

        // calculateDelay 直接采纳有效 Retry-After（不受 EQUAL 抖动折半），非法头回退常规退避
        assertThat(calculator.calculateDelay(1, "Wed, 09 Dec 2026 10:00:30 GMT")).isEqualTo(Duration.ofSeconds(30));
        assertThat(calculator.calculateDelay(1, Duration.ofHours(5))).isEqualTo(Duration.ofMinutes(2));
        assertThat(calculator.calculateDelay(1, "bad-header")).isEqualTo(Duration.ofSeconds(15));
    }

    @Test
    @DisplayName("nextRetryAt 在耗尽 maxAttempts 后返回空 Optional 且拦截非法 attempt 参数")
    void shouldReturnEmptyNextRetryAtWhenExhaustedAndRejectInvalidAttempt() {
        WebhookProperties props = new WebhookProperties();
        props.getRetry().setMaxAttempts(4);
        props.getRetry().setInitialDelay(Duration.ofSeconds(10));
        props.getRetry().setMultiplier(2.0);
        props.getRetry().setMaxDelay(Duration.ofMinutes(5));
        props.getRetry().setJitterMode(WebhookJitterMode.NONE);
        WebhookBackoffCalculator calculator = new WebhookBackoffCalculator(props, FIXED_CLOCK);

        assertThat(calculator.nextRetryAt(1)).contains(FIXED_NOW.plusSeconds(10));
        assertThat(calculator.nextRetryAt(2)).contains(FIXED_NOW.plusSeconds(20));
        assertThat(calculator.nextRetryAt(3)).contains(FIXED_NOW.plusSeconds(40));
        assertThat(calculator.nextRetryAt(4)).isEmpty();
        assertThat(calculator.nextRetryAt(5)).isEmpty();
        assertThat(calculator.nextRetryAt(1, Duration.ofSeconds(55))).contains(FIXED_NOW.plusSeconds(55));

        assertThatThrownBy(() -> calculator.calculateDelay(0))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode())
                        .isEqualTo(WebhookResultCode.INVALID_PARAMETER.getCode()));
        assertThatThrownBy(() -> calculator.nextRetryAt(0))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode())
                        .isEqualTo(WebhookResultCode.INVALID_PARAMETER.getCode()));
    }
}
