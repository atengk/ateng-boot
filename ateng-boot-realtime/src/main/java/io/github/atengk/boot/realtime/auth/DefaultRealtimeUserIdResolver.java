package io.github.atengk.boot.realtime.auth;

/**
 * 默认复合 {@code loginId} 对称身份归一化实现
 * <p>
 * 保证握手建连与安全下线事件在无 Session 兜底场景下遵循完全一致的消歧规则：
 * <ol>
 *     <li>若存在 {@code LoginUser} 或活跃 Account-Session 上下文，则优先提取强类型 {@code userId} 与合法 {@code Long} 租户标识；</li>
 *     <li>无会话回退时按首个下划线 {@code _} 检查前缀：<strong>仅当首个 {@code _} 前缀可解析为合法 {@link Long} 且后缀非空时</strong>
 *     拆分为 {@code (suffix, tenantId)}，否则保留完整原始标识且 {@code tenantId=null}，避免 {@code user_abc} 类用户名被误拆。</li>
 * </ol>
 * </p>
 *
 * @author Ateng
 * @since 2026-12-02
 */
public class DefaultRealtimeUserIdResolver implements RealtimeUserIdResolver {

    private static final char TENANT_DELIMITER = '_';

    @Override
    public String resolveUserId(String loginType, Object loginId) {
        RealtimeUserIdentity identity = resolve(loginType, loginId, null);
        return identity != null ? identity.userId() : null;
    }

    @Override
    public Long resolveTenantId(String loginType, Object loginId) {
        RealtimeUserIdentity identity = resolve(loginType, loginId, null);
        return identity != null ? identity.tenantId() : null;
    }

    @Override
    public RealtimeUserIdentity resolve(String loginType, Object loginId, Object loginUser) {
        if (loginId == null) {
            return null;
        }
        String rawLoginId = String.valueOf(loginId).trim();
        if (rawLoginId.isEmpty()) {
            return null;
        }

        if (loginUser != null && AtengSaTokenSupport.isAvailable()) {
            RealtimeUserIdentity fromUser = AtengSaTokenSupport.tryResolveFromLoginUser(rawLoginId, loginUser);
            if (fromUser != null && fromUser.hasUserId()) {
                return fromUser;
            }
        }

        if (loginUser == null && AtengSaTokenSupport.isAvailable()) {
            RealtimeUserIdentity fromSession = AtengSaTokenSupport.tryResolveFromAccountSession(loginType, rawLoginId);
            if (fromSession != null && fromSession.hasUserId()) {
                return fromSession;
            }
        }

        RealtimeUserIdentity split = splitLongPrefix(rawLoginId);
        return split != null ? split : RealtimeUserIdentity.of(rawLoginId, null);
    }

    static RealtimeUserIdentity splitLongPrefix(String rawLoginId) {
        if (rawLoginId == null) {
            return null;
        }
        int delimiterIdx = rawLoginId.indexOf(TENANT_DELIMITER);
        if (delimiterIdx <= 0 || delimiterIdx >= rawLoginId.length() - 1) {
            return null;
        }
        String prefix = rawLoginId.substring(0, delimiterIdx).trim();
        String suffix = rawLoginId.substring(delimiterIdx + 1).trim();
        if (prefix.isEmpty() || suffix.isEmpty()) {
            return null;
        }
        Long tenantId = parseLongOrNull(prefix);
        if (tenantId == null) {
            return null;
        }
        return RealtimeUserIdentity.of(suffix, tenantId);
    }

    static Long parseLongOrNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        try {
            return Long.parseLong(trimmed);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }
}
