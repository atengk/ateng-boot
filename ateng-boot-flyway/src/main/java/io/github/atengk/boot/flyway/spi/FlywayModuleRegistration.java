package io.github.atengk.boot.flyway.spi;

import io.github.atengk.boot.flyway.properties.AtengFlywayProperties;
import io.github.atengk.boot.flyway.routing.TargetRoutingSupport;
import org.flywaydb.core.api.callback.Callback;
import org.flywaydb.core.api.migration.JavaMigration;
import org.springframework.boot.autoconfigure.flyway.FlywayConfigurationCustomizer;
import org.springframework.core.Ordered;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 同库多可插拔模块独立迁移注册 SPI
 * <p>
 * 供可插拔业务或功能模块向 Spring 容器声明独立脚本目录（{@code locations}）、独立迁移历史表（{@code table}）、
 * 启动顺序（{@code order}）及局部隔离的 {@link JavaMigration} / {@link Callback} / {@link FlywayConfigurationCustomizer}；
 * 支持与外部配置 {@code ateng.boot.flyway.modules.<name>.*} 自动合并覆写，同时免受宿主全局扩展广播污染。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-02
 */
public interface FlywayModuleRegistration extends Ordered {

    /**
     * 获取模块唯一逻辑名称（仅允许字母、数字、下划线或短横线，且以字母或数字开头）
     *
     * @return 模块唯一逻辑名称
     */
    String getName();

    /**
     * 获取模块专属迁移脚本目录列表（返回空或 {@code null} 时由底座推导为 {@code classpath:db/migration/<name>}）
     *
     * @return 脚本路径列表（支持 {@code {vendor}} 方言占位符）
     */
    default List<String> getLocations() {
        return Collections.emptyList();
    }

    /**
     * 获取模块专属迁移历史记录表名（为空时由底座推导为 {@code flyway_schema_history_<sanitizedName>}）
     *
     * @return 迁移历史表名
     */
    default String getTable() {
        return null;
    }

    /**
     * 是否启用当前模块的自动迁移与纳管（默认 {@code true}）
     *
     * @return true 表示启用
     */
    default boolean isEnabled() {
        return true;
    }

    /**
     * 获取同库模块迁移执行顺序（数值越小越先执行，同值按模块名稳定排序，默认 {@code 0}）
     *
     * @return 排序权重
     */
    @Override
    default int getOrder() {
        return 0;
    }

    /**
     * 获取绑定的宿主物理数据源标识（为空时默认绑定主库）
     *
     * @return 宿主数据源标识
     */
    default String getDataSourceKey() {
        return null;
    }

    /**
     * 获取模块级独立隔离式高权限 DDL 迁移凭据（未配置时复用宿主物理库或全局隔离凭据）
     *
     * @return 隔离式 DDL 凭据配置
     */
    default AtengFlywayProperties.CredentialProperties getCredential() {
        return null;
    }

    /**
     * 获取模块级高阶 Flyway 参数覆写（如 {@code baselineOnMigrate}、{@code baselineVersion}、{@code placeholders} 等）
     *
     * @return 模块级参数配置（可为 null）
     */
    default AtengFlywayProperties.DataSourceMigrationProperties getMigrationConfig() {
        return null;
    }

    /**
     * 获取仅作用于当前模块的局部 {@link JavaMigration} 扩展列表
     *
     * @return 模块专属 Java 迁移脚本列表（永不为 null）
     */
    default List<JavaMigration> getJavaMigrations() {
        return Collections.emptyList();
    }

    /**
     * 获取仅作用于当前模块的局部 {@link Callback} 扩展列表
     *
     * @return 模块专属生命周期回调列表（永不为 null）
     */
    default List<Callback> getCallbacks() {
        return Collections.emptyList();
    }

    /**
     * 获取仅作用于当前模块的局部 {@link FlywayConfigurationCustomizer} 扩展列表
     *
     * @return 模块专属配置定制器列表（永不为 null）
     */
    default List<FlywayConfigurationCustomizer> getCustomizers() {
        return Collections.emptyList();
    }

    /**
     * 创建流式模块迁移注册构建器
     *
     * @param name 模块唯一逻辑名称
     * @return 模块迁移注册构建器
     */
    static Builder builder(String name) {
        return new Builder(name);
    }

    /**
     * 不可变 {@link FlywayModuleRegistration} 流式构建器
     */
    final class Builder {

