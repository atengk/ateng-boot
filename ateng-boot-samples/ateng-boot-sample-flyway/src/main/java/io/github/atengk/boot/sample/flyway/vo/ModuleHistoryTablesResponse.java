package io.github.atengk.boot.sample.flyway.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * 同库模块历史记录表清单与局部回调追踪视图对象
 *
 * @author Ateng
 * @since 2026-12-02
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ModuleHistoryTablesResponse {

    /**
     * 全部受管历史表集合（含已停用及孤儿显式历史表，用于免多租户 SQL 过滤联动）
     */
    private Set<String> managedHistoryTables;

    /**
     * 当前处于启用状态的受管历史表集合
     */
    private Set<String> enabledHistoryTables;

    /**
     * workflow 模块局部回调触发表清单（验证零全局广播污染）
     */
    private List<String> workflowCallbackTables;

    public Set<String> getManagedHistoryTables() {
        return managedHistoryTables != null ? managedHistoryTables : Collections.emptySet();
    }

    public Set<String> getEnabledHistoryTables() {
        return enabledHistoryTables != null ? enabledHistoryTables : Collections.emptySet();
    }

    public List<String> getWorkflowCallbackTables() {
        return workflowCallbackTables != null ? workflowCallbackTables : Collections.emptyList();
    }
}
