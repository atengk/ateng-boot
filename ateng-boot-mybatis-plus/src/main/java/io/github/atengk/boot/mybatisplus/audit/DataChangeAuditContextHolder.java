package io.github.atengk.boot.mybatisplus.audit;

import java.util.concurrent.Callable;

/**
 * 数据变更审计上下文持有者
 * <p>
 * 提供基于可重入深度计数器的线程安全闭包（{@link #runWithoutAudit} / {@link #callWithoutAudit}）用于嵌套跳过变更审计，
 * 并内置审计回调重入守卫（{@link #isInAuditCallback()} / {@link #runInAuditCallback(Runnable)}）防止审计消费端写库触发无限递归。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-19
 */
public final class DataChangeAuditContextHolder {

    private static final int MAX_DEPTH = 64;

    private static final ThreadLocal<Integer> AUDIT_DISABLED_DEPTH = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> IN_AUDIT_CALLBACK = new ThreadLocal<>();

    private DataChangeAuditContextHolder() {
    }

    /**
     * 判断当前线程是否已禁用数据变更审计
     *
     * @return true 表示已禁用，false 表示未禁用
     */
    public static boolean isAuditDisabled() {
        Integer depth = AUDIT_DISABLED_DEPTH.get();
        return depth != null && depth > 0;
    }

    /**
     * 获取当前线程嵌套禁用深度（0 表示未禁用）
     *
     * @return 嵌套深度
     */
    public static int getDisableDepth() {
        Integer depth = AUDIT_DISABLED_DEPTH.get();
        return depth != null ? depth : 0;
    }

    /**
     * 判断当前线程是否正处于数据变更审计投递回调中（防审计落库递归重入）
     *
     * @return true 表示正处于审计回调内
     */
    public static boolean isInAuditCallback() {
        return Boolean.TRUE.equals(IN_AUDIT_CALLBACK.get());
    }

    /**
     * 在审计回调重入守卫内执行任务（回调期间任何数据库写入均跳过变更审计）
     *
     * @param runnable 回调任务
     */
    public static void runInAuditCallback(Runnable runnable) {
        if (runnable == null) {
            return;
        }
        boolean alreadyIn = isInAuditCallback();
        if (!alreadyIn) {
            IN_AUDIT_CALLBACK.set(Boolean.TRUE);
        }
        try {
            runnable.run();
        } finally {
            if (!alreadyIn) {
                IN_AUDIT_CALLBACK.remove();
            }
        }
    }

    /**
     * 临时禁用当前线程的数据变更审计（支持嵌套递增计数，需与 {@link #enable()} 或 {@link #clear()} 配对）
     */
    public static void disable() {
        int current = getDisableDepth();
        if (current >= MAX_DEPTH) {
            throw new IllegalStateException("数据变更审计嵌套禁用深度超过安全上限 (" + MAX_DEPTH + ")，请检查是否存在未释放的 disable() 调用");
        }
        AUDIT_DISABLED_DEPTH.set(current + 1);
    }

    /**
     * 递减当前线程的数据变更审计禁用深度，归零时确定性清理 ThreadLocal（与 {@link #disable()} 对称）
     */
    public static void enable() {
        int current = getDisableDepth();
        if (current <= 1) {
            AUDIT_DISABLED_DEPTH.remove();
        } else {
            AUDIT_DISABLED_DEPTH.set(current - 1);
        }
    }

    /**
     * 强制清空当前线程全部数据变更审计状态（用于线程池回收与单元测试 @AfterEach 清理）
     */
    public static void clear() {
        AUDIT_DISABLED_DEPTH.remove();
        IN_AUDIT_CALLBACK.remove();
    }

    /**
     * 在禁用数据变更审计的环境下执行无返回值的任务（支持多层安全嵌套）
     *
     * @param runnable 待执行任务
     */
    public static void runWithoutAudit(Runnable runnable) {
        if (runnable == null) {
            return;
        }
        disable();
        try {
            runnable.run();
        } finally {
            enable();
        }
    }

    /**
     * 在禁用数据变更审计的环境下执行有返回值的任务（支持多层安全嵌套）
     *
     * @param callable 待执行任务
     * @param <T>      返回值类型
     * @return 任务返回值
     * @throws Exception 执行异常
     */
    public static <T> T callWithoutAudit(Callable<T> callable) throws Exception {
        if (callable == null) {
            return null;
        }
        disable();
        try {
            return callable.call();
        } finally {
            enable();
        }
    }
}
