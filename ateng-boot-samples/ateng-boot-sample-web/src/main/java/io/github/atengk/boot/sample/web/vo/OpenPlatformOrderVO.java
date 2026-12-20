package io.github.atengk.boot.sample.web.vo;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Set;

/**
 * 开放平台验签多应用调用与租户上下文透传视图对象
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class OpenPlatformOrderVO {

    /**
     * 已认证开放平台应用标识
     */
    private String appId;

    /**
     * 请求作用域透传的租户标识
     */
    private String tenantId;

    /**
     * 请求作用域透传的用户标识
     */
    private String userId;

    /**
     * 应用具备的授权 Scope 集合
     */
    private Set<String> scopes;

    /**
     * 业务处理状态摘要
     */
    private String status;
}
