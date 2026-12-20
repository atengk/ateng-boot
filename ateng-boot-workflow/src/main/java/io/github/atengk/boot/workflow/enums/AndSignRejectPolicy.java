package io.github.atengk.boot.workflow.enums;

import io.github.atengk.boot.core.enums.IBaseEnum;
import io.github.atengk.boot.core.util.EnumUtil;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 会签否决触发策略枚举
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
@AllArgsConstructor
public enum AndSignRejectPolicy implements IBaseEnum<String> {

    /**
     * 不可达阈值即失败（默认：当剩余待办数 + 已同意数 < 所需阈值时立即驳回终止）
     */
    IMPOSSIBLE_TO_PASS("IMPOSSIBLE_TO_PASS", "不可达阈值即失败"),

    /**
     * 一票否决（任一成员驳回即立即终止）
     */
    ANY_REJECT("ANY_REJECT", "一票否决");

    private final String code;
    private final String label;

    /**
     * 根据编码解析枚举实例
     *
     * @param code 编码
     * @return 枚举实例，未匹配返回 null
     */
    public static AndSignRejectPolicy fromCode(String code) {
        return EnumUtil.fromCode(AndSignRejectPolicy.class, code).orElse(null);
    }
}
