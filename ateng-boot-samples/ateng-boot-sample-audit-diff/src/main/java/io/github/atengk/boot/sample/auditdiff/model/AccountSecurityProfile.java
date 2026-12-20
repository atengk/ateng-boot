package io.github.atengk.boot.sample.auditdiff.model;

import io.github.atengk.boot.auditdiff.annotation.DiffField;
import io.github.atengk.boot.auditdiff.annotation.DiffObject;
import io.github.atengk.boot.core.annotation.FieldSensitive;
import io.github.atengk.boot.core.enums.SensitiveType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 账号安全档案领域模型（集中对照防线 1 PII 脱敏、防线 2 高敏词尾/显式加密熔断与非敏元数据后缀防误杀）
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@DiffObject(bizType = "ACCOUNT_SECURITY", name = "账号安全档案")
public class AccountSecurityProfile {

    /**
     * 绑定手机（防线 1：Core @FieldSensitive 协同脱敏 -> MASKED）
     */
    @FieldSensitive(SensitiveType.MOBILE_PHONE)
    @DiffField(label = "绑定手机", order = 1)
    private String mobile;

    /**
     * 证件号（防线 1：@DiffField.sensitiveType 脱敏 -> MASKED）
     */
    @DiffField(label = "证件号", sensitiveType = SensitiveType.ID_CARD, order = 2)
    private String idCard;

    /**
     * 结算卡号（防线 1：KEEP_HEAD_TAIL 自定义留首尾掩码 -> MASKED）
     */
    @DiffField(label = "结算卡号", sensitiveType = SensitiveType.KEEP_HEAD_TAIL, keepHead = 4, keepTail = 4, order = 3)
    private String bankCard;

    /**
     * 登录口令（防线 2：高敏单词尾 password 自动熔断 -> ENCRYPTED）
     */
    @DiffField(label = "登录口令", order = 4)
    private String loginPassword;

    /**
     * 接口密钥（防线 2：高敏双词尾 secretKey 自动熔断 -> ENCRYPTED）
     */
    @DiffField(label = "接口密钥", order = 5)
    private String apiSecretKey;

    /**
     * Webhook 签名键（防线 2：命中 application.yml extra-sensitive-keywords -> ENCRYPTED）
     */
    @DiffField(label = "Webhook 签名键", order = 6)
    private String webhookKey;

    /**
     * 薪资加密档（防线 2：显式 encrypted = true 保护 -> ENCRYPTED）
     */
    @DiffField(label = "薪资加密档", encrypted = true, order = 7)
    private String salaryCipher;

    /**
     * 密码重试次数（非敏后缀 Count + excluded-sensitive-fields 白名单防误杀 -> NONE 明文记录）
     */
    @DiffField(label = "密码重试次数", order = 8)
    private Integer passwordRetryCount;

    /**
     * 令牌过期时间（内置非敏元数据后缀 Time 自动豁免防误杀 -> NONE 明文记录）
     */
    @DiffField(label = "令牌过期时间", order = 9)
    private LocalDateTime tokenExpireTime;
}
