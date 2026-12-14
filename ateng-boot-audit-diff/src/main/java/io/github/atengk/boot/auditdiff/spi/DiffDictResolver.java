package io.github.atengk.boot.auditdiff.spi;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 动态字典译文解析扩展 SPI 契约
 * 用于在对象变更对比瞬间同步固化原始编码与可读显示文本，默认提供基于单值映射的批量防 N+1 聚合实现
 *
 * @author Ateng
 * @since 2026-12-14
 */
@FunctionalInterface
public interface DiffDictResolver {

    /**
     * 根据字典类型与原始编码值解析对应的可读展示文本
     *
     * @param dictType 字典类型编码
     * @param rawValue 原始编码值文本
     * @return 可读展示文本；未匹配时可返回 null（由引擎自动回退原始值）
     */
    String resolve(String dictType, String rawValue);

    /**
     * 按字典类型批量解析多个原始编码值（防 N+1 默认扩展点）
     * 引擎在单次 Diff 收口阶段按 {@code dictType} 聚合全部待译值并一次性调用本方法
     *
     * @param dictType  字典类型编码
     * @param rawValues 去重后的待翻译原始编码集合
     * @return 原始编码到可读展示文本的映射表（缺失键将自动回退原始值）
     */
    default Map<String, String> resolveBatch(String dictType, Collection<String> rawValues) {
        if (dictType == null || dictType.isBlank() || rawValues == null || rawValues.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, String> resolved = new LinkedHashMap<>();
        for (String rawValue : rawValues) {
            if (rawValue == null || resolved.containsKey(rawValue)) {
                continue;
            }
            String label = resolve(dictType, rawValue);
            if (label != null) {
                resolved.put(rawValue, label);
            }
        }
        return resolved;
    }
}
