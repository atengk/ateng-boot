package io.github.atengk.boot.mail.registry;

/**
 * 邮件发信账号热驱逐集群广播 SPI（解耦可选 Redis 依赖防 NoClassDefFoundError）
 *
 * @author Ateng
 * @since 2026-12-09
 */
@FunctionalInterface
public interface MailAccountEvictBroadcaster {

    /**
     * 向集群其他节点广播动态账号缓存驱逐指令
     *
     * @param accountName 待驱逐的账号逻辑名称，null 表示全量清空所有动态缓存
     */
    void publishEvict(String accountName);

    /**
     * 向集群其他节点广播精准驱逐指定动态账号指令
     *
     * @param accountName 待驱逐的账号逻辑名称
     */
    default void evict(String accountName) {
        publishEvict(accountName);
    }

    /**
     * 向集群其他节点广播全量清空动态账号缓存指令
     */
    default void evictAll() {
        publishEvict(null);
    }
}
