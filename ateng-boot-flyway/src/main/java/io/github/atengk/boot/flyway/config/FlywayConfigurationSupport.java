package io.github.atengk.boot.flyway.config;

import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.util.DesensitizeUtil;
import io.github.atengk.boot.flyway.enums.MigrationTargetKind;
import io.github.atengk.boot.flyway.guard.ProductionSafetyGuard;
import io.github.atengk.boot.flyway.model.MigrationTarget;
import io.github.atengk.boot.flyway.properties.AtengFlywayProperties;
import io.github.atengk.boot.flyway.routing.TargetRoutingSupport;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.callback.Callback;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.flywaydb.core.api.migration.JavaMigration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.flyway.FlywayConfigurationCustomizer;
import org.springframework.boot.autoconfigure.flyway.FlywayProperties;
import org.springframework.boot.jdbc.DatabaseDriver;
import org.springframework.core.io.ResourceLoader;
import org.springframework.jdbc.datasource.AbstractDriverBasedDataSource;
import org.springframework.jdbc.support.JdbcUtils;
import org.springframework.util.CollectionUtils;
import org.springframework.util.ReflectionUtils;
import org.springframework.util.StringUtils;

import javax.sql.DataSource;
import java.lang.reflect.Method;
import java.nio.charset.Charset;
import java.sql.DatabaseMetaData;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Flyway 实例配置构建与原生参数映射辅助器
 * <p>
 * 负责将 Spring Boot {@link FlywayProperties}、{@code {vendor}} 方言路径占位符、
 * 容器中注册的 {@link JavaMigration} / {@link Callback} / {@link FlywayConfigurationCustomizer}
 * 与 {@link ProductionSafetyGuard} 安全守卫统合装配为可执行 {@link Flyway} 实例。
 * </p>
 *
 * @author Ateng
 * @since 2026-11-17
 */
public final class FlywayConfigurationSupport {

    private static final Logger log = LoggerFactory.getLogger(FlywayConfigurationSupport.class);
    private static final String VENDOR_PLACEHOLDER = "{vendor}";
    private static final Pattern H2_MODE_PATTERN = Pattern.compile("(?i)(?:^|[;&?])MODE=([a-zA-Z0-9_-]+)");
    private static final Pattern URI_USER_INFO_PATTERN = Pattern.compile("(://[^:/@\\s]*:)([^@/\\s]+)(@)");
    private static final Pattern KEY_VALUE_SECRET_PATTERN = Pattern.compile("(?i)\\b(password|pwd|secret|token|accessKey|secretKey)\\s*=\\s*([^;&\\s,)']+)");
    private static final Pattern JDBC_QUERY_USER_PATTERN = Pattern.compile("(?i)([?&;]\\s*(?:user|username)\\s*=\\s*)([^;&\\s,)']+)");

    private FlywayConfigurationSupport() {
    }

    /**
     * 基于 Spring Boot 原生属性与扩展 Bean 构建受管 {@link Flyway} 实例
     *
     * @param targetKey         目标数据源标识
     * @param dataSource        目标数据源
     * @param flywayProperties  Spring Boot 原生 Flyway 配置属性
     * @param resourceLoader    资源加载器
     * @param customizers       配置定制器列表
     * @param javaMigrations    Java 迁移脚本 Bean 列表
     * @param callbacks         Flyway 生命周期回调 Bean 列表
     * @param safetyGuard       生产安全守卫
     * @return 构建完成的 Flyway 实例
     */
    public static Flyway buildFlyway(String targetKey,
                                     DataSource dataSource,
                                     FlywayProperties flywayProperties,
                                     ResourceLoader resourceLoader,
                                     List<FlywayConfigurationCustomizer> customizers,
                                     List<JavaMigration> javaMigrations,
                                     List<Callback> callbacks,
                                     ProductionSafetyGuard safetyGuard) {
        return buildFlyway(
                MigrationTarget.builder().targetKey(targetKey).dataSource(dataSource).build(),
                dataSource,
                flywayProperties,
                null,
                resourceLoader,
                customizers,
                javaMigrations,
                callbacks,
                safetyGuard
        );
    }

