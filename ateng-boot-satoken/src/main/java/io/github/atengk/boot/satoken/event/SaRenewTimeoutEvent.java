package io.github.atengk.boot.satoken.event;

import lombok.Getter;
import org.springframework.context.ApplicationEvent;

/**
 * Sa-Token Token 有效期主动续签原生 Spring 事件
 *
 * @author Ateng
 * @since 2026-12-26
 */
@Getter
public class SaRenewTimeoutEvent extends ApplicationEvent {

    private final String loginType;
    private final Object loginId;
    private final String tokenValue;
    private final long timeout;

    public SaRenewTimeoutEvent(Object source, String loginType, Object loginId, String tokenValue, long timeout) {
        super(source);
        this.loginType = loginType;
        this.loginId = loginId;
        this.tokenValue = tokenValue;
        this.timeout = timeout;
    }
}
