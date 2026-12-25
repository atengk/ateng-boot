package io.github.atengk.boot.mybatisplus.context;

import java.util.Objects;
import java.util.function.Supplier;

/**
 * 细粒度数据权限上下文持有者
 * 维护当前线程数据权限忽略标志与超级管理员身份状态，提供线程隔离、受控编程式闭包与跨线程深度快照还原能力
 *
 * @author Ateng
 * @since 2026-10-16
 */
public final class DataPermissionContextHolder {

    /**
     * 嵌套闭包最大允许深度上限，防御异常递归导致计数器溢出或栈失控
     */
    public static final int MAX_STACK_DEPTH = 64;

    /**
     * 当前线程忽略数据权限深度计数器（惰性初始化，> 0 表示处于忽略状态，支持嵌套 runWithoutPermission 安全还原）
     */
    private static final ThreadLocal<Integer> IGNORE_DEPTH = new ThreadLocal<>();

    /**
     * 当前线程超级管理员身份深度计数器（惰性初始化，> 0 表示拥有超管身份自动短路放行，支持嵌套 runAsSuperAdmin 安全还原）
     */
    private static final ThreadLocal<Integer> SUPER_ADMIN_DEPTH = new ThreadLocal<>();

    private DataPermissionContextHolder() {
    }

    /**
     * 判断当前线程是否处于忽略数据权限过滤状态
     *
     * @return true 表示跳过数据权限过滤；false 表示执行正常数据权限过滤
     */
    public static boolean isIgnore() {
        return currentIgnoreDepth() > 0;
    }

    /**
     * 设置当前线程是否忽略数据权限过滤
     *
     * @param ignore true 表示忽略；false 表示不忽略
     */
    public static void setIgnore(boolean ignore) {
        if (ignore) {
            IGNORE_DEPTH.set(Math.max(1, currentIgnoreDepth()));
        } else {
            IGNORE_DEPTH.remove();
        }
    }

    /**
     * 判断当前线程是否具备超级管理员身份（自动短路放行）
     *
     * @return true 表示具备超管身份；false 表示不具备
     */
    public static boolean isSuperAdmin() {
        return currentSuperAdminDepth() > 0;
    }

    /**
     * 设置当前线程超级管理员身份标识
     *
     * @param superAdmin true 表示具备超管身份；false 表示不具备
     */
    public static void setSuperAdmin(boolean superAdmin) {
        if (superAdmin) {
            SUPER_ADMIN_DEPTH.set(Math.max(1, currentSuperAdminDepth()));
        } else {
            SUPER_ADMIN_DEPTH.remove();
        }
    }

    /**
     * 编程式在忽略数据权限的环境下执行代码块（带返回值）
     * 执行完毕后无论成功与否，均严格恢复原先的忽略状态深度
     *
     * @param supplier 业务执行块
     * @param <T>      返回类型
     * @return 执行结果
     */
    public static <T> T runWithoutPermission(Supplier<T> supplier) {
        Objects.requireNonNull(supplier, "supplier 不能为空");
        int currentDepth = currentIgnoreDepth();
        if (currentDepth >= MAX_STACK_DEPTH) {
            throw new IllegalStateException("DataPermissionContextHolder.runWithoutPermission 嵌套深度超过上限 " + MAX_STACK_DEPTH);
        }
        IGNORE_DEPTH.set(currentDepth + 1);
        try {
            return supplier.get();
        } finally {
            if (currentDepth <= 0) {
                IGNORE_DEPTH.remove();
            } else {
                IGNORE_DEPTH.set(currentDepth);
            }
        }
    }

    /**
     * 编程式在忽略数据权限的环境下执行代码块（无返回值）
     *
     * @param runnable 业务执行块
     */
    public static void runWithoutPermission(Runnable runnable) {
        Objects.requireNonNull(runnable, "runnable 不能为空");
        runWithoutPermission(() -> {
            runnable.run();
            return null;
        });
    }

    /**
     * 编程式在超级管理员身份下执行代码块（带返回值，自动短路放行）
     * 执行完毕后无论成功与否，均严格恢复原先的超管身份状态深度
     *
     * @param supplier 业务执行块
     * @param <T>      返回类型
     * @return 执行结果
     */
    public static <T> T runAsSuperAdmin(Supplier<T> supplier) {
        Objects.requireNonNull(supplier, "supplier 不能为空");
        int currentDepth = currentSuperAdminDepth();
        if (currentDepth >= MAX_STACK_DEPTH) {
            throw new IllegalStateException("DataPermissionContextHolder.runAsSuperAdmin 嵌套深度超过上限 " + MAX_STACK_DEPTH);
        }
        SUPER_ADMIN_DEPTH.set(currentDepth + 1);
        try {
            return supplier.get();
        } finally {
            if (currentDepth <= 0) {
                SUPER_ADMIN_DEPTH.remove();
            } else {
                SUPER_ADMIN_DEPTH.set(currentDepth);
            }
        }
    }

