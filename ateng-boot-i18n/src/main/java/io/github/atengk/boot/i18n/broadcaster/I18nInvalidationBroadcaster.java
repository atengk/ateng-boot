package io.github.atengk.boot.i18n.broadcaster;

import java.util.Locale;

/**
 * 动态国际化缓存失效广播器抽象
 * 负责在触发缓存失效时发布本地领域事件并在多节点集群环境下向其他实例同步失效指令
 *
 * @author Ateng
 * @since 2026-12-16
 */
@FunctionalInterface
public interface I18nInvalidationBroadcaster {

    /**
     * 广播指定作用域与语种的缓存失效通知
     *
     * @param scope  受影响作用域（null 表示全部作用域）
     * @param locale 受影响语种（null 表示全部语种）
     */
    void broadcast(String scope, Locale locale);
}
