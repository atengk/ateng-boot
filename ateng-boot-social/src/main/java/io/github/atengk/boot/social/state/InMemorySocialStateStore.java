package io.github.atengk.boot.social.state;

import io.github.atengk.boot.social.model.StateContext;
import io.github.atengk.boot.social.support.BoundedTtlStore;

import java.time.Clock;
import java.time.Duration;

/**
 * 基于纯 JDK 17 虚拟线程安全有界 TTL 容器的单机防伪 State 存储实现
 *
 * @author Ateng
 * @since 2026-12-07
 */
public class InMemorySocialStateStore implements SocialStateStore {

    private final BoundedTtlStore<StateContext> store;
    private final Duration defaultTimeout;

    public InMemorySocialStateStore() {
        this(10_000L, DEFAULT_STATE_TIMEOUT);
    }

    public InMemorySocialStateStore(long maximumSize, Duration defaultTimeout) {
        this(maximumSize, defaultTimeout, Clock.systemUTC());
    }

    public InMemorySocialStateStore(long maximumSize, Duration defaultTimeout, Clock clock) {
        this.defaultTimeout = defaultTimeout != null ? defaultTimeout : DEFAULT_STATE_TIMEOUT;
        this.store = new BoundedTtlStore<>(maximumSize, this.defaultTimeout, clock);
    }

    @Override
    public String generateState(StateContext context) {
        return generateState(context, this.defaultTimeout);
    }

    @Override
    public void save(String state, StateContext context, Duration timeout) {
        if (state == null || state.isBlank() || context == null) {
            return;
        }
        Duration effectiveTimeout = timeout != null ? timeout : this.defaultTimeout;
        store.put(state, context, effectiveTimeout);
    }

    @Override
    public StateContext consume(String state) {
        return store.consume(state);
    }

    @Override
    public StateContext get(String state) {
        return store.get(state);
    }

    @Override
    public boolean contains(String state) {
        return store.contains(state);
    }
}
