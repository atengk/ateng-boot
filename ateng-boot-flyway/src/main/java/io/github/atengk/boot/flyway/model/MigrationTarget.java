package io.github.atengk.boot.flyway.model;

import io.github.atengk.boot.flyway.enums.BatchExecutionPolicy;
import io.github.atengk.boot.flyway.enums.MigrationTargetKind;
import io.github.atengk.boot.flyway.properties.AtengFlywayProperties;
import io.github.atengk.boot.flyway.routing.TargetRoutingSupport;
import lombok.Builder;
import lombok.Getter;
import org.flywaydb.core.api.callback.Callback;
import org.flywaydb.core.api.migration.JavaMigration;
import org.springframework.boot.autoconfigure.flyway.FlywayConfigurationCustomizer;

import javax.sql.DataSource;
import java.util.Collections;
import java.util.List;

/**
 * 迁移目标描述符
 * <p>
 * 封装物理直连 {@link DataSource}、目标标识、目标级别、同库模块元数据、可选隔离式 DDL 凭据、
 * 目标级参数覆写、局部隔离扩展以及失败策略。
 * </p>
 *
 * @author Ateng
 * @since 2026-11-17
 */
@Getter
@Builder
public class MigrationTarget {

    /**
     * 同库可插拔模块在统一 {@link MigrationTarget} 模型中的目标标识前缀
     */
    public static final String MODULE_TARGET_KEY_PREFIX = "module:";

    /**
     * 目标数据源或模块唯一标识（例如 default、master、log_db、module:workflow）
     */
    private final String targetKey;

    /**
     * 目标类别（主库 / 静态业务库 / 物理租户库 / 同库可插拔模块 / 自定义）
     */
    @Builder.Default
    private final MigrationTargetKind kind = MigrationTargetKind.PRIMARY;

    /**
     * 关联租户标识（若为租户库或存在上下文绑定时填充）
     */
    private final String tenantId;

    /**
     * 同库可插拔模块逻辑名称（仅 {@link MigrationTargetKind#MODULE} 目标非空）
     */
    private final String moduleName;

    /**
     * 逻辑模块所绑定的宿主物理数据源标识（例如 master、default、log_db）
     */
    private final String hostDataSourceKey;

    /**
     * 是否隔离容器全局 {@code JavaMigration} / {@code Callback} / {@code FlywayConfigurationCustomizer} / {@code FlywayMigrationStrategy}
     */
    @Builder.Default
    private final boolean isolateGlobalExtensions = false;

    /**
     * 模块专属 Java 迁移脚本列表（仅在隔离全局扩展时生效）
     */
    @Builder.Default
    private final List<JavaMigration> moduleJavaMigrations = Collections.emptyList();

    /**
     * 模块专属 Flyway 生命周期回调列表（仅在隔离全局扩展时生效）
     */
    @Builder.Default
    private final List<Callback> moduleCallbacks = Collections.emptyList();

    /**
     * 模块专属配置定制器列表（仅在隔离全局扩展时生效，定制后仍受安全守卫复检）
     */
    @Builder.Default
    private final List<FlywayConfigurationCustomizer> moduleCustomizers = Collections.emptyList();

    /**
     * 解包后的直连物理数据源（仅使用独立 DDL URL 凭据时可为空）
     */
    private final DataSource dataSource;

    /**
     * 可选的隔离式高权限 DDL 迁移凭据配置
     */
    private final AtengFlywayProperties.CredentialProperties credential;

    /**
     * 可选的目标级 Flyway 配置覆写（为空时完全继承全局 spring.flyway.*）
     */
    private final AtengFlywayProperties.DataSourceMigrationProperties migrationConfig;

    /**
     * 本目标失败容错策略（主库与静态核心库缺省 FAIL_FAST）
     */
    @Builder.Default
    private final BatchExecutionPolicy failurePolicy = BatchExecutionPolicy.FAIL_FAST;

    /**
     * 根据规范化模块名构造 {@link MigrationTargetKind#MODULE} 标准目标标识（{@code module:<name>}）
     *
     * @param moduleName 模块逻辑名称
     * @return 规范化模块目标标识
     */
    public static String moduleTargetKey(String moduleName) {
        return MODULE_TARGET_KEY_PREFIX + TargetRoutingSupport.sanitizeModuleName(moduleName);
    }
}
