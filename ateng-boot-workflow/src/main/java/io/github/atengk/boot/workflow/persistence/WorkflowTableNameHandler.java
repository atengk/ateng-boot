package io.github.atengk.boot.workflow.persistence;

import com.baomidou.mybatisplus.extension.plugins.handler.TableNameHandler;

import java.util.Locale;
import java.util.Map;

/**
 * 工作流专用 O(1) 动态表前缀路由处理器
 * <p>
 * 仅对 {@link WorkflowTableNames} 定义的 7 张工作流逻辑表按配置的 {@code table-prefix} 重命名，
 * 宿主及其他模块表原样透传零副作用；支持保留 SQL 原生反引号/双引号与大小写不敏感匹配。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class WorkflowTableNameHandler implements TableNameHandler {

    private final Map<String, String> logicalToPhysical;

    /**
     * 构造工作流动态表名处理器
     *
     * @param tablePrefix 工作流物理表前缀（如 oa_）
     */
    public WorkflowTableNameHandler(String tablePrefix) {
        this.logicalToPhysical = WorkflowTableNames.buildLogicalToPhysicalMap(tablePrefix);
    }

    @Override
    public String dynamicTableName(String sql, String tableName) {
        if (tableName == null || tableName.isBlank()) {
            return tableName;
        }
        String trimmed = tableName.trim();
        char quoteChar = 0;
        String bare = trimmed;
        if (trimmed.length() >= 2
                && ((trimmed.startsWith("`") && trimmed.endsWith("`"))
                || (trimmed.startsWith("\"") && trimmed.endsWith("\"")))) {
            quoteChar = trimmed.charAt(0);
            bare = trimmed.substring(1, trimmed.length() - 1).trim();
        }
        String physical = logicalToPhysical.get(bare.toLowerCase(Locale.ROOT));
        if (physical == null) {
            return tableName;
        }
        return quoteChar != 0 ? quoteChar + physical + quoteChar : physical;
    }
}
