package io.github.atengk.boot.sample.mfa.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 单条恢复码与哈希值比对验证请求参数
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
public class RecoveryVerifySingleRequest {

    /**
     * 待校验的明文恢复码
     */
    @NotBlank(message = "rawCode 不能为空")
    private String rawCode;

    /**
     * 持久化存储的 PBKDF2 哈希值
     */
    @NotBlank(message = "hashedCode 不能为空")
    private String hashedCode;
}
