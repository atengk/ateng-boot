package io.github.atengk.boot.realtime.satoken;

import cn.dev33.satoken.listener.SaTokenListener;
import cn.dev33.satoken.stp.StpUtil;
import cn.dev33.satoken.stp.parameter.SaLoginParameter;
import io.github.atengk.boot.realtime.auth.DefaultRealtimeUserIdResolver;
import io.github.atengk.boot.realtime.auth.RealtimeUserIdResolver;
import io.github.atengk.boot.realtime.auth.RealtimeUserIdentity;
import io.github.atengk.boot.realtime.constant.RealtimeCloseStatus;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import io.github.atengk.boot.realtime.template.RealtimeTemplate;
import lombok.extern.slf4j.Slf4j;

import java.util.Objects;

/**
 * Sa-Token 安全事件联动侦听器
 * <p>
 * 监听 Sa-Token 的账号登出、强退与封禁事件，严格校验事件 {@code loginType} 与当前实时域绑定体系匹配，
 * 并通过 {@link RealtimeUserIdResolver} 对称归一化 {@code loginId}（含复合租户标识）后，
 * 触发本地 WebSocket/SSE 会话排空关闭（4002 状态码）与全集群租户作用域 KICKOUT 广播。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-21
 */
@Slf4j
public class RealtimeSaTokenListener implements SaTokenListener {

    private final RealtimeTemplate realtimeTemplate;
    private final RealtimeProperties properties;
    private final RealtimeUserIdResolver userIdResolver;

    public RealtimeSaTokenListener(RealtimeTemplate realtimeTemplate) {
        this(realtimeTemplate, new RealtimeProperties(), new DefaultRealtimeUserIdResolver());
    }

    public RealtimeSaTokenListener(RealtimeTemplate realtimeTemplate,
                                   RealtimeProperties properties,
                                   RealtimeUserIdResolver userIdResolver) {
        this.realtimeTemplate = Objects.requireNonNull(realtimeTemplate, "realtimeTemplate must not be null");
        this.properties = properties != null ? properties : new RealtimeProperties();
        this.userIdResolver = Objects.requireNonNull(userIdResolver, "userIdResolver must not be null");
    }

    @Override
    public void doLogin(String loginType, Object loginId, String tokenValue, SaLoginParameter loginParameter) {
        // 登录事件无需切断连接
    }

    @Override
    public void doLogout(String loginType, Object loginId, String tokenValue) {
        handleKickout(loginType, loginId, "账号登出 (doLogout)");
    }

    @Override
    public void doKickout(String loginType, Object loginId, String tokenValue) {
        handleKickout(loginType, loginId, "管理端强制踢人 (doKickout)");
    }

    @Override
    public void doReplaced(String loginType, Object loginId, String tokenValue) {
        handleKickout(loginType, loginId, "顶人下线 (doReplaced)");
    }

    @Override
    public void doDisable(String loginType, Object loginId, String service, int level, long disableTime) {
        handleKickout(loginType, loginId, "账号封禁 (doDisable, service=" + service + ", level=" + level + ")");
    }

    @Override
    public void doUntieDisable(String loginType, Object loginId, String service) {
        // 解封事件无需切断
    }

    @Override
    public void doOpenSafe(String loginType, String tokenValue, String service, long safeTime) {
        // 二级认证开启
    }

    @Override
    public void doCloseSafe(String loginType, String tokenValue, String service) {
        // 二级认证关闭
    }

    @Override
    public void doCreateSession(String id) {
        // Session 创建
    }

    @Override
    public void doLogoutSession(String id) {
        // Session 注销
    }

    @Override
    public void doRenewTimeout(String tokenValue, Object loginId, String loginType, long timeout) {
        // Token 续期
    }

    private void handleKickout(String loginType, Object loginId, String reason) {
        if (loginId == null) {
            return;
        }
        String expectedLoginType = resolveExpectedLoginType();
        if (!expectedLoginType.equals(loginType)) {
            log.debug("[Realtime] 忽略非目标账号体系 Sa-Token 安全事件: expectedLoginType={}, actualLoginType={}, reason={}",
                    expectedLoginType, loginType, reason);
            return;
        }
        try {
            RealtimeUserIdentity identity = userIdResolver.resolve(loginType, loginId, null);
            if (identity == null || !identity.hasUserId()) {
                log.warn("[Realtime] Sa-Token 安全事件身份归一化为空，跳过强退: loginType={}, loginId={}, reason={}",
                        loginType, loginId, reason);
                return;
            }
            log.info("[Realtime] 捕获 Sa-Token 安全下线事件，触发跨集群切断: loginType={}, userId={}, tenantId={}, reason={}",
                    loginType, identity.userId(), identity.tenantId(), reason);
            if (identity.tenantId() != null) {
                realtimeTemplate.kickoutUser(identity.userId(), identity.tenantId(), RealtimeCloseStatus.USER_KICKED_OUT);
            } else {
                realtimeTemplate.kickoutUser(identity.userId(), RealtimeCloseStatus.USER_KICKED_OUT);
            }
        } catch (Throwable t) {
            log.warn("[Realtime] 处理 Sa-Token 安全下线联动切断异常，受控防御防止阻断业务事务: loginType={}, loginId={}, reason={}, error={}",
                    loginType, loginId, reason, t.getMessage());
        }
    }

    private String resolveExpectedLoginType() {
        RealtimeProperties.AuthProperties authProps = properties != null ? properties.getAuth() : null;
        if (authProps == null || authProps.getLoginType() == null || authProps.getLoginType().isBlank()) {
            return StpUtil.TYPE;
        }
        return authProps.getLoginType().trim();
    }
}
