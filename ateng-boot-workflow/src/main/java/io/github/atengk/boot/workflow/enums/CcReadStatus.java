package io.github.atengk.boot.workflow.enums;

import io.github.atengk.boot.core.enums.IBaseEnum;
import io.github.atengk.boot.core.util.EnumUtil;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 抄送记录阅读状态枚举
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
@AllArgsConstructor
public enum CcReadStatus implements IBaseEnum<String> {

    /**
     * 未读
     */
    UNREAD("UNREAD", "未读"),

    /**
     * 已读
     */
    READ("READ", "已读");

    private final String code;
    private final String label;

    /**
     * 根据编码解析枚举实例
     *
     * @param code 编码
     * @return 枚举实例，未匹配返回 null
     */
    public static CcReadStatus fromCode(String code) {
        return EnumUtil.fromCode(CcReadStatus.class, code).orElse(null);
    }
}
