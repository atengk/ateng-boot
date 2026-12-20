package io.github.atengk.boot.flyway.routing;

import io.github.atengk.boot.core.util.FileUtil;
import io.github.atengk.boot.flyway.enums.FlywayResultCode;
import io.github.atengk.boot.flyway.exception.FlywayException;
import io.github.atengk.boot.flyway.properties.AtengFlywayProperties;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 多数据源目标路由共享辅助器（主从过滤、安全路径段清洗、模块标识校验、配置合并与常规代理拆包）
 *
 * @author Ateng
 * @since 2026-11-17
 */
public final class TargetRoutingSupport {

    private static final Pattern MODULE_NAME_PATTERN = Pattern.compile("^[a-zA-Z0-9][a-zA-Z0-9_-]{0,63}$");
    private static final Pattern HISTORY_TABLE_PATTERN = Pattern.compile("^[a-zA-Z_][a-zA-Z0-9_]{0,127}$");
    private static final String MODULE_HISTORY_TABLE_PREFIX = "flyway_schema_history_";

    private TargetRoutingSupport() {
    }

    /**
     * 判断目标数据源标识是否属于只读从库或配置黑名单排除项
     *
     * @param dsKey      数据源标识
     * @param properties ateng-boot-flyway 配置属性
     * @return true 表示必须永久剔除
     */
    public static boolean isExcludedOrSlave(String dsKey, AtengFlywayProperties properties) {
        if (!StringUtils.hasText(dsKey)) {
            return true;
        }
        String normalized = dsKey.trim().toLowerCase(Locale.ROOT);
        AtengFlywayProperties.TargetRoutingProperties routing = properties != null ? properties.getRouting() : null;
        if ((routing == null || routing.isSkipSlave()) && isSlaveNaming(normalized)) {
            return true;
        }
        if (routing != null && !CollectionUtils.isEmpty(routing.getExcludedDataSources())) {
            for (String excluded : routing.getExcludedDataSources()) {
                if (StringUtils.hasText(excluded)
                        && normalized.equals(excluded.trim().toLowerCase(Locale.ROOT))) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 判断数据源或分组名称是否符合从库命名约定（{@code slave}、{@code slave_*}、{@code *_slave}）
     *
     * @param name 数据源或分组名称
     * @return true 表示命中从库命名约定
     */
    public static boolean isSlaveNaming(String name) {
        if (!StringUtils.hasText(name)) {
            return false;
        }
        String normalized = name.trim().toLowerCase(Locale.ROOT);
        return "slave".equals(normalized)
                || normalized.endsWith("_slave")
                || normalized.startsWith("slave_");
    }

    /**
     * 判断分组名称是否符合只读/从库分组命名约定
     *
     * @param groupName 分组名称
     * @return true 表示只读或从库分组
     */
    public static boolean isReadOnlyGroupNaming(String groupName) {
        if (!StringUtils.hasText(groupName)) {
            return false;
        }
        String normalized = groupName.trim().toLowerCase(Locale.ROOT);
        return isSlaveNaming(normalized)
                || normalized.contains("readonly")
                || normalized.contains("read_only")
                || normalized.contains("read-only")
                || normalized.endsWith("_ro")
                || normalized.startsWith("ro_");
    }

    /**
     * 校验并返回安全的脚本目录路径片段，严禁包含路径穿越或跨层分隔符
     *
     * @param targetKey 目标数据源标识
     * @return 安全目录名
     */
    public static String sanitizePathSegment(String targetKey) {
        if (!StringUtils.hasText(targetKey)) {
            throw new FlywayException(FlywayResultCode.CONFIG_INVALID, "目标数据源标识不能为空");
        }
        String trimmed = targetKey.trim();
        if (trimmed.contains("..") || trimmed.contains("/") || trimmed.contains("\\")) {
            throw new FlywayException(FlywayResultCode.CONFIG_INVALID,
                    "目标数据源标识包含非法路径穿越字符: [" + trimmed + "]");
        }
        String sanitized = FileUtil.cleanFilename(trimmed);
        if (!StringUtils.hasText(sanitized) || !sanitized.equals(trimmed)) {
            throw new FlywayException(FlywayResultCode.CONFIG_INVALID,
                    "目标数据源标识包含非法字符或不可作为安全目录名: [" + trimmed + "]");
        }
        return sanitized;
    }

    /**
     * 校验并规范化同库模块逻辑名称（仅允许字母、数字、下划线与短横线，且须以字母或数字开头）
     *
     * @param moduleName 原始模块名称
     * @return 去空白后的合法模块名称
     */
    public static String sanitizeModuleName(String moduleName) {
        if (!StringUtils.hasText(moduleName)) {
            throw new FlywayException(FlywayResultCode.CONFIG_INVALID, "Flyway 模块名称不能为空");
        }
        String trimmed = moduleName.trim();
        if (!MODULE_NAME_PATTERN.matcher(trimmed).matches()) {
            throw new FlywayException(FlywayResultCode.CONFIG_INVALID,
                    "Flyway 模块名称非法（仅允许以字母/数字开头，包含字母、数字、下划线或短横线，最长 64 字符）: [" + trimmed + "]");
        }
        return trimmed;
    }

    /**
     * 根据规范化模块名推导默认迁移历史记录表名（{@code flyway_schema_history_<sanitizedName>}）
     *
     * @param sanitizedModuleName 已校验的模块名称
     * @return 默认模块迁移历史表名
     */
    public static String deriveDefaultModuleTable(String sanitizedModuleName) {
        String validName = sanitizeModuleName(sanitizedModuleName);
        String suffix = validName.toLowerCase(Locale.ROOT).replace('-', '_');
        return MODULE_HISTORY_TABLE_PREFIX + suffix;
    }

    /**
     * 校验迁移历史记录表名是否为合法、无注入风险的 SQL 标识符
     *
     * @param tableName    历史记录表名
     * @param contextLabel 上下文目标标识（用于报错定位）
     * @return 去空白后的合法表名
     */
    public static String validateHistoryTableName(String tableName, String contextLabel) {
        if (!StringUtils.hasText(tableName)) {
            throw new FlywayException(FlywayResultCode.CONFIG_INVALID,
                    "迁移历史表名不能为空 [" + contextLabel + "]");
        }
        String trimmed = tableName.trim();
        if (!HISTORY_TABLE_PATTERN.matcher(trimmed).matches()) {
            throw new FlywayException(FlywayResultCode.CONFIG_INVALID,
                    "迁移历史表名非法（仅允许以字母或下划线开头，包含字母、数字或下划线，最长 128 字符）["
                            + contextLabel + "]: [" + trimmed + "]");
        }
        return trimmed;
    }

    /**
     * 归一化表名用于大小写不敏感撞名比对与去重（剥离反引号与双引号并转为小写）
     *
     * @param tableName 原始表名
     * @return 归一化小写表名；为空时返回 {@code null}
     */
    public static String normalizeTableNameForCompare(String tableName) {
        if (!StringUtils.hasText(tableName)) {
            return null;
        }
        return tableName.replace("`", "")
                .replace("\"", "")
                .trim()
                .toLowerCase(Locale.ROOT);
    }

    /**
     * 合并基础迁移参数配置与覆写配置（非空覆写优先级高于基础配置，占位符 Map 按键累加覆写）
     *
     * @param base     基础配置（可为 null）
     * @param override 覆写配置（可为 null）
     * @return 合并后的独立 {@link AtengFlywayProperties.DataSourceMigrationProperties} 副本
     */
    public static AtengFlywayProperties.DataSourceMigrationProperties mergeMigrationConfig(
            AtengFlywayProperties.DataSourceMigrationProperties base,
            AtengFlywayProperties.DataSourceMigrationProperties override) {
        AtengFlywayProperties.DataSourceMigrationProperties merged =
                new AtengFlywayProperties.DataSourceMigrationProperties();
        if (base == null && override == null) {
            return merged;
        }
        List<String> locations = firstNonEmptyList(
                override != null ? override.getLocations() : null,
                base != null ? base.getLocations() : null);
        if (locations != null) {
            merged.setLocations(locations);
        }
        merged.setVendor(firstNonBlank(
                override != null ? override.getVendor() : null,
                base != null ? base.getVendor() : null));
        merged.setTable(firstNonBlank(
                override != null ? override.getTable() : null,
                base != null ? base.getTable() : null));
        merged.setSchemas(firstNonEmptyOrCopy(
                override != null ? override.getSchemas() : null,
                base != null ? base.getSchemas() : null));
        merged.setDefaultSchema(firstNonBlank(
                override != null ? override.getDefaultSchema() : null,
                base != null ? base.getDefaultSchema() : null));
        merged.setBaselineOnMigrate(firstNonNull(
                override != null ? override.getBaselineOnMigrate() : null,
                base != null ? base.getBaselineOnMigrate() : null));
        merged.setBaselineVersion(firstNonBlank(
                override != null ? override.getBaselineVersion() : null,
                base != null ? base.getBaselineVersion() : null));
        merged.setBaselineDescription(firstNonBlank(
                override != null ? override.getBaselineDescription() : null,
                base != null ? base.getBaselineDescription() : null));
        merged.setValidateOnMigrate(firstNonNull(
                override != null ? override.getValidateOnMigrate() : null,
                base != null ? base.getValidateOnMigrate() : null));
        merged.setOutOfOrder(firstNonNull(
                override != null ? override.getOutOfOrder() : null,
                base != null ? base.getOutOfOrder() : null));
        merged.setEncoding(firstNonNull(
                override != null ? override.getEncoding() : null,
                base != null ? base.getEncoding() : null));
        merged.setTarget(firstNonBlank(
                override != null ? override.getTarget() : null,
                base != null ? base.getTarget() : null));
        merged.setIgnoreMigrationPatterns(firstNonEmptyOrCopy(
                override != null ? override.getIgnoreMigrationPatterns() : null,
                base != null ? base.getIgnoreMigrationPatterns() : null));
        merged.setInstalledBy(firstNonBlank(
                override != null ? override.getInstalledBy() : null,
                base != null ? base.getInstalledBy() : null));
        merged.setExecuteInTransaction(firstNonNull(
                override != null ? override.getExecuteInTransaction() : null,
                base != null ? base.getExecuteInTransaction() : null));
        merged.setGroup(firstNonNull(
                override != null ? override.getGroup() : null,
                base != null ? base.getGroup() : null));
        merged.setMixed(firstNonNull(
                override != null ? override.getMixed() : null,
                base != null ? base.getMixed() : null));
        if (base != null && !CollectionUtils.isEmpty(base.getPlaceholders())) {
            merged.getPlaceholders().putAll(base.getPlaceholders());
        }
        if (override != null && !CollectionUtils.isEmpty(override.getPlaceholders())) {
            merged.getPlaceholders().putAll(override.getPlaceholders());
        }
        return merged;
    }

    private static String firstNonBlank(String primary, String fallback) {
        return StringUtils.hasText(primary) ? primary : fallback;
    }

    private static <T> T firstNonNull(T primary, T fallback) {
        return primary != null ? primary : fallback;
    }

    private static <T> List<T> firstNonEmptyList(List<T> primary, List<T> fallback) {
        if (!CollectionUtils.isEmpty(primary)) {
            return new ArrayList<>(primary);
        }
        if (!CollectionUtils.isEmpty(fallback)) {
            return new ArrayList<>(fallback);
        }
        return null;
    }

    private static <T> List<T> firstNonEmptyOrCopy(List<T> primary, List<T> fallback) {
        List<T> selected = firstNonEmptyList(primary, fallback);
        if (selected != null) {
            return selected;
        }
        return fallback != null ? new ArrayList<>(fallback) : null;
    }

    /**
     * 尝试解包标准 Spring/JDBC 代理数据源（不强依赖动态数据源类库）
     *
     * @param dataSource 原始数据源
     * @return 解包后的物理数据源
     */
    public static DataSource unwrapBasicProxy(DataSource dataSource) {
        DataSource current = dataSource;
        for (int depth = 0; depth < 8 && current != null; depth++) {
            if (current instanceof org.springframework.jdbc.datasource.DelegatingDataSource delegating) {
                DataSource target = delegating.getTargetDataSource();
                if (target != null && target != current) {
                    current = target;
                    continue;
                }
            }
            try {
                if (current.isWrapperFor(DataSource.class)) {
                    DataSource unwrapped = current.unwrap(DataSource.class);
                    if (unwrapped != null && unwrapped != current) {
                        current = unwrapped;
                        continue;
                    }
                }
            } catch (Exception ignored) {
                // 部分驱动或连接池（如 HikariDataSource）自身即最底层实体，跳过继续使用当前引用
            }
            break;
        }
        return current;
    }
}
