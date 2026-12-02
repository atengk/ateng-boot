package io.github.atengk.boot.flyway.routing;

import io.github.atengk.boot.flyway.config.FlywayConfigurationSupport;
import io.github.atengk.boot.flyway.enums.BatchExecutionPolicy;
import io.github.atengk.boot.flyway.enums.FlywayResultCode;
import io.github.atengk.boot.flyway.enums.MigrationTargetKind;
import io.github.atengk.boot.flyway.exception.FlywayException;
import io.github.atengk.boot.flyway.model.MigrationTarget;
import io.github.atengk.boot.flyway.properties.AtengFlywayProperties;
import io.github.atengk.boot.flyway.spi.FlywayModuleRegistration;
import lombok.Builder;
import lombok.Getter;
import org.flywaydb.core.api.callback.Callback;
import org.flywaydb.core.api.migration.JavaMigration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.flyway.FlywayConfigurationCustomizer;
import org.springframework.boot.autoconfigure.flyway.FlywayProperties;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import javax.sql.DataSource;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;

/**
 * 同库多可插拔模块迁移目标解析与防碰撞治理辅助器
 * <p>
 * 采用两阶段解耦设计：阶段 A（{@link #resolveModuleDescriptors}）仅依赖配置属性与 SPI 元数据
 * （零 {@link DataSource} 依赖，彻底规避启动顺序循环依赖），完成 SPI/YAML 合并、孤儿覆写保护与非空 Schema 基线填充；
 * 阶段 B（{@link #appendModuleTargets}）绑定宿主物理数据源并执行同库历史表撞名 Fail-Fast 防卫。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-02
 */
public final class ModuleTargetResolverSupport {

    private static final Logger log = LoggerFactory.getLogger(ModuleTargetResolverSupport.class);
    private static final String DEFAULT_HISTORY_TABLE = "flyway_schema_history";
    private static final String DEFAULT_MODULE_BASELINE_VERSION = "0";
    private static final String DEFAULT_MODULE_LOCATION_PREFIX = "classpath:db/migration/";

    private ModuleTargetResolverSupport() {
    }

    /**
     * 阶段 A（纯元数据）：合并容器 {@link FlywayModuleRegistration} SPI 与 YAML {@code ateng.boot.flyway.modules} 配置
     *
     * @param atengProperties ateng-boot-flyway 配置属性
     * @param registrations   容器内注册的模块 SPI 列表（可为 null）
     * @return 按 {@code order} 升序、同 {@code order} 按模块名字典序稳定排序后的描述符列表
     */
    public static List<ModuleDescriptor> resolveModuleDescriptors(
            AtengFlywayProperties atengProperties,
            List<FlywayModuleRegistration> registrations) {
        Map<String, FlywayModuleRegistration> spiByLowerName = new LinkedHashMap<>();
        Map<String, String> canonicalNames = new LinkedHashMap<>();

        if (!CollectionUtils.isEmpty(registrations)) {
            for (FlywayModuleRegistration reg : registrations) {
                if (reg == null) {
                    continue;
                }
                String canonicalName = TargetRoutingSupport.sanitizeModuleName(reg.getName());
                String lowerName = canonicalName.toLowerCase(Locale.ROOT);
                if (spiByLowerName.containsKey(lowerName)) {
                    throw new FlywayException(FlywayResultCode.CONFIG_INVALID,
                            "检测到重复注册的 FlywayModuleRegistration SPI Bean: [" + canonicalName + "]");
                }
                spiByLowerName.put(lowerName, reg);
                canonicalNames.put(lowerName, canonicalName);
            }
        }

        Map<String, AtengFlywayProperties.ModuleMigrationProperties> yamlByLowerName = new LinkedHashMap<>();
        if (atengProperties != null && !CollectionUtils.isEmpty(atengProperties.getModules())) {
            for (Map.Entry<String, AtengFlywayProperties.ModuleMigrationProperties> entry
                    : atengProperties.getModules().entrySet()) {
                String canonicalYamlName = TargetRoutingSupport.sanitizeModuleName(entry.getKey());
                String lowerName = canonicalYamlName.toLowerCase(Locale.ROOT);
                if (yamlByLowerName.containsKey(lowerName)) {
                    throw new FlywayException(FlywayResultCode.CONFIG_INVALID,
                            "检测到大小写冲突的 Flyway 模块配置 [ateng.boot.flyway.modules." + canonicalYamlName + "]");
                }
                AtengFlywayProperties.ModuleMigrationProperties cfg = entry.getValue() != null
                        ? entry.getValue()
                        : new AtengFlywayProperties.ModuleMigrationProperties();
                yamlByLowerName.put(lowerName, cfg);
                canonicalNames.putIfAbsent(lowerName, canonicalYamlName);
            }
        }

        if (canonicalNames.isEmpty()) {
            return Collections.emptyList();
        }

        List<ModuleDescriptor> descriptors = new java.util.ArrayList<>(canonicalNames.size());
        for (Map.Entry<String, String> nameEntry : canonicalNames.entrySet()) {
            String lowerName = nameEntry.getKey();
            String canonicalName = nameEntry.getValue();
            FlywayModuleRegistration spi = spiByLowerName.get(lowerName);
            AtengFlywayProperties.ModuleMigrationProperties yaml = yamlByLowerName.get(lowerName);
            descriptors.add(mergeSingleModuleDescriptor(canonicalName, spi, yaml));
        }

        descriptors.sort(Comparator.comparingInt(ModuleDescriptor::getOrder)
                .thenComparing(ModuleDescriptor::getName, String.CASE_INSENSITIVE_ORDER));
        return Collections.unmodifiableList(descriptors);
    }