        private final String name;
        private final List<String> locations = new ArrayList<>();
        private String table;
        private boolean enabled = true;
        private int order = 0;
        private String dataSourceKey;
        private AtengFlywayProperties.CredentialProperties credential;
        private AtengFlywayProperties.DataSourceMigrationProperties migrationConfig =
                new AtengFlywayProperties.DataSourceMigrationProperties();
        private final List<JavaMigration> javaMigrations = new ArrayList<>();
        private final List<Callback> callbacks = new ArrayList<>();
        private final List<FlywayConfigurationCustomizer> customizers = new ArrayList<>();

        private Builder(String name) {
            this.name = TargetRoutingSupport.sanitizeModuleName(name);
        }

        /**
         * 追加迁移脚本目录路径（可多次调用叠加，支持 {@code {vendor}} 占位符）
         *
         * @param locations 脚本路径可变参数
         * @return 构建器自身
         */
        public Builder locations(String... locations) {
            if (locations != null) {
                for (String location : locations) {
                    if (StringUtils.hasText(location)) {
                        this.locations.add(location.trim());
                    }
                }
            }
            return this;
        }

        /**
         * 追加迁移脚本目录路径列表
         *
         * @param locations 脚本路径列表
         * @return 构建器自身
         */
        public Builder locations(List<String> locations) {
            if (!CollectionUtils.isEmpty(locations)) {
                for (String location : locations) {
                    if (StringUtils.hasText(location)) {
                        this.locations.add(location.trim());
                    }
                }
            }
            return this;
        }

        /**
         * 设置模块专属迁移历史记录表名
         *
         * @param table 历史记录表名（为空时推导为 {@code flyway_schema_history_<sanitizedName>}）
         * @return 构建器自身
         */
        public Builder table(String table) {
            this.table = table;
            return this;
        }

        /**
         * 设置是否启用当前模块迁移（默认 {@code true}）
         *
         * @param enabled true 表示启用
         * @return 构建器自身
         */
        public Builder enabled(boolean enabled) {
            this.enabled = enabled;
            return this;
        }

        /**
         * 设置同库模块迁移启动顺序权重（数值越小越先执行，默认 {@code 0}）
         *
         * @param order 顺序权重
         * @return 构建器自身
         */
        public Builder order(int order) {
            this.order = order;
            return this;
        }

        /**
         * 指定绑定的宿主物理数据源标识（默认主库，禁止绑定从库或只读分组）
         *
         * @param dataSourceKey 宿主数据源标识
         * @return 构建器自身
         */
        public Builder dataSourceKey(String dataSourceKey) {
            this.dataSourceKey = dataSourceKey;
            return this;
        }

        /**
         * 显式覆写模块 {@code {vendor}} 数据库方言标识
         *
         * @param vendor 方言标识（如 mysql、postgresql）
         * @return 构建器自身
         */
        public Builder vendor(String vendor) {
            this.migrationConfig.setVendor(vendor);
            return this;
        }

        /**
         * 显式覆写模块是否在非空 Schema 上自动执行基线初始化（未设置时同库模块默认 {@code true}）
         *
         * @param baselineOnMigrate 是否自动基线
         * @return 构建器自身
         */
        public Builder baselineOnMigrate(Boolean baselineOnMigrate) {
            this.migrationConfig.setBaselineOnMigrate(baselineOnMigrate);
            return this;
        }

        /**
         * 显式覆写模块基线版本号（未设置时同库模块默认 {@code "0"}）
         *
         * @param baselineVersion 基线版本号
         * @return 构建器自身
         */
        public Builder baselineVersion(String baselineVersion) {
            this.migrationConfig.setBaselineVersion(baselineVersion);
            return this;
        }

        /**
         * 显式覆写模块是否在迁移前执行一致性校验
         *
         * @param validateOnMigrate 是否开启迁移前校验
         * @return 构建器自身
         */
        public Builder validateOnMigrate(Boolean validateOnMigrate) {
            this.migrationConfig.setValidateOnMigrate(validateOnMigrate);
            return this;
        }

        /**
         * 显式覆写模块是否允许乱序执行低版本脚本
         *
         * @param outOfOrder 是否允许乱序迁移
         * @return 构建器自身
         */
        public Builder outOfOrder(Boolean outOfOrder) {
            this.migrationConfig.setOutOfOrder(outOfOrder);
            return this;
        }

