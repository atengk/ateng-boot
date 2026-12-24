package io.github.atengk.boot.wechat.mp.model;

import io.github.atengk.boot.wechat.mp.enums.WechatMpMiniprogramState;
import io.github.atengk.boot.wechat.mp.exception.WechatMpException;
import io.github.atengk.boot.wechat.mp.exception.WechatMpResultCode;
import lombok.Data;
import lombok.experimental.Accessors;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 微信小程序订阅消息发送（{@code subscribe/send}）请求参数模型
 * 调用方仅需传入扁平 {@code Map<String, String> data} 或通过 {@link #addData(String, String)} 链式填充，
 * 底座序列化时自动封装为微信协议要求的 {@code {"key": {"value": "..."}}} 结构
 *
 * @author Ateng
 * @since 2026-12-24
 */
@Data
@Accessors(chain = true)
public class WechatMpSubscribeMessageRequest {

    /**
     * 接收者（用户）的 openId（必填）
     */
    private String toUser;

    /**
     * 所需下发的订阅模板 ID（必填）
     */
    private String templateId;

    /**
     * 点击模板卡片后的跳转页面（可选）
     */
    private String page;

    /**
     * 跳转小程序类型（可选，默认正式版）
     */
    private WechatMpMiniprogramState miniprogramState;

    /**
     * 进入小程序查看的语言类型（可选，如 zh_CN）
     */
    private String lang;

    /**
     * 模板内容扁平键值对，序列化时自动包装为 {@code {"value": "..."}}
     */
    private Map<String, String> data = new LinkedHashMap<>();

    public static WechatMpSubscribeMessageRequest of(String toUser, String templateId) {
        return new WechatMpSubscribeMessageRequest()
                .setToUser(toUser)
                .setTemplateId(templateId);
    }

    /**
     * 链式追加单条模板变量
     *
     * @param key   模板参数键（如 thing1、time2）
     * @param value 模板参数值
     * @return 当前请求对象
     */
    public WechatMpSubscribeMessageRequest addData(String key, String value) {
        if (this.data == null) {
            this.data = new LinkedHashMap<>();
        }
        this.data.put(key, value);
        return this;
    }

    /**
     * 执行订阅消息前置参数校验
     */
    public void validate() {
        if (toUser == null || toUser.isBlank()) {
            throw new WechatMpException(WechatMpResultCode.INVALID_PARAMETER, "订阅消息接收者 toUser 不能为空");
        }
        if (templateId == null || templateId.isBlank()) {
            throw new WechatMpException(WechatMpResultCode.INVALID_PARAMETER, "订阅消息 templateId 不能为空");
        }
        if (data == null || data.isEmpty()) {
            throw new WechatMpException(WechatMpResultCode.INVALID_PARAMETER, "订阅消息模板内容 data 不能为空");
        }
        for (Map.Entry<String, String> entry : data.entrySet()) {
            if (entry.getKey() == null || entry.getKey().isBlank()) {
                throw new WechatMpException(WechatMpResultCode.INVALID_PARAMETER, "订阅消息模板参数键不能为空");
            }
            if (entry.getValue() == null) {
                throw new WechatMpException(WechatMpResultCode.INVALID_PARAMETER,
                        "订阅消息模板参数 [" + entry.getKey() + "] 的值不能为 null");
            }
        }
    }

    /**
     * 转为微信 {@code subscribe/send} 协议 JSON 请求体映射
     *
     * @return 封装后的微信请求体
     */
    public Map<String, Object> toWechatPayloadMap() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("touser", toUser);
        payload.put("template_id", templateId);
        if (page != null && !page.isBlank()) {
            payload.put("page", page);
        }
        if (miniprogramState != null) {
            payload.put("miniprogram_state", miniprogramState.getCode());
        }
        if (lang != null && !lang.isBlank()) {
            payload.put("lang", lang);
        }
        Map<String, Map<String, String>> wrappedData = new LinkedHashMap<>(data.size());
        for (Map.Entry<String, String> entry : data.entrySet()) {
            wrappedData.put(entry.getKey(), Collections.singletonMap("value", entry.getValue()));
        }
        payload.put("data", wrappedData);
        return payload;
    }
}
