package io.github.atengk.boot.core.exception;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.code.IResultCode;
import lombok.Getter;

import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.Serial;
import java.util.Arrays;

/**
 * 业务受控运行时异常体系
 *
 * @author Ateng
 * @since 2026-10-15
 */
@Getter
public class BusinessException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 业务状态码
     */
    private final Integer code;

    /**
     * 错误提示信息
     */
    private final String msg;

    /**
     * 绑定的状态码协议契约对象
     */
    private final IResultCode resultCode;

    private final boolean writableStackTrace;

    /**
     * 可选跨进程链路追踪标识（用于 RPC/Feign 反序列化远端异常时透传原始 traceId）
     */
    private String traceId;

    /**
     * 可选国际化消息键（默认在基于 IResultCode 且未自定义文案时推导为 {@link IResultCode#getMessageKey()}）
     */
    private String messageKey;

    /**
     * 可选国际化消息格式化参数
     */
    private Object[] args;

    /**
     * 是否由调用方显式传入自定义覆写文案（true 表示显式自定义拼接文案，false 表示基于 IResultCode 默认文案）
     */
    private final boolean customMessage;

    /**
     * 标识构造阶段是否已完成（确保 super() 期间允许采集可写堆栈，构造完成后轻量模式零锁短路返回 this）
     */
    private transient boolean initialized;

    /**
     * 基于预置状态码契约构造（默认无堆栈轻量模式）
     *
     * @param resultCode 状态码对象
     */
    public BusinessException(IResultCode resultCode) {
        this(resultCode, null, null, false);
    }

    /**
     * 基于状态码契约与根因异常构造（默认保留堆栈以保障因果链可追踪）
     *
     * @param resultCode 状态码对象
     * @param cause      原始异常
     */
    public BusinessException(IResultCode resultCode, Throwable cause) {
        this(resultCode, null, cause, cause != null);
    }

    /**
     * 基于状态码契约与自定义提示信息构造（默认无堆栈轻量模式）
     *
     * @param resultCode 状态码对象
     * @param msg        自定义提示信息
     */
    public BusinessException(IResultCode resultCode, String msg) {
        this(resultCode, msg, null, false);
    }

    /**
     * 基于状态码契约、自定义提示信息与根因异常构造（默认保留堆栈）
     *
     * @param resultCode 状态码对象
     * @param msg        自定义提示信息
     * @param cause      原始异常
     */
    public BusinessException(IResultCode resultCode, String msg, Throwable cause) {
        this(resultCode, msg, cause, cause != null);
    }

    /**
     * 基于状态码契约、自定义提示信息、根因异常与可写堆栈开关全量构造
     *
     * @param resultCode         状态码对象
     * @param msg                自定义提示信息
     * @param cause              原始异常
     * @param writableStackTrace 是否写入并保留调用栈轨迹
     */
    public BusinessException(IResultCode resultCode, String msg, Throwable cause, boolean writableStackTrace) {
        this(resultCode != null ? resultCode.getCode() : CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                resolveMessage(resultCode, msg),
                resultCode,
                msg != null,
                cause,
                writableStackTrace);
    }

    /**
     * 基于状态码契约、自定义提示信息、根因异常、可写堆栈开关与国际化消息键全量构造
     *
     * @param resultCode         状态码对象
     * @param msg                自定义提示信息（null 时回退使用状态码默认文案）
     * @param cause              原始异常
     * @param writableStackTrace 是否写入并保留调用栈轨迹
     * @param messageKey         国际化消息键（空白串归一化为 null）
     * @param args               国际化消息格式化参数
     */
    public BusinessException(IResultCode resultCode,
                             String msg,
                             Throwable cause,
                             boolean writableStackTrace,
                             String messageKey,
                             Object... args) {
        this(resultCode != null ? resultCode.getCode() : CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                resolveMessage(resultCode, msg),
                resultCode,
                msg != null,
                cause,
                writableStackTrace);
        // 仅当调用方显式传入非空 messageKey 时覆盖推导值，避免传入 null 时意外抹除由 IResultCode 推导出的默认键
        if (messageKey != null) {
            withMessageKey(messageKey, args);
        } else if (args != null && args.length > 0) {
            withArgs(args);
        }
    }

    /**
     * 基于自定义错误码与描述文案构造（默认无堆栈轻量模式）
     *
     * @param code 业务状态码
     * @param msg  提示信息
     */
    public BusinessException(Integer code, String msg) {
        this(code, msg, null, false);
    }

    /**
     * 基于自定义错误码、描述文案与根因异常构造（默认保留堆栈以保障因果链可追踪）
     *
     * @param code  业务状态码
     * @param msg   提示信息
     * @param cause 原始异常
     */
    public BusinessException(Integer code, String msg, Throwable cause) {
        this(code, msg, cause, cause != null);
    }

    /**
     * 基于自定义错误码、描述文案、根因异常与可写堆栈开关全量构造
     *
     * @param code               业务状态码
     * @param msg                提示信息
     * @param cause              原始异常
     * @param writableStackTrace 是否写入并保留调用栈轨迹
     */
    public BusinessException(Integer code, String msg, Throwable cause, boolean writableStackTrace) {
        this(code, msg, null, msg != null, cause, writableStackTrace);
    }

    /**
     * 基于提示信息构造（默认业务错误码 500，无堆栈轻量模式，绑定预置契约）
     *
     * @param msg 提示信息
     */
    public BusinessException(String msg) {
        this(CommonResultCode.INTERNAL_SERVER_ERROR, msg);
    }

    /**
     * 基于提示信息与根因异常构造（默认业务错误码 500，保留堆栈，绑定预置契约）
     *
     * @param msg   提示信息
     * @param cause 原始异常
     */
    public BusinessException(String msg, Throwable cause) {
        this(CommonResultCode.INTERNAL_SERVER_ERROR, msg, cause);
    }

    private BusinessException(Integer code,
                              String msg,
                              IResultCode resultCode,
                              boolean customMessage,
                              Throwable cause,
                              boolean writableStackTrace) {
        super(msg, cause, true, writableStackTrace);
        this.code = code != null ? code : CommonResultCode.INTERNAL_SERVER_ERROR.getCode();
        this.msg = msg;
        this.resultCode = resultCode;
        this.customMessage = customMessage;
        this.messageKey = (!customMessage && resultCode != null) ? normalizeText(resultCode.getMessageKey()) : null;
        this.writableStackTrace = writableStackTrace;
        this.initialized = true;
    }

    /**
     * 覆写堆栈采集且显式不声明 {@code synchronized}，轻量业务中断模式下直接返回自身，杜绝 JDK 21+ 虚拟线程 Carrier Pinning
     *
     * @return 当前异常实例
     */
    @Override
    public Throwable fillInStackTrace() {
        if (!this.initialized || this.writableStackTrace) {
            return super.fillInStackTrace();
        }
        return this;
    }

    @Serial
    private void readObject(ObjectInputStream in) throws IOException, ClassNotFoundException {
        in.defaultReadObject();
        this.initialized = true;
    }

    private static String resolveMessage(IResultCode resultCode, String customMsg) {
        if (customMsg != null) {
            return customMsg;
        }
        return resultCode != null ? resultCode.getMsg() : CommonResultCode.INTERNAL_SERVER_ERROR.getMsg();
    }

    private static String normalizeText(String text) {
        return (text != null && !text.isBlank()) ? text.trim() : null;
    }

    private static Object[] copyArgs(Object[] args) {
        return (args != null && args.length > 0) ? Arrays.copyOf(args, args.length) : null;
    }

    /**
     * 获取国际化消息格式化参数副本（防御性拷贝，避免外部篡改内部状态）
     *
     * @return 参数数组副本；未设置参数时返回 null
     */
    public Object[] getArgs() {
        return copyArgs(this.args);
    }

    /**
     * 链式绑定可选的跨进程链路追踪标识（空白字符串归一化为 null）
     *
     * @param traceId 远端或跨进程透传的链路追踪标识
     * @return 当前异常实例
     */
    public BusinessException withTraceId(String traceId) {
        this.traceId = normalizeText(traceId);
        return this;
    }

    /**
     * 链式绑定可选的国际化消息键与格式化参数（空白消息键归一化为 null，参数执行防御性拷贝）
     *
     * @param messageKey 国际化消息键
     * @param args       国际化消息格式化参数
     * @return 当前异常实例
     */
    public BusinessException withMessageKey(String messageKey, Object... args) {
        this.messageKey = normalizeText(messageKey);
        this.args = copyArgs(args);
        return this;
    }

    /**
     * 链式绑定可选的国际化消息格式化参数（执行防御性拷贝，保留既有 messageKey）
     *
     * @param args 国际化消息格式化参数
     * @return 当前异常实例
     */
    public BusinessException withArgs(Object... args) {
        this.args = copyArgs(args);
        return this;
    }
}
