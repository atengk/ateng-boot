package io.github.atengk.boot.workflow.persistence;

import io.github.atengk.boot.workflow.exception.WorkflowException;
import io.github.atengk.boot.workflow.exception.WorkflowResultCode;
import io.github.atengk.boot.workflow.properties.WorkflowProperties;
import org.springframework.util.StringUtils;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 工作流 7 张持久化表名元数据、动态表前缀映射与免租户拦截集合计算器
 *
 * @author Ateng
 * @since 2026-12-14
 */
public final class WorkflowTableNames {

    public static final String DEFAULT_PREFIX = "wf_";

    public static final String SUFFIX_PROCESS_DEF = "process_def";
    public static final String SUFFIX_PROCESS_DEF_VERSION = "process_def_version";
    public static final String SUFFIX_INSTANCE = "instance";
    public static final String SUFFIX_EXECUTION_TOKEN = "execution_token";
    public static final String SUFFIX_TASK = "task";
    public static final String SUFFIX_TASK_HISTORY = "task_history";
    public static final String SUFFIX_CC_RECORD = "cc_record";

    public static final String PROCESS_DEF = DEFAULT_PREFIX + SUFFIX_PROCESS_DEF;
    public static final String PROCESS_DEF_VERSION = DEFAULT_PREFIX + SUFFIX_PROCESS_DEF_VERSION;
    public static final String INSTANCE = DEFAULT_PREFIX + SUFFIX_INSTANCE;
    public static final String EXECUTION_TOKEN = DEFAULT_PREFIX + SUFFIX_EXECUTION_TOKEN;
    public static final String TASK = DEFAULT_PREFIX + SUFFIX_TASK;
    public static final String TASK_HISTORY = DEFAULT_PREFIX + SUFFIX_TASK_HISTORY;
    public static final String CC_RECORD = DEFAULT_PREFIX + SUFFIX_CC_RECORD;

    public static final List<String> LOGICAL_TABLES = List.of(
            PROCESS_DEF,
            PROCESS_DEF_VERSION,
            INSTANCE,
            EXECUTION_TOKEN,
            TASK,
            TASK_HISTORY,
            CC_RECORD
    );

    private static final List<String> TABLE_SUFFIXES = List.of(
            SUFFIX_PROCESS_DEF,
            SUFFIX_PROCESS_DEF_VERSION,
            SUFFIX_INSTANCE,
            SUFFIX_EXECUTION_TOKEN,
            SUFFIX_TASK,
            SUFFIX_TASK_HISTORY,
            SUFFIX_CC_RECORD
    );

    private WorkflowTableNames() {
    }

    /**
     * 校验表前缀合法性并构建 O(1) 逻辑表名到物理表名的只读映射（键均归一化为小写）
     *
     * @param tablePrefix 配置表前缀（默认 wf_）
     * @return 不可变逻辑表名 -> 物理表名映射
     */
    public static Map<String, String> buildLogicalToPhysicalMap(String tablePrefix) {
        String safePrefix = validatePrefix(tablePrefix);
        Map<String, String> mapping = new LinkedHashMap<>(TABLE_SUFFIXES.size());
        for (String suffix : TABLE_SUFFIXES) {
            mapping.put((DEFAULT_PREFIX + suffix).toLowerCase(Locale.ROOT), safePrefix + suffix);
        }
        return Collections.unmodifiableMap(mapping);
    }

    /**
     * 解析需要向 Core {@code TenantIgnoreTableProvider} 注册的工作流免租户过滤表名集合
     * <p>
     * 同时返回 7 张逻辑表名与 7 张前缀映射后的物理表名，确保不论多租户插件与动态表名插件先后顺序均 100% 豁免。
     * </p>
     *
     * @param tablePrefix 配置表前缀（默认 wf_）
     * @return 不可变免租户过滤表名集合
     */
    public static Set<String> resolveTenantIgnoreTables(String tablePrefix) {
        Map<String, String> mapping = buildLogicalToPhysicalMap(tablePrefix);
        Set<String> ignoreTables = new LinkedHashSet<>(mapping.size() * 2);
        ignoreTables.addAll(mapping.keySet());
        ignoreTables.addAll(mapping.values());
        return Collections.unmodifiableSet(ignoreTables);
    }

    private static String validatePrefix(String tablePrefix) {
        String candidate = StringUtils.hasText(tablePrefix) ? tablePrefix.trim() : DEFAULT_PREFIX;
        if (!WorkflowProperties.TABLE_PREFIX_PATTERN.matcher(candidate).matches()) {
            throw new WorkflowException(WorkflowResultCode.CONFIG_INVALID,
                    "ateng.boot.workflow.table-prefix 非法，必须匹配正则 ^[a-z][a-z0-9_]{0,31}$: " + tablePrefix);
        }
        return candidate;
    }
}
