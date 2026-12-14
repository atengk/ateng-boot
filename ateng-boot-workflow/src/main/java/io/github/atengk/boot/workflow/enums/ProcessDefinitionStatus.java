package io.github.atengk.boot.workflow.enums;

import io.github.atengk.boot.core.enums.IBaseEnum;
import io.github.atengk.boot.core.util.EnumUtil;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 流程定义主模板状态枚举
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
@AllArgsConstructor
public enum ProcessDefinitionStatus implements IBaseEnum<String> {

    /**
     * 草稿态（未发布，禁止发起新实例）
     */
    DRAFT("DRAFT", "草稿"),

    /**
     * 已发布态（可正常发起新实例）
     */
    PUBLISHED("PUBLISHED", "已发布"),

    /**
     * 已挂起态（禁止发起新实例，在途实例不受影响）
     */
    SUSPENDED("SUSPENDED", "已挂起");

    private final String code;
    private final String label;

    /**
     * 根据编码解析枚举实例
     *
     * @param code 编码
     * @return 枚举实例，未匹配返回 null
     */
    public static ProcessDefinitionStatus fromCode(String code) {
        return EnumUtil.fromCode(ProcessDefinitionStatus.class, code).orElse(null);
    }
}