    /**
     * 阶段 B（宿主绑定与同库防撞）：将已启用模块解析为 {@link MigrationTarget} 并追加至目标列表
     *
     * @param targets 当前目标列表（已包含主库与静态业务库）
     * @param context 宿主绑定与路由上下文参数载体
     */
    public static void appendModuleTargets(List<MigrationTarget> targets, ModuleBindingContext context) {
        Objects.requireNonNull(targets, "targets 不能为空");
        Objects.requireNonNull(context, "context 不能为空");
        AtengFlywayProperties atengProperties = context.getAtengProperties();
        FlywayProperties flywayProperties = context.getFlywayProperties();
        List<FlywayModuleRegistration> moduleRegistrations = context.getModuleRegistrations();
        String primaryKey = context.getPrimaryKey();
        DataSource primaryPhysical = context.getPrimaryPhysical();
        AtengFlywayProperties.CredentialProperties primaryCredential = context.getPrimaryCredential();
        Map<String, DataSource> physicalMap = context.getPhysicalMap();
        Set<String> readOnlyGroupMembers = context.getReadOnlyGroupMembers();
        UnaryOperator<DataSource> dataSourceUnwrapper = context.getDataSourceUnwrapper();
        BatchExecutionPolicy staticPolicy = context.getStaticPolicy();

        List<ModuleDescriptor> descriptors = resolveModuleDescriptors(atengProperties, moduleRegistrations);
        if (descriptors.isEmpty()) {
            return;
        }

        Map<String, MigrationTarget> existingByKey = new LinkedHashMap<>();
        Map<String, Map<String, String>> usedTablesByBucket = new LinkedHashMap<>();
        String fallbackSpringUrl = flywayProperties != null && StringUtils.hasText(flywayProperties.getUrl())
                ? flywayProperties.getUrl().trim()
                : null;

        for (MigrationTarget existing : targets) {
            if (existing == null || !StringUtils.hasText(existing.getTargetKey())) {
                continue;
            }
            existingByKey.put(existing.getTargetKey(), existing);
            String springUrlForTarget = existing.getKind() == MigrationTargetKind.PRIMARY ? fallbackSpringUrl : null;
            String bucketKey = resolveBucketKey(existing.getTargetKey(), existing.getDataSource(),
                    existing.getCredential(), springUrlForTarget);
            String historyTable = resolveExistingTargetHistoryTable(existing, flywayProperties);
            String normalizedTable = TargetRoutingSupport.normalizeTableNameForCompare(historyTable);
            if (normalizedTable != null) {
                usedTablesByBucket.computeIfAbsent(bucketKey, k -> new LinkedHashMap<>())
                        .putIfAbsent(normalizedTable, existing.getTargetKey());
            }
        }

        // 若主库因显式配置 enabled=false 未加入 targets，仍将主库默认历史表占位预置到主库桶中以防同库模块撞表
        if (!existingByKey.containsKey(primaryKey)
                && (primaryPhysical != null || primaryCredential != null || StringUtils.hasText(fallbackSpringUrl))) {
            AtengFlywayProperties.DataSourceMigrationProperties primaryCfg = atengProperties != null
                    && atengProperties.getDatasources() != null
                    ? atengProperties.getDatasources().get(primaryKey)
                    : null;
            String primaryTable = (primaryCfg != null && StringUtils.hasText(primaryCfg.getTable()))
                    ? primaryCfg.getTable().trim()
                    : (flywayProperties != null && StringUtils.hasText(flywayProperties.getTable())
                    ? flywayProperties.getTable().trim()
                    : DEFAULT_HISTORY_TABLE);
            String primaryBucket = resolveBucketKey(primaryKey, primaryPhysical, primaryCredential, fallbackSpringUrl);
            String normalizedPrimaryTable = TargetRoutingSupport.normalizeTableNameForCompare(primaryTable);
            if (normalizedPrimaryTable != null) {
                usedTablesByBucket.computeIfAbsent(primaryBucket, k -> new LinkedHashMap<>())
                        .putIfAbsent(normalizedPrimaryTable, primaryKey);
            }
        }

        Set<String> roMembers = readOnlyGroupMembers != null ? readOnlyGroupMembers : Collections.emptySet();
        Map<String, DataSource> safePhysicalMap = physicalMap != null ? physicalMap : Collections.emptyMap();
        UnaryOperator<DataSource> unwrapper = dataSourceUnwrapper != null
                ? dataSourceUnwrapper
                : TargetRoutingSupport::unwrapBasicProxy;
        BatchExecutionPolicy effectivePolicy = staticPolicy != null ? staticPolicy : BatchExecutionPolicy.FAIL_FAST;

        for (ModuleDescriptor descriptor : descriptors) {
            if (descriptor.isOrphanSkipped() || !descriptor.isEnabled()) {
                continue;
            }
            String moduleName = descriptor.getName();
            String moduleTargetKey = MigrationTarget.moduleTargetKey(moduleName);
            String hostDsKey = StringUtils.hasText(descriptor.getDataSourceKey())
                    ? descriptor.getDataSourceKey().trim()
                    : primaryKey;

            if (TargetRoutingSupport.isExcludedOrSlave(hostDsKey, atengProperties)
                    || roMembers.contains(hostDsKey.toLowerCase(Locale.ROOT))) {
                throw new FlywayException(FlywayResultCode.CONFIG_INVALID,
                        "Flyway 模块 [" + moduleName + "] 禁止绑定只读从库或已排除数据源 [" + hostDsKey + "]");
            }

            DataSource hostDataSource = null;
            AtengFlywayProperties.CredentialProperties hostCredential = null;
            if (Objects.equals(hostDsKey, primaryKey)) {
                hostDataSource = primaryPhysical;
                hostCredential = primaryCredential;
            } else {
                MigrationTarget hostTarget = existingByKey.get(hostDsKey);
                if (hostTarget != null) {
                    hostDataSource = hostTarget.getDataSource();
                    hostCredential = hostTarget.getCredential();
                } else {
                    DataSource rawHostDs = safePhysicalMap.get(hostDsKey);
                    if (rawHostDs != null) {
                        hostDataSource = unwrapper.apply(rawHostDs);
                    }
                    AtengFlywayProperties.DataSourceMigrationProperties dsCfg = atengProperties != null
                            && atengProperties.getDatasources() != null
                            ? atengProperties.getDatasources().get(hostDsKey)
                            : null;
                    if (dsCfg != null && dsCfg.getCredential() != null && dsCfg.getCredential().isConfigured()) {
                        hostCredential = dsCfg.getCredential();
                    }
                }
            }

            AtengFlywayProperties.CredentialProperties effectiveCred =
                    resolveEffectiveCredential(descriptor.getCredential(), hostCredential);
            boolean hasEffectiveCredUrl = effectiveCred != null && StringUtils.hasText(effectiveCred.getUrl());
            boolean hasPrimaryUrl = Objects.equals(hostDsKey, primaryKey) && StringUtils.hasText(fallbackSpringUrl);

            if (hostDataSource == null && !hasEffectiveCredUrl && !hasPrimaryUrl) {
                throw new FlywayException(FlywayResultCode.TARGET_NOT_FOUND,
                        "Flyway 模块 [" + moduleName + "] 绑定的目标数据源 [" + hostDsKey
                                + "] 不存在且未配置独立 DDL 连接 URL");
            }

            String bucketUrlFallback = Objects.equals(hostDsKey, primaryKey) ? fallbackSpringUrl : null;
            String bucketKey = resolveBucketKey(hostDsKey, hostDataSource, effectiveCred, bucketUrlFallback);
            String normalizedTable = TargetRoutingSupport.normalizeTableNameForCompare(descriptor.getTable());
            Map<String, String> bucketTables = usedTablesByBucket.computeIfAbsent(bucketKey, k -> new LinkedHashMap<>());
            String conflictingOwner = bucketTables.get(normalizedTable);
            if (conflictingOwner != null) {
                throw new FlywayException(FlywayResultCode.CONFIG_INVALID,
                        "同库迁移历史表名冲突：模块 [" + moduleTargetKey + "] 与 [" + conflictingOwner
                                + "] 解析出相同的历史表 [" + descriptor.getTable() + "]");
            }
            bucketTables.put(normalizedTable, moduleTargetKey);

            targets.add(MigrationTarget.builder()
                    .targetKey(moduleTargetKey)
                    .kind(MigrationTargetKind.MODULE)
                    .moduleName(moduleName)
                    .hostDataSourceKey(hostDsKey)
                    .isolateGlobalExtensions(true)
                    .moduleJavaMigrations(descriptor.getJavaMigrations())
                    .moduleCallbacks(descriptor.getCallbacks())
                    .moduleCustomizers(descriptor.getCustomizers())
                    .dataSource(hostDataSource)
                    .credential(effectiveCred)
                    .migrationConfig(descriptor.getMergedConfig())
                    .failurePolicy(effectivePolicy)
                    .build());
        }
    }

