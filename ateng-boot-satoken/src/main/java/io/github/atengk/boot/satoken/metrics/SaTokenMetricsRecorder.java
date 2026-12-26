package io.github.atengk.boot.satoken.metrics;

/**
 * Sa-Token 安全鉴权低基数指标记录器 SPI
 * <p>
 * 面向未引入 Micrometer / Actuator 的轻量应用提供零依赖 {@link #NOOP} 降级实现；
 * 所有指标标签严禁写入 {@code userId}、{@code tokenValue}、{@code tenantId}、{@code clientIp} 等高基数维度。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
public interface SaTokenMetricsRecorder {

    /**
     * 默认无操作空实现
     */
    SaTokenMetricsRecorder NOOP = new SaTokenMetricsRecorder() {
    };

    /**
     * 记录认证与会话生命周期事件（如 login / logout / kickout / replaced / disable / untie_disable / open_safe / close_safe / renew_timeout）
     *
     * @param loginType 账号体系标识（低基数归一化）
     * @param event     生命周期事件类型
     */
    default void recordAuthEvent(String loginType, String event) {
    }

    /**
     * 记录安全鉴权拦截与拒绝事件（如 not_login / not_role / not_permission / not_safe / disabled / same_token / data_owner / firewall / http_basic / http_digest / totp / api_disabled / sign）
     *
     * @param reason 拦截原因编码
     */
    default void recordRejection(String reason) {
    }

    /**
     * 记录两级权限缓存命中、回源与刷新事件
     *
     * @param tier   层级标识（l1 / l2 / loader / cluster）
     * @param result 结果类型（hit / empty_hit / miss / refresh / clear）
     */
    default void recordPermissionCache(String tier, String result) {
    }

    /**
     * 记录登录防暴力破解账号/IP 双轨防卫事件
     *
     * @param dimension 维度（account / ip）
     * @param outcome   结果（failure / locked / blocked / unlocked）
     */
    default void recordLoginDefense(String dimension, String outcome) {
    }

    /**
     * 记录集群同步广播收发事件
     *
     * @param direction 方向（publish / receive / drop_self / error）
     * @param event     事件类型
     */
    default void recordClusterSync(String direction, String event) {
    }

    /**
     * 记录挑战令牌生命周期动作
     *
     * @param action 动作（create / consume / failure / exhausted / extend / delete）
     */
    default void recordChallengeToken(String action) {
    }

    /**
     * 静态门面（如防火墙回调与工具类）安全访问当前受管指标记录器的轻量桥接持有者，
     * 由 {@code SaTokenStaticFacadesLifecycle} 在容器关闭时对称复位
     */
    final class Holder {

        private static volatile SaTokenMetricsRecorder active = NOOP;

        private Holder() {
        }

        public static SaTokenMetricsRecorder get() {
            return active;
        }

        public static void set(SaTokenMetricsRecorder recorder) {
            active = recorder != null ? recorder : NOOP;
        }

        public static void reset() {
            active = NOOP;
        }
    }
}
