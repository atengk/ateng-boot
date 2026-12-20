package io.github.atengk.boot.workflow.enums;

import io.github.atengk.boot.core.enums.IBaseEnum;
import io.github.atengk.boot.core.util.EnumUtil;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 流程执行令牌状态枚举
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
@AllArgsConstructor
public enum ExecutionTokenStatus implements IBaseEnum<String> {

    /**
     * 活跃推进中
     */
    ACTIVE("ACTIVE", "活跃"),

    /**
     * 已抵达并行汇聚栅栏等待兄弟分支
     */
    WAITING_JOIN("WAITING_JOIN", "等待汇聚"),

    /**
     * 已正常汇聚或结束消费
     */
    COMPLETED("COMPLETED", "已完成"),

    /**
     * 因驳回、撤回、退回或强终被安全注销
     */
    CANCELLED("CANCELLED", "已注销");

    private final String code;
    private final String label;

    /**
     * 判断令牌是否仍处于未决态（ACTIVE 或 WAITING_JOIN）
     *
     * @return true 表示未决
     */
    public boolean isOpen() {
        return this == ACTIVE || this == WAITING_JOIN;
    }

    /**
     * 根据编码解析枚举实例
     *
     * @param code 编码
     * @return 枚举实例，未匹配返回 null
     */
    public static ExecutionTokenStatus fromCode(String code) {
        return EnumUtil.fromCode(ExecutionTokenStatus.class, code).orElse(null);
    }
}
