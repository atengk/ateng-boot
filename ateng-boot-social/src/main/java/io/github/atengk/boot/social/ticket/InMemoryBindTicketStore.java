package io.github.atengk.boot.social.ticket;

import io.github.atengk.boot.social.model.SocialUser;
import io.github.atengk.boot.social.support.BoundedTtlStore;

import java.time.Clock;
import java.time.Duration;

/**
 * 基于纯 JDK 17 虚拟线程安全有界 TTL 容器的绑定票据缓存仓库
 *
 * @author Ateng
 * @since 2026-11-03
 */
public class InMemoryBindTicketStore implements BindTicketStore {

    private final BoundedTtlStore<SocialUser> store;
    private final Duration defaultTimeout;

    public InMemoryBindTicketStore() {
        this(10_000L, DEFAULT_TICKET_TIMEOUT);
    }

    public InMemoryBindTicketStore(long maximumSize) {
        this(maximumSize, DEFAULT_TICKET_TIMEOUT);
    }

    public InMemoryBindTicketStore(long maximumSize, Duration defaultTimeout) {
        this(maximumSize, defaultTimeout, Clock.systemUTC());
    }

    public InMemoryBindTicketStore(long maximumSize, Duration defaultTimeout, Clock clock) {
        this.defaultTimeout = defaultTimeout != null ? defaultTimeout : DEFAULT_TICKET_TIMEOUT;
        this.store = new BoundedTtlStore<>(maximumSize, this.defaultTimeout, clock);
    }

    @Override
    public String createTicket(SocialUser socialUser) {
        return createTicket(socialUser, this.defaultTimeout);
    }

    @Override
    public void save(String bindTicket, SocialUser socialUser, Duration timeout) {
        if (bindTicket == null || bindTicket.isBlank() || socialUser == null) {
            return;
        }
        Duration effectiveTimeout = timeout != null ? timeout : this.defaultTimeout;
        store.put(bindTicket, socialUser, effectiveTimeout);
    }

    @Override
    public SocialUser remove(String bindTicket) {
        return store.consume(bindTicket);
    }

    @Override
    public SocialUser get(String bindTicket) {
        return store.get(bindTicket);
    }

    @Override
    public boolean contains(String bindTicket) {
        return store.contains(bindTicket);
    }
}
