package io.github.atengk.boot.sample.wechat.mp.dto;

import io.github.atengk.boot.wechat.mp.enums.WechatMpMiniprogramState;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 订单发货订阅消息下发请求 DTO
 *
 * @author Ateng
 * @since 2026-12-24
 */
@Data
public class OrderShipmentNoticeRequest {

    /**
     * 可选逻辑应用路由键；留空时路由至 default-app-key
     */
    private String appKey;

    /**
     * 接收用户 openId
     */
    @NotBlank(message = "toUser 不能为空")
    private String toUser;

    /**
     * 微信订阅消息模板 ID
     */
    @NotBlank(message = "templateId 不能为空")
    private String templateId;

    /**
     * 点击卡片跳转页面路径
     */
    private String page;

    /**
     * 跳转小程序版本类型
     */
    private WechatMpMiniprogramState miniprogramState;

    /**
     * 订单编号
     */
    @NotBlank(message = "orderNo 不能为空")
    private String orderNo;

    /**
     * 承运物流公司
     */
    @NotBlank(message = "expressCompany 不能为空")
    private String expressCompany;

    /**
     * 物流运单号
     */
    @NotBlank(message = "trackingNo 不能为空")
    private String trackingNo;
}
