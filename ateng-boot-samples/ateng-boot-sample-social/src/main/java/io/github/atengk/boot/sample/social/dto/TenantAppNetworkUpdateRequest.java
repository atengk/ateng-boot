package io.github.atengk.boot.sample.social.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serial;
import java.io.Serializable;

/**
 * 动态更新租户社交应用代理与超时配置请求 DTO
 *
 * @author Ateng
 * @since 2026-12-07
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TenantAppNetworkUpdateRequest implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 目标社交应用唯一标识
     */
    @NotBlank(message = "appKey 不能为空")
    private String appKey;

    /**
     * 可选租户标识
     */
    private String tenantId;

    /**
     * 新连接超时时间（秒）
     */
    @Min(value = 1, message = "connectTimeoutSeconds 必须大于 0")
    private Long connectTimeoutSeconds;

    /**
     * 新读取超时时间（秒）
     */
    @Min(value = 1, message = "readTimeoutSeconds 必须大于 0")
    private Long readTimeoutSeconds;

    /**
     * 可选 HTTP 出站代理主机名
     */
    private String proxyHost;

    /**
     * 可选 HTTP 出站代理端口
     */
    @Min(value = 1, message = "proxyPort 必须大于 0")
    private Integer proxyPort;
}
