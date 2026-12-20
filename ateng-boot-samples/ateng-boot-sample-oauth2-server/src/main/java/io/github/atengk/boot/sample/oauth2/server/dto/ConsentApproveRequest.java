package io.github.atengk.boot.sample.oauth2.server.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * SPA 同意页批准授权请求 DTO（支持 Scope 子集裁剪）
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ConsentApproveRequest {

    /**
     * 待决授权请求标识
     */
    @NotBlank(message = "authReqId 不能为空")
    private String authReqId;

    /**
     * 用户实际勾选批准的 Scope 子集（为空时默认批准原请求全部 Scope）
     */
    private List<String> approvedScopes;
}
