package io.github.atengk.boot.wechat.mp;

import io.github.atengk.boot.wechat.mp.exception.WechatMpException;
import io.github.atengk.boot.wechat.mp.exception.WechatMpResultCode;
import io.github.atengk.boot.wechat.mp.model.WechatMpAppConfig;
import io.github.atengk.boot.wechat.mp.properties.WechatMpProperties;
import io.github.atengk.boot.wechat.mp.registry.WechatMpConfigRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link WechatMpConfigRegistry} 静态加载、重复 AppId 拦截、三段式防串号路由与对称注册注销单元测试
 *
 * @author Ateng
 * @since 2026-12-24
 */
@DisplayName("WechatMp 静态注册表与三段式防串号路由测试")
class WechatMpConfigRegistryTest {

    @Test
    @DisplayName("静态配置中存在多个 AppKey 指向同一 AppId 时启动期 Fail-Fast")
    void duplicateStaticAppIdFailsFast() {
        WechatMpProperties props = new WechatMpProperties();
        props.getApps().put("mall", appProps("same-app-id", "sec-1", true));
        props.getApps().put("store", appProps("same-app-id", "sec-2", true));

        assertThatThrownBy(() -> new WechatMpConfigRegistry(props))
                .isInstanceOf(WechatMpException.class)
                .extracting("code").isEqualTo(WechatMpResultCode.CONFIG_INVALID.getCode());
    }

    @Test
    @DisplayName("三段式防串号路由：显式非空 AppKey 永不回退、单参默认直达、双参空键受 fallbackToDefault 守卫")
    void threeStageRoutingSemantics() {
        WechatMpProperties props = new WechatMpProperties();
        props.setDefaultAppKey("main");
        props.setFallbackToDefault(false);
        props.getApps().put("main", appProps("app-main", "sec-main", true));
        props.getApps().put("disabled", appProps("app-disabled", "sec-disabled", false));

        WechatMpConfigRegistry registry = new WechatMpConfigRegistry(props);
        // 单参默认重载在 fallbackToDefault=false 时仍直达 defaultAppKey
        assertThat(registry.resolveDefault().getAppKey()).isEqualTo("main");
        // 双参空 appKey 在 fallbackToDefault=false 时 Fail-Closed
        assertThatThrownBy(() -> registry.resolveRequired(" "))
                .isInstanceOf(WechatMpException.class)
                .extracting("code").isEqualTo(WechatMpResultCode.APP_NOT_FOUND.getCode());
        // 显式停用 appKey 报 APP_DISABLED
        assertThatThrownBy(() -> registry.resolveRequired("disabled"))
                .isInstanceOf(WechatMpException.class)
                .extracting("code").isEqualTo(WechatMpResultCode.APP_DISABLED.getCode());

        // 开启 fallbackToDefault=true 后，双参空键允许回退默认，但显式未知或停用键仍绝不回退
        props.setFallbackToDefault(true);
        assertThat(registry.resolveRequired(null).getAppKey()).isEqualTo("main");
        assertThatThrownBy(() -> registry.resolveRequired("unknown-tenant"))
                .isInstanceOf(WechatMpException.class)
                .extracting("code").isEqualTo(WechatMpResultCode.APP_NOT_FOUND.getCode());
        assertThatThrownBy(() -> registry.resolveRequired("disabled"))
                .isInstanceOf(WechatMpException.class)
                .extracting("code").isEqualTo(WechatMpResultCode.APP_DISABLED.getCode());
    }

    @Test
    @DisplayName("对称 register/unregister/hasApp/resolveByAppId 与运行期 AppId 冲突防卫")
    void symmetricRegisterAndUnregister() {
        WechatMpProperties props = new WechatMpProperties();
        WechatMpConfigRegistry registry = new WechatMpConfigRegistry(props);

        WechatMpAppConfig cfgA = WechatMpAppConfig.of("alpha", "appid-a", "sec-a");
        registry.register(cfgA);
        assertThat(registry.hasApp("alpha")).isTrue();
        assertThat(registry.resolveByAppId("appid-a").getAppKey()).isEqualTo("alpha");

        // 其他 AppKey 禁止占用同一 AppId
        assertThatThrownBy(() -> registry.register(WechatMpAppConfig.of("beta", "appid-a", "sec-b")))
                .isInstanceOf(WechatMpException.class)
                .extracting("code").isEqualTo(WechatMpResultCode.CONFIG_INVALID.getCode());

        // 覆写同 AppKey 并更换 AppId 时清理旧反向索引
        registry.register(WechatMpAppConfig.of("alpha", "appid-a2", "sec-a2"));
        assertThat(registry.findByAppId("appid-a")).isEmpty();
        assertThat(registry.resolveByAppId("appid-a2").getAppSecret()).isEqualTo("sec-a2");

        WechatMpAppConfig removed = registry.unregister("alpha");
        assertThat(removed).isNotNull();
        assertThat(registry.hasApp("alpha")).isFalse();
        assertThat(registry.findByAppId("appid-a2")).isEmpty();
    }

    private static WechatMpProperties.AppProperties appProps(String appId, String secret, boolean enabled) {
        WechatMpProperties.AppProperties p = new WechatMpProperties.AppProperties();
        p.setAppId(appId);
        p.setAppSecret(secret);
        p.setEnabled(enabled);
        return p;
    }
}
