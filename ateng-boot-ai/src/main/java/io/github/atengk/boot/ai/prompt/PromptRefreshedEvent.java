package io.github.atengk.boot.ai.prompt;

import org.springframework.context.ApplicationEvent;

import java.util.Objects;

/**
 * 提示词缓存失效与热刷新领域事件
 * <p>
 * 在本地调用 {@link PromptRegistry#invalidate} / {@link PromptRegistry#refresh}
 * 或接收到远端 Redis Pub/Sub 集群同步消息时发布，用于驱动本地监听器或跨节点一致性刷新。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-16
 */
public class PromptRefreshedEvent extends ApplicationEvent {

    private static final long serialVersionUID = 1L;

    /**
     * 刷新或失效动作类型
     */
    public enum Action {
        REFRESH,
        INVALIDATE
    }

    private final String scope;
    private final String code;
    private final boolean allScopes;
    private final boolean fromCluster;
    private final Action action;

    public PromptRefreshedEvent(
            Object source,
            String scope,
            String code,
            boolean allScopes,
            boolean fromCluster,
            Action action) {
        super(source);
        this.scope = scope;
        this.code = code;
        this.allScopes = allScopes;
        this.fromCluster = fromCluster;
        this.action = Objects.requireNonNull(action, "action 不能为空");
    }

    public String getScope() {
        return scope;
    }

    public String getCode() {
        return code;
    }

    public boolean isAllScopes() {
        return allScopes;
    }

    public boolean isFromCluster() {
        return fromCluster;
    }

    public Action getAction() {
        return action;
    }
}
