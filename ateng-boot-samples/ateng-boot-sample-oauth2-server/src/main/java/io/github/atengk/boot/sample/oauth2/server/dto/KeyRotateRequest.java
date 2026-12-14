package io.github.atengk.boot.sample.oauth2.server.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * OIDC RSA 签名密钥轮换请求 DTO
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class KeyRotateRequest {

    /**
     * 是否将原 ACTIVE 公钥降级保留为 RETIRED_VERIFY_ONLY 供在途验证平滑过渡
     */
    @Builder.Default
    private boolean keepPreviousAsRetired = true;
}
