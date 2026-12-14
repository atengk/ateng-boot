package io.github.atengk.boot.sample.auditdiff.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

/**
 * 账号安全档案变更请求 DTO（演示三道 Fail-Safe 安全防线对照与非敏元数据防误杀）
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
public class AccountSecurityDiffRequest {

    /**
     * 变更后绑定手机（防线 1：MASKED）
     */
    @NotBlank(message = "绑定手机不能为空")
    private String newMobile = "13911112222";

    /**
     * 变更后证件号（防线 1：MASKED）
     */
    @NotBlank(message = "证件号不能为空")
    private String newIdCard = "110101199203084321";

    /**
     * 变更后结算卡号（防线 1：MASKED）
     */
    @NotBlank(message = "结算卡号不能为空")
    private String newBankCard = "6222021001122334455";

    /**
     * 变更后登录口令（防线 2 词尾自动熔断：ENCRYPTED）
     */
    @NotBlank(message = "登录口令不能为空")
    private String newLoginPassword = "DemoPassword@2026";

    /**
     * 变更后接口密钥（防线 2 双词尾自动熔断：ENCRYPTED）
     */
    @NotBlank(message = "接口密钥不能为空")
    private String newApiSecretKey = "demo-api-secret-v2";

    /**
     * 变更后 Webhook 签名键（防线 2 扩展关键词熔断：ENCRYPTED）
     */
    @NotBlank(message = "Webhook 签名键不能为空")
    private String newWebhookKey = "demo-wh-key-v2";

    /**
     * 变更后薪资加密档（防线 2 显式 encrypted=true：ENCRYPTED）
     */
    @NotBlank(message = "薪资加密档不能为空")
    private String newSalaryCipher = "ENC_V2_SAMPLE_28000";

    /**
     * 密码重试次数（非敏元数据字段防误杀：NONE）
     */
    @NotNull(message = "密码重试次数不能为空")
    @Min(value = 0, message = "密码重试次数不能小于 0")
    private Integer newPasswordRetryCount = 2;

    /**
     * 是否顺延令牌过期时间（非敏元数据字段防误杀：NONE）
     */
    private boolean extendTokenExpire = true;
}
