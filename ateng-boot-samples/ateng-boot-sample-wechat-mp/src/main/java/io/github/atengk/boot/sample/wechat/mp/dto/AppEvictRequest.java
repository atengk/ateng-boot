package io.github.atengk.boot.sample.wechat.mp.dto;

import lombok.Data;

/**
 * 小程序动态配置热驱逐请求 DTO
 *
 * @author Ateng
 * @since 2026-12-24
 */
@Data
public class AppEvictRequest {

    /**
     * 按 AppKey 驱逐时必填
     */
    private String appKey;

    /**
     * 按 AppId 反向驱逐时必填
     */
    private String appId;

    /**
     * 是否联动失效对应 AppId 的访问令牌
     */
    private boolean evictAccessToken = true;
}
