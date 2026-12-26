package io.github.atengk.boot.social.properties;

import io.github.atengk.boot.social.config.AppleAppConfig;
import io.github.atengk.boot.social.config.DingtalkAppConfig;
import io.github.atengk.boot.social.config.GiteeAppConfig;
import io.github.atengk.boot.social.config.GithubAppConfig;
import io.github.atengk.boot.social.config.OidcAppConfig;
import io.github.atengk.boot.social.config.WecomAppConfig;
import io.github.atengk.boot.social.http.SocialProxyConfig;
import lombok.Data;
import lombok.ToString;
import org.springframework.boot.context.properties.NestedConfigurationProperty;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 单个社交应用实例精简分组配置属性
 *
 * @author Ateng
 * @since 2026-11-03
 */
@Data
public class SocialAppItemProperties {

    /**
     * 社交平台类型标识（如 GITHUB、GITEE、WECOM、DINGTALK、FEISHU、WECHAT_OPEN、OIDC 或自定义平台）
     */
    private String provider;

    /**
     * 客户端标识（ClientId / AppId / CorpId）
     */
    private String clientId;

    /**
     * 客户端密钥（ClientSecret / AppSecret / CorpSecret）
     */
    @ToString.Exclude
    private String clientSecret;

    /**
     * OAuth2 / OIDC 默认静态授权回调地址（可通过 {@code StateContext.callbackRedirectUri} 按次覆写）
     */
    private String redirectUri;

    /**
     * 授权作用域列表（可选）
     */
    private List<String> scopes;

    /**
     * 是否开启 OAuth 2.1 PKCE（为空时由平台适配器决定默认策略）
     */
    private Boolean pkce;

    /**
     * 是否忽略校验 state 参数，默认 false
     */
    private boolean ignoreCheckState = false;

    /**
     * 是否忽略校验静态 redirectUri（仅限直传场景配置标识，绝不豁免 {@code callbackRedirectUri} 的安全校验），默认 false
     */
    private boolean ignoreCheckRedirectUri = false;

    /**
     * Sa-Token 多账号体系登录类型标识（如 admin、member）
     */
    private String loginType;

    /**
     * 当前应用首次社交登录未匹配本地用户时是否自动注册开户（可选，覆盖全局 autoSignUp）
     */
    private Boolean autoSignUp;

    /**
     * 当前应用是否拒绝第三方平台快照虚拟账号（可选，覆盖全局 rejectSnapshotUser）
     */
    private Boolean rejectSnapshotUser;

    /**
     * 应用专有出站网络代理（可选，覆盖全局代理）
     */
    @NestedConfigurationProperty
    private SocialProxyConfig proxy;

    /**
     * 应用专有连接超时（可选，覆盖全局超时）
     */
    private Duration connectTimeout;

    /**
     * 应用专有读取超时（可选，覆盖全局超时）
     */
    private Duration readTimeout;

    /**
     * 企业微信专有配置块
     */
    @NestedConfigurationProperty
    private WecomAppConfig wecom = new WecomAppConfig();

    /**
     * 钉钉专有配置块
     */
    @NestedConfigurationProperty
    private DingtalkAppConfig dingtalk = new DingtalkAppConfig();

    /**
     * GitHub 专有配置块
     */
    @NestedConfigurationProperty
    private GithubAppConfig github = new GithubAppConfig();

    /**
     * Gitee 专有配置块
     */
    @NestedConfigurationProperty
    private GiteeAppConfig gitee = new GiteeAppConfig();

    /**
     * 标准通用 OIDC 专有配置块
     */
    @NestedConfigurationProperty
    private OidcAppConfig oidc = new OidcAppConfig();

    /**
     * Sign in with Apple 专有配置块
     */
    @NestedConfigurationProperty
    private AppleAppConfig apple = new AppleAppConfig();

    /**
     * 面向自定义平台 SPI 的自由扩展字典
     */
    private Map<String, String> extra = new LinkedHashMap<>();
}
