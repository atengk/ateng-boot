package io.github.atengk.boot.ai.quota;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.YearMonth;

/**
 * AI 配额风控统计时间窗口枚举
 *
 * @author Ateng
 * @since 2026-12-16
 */
public enum QuotaWindow {

    /**
     * 单日滑动窗口（Redis 键保留 2 天）
     */
    DAILY(Duration.ofDays(2)),

    /**
     * 自然月窗口（Redis 键保留 35 天）
     */
    MONTHLY(Duration.ofDays(35));

    private final Duration redisTtl;

    QuotaWindow(Duration redisTtl) {
        this.redisTtl = redisTtl;
    }

    public Duration getRedisTtl() {
        return redisTtl;
    }

    public String formatBucket(Clock clock) {
        Clock effectiveClock = clock != null ? clock : Clock.systemDefaultZone();
        return this == MONTHLY
                ? YearMonth.now(effectiveClock).toString()
                : LocalDate.now(effectiveClock).toString();
    }
}