    /**
     * 编程式在超级管理员身份下执行代码块（无返回值，自动短路放行）
     *
     * @param runnable 业务执行块
     */
    public static void runAsSuperAdmin(Runnable runnable) {
        Objects.requireNonNull(runnable, "runnable 不能为空");
        runAsSuperAdmin(() -> {
            runnable.run();
            return null;
        });
    }

    /**
     * 捕获当前线程的数据权限上下文状态快照（包含忽略深度与超级管理员深度）
     *
     * @return 不可变的数据权限上下文快照
     */
    public static DataPermissionSnapshot capture() {
        return new DataPermissionSnapshot(currentIgnoreDepth(), currentSuperAdminDepth());
    }

    /**
     * 纯净克隆当前工作线程执行前的数据权限现场快照
     * 专供异步工作线程在应用父快照前暂存现场，并在任务完成后精确恢复
     *
     * @return 当前线程的原始数据权限现场快照
     */
    public static DataPermissionSnapshot capturePrevious() {
        return capture();
    }

    /**
     * 将快照中的数据权限状态精确还原至当前线程
     * 当快照为空或双深度均归零时彻底清理 ThreadLocal，杜绝线程池复用泄漏
     *
     * @param snapshot 数据权限上下文快照，允许为 null
     */
    public static void restore(DataPermissionSnapshot snapshot) {
        if (snapshot == null || (snapshot.ignoreDepth <= 0 && snapshot.superAdminDepth <= 0)) {
            clear();
            return;
        }
        if (snapshot.ignoreDepth <= 0) {
            IGNORE_DEPTH.remove();
        } else {
            IGNORE_DEPTH.set(snapshot.ignoreDepth);
        }
        if (snapshot.superAdminDepth <= 0) {
            SUPER_ADMIN_DEPTH.remove();
        } else {
            SUPER_ADMIN_DEPTH.set(snapshot.superAdminDepth);
        }
    }

    /**
     * 清理当前线程所有数据权限上下文状态（常用于异步线程池复用或请求生命周期完结后）
     */
    public static void clear() {
        IGNORE_DEPTH.remove();
        SUPER_ADMIN_DEPTH.remove();
    }

    private static int currentIgnoreDepth() {
        Integer depth = IGNORE_DEPTH.get();
        if (depth == null || depth <= 0) {
            IGNORE_DEPTH.remove();
            return 0;
        }
        return depth;
    }

    private static int currentSuperAdminDepth() {
        Integer depth = SUPER_ADMIN_DEPTH.get();
        if (depth == null || depth <= 0) {
            SUPER_ADMIN_DEPTH.remove();
            return 0;
        }
        return depth;
    }

    /**
     * 细粒度数据权限跨线程状态快照不可变数据结构
     */
    public static final class DataPermissionSnapshot {

        private final int ignoreDepth;
        private final int superAdminDepth;

        private DataPermissionSnapshot(int ignoreDepth, int superAdminDepth) {
            this.ignoreDepth = Math.max(0, ignoreDepth);
            this.superAdminDepth = Math.max(0, superAdminDepth);
        }

        /**
         * 获取忽略数据权限重入深度
         *
         * @return 忽略深度（>= 0）
         */
        public int getIgnoreDepth() {
            return ignoreDepth;
        }

        /**
         * 获取超级管理员身份重入深度
         *
         * @return 超级管理员深度（>= 0）
         */
        public int getSuperAdminDepth() {
            return superAdminDepth;
        }

        /**
         * 判断快照是否处于忽略数据权限状态
         *
         * @return true 表示忽略；false 表示不忽略
         */
        public boolean isIgnore() {
            return ignoreDepth > 0;
        }

        /**
         * 判断快照是否具备超级管理员身份
         *
         * @return true 表示具备超管身份；false 表示不具备
         */
        public boolean isSuperAdmin() {
            return superAdminDepth > 0;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof DataPermissionSnapshot that)) {
                return false;
            }
            return ignoreDepth == that.ignoreDepth && superAdminDepth == that.superAdminDepth;
        }

        @Override
        public int hashCode() {
            return Objects.hash(ignoreDepth, superAdminDepth);
        }

        @Override
        public String toString() {
            return "DataPermissionSnapshot{" +
                    "ignoreDepth=" + ignoreDepth +
                    ", superAdminDepth=" + superAdminDepth +
                    '}';
        }
    }
}
