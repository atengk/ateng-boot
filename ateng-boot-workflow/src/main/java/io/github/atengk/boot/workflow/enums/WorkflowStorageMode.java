package io.github.atengk.boot.workflow.enums;

import io.github.atengk.boot.core.enums.IBaseEnum;
import io.github.atengk.boot.core.util.EnumUtil;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 工作流仓储装配模式枚举
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
@AllArgsConstructor
public enum WorkflowStorageMode implements IBaseEnum<String> {

    /**
     * 自适应装配（自定义仓储 Bean > 持久仓储 > 有界内存兜底）
     */
    AUTO("AUTO", "自适应装配"),

    /**
     * 强制要求 MyBatis-Plus 持久仓储或自定义持久化仓储
     */
    MYBATIS_PLUS("MYBATIS_PLUS", "持久仓储模式"),

    /**
     * 仅使用有界内存参考仓储
     */
    IN_MEMORY("IN_MEMORY", "内存参考仓储模式"),

    /**
     * 严格仅允许宿主提供全套自定义仓储 SPI Bean
     */
    CUSTOM_ONLY("CUSTOM_ONLY", "纯自定义仓储模式");

    private final String code;
    private final String label;

    /**
     * 根据编码解析枚举实例
     *
     * @param code 编码
     * @return 枚举实例，未匹配返回 null
     */
    public static WorkflowStorageMode fromCode(String code) {
        return EnumUtil.fromCode(WorkflowStorageMode.class, code).orElse(null);
    }
}
