package io.github.atengk.boot.auditdiff.exception;

import io.github.atengk.boot.core.code.IResultCode;
import io.github.atengk.boot.core.exception.BusinessException;

/**
 * 对象变更审计模块受控运行时异常
 * 继承自 {@link BusinessException} 并严格保留原始 {@code cause} 异常链
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class AuditDiffException extends BusinessException {

    private static final long serialVersionUID = 1L;

    /**
     * 基于审计错误码构造异常
     *
     * @param resultCode 审计错误码契约
     */
    public AuditDiffException(IResultCode resultCode) {
        super(requireResultCode(resultCode));
    }

    /**
     * 基于审计错误码与自定义提示文本构造异常
     *
     * @param resultCode 审计错误码契约
     * @param message    自定义错误提示文本
     */
    public AuditDiffException(IResultCode resultCode, String message) {
        super(requireResultCode(resultCode), message);
    }

    /**
     * 基于审计错误码与原始根因构造异常
     *
     * @param resultCode 审计错误码契约
     * @param cause      原始异常
     */
    public AuditDiffException(IResultCode resultCode, Throwable cause) {
        super(requireResultCode(resultCode), cause);
    }

    /**
     * 基于审计错误码、自定义提示文本与原始根因构造异常
     *
     * @param resultCode 审计错误码契约
     * @param message    自定义错误提示文本
     * @param cause      原始异常
     */
    public AuditDiffException(IResultCode resultCode, String message, Throwable cause) {
        super(requireResultCode(resultCode), message, cause);
    }

    private static IResultCode requireResultCode(IResultCode resultCode) {
        return resultCode != null ? resultCode : AuditDiffResultCode.DIFF_COMPUTE_FAILED;
    }
}
