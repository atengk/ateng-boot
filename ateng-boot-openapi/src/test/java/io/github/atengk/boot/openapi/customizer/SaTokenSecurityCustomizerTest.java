package io.github.atengk.boot.openapi.customizer;

import cn.dev33.satoken.SaManager;
import cn.dev33.satoken.config.SaTokenConfig;
import cn.dev33.satoken.stp.StpLogic;
import cn.dev33.satoken.stp.StpUtil;
import io.github.atengk.boot.openapi.properties.OpenApiProperties;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.mock.env.MockEnvironment;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Sa-Token 锁头鉴权定制器测试
 *
 * @author Ateng
 * @since 2026-10-22
 */
@DisplayName("Sa-Token 锁头鉴权定制器测试")
class SaTokenSecurityCustomizerTest {

    @AfterEach
    void cleanUpSaManager() {
        if (SaManager.stpLogicMap != null) {
            SaManager.stpLogicMap.remove("admin");
            SaManager.stpLogicMap.remove("member");
            SaManager.stpLogicMap.remove("unregistered");
        }
        SaManager.setConfig(new SaTokenConfig());
    }

    @Test
    @DisplayName("测试在空白 OpenAPI 对象上成功注入 SecuritySchemes 与 SecurityRequirement")
    void testCustomizeEmptyOpenAPI() {
        SaTokenSecurityCustomizer customizer = new SaTokenSecurityCustomizer();
        OpenAPI openAPI = new OpenAPI();

        customizer.customize(openAPI);

        Components components = openAPI.getComponents();
        assertThat(components).isNotNull();
        Map<String, SecurityScheme> schemes = components.getSecuritySchemes();
        assertThat(schemes).isNotNull().isNotEmpty();

        // 默认 tokenName 为 satoken (或 Sa-Token 动态配置)
        String schemeName = customizer.resolveTokenName();
        assertThat(schemes).containsKey(schemeName);

        SecurityScheme scheme = schemes.get(schemeName);
        assertThat(scheme.getType()).isEqualTo(SecurityScheme.Type.APIKEY);
        assertThat(scheme.getIn()).isEqualTo(SecurityScheme.In.HEADER);
        assertThat(scheme.getName()).isEqualTo(schemeName);

        List<SecurityRequirement> securityList = openAPI.getSecurity();
        assertThat(securityList).isNotNull().hasSize(1);
        assertThat(securityList.get(0)).containsKey(schemeName);
    }

    @Test
    @DisplayName("测试重复调用具备幂等性，不重复添加")
    void testIdempotency() {
        SaTokenSecurityCustomizer customizer = new SaTokenSecurityCustomizer();
        OpenAPI openAPI = new OpenAPI();

        customizer.customize(openAPI);
        customizer.customize(openAPI);

        String schemeName = customizer.resolveTokenName();
        assertThat(openAPI.getComponents().getSecuritySchemes()).hasSize(1);
        assertThat(openAPI.getSecurity()).hasSize(1);
        assertThat(openAPI.getSecurity().get(0)).containsKey(schemeName);
    }

