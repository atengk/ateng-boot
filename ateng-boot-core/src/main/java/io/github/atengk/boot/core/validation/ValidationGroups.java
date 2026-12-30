package io.github.atengk.boot.core.validation;

import jakarta.validation.groups.Default;

/**
 * 通用 JSR-303 / Jakarta Validation 校验分组契约标准件
 * 集中收敛全团队高频通用的分组 Marker 接口，避免各子系统与领域模块私有化空类定义。
 * <p>
 * <b>重要提示：</b>基础分组（{@link Create}、{@link Update}、{@link Query}、{@link Status}、{@link Delete} 等）
 * 刻意不继承 {@link Default} 以保证严格分组隔离；若希望同时触发未显式指定 {@code groups} 的默认约束，
 * 请使用 {@code @Validated({ValidationGroups.Create.class, Default.class})} 或组合分组
 * {@link CreateWithDefault} / {@link UpdateWithDefault}。
 *
 * @author Ateng
 * @since 2026-10-17
 */
public final class ValidationGroups {

    private ValidationGroups() {
    }

    /**
     * 新增操作校验分组（例如主键 ID 为空，必填业务属性校验）
     */
    public interface Create {
    }

    /**
     * 更新操作校验分组（例如主键 ID 必填，部分修改字段校验）
     */
    public interface Update {
    }

    /**
     * 查询操作校验分组（例如分页查询、范围检索参数校验）
     */
    public interface Query {
    }

    /**
     * 状态变更校验分组（例如启用/禁用、审核驳回等状态流转参数校验）
     */
    public interface Status {
    }

    /**
     * 删除操作校验分组（例如批量删除 ID 校验或防误删原因校验）
     */
    public interface Delete {
    }

    /**
     * 数据导入操作校验分组（例如 Excel / 外部同步批量入库校验）
     */
    public interface Import {
    }

    /**
     * 批量操作校验分组（例如批量审批、批量修改集合入参校验）
     */
    public interface Batch {
    }

    /**
     * 新增 + 默认分组组合契约（同时触发 {@link Create} 与未标注 {@code groups} 的 {@link Default} 约束）
     */
    public interface CreateWithDefault extends Create, Default {
    }

    /**
     * 更新 + 默认分组组合契约（同时触发 {@link Update} 与未标注 {@code groups} 的 {@link Default} 约束）
     */
    public interface UpdateWithDefault extends Update, Default {
    }
}