    /**
     * 基于迁移目标描述符、全局参数与目标级覆写及上下文占位符注入构建受管 {@link Flyway} 实例
     *
     * @param target           迁移目标描述符
     * @param effectiveDataSource 实际绑定的物理或瞬态数据源
     * @param flywayProperties Spring Boot 原生 Flyway 全局配置
     * @param atengProperties  ateng-boot-flyway 治理配置（含占位符开关）
     * @param resourceLoader   资源加载器
     * @param customizers      配置定制器列表
     * @param javaMigrations   Java 迁移脚本 Bean 列表
     * @param callbacks        Flyway 生命周期回调 Bean 列表
     * @param safetyGuard      生产安全守卫
     * @return 构建完成的 Flyway 实例
     */
    public static Flyway buildFlyway(MigrationTarget target,
                                     DataSource effectiveDataSource,
                                     FlywayProperties flywayProperties,
                                     AtengFlywayProperties atengProperties,
                                     ResourceLoader resourceLoader,
                                     List<FlywayConfigurationCustomizer> customizers,
                                     List<JavaMigration> javaMigrations,
                                     List<Callback> callbacks,
                                     ProductionSafetyGuard safetyGuard) {
        Objects.requireNonNull(target, "target 不能为空");
        String targetKey = target.getTargetKey();
        if (safetyGuard != null) {
            safetyGuard.validateConfiguration(targetKey, flywayProperties);
        }

        ClassLoader classLoader = resourceLoader != null
                ? resourceLoader.getClassLoader()
                : Thread.currentThread().getContextClassLoader();
        FluentConfiguration configuration = Flyway.configure(classLoader);

        DataSource dsToUse = effectiveDataSource != null ? effectiveDataSource : target.getDataSource();
        if (dsToUse != null) {
            configuration.dataSource(dsToUse);
        } else if (flywayProperties != null && StringUtils.hasText(flywayProperties.getUrl())) {
            configuration.dataSource(
                    flywayProperties.getUrl(),
                    flywayProperties.getUser(),
                    flywayProperties.getPassword()
            );
        }

        applyProperties(configuration, target, flywayProperties, atengProperties, dsToUse, safetyGuard);
        applyTargetOverridesAndPlaceholders(configuration, target, dsToUse, flywayProperties, atengProperties);

        boolean isolateGlobal = target.isIsolateGlobalExtensions();
        List<JavaMigration> effectiveJavaMigrations = isolateGlobal ? target.getModuleJavaMigrations() : javaMigrations;
        List<Callback> effectiveCallbacks = isolateGlobal ? target.getModuleCallbacks() : callbacks;
        List<FlywayConfigurationCustomizer> effectiveCustomizers = isolateGlobal ? target.getModuleCustomizers() : customizers;

        if (!CollectionUtils.isEmpty(effectiveJavaMigrations)) {
            configuration.javaMigrations(effectiveJavaMigrations.toArray(new JavaMigration[0]));
        }
        if (!CollectionUtils.isEmpty(effectiveCallbacks)) {
            configuration.callbacks(effectiveCallbacks.toArray(new Callback[0]));
        }
        if (!CollectionUtils.isEmpty(effectiveCustomizers)) {
            for (FlywayConfigurationCustomizer customizer : effectiveCustomizers) {
                if (customizer != null) {
                    customizer.customize(configuration);
                }
            }
        }

        // 在定制器执行之后再次强制锁死生产环境守卫与共享库模块禁 clean 不变量，并对违规开启 cleanOnValidationError 执行 Fail-Fast 阻断
        if (safetyGuard != null) {
            boolean effectiveCleanDisabled = safetyGuard.resolveEffectiveCleanDisabled(configuration.isCleanDisabled());
            if (target.getKind() == MigrationTargetKind.MODULE) {
                effectiveCleanDisabled = true;
            }
            configuration.cleanDisabled(effectiveCleanDisabled);
            safetyGuard.validateConfiguration(targetKey, configuration.isCleanOnValidationError());
        } else if (target.getKind() == MigrationTargetKind.MODULE) {
            configuration.cleanDisabled(true);
        }

        return configuration.load();
    }

