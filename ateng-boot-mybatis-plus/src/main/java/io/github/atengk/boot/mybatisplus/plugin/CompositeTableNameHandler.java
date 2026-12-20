package io.github.atengk.boot.mybatisplus.plugin;

import com.baomidou.mybatisplus.extension.plugins.handler.TableNameHandler;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * 组合式动态表名处理器，按序链式聚合多个 {@link TableNameHandler}
 * <p>
 * 自动展平嵌套的 {@link CompositeTableNameHandler}、跳过空处理器并按对象引用保序去重，
 * 保障多个独立 Starter 与宿主应用各自的动态表名映射共存且互不覆盖。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class CompositeTableNameHandler implements TableNameHandler {

    private final List<TableNameHandler> delegates;

    /**
     * 基于给定的动态表名处理器集合构建组合处理器
     *
     * @param handlers 动态表名处理器集合（可为 null 或含 null 元素）
     */
    public CompositeTableNameHandler(Collection<TableNameHandler> handlers) {
        List<TableNameHandler> flattened = new ArrayList<>();
        Set<TableNameHandler> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        collectDelegates(flattened, seen, handlers);
        this.delegates = Collections.unmodifiableList(flattened);
    }

    /**
     * 将主处理器与附加处理器集合融合为一个组合动态表名处理器
     *
     * @param primary    主动态表名处理器（可为 null）
     * @param additional 附加动态表名处理器集合（可为 null）
     * @return 融合后的不可变组合动态表名处理器
     */
    public static CompositeTableNameHandler merge(TableNameHandler primary, Collection<TableNameHandler> additional) {
        List<TableNameHandler> combined = new ArrayList<>();
        if (primary != null) {
            combined.add(primary);
        }
        if (additional != null) {
            combined.addAll(additional);
        }
        return new CompositeTableNameHandler(combined);
    }

    /**
     * 获取展平且去重后的只读委派处理器列表
     *
     * @return 只读处理器列表
     */
    public List<TableNameHandler> getDelegates() {
        return delegates;
    }

    @Override
    public String dynamicTableName(String sql, String tableName) {
        if (tableName == null) {
            return null;
        }
        String current = tableName;
        for (TableNameHandler delegate : delegates) {
            String mapped = delegate.dynamicTableName(sql, current);
            if (mapped != null && !mapped.isBlank()) {
                current = mapped;
            }
        }
        return current;
    }

    private static void collectDelegates(List<TableNameHandler> target,
                                         Set<TableNameHandler> seen,
                                         Collection<TableNameHandler> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return;
        }
        for (TableNameHandler candidate : candidates) {
            if (candidate == null) {
                continue;
            }
            if (candidate instanceof CompositeTableNameHandler nested) {
                collectDelegates(target, seen, nested.getDelegates());
            } else if (seen.add(candidate)) {
                target.add(candidate);
            }
        }
    }
}
