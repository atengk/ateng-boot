package io.github.atengk.boot.workflow.enums;

import io.github.atengk.boot.core.enums.IBaseEnum;
import io.github.atengk.boot.core.util.EnumUtil;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 人工审批节点多人协同模式枚举
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
@AllArgsConstructor
public enum SignType implements IBaseEnum<String> {

    /**
     * 单人审批
     */
    SINGLE("SINGLE", "单人审批"),

    /**
     * 多人或签（任一审批人处理即推进并自动取消其余待办）
     */
    OR_SIGN("OR_SIGN", "或签"),

    /**
     * 多人会签（支持全票、比例与固定票数阈值短路裁决）
     */
    AND_SIGN("AND_SIGN", "会签");

    private final String code;
    private final String label;

    /**
     * 根据编码解析枚举实例
     *
     * @param code 编码
     * @return 枚举实例，未匹配返回 null
     */
    public static SignType fromCode(String code) {
        return EnumUtil.fromCode(SignType.class, code).orElse(null);
    }
}
