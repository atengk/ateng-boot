package io.github.atengk.boot.social.session;

import cn.dev33.satoken.stp.StpLogic;
import cn.dev33.satoken.stp.parameter.SaLoginParameter;
import io.github.atengk.boot.satoken.model.LoginUser;
import io.github.atengk.boot.satoken.util.LoginHelper;
import io.github.atengk.boot.social.model.SocialLoginOptions;
import io.github.atengk.boot.social.model.SocialUser;
import lombok.extern.slf4j.Slf4j;

/**
 * 基于 ateng-boot-satoken 基础设施的多账号体系社交登录会话管理实现
 * <p>
 * 全面联动 {@link LoginHelper#getStpLogic(String)} 完成多账号体系 {@code loginType} 路由与
 * {@code deviceType} 多端治理，彻底消除对静态默认 {@code StpUtil} 的硬编码依赖。
 * </p>
 *
 * @author Ateng
 * @since 2026-11-03
 */
@Slf4j
public class SaTokenSocialSessionManager implements SocialSessionManager {

    private final String defaultLoginType;

    public SaTokenSocialSessionManager() {
        this(null);
    }

    public SaTokenSocialSessionManager(String defaultLoginType) {
        this.defaultLoginType = (defaultLoginType != null && !defaultLoginType.isBlank())
                ? defaultLoginType.trim() : null;
    }

    @Override
    public Object createSession(String userId, SocialLoginOptions options, SocialUser socialUser) {
        if (userId == null || userId.isBlank()) {
            throw new IllegalArgumentException("无法签发 Sa-Token 登录会话：本地用户标识 (userId) 不能为空");
        }

        SaLoginParameter parameter = new SaLoginParameter();
        String requestedLoginType = null;

        if (options != null) {
            if (options.getDeviceType() != null && !options.getDeviceType().isBlank()) {
                parameter.setDeviceType(options.getDeviceType());
            }
            if (options.getTimeout() != null) {
                parameter.setTimeout(options.getTimeout().getSeconds());
            }
            if (options.getIsLastingCookie() != null) {
                parameter.setIsLastingCookie(options.getIsLastingCookie());
            }
            if (options.getExtraData() != null && !options.getExtraData().isEmpty()) {
                options.getExtraData().forEach(parameter::setExtra);
            }
            requestedLoginType = options.getLoginType();
        }

        String effectiveLoginType = resolveEffectiveLoginType(requestedLoginType);

        LoginUser loginUser = LoginUser.builder()
                .userId(userId)
                .userName(resolveDisplayName(socialUser))
                .build();

        LoginHelper.login(effectiveLoginType, loginUser, parameter);
        StpLogic stpLogic = LoginHelper.getStpLogic(effectiveLoginType);
        log.info("Social login session issued for userId: [{}], loginType: [{}], deviceType: [{}]",
                userId, effectiveLoginType, parameter.getDeviceType());
        return stpLogic.getTokenInfo();
    }

    private String resolveEffectiveLoginType(String requestedLoginType) {
        if (requestedLoginType != null && !requestedLoginType.isBlank()) {
            return requestedLoginType.trim();
        }
        if (defaultLoginType != null && !defaultLoginType.isBlank()) {
            return defaultLoginType;
        }
        return LoginHelper.getPrimaryLoginType();
    }

    private static String resolveDisplayName(SocialUser socialUser) {
        if (socialUser == null) {
            return null;
        }
        if (socialUser.getNickname() != null && !socialUser.getNickname().isBlank()) {
            return socialUser.getNickname();
        }
        return socialUser.getUsername();
    }
}
