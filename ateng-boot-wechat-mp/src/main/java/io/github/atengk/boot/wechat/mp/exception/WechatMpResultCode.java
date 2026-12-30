package io.github.atengk.boot.wechat.mp.exception;

import io.github.atengk.boot.core.code.IResultCode;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 微信小程序协议底座专属状态码枚举
 * 独占 {@code 70001 ~ 70999} 号段，与全仓既有模块状态码区间完全隔离
 *
 * @author Ateng
 * @since 2026-12-24
 */
@Getter
@AllArgsConstructor
public enum WechatMpResultCode implements IResultCode {

    /**
     * 请求参数缺失或超出微信小程序协议约束
     */
    INVALID_PARAMETER(70001, "请求参数缺失或超出微信小程序协议约束"),

    /**
     * 未找到指定微信小程序应用配置
     */
    APP_NOT_FOUND(70002, "未找到指定微信小程序应用配置"),

    /**
     * 微信小程序应用配置已停用
     */
    APP_DISABLED(70003, "微信小程序应用配置已停用"),

    /**
     * 微信小程序应用或基础地址配置非法
     */
    CONFIG_INVALID(70004, "微信小程序应用或基础地址配置非法"),

    /**
     * 获取或刷新微信小程序访问令牌失败
     */
    ACCESS_TOKEN_FETCH_FAILED(70005, "获取或刷新微信小程序访问令牌失败"),

    /**
     * 微信小程序登录凭证换码失败
     */
    CODE2SESSION_FAILED(70006, "微信小程序登录凭证换码失败"),

    /**
     * 获取微信小程序手机号失败或水印归属校验不通过
     */
    PHONE_NUMBER_FETCH_FAILED(70007, "获取微信小程序手机号失败或水印归属校验不通过"),

    /**
     * 生成微信小程序码失败或响应超出安全体积上限
     */
    QRCODE_GENERATE_FAILED(70008, "生成微信小程序码失败或响应超出安全体积上限"),

    /**
     * 发送微信小程序订阅消息失败
     */
    SUBSCRIBE_MESSAGE_SEND_FAILED(70009, "发送微信小程序订阅消息失败"),

    /**
     * 微信开放接口返回业务错误
     */
    WECHAT_API_ERROR(70010, "微信开放接口返回业务错误"),

    /**
     * 调用微信接口网络异常、超时或遭遇非法重定向
     */
    HTTP_INVOCATION_FAILED(70011, "调用微信接口网络异常、超时或遭遇非法重定向"),

    /**
     * 触发微信接口调用频率限制
     */
    RATE_LIMITED(70012, "触发微信接口调用频率限制");

    private final Integer code;
    private final String msg;
}