    private static ModuleDescriptor mergeSingleModuleDescriptor(
            String canonicalName,
            FlywayModuleRegistration spi,
            AtengFlywayProperties.ModuleMigrationProperties yaml) {
        boolean hasSpi = spi != null;
        boolean yamlHasLocations = yaml != null
                && !CollectionUtils.isEmpty(yaml.getLocations())
                && yaml.getLocations().stream().anyMatch(StringUtils::hasText);

        // 孤儿 YAML 防卫：裁剪移除插件 JAR 后若仍保留 order/enabled/table 等局部覆写（无 locations），安全跳过以免误迁移崩溃
        if (!hasSpi && !yamlHasLocations) {
            String explicitTable = null;
            if (yaml != null && StringUtils.hasText(yaml.getTable())) {
                explicitTable = TargetRoutingSupport.validateHistoryTableName(
                        yaml.getTable().trim(), MigrationTarget.moduleTargetKey(canonicalName));
            }
            int yamlOrder = yaml != null && yaml.getOrder() != null ? yaml.getOrder() : 0;
            log.warn("检测到未注册 FlywayModuleRegistration SPI Bean 且未显式配置 locations 的模块配置 [module={}]，判定为已裁剪模块的残留覆写并跳过迁移",
                    canonicalName);
            return ModuleDescriptor.builder()
                    .name(canonicalName)
                    .enabled(false)
                    .orphanSkipped(true)
                    .order(yamlOrder)
                    .table(explicitTable)
                    .build();
        }

        AtengFlywayProperties.DataSourceMigrationProperties spiEffective = null;
        if (hasSpi) {
            spiEffective = TargetRoutingSupport.mergeMigrationConfig(null, spi.getMigrationConfig());
            if (!CollectionUtils.isEmpty(spi.getLocations())) {
                List<String> cleanedSpiLocations = spi.getLocations().stream()
                        .filter(StringUtils::hasText)
                        .map(String::trim)
                        .toList();
                if (!cleanedSpiLocations.isEmpty()) {
                    spiEffective.setLocations(cleanedSpiLocations);
                }
            }
            if (StringUtils.hasText(spi.getTable())) {
                spiEffective.setTable(spi.getTable().trim());
            }
        }

        AtengFlywayProperties.DataSourceMigrationProperties mergedConfig =
                TargetRoutingSupport.mergeMigrationConfig(spiEffective, yaml);

        List<String> resolvedLocations = CollectionUtils.isEmpty(mergedConfig.getLocations())
                ? Collections.emptyList()
                : mergedConfig.getLocations().stream()
                .filter(StringUtils::hasText)
                .map(String::trim)
                .toList();
        if (resolvedLocations.isEmpty() && hasSpi) {
            resolvedLocations = List.of(DEFAULT_MODULE_LOCATION_PREFIX + canonicalName);
        }
        mergedConfig.setLocations(resolvedLocations);

        String effectiveTable = StringUtils.hasText(mergedConfig.getTable())
                ? TargetRoutingSupport.validateHistoryTableName(
                mergedConfig.getTable().trim(), MigrationTarget.moduleTargetKey(canonicalName))
                : TargetRoutingSupport.deriveDefaultModuleTable(canonicalName);
        mergedConfig.setTable(effectiveTable);

        // 同库共享非空 Schema 默认基线安全策略：未显式覆写时自动启用 baselineOnMigrate=true 且 baselineVersion="0"
        if (mergedConfig.getBaselineOnMigrate() == null) {
            mergedConfig.setBaselineOnMigrate(Boolean.TRUE);
        }
        if (!StringUtils.hasText(mergedConfig.getBaselineVersion())) {
            mergedConfig.setBaselineVersion(DEFAULT_MODULE_BASELINE_VERSION);
        }

        Boolean yamlExplicitEnabled = yaml != null ? yaml.resolveExplicitEnabled() : null;
        boolean effectiveEnabled = yamlExplicitEnabled != null
                ? yamlExplicitEnabled
                : (!hasSpi || spi.isEnabled());
        int effectiveOrder = yaml != null && yaml.getOrder() != null
                ? yaml.getOrder()
                : (hasSpi ? spi.getOrder() : 0);
        String effectiveDataSourceKey = yaml != null && StringUtils.hasText(yaml.getDataSourceKey())
                ? yaml.getDataSourceKey().trim()
                : (hasSpi && StringUtils.hasText(spi.getDataSourceKey()) ? spi.getDataSourceKey().trim() : null);

        AtengFlywayProperties.CredentialProperties effectiveCredential = resolveDescriptorCredential(spi, yaml);

        return ModuleDescriptor.builder()
                .name(canonicalName)
                .enabled(effectiveEnabled)
                .orphanSkipped(false)
                .order(effectiveOrder)
                .dataSourceKey(effectiveDataSourceKey)
                .table(effectiveTable)
                .credential(effectiveCredential)
                .mergedConfig(mergedConfig)
                .javaMigrations(hasSpi && spi.getJavaMigrations() != null
                        ? spi.getJavaMigrations().stream().filter(Objects::nonNull).toList()
                        : Collections.emptyList())
                .callbacks(hasSpi && spi.getCallbacks() != null
                        ? spi.getCallbacks().stream().filter(Objects::nonNull).toList()
                        : Collections.emptyList())
                .customizers(hasSpi && spi.getCustomizers() != null
                        ? spi.getCustomizers().stream().filter(Objects::nonNull).toList()
                        : Collections.emptyList())
                .build();
    }

