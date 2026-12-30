package io.github.atengk.boot.satoken.event;

import cn.dev33.satoken.listener.SaTokenListener;
import cn.dev33.satoken.stp.parameter.SaLoginParameter;
import cn.dev33.satoken.stp.parameter.SaLogoutParameter;
import io.github.atengk.boot.core.util.DesensitizeUtil;
import io.github.atengk.boot.satoken.metrics.SaTokenMetricsRecorder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationEventPublisher;

/**
 * Sa-Token 底层生命周期事件与 Spring 原生 ApplicationEvent 事件总线桥接发布器
 * <p>
 * 1. 全量对齐 Sa-Token 1.46.0 生命周期回调（含 {@code doBeforeLogout}/{@code doBeforeKickout}/{@code doBeforeReplaced}
 *    与参数签名修正后的 {@code doRenewTimeout}）；
 * 2. 对每个 Spring 事件发布执行单监听器异常隔离，防止任一下游监听器异常打断 Sa-Token 核心登录/注销主流程；
 * 3. 日志严格掩码 Token 凭据，严禁明文令牌落盘；同步上报低基数安全生命周期指标。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-17
 */
@Slf4j
public class SaTokenEventPublisher implements SaTokenListener {

    private final ApplicationEventPublisher eventPublisher;
    private final SaTokenMetricsRecorder metricsRecorder;

    public SaTokenEventPublisher(ApplicationEventPublisher eventPublisher) {
        this(eventPublisher, null);
    }

    public SaTokenEventPublisher(ApplicationEventPublisher eventPublisher, SaTokenMetricsRecorder metricsRecorder) {
        this.eventPublisher = eventPublisher;
        this.metricsRecorder = metricsRecorder;
    }

    @Override
    public void doLogin(String loginType, Object loginId, String tokenValue, SaLoginParameter loginParameter) {
        log.debug("Sa-Token 账号登录事件: loginType={}, loginId={}, token={}", loginType, loginId, maskToken(tokenValue));
        recordMetric(loginType, "login");
        publishSafely("SaLoginEvent", new SaLoginEvent(this, loginType, loginId, tokenValue, loginParameter));
    }

    @Override
    public void doBeforeLogout(String loginType, Object loginId, String tokenValue, SaLogoutParameter logoutParameter) {
        log.debug("Sa-Token 账号注销前置事件: loginType={}, loginId={}", loginType, loginId);
        publishSafely("SaBeforeLogoutEvent", new SaBeforeLogoutEvent(this, loginType, loginId, tokenValue, logoutParameter));
    }

    @Override
    public void doLogout(String loginType, Object loginId, String tokenValue) {
        log.debug("Sa-Token 账号注销事件: loginType={}, loginId={}", loginType, loginId);
        recordMetric(loginType, "logout");
        publishSafely("SaLogoutEvent", new SaLogoutEvent(this, loginType, loginId, tokenValue));
    }

    @Override
    public void doBeforeKickout(String loginType, Object loginId, String tokenValue, SaLogoutParameter logoutParameter) {
        log.debug("Sa-Token 账号被踢下线前置事件: loginType={}, loginId={}", loginType, loginId);
        publishSafely("SaBeforeKickoutEvent", new SaBeforeKickoutEvent(this, loginType, loginId, tokenValue, logoutParameter));
    }

    @Override
    public void doKickout(String loginType, Object loginId, String tokenValue) {
        log.debug("Sa-Token 账号被踢下线事件: loginType={}, loginId={}", loginType, loginId);
        recordMetric(loginType, "kickout");
        publishSafely("SaKickoutEvent", new SaKickoutEvent(this, loginType, loginId, tokenValue));
    }

    @Override
    public void doBeforeReplaced(String loginType, Object loginId, String tokenValue, SaLogoutParameter logoutParameter) {
        log.debug("Sa-Token 账号被顶下线前置事件: loginType={}, loginId={}", loginType, loginId);
        publishSafely("SaBeforeReplacedEvent", new SaBeforeReplacedEvent(this, loginType, loginId, tokenValue, logoutParameter));
    }

