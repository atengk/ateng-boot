package io.github.atengk.boot.mybatisplus.context;

import org.apache.ibatis.mapping.BoundSql;

import java.util.IdentityHashMap;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * 逻辑删除穿透与全量检索上下文持有者
 * <p>
 * 依托惰性 {@link ThreadLocal} 嵌套计数器（无穿透时零内存分配）实现编程式逻辑删除过滤剥离闭包，
 * 内置最大嵌套深度防卫（{@link #MAX_STACK_DEPTH}），并在穿透作用域内维护零泄漏 {@link BoundSql} 去重缓存，
 * 严格遵守退出 {@code finally} 块确定性清理铁律。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-27
 */
public final class LogicDeleteContextHolder {

    /**
     * 嵌套穿透闭包最大允许深度，防范异常递归导致状态失控
     */
    public static final int MAX_STACK_DEPTH = 64;

    /**
     * 惰性初始化的穿透深度计数器（未激活时 ThreadLocal 中无任何条目）
     */
    private static final ThreadLocal<Integer> NESTED_LEVEL = new ThreadLocal<>();

    /**
     * 当前穿透作用域内已改写的 BoundSql 缓存（随穿透作用域退出确定性销毁，避免 beforeQuery + beforePrepare 重复 AST 解析）
     */
    private static final ThreadLocal<IdentityHashMap<BoundSql, String>> PROCESSED_BOUND_SQL = new ThreadLocal<>();

    private LogicDeleteContextHolder() {
    }

    /**
     * 判断当前调用线程是否处于逻辑删除穿透模式
     *
     * @return true 若当前处于穿透模式（即需包含已逻辑删除记录）；否则 false
     */
    public static boolean isWithDeleted() {
        Integer level = NESTED_LEVEL.get();
        return level != null && level > 0;
    }

    /**
     * 在逻辑删除穿透模式下执行指定无返回值业务闭包
     * 自动处理嵌套调用并保证在 finally 块中确定性恢复现场
     *
     * @param runnable 待执行业务逻辑（不能为 null）
     */
    public static void runWithDeleted(Runnable runnable) {
        Objects.requireNonNull(runnable, "runnable 不能为 null");
        startWithDeleted();
        try {
            runnable.run();
        } finally {
            stopWithDeleted();
        }
    }

    /**
     * 在逻辑删除穿透模式下执行指定有返回值业务闭包
     * 自动处理嵌套调用并保证在 finally 块中确定性恢复现场
     *
     * @param supplier 待执行业务逻辑（不能为 null）
     * @param <R>      返回值泛型
     * @return 业务逻辑执行结果
     */
    public static <R> R callWithDeleted(Supplier<R> supplier) {
        Objects.requireNonNull(supplier, "supplier 不能为 null");
        startWithDeleted();
        try {
            return supplier.get();
        } finally {
            stopWithDeleted();
        }
    }

    /**
     * 判断指定 BoundSql 在当前穿透作用域中是否已针对当前 SQL 文本完成逻辑删除剥离（仅供同模块拦截器协同去重）
     *
     * @param boundSql   MyBatis BoundSql 实例
     * @param currentSql 当前 SQL 字符串
     * @return true 若已针对同一 SQL 文本处理过
     */
    public static boolean isAlreadyProcessed(BoundSql boundSql, String currentSql) {
        if (boundSql == null || currentSql == null) {
            return false;
        }
        IdentityHashMap<BoundSql, String> map = PROCESSED_BOUND_SQL.get();
        return map != null && currentSql.equals(map.get(boundSql));
    }

    /**
     * 记录指定 BoundSql 经逻辑删除剥离后的结果 SQL 文本（仅在穿透作用域内暂存，退出自动清理）
     *
     * @param boundSql       MyBatis BoundSql 实例
     * @param transformedSql 剥离后的 SQL 文本
     */
    public static void markProcessed(BoundSql boundSql, String transformedSql) {
        if (boundSql == null || transformedSql == null || !isWithDeleted()) {
            return;
        }
        IdentityHashMap<BoundSql, String> map = PROCESSED_BOUND_SQL.get();
        if (map == null) {
            map = new IdentityHashMap<>(4);
            PROCESSED_BOUND_SQL.set(map);
        }
        if (map.size() < 64) {
            map.put(boundSql, transformedSql);
        }
    }

    /**
     * 手动清理当前线程上下文（主要用于线程池复用防御与测试套件现场重置）
     */
    public static void clear() {
        NESTED_LEVEL.remove();
        PROCESSED_BOUND_SQL.remove();
    }

    private static void startWithDeleted() {
        Integer current = NESTED_LEVEL.get();
        int level = (current != null && current > 0) ? current : 0;
        if (level >= MAX_STACK_DEPTH) {
            throw new IllegalStateException("LogicDeleteContextHolder 穿透嵌套深度超过上限 " + MAX_STACK_DEPTH);
        }
        NESTED_LEVEL.set(level + 1);
    }

    private static void stopWithDeleted() {
        Integer current = NESTED_LEVEL.get();
        int next = (current != null ? current : 0) - 1;
        if (next <= 0) {
            NESTED_LEVEL.remove();
            PROCESSED_BOUND_SQL.remove();
        } else {
            NESTED_LEVEL.set(next);
        }
    }
}
