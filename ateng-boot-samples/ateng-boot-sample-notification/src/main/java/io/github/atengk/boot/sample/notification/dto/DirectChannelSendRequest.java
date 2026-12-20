package io.github.atengk.boot.sample.notification.dto;

import io.github.atengk.boot.notification.model.Platform;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * 临时直传渠道连通性试发请求传输对象（不写入全局注册中心）
 *
 * @author Ateng
 * @since 2026-12-10
 */
@Data
public class DirectChannelSendRequest implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 试发渠道临时标识名称（默认 preview-channel）
     */
    private String channelName = "preview-channel";

    /**
     * 目标协同平台类型
     */
    @NotNull(message = "协同平台类型不能为空")
    private Platform platform;

    /**
     * 待验证的 Webhook 推送地址
     */
    @NotBlank(message = "Webhook 地址不能为空")
    private String webhook;

    /**
     * 加签密钥（可选）
     */
    private String secret;

    /**
     * 试发验证消息正文
     */
    @NotBlank(message = "试发消息正文不能为空")
    private String content;

    /**
     * 是否使用异步直发重载，默认 false
     */
    private boolean async = false;
}
