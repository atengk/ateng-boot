package io.github.atengk.boot.realtime.group;

import io.github.atengk.boot.realtime.session.RealtimeSession;

/**
 * 客户端主动订阅/退订群组鉴权 SPI
 * <p>
 * 当配置开启 {@code ateng.boot.realtime.group.client-subscribe-enabled=true} 后，
 * 客户端发送内置指令 {@code $subscribe} 或 {@code $unsubscribe} 时将强制经由本 SPI 鉴权；
 * 若开启客户端订阅开关但容器内未装配任何本接口实现类，框架严格执行 Fail-Closed 策略拒绝入群。
 * 服务端代码直接调用 {@code RealtimeTemplate.joinGroup/leaveGroup} 属于受信任路径，不受此客户端权限门禁限制。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@FunctionalInterface
public interface RealtimeGroupAuthProvider {

    /**
     * 校验客户端当前实时会话是否被允许加入指定群组
     *
     * @param session 当前活跃实时会话（可直接访问 {@code getScopes()}、{@code getAuthType()}、{@code hasPermission()} 等）
     * @param groupId 客户端请求订阅的目标群组标识
     * @return {@code true} 允许加入群组，{@code false} 拒绝并返回 403 错误回执
     */
    boolean canJoin(RealtimeSession session, String groupId);

    /**
     * 校验客户端当前实时会话是否允许主动退出指定群组（默认放行）
     *
     * @param session 当前活跃实时会话
     * @param groupId 客户端请求退订的目标群组标识
     * @return {@code true} 允许退出群组，{@code false} 拒绝并返回 403 错误回执
     */
    default boolean canLeave(RealtimeSession session, String groupId) {
        return true;
    }
}
