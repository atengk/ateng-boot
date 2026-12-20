package io.github.atengk.boot.workflow.enums;

import io.github.atengk.boot.core.enums.IBaseEnum;
import io.github.atengk.boot.core.util.EnumUtil;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 并行网关角色枚举（分叉 / 汇聚）
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
@AllArgsConstructor
public enum ParallelGatewayRole implements IBaseEnum<String> {

    /**
     * 并行分叉网关（多分支扇出）
     */
    FORK("FORK", "并行分叉"),

    /**
     * 并行汇聚栅栏（多分支归并）
     */
    JOIN("JOIN", "并行汇聚");

    private final String code;
    private final String label;

    /**
     * 根据编码解析枚举实例
     *
     * @param code 编码
     * @return 枚举实例，未匹配返回 null
     */
    public static ParallelGatewayRole fromCode(String code) {
        return EnumUtil.fromCode(ParallelGatewayRole.class, code).orElse(null);
    }
}