    private static void applyTargetOverridesAndPlaceholders(FluentConfiguration configuration,
                                                            MigrationTarget target,
                                                            DataSource dataSource,
                                                            FlywayProperties globalProps,
                                                            AtengFlywayProperties atengProps) {
        AtengFlywayProperties.DataSourceMigrationProperties override = target.getMigrationConfig();
        String fallbackUrl = resolveFallbackUrl(target, globalProps);
        AtengFlywayProperties.VendorProperties vendorProperties = atengProps != null ? atengProps.getVendor() : null;
        String targetVendor = override != null ? override.getVendor() : null;

        List<String> targetLocations = resolveTargetSpecificLocations(target, override, atengProps);
        if (!CollectionUtils.isEmpty(targetLocations)) {
            List<String> resolved = resolveLocations(targetLocations, dataSource, fallbackUrl, vendorProperties, targetVendor);
            if (!CollectionUtils.isEmpty(resolved)) {
                configuration.locations(resolved.toArray(new String[0]));
            }
        }

        if (override != null) {
            if (StringUtils.hasText(override.getTable())) {
                configuration.table(override.getTable().trim());
            }
            if (!CollectionUtils.isEmpty(override.getSchemas())) {
                configuration.schemas(override.getSchemas().toArray(new String[0]));
            }
            if (StringUtils.hasText(override.getDefaultSchema())) {
                configuration.defaultSchema(override.getDefaultSchema().trim());
            }
            if (override.getBaselineOnMigrate() != null) {
                configuration.baselineOnMigrate(override.getBaselineOnMigrate());
            }
            if (StringUtils.hasText(override.getBaselineVersion())) {
                configuration.baselineVersion(override.getBaselineVersion().trim());
            }
            if (StringUtils.hasText(override.getBaselineDescription())) {
                configuration.baselineDescription(override.getBaselineDescription().trim());
            }
            if (override.getValidateOnMigrate() != null) {
                configuration.validateOnMigrate(override.getValidateOnMigrate());
            }
            if (override.getOutOfOrder() != null) {
                configuration.outOfOrder(override.getOutOfOrder());
            }
            Charset encoding = override.getEncoding();
            if (encoding != null) {
                configuration.encoding(encoding);
            }
            if (StringUtils.hasText(override.getTarget())) {
                configuration.target(override.getTarget().trim());
            }
            if (!CollectionUtils.isEmpty(override.getIgnoreMigrationPatterns())) {
                configuration.ignoreMigrationPatterns(override.getIgnoreMigrationPatterns().toArray(new String[0]));
            }
            if (StringUtils.hasText(override.getInstalledBy())) {
                configuration.installedBy(override.getInstalledBy().trim());
            }
            if (override.getExecuteInTransaction() != null) {
                configuration.executeInTransaction(override.getExecuteInTransaction());
            }
            if (override.getGroup() != null) {
                configuration.group(override.getGroup());
            }
            if (override.getMixed() != null) {
                configuration.mixed(override.getMixed());
            }
        }

        Map<String, String> mergedPlaceholders = buildMergedPlaceholders(target, globalProps, atengProps, override);
        if (!mergedPlaceholders.isEmpty()) {
            configuration.placeholders(mergedPlaceholders);
        }
    }

