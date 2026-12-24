package io.github.atengk.boot.wechat.mp.exception;

import io.github.atengk.boot.core.code.IResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import lombok.Getter;

/**
 * 微信小程序协议语义化异常
 * 附加可选 {@code appKey}、微信原生 {@code wechatErrCode} 与脱敏后的 {@code wechatErrMsg}，
 * 严禁在异常消息或附带字段中携带任何密钥、访问令牌或含敏感查询串的完整 URL
 *
 * @author Ateng
 * @since 2026-12-24
 */
@Getter
public class WechatMpException extends BusinessException {

    private static final long serialVersionUID = 1L;

    /**
     * 关联的逻辑应用路由键（可选）
     */
    private final String appKey;

    /**
     * 微信开放接口返回的原生错误码（可选）
     */
    private final Integer wechatErrCode;

    /**
     * 微信开放接口返回的脱敏错误描述（可选）
     */
    private final String wechatErrMsg;

    public WechatMpException(IResultCode resultCode) {
        this(resultCode, null, null, null, null, null);
    }

    public WechatMpException(IResultCode resultCode, String msg) {
        this(resultCode, msg, null, null, null, null);
    }

    public WechatMpException(IResultCode resultCode, String msg, Throwable cause) {
        this(resultCode, msg, cause, null, null, null);
    }

    public WechatMpException(IResultCode resultCode,
                             String msg,
                             String appKey,
                             Integer wechatErrCode,
                             String wechatErrMsg) {
        this(resultCode, msg, null, appKey, wechatErrCode, wechatErrMsg);
    }

    public WechatMpException(IResultCode resultCode,
                             String msg,
                             Throwable cause,
                             String appKey,
                             Integer wechatErrCode,
                             String wechatErrMsg) {
        super(resultCode, msg, cause);
        this.appKey = appKey;
        this.wechatErrCode = wechatErrCode;
        this.wechatErrMsg = wechatErrMsg;
    }
}
