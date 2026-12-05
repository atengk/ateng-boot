package io.github.atengk.boot.satoken.event;

import io.github.atengk.boot.satoken.cluster.enums.SaTokenClusterEventType;
import lombok.Getter;
import org.springframework.context.ApplicationEvent;

/**
 * 接收异地节点 Sa-Token 安全下线集群广播后在本地触发的同步事件（仅供本地联动切断等可选组件订阅，绝不再次回流集群广播）
 *
 * @author Ateng
 * @since 2026-12-05
 */
@Getter
public class SaClusterSecuritySyncEvent extends ApplicationEvent {

    private final SaTokenClusterEventType eventType;
    private final String loginType;
    private final String tenantId;
    private final String targetKey;

    public SaClusterSecuritySyncEvent(Object source,
                                      SaTokenClusterEventType eventType,
                                      String loginType,
                                      String tenantId,
                                      String targetKey) {
        super(source);
        this.eventType = eventType;
        this.loginType = loginType;
        this.tenantId = tenantId;
        this.targetKey = targetKey;
    }
}
