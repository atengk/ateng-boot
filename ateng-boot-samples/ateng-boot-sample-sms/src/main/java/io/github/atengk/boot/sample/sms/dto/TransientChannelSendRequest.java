package io.github.atengk.boot.sample.sms.dto;

import io.github.atengk.boot.sms.model.SmsSupplier;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

import java.util.Map;

/**
 * 临时渠道凭据直发测试请求传输对象
 * <p>
 * 仅封装管理后台保存渠道配置前的连通性预检参数，绝不注册写入 SmsChannelRegistry 或触发熔断/配额污染。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@ToString(exclude = {"accessKeySecret"})
public class TransientChannelSendRequest {

    /**
     * 临时测试目标手机号
     */
    @NotBlank(message = "目标手机号不能为空")
    @Pattern(regexp = "^(\\+?86)?1[3-9]\\d{9}$", message = "手机号格式不正确")
    private String phone;

    /**
     * 临时展示渠道标识（可选，为空时由底座默认标注 transient-channel）
     */
    private String channelName;

    /**
     * 短信云厂商服务商类型
     */
    @NotNull(message = "云厂商类型不能为空")
    private SmsSupplier supplier;

    /**
     * 扩展自定义驱动唯一编码（可选，supplier=CUSTOM 时用于路由至多自定义驱动）
     */
    private String providerCode;

    /**
     * 访问密钥 AccessKeyId / SecretId
     */
    private String accessKeyId;

    /**
     * 访问密钥 AccessKeySecret / SecretKey（脱敏输出，禁止打印日志）
     */
    private String accessKeySecret;

    /**
     * 测试默认签名
     */
    private String signName;

    /**
     * 渠道级默认物理模板编码
     */
    private String defaultTemplateId;

    /**
     * 请求覆盖物理模板编码
     */
    private String templateId;

    /**
     * 无模板纯文本测试正文（适用于 Mock / 云片等支持纯文本网关）
     */
    private String content;

    /**
     * 应用 ID（部分厂商如腾讯、云信等需要）
     */
    private String appId;

    /**
     * 区域标识
     */
    private String region;

    /**
     * 自定义网关地址
     */
    private String endpoint;

    /**
     * 模板动态参数变量键值对
     */
    private Map<String, String> params;

    /**
     * 业务追踪流水号
     */
    private String bizId;
}