    private static List<String> resolveTargetSpecificLocations(MigrationTarget target,
                                                             AtengFlywayProperties.DataSourceMigrationProperties override,
                                                             AtengFlywayProperties atengProps) {
        if (override != null && !CollectionUtils.isEmpty(override.getLocations())) {
            return override.getLocations();
        }
        if (target.getKind() == MigrationTargetKind.TENANT) {
            return (atengProps != null && atengProps.getTenant() != null
                    && !CollectionUtils.isEmpty(atengProps.getTenant().getLocations()))
                    ? atengProps.getTenant().getLocations()
                    : List.of("classpath:db/migration/tenant");
        }
        if (target.getKind() == MigrationTargetKind.MODULE) {
            String rawName = StringUtils.hasText(target.getModuleName())
                    ? target.getModuleName()
                    : target.getTargetKey();
            if (!StringUtils.hasText(target.getModuleName())
                    && rawName != null
                    && rawName.startsWith(MigrationTarget.MODULE_TARGET_KEY_PREFIX)) {
                rawName = rawName.substring(MigrationTarget.MODULE_TARGET_KEY_PREFIX.length());
            }
            return List.of("classpath:db/migration/" + TargetRoutingSupport.sanitizeModuleName(rawName));
        }
        if (target.getKind() != MigrationTargetKind.PRIMARY) {
            return List.of("classpath:db/migration/" + TargetRoutingSupport.sanitizePathSegment(target.getTargetKey()));
        }
        return null;
    }

    private static String resolveFallbackUrl(MigrationTarget target, FlywayProperties globalProps) {
        if (target.getCredential() != null && StringUtils.hasText(target.getCredential().getUrl())) {
            return target.getCredential().getUrl().trim();
        }
        return globalProps != null ? globalProps.getUrl() : null;
    }

    private static Map<String, String> buildMergedPlaceholders(MigrationTarget target,
                                                             FlywayProperties globalProps,
                                                             AtengFlywayProperties atengProps,
                                                             AtengFlywayProperties.DataSourceMigrationProperties override) {
        Map<String, String> merged = new LinkedHashMap<>();
        boolean injectContext = atengProps == null
                || atengProps.getPlaceholder() == null
                || atengProps.getPlaceholder().isEnabled();
        if (injectContext) {
            String dsKeyVar = atengProps != null && atengProps.getPlaceholder() != null
                    && StringUtils.hasText(atengProps.getPlaceholder().getDsKeyName())
                    ? atengProps.getPlaceholder().getDsKeyName().trim()
                    : "ateng_ds_key";
            String tenantIdVar = atengProps != null && atengProps.getPlaceholder() != null
                    && StringUtils.hasText(atengProps.getPlaceholder().getTenantIdName())
                    ? atengProps.getPlaceholder().getTenantIdName().trim()
                    : "ateng_tenant_id";
            String moduleNameVar = atengProps != null && atengProps.getPlaceholder() != null
                    && StringUtils.hasText(atengProps.getPlaceholder().getModuleName())
                    ? atengProps.getPlaceholder().getModuleName().trim()
                    : "ateng_module_name";

            String dsKeyValue = StringUtils.hasText(target.getHostDataSourceKey())
                    ? target.getHostDataSourceKey().trim()
                    : target.getTargetKey();
            if (StringUtils.hasText(dsKeyValue)) {
                merged.put(dsKeyVar, dsKeyValue.trim());
            }
            String tenantId = StringUtils.hasText(target.getTenantId())
                    ? target.getTenantId().trim()
                    : (StringUtils.hasText(TenantContextHolder.getTenantId())
                    ? TenantContextHolder.getTenantId().trim()
                    : "");
            merged.put(tenantIdVar, tenantId);
            if (StringUtils.hasText(target.getModuleName())) {
                merged.put(moduleNameVar, target.getModuleName().trim());
            }
        }
        if (globalProps != null && !CollectionUtils.isEmpty(globalProps.getPlaceholders())) {
            merged.putAll(globalProps.getPlaceholders());
        }
        if (override != null && !CollectionUtils.isEmpty(override.getPlaceholders())) {
            merged.putAll(override.getPlaceholders());
        }
        return merged;
    }

