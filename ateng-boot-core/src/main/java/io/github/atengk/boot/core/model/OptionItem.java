package io.github.atengk.boot.core.model;

import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serial;
import java.io.Serializable;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 面向前端组件库标准下拉选择器与过滤器的强类型选项键值对模型
 * 封装编码、展示标签、禁用状态与扩展元数据
 *
 * @param <T> 编码类型
 * @author Ateng
 * @since 2026-10-28
 */
@Data
@Builder
@NoArgsConstructor
public class OptionItem<T> implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 选项值/状态编码
     */
    private T code;

    /**
     * 选项展示标签/文本
     */
    private String label;

    /**
     * 是否禁用
     */
    @Builder.Default
    private Boolean disabled = false;

    /**
     * 扩展元数据（如颜色 tag、排序、描述或业务自定义参数，默认不可变空 Map）
     */
    @Builder.Default
    private Map<String, Object> extra = Collections.emptyMap();

    /**
     * 全参构造方法（对 disabled 与 extra 执行空安全及防御性只读拷贝）
     *
     * @param code     选项编码
     * @param label    展示标签
     * @param disabled 是否禁用（null 归一为 false）
     * @param extra    扩展元数据（null 归一为空 Map，非空执行不可变拷贝防缓存污染）
     */
    public OptionItem(T code, String label, Boolean disabled, Map<String, Object> extra) {
        this.code = code;
        this.label = label;
        this.disabled = Boolean.TRUE.equals(disabled);
        this.extra = safeExtra(extra);
    }

    /**
     * 设置禁用状态（空值安全归一为 false）
     *
     * @param disabled 是否禁用
     */
    public void setDisabled(Boolean disabled) {
        this.disabled = Boolean.TRUE.equals(disabled);
    }

    /**
     * 设置扩展元数据（空值安全归一为空 Map 并做不可变拷贝，防止外部持引用篡改）
     *
     * @param extra 扩展元数据
     */
    public void setExtra(Map<String, Object> extra) {
        this.extra = safeExtra(extra);
    }

    /**
     * 复制当前选项模型副本（用于只读缓存对外安全派发，避免调用方修改污染共享缓存）
     *
     * @return 独立的 OptionItem 副本
     */
    public OptionItem<T> copy() {
        return new OptionItem<>(this.code, this.label, this.disabled, this.extra);
    }

    /**
     * 快捷构建启用的标准选项项
     *
     * @param code  选项编码
     * @param label 选项展示标签
     * @param <T>   编码类型
     * @return 选项项实例
     */
    public static <T> OptionItem<T> of(T code, String label) {
        return new OptionItem<>(code, label, false, Collections.emptyMap());
    }

    /**
     * 快捷构建带禁用标记的标准选项项
     *
     * @param code     选项编码
     * @param label    选项展示标签
     * @param disabled 是否禁用
     * @param <T>      编码类型
     * @return 选项项实例
     */
    public static <T> OptionItem<T> of(T code, String label, Boolean disabled) {
        return new OptionItem<>(code, label, disabled, Collections.emptyMap());
    }

    /**
     * 快捷构建带禁用标记与扩展元数据的标准选项项
     *
     * @param code     选项编码
     * @param label    选项展示标签
     * @param disabled 是否禁用
     * @param extra    扩展元数据
     * @param <T>      编码类型
     * @return 选项项实例
     */
    public static <T> OptionItem<T> of(T code, String label, Boolean disabled, Map<String, Object> extra) {
        return new OptionItem<>(code, label, disabled, extra);
    }

    private static Map<String, Object> safeExtra(Map<String, Object> extra) {
        if (extra == null || extra.isEmpty()) {
            return Collections.emptyMap();
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(extra));
    }
}