    @Override
    public void doReplaced(String loginType, Object loginId, String tokenValue) {
        log.debug("Sa-Token 账号被顶下线事件: loginType={}, loginId={}", loginType, loginId);
        recordMetric(loginType, "replaced");
        publishSafely("SaReplacedEvent", new SaReplacedEvent(this, loginType, loginId, tokenValue));
    }

    @Override
    public void doDisable(String loginType, Object loginId, String service, int level, long disableTime) {
        log.debug("Sa-Token 账号封禁事件: loginType={}, loginId={}, service={}, level={}, disableTime={}",
                loginType, loginId, service, level, disableTime);
        recordMetric(loginType, "disable");
        publishSafely("SaDisableEvent", new SaDisableEvent(this, loginType, loginId, service, level, disableTime));
    }

    @Override
    public void doUntieDisable(String loginType, Object loginId, String service) {
        log.debug("Sa-Token 账号解封事件: loginType={}, loginId={}, service={}", loginType, loginId, service);
        recordMetric(loginType, "untie_disable");
        publishSafely("SaUntieDisableEvent", new SaUntieDisableEvent(this, loginType, loginId, service));
    }

    @Override
    public void doOpenSafe(String loginType, String tokenValue, String service, long safeTime) {
        log.debug("Sa-Token 开启二级安全认证事件: loginType={}, service={}, safeTime={}", loginType, service, safeTime);
        recordMetric(loginType, "open_safe");
        publishSafely("SaOpenSafeEvent", new SaOpenSafeEvent(this, loginType, tokenValue, service, safeTime));
    }

    @Override
    public void doCloseSafe(String loginType, String tokenValue, String service) {
        log.debug("Sa-Token 关闭二级安全认证事件: loginType={}, service={}", loginType, service);
        recordMetric(loginType, "close_safe");
        publishSafely("SaCloseSafeEvent", new SaCloseSafeEvent(this, loginType, tokenValue, service));
    }

    @Override
    public void doCreateSession(String id) {
        log.debug("Sa-Token 创建 Session: id={}", id);
    }

    @Override
    public void doLogoutSession(String id) {
        log.debug("Sa-Token 注销 Session: id={}", id);
    }

    @Override
    public void doRenewTimeout(String loginType, Object loginId, String tokenValue, long timeout) {
        log.debug("Sa-Token 续签 Token: loginType={}, loginId={}, token={}, timeout={}s",
                loginType, loginId, maskToken(tokenValue), timeout);
        recordMetric(loginType, "renew_timeout");
        publishSafely("SaRenewTimeoutEvent", new SaRenewTimeoutEvent(this, loginType, loginId, tokenValue, timeout));
    }

    private void publishSafely(String eventName, ApplicationEvent event) {
        if (eventPublisher == null || event == null) {
            return;
        }
        try {
            eventPublisher.publishEvent(event);
        } catch (Exception ex) {
            log.warn("发布 Sa-Token 领域事件 [{}] 异常，已隔离不影响认证主流程: {}", eventName, ex.getMessage(), ex);
        }
    }

    private void recordMetric(String loginType, String event) {
        SaTokenMetricsRecorder recorder = metricsRecorder != null ? metricsRecorder : SaTokenMetricsRecorder.Holder.get();
        try {
            recorder.recordAuthEvent(loginType, event);
        } catch (Exception ignored) {
        }
    }

    private static String maskToken(String tokenValue) {
        if (tokenValue == null || tokenValue.isBlank()) {
            return "";
        }
        String trimmed = tokenValue.trim();
        if (trimmed.length() <= 8) {
            return DesensitizeUtil.password(trimmed);
        }
        return DesensitizeUtil.maskKeepHeadTail(trimmed, 4, 4);
    }
}
