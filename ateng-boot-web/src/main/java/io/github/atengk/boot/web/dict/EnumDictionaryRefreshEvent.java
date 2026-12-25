package io.github.atengk.boot.web.dict;

import org.springframework.context.ApplicationEvent;

import java.io.Serial;
import java.util.Locale;

/**
 * 枚举字典多语言缓存刷新事件
 * 当动态词条发生变更或热更新时发布本事件，触发 {@link EnumDictionaryRegistry} 精确清理指定语种或全量本地化缓存
 *
 * @author Ateng
 * @since 2026-12-16
 */
public class EnumDictionaryRefreshEvent extends ApplicationEvent {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 待清理的目标语种（null 表示清空全部语种缓存）
     */
    private final Locale locale;

    /**
     * 构造全量语种缓存刷新事件
     *
     * @param source 事件源对象
     */
    public EnumDictionaryRefreshEvent(Object source) {
        this(source, null);
    }

    /**
     * 构造按语种精确刷新缓存的事件
     *
     * @param source 事件源对象
     * @param locale 待清理的目标语种（为 null 时清空全部语种缓存）
     */
    public EnumDictionaryRefreshEvent(Object source, Locale locale) {
        super(source);
        this.locale = locale;
    }

    /**
     * 获取待刷新的目标语种
     *
     * @return 目标语种；为 null 表示全量清理
     */
    public Locale getLocale() {
        return locale;
    }
}
