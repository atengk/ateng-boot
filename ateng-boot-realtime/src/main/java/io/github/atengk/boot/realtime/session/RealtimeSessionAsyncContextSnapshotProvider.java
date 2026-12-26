package io.github.atengk.boot.realtime.session;

import io.github.atengk.boot.core.context.AsyncContextSnapshotProvider;

/**
 * 实时会话线程上下文异步透传扩展提供者
 * <p>
 * 实现 {@code ateng-boot-core} 的 {@link AsyncContextSnapshotProvider} SPI，
 * 将 {@link RealtimeSessionContextHolder} 无缝接入 Core 受管线程池与 {@code AsyncContext}，
 * 使 {@code @RealtimeAction(async = true)} 与业务 {@code @Async} 任务自动透传当前 {@link RealtimeSession} 并在结束时精准还原现场。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
public class RealtimeSessionAsyncContextSnapshotProvider implements AsyncContextSnapshotProvider {

    @Override
    public Object capture() {
        return RealtimeSessionContextHolder.getSession();
    }

    @Override
    public void apply(Object snapshot) {
        if (snapshot instanceof RealtimeSession session) {
            RealtimeSessionContextHolder.setSession(session);
        } else {
            RealtimeSessionContextHolder.clear();
        }
    }

    @Override
    public void restore(Object previous) {
        if (previous instanceof RealtimeSession session) {
            RealtimeSessionContextHolder.setSession(session);
        } else {
            RealtimeSessionContextHolder.clear();
        }
    }
}
