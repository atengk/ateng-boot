package io.github.atengk.boot.mybatisplus.plugin;

import com.baomidou.mybatisplus.extension.plugins.handler.TableNameHandler;
import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import org.springframework.core.annotation.AnnotationAwareOrderComparator;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 组合式动态表名处理器，按序链式聚合多个 {@link TableNameHandler}
 * <p>
 * 自动展平嵌套的 {@link CompositeTableNameHandler}、跳过空处理器、按对象引用保序去重并感知 Spring {@code @Order}/{@code Ordered}，
 * 同时对每个处理器产出的物理表名执行严格 SQL 标识符白名单校验，从根源阻断二阶 SQL 注入与 {@code FROM null} 故障。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class CompositeTableNameHandler implements TableNameHandler {

    /**
     * 合法 SQL 物理表名白名单（支持可选 schema 前缀与反引号/双引号/方括号包裹，总长上限 256）
     */
    private static final int MAX_TABLE_NAME_LENGTH = 256;
    private static final Pattern SAFE_SEGMENT_PATTERN = Pattern.compile("^[a-zA-Z_][a-zA-Z0-9_$]{0,127}$");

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
        // 支持非 Spring 直接构造场景下依然遵循 @Order / Ordered 排序契约
        AnnotationAwareOrderComparator.sort(flattened);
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
                String trimmed = mapped.trim();
                validateSafeTableName(trimmed);
                current = trimmed;
            }
        }
        return current;
    }

    /**
     * 校验动态映射产出的物理表名是否符合合法 SQL 标识符白名单，防御二阶 SQL 注入
     *
     * @param tableName 待校验物理表名（已去除首尾空白）
     */
    public static void validateSafeTableName(String tableName) {
        if (tableName == null || tableName.isEmpty() || tableName.length() > MAX_TABLE_NAME_LENGTH) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST,
                    "动态表名映射结果为空或长度超限（最大 " + MAX_TABLE_NAME_LENGTH + " 字符）");
        }
        if (tableName.contains("--") || tableName.contains("/*") || tableName.contains("*/")
                || tableName.indexOf(';') >= 0) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST,
                    "动态表名包含非法 SQL 控制字符，已拦截防注入");
        }
        String[] segments = tableName.split("\\.", -1);
        if (segments.length > 3) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST,
                    "动态表名层级超限（最多允许 catalog.schema.table 三级标识）");
        }
        for (String segment : segments) {
            String bare = stripMatchedQuotes(segment);
            if (bare == null || !SAFE_SEGMENT_PATTERN.matcher(bare).matches()) {
                throw new BusinessException(CommonResultCode.BAD_REQUEST,
                        "动态表名片段不合法，已阻断二阶 SQL 注入风险");
            }
        }
    }

    private static String stripMatchedQuotes(String segment) {
        if (segment == null || segment.isEmpty()) {
            return null;
        }
        char first = segment.charAt(0);
        char last = segment.charAt(segment.length() - 1);
        if (first == '`' || first == '"' || first == '[') {
            char expectedEnd = first == '[' ? ']' : first;
            if (segment.length() < 3 || last != expectedEnd) {
                return null;
            }
            return segment.substring(1, segment.length() - 1);
        }
        if (last == '`' || last == '"' || last == ']') {
            return null;
        }
        return segment;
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
