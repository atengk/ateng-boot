package io.github.atengk.boot.sample.wechat.mp.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 动态租户小程序配置新增或更新请求 DTO
 *
 * @author Ateng
 * @since 2026-12-24
 */
@Data
public class DynamicAppUpsertRequest {

    @NotBlank(message = "appKey 不能为空")
    private String appKey;

    @NotBlank(message = "appId 不能为空")
    private String appId;

    @NotBlank(message = "appSecret 不能为空")
    private String appSecret;

    private boolean enabled = true;

    private boolean evictCache = true;
}
