package io.github.atengk.boot.i18n.broadcaster;

import io.github.atengk.boot.i18n.event.I18nMessageRefreshEvent;
import org.springframework.context.ApplicationEventPublisher;

import java.util.Locale;

/**
 * 单机进程内动态国际化缓存失效广播器
 * 当未启用或未装配 Redis Pub/Sub 时作为默认实现，直接向当前 Spring 上下文广播 {@link I18nMessageRefreshEvent}
 *
 * @author Ateng
 * @since 2026-12-16
 */
public class LocalI18nInvalidationBroadcaster implements I18nInvalidationBroadcaster {

    private final ApplicationEventPublisher eventPublisher;

    public LocalI18nInvalidationBroadcaster(ApplicationEventPublisher eventPublisher) {
        this.eventPublisher = eventPublisher;
    }

    @Override
    public void broadcast(String scope, Locale locale) {
        if (eventPublisher != null) {
            eventPublisher.publishEvent(new I18nMessageRefreshEvent(this, scope, locale, false));
        }
    }
}
