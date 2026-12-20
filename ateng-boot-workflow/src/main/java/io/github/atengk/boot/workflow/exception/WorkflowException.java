package io.github.atengk.boot.workflow.exception;

import io.github.atengk.boot.core.exception.BusinessException;

/**
 * 工作流基础设施领域受控业务异常
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class WorkflowException extends BusinessException {

    private static final long serialVersionUID = 1L;

    /**
     * 基于工作流状态码构造异常
     *
     * @param resultCode 工作流状态码
     */
    public WorkflowException(WorkflowResultCode resultCode) {
        super(resultCode);
    }

    /**
     * 基于工作流状态码与自定义提示构造异常
     *
     * @param resultCode 工作流状态码
     * @param msg        自定义提示信息
     */
    public WorkflowException(WorkflowResultCode resultCode, String msg) {
        super(resultCode, msg);
    }

    /**
     * 基于工作流状态码与根因构造异常（保留因果链）
     *
     * @param resultCode 工作流状态码
     * @param cause      原始异常
     */
    public WorkflowException(WorkflowResultCode resultCode, Throwable cause) {
        super(resultCode, cause);
    }

    /**
     * 基于工作流状态码、自定义提示与根因构造异常（保留因果链）
     *
     * @param resultCode 工作流状态码
     * @param msg        自定义提示信息
     * @param cause      原始异常
     */
    public WorkflowException(WorkflowResultCode resultCode, String msg, Throwable cause) {
        super(resultCode, msg, cause);
    }
}
