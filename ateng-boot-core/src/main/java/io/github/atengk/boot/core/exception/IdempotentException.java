package io.github.atengk.boot.core.exception;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.code.IResultCode;

import java.io.Serial;

/**
 * 跨中间件与业务防重幂等拦截异常
 * 当接口或消息监听器检测到重复提交、重复消息投递或业务唯一键冲突时抛出
 *
 * @author Ateng
 * @since 2026-10-21
 */
public class IdempotentException extends BusinessException {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 使用默认重复提交状态码与文案构造幂等拦截异常
     */
    public IdempotentException() {
        super(CommonResultCode.REPEAT_SUBMIT);
    }

    /**
     * 使用默认重复提交状态码与自定义提示信息构造幂等拦截异常
     *
     * @param message 自定义提示信息
     */
    public IdempotentException(String message) {
        super(CommonResultCode.REPEAT_SUBMIT, message);
    }

    /**
     * 使用默认重复提交状态码、自定义提示信息与根因异常构造幂等拦截异常
     *
     * @param message 自定义提示信息
     * @param cause   原始根因异常
     */
    public IdempotentException(String message, Throwable cause) {
        super(CommonResultCode.REPEAT_SUBMIT, message, cause);
    }

    /**
     * 使用指定状态码契约构造幂等拦截异常
     *
     * @param resultCode 状态码对象
     */
    public IdempotentException(IResultCode resultCode) {
        super(resultCode != null ? resultCode : CommonResultCode.REPEAT_SUBMIT);
    }

    /**
     * 使用指定状态码契约与自定义提示信息构造幂等拦截异常
     *
     * @param resultCode 状态码对象
     * @param message    自定义提示信息
     */
    public IdempotentException(IResultCode resultCode, String message) {
        super(resultCode != null ? resultCode : CommonResultCode.REPEAT_SUBMIT, message);
    }

    /**
     * 使用指定状态码契约、自定义提示信息与根因异常构造幂等拦截异常
     *
     * @param resultCode 状态码对象
     * @param message    自定义提示信息
     * @param cause      原始根因异常
     */
    public IdempotentException(IResultCode resultCode, String message, Throwable cause) {
        super(resultCode != null ? resultCode : CommonResultCode.REPEAT_SUBMIT, message, cause);
    }

    @Override
    public IdempotentException withTraceId(String traceId) {
        super.withTraceId(traceId);
        return this;
    }

    @Override
    public IdempotentException withMessageKey(String messageKey, Object... args) {
        super.withMessageKey(messageKey, args);
        return this;
    }

    @Override
    public IdempotentException withArgs(Object... args) {
        super.withArgs(args);
        return this;
    }
}
