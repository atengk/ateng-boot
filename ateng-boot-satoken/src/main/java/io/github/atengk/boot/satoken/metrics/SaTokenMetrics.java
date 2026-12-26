package io.github.atengk.boot.satoken.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

import java.util.Locale;
import java.util.Objects;

/**
 * 基于 Micrometer 的 Sa-Token 低基数安全与会话可观测性指标实现
 * <p>
 * 严格约束所有标签为低基数受控枚举值，杜绝高基数维度导致 Prometheus / Micrometer 序列基数爆炸。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
public class SaTokenMetrics implements SaTokenMetricsRecorder {

    public static final String AUTH_EVENTS_METRIC = "ateng.satoken.auth.events.total";
    public static final String AUTH_REJECTIONS_METRIC = "ateng.satoken.auth.rejections.total";
    public static final String PERMISSION_CACHE_METRIC = "ateng.satoken.permission.cache.total";
    public static final String LOGIN_DEFENSE_METRIC = "ateng.satoken.login.defense.total";
    public static final String CLUSTER_SYNC_METRIC = "ateng.satoken.cluster.sync.total";
    public static final String CHALLENGE_TOKEN_METRIC = "ateng.satoken.challenge.token.total";

    public static final String TAG_LOGIN_TYPE = "login_type";
    public static final String TAG_EVENT = "event";
    public static final String TAG_REASON = "reason";
    public static final String TAG_TIER = "tier";
    public static final String TAG_RESULT = "result";
    public static final String TAG_DIMENSION = "dimension";
    public static final String TAG_OUTCOME = "outcome";
    public static final String TAG_DIRECTION = "direction";
    public static final String TAG_ACTION = "action";

    private final MeterRegistry meterRegistry;

    /**
     * 构造 Sa-Token 低基数指标记录器
     *
     * @param meterRegistry Micrometer 指标注册中心（非空）
     */
    public SaTokenMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = Objects.requireNonNull(meterRegistry, "meterRegistry 不能为空");
    }

    @Override
    public void recordAuthEvent(String loginType, String event) {
        Counter.builder(AUTH_EVENTS_METRIC)
                .description("Sa-Token 认证与会话生命周期事件计数")
                .tags(TAG_LOGIN_TYPE, normalizeLoginType(loginType), TAG_EVENT, normalizeTag(event, "unknown"))
                .register(meterRegistry)
                .increment();
    }

    @Override
    public void recordRejection(String reason) {
        Counter.builder(AUTH_REJECTIONS_METRIC)
                .description("Sa-Token 安全鉴权与防火墙拦截拒绝计数")
                .tags(TAG_REASON, normalizeTag(reason, "unknown"))
                .register(meterRegistry)
                .increment();
    }

    @Override
    public void recordPermissionCache(String tier, String result) {
        Counter.builder(PERMISSION_CACHE_METRIC)
                .description("Sa-Token 权限与角色多级缓存命中及刷新计数")
                .tags(TAG_TIER, normalizeTag(tier, "unknown"), TAG_RESULT, normalizeTag(result, "unknown"))
                .register(meterRegistry)
                .increment();
    }

    @Override
    public void recordLoginDefense(String dimension, String outcome) {
        Counter.builder(LOGIN_DEFENSE_METRIC)
                .description("Sa-Token 登录防暴力破解双轨计数")
                .tags(TAG_DIMENSION, normalizeTag(dimension, "account"), TAG_OUTCOME, normalizeTag(outcome, "unknown"))
                .register(meterRegistry)
                .increment();
    }

    @Override
    public void recordClusterSync(String direction, String event) {
        Counter.builder(CLUSTER_SYNC_METRIC)
                .description("Sa-Token 集群安全广播同步计数")
                .tags(TAG_DIRECTION, normalizeTag(direction, "unknown"), TAG_EVENT, normalizeTag(event, "unknown"))
                .register(meterRegistry)
                .increment();
    }

    @Override
    public void recordChallengeToken(String action) {
        Counter.builder(CHALLENGE_TOKEN_METRIC)
                .description("Sa-Token 挑战令牌原子核销与试错计数")
                .tags(TAG_ACTION, normalizeTag(action, "unknown"))
                .register(meterRegistry)
                .increment();
    }

    private static String normalizeLoginType(String raw) {
        if (raw == null || raw.isBlank()) {
            return "login";
        }
        String trimmed = raw.trim().toLowerCase(Locale.ROOT);
        if (trimmed.length() > 24) {
            return "other";
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            boolean allowed = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-';
            if (!allowed) {
                return "other";
            }
        }
        return trimmed;
    }

    private static String normalizeTag(String raw, String fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String trimmed = raw.trim().toLowerCase(Locale.ROOT);
        return trimmed.length() <= 24 ? trimmed : fallback;
    }
}
