package io.github.atengk.boot.sms.guard;

import io.github.atengk.boot.sms.exception.SmsBudgetExceededException;

/**
 * 短信单日成本预算熔断器 SPI
 * 统计全系统单日累计发信总量并在达到配额阈值时触发硬熔断，防御恶意盗刷引发的高额账单
 *
 * @author Ateng
 * @since 2026-11-02
 */
public interface DailyBudgetBreaker {

    /**
     * 校验并原子累计发信计数
     * 若累计后总量超过单日配额阈值，立即抛出 {@link SmsBudgetExceededException}
     *
     * @param count 待发送条数（必须大于 0）
     * @throws SmsBudgetExceededException 当达到或超过单日配额上限时抛出
     */
    void checkAndIncrement(int count) throws SmsBudgetExceededException;

    /**
     * 校验并原子增加 1 条发信计数
     *
     * @throws SmsBudgetExceededException 当达到或超过单日配额上限时抛出
     */
    default void checkAndIncrement() throws SmsBudgetExceededException {
        checkAndIncrement(1);
    }

    /**
     * 获取单日发信配额上限阈值（0 表示不设硬上限）
     *
     * @return 单日最大配额
     */
    long getDailyMaxQuota();

    /**
     * 获取当前自然日已累计发送量
     *
     * @return 当前已发条数
     */
    long getCurrentDailyCount();

    /**
     * 重置发信计数（通常用于跨日重置或单元测试清理）
     */
    void reset();

    /**
     * 按作用域累加今日发信量并校验是否触发单日预算上限（默认退化为全局配额）
     *
     * @param scope 预算作用域（如租户 ID 或渠道名；null 或空白表示全局默认作用域）
     * @param count 本次拟发送条数
     * @throws SmsBudgetExceededException 当超过单日配额上限时抛出
     */
    default void checkAndIncrement(String scope, int count) throws SmsBudgetExceededException {
        checkAndIncrement(count);
    }

    /**
     * 按作用域与指定配额上限累加今日发信量（默认退化为全局配额）
     *
     * @param scope 预算作用域（如租户 ID 或渠道名；null 或空白表示全局默认作用域）
     * @param count 本次拟发送条数
     * @param quota 覆盖该作用域的日预算上限（<= 0 时回落至默认 {@link #getDailyMaxQuota()}）
     * @throws SmsBudgetExceededException 当超过单日配额上限时抛出
     */
    default void checkAndIncrement(String scope, long count, long quota) throws SmsBudgetExceededException {
        if (count <= 0) {
            return;
        }
        checkAndIncrement(scope, (int) Math.min(Integer.MAX_VALUE, count));
    }

    /**
     * 非抛异常方式尝试扣减全局今日发信预算
     *
     * @param count 本次拟申请发信条数
     * @return 是否成功获取预算放行（超过上限返回 false）
     */
    default boolean tryAcquire(long count) {
        return tryAcquire(null, count);
    }

    /**
     * 非抛异常方式按作用域尝试扣减今日发信预算（使用默认 {@link #getDailyMaxQuota()} 上限）
     *
     * @param scope 预算作用域（null 或空白表示全局默认作用域）
     * @param count 本次拟申请发信条数
     * @return 是否成功获取预算放行（超过上限返回 false）
     */
    default boolean tryAcquire(String scope, long count) {
        if (count <= 0) {
            return true;
        }
        try {
            checkAndIncrement(scope, (int) Math.min(Integer.MAX_VALUE, count));
            return true;
        } catch (SmsBudgetExceededException ex) {
            return false;
        }
    }

    /**
     * 非抛异常方式按作用域与显式配额上限尝试扣减今日发信预算
     *
     * @param scope 预算作用域（null 或空白表示全局默认作用域）
     * @param count 本次拟申请发信条数
     * @param quota 覆盖该作用域的日预算上限（<= 0 时回落至默认 {@link #getDailyMaxQuota()}）
     * @return 是否成功获取预算放行（超过上限返回 false）
     */
    default boolean tryAcquire(String scope, long count, long quota) {
        if (count <= 0) {
            return true;
        }
        try {
            checkAndIncrement(scope, count, quota);
            return true;
        } catch (SmsBudgetExceededException ex) {
            return false;
        }
    }

    /**
     * 查询指定作用域今日累计已发信数量（默认退化为全局统计）
     *
     * @param scope 预算作用域（null 或空白表示全局默认作用域）
     * @return 今日累计计数
     */
    default long getCurrentDailyCount(String scope) {
        return getCurrentDailyCount();
    }

    /**
     * 重置指定作用域的今日计数状态（用于跨日人工干预或单元测试清理；默认退化为重置全局）
     *
     * @param scope 预算作用域（null 或空白表示全局默认作用域）
     */
    default void reset(String scope) {
        reset();
    }
}