    private static AtengFlywayProperties.CredentialProperties resolveDescriptorCredential(
            FlywayModuleRegistration spi,
            AtengFlywayProperties.ModuleMigrationProperties yaml) {
        if (yaml != null && yaml.getCredential() != null && yaml.getCredential().isConfigured()) {
            return yaml.getCredential();
        }
        if (spi != null) {
            if (spi.getCredential() != null && spi.getCredential().isConfigured()) {
                return spi.getCredential();
            }
            if (spi.getMigrationConfig() != null
                    && spi.getMigrationConfig().getCredential() != null
                    && spi.getMigrationConfig().getCredential().isConfigured()) {
                return spi.getMigrationConfig().getCredential();
            }
        }
        return null;
    }

    private static AtengFlywayProperties.CredentialProperties resolveEffectiveCredential(
            AtengFlywayProperties.CredentialProperties moduleCred,
            AtengFlywayProperties.CredentialProperties hostCred) {
        if (moduleCred != null && moduleCred.isConfigured()) {
            if (StringUtils.hasText(moduleCred.getUrl())
                    || hostCred == null
                    || !StringUtils.hasText(hostCred.getUrl())) {
                return moduleCred;
            }
            AtengFlywayProperties.CredentialProperties inherited = new AtengFlywayProperties.CredentialProperties();
            inherited.setEnabled(moduleCred.isEnabled());
            inherited.setUrl(hostCred.getUrl());
            inherited.setDriverClassName(StringUtils.hasText(moduleCred.getDriverClassName())
                    ? moduleCred.getDriverClassName()
                    : hostCred.getDriverClassName());
            inherited.setUsername(moduleCred.getUsername());
            inherited.setPassword(moduleCred.getPassword());
            inherited.setSecretKey(StringUtils.hasText(moduleCred.getSecretKey())
                    ? moduleCred.getSecretKey()
                    : hostCred.getSecretKey());
            inherited.setIv(StringUtils.hasText(moduleCred.getIv())
                    ? moduleCred.getIv()
                    : hostCred.getIv());
            inherited.setConnectTimeout(moduleCred.getConnectTimeout());
            return inherited;
        }
        return (hostCred != null && hostCred.isConfigured()) ? hostCred : null;
    }

