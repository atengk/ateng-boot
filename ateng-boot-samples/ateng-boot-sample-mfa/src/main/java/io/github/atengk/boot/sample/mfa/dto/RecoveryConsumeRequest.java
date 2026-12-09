package io.github.atengk.boot.sample.mfa.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 账户紧急恢复码核销请求参数
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
public class RecoveryConsumeRequest {

    /**
     * 账户主体标识
     */
    @NotBlank(message = "subjectKey 不能为空")
    private String subjectKey;

    /**
     * 用户输入的一次性恢复码明文
     */
    @NotBlank(message = "rawCode 不能为空")
    private String rawCode;
}
