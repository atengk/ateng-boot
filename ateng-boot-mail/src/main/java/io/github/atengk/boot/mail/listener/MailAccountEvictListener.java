package io.github.atengk.boot.mail.listener;

import io.github.atengk.boot.mail.event.MailAccountEvictEvent;
import io.github.atengk.boot.mail.registry.MailAccountEvictBroadcaster;
import io.github.atengk.boot.mail.registry.MailAccountRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;

import java.util.Objects;

/**
 * 动态发信账号驱逐领域事件监听器
 * <p>
 * 响应 {@link MailAccountEvictEvent} 领域事件，联动本地 {@link MailAccountRegistry}
 * 精准热注销或全量清理受管动态账号及其底层物理 Sender；若启用集群广播且事件源自本节点，则自动同步广播至 Redis Pub/Sub 频道。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-22
 */
public class MailAccountEvictListener {

    private static final Logger log = LoggerFactory.getLogger(MailAccountEvictListener.class);

    private final MailAccountRegistry accountRegistry;
    private final MailAccountEvictBroadcaster clusterBroadcaster;

    public MailAccountEvictListener(MailAccountRegistry accountRegistry) {
        this(accountRegistry, null);
    }

    public MailAccountEvictListener(MailAccountRegistry accountRegistry, MailAccountEvictBroadcaster clusterBroadcaster) {
        this.accountRegistry = Objects.requireNonNull(accountRegistry, "accountRegistry must not be null");
        this.clusterBroadcaster = clusterBroadcaster;
    }

    /**
     * 处理动态账号驱逐领域事件并按需向集群节点同步广播
     *
     * @param event 账号驱逐领域事件
     */
    @EventListener
    public void onMailAccountEvict(MailAccountEvictEvent event) {
        if (event == null) {
            return;
        }
        if (event.isClearAll()) {
            log.info("Handling MailAccountEvictEvent: clearing all dynamic mail account caches");
            accountRegistry.clearDynamic();
        } else {
            String accountName = event.getAccountName();
            log.info("Handling MailAccountEvictEvent: evicting dynamic mail account cache for [{}]", accountName);
            accountRegistry.evictDynamic(accountName);
        }

        if (clusterBroadcaster != null && !event.isFromCluster()) {
            clusterBroadcaster.publishEvict(event.getAccountName());
        }
    }
}