    private static void applyProperties(FluentConfiguration configuration,
                                        MigrationTarget target,
                                        FlywayProperties properties,
                                        AtengFlywayProperties atengProperties,
                                        DataSource dataSource,
                                        ProductionSafetyGuard safetyGuard) {
        if (properties == null) {
            return;
        }
        configuration.failOnMissingLocations(properties.isFailOnMissingLocations());
        String fallbackUrl = resolveFallbackUrl(target, properties);
        AtengFlywayProperties.VendorProperties vendorProperties =
                atengProperties != null ? atengProperties.getVendor() : null;
        String targetVendor = target != null && target.getMigrationConfig() != null
                ? target.getMigrationConfig().getVendor()
                : null;
        List<String> resolvedLocations = resolveLocations(
                properties.getLocations(), dataSource, fallbackUrl, vendorProperties, targetVendor);
        if (!CollectionUtils.isEmpty(resolvedLocations)) {
            configuration.locations(resolvedLocations.toArray(new String[0]));
        }
        if (properties.getEncoding() != null) {
            configuration.encoding(properties.getEncoding());
        }
        configuration.connectRetries(properties.getConnectRetries());
        if (properties.getConnectRetriesInterval() != null) {
            configuration.connectRetriesInterval((int) properties.getConnectRetriesInterval().getSeconds());
        }
        configuration.lockRetryCount(properties.getLockRetryCount());
        if (StringUtils.hasText(properties.getDefaultSchema())) {
            configuration.defaultSchema(properties.getDefaultSchema());
        }
        if (!CollectionUtils.isEmpty(properties.getSchemas())) {
            configuration.schemas(properties.getSchemas().toArray(new String[0]));
        }
        configuration.createSchemas(properties.isCreateSchemas());
        if (StringUtils.hasText(properties.getTable())) {
            configuration.table(properties.getTable());
        }
        if (StringUtils.hasText(properties.getTablespace())) {
            configuration.tablespace(properties.getTablespace());
        }
        if (StringUtils.hasText(properties.getBaselineDescription())) {
            configuration.baselineDescription(properties.getBaselineDescription());
        }
        if (StringUtils.hasText(properties.getBaselineVersion())) {
            configuration.baselineVersion(properties.getBaselineVersion());
        }
        if (StringUtils.hasText(properties.getInstalledBy())) {
            configuration.installedBy(properties.getInstalledBy());
        }
        Map<String, String> placeholders = properties.getPlaceholders();
        if (!CollectionUtils.isEmpty(placeholders)) {
            configuration.placeholders(placeholders);
        }
        if (StringUtils.hasText(properties.getPlaceholderPrefix())) {
            configuration.placeholderPrefix(properties.getPlaceholderPrefix());
        }
        if (StringUtils.hasText(properties.getPlaceholderSuffix())) {
            configuration.placeholderSuffix(properties.getPlaceholderSuffix());
        }
        if (StringUtils.hasText(properties.getPlaceholderSeparator())) {
            configuration.placeholderSeparator(properties.getPlaceholderSeparator());
        }
        configuration.placeholderReplacement(properties.isPlaceholderReplacement());
        if (StringUtils.hasText(properties.getSqlMigrationPrefix())) {
            configuration.sqlMigrationPrefix(properties.getSqlMigrationPrefix());
        }
        if (!CollectionUtils.isEmpty(properties.getSqlMigrationSuffixes())) {
            configuration.sqlMigrationSuffixes(properties.getSqlMigrationSuffixes().toArray(new String[0]));
        }
        if (StringUtils.hasText(properties.getSqlMigrationSeparator())) {
            configuration.sqlMigrationSeparator(properties.getSqlMigrationSeparator());
        }
        if (StringUtils.hasText(properties.getRepeatableSqlMigrationPrefix())) {
            configuration.repeatableSqlMigrationPrefix(properties.getRepeatableSqlMigrationPrefix());
        }
        if (StringUtils.hasText(properties.getTarget())) {
            configuration.target(properties.getTarget());
        }
        if (!CollectionUtils.isEmpty(properties.getInitSqls())) {
            configuration.initSql(String.join("\n", properties.getInitSqls()));
        }
        configuration.baselineOnMigrate(properties.isBaselineOnMigrate());
        boolean cleanDisabled = safetyGuard != null
                ? safetyGuard.resolveEffectiveCleanDisabled(properties.isCleanDisabled())
                : properties.isCleanDisabled();
        configuration.cleanDisabled(cleanDisabled);
        configuration.cleanOnValidationError(properties.isCleanOnValidationError());
        configuration.group(properties.isGroup());
        configuration.mixed(properties.isMixed());
        configuration.outOfOrder(properties.isOutOfOrder());
        configuration.skipDefaultCallbacks(properties.isSkipDefaultCallbacks());
        configuration.skipDefaultResolvers(properties.isSkipDefaultResolvers());
        configuration.validateMigrationNaming(properties.isValidateMigrationNaming());
        configuration.validateOnMigrate(properties.isValidateOnMigrate());
        if (StringUtils.hasText(properties.getScriptPlaceholderPrefix())) {
            configuration.scriptPlaceholderPrefix(properties.getScriptPlaceholderPrefix());
        }
        if (StringUtils.hasText(properties.getScriptPlaceholderSuffix())) {
            configuration.scriptPlaceholderSuffix(properties.getScriptPlaceholderSuffix());
        }
        configuration.executeInTransaction(properties.isExecuteInTransaction());
        if (properties.getLoggers() != null && properties.getLoggers().length > 0) {
            configuration.loggers(properties.getLoggers());
        }
        if (properties.getBatch() != null) {
            configuration.batch(properties.getBatch());
        }
        if (properties.getDryRunOutput() != null) {
            configuration.dryRunOutput(properties.getDryRunOutput());
        }
        if (properties.getErrorOverrides() != null && properties.getErrorOverrides().length > 0) {
            configuration.errorOverrides(properties.getErrorOverrides());
        }
        if (properties.getStream() != null) {
            configuration.stream(properties.getStream());
        }
        if (!CollectionUtils.isEmpty(properties.getJdbcProperties())) {
            configuration.jdbcProperties(properties.getJdbcProperties());
        }
        if (properties.getOutputQueryResults() != null) {
            configuration.outputQueryResults(properties.getOutputQueryResults());
        }
        if (properties.getSkipExecutingMigrations() != null) {
            configuration.skipExecutingMigrations(properties.getSkipExecutingMigrations());
        }
        if (!CollectionUtils.isEmpty(properties.getIgnoreMigrationPatterns())) {
            configuration.ignoreMigrationPatterns(properties.getIgnoreMigrationPatterns().toArray(new String[0]));
        }
        if (properties.getDetectEncoding() != null) {
            configuration.detectEncoding(properties.getDetectEncoding());
        }
    }