    private static String resolveExistingTargetHistoryTable(
            MigrationTarget target,
            FlywayProperties flywayProperties) {
        if (target.getMigrationConfig() != null && StringUtils.hasText(target.getMigrationConfig().getTable())) {
            return target.getMigrationConfig().getTable().trim();
        }
        if (flywayProperties != null && StringUtils.hasText(flywayProperties.getTable())) {
            return flywayProperties.getTable().trim();
        }
        return DEFAULT_HISTORY_TABLE;
    }

    private static String resolveBucketKey(String dsKey,
                                           DataSource dataSource,
                                           AtengFlywayProperties.CredentialProperties cred,
                                           String fallbackUrl) {
        if (cred != null && StringUtils.hasText(cred.getUrl())) {
            return "url:" + normalizeJdbcUrlForBucket(cred.getUrl());
        }
        if (dataSource != null) {
            String configuredUrl = FlywayConfigurationSupport.extractConfiguredJdbcUrl(dataSource);
            if (StringUtils.hasText(configuredUrl)) {
                return "url:" + normalizeJdbcUrlForBucket(configuredUrl);
            }
        }
        if (StringUtils.hasText(fallbackUrl)) {
            return "url:" + normalizeJdbcUrlForBucket(fallbackUrl);
        }
        if (dataSource != null) {
            DataSource unwrapped = TargetRoutingSupport.unwrapBasicProxy(dataSource);
            return "dsObj:" + System.identityHashCode(unwrapped);
        }
        return "ds:" + (StringUtils.hasText(dsKey) ? dsKey.trim().toLowerCase(Locale.ROOT) : "default");
    }