    @Test
    @DisplayName("测试预先已存在 Components 与其他 SecurityScheme 时的保留与追加")
    void testPreExistingComponents() {
        SaTokenSecurityCustomizer customizer = new SaTokenSecurityCustomizer();
        OpenAPI openAPI = new OpenAPI();

        Components existingComponents = new Components();
        existingComponents.addSecuritySchemes("custom-auth", new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer"));
        openAPI.setComponents(existingComponents);

        SecurityRequirement existingReq = new SecurityRequirement().addList("custom-auth");
        openAPI.addSecurityItem(existingReq);

        customizer.customize(openAPI);

        String schemeName = customizer.resolveTokenName();
        assertThat(openAPI.getComponents().getSecuritySchemes()).hasSize(2);
        assertThat(openAPI.getComponents().getSecuritySchemes()).containsKey("custom-auth");
        assertThat(openAPI.getComponents().getSecuritySchemes()).containsKey(schemeName);

        assertThat(openAPI.getSecurity()).hasSize(2);
    }

    @Test
    @DisplayName("测试空安全防御保护 (Null Safety)")
    void testNullSafety() {
        SaTokenSecurityCustomizer customizer = new SaTokenSecurityCustomizer();
        // 传入 null 不抛出异常
        customizer.customize(null);
    }

    @Test
    @DisplayName("测试显式 token-name 与自定义 login-type 多来源 tokenName 解析优先级")
    void testExplicitTokenNameAndCustomLoginTypeResolution() {
        // 1. 显式配置 token-name 最高优先级覆盖
        OpenApiProperties explicitProps = new OpenApiProperties();
        explicitProps.getSatoken().setLoginType("admin");
        explicitProps.getSatoken().setTokenName("X-Explicit-Token");
        SaTokenSecurityCustomizer explicitCustomizer = new SaTokenSecurityCustomizer(explicitProps, new MockEnvironment(), null);
        OpenAPI explicitOpenApi = new OpenAPI();
        explicitCustomizer.customise(explicitOpenApi);
        assertThat(explicitOpenApi.getComponents().getSecuritySchemes()).containsKey("X-Explicit-Token");
        assertThat(explicitOpenApi.getSecurity().get(0)).containsKey("X-Explicit-Token");

        // 2. Spring 容器中存在目标 loginType 的自定义 StpLogic Bean 时优先读取
        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        StpLogic adminLogic = new StpLogic("admin") {
            @Override
            public String splicingKeyTokenName() {
                return "X-Admin-Bean-Token";
            }
        };
        beanFactory.addBean("adminStpLogic", adminLogic);
        OpenApiProperties beanProps = new OpenApiProperties();
        beanProps.getSatoken().setLoginType("admin");
        SaTokenSecurityCustomizer beanCustomizer = new SaTokenSecurityCustomizer(beanProps, new MockEnvironment(), beanFactory);
        assertThat(beanCustomizer.resolveTokenName()).isEqualTo("X-Admin-Bean-Token");

        // 3. SaManager 预注册且带独立 SaTokenConfig 时准确读取其 tokenName
        SaManager.stpLogicMap.remove("admin");
        StpLogic registeredMember = new StpLogic("member");
        registeredMember.setConfig(new SaTokenConfig().setTokenName("X-Member-Token"));
        SaManager.putStpLogic(registeredMember);
        OpenApiProperties memberProps = new OpenApiProperties();
        memberProps.getSatoken().setLoginType("member");
        SaTokenSecurityCustomizer memberCustomizer = new SaTokenSecurityCustomizer(memberProps, new MockEnvironment(), null);
        assertThat(memberCustomizer.resolveTokenName()).isEqualTo("X-Member-Token");

        // 4. 未预注册但存在 ateng-boot-satoken 时委托 LoginHelper.getStpLogic 懒加载
        SaManager.stpLogicMap.remove("member");
        SaManager.setConfig(new SaTokenConfig().setTokenName("satoken"));
        SaTokenSecurityCustomizer lazyCustomizer = new SaTokenSecurityCustomizer(memberProps, new MockEnvironment(), null);
        assertThat(lazyCustomizer.resolveTokenName()).isEqualTo("satoken-member");
    }

    @Test
    @DisplayName("测试兼容旧配置 ateng.boot.satoken.openapi.{enabled, token-name} 且不劫持显式 login-type")
    void testLegacyPropertyFallbackAndOverridePrecedence() {
        // 1. 未显式配 login-type 时兼容回退旧 token-name（含 camelCase 宽松绑定）
        MockEnvironment legacyEnv = new MockEnvironment()
                .withProperty("ateng.boot.satoken.openapi.tokenName", "legacy-sa-token");
        SaTokenSecurityCustomizer legacyCustomizer = new SaTokenSecurityCustomizer(new OpenApiProperties(), legacyEnv, null);
        assertThat(legacyCustomizer.resolveTokenName()).isEqualTo("legacy-sa-token");

        // 2. 一旦显式配了 login-type=admin，旧配置 token-name 不应劫持 admin 体系的真实请求头
        StpLogic adminLogic = new StpLogic("admin");
        adminLogic.setConfig(new SaTokenConfig().setTokenName("X-Admin-Real"));
        SaManager.putStpLogic(adminLogic);
        OpenApiProperties adminProps = new OpenApiProperties();
        adminProps.getSatoken().setLoginType("admin");
        SaTokenSecurityCustomizer adminCustomizer = new SaTokenSecurityCustomizer(adminProps, legacyEnv, null);
        assertThat(adminCustomizer.resolveTokenName()).isEqualTo("X-Admin-Real");

        // 3. 旧配置 enabled=false 关闭锁头；新配置显式 enabled=true 覆盖旧配置
        MockEnvironment legacyDisabledEnv = new MockEnvironment()
                .withProperty("ateng.boot.satoken.openapi.enabled", "false");
        SaTokenSecurityCustomizer disabledCustomizer = new SaTokenSecurityCustomizer(new OpenApiProperties(), legacyDisabledEnv, null);
        OpenAPI skippedApi = new OpenAPI();
        disabledCustomizer.customise(skippedApi);
        assertThat(skippedApi.getComponents()).isNull();
        assertThat(skippedApi.getSecurity()).isNull();

        MockEnvironment explicitOverrideEnv = new MockEnvironment()
                .withProperty("ateng.boot.satoken.openapi.enabled", "false")
                .withProperty("ateng.boot.openapi.satoken.enabled", "true");
        SaTokenSecurityCustomizer overrideCustomizer = new SaTokenSecurityCustomizer(new OpenApiProperties(), explicitOverrideEnv, null);
        OpenAPI activeApi = new OpenAPI();
        overrideCustomizer.customise(activeApi);
        assertThat(activeApi.getComponents().getSecuritySchemes()).containsKey(StpUtil.getTokenName());
    }

    @Test
    @DisplayName("测试纯 sa-token 环境下（无 ateng-boot-satoken）未注册 loginType 安全降级而不污染 SaManager")
    void testPureSaTokenUnregisteredLoginTypeDegradesGracefully() {
        ClassLoader withoutAtengSaToken = new FilteredClassLoader(
                candidate -> candidate.startsWith("io.github.atengk.boot.satoken."));
        ClassLoader originalCl = Thread.currentThread().getContextClassLoader();
        try {
            Thread.currentThread().setContextClassLoader(withoutAtengSaToken);
            SaManager.setConfig(new SaTokenConfig().setTokenName("global-sa"));
            OpenApiProperties props = new OpenApiProperties();
            props.getSatoken().setLoginType("unregistered");

            SaTokenSecurityCustomizer customizer = new SaTokenSecurityCustomizer(props, new MockEnvironment(), null);
            assertThat(customizer.resolveTokenName()).isEqualTo("global-sa");
            assertThat(SaManager.stpLogicMap).doesNotContainKey("unregistered");
        } finally {
            Thread.currentThread().setContextClassLoader(originalCl);
        }
    }
}
