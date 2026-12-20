package io.github.atengk.boot.flyway.routing;

import io.github.atengk.boot.flyway.properties.AtengFlywayProperties;
import io.github.atengk.boot.flyway.spi.FlywayModuleRegistration;
import org.springframework.boot.autoconfigure.flyway.FlywayProperties;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Flyway 迁移历史记录表注册清单（纯元数据视图）
 * <p>
 * 仅依据 {@link FlywayProperties}、{@link AtengFlywayProperties} 与容器 {@link FlywayModuleRegistration} Bean
 * 汇总主库、静态业务库、租户库及可插拔模块的迁移历史表名集合，全程零 {@code DataSource}/{@code Flyway} 依赖，
 * 彻底杜绝与持久层初始化屏障或 MyBatis-Plus {@code TenantLineHandler} 之间的循环依赖。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-02
 */
public class FlywayHistoryTableRegistry {

    private static final String DEFAULT_HISTORY_TABLE = "flyway_schema_history";

    private final AtengFlywayProperties atengProperties;
    private final FlywayProperties flywayProperties;
    private final List<FlywayModuleRegistration> moduleRegistrations;

    /**
     * 构造纯元数据迁移历史表注册清单
     *
     * @param atengProperties     ateng-boot-flyway 配置属性
     * @param flywayProperties    Spring Boot 原生 Flyway 属性（可为 null）
     * @param moduleRegistrations 模块迁移注册 SPI 列表（可为 null）
     */
    public FlywayHistoryTableRegistry(AtengFlywayProperties atengProperties,
                                      FlywayProperties flywayProperties,
                                      List<FlywayModuleRegistration> moduleRegistrations) {
        this.atengProperties = Objects.requireNonNull(atengProperties, "atengProperties 不能为空");
        this.flywayProperties = flywayProperties;
        this.moduleRegistrations = moduleRegistrations != null ? List.copyOf(moduleRegistrations) : Collections.emptyList();
    }

    /**
     * 获取全部受管迁移历史表名集合（涵盖主库表、静态/租户表覆写及全部已注册模块历史表，包含已禁用或孤儿显式历史表）
     *
     * @return 去重后的不可变迁移历史表名集合（永不为 null）
     */
    public Set<String> getAllHistoryTables() {
        return collectHistoryTables(false);
    }

    /**
     * 获取当前已启用迁移目标的历史表名集合（仅涵盖当前启用状态的主库、静态/租户目标与已启用模块）
     *
     * @return 去重后的不可变已启用迁移历史表名集合（永不为 null）
     */
    public Set<String> getEnabledHistoryTables() {
        return collectHistoryTables(true);
    }

    private Set<String> collectHistoryTables(boolean enabledOnly) {
        Map<String, String> lowerToOriginal = new LinkedHashMap<>();

        String primaryKey = StringUtils.hasText(atengProperties.getPrimaryTargetKey())
                ? atengProperties.getPrimaryTargetKey().trim()
                : "default";
        AtengFlywayProperties.DataSourceMigrationProperties primaryOverride =
                !CollectionUtils.isEmpty(atengProperties.getDatasources())
                        ? atengProperties.getDatasources().get(primaryKey)
                        : null;
        boolean primaryEnabled = primaryOverride == null || primaryOverride.isEnabled();

        if (!enabledOnly || primaryEnabled) {
            String globalTable = (flywayProperties != null && StringUtils.hasText(flywayProperties.getTable()))
                    ? flywayProperties.getTable().trim()
                    : DEFAULT_HISTORY_TABLE;
            addTable(lowerToOriginal, globalTable);
        }

        if (!CollectionUtils.isEmpty(atengProperties.getDatasources())) {
            for (Map.Entry<String, AtengFlywayProperties.DataSourceMigrationProperties> entry
                    : atengProperties.getDatasources().entrySet()) {
                String dsKey = entry.getKey() != null ? entry.getKey().trim() : null;
                AtengFlywayProperties.DataSourceMigrationProperties cfg = entry.getValue();
                if (!StringUtils.hasText(dsKey) || cfg == null) {
                    continue;
                }
                if (enabledOnly && (!cfg.isEnabled() || TargetRoutingSupport.isExcludedOrSlave(dsKey, atengProperties))) {
                    continue;
                }
                if (StringUtils.hasText(cfg.getTable())) {
                    addTable(lowerToOriginal, cfg.getTable());
                }
            }
        }

        AtengFlywayProperties.TenantMigrationProperties tenantProps = atengProperties.getTenant();
        if (tenantProps != null && (!enabledOnly || tenantProps.isEnabled()) && StringUtils.hasText(tenantProps.getTable())) {
            addTable(lowerToOriginal, tenantProps.getTable());
        }

        List<ModuleTargetResolverSupport.ModuleDescriptor> descriptors =
                ModuleTargetResolverSupport.resolveModuleDescriptors(atengProperties, moduleRegistrations);
        for (ModuleTargetResolverSupport.ModuleDescriptor descriptor : descriptors) {
            if (enabledOnly && (descriptor.isOrphanSkipped() || !descriptor.isEnabled())) {
                continue;
            }
            if (StringUtils.hasText(descriptor.getTable())) {
                addTable(lowerToOriginal, descriptor.getTable());
            }
        }

        if (lowerToOriginal.isEmpty()) {
            return Collections.emptySet();
        }
        return Collections.unmodifiableSet(new LinkedHashSet<>(lowerToOriginal.values()));
    }

    private static void addTable(Map<String, String> lowerToOriginal, String rawTable) {
        String normalized = TargetRoutingSupport.normalizeTableNameForCompare(rawTable);
        if (normalized == null || normalized.isEmpty()) {
            return;
        }
        String display = rawTable.replace("`", "").replace("\"", "").trim();
        lowerToOriginal.putIfAbsent(normalized, display);
    }
}
