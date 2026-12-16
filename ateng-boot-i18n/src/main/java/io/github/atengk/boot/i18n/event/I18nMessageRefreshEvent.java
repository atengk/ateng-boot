package io.github.atengk.boot.i18n.event;

import org.springframework.context.ApplicationEvent;

import java.util.Locale;

/**
 * 动态国际化词条缓存刷新领域事件
 * <p>
 * 在本地或集群节点触发词条缓存失效后发布，承载可选的 {@code scope}、{@code locale} 与 {@code fromCluster} 来源标记；
 * 同时因遵循 {@code *MessageRefreshEvent} 命名契约而零耦合触发 {@code ateng-boot-web} {@code EnumDictionaryRegistry} 联动热刷新。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-16
 */
public class I18nMessageRefreshEvent extends ApplicationEvent {

    private static final long serialVersionUID = 1L;

    /**
     * 受影响的作用域（null 表示全部作用域）
     */
    private final String scope;

    /**
     * 受影响的语种（null 表示全部语种）
     */
    private final Locale locale;

    /**
     * 是否来自远端集群节点广播（true 表示远端触发，本地消费者严禁再次回发广播风暴）
     */
    private final boolean fromCluster;

    /**
     * 构造本地触发的全量词条刷新事件
     *
     * @param source 事件源
     */
    public I18nMessageRefreshEvent(Object source) {
        this(source, null, null, false);
    }

    /**
     * 构造本地触发的定向词条刷新事件
     *
     * @param source 事件源
     * @param scope  受影响作用域（null 表示全部作用域）
     * @param locale 受影响语种（null 表示全部语种）
     */
    public I18nMessageRefreshEvent(Object source, String scope, Locale locale) {
        this(source, scope, locale, false);
    }

    /**
     * 全量构造动态国际化词条刷新事件
     *
     * @param source      事件源
     * @param scope       受影响作用域（null 表示全部作用域）
     * @param locale      受影响语种（null 表示全部语种）
     * @param fromCluster 是否源于远端集群广播
     */
    public I18nMessageRefreshEvent(Object source, String scope, Locale locale, boolean fromCluster) {
        super(source);
        this.scope = scope;
        this.locale = locale;
        this.fromCluster = fromCluster;
    }

    public String getScope() {
        return scope;
    }

    public Locale getLocale() {
        return locale;
    }

    public boolean isFromCluster() {
        return fromCluster;
    }
}
