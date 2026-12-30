package io.github.atengk.boot.social.config;

import io.github.atengk.boot.social.http.SocialProxyConfig;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

import java.io.Serializable;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 社交应用实例配置标准领域对象
 *
 * @author Ateng
 * @since 2026-11-03
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SocialAppConfig implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 社交应用唯一标识
     */
    private String appKey;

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
     * OAuth2 / OIDC 默认静态授权回调地址（单次请求传入 {@code StateContext.callbackRedirectUri} 时可按次覆写）
     */
    private String redirectUri;

    /**
     * 授权作用域列表（为空时使用平台默认作用域）
     */
    @Builder.Default
    private List<String> scopes = Collections.emptyList();

    /**
     * 是否开启 OAuth 2.1 PKCE（为空时由具体平台适配器决定默认策略）
     */
    private Boolean pkce;

    /**
     * 是否忽略校验防伪 state 参数，默认 false
     */
    private boolean ignoreCheckState;

    /**
     * 是否忽略校验静态 redirectUri（仅限直传场景配置标识，绝不豁免 {@code callbackRedirectUri} 的安全校验）
     */
    private boolean ignoreCheckRedirectUri;

    /**
     * Sa-Token 多账号体系登录类型标识（如 admin、member）
     */
    private String loginType;

    /**
     * 当前应用首次社交登录未匹配本地用户时是否自动开户（为空时继承全局 autoSignUp）
     */
    private Boolean autoSignUp;

    /**
     * 当前应用是否拒绝第三方平台快照虚拟账号（为空时继承全局 rejectSnapshotUser）
     */
    private Boolean rejectSnapshotUser;

    /**
     * 应用专有出站网络代理（为空时继承全局 proxy）
     */
    private SocialProxyConfig proxy;

    /**
     * 应用专有连接超时（为空时继承全局 connectTimeout）
     */
    private Duration connectTimeout;

    /**
     * 应用专有读取超时（为空时继承全局 readTimeout）
     */
    private Duration readTimeout;

    /**
     * 企业微信专有配置
     */
    @Builder.Default
    private WecomAppConfig wecom = new WecomAppConfig();

    /**
     * 钉钉专有配置
     */
    @Builder.Default
    private DingtalkAppConfig dingtalk = new DingtalkAppConfig();

    /**
     * GitHub 专有配置
     */
    @Builder.Default
    private GithubAppConfig github = new GithubAppConfig();

    /**
     * Gitee 专有配置
     */
    @Builder.Default
    private GiteeAppConfig gitee = new GiteeAppConfig();

    /**
     * 标准通用 OIDC 专有配置
     */
    @Builder.Default
    private OidcAppConfig oidc = new OidcAppConfig();

    /**
     * Sign in with Apple 专有配置
     */
    @Builder.Default
    private AppleAppConfig apple = new AppleAppConfig();

    /**
     * 面向自定义平台 SPI 的扩展属性字典
     */
    @Builder.Default
    private Map<String, String> extra = new LinkedHashMap<>();

    public Map<String, String> getExtra() {
        if (extra == null) {
            return Collections.emptyMap();
        }
        return Collections.unmodifiableMap(extra);
    }
}