    private static String normalizeJdbcUrlForBucket(String rawUrl) {
        String trimmed = rawUrl.trim();
        int queryIdx = trimmed.indexOf('?');
        return (queryIdx > 0 ? trimmed.substring(0, queryIdx) : trimmed).toLowerCase(Locale.ROOT);
    }

    /**
     * 同库可插拔模块宿主绑定与路由上下文参数载体
     */
    @Getter
    @Builder
    public static final class ModuleBindingContext {

        /**
         * ateng-boot-flyway 增强配置属性
         */
        private final AtengFlywayProperties atengProperties;

        /**
         * Spring Boot 原生 Flyway 配置属性（可为 null）
         */
        private final FlywayProperties flywayProperties;

        /**
         * 容器注册的同库模块 SPI 描述符列表（可为 null）
         */
        private final List<FlywayModuleRegistration> moduleRegistrations;

        /**
         * 宿主主库目标标识
         */
        private final String primaryKey;

        /**
         * 宿主主库解包后的物理直连数据源（可为 null）
         */
        private final DataSource primaryPhysical;

        /**
         * 宿主主库生效的隔离式高权限 DDL 凭据（可为 null）
         */
        private final AtengFlywayProperties.CredentialProperties primaryCredential;

        /**
         * 动态多数据源物理池映射（单库模式下可为空）
         */
        private final Map<String, DataSource> physicalMap;

