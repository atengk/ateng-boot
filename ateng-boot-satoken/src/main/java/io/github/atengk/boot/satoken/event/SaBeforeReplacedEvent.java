package io.github.atengk.boot.satoken.event;

import cn.dev33.satoken.stp.parameter.SaLogoutParameter;
import lombok.Getter;
import org.springframework.context.ApplicationEvent;

/**
 * Sa-Token 账号被顶替下线前置原生 Spring 事件（在清理 Token-Session 之前触发）
 *
 * @author Ateng
 * @since 2026-12-26
 */
@Getter
public class SaBeforeReplacedEvent extends ApplicationEvent {

    private final String loginType;
    private final Object loginId;
    private final String tokenValue;
    private final SaLogoutParameter logoutParameter;

    public SaBeforeReplacedEvent(Object source, String loginType, Object loginId, String tokenValue, SaLogoutParameter logoutParameter) {
        super(source);
        this.loginType = loginType;
        this.loginId = loginId;
        this.tokenValue = tokenValue;
        this.logoutParameter = logoutParameter;
    }
}
