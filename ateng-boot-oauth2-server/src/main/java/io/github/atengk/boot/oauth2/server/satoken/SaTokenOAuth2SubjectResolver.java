package io.github.atengk.boot.oauth2.server.satoken;

import cn.dev33.satoken.session.SaSession;
import cn.dev33.satoken.stp.StpLogic;
import io.github.atengk.boot.oauth2.server.model.OAuth2AuthenticatedSubject;
import io.github.atengk.boot.oauth2.server.spi.OAuth2SubjectResolver;
import io.github.atengk.boot.satoken.util.LoginHelper;
import jakarta.servlet.http.HttpServletRequest;

import java.time.Instant;

/**
 * 基于 {@code ateng-boot-satoken} {@link LoginHelper} 的默认主会话主体解析与联动登出 SPI 实现
 * <p>
 * 支持显式指定 {@code loginType}（多账号体系隔离）；未指定时自动回退至 {@link LoginHelper#getPrimaryLoginType()}。
 * 读取当前登录主体与会话创建认证时间以支撑 OIDC {@code auth_time}/{@code max_age}，
 * 并在 RP-Initiated Logout 阶段对称执行对应 {@code loginType} 的会话注销。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class SaTokenOAuth2SubjectResolver implements OAuth2SubjectResolver {

    private final String configuredLoginType;

    public SaTokenOAuth2SubjectResolver() {
        this(null);
    }

    public SaTokenOAuth2SubjectResolver(String configuredLoginType) {
        this.configuredLoginType = (configuredLoginType != null && !configuredLoginType.isBlank())
                ? configuredLoginType.trim() : null;
    }

    @Override
    public OAuth2AuthenticatedSubject resolveCurrentSubject(HttpServletRequest request) {
        String effectiveLoginType = resolveEffectiveLoginType();
        try {
            if (!LoginHelper.isLogin(effectiveLoginType)) {
                return null;
            }
            String userId = LoginHelper.getUserId(effectiveLoginType);
            if (userId == null || userId.isBlank()) {
                return null;
            }
            String tenantId = LoginHelper.getTenantId(effectiveLoginType);
            Instant authenticatedAt = resolveAuthenticatedAt(effectiveLoginType);
            return OAuth2AuthenticatedSubject.builder()
                    .subjectId(userId)
                    .tenantId(tenantId)
                    .authenticatedAt(authenticatedAt)
                    .build();
        } catch (Exception ignored) {
            // 非 Web 线程或 SaTokenContext 未初始化场景防御性返回 null
            return null;
        }
    }

    @Override
    public void logoutCurrentSession(HttpServletRequest request) {
        String effectiveLoginType = resolveEffectiveLoginType();
        try {
            if (LoginHelper.isLogin(effectiveLoginType)) {
                LoginHelper.logout(effectiveLoginType);
            }
        } catch (Exception ignored) {
            // 防御性忽略未绑定上下文或已注销会话
        }
    }

    public String resolveEffectiveLoginType() {
        return configuredLoginType != null ? configuredLoginType : LoginHelper.getPrimaryLoginType();
    }

    private static Instant resolveAuthenticatedAt(String loginType) {
        try {
            StpLogic logic = LoginHelper.getStpLogic(loginType);
            String tokenValue = logic.getTokenValue();
            if (tokenValue != null && !tokenValue.isBlank()) {
                SaSession tokenSession = logic.getTokenSessionByToken(tokenValue, false);
                if (tokenSession != null && tokenSession.getCreateTime() > 0) {
                    return Instant.ofEpochMilli(tokenSession.getCreateTime());
                }
            }
            SaSession accountSession = logic.getSession(false);
            if (accountSession != null && accountSession.getCreateTime() > 0) {
                return Instant.ofEpochMilli(accountSession.getCreateTime());
            }
        } catch (Exception ignored) {
        }
        return null;
    }
}
