package io.github.atengk.boot.mybatisplus.guard;

import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.mybatisplus.context.DataPermissionContextHolder;
import io.github.atengk.boot.mybatisplus.context.LogicDeleteContextHolder;
import io.github.atengk.boot.mybatisplus.properties.MybatisPlusProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.jdbc.datasource.lookup.AbstractRoutingDataSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import javax.sql.DataSource;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/**
 * 持久层上下文隔离守卫与多数据源协同诊断探针
 * <p>
 * 定位区别于 {@code ateng-boot-datasource} 的物理切源事务守卫：本组件聚焦 MyBatis-Plus 持久层上下文纯净性断言
 * （防卫活跃单连接事务假切源、{@code DataPermissionContextHolder} / {@code TenantContextHolder.isIgnoreTenant()} /
 * {@code LogicDeleteContextHolder.isWithDeleted()} 残留穿透与租户一致性校验），并兼容探测
 * {@code @DSTransactional} 多源协调事务与代理包装数据源；同时保持
 * {@link #isMultiDataSourceDetected()} 契约向后兼容供 {@code ateng-boot-observability} 健康探针消费。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-18
 */
public class DynamicDatasourceGuard implements SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(DynamicDatasourceGuard.class);

    private static final String DS_TRANSACTION_CONTEXT_CLASS = "com.baomidou.dynamic.datasource.tx.TransactionContext";
    private static final int MAX_UNWRAP_DEPTH = 16;

    /**
     * 当前运行环境是否探测到多数据源或动态路由数据源特征
     */
    private static volatile boolean multiDataSourceDetected = false;

    /**
     * 当前线程显式上下文污染标记及原因
     */
    private static final ThreadLocal<String> TAINTED_REASON = new ThreadLocal<>();

    private final ApplicationContext applicationContext;
    private final MybatisPlusProperties properties;

    /**
     * 默认无参构造器（供纯静态工具或脱机测试场景使用）
     */
    public DynamicDatasourceGuard() {
        this(null, null);
    }

    /**
     * 基于 Spring 上下文的便利构造器
     *
     * @param applicationContext Spring 应用上下文
     */
    public DynamicDatasourceGuard(ApplicationContext applicationContext) {
        this(applicationContext, null);
    }

    /**
     * 基于 Spring 上下文与持久层配置属性全量构造
     *
     * @param applicationContext Spring 应用上下文
     * @param properties         持久层模块配置属性
     */
    public DynamicDatasourceGuard(ApplicationContext applicationContext, MybatisPlusProperties properties) {
        this.applicationContext = applicationContext;
        this.properties = properties;
    }

    /**
     * 判断当前运行环境是否探测到多数据源
     *
     * @return true 表示存在多个物理 DataSource 或动态路由数据源；false 表示单数据源或未初始化
     */
    public static boolean isMultiDataSourceDetected() {
        return multiDataSourceDetected;
    }

    /**
     * 动态设置多数据源探测状态（供测试或外部切源框架回调）
     *
     * @param detected 是否存在多数据源
     */
    public static void setMultiDataSourceDetected(boolean detected) {
        multiDataSourceDetected = detected;
    }

    /**
     * 将当前线程标记为上下文已受污染（用于主动阻断或单测模拟）
     *
     * @param reason 污染原因说明
     */
    public static void markContextTainted(String reason) {
        TAINTED_REASON.set(reason != null ? reason : "显式标记为上下文受污染状态");
    }

    /**
     * 清理当前线程的上下文污染标记
     */
    public static void clearTaintedContext() {
        TAINTED_REASON.remove();
    }

    /**
     * 判断当前线程是否被标记为上下文受污染
     *
     * @return true 表示当前线程上下文处于受污染状态
     */
    public static boolean isContextTainted() {
        return TAINTED_REASON.get() != null;
    }

    /**
     * 在受控污染标记闭包中执行无返回值代码块，退出时无论正常或异常均严格恢复先前现场
     *
     * @param reason   污染原因说明
     * @param runnable 执行任务
     */
    public static void runTainted(String reason, Runnable runnable) {
        Objects.requireNonNull(runnable, "runnable 不能为 null");
        callTainted(reason, () -> {
            runnable.run();
            return null;
        });
    }

    /**
     * 在受控污染标记闭包中执行带返回值代码块，退出时无论正常或异常均严格恢复先前现场
     *
     * @param reason   污染原因说明
     * @param supplier 执行任务
     * @param <T>      返回值类型
     * @return 执行结果
     */
    public static <T> T callTainted(String reason, Supplier<T> supplier) {
        Objects.requireNonNull(supplier, "supplier 不能为 null");
        String previous = TAINTED_REASON.get();
        markContextTainted(reason);
        try {
            return supplier.get();
        } finally {
            if (previous != null) {
                TAINTED_REASON.set(previous);
            } else {
                TAINTED_REASON.remove();
            }
        }
    }

    /**
     * 校验当前线程在切源或跨数据源操作时的上下文隔离性（无期望租户入参）
     * 防卫活跃单连接事务假切源、数据权限/忽略租户/逻辑删除穿透未闭合残留与显式污染状态
     *
     * @throws IllegalStateException 当检测到活跃事务、上下文未闭合残留或上下文被污染时抛出
     */
    public static void validateContextIsolated() {
        validateContextIsolated(null);
    }

    /**
     * 校验当前线程在切源或跨数据源操作时的上下文隔离性（带目标期望租户入参）
     *
     * @param expectedTenantId 期望绑定的租户标识，若为 null 则跳过租户一致性比对
     * @throws IllegalStateException 当检测到活跃事务、上下文未闭合残留、租户不匹配或上下文被污染时抛出
     */
    public static void validateContextIsolated(String expectedTenantId) {
        // 1. 显式上下文污染防卫
        String taintedReason = TAINTED_REASON.get();
        if (taintedReason != null) {
            throw new IllegalStateException("多数据源上下文污染异常: " + taintedReason);
        }

        // 2. 活跃单连接事务假切源防卫（兼容放行 Baomidou @DSTransactional 多源协调事务）
        if (TransactionSynchronizationManager.isActualTransactionActive() && !isDSTransactionActive()) {
            throw new IllegalStateException("多数据源切换异常：当前线程处于活跃事务中（TransactionActive=true），"
                    + "物理连接已被当前事务持有绑定，跨数据源切换将无法生效，存在严重的跨库串读或写错库风险！");
        }

        // 3. 数据权限未闭合残留污染防卫
        if (DataPermissionContextHolder.isSuperAdmin() || DataPermissionContextHolder.isIgnore()) {
            throw new IllegalStateException("多数据源上下文污染异常：检测到数据权限上下文残留（isSuperAdmin="
                    + DataPermissionContextHolder.isSuperAdmin() + ", isIgnore="
                    + DataPermissionContextHolder.isIgnore() + "），跨数据源操作前必须严格清理上下文，防止权限跨库穿透！");
        }

        // 4. 忽略多租户标记未闭合残留防卫
        if (TenantContextHolder.isIgnoreTenant()) {
            throw new IllegalStateException("多数据源上下文污染异常：检测到忽略租户上下文残留（isIgnoreTenant=true），"
                    + "跨数据源操作前必须退出 runWithoutTenant 闭包并清理状态，防止行级租户跨库穿透！");
        }

        // 5. 逻辑删除穿透标记未闭合残留防卫
        if (LogicDeleteContextHolder.isWithDeleted()) {
            throw new IllegalStateException("多数据源上下文污染异常：检测到逻辑删除穿透上下文残留（isWithDeleted=true），"
                    + "跨数据源操作前必须退出 runWithDeleted 闭包，防止已删除记录跨库暴露！");
        }

        // 6. 租户上下文一致性校验
        if (expectedTenantId != null) {
            String currentTenantId = TenantContextHolder.getTenantId();
            if (!Objects.equals(expectedTenantId, currentTenantId)) {
                throw new IllegalStateException("多数据源租户上下文不一致：当前线程租户 ID 为 [" + currentTenantId
                        + "]，与目标期望租户 ID [" + expectedTenantId + "] 不匹配！");
            }
        }
    }

    /**
     * 启动期探针生命周期回调：在所有单例 Bean 初始化完成后自动执行多数据源自检与结合配置属性的差异化诊断
     */
    @Override
    public void afterSingletonsInstantiated() {
        if (applicationContext == null) {
            return;
        }

        Map<String, DataSource> dataSourceBeans;
        try {
            dataSourceBeans = applicationContext.getBeansOfType(DataSource.class);
        } catch (Exception e) {
            log.warn("多数据源协同诊断探针获取 DataSource Bean 异常: {}", e.getMessage());
            return;
        }

        if (dataSourceBeans.isEmpty()) {
            log.debug("未检测到 DataSource 实例，跳过多数据源协同诊断");
            return;
        }

        boolean multiDetected = false;
        List<String> detectedReasons = new ArrayList<>();

        // 解包统计唯一底层物理 DataSource，避免单数据源叠加 Lazy/P6Spy/Seata 包装 Bean 误报，并精准识别被包装的路由源
        Set<DataSource> unwrappedRoots = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Map.Entry<String, DataSource> entry : dataSourceBeans.entrySet()) {
            DataSource ds = entry.getValue();
            if (isRoutingDataSource(ds)) {
                multiDetected = true;
                detectedReasons.add("检测到名为 [" + entry.getKey() + "] 的 DataSource 具备动态路由特征 (类型: "
                        + ds.getClass().getName() + ")");
            }
            DataSource root = unwrapDataSource(ds);
            if (root != null) {
                unwrappedRoots.add(root);
            }
        }

        if (!multiDetected && unwrappedRoots.size() > 1) {
            multiDetected = true;
            detectedReasons.add("检测到 Spring 容器中存在 " + unwrappedRoots.size()
                    + " 个独立物理 DataSource Bean: " + dataSourceBeans.keySet());
        }

        multiDataSourceDetected = multiDetected;

        if (multiDetected) {
            log.info("====== [ateng-boot-mybatis-plus 多数据源协同诊断探针] ======");
            for (String reason : detectedReasons) {
                log.info("环境特征: {}", reason);
            }
            logPropertiesGuidedAdvice();
            log.info("==============================================================");
        } else {
            log.debug("多数据源协同诊断探针检测完成：当前为标准单数据源环境，各项持久层组件健康就绪。");
        }
    }

    /**
     * 结合当前生效的 {@link MybatisPlusProperties} 输出精准差异化风险诊断
     */
    private void logPropertiesGuidedAdvice() {
        boolean tenantEnabled = properties != null && properties.getTenant() != null && properties.getTenant().isEnabled();
        boolean dataPermEnabled = properties != null && properties.getDataPermission() != null && properties.getDataPermission().isEnabled();
        boolean hasStaticIgnoreTables = tenantEnabled
                && properties.getTenant().getIgnoreTables() != null
                && !properties.getTenant().getIgnoreTables().isEmpty();

        if (tenantEnabled && !hasStaticIgnoreTables) {
            log.warn("高危协同提示 [行级多租户]: 当前处于多数据源环境且已开启行级多租户，但 ignore-tables 为空！"
                    + "请确认所有非业务/公共字典/报表库表已通过 ignore-tables、TenantIgnoreTableProvider 或 @IgnoreTenant 放行。");
        } else if (tenantEnabled) {
            log.info("1. [行级多租户] 已开启且配置了 {} 项免过滤表规则，请保持非租户库表清单同步；",
                    properties.getTenant().getIgnoreTables().size());
        } else {
            log.info("1. [行级多租户] 当前未开启行级多租户插件；如后续启用，请注意为公共库表配置放行规则；");
        }

        if (dataPermEnabled) {
            log.info("2. [细粒度数据权限] 已开启，跨库切源前请确保退出 DataPermissionContextHolder 特权闭包；");
        } else {
            log.info("2. [事务切源禁忌] Spring 单连接事务开启后会绑定物理连接，跨库切源须使用 Propagation.REQUIRES_NEW 或 @DSTransactional；");
        }
        log.info("3. [上下文隔离] 跨数据源访问前可调用 DynamicDatasourceGuard.validateContextIsolated() 校验事务、数据权限、租户与逻辑删除上下文纯净性。");
    }

    /**
     * 探测是否处于 Baomidou dynamic-datasource 的 {@code @DSTransactional} 本地多源协调事务中
     */
    private static boolean isDSTransactionActive() {
        try {
            ClassLoader cl = Thread.currentThread().getContextClassLoader();
            if (cl == null) {
                cl = DynamicDatasourceGuard.class.getClassLoader();
            }
            Class<?> txCtxClass = Class.forName(DS_TRANSACTION_CONTEXT_CLASS, false, cl);
            Method getXidMethod = txCtxClass.getMethod("getXID");
            Object xid = getXidMethod.invoke(null);
            return xid instanceof String s && !s.isBlank();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 递归解包代理包装数据源，判断其本身或任意内层是否具备动态路由特征
     *
     * @param ds 数据源对象
     * @return true 表示为动态路由数据源
     */
    private boolean isRoutingDataSource(DataSource ds) {
        if (ds == null) {
            return false;
        }
        Set<DataSource> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        DataSource current = ds;
        for (int depth = 0; current != null && depth < MAX_UNWRAP_DEPTH && visited.add(current); depth++) {
            if (current instanceof AbstractRoutingDataSource) {
                return true;
            }
            String className = current.getClass().getName();
            if (className.contains("RoutingDataSource")
                    || className.contains("DynamicRouting")
                    || className.contains("ShardingSphereDataSource")) {
                return true;
            }
            current = nextWrappedDataSource(current);
        }
        return false;
    }

    /**
     * 解包至最内层物理数据源引用（用于排除单物理库叠加代理 Bean 引发的多数据源误报）
     */
    private DataSource unwrapDataSource(DataSource ds) {
        if (ds == null) {
            return null;
        }
        Set<DataSource> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        DataSource current = ds;
        for (int depth = 0; depth < MAX_UNWRAP_DEPTH && visited.add(current); depth++) {
            DataSource next = nextWrappedDataSource(current);
            if (next == null) {
                return current;
            }
            current = next;
        }
        return current;
    }

    private DataSource nextWrappedDataSource(DataSource current) {
        if (current instanceof DelegatingDataSource delegating) {
            return delegating.getTargetDataSource();
        }
        // 兼容常见第三方包装源（如 Seata DataSourceProxy#getTargetDataSource / P6DataSource#getRealDataSource）
        for (String getter : new String[]{"getTargetDataSource", "getRealDataSource"}) {
            try {
                Method m = current.getClass().getMethod(getter);
                if (DataSource.class.isAssignableFrom(m.getReturnType())) {
                    Object inner = m.invoke(current);
                    if (inner instanceof DataSource innerDs && innerDs != current) {
                        return innerDs;
                    }
                }
            } catch (Throwable ignored) {
                // 非目标包装类静默跳过
            }
        }
        return null;
    }
}
