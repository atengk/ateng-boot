package io.github.atengk.boot.realtime.auth;

/**
 * 实时通信建连租户归属解析 SPI
 * <p>
 * 用于在握手鉴权通过并确定原始登录态身份（{@code originTenantId}）之后，
 * 受控解析本次实时连接最终激活的工作租户 ID（例如联动平台超级管理员的 {@code X-Tenant-Id} 请求头跨租户临时切换）。
 * 若拒绝未授权切换请求，实现类应主动抛出 {@link RealtimeAuthRejectedException} 以快速阻断握手。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@FunctionalInterface
public interface RealtimeTenantResolver {

    /**
     * 解析实时连接激活的有效租户 ID
     *
     * @param context        传输中立的握手上下文（包含请求头、Query 参数与端点策略；可能为 null）
     * @param loginType      Sa-Token 账号体系标识（非 Sa-Token 场景可为 null）
     * @param loginId        原始登录 ID
     * @param originTenantId 登录凭证原始所属租户 ID（可能为 null）
     * @param rawLoginUser   登录会话扩展用户对象（可能为 null）
     * @return 本次实时连接生效的工作租户 ID
     */
    Long resolveTenantId(RealtimeHandshakeContext context,
                         String loginType,
                         Object loginId,
                         Long originTenantId,
                         Object rawLoginUser);
}
