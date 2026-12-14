package io.github.atengk.boot.workflow.persistence;

import io.github.atengk.boot.core.spi.TenantIgnoreTableProvider;

import java.util.Set;

/**
 * 工作流 7 张持久化表免 MyBatis-Plus 全局行级多租户改写贡献 SPI
 * <p>
 * 刻意保持零 MyBatis-Plus 类依赖：工作流采用引擎内显式 {@code VARCHAR(64) tenant_id} 绑定过滤，
 * 注册本提供者可将逻辑表与动态前缀映射后的物理表全部排除出全球多租户 SQL 改写，
 * 彻底规避 PostgreSQL 下纯数字租户生成 {@code LongValue} 触发列类型不匹配错误。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class WorkflowTenantIgnoreTableProvider implements TenantIgnoreTableProvider {

    private final Set<String> ignoreTables;

    /**
     * 基于有效工作流表前缀构造免拦截表名集合
     *
     * @param tablePrefix 工作流物理表前缀
     */
    public WorkflowTenantIgnoreTableProvider(String tablePrefix) {
        this.ignoreTables = WorkflowTableNames.resolveTenantIgnoreTables(tablePrefix);
    }

    @Override
    public Set<String> getIgnoreTables() {
        return ignoreTables;
    }
}
