package io.github.atengk.boot.flyway.config;

import io.github.atengk.boot.flyway.properties.AtengFlywayProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link FlywayConfigurationSupport} 多方言 {@code {vendor}} 路径解析单元测试。
 *
 * @author Ateng
 * @since 2026-11-29
 */
class FlywayVendorResolutionTest {

    private static final List<String> VENDOR_LOCATIONS = List.of(
            "classpath:db/migration/system/{vendor}",
            "classpath:db/migration/system/common"
    );

    @Test
    @DisplayName("默认关闭 H2 兼容模式推导时 H2 URL 应保持向后兼容返回 h2")
    void shouldKeepH2ByDefaultWhenResolveH2CompatibilityModeIsDisabled() {
        AtengFlywayProperties.VendorProperties props = new AtengFlywayProperties.VendorProperties();
        List<String> resolved = FlywayConfigurationSupport.resolveLocations(
                VENDOR_LOCATIONS,
                null,
                "jdbc:h2:mem:test_default;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
                props,
                null
        );
        assertThat(resolved).containsExactly(
                "classpath:db/migration/system/h2",
                "classpath:db/migration/system/common"
        );
    }

    @Test
    @DisplayName("开启 H2 兼容模式推导后应正确识别 MySQL、PostgreSQL、Oracle、SQLServer 与无 MODE 回退")
    void shouldResolveH2CompatibilityModeWhenEnabled() {
        AtengFlywayProperties.VendorProperties props = new AtengFlywayProperties.VendorProperties();
        props.setResolveH2CompatibilityMode(true);

        assertThat(FlywayConfigurationSupport.resolveLocations(
                VENDOR_LOCATIONS, null, "jdbc:h2:mem:m1;MODE=MySQL;DATABASE_TO_LOWER=TRUE", props, null))
                .containsExactly("classpath:db/migration/system/mysql", "classpath:db/migration/system/common");

        assertThat(FlywayConfigurationSupport.resolveLocations(
                VENDOR_LOCATIONS, null, "jdbc:h2:mem:p1;MODE=PostgreSQL;DB_CLOSE_DELAY=-1", props, null))
                .containsExactly("classpath:db/migration/system/postgresql", "classpath:db/migration/system/common");

        assertThat(FlywayConfigurationSupport.resolveLocations(
                VENDOR_LOCATIONS, null, "jdbc:h2:mem:o1;MODE=Oracle", props, null))
                .containsExactly("classpath:db/migration/system/oracle", "classpath:db/migration/system/common");

        assertThat(FlywayConfigurationSupport.resolveLocations(
                VENDOR_LOCATIONS, null, "jdbc:h2:mem:s1;MODE=MSSQLServer", props, null))
                .containsExactly("classpath:db/migration/system/sqlserver", "classpath:db/migration/system/common");

        assertThat(FlywayConfigurationSupport.resolveLocations(
                VENDOR_LOCATIONS, null, "jdbc:h2:mem:plain", props, null))
                .containsExactly("classpath:db/migration/system/h2", "classpath:db/migration/system/common");
    }

    @Test
    @DisplayName("优先级应满足 目标级 vendor > 全局 override > 别名映射后的自动探测")
    void shouldRespectVendorResolutionPriority() {
        AtengFlywayProperties.VendorProperties props = new AtengFlywayProperties.VendorProperties();
        props.setOverride("oracle");
        props.setAliases(Map.of("postgresql", "pg-custom"));

        List<String> targetWins = FlywayConfigurationSupport.resolveLocations(
                VENDOR_LOCATIONS,
                null,
                "jdbc:postgresql://localhost:5432/app",
                props,
                "CustomDB"
        );
        assertThat(targetWins).containsExactly(
                "classpath:db/migration/system/customdb",
                "classpath:db/migration/system/common"
        );

        List<String> globalOverrideWins = FlywayConfigurationSupport.resolveLocations(
                VENDOR_LOCATIONS,
                null,
                "jdbc:postgresql://localhost:5432/app",
                props,
                "  "
        );
        assertThat(globalOverrideWins).containsExactly(
                "classpath:db/migration/system/oracle",
                "classpath:db/migration/system/common"
        );
    }

    @Test
    @DisplayName("应当支持国产数据库 URL 前缀探测及大小写不敏感别名映射")
    void shouldDetectDomesticDatabasesAndApplyCaseInsensitiveAliases() {
        AtengFlywayProperties.VendorProperties props = new AtengFlywayProperties.VendorProperties();
        props.setAliases(Map.of(
                "MARIADB", "mysql",
                "KingBase", "postgresql",
                "DM", "oracle"
        ));

        assertThat(FlywayConfigurationSupport.resolveLocations(
                VENDOR_LOCATIONS, null, "jdbc:mariadb://127.0.0.1:3306/app", props, null))
                .containsExactly("classpath:db/migration/system/mysql", "classpath:db/migration/system/common");

        assertThat(FlywayConfigurationSupport.resolveLocations(
                VENDOR_LOCATIONS, null, "jdbc:kingbase8://127.0.0.1:54321/app", props, null))
                .containsExactly("classpath:db/migration/system/postgresql", "classpath:db/migration/system/common");

        assertThat(FlywayConfigurationSupport.resolveLocations(
                VENDOR_LOCATIONS, null, "jdbc:dm://127.0.0.1:5236/app", props, null))
                .containsExactly("classpath:db/migration/system/oracle", "classpath:db/migration/system/common");

        assertThat(FlywayConfigurationSupport.resolveLocations(
                VENDOR_LOCATIONS, null, "jdbc:opengauss://127.0.0.1:5432/app", null, null))
                .containsExactly("classpath:db/migration/system/opengauss", "classpath:db/migration/system/common");

        assertThat(FlywayConfigurationSupport.resolveLocations(
                VENDOR_LOCATIONS, null, "jdbc:oceanbase://127.0.0.1:2881/app", null, null))
                .containsExactly("classpath:db/migration/system/oceanbase", "classpath:db/migration/system/common");

        assertThat(FlywayConfigurationSupport.resolveLocations(
                VENDOR_LOCATIONS, null, "jdbc:highgo://127.0.0.1:5866/app", null, null))
                .containsExactly("classpath:db/migration/system/highgo", "classpath:db/migration/system/common");

        assertThat(FlywayConfigurationSupport.resolveLocations(
                VENDOR_LOCATIONS, null, "jdbc:oscar://127.0.0.1:2003/app", null, null))
                .containsExactly("classpath:db/migration/system/oscar", "classpath:db/migration/system/common");
    }

    @Test
    @DisplayName("无法识别 URL 且无显式覆写时应安全保留原始占位符路径")
    void shouldReturnOriginalLocationsSafelyWhenVendorUnknown() {
        List<String> resolved = FlywayConfigurationSupport.resolveLocations(
                VENDOR_LOCATIONS,
                null,
                "jdbc:unknown://secret_user:secret_pass@127.0.0.1:9999/db",
                new AtengFlywayProperties.VendorProperties(),
                null
        );
        assertThat(resolved).isEqualTo(VENDOR_LOCATIONS);
    }
}
