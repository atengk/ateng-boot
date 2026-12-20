package io.github.atengk.boot.mfa.enums;

import io.github.atengk.boot.core.enums.IBaseEnum;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 分布式防重放存储故障时的降级策略枚举
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Getter
@AllArgsConstructor
public enum MfaReplayFailurePolicy implements IBaseEnum<String> {

    /**
     * 故障关闭（默认）：Redis 不可用时抛出受控异常阻断验证，严防重放保护静默失效
     */
    FAIL_CLOSED("FAIL_CLOSED", "防重放存储异常时阻断放行"),

    /**
     * 故障放行：Redis 不可用时记录告警日志并允许已验算通过的 TOTP 放行，优先保障业务可用性
     */
    FAIL_OPEN("FAIL_OPEN", "防重放存储异常时记录告警并降级放行");

    private final String code;
    private final String label;
}
