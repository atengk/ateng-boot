package io.github.atengk.boot.mail.exception;

import io.github.atengk.boot.core.code.IResultCode;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 邮件服务业务响应状态码枚举
 *
 * @author Ateng
 * @since 2026-10-22
 */
@Getter
@AllArgsConstructor
public enum MailResultCode implements IResultCode {

    /**
     * 邮件发送失败
     */
    MAIL_SEND_ERROR(52001, "邮件发送失败"),

    /**
     * 邮件服务器连接超时
     */
    MAIL_CONNECT_TIMEOUT(52002, "邮件服务器连接超时"),

    /**
     * 邮件服务器身份认证失败
     */
    MAIL_AUTHENTICATION_ERROR(52003, "邮件服务器身份认证失败"),

    /**
     * 收件人列表不能为空
     */
    MAIL_RECIPIENT_EMPTY(52004, "收件人列表不能为空"),

    /**
     * 未找到指定的发信账号
     */
    MAIL_ACCOUNT_NOT_FOUND(52005, "未找到指定的发信账号"),

    /**
     * 邮件附件大小超出上限
     */
    MAIL_ATTACHMENT_SIZE_EXCEEDED(52006, "邮件附件大小超出上限"),

    /**
     * 邮件模板渲染失败
     */
    MAIL_TEMPLATE_RENDER_ERROR(52007, "邮件模板渲染失败"),

    /**
     * 邮件总容量超出上限
     */
    MAIL_TOTAL_SIZE_EXCEEDED(52008, "邮件总容量超出上限"),

    /**
     * 邮件地址格式非法
     */
    MAIL_INVALID_ADDRESS(52009, "邮件地址格式非法"),

    /**
     * 邮件发送触发频率限制
     */
    MAIL_RATE_LIMITED(52010, "邮件发送触发频率限制"),

    /**
     * 邮件单日发送配额已用尽
     */
    MAIL_QUOTA_EXCEEDED(52011, "邮件单日发送配额已用尽"),

    /**
     * 重复的邮件发送请求已被幂等拦截
     */
    MAIL_IDEMPOTENT_REJECTED(52012, "重复的邮件发送请求已被幂等拦截");

    private final Integer code;
    private final String msg;
}
