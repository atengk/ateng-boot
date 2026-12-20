package io.github.atengk.boot.sample.social.dto;

import io.github.atengk.boot.social.config.SocialAppConfig;
import io.github.atengk.boot.social.http.SocialProxyConfig;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serial;
import java.io.Serializable;
import java.net.Proxy;
import java.time.Duration;

/**
 * 脱敏后的社交应用配置安全视图 VO（绝不包含 clientSecret 明文）
 *
 * @author Ateng
 * @since 2026-12-07
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SocialAppConfigView implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 社交应用唯一标识
     */
    private String appKey;

    /**
     * 平台类型标识
     */
    private String provider;

    /**
     * 客户端标识
     */
    private String clientId;

    /**
     * 授权回调地址
     */
    private String redirectUri;

    /**
     * 关联的 Sa-Token 多账号体系登录类型
     */
    private String loginType;

    /**
     * 连接超时时间
     */
    private Duration connectTimeout;

    /**
     * 读取超时时间
     */
    private Duration readTimeout;

    /**
     * 代理协议类型
     */
    private Proxy.Type proxyType;

    /**
     * 代理主机地址
     */
    private String proxyHost;

    /**
     * 代理端口
     */
    private Integer proxyPort;

    /**
     * 从领域配置对象构建严格脱敏的展示视图（自动过滤 clientSecret）
     *
     * @param config 领域配置对象
     * @return 安全配置视图；入参为 null 时返回 null
     */
    public static SocialAppConfigView from(SocialAppConfig config) {
        if (config == null) {
            return null;
        }
        SocialProxyConfig proxy = config.getProxy();
        return SocialAppConfigView.builder()
                .appKey(config.getAppKey())
                .provider(config.getProvider())
                .clientId(config.getClientId())
                .redirectUri(config.getRedirectUri())
                .loginType(config.getLoginType())
                .connectTimeout(config.getConnectTimeout())
                .readTimeout(config.getReadTimeout())
                .proxyType(proxy != null ? proxy.getType() : null)
                .proxyHost(proxy != null ? proxy.getHost() : null)
                .proxyPort(proxy != null ? proxy.getPort() : null)
                .build();
    }
}
