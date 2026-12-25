package io.github.atengk.boot.sample.mybatisplus.slowsql;

/**
 * H2 离线模式慢 SQL 演示专用 SQL 函数（仅在 {@code !local} 内存 H2 模式下注册为 SQL ALIAS）
 *
 * @author Ateng
 * @since 2026-12-25
 */
public final class SampleSqlFunctions {

    private static final long MAX_SLEEP_MS = 2000L;

    private SampleSqlFunctions() {
    }

    /**
     * 在 H2 查询中受控休眠指定毫秒数以真实触发 {@code SlowSqlInterceptor} 耗时告警
     *
     * @param ms 休眠毫秒数（上限钳制为 2000ms）
     * @return 恒返回 0 便于在 WHERE 子句中写 {@code SAMPLE_SLEEP(#{delayMs}) = 0}
     */
    public static int sleepMs(long ms) {
        long clamped = Math.max(0L, Math.min(ms, MAX_SLEEP_MS));
        if (clamped > 0L) {
            try {
                Thread.sleep(clamped);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        return 0;
    }
}
