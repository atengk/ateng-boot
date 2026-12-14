package io.github.atengk.boot.auditdiff.exception;

import io.github.atengk.boot.core.code.IResultCode;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 对象变更审计模块专属业务状态码枚举 (66001 ~ 66999)
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
@AllArgsConstructor
public enum AuditDiffResultCode implements IResultCode {

    /**
     * 审计比对请求参数非法
     */
    INVALID_PARAMETER(66001, "审计比对参数非法"),

    /**
     * 审计比对配置参数非法
     */
    CONFIG_INVALID(66002, "审计比对配置参数非法"),

    /**
     * 不支持的对象比对类型或对象类型不兼容
     */
    UNSUPPORTED_TYPE(66003, "不支持的对象比对类型"),

    /**
     * 复合集合元素缺少指定的 elementKey 主键属性
     */
    ELEMENT_KEY_NOT_FOUND(66004, "复合集合元素未找到指定主键属性"),

    /**
     * 对象变更差异计算失败
     */
    DIFF_COMPUTE_FAILED(66005, "对象变更差异计算失败"),

    /**
     * 变更审计记录分发失败
     */
    DISPATCH_FAILED(66006, "变更审计记录分发失败");

    /**
     * 业务状态码
     */
    private final Integer code;

    /**
     * 默认错误描述
     */
    private final String msg;
}
