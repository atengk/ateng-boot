package io.github.atengk.boot.realtime.auth;

/**
 * 实时通信复合 {@code loginId} 身份归一化函数式 SPI 扩展点
 * <p>
 * 在握手鉴权（{@link SaTokenRealtimeAuthProvider}）与安全下线事件（{@link io.github.atengk.boot.realtime.satoken.RealtimeSaTokenListener}）
 * 两端共享同一套映射规则，将多租户复合标识或自定义账号标识对称归一为会话用户主键与可选租户标识。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-02
 */
@FunctionalInterface
public interface RealtimeUserIdResolver {

    /**
     * 将 Sa-Token 原始 {@code loginId} 归一化为实时会话 {@code userId}
     *
     * @param loginType 当前账号体系标识
     * @param loginId   Sa-Token 原始登录主体标识
     * @return 归一化后的会话用户主键（返回 null 或空白表示无法识别）
     */
    String resolveUserId(String loginType, Object loginId);

    /**
     * 从 Sa-Token 原始 {@code loginId} 中解析可选多租户归属标识
     *
     * @param loginType 当前账号体系标识
     * @param loginId   Sa-Token 原始登录主体标识
     * @return 租户标识（无租户归属时返回 null）
     */
    default Long resolveTenantId(String loginType, Object loginId) {
        return null;
    }

    /**
     * 将 Sa-Token 原始 {@code loginId} 与可选会话扩展对象归一化为不可变 {@link RealtimeUserIdentity}
     *
     * @param loginType 当前账号体系标识
     * @param loginId   Sa-Token 原始登录主体标识
     * @param loginUser 可选登录主体扩展对象（在无 Session 强退事件场景下可能为 null）
     * @return 归一化身份载荷（当 {@code loginId} 为空或无法解析有效 {@code userId} 时返回 null）
     */
    default RealtimeUserIdentity resolve(String loginType, Object loginId, Object loginUser) {
        if (loginId == null) {
            return null;
        }
        String resolvedUserId = resolveUserId(loginType, loginId);
        if (resolvedUserId == null || resolvedUserId.isBlank()) {
            return null;
        }
        return RealtimeUserIdentity.of(resolvedUserId, resolveTenantId(loginType, loginId));
    }
}