        /**
         * 显式设置模块受控数据库 Schema 列表
         *
         * @param schemas Schema 名称列表
         * @return 构建器自身
         */
        public Builder schemas(String... schemas) {
            if (schemas != null && schemas.length > 0) {
                this.migrationConfig.setSchemas(new ArrayList<>(Arrays.asList(schemas)));
            }
            return this;
        }

        /**
         * 显式设置模块默认 Schema
         *
         * @param defaultSchema 默认 Schema 名称
         * @return 构建器自身
         */
        public Builder defaultSchema(String defaultSchema) {
            this.migrationConfig.setDefaultSchema(defaultSchema);
            return this;
        }

        /**
         * 添加单个模块级 SQL 占位符（空白键或 null 值自动忽略）
         *
         * @param key   占位符名称
         * @param value 占位符值
         * @return 构建器自身
         */
        public Builder placeholder(String key, String value) {
            if (StringUtils.hasText(key) && value != null) {
                this.migrationConfig.getPlaceholders().put(key.trim(), value);
            }
            return this;
        }

        /**
         * 批量合入模块级 SQL 占位符映射
         *
         * @param placeholders 占位符键值对
         * @return 构建器自身
         */
        public Builder placeholders(Map<String, String> placeholders) {
            if (!CollectionUtils.isEmpty(placeholders)) {
                this.migrationConfig.getPlaceholders().putAll(placeholders);
            }
            return this;
        }

        /**
         * 设置模块级独立隔离高权限 DDL 迁移凭据（支持密文格式）
         *
         * @param credential 隔离式 DDL 凭据配置
         * @return 构建器自身
         */
        public Builder credential(AtengFlywayProperties.CredentialProperties credential) {
            this.credential = copyCredential(credential);
            return this;
        }

        /**
         * 合并高阶模块级迁移配置对象（同步保留内部携带的 {@code credential} 凭据配置）
         *
         * @param migrationConfig 高阶迁移配置对象
         * @return 构建器自身
         */
        public Builder migrationConfig(AtengFlywayProperties.DataSourceMigrationProperties migrationConfig) {
            if (migrationConfig != null) {
                AtengFlywayProperties.CredentialProperties previousCred = this.migrationConfig.getCredential();
                this.migrationConfig = TargetRoutingSupport.mergeMigrationConfig(this.migrationConfig, migrationConfig);
                AtengFlywayProperties.CredentialProperties incomingCred = migrationConfig.getCredential();
                if (incomingCred != null && incomingCred.isConfigured()) {
                    this.migrationConfig.setCredential(copyCredential(incomingCred));
                } else if (previousCred != null && previousCred.isConfigured()) {
                    this.migrationConfig.setCredential(copyCredential(previousCred));
                }
            }
            return this;
        }

        /**
         * 添加仅作用于当前模块的局部 {@link JavaMigration} 扩展
         *
         * @param javaMigration 模块专属 Java 迁移脚本
         * @return 构建器自身
         */
        public Builder javaMigration(JavaMigration javaMigration) {
            if (javaMigration != null) {
                this.javaMigrations.add(javaMigration);
            }
            return this;
        }

        /**
         * 批量添加仅作用于当前模块的局部 {@link JavaMigration} 扩展
         *
         * @param javaMigrations 模块专属 Java 迁移脚本列表
         * @return 构建器自身
         */
        public Builder javaMigrations(List<JavaMigration> javaMigrations) {
            if (!CollectionUtils.isEmpty(javaMigrations)) {
                javaMigrations.stream().filter(Objects::nonNull).forEach(this.javaMigrations::add);
            }
            return this;
        }

        /**
         * 添加仅作用于当前模块的局部 {@link Callback} 回调
         *
         * @param callback 模块专属生命周期回调
         * @return 构建器自身
         */
        public Builder callback(Callback callback) {
            if (callback != null) {
                this.callbacks.add(callback);
            }
            return this;
        }

        /**
         * 批量添加仅作用于当前模块的局部 {@link Callback} 回调
         *
         * @param callbacks 模块专属生命周期回调列表
         * @return 构建器自身
         */
        public Builder callbacks(List<Callback> callbacks) {
            if (!CollectionUtils.isEmpty(callbacks)) {
                callbacks.stream().filter(Objects::nonNull).forEach(this.callbacks::add);
            }
            return this;
        }

        /**
         * 添加仅作用于当前模块的局部 {@link FlywayConfigurationCustomizer} 定制器
         *
         * @param customizer 模块专属配置定制器
         * @return 构建器自身
         */
        public Builder customizer(FlywayConfigurationCustomizer customizer) {
            if (customizer != null) {
                this.customizers.add(customizer);
            }
            return this;
        }

