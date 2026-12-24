package io.github.atengk.boot.wechat.mp;

import io.github.atengk.boot.wechat.mp.exception.WechatMpException;
import io.github.atengk.boot.wechat.mp.exception.WechatMpResultCode;
import io.github.atengk.boot.wechat.mp.model.WechatMpAppConfig;
import io.github.atengk.boot.wechat.mp.model.WechatMpSessionResult;
import io.github.atengk.boot.wechat.mp.properties.WechatMpProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.NestedConfigurationProperty;
import org.springframework.util.unit.DataSize;

import java.lang.reflect.Field;
import java.time.Duration;
import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link WechatMpResultCode}、强类型配置属性与核心模型安全契约单元测试
 *
 * @author Ateng
 * @since 2026-12-24
 */
@DisplayName("WechatMp 错码、强类型配置与模型脱敏测试")
class WechatMpResultCodeAndModelTest {

    @Test
    @DisplayName("12 项错码全部唯一且落入 70001 ~ 70999 独占号段")
    void resultCodesUniqueAndInSegment() {
        WechatMpResultCode[] values = WechatMpResultCode.values();
        assertThat(values).hasSize(12);
        Set<Integer> codes = new HashSet<>();
        for (WechatMpResultCode rc : values) {
            assertThat(rc.getCode()).isBetween(70001, 70999);
            assertThat(codes.add(rc.getCode())).isTrue();
            assertThat(rc.getMsg()).isNotBlank();
        }
    }

    @Test
    @DisplayName("WechatMpProperties 默认量纲符合 Duration/DataSize 与 @NestedConfigurationProperty 约束")
    void propertiesDefaultTypesAndNestedAnnotations() throws Exception {
        WechatMpProperties props = new WechatMpProperties();
        assertThat(props.isEnabled()).isTrue();
        assertThat(props.isFallbackToDefault()).isFalse();
        assertThat(props.isAllowInsecureBaseUrlInProd()).isFalse();
        assertThat(props.getConnectTimeout()).isEqualTo(Duration.ofSeconds(5));
        assertThat(props.getReadTimeout()).isEqualTo(Duration.ofSeconds(10));
        assertThat(props.getToken().getRefreshAhead()).isEqualTo(Duration.ofMinutes(5));
        assertThat(props.getToken().getForceRefreshCooldown()).isEqualTo(Duration.ofSeconds(30));
        assertThat(props.getToken().getRedisFailureCooldown()).isEqualTo(Duration.ofSeconds(5));
        assertThat(props.getToken().getLockTimeout()).isEqualTo(Duration.ofSeconds(15));
        assertThat(props.getToken().getLockWait()).isEqualTo(Duration.ofSeconds(3));
        assertThat(props.getRegistry().getDynamicCacheTtl()).isEqualTo(Duration.ofMinutes(5));
        assertThat(props.getRegistry().getNegativeCacheTtl()).isEqualTo(Duration.ofSeconds(30));
        assertThat(props.getQrcode().getMaxResponseSize()).isEqualTo(DataSize.ofMegabytes(2));
        assertThat(props.getPhone().isVerifyWatermarkAppId()).isTrue();

        for (String nestedField : new String[]{"proxy", "registry", "token", "qrcode", "phone"}) {
            Field field = WechatMpProperties.class.getDeclaredField(nestedField);
            assertThat(field.isAnnotationPresent(NestedConfigurationProperty.class))
                    .as("嵌套配置字段 [%s] 必须标注 @NestedConfigurationProperty", nestedField)
                    .isTrue();
        }
    }

    @Test
    @DisplayName("WechatMpAppConfig 校验非法标识且兼容非 wx 前缀并掩码 appSecret")
    void appConfigValidationAndMasking() {
        WechatMpAppConfig config = WechatMpAppConfig.of("mall", "test-app-id-01", "super-secret-value");
        assertThat(config.getAppKey()).isEqualTo("mall");
        assertThat(config.getAppId()).isEqualTo("test-app-id-01");
        assertThat(config.getAppSecret()).isEqualTo("super-secret-value");
        assertThat(config.isEnabled()).isTrue();
        assertThat(config.toString()).contains("***").doesNotContain("super-secret-value");

        assertThatThrownBy(() -> WechatMpAppConfig.of("", "id1", "sec"))
                .isInstanceOf(WechatMpException.class)
                .extracting("code").isEqualTo(WechatMpResultCode.CONFIG_INVALID.getCode());
        assertThatThrownBy(() -> WechatMpAppConfig.of("bad:key", "id1", "sec"))
                .isInstanceOf(WechatMpException.class)
                .extracting("code").isEqualTo(WechatMpResultCode.CONFIG_INVALID.getCode());
        assertThatThrownBy(() -> WechatMpAppConfig.of("app", "bad id", "sec"))
                .isInstanceOf(WechatMpException.class)
                .extracting("code").isEqualTo(WechatMpResultCode.CONFIG_INVALID.getCode());
        assertThatThrownBy(() -> WechatMpAppConfig.of("app", "id\n1", "sec"))
                .isInstanceOf(WechatMpException.class)
                .extracting("code").isEqualTo(WechatMpResultCode.CONFIG_INVALID.getCode());
        assertThatThrownBy(() -> WechatMpAppConfig.of("app", "id1", "  "))
                .isInstanceOf(WechatMpException.class)
                .extracting("code").isEqualTo(WechatMpResultCode.CONFIG_INVALID.getCode());
    }

    @Test
    @DisplayName("WechatMpSessionResult 与配置属性 toString 严格掩码敏感凭据且内存保留明文")
    void sensitiveToStringMasking() {
        WechatMpSessionResult session = new WechatMpSessionResult("openid-1", "  ", "raw-session-key");
        assertThat(session.getSessionKey()).isEqualTo("raw-session-key");
        assertThat(session.getUnionId()).isNull();
        assertThat(session.toString()).contains("***").doesNotContain("raw-session-key");

        WechatMpProperties.ProxyProperties proxy = new WechatMpProperties.ProxyProperties();
        proxy.setEnabled(true);
        proxy.setHost("127.0.0.1");
        proxy.setPort(8888);
        proxy.setUsername("proxy-user");
        proxy.setPassword("proxy-pass-secret");
        assertThat(proxy.toString()).contains("***").doesNotContain("proxy-pass-secret");

        WechatMpProperties.AppProperties app = new WechatMpProperties.AppProperties();
        app.setAppId("wx-demo");
        app.setAppSecret("app-raw-secret");
        assertThat(app.toString()).contains("***").doesNotContain("app-raw-secret");
    }
}