        /**
         * 只读从库分组成员小写标识集合（可为空）
         */
        private final Set<String> readOnlyGroupMembers;

        /**
         * 物理数据源解包函数（避免静态耦合动态多数据源可选依赖）
         */
        private final UnaryOperator<DataSource> dataSourceUnwrapper;

        /**
         * 静态目标与模块共享的失败容错策略
         */
        private final BatchExecutionPolicy staticPolicy;
    }

    /**
     * 合并后的模块迁移纯元数据描述符
     */
    @Getter
    @Builder
    public static final class ModuleDescriptor {

        /**
         * 规范化后的模块逻辑名称
         */
        private final String name;

        /**
         * 模块是否启用迁移与活跃状态统计
         */
        private final boolean enabled;

        /**
         * 是否因无 SPI 且无显式 locations 被判定为孤儿 YAML 覆写而跳过
         */
        private final boolean orphanSkipped;

        /**
         * 模块启动迁移顺序权重（数值越小越先执行）
         */
        private final int order;

        /**
         * 绑定的宿主物理数据源标识（为空时默认绑定主库）
         */
        private final String dataSourceKey;

        /**
         * 解析并校验后的模块独立迁移历史记录表名
         */
        private final String table;

        /**
         * 合并后的模块独立高权限 DDL 凭据配置
         */
        private final AtengFlywayProperties.CredentialProperties credential;

        /**
         * 合并后的模块高阶 Flyway 运行参数配置
         */
        private final AtengFlywayProperties.DataSourceMigrationProperties mergedConfig;

        /**
         * 模块局部专属 {@link JavaMigration} 扩展列表
         */
        @Builder.Default
        private final List<JavaMigration> javaMigrations = Collections.emptyList();

        /**
         * 模块局部专属 {@link Callback} 回调列表
         */
        @Builder.Default
        private final List<Callback> callbacks = Collections.emptyList();

        /**
         * 模块局部专属 {@link FlywayConfigurationCustomizer} 定制器列表
         */
        @Builder.Default
        private final List<FlywayConfigurationCustomizer> customizers = Collections.emptyList();
    }
}