        /**
         * 批量添加仅作用于当前模块的局部 {@link FlywayConfigurationCustomizer} 定制器
         *
         * @param customizers 模块专属配置定制器列表
         * @return 构建器自身
         */
        public Builder customizers(List<FlywayConfigurationCustomizer> customizers) {
            if (!CollectionUtils.isEmpty(customizers)) {
                customizers.stream().filter(Objects::nonNull).forEach(this.customizers::add);
            }
            return this;
        }

        /**
         * 构建不可变 {@link FlywayModuleRegistration} 实例
         *
         * @return 模块迁移注册描述实例
         */
        public FlywayModuleRegistration build() {
            return new DefaultFlywayModuleRegistration(this);
        }

        private static AtengFlywayProperties.CredentialProperties copyCredential(
                AtengFlywayProperties.CredentialProperties source) {
            if (source == null) {
                return null;
            }
            AtengFlywayProperties.CredentialProperties copy = new AtengFlywayProperties.CredentialProperties();
            copy.setEnabled(source.isEnabled());
            copy.setUrl(source.getUrl());
            copy.setDriverClassName(source.getDriverClassName());
            copy.setUsername(source.getUsername());
            copy.setPassword(source.getPassword());
            copy.setSecretKey(source.getSecretKey());
            copy.setIv(source.getIv());
            copy.setConnectTimeout(source.getConnectTimeout());
            return copy;
        }
    }

    /**
     * 不可变默认模块迁移注册实现
     */
    final class DefaultFlywayModuleRegistration implements FlywayModuleRegistration {

        private final String name;
        private final List<String> locations;
        private final String table;
        private final boolean enabled;
        private final int order;
        private final String dataSourceKey;
        private final AtengFlywayProperties.CredentialProperties credential;
        private final AtengFlywayProperties.DataSourceMigrationProperties migrationConfig;
        private final List<JavaMigration> javaMigrations;
        private final List<Callback> callbacks;
        private final List<FlywayConfigurationCustomizer> customizers;

        private DefaultFlywayModuleRegistration(Builder builder) {
            this.name = builder.name;
            this.locations = Collections.unmodifiableList(new ArrayList<>(builder.locations));
            this.table = StringUtils.hasText(builder.table) ? builder.table.trim() : null;
            this.enabled = builder.enabled;
            this.order = builder.order;
            this.dataSourceKey = StringUtils.hasText(builder.dataSourceKey) ? builder.dataSourceKey.trim() : null;
            this.credential = Builder.copyCredential(builder.credential);
            this.migrationConfig = copyMigrationConfig(builder.migrationConfig);
            this.javaMigrations = Collections.unmodifiableList(new ArrayList<>(builder.javaMigrations));
            this.callbacks = Collections.unmodifiableList(new ArrayList<>(builder.callbacks));
            this.customizers = Collections.unmodifiableList(new ArrayList<>(builder.customizers));
        }

        private static AtengFlywayProperties.DataSourceMigrationProperties copyMigrationConfig(
                AtengFlywayProperties.DataSourceMigrationProperties source) {
            if (source == null) {
                return null;
            }
            AtengFlywayProperties.DataSourceMigrationProperties copy =
                    TargetRoutingSupport.mergeMigrationConfig(null, source);
            if (source.getCredential() != null && source.getCredential().isConfigured()) {
                copy.setCredential(Builder.copyCredential(source.getCredential()));
            }
            return copy;
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public List<String> getLocations() {
            return locations;
        }

        @Override
        public String getTable() {
            return table;
        }

        @Override
        public boolean isEnabled() {
            return enabled;
        }

        @Override
        public int getOrder() {
            return order;
        }

        @Override
        public String getDataSourceKey() {
            return dataSourceKey;
        }

        @Override
        public AtengFlywayProperties.CredentialProperties getCredential() {
            return Builder.copyCredential(credential);
        }

        @Override
        public AtengFlywayProperties.DataSourceMigrationProperties getMigrationConfig() {
            return copyMigrationConfig(migrationConfig);
        }

        @Override
        public List<JavaMigration> getJavaMigrations() {
            return javaMigrations;
        }

        @Override
        public List<Callback> getCallbacks() {
            return callbacks;
        }

        @Override
        public List<FlywayConfigurationCustomizer> getCustomizers() {
            return customizers;
        }
    }
}
