package io.github.atengk.boot.realtime.session;

/**
 * 实时消息上行调度期间的当前会话线程上下文持有器（Zero-Servlet ThreadLocal 视图）
 * <p>
 * 在 {@code @RealtimeAction} 与 {@code RealtimeMessageListener} 调度执行期间自动绑定当前活跃的
 * {@link RealtimeSession}（从而无需依赖 {@code HttpServletRequest} 即可获取 {@code scopes}、{@code roles}、
 * {@code permissions}、{@code authType}、{@code readOnly} 与 {@code originTenantId} 等安全声明），
 * 并在调度结束的 {@code finally} 块中确定性清理以彻底杜绝线程池/虚拟线程上下文泄漏。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
public final class RealtimeSessionContextHolder {

    private static final ThreadLocal<RealtimeSession> CONTEXT_HOLDER = new ThreadLocal<>();

    private RealtimeSessionContextHolder() {
    }

    /**
     * 绑定当前调度线程关联的实时会话
     */
    public static void setSession(RealtimeSession session) {
        if (session == null) {
            CONTEXT_HOLDER.remove();
        } else {
            CONTEXT_HOLDER.set(session);
        }
    }

    /**
     * 获取当前调度线程关联的实时会话（非调度执行期返回 null）
     */
    public static RealtimeSession getSession() {
        return CONTEXT_HOLDER.get();
    }

    /**
     * 清除当前线程持有的实时会话引用
     */
    public static void clear() {
        CONTEXT_HOLDER.remove();
    }
}