    /**
     * 解析路径中的 {@code {vendor}} 占位符（与 Spring Boot LocationResolver 保持完全一致）
     *
     * @param locations  原始路径列表
     * @param dataSource 目标数据源
     * @return 解析后的路径列表
     */
    public static List<String> resolveLocations(List<String> locations, DataSource dataSource) {
        return resolveLocations(locations, dataSource, null);
    }

    /**
     * 解析路径中的 {@code {vendor}} 占位符（优先探测 DataSource，其次回退 JDBC URL）
     *
     * @param locations   原始路径列表
     * @param dataSource  目标数据源（可为 null）
     * @param fallbackUrl 备选 JDBC URL（可为 null）
     * @return 解析后的路径列表
     */
    public static List<String> resolveLocations(List<String> locations, DataSource dataSource, String fallbackUrl) {
        return resolveLocations(locations, dataSource, fallbackUrl, null, null);
    }

    /**
     * 解析路径中的 {@code {vendor}} 占位符（支持目标/全局显式覆写、H2 兼容模式推导、国产库识别与方言别名映射）
     *
     * @param locations            原始路径列表
     * @param dataSource           目标数据源（可为 null）
     * @param fallbackUrl          备选 JDBC URL（可为 null）
     * @param vendorProperties     方言解析增强配置（可为 null）
     * @param targetVendorOverride 数据源目标级显式方言覆写（可为 null）
     * @return 解析后的路径列表
     */
    public static List<String> resolveLocations(List<String> locations,
                                                DataSource dataSource,
                                                String fallbackUrl,
                                                AtengFlywayProperties.VendorProperties vendorProperties,
                                                String targetVendorOverride) {
        if (CollectionUtils.isEmpty(locations)) {
            return locations;
        }
        boolean hasVendor = locations.stream().anyMatch(loc -> loc != null && loc.contains(VENDOR_PLACEHOLDER));
        if (!hasVendor) {
            return locations;
        }
        String vendorId = resolveVendorId(dataSource, fallbackUrl, vendorProperties, targetVendorOverride);
        if (!StringUtils.hasText(vendorId)) {
            return locations;
        }
        return locations.stream()
                .filter(Objects::nonNull)
                .map(loc -> loc.replace(VENDOR_PLACEHOLDER, vendorId))
                .toList();
    }

