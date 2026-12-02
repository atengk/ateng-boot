package io.github.atengk.boot.realtime.auth;

import cn.dev33.satoken.SaManager;
import cn.dev33.satoken.session.SaSession;
import cn.dev33.satoken.stp.StpLogic;
import cn.dev33.satoken.stp.StpUtil;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.satoken.constant.SaTokenConstant;
import io.github.atengk.boot.satoken.model.LoginUser;
import io.github.atengk.boot.satoken.util.LoginHelper;
import org.springframework.util.ClassUtils;

/**
 * {@code ateng-boot-satoken} 弱依赖隔离桥接助手
 * <p>
 * 仅在类路径存在 {@code LoginHelper} 时才触发内部 {@link Bridge} 类加载，
 * 保障仅引入纯 {@code sa-token-spring-boot3-starter} 的应用在运行时绝不抛出 {@link NoClassDefFoundError}。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-02
 */
final class AtengSaTokenSupport {

    private static final boolean AVAILABLE = ClassUtils.isPresent(
            "io.github.atengk.boot.satoken.util.LoginHelper",
            AtengSaTokenSupport.class.getClassLoader()
    );

    private AtengSaTokenSupport() {
    }

    static boolean isAvailable() {
        return AVAILABLE;
    }

    static StpLogic getStpLogic(String loginType) {
        if (!AVAILABLE) {
            return null;
        }
        return Bridge.getStpLogic(loginType);
    }

    static LoginUserInfo extractLoginUser(SaSession session) {
        if (!AVAILABLE || session == null) {
            return null;
        }
        return Bridge.extractLoginUser(session);
    }

    static RealtimeUserIdentity tryResolveFromLoginUser(String rawLoginId, Object loginUser) {
        if (!AVAILABLE || loginUser == null) {
            return null;
        }
        return Bridge.tryResolveFromLoginUser(rawLoginId, loginUser);
    }

    static RealtimeUserIdentity tryResolveFromAccountSession(String loginType, String rawLoginId) {
        if (!AVAILABLE || rawLoginId == null || rawLoginId.isBlank()) {
            return null;
        }
        return Bridge.tryResolveFromAccountSession(loginType, rawLoginId);
    }

    record LoginUserInfo(Object rawLoginUser, String userId, String tenantId, String userName, String userAccount) {
    }

    private static final class Bridge {

        private Bridge() {
        }

        private static StpLogic getStpLogic(String loginType) {
            return LoginHelper.getStpLogic(loginType);
        }

        private static LoginUserInfo extractLoginUser(SaSession session) {
            Object rawUser = session.get(SaTokenConstant.LOGIN_USER_KEY);
            if (rawUser == null) {
                return null;
            }
            LoginUser loginUser = null;
            if (rawUser instanceof LoginUser u) {
                loginUser = u;
            } else if (rawUser instanceof String jsonStr && !jsonStr.isBlank()) {
                loginUser = JsonUtil.parseObject(jsonStr, LoginUser.class);
            }
            if (loginUser == null) {
                return null;
            }
            return new LoginUserInfo(
                    loginUser,
                    loginUser.getUserId(),
                    loginUser.getTenantId(),
                    loginUser.getUserName(),
                    loginUser.getUserAccount()
            );
        }

        private static RealtimeUserIdentity tryResolveFromLoginUser(String rawLoginId, Object loginUser) {
            if (!(loginUser instanceof LoginUser u)) {
                return null;
            }
            String resolvedUserId = (u.getUserId() != null && !u.getUserId().isBlank())
                    ? u.getUserId().trim()
                    : rawLoginId;
            if (resolvedUserId == null || resolvedUserId.isBlank()) {
                return null;
            }
            Long tenantId = DefaultRealtimeUserIdResolver.parseLongOrNull(u.getTenantId());
            if (tenantId == null) {
                RealtimeUserIdentity split = DefaultRealtimeUserIdResolver.splitLongPrefix(resolvedUserId);
                if (split != null) {
                    return split;
                }
            }
            return RealtimeUserIdentity.of(resolvedUserId, tenantId);
        }

        private static RealtimeUserIdentity tryResolveFromAccountSession(String loginType, String rawLoginId) {
            try {
                String effectiveType = (loginType == null || loginType.isBlank())
                        ? StpUtil.TYPE
                        : loginType.trim();
                StpLogic logic = StpUtil.TYPE.equals(effectiveType)
                        ? StpUtil.getStpLogic()
                        : findRegisteredStpLogic(effectiveType);
                if (logic == null) {
                    return null;
                }
                SaSession accountSession = logic.getSessionByLoginId(rawLoginId, false);
                if (accountSession == null) {
                    return null;
                }
                LoginUserInfo info = extractLoginUser(accountSession);
                return info != null ? tryResolveFromLoginUser(rawLoginId, info.rawLoginUser()) : null;
            } catch (Throwable ignored) {
                return null;
            }
        }

        private static StpLogic findRegisteredStpLogic(String loginType) {
            try {
                return SaManager.getStpLogic(loginType, false);
            } catch (Throwable ignored) {
                return SaManager.stpLogicMap != null ? SaManager.stpLogicMap.get(loginType) : null;
            }
        }
    }
}
