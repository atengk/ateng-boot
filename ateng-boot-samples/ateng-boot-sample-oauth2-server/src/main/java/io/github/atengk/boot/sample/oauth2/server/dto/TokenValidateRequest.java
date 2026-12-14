package io.github.atengk.boot.sample.oauth2.server.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 进程内不透明访问令牌校验请求 DTO
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TokenValidateRequest {

    /**
     * 待校验的原始不透明 Bearer 访问令牌
     */
    @NotBlank(message = "accessToken 不能为空")
    private String accessToken;
}