    /**
     * 对日志、异常消息与摘要文本中的 JDBC 凭据、密钥参数执行统一脱敏
     *
     * @param message 原始文本
     * @return 脱敏后的安全文本
     */
    public static String sanitizeSensitiveText(String message) {
        if (!StringUtils.hasText(message)) {
            return message;
        }
        String quotedMask = Matcher.quoteReplacement(DesensitizeUtil.password("secret"));
        String sanitized = URI_USER_INFO_PATTERN.matcher(message)
                .replaceAll("$1" + quotedMask + "$3");
        sanitized = KEY_VALUE_SECRET_PATTERN.matcher(sanitized)
                .replaceAll("$1=" + quotedMask);
        return JDBC_QUERY_USER_PATTERN.matcher(sanitized)
                .replaceAll("$1" + quotedMask);
    }

    private static String resolveVendorId(DataSource dataSource,
                                          String fallbackUrl,
                                          AtengFlywayProperties.VendorProperties vendorProperties,
                                          String targetVendorOverride) {
        if (StringUtils.hasText(targetVendorOverride)) {
            return targetVendorOverride.trim().toLowerCase(Locale.ROOT);
        }
        if (vendorProperties != null && StringUtils.hasText(vendorProperties.getOverride())) {
            return vendorProperties.getOverride().trim().toLowerCase(Locale.ROOT);
        }
        String jdbcUrl = extractJdbcUrl(dataSource, fallbackUrl);
        String rawVendor = detectRawVendor(jdbcUrl, vendorProperties);
        if (!StringUtils.hasText(rawVendor)) {
            log.warn("迁移路径包含 {vendor} 占位符但未能识别数据库方言（可配置 ateng.boot.flyway.vendor.override 或 aliases）: url={}",
                    sanitizeSensitiveText(jdbcUrl));
            return null;
        }
        return applyVendorAlias(rawVendor, vendorProperties);
    }

    private static String extractJdbcUrl(DataSource dataSource, String fallbackUrl) {
        if (dataSource != null) {
            String configuredUrl = extractConfiguredJdbcUrl(dataSource);
            if (StringUtils.hasText(configuredUrl)) {
                return configuredUrl;
            }
            try {
                String url = JdbcUtils.extractDatabaseMetaData(dataSource, DatabaseMetaData::getURL);
                if (StringUtils.hasText(url)) {
                    // H2 DatabaseMetaData#getURL 会剥离 ;MODE=... 参数，若备选 URL 保留了 H2 MODE 参数则优先采用
                    if (StringUtils.hasText(fallbackUrl)
                            && url.toLowerCase(Locale.ROOT).startsWith("jdbc:h2:")
                            && !H2_MODE_PATTERN.matcher(url).find()
                            && H2_MODE_PATTERN.matcher(fallbackUrl).find()) {
                        return fallbackUrl;
                    }
                    return url;
                }
            } catch (Exception e) {
                log.warn("通过 DataSource 提取 JDBC URL 失败，将回退排查备选 JDBC URL: {}",
                        sanitizeSensitiveText(e.getMessage()));
            }
        }
        return StringUtils.hasText(fallbackUrl) ? fallbackUrl : null;
    }

