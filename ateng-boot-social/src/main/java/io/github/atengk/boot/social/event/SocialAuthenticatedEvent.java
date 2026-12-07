package io.github.atengk.boot.social.event;

import io.github.atengk.boot.social.model.SocialLoginOptions;
import io.github.atengk.boot.social.model.SocialUser;
import io.github.atengk.boot.social.model.StateContext;
import lombok.Getter;
import org.springframework.context.ApplicationEvent;

import java.time.Instant;

/**
 * 社交登录认证成功领域事件
 * <p>
 * 当本地用户通过第三方平台成功完成身份认证时发布，并通过 {@link #sessionIssued}
 * 区分是否已自动签发登录会话，便于下游审计区分“直接登录签发”与“纯身份校验待宿主签发”。
 * </p>
 *
 * @author Ateng
 * @since 2026-11-07
 */
@Getter
public class SocialAuthenticatedEvent extends ApplicationEvent {

    private static final long serialVersionUID = 1L;

    /**
     * 本地系统用户唯一标识
     */
    private final String userId;

    /**
     * 社交应用唯一标识
     */
    private final String appKey;

    /**
     * 第三方标准化用户画像
     */
    private final SocialUser socialUser;

    /**
     * 登录控制参数
     */
    private final SocialLoginOptions options;

    /**
     * 防伪业务上下文（若为移动端直传则可能为 null）
     */
    private final StateContext stateContext;

    /**
     * 本次认证流程是否已由底座自动签发登录会话
     */
    private final boolean sessionIssued;

    /**
     * 认证通过时间戳
     */
    private final Instant authenticatedTime;

    public SocialAuthenticatedEvent(Object source,
                                    String userId,
                                    String appKey,
                                    SocialUser socialUser,
                                    SocialLoginOptions options,
                                    StateContext stateContext) {
        this(source, userId, appKey, socialUser, options, stateContext, true, Instant.now());
    }

    public SocialAuthenticatedEvent(Object source,
                                    String userId,
                                    String appKey,
                                    SocialUser socialUser,
                                    SocialLoginOptions options,
                                    StateContext stateContext,
                                    boolean sessionIssued) {
        this(source, userId, appKey, socialUser, options, stateContext, sessionIssued, Instant.now());
    }

    public SocialAuthenticatedEvent(Object source,
                                    String userId,
                                    String appKey,
                                    SocialUser socialUser,
                                    SocialLoginOptions options,
                                    StateContext stateContext,
                                    Instant authenticatedTime) {
        this(source, userId, appKey, socialUser, options, stateContext, true, authenticatedTime);
    }

    public SocialAuthenticatedEvent(Object source,
                                    String userId,
                                    String appKey,
                                    SocialUser socialUser,
                                    SocialLoginOptions options,
                                    StateContext stateContext,
                                    boolean sessionIssued,
                                    Instant authenticatedTime) {
        super(source);
        this.userId = userId;
        this.appKey = appKey;
        this.socialUser = socialUser;
        this.options = options;
        this.stateContext = stateContext;
        this.sessionIssued = sessionIssued;
        this.authenticatedTime = authenticatedTime != null ? authenticatedTime : Instant.now();
    }
}
