package io.github.atengk.boot.sample.oauth2.server.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 登录后凭 {@code auth_req_id} 恢复授权流程请求 DTO
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ConsentResumeRequest {

    /**
     * 授权端点跳转携带的临时授权请求标识
     */
    @NotBlank(message = "authReqId 不能为空")
    private String authReqId;
}