    /**
     * 尝试从 {@link DataSource} 配置元数据或代理中提取只读 JDBC URL（不打开数据库连接）
     *
     * @param dataSource 数据源实例
     * @return 提取到的 JDBC URL；若不可直接获取则返回 {@code null}
     */
    public static String extractConfiguredJdbcUrl(DataSource dataSource) {
        DataSource unwrapped = TargetRoutingSupport.unwrapBasicProxy(dataSource);
        if (unwrapped == null) {
            return null;
        }
        if (unwrapped instanceof AbstractDriverBasedDataSource driverBased) {
            String url = driverBased.getUrl();
            if (StringUtils.hasText(url)) {
                return url.trim();
            }
        }
        for (String methodName : List.of("getJdbcUrl", "getUrl")) {
            Method method = ReflectionUtils.findMethod(unwrapped.getClass(), methodName);
            if (method != null && method.getParameterCount() == 0 && String.class.equals(method.getReturnType())) {
                try {
                    ReflectionUtils.makeAccessible(method);
                    Object result = ReflectionUtils.invokeMethod(method, unwrapped);
                    if (result instanceof String url && StringUtils.hasText(url)) {
                        return url.trim();
                    }
                } catch (Exception ignored) {
                    // 部分连接池包装类在未初始化时可能拒绝读取，继续回退至 DatabaseMetaData
                }
            }
        }
        return null;
    }

    private static String detectRawVendor(String jdbcUrl, AtengFlywayProperties.VendorProperties vendorProperties) {
        if (!StringUtils.hasText(jdbcUrl)) {
            return null;
        }
        DatabaseDriver driver = DatabaseDriver.fromJdbcUrl(jdbcUrl);
        if (driver == DatabaseDriver.H2) {
            if (vendorProperties != null && vendorProperties.isResolveH2CompatibilityMode()) {
                return resolveH2CompatibleVendor(jdbcUrl);
            }
            return driver.getId();
        }
        if (driver != DatabaseDriver.UNKNOWN) {
            return driver.getId();
        }
        return detectCustomVendorFromJdbcUrl(jdbcUrl);
    }

    private static String resolveH2CompatibleVendor(String jdbcUrl) {
        Matcher matcher = H2_MODE_PATTERN.matcher(jdbcUrl);
        if (!matcher.find()) {
            return DatabaseDriver.H2.getId();
        }
        String mode = matcher.group(1).trim().toLowerCase(Locale.ROOT);
        return switch (mode) {
            case "mysql" -> "mysql";
            case "postgresql", "postgres" -> "postgresql";
            case "mariadb" -> "mariadb";
            case "oracle" -> "oracle";
            case "mssqlserver", "sqlserver" -> "sqlserver";
            case "db2" -> "db2";
            case "derby" -> "derby";
            default -> DatabaseDriver.H2.getId();
        };
    }

    private static String detectCustomVendorFromJdbcUrl(String jdbcUrl) {
        String lower = jdbcUrl.trim().toLowerCase(Locale.ROOT);
        if (lower.startsWith("jdbc:dm:")) {
            return "dm";
        }
        if (lower.startsWith("jdbc:kingbase8:") || lower.startsWith("jdbc:kingbase:")) {
            return "kingbase";
        }
        if (lower.startsWith("jdbc:opengauss:")) {
            return "opengauss";
        }
        if (lower.startsWith("jdbc:oceanbase:")) {
            return "oceanbase";
        }
        if (lower.startsWith("jdbc:highgo:")) {
            return "highgo";
        }
        if (lower.startsWith("jdbc:oscar:")) {
            return "oscar";
        }
        return null;
    }

    private static String applyVendorAlias(String rawVendor, AtengFlywayProperties.VendorProperties vendorProperties) {
        String normalized = rawVendor.trim().toLowerCase(Locale.ROOT);
        if (vendorProperties == null || CollectionUtils.isEmpty(vendorProperties.getAliases())) {
            return normalized;
        }
        for (Map.Entry<String, String> entry : vendorProperties.getAliases().entrySet()) {
            if (StringUtils.hasText(entry.getKey())
                    && entry.getKey().trim().equalsIgnoreCase(normalized)
                    && StringUtils.hasText(entry.getValue())) {
                return entry.getValue().trim().toLowerCase(Locale.ROOT);
            }
        }
        return normalized;
    }
}
