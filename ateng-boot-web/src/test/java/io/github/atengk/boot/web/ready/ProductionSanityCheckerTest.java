package io.github.atengk.boot.web.ready;

import io.github.atengk.boot.web.properties.WebProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 生产环境安全防呆自检测试
 *
 * @author Ateng
 * @since 2026-10-30
 */
@DisplayName("生产环境安全防呆自检测试")
class ProductionSanityCheckerTest {

    @Test
    @DisplayName("非生产 Profile 下不触发任何安全警示")
    void shouldNotWarnInNonProdProfile() {
        WebProperties properties = new WebProperties();
        ProductionSanityChecker checker = new ProductionSanityChecker(properties);

        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("dev", "local");

        List<String> warnings = checker.checkSanity(env, null);
        assertThat(warnings).isEmpty();
    }

    @Test
    @DisplayName("生产 Profile 下当 PayloadLog 开启时输出警告")
    void shouldWarnWhenPayloadLogEnabledInProd() {
        WebProperties properties = new WebProperties();
        properties.getPayloadLog().setEnabled(true);
        ProductionSanityChecker checker = new ProductionSanityChecker(properties);

        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("prod");

        List<String> warnings = checker.checkSanity(env, null);
        assertThat(warnings).anyMatch(w -> w.contains("[SECURITY-WARN]") && w.contains("HTTP Payload"));
    }

    @Test
    @DisplayName("生产 Profile 下当 H2 控制台开启时输出警告")
    void shouldWarnWhenH2ConsoleEnabledInProd() {
        WebProperties properties = new WebProperties();
        ProductionSanityChecker checker = new ProductionSanityChecker(properties);

        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("production");
        env.setProperty("spring.h2.console.enabled", "true");

        List<String> warnings = checker.checkSanity(env, null);
        assertThat(warnings).anyMatch(w -> w.contains("[SECURITY-WARN]") && w.contains("H2"));
    }

    @Test
    @DisplayName("生产 Profile 下当 Knife4j 开启时输出警告")
    void shouldWarnWhenKnife4jEnabledInProd() {
        WebProperties properties = new WebProperties();
        ProductionSanityChecker checker = new ProductionSanityChecker(properties);

        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("prod-beijing");
        env.setProperty("knife4j.enable", "true");

        List<String> warnings = checker.checkSanity(env, null);
        assertThat(warnings).anyMatch(w -> w.contains("[SECURITY-WARN]") && w.contains("Knife4j"));
    }

    @Test
    @DisplayName("生产 Profile 下当 SpringDoc 存在且启用时输出警告")
    void shouldWarnWhenSpringDocEnabledInProd() {
        WebProperties properties = new WebProperties();
        ProductionSanityChecker checker = new ProductionSanityChecker(properties);

        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("prod");
        env.setProperty("springdoc.api-docs.enabled", "true");

        List<String> warnings = checker.checkSanity(env, null);
        assertThat(warnings).anyMatch(w -> w.contains("[SECURITY-WARN]") && w.contains("Swagger/OpenAPI"));
    }

    @Test
    @DisplayName("isProductionProfile: 正确判定多种生产 Profile 别名")
    void shouldCorrectlyIdentifyProdProfiles() {
        WebProperties properties = new WebProperties();
        ProductionSanityChecker checker = new ProductionSanityChecker(properties);

        MockEnvironment env1 = new MockEnvironment();
        env1.setActiveProfiles("prod");
        assertThat(checker.isProductionProfile(env1)).isTrue();

        MockEnvironment env2 = new MockEnvironment();
        env2.setActiveProfiles("production");
        assertThat(checker.isProductionProfile(env2)).isTrue();

        MockEnvironment env3 = new MockEnvironment();
        env3.setActiveProfiles("prod_k8s");
        assertThat(checker.isProductionProfile(env3)).isTrue();

        MockEnvironment env4 = new MockEnvironment();
        env4.setActiveProfiles("test", "uat");
        assertThat(checker.isProductionProfile(env4)).isFalse();

        MockEnvironment env5 = new MockEnvironment();
        assertThat(checker.isProductionProfile(env5)).isFalse();
    }

    @Test
    @DisplayName("生产 Profile 下当 SMS 默认渠道为 mock 或开启 sandbox 时输出安全警告")
    void shouldWarnWhenSmsMockOrSandboxEnabledInProd() {
        WebProperties properties = new WebProperties();
        ProductionSanityChecker checker = new ProductionSanityChecker(properties);

        MockEnvironment mockChannelEnv = new MockEnvironment();
        mockChannelEnv.setActiveProfiles("prod");
        mockChannelEnv.setProperty("ateng.boot.sms.default-channel", "mock");
        List<String> mockWarnings = checker.checkSanity(mockChannelEnv, null);
        assertThat(mockWarnings).anyMatch(w -> w.contains("[SECURITY-WARN]") && w.contains("ateng.boot.sms.default-channel"));

        MockEnvironment sandboxEnv = new MockEnvironment();
        sandboxEnv.setActiveProfiles("prod");
        sandboxEnv.setProperty("ateng.boot.sms.default-channel", "aliyun");
        sandboxEnv.setProperty("ateng.boot.sms.sandbox.enabled", "true");
        List<String> sandboxWarnings = checker.checkSanity(sandboxEnv, null);
        assertThat(sandboxWarnings).anyMatch(w -> w.contains("[SECURITY-WARN]") && w.contains("ateng.boot.sms.sandbox.enabled"));

        MockEnvironment safeProdEnv = new MockEnvironment();
        safeProdEnv.setActiveProfiles("prod");
        safeProdEnv.setProperty("ateng.boot.sms.default-channel", "aliyun");
        safeProdEnv.setProperty("ateng.boot.sms.sandbox.enabled", "false");
        List<String> safeWarnings = checker.checkSanity(safeProdEnv, null);
        assertThat(safeWarnings).noneMatch(w -> w.contains("ateng.boot.sms"));

        MockEnvironment providerCodeMockEnv = new MockEnvironment();
        providerCodeMockEnv.setActiveProfiles("prod");
        providerCodeMockEnv.setProperty("ateng.boot.sms.default-channel", "primary");
        providerCodeMockEnv.setProperty("ateng.boot.sms.channels.primary.provider-code", "mock");
        assertThat(checker.checkSanity(providerCodeMockEnv, null))
                .anyMatch(w -> w.contains("[SECURITY-WARN]") && w.contains("ateng.boot.sms.default-channel"));

        MockEnvironment lbMockEnv = new MockEnvironment();
        lbMockEnv.setActiveProfiles("prod");
        lbMockEnv.setProperty("ateng.boot.sms.default-channel", "load-balance");
        lbMockEnv.setProperty("ateng.boot.sms.channels.m1.supplier", "MOCK");
        assertThat(checker.checkSanity(lbMockEnv, null))
                .anyMatch(w -> w.contains("[SECURITY-WARN]") && w.contains("ateng.boot.sms.default-channel"));
    }

    @Test
    @DisplayName("生产 Profile 下存在动态 SmsChannelProvider 且未开沙箱与 allowMock 时豁免纯 DB 短信默认通道告警")
    void shouldExemptPureDbDynamicSmsWhenProviderBeanPresentAndSafe() {
        WebProperties properties = new WebProperties();
        ProductionSanityChecker checker = new ProductionSanityChecker(properties);

        Class<?> providerInterface = new net.bytebuddy.ByteBuddy()
                .makeInterface()
                .name("io.github.atengk.boot.sms.registry.SmsChannelProvider")
                .make()
                .load(getClass().getClassLoader(), net.bytebuddy.dynamic.loading.ClassLoadingStrategy.Default.CHILD_FIRST)
                .getLoaded();
        Object providerStub = java.lang.reflect.Proxy.newProxyInstance(
                providerInterface.getClassLoader(),
                new Class<?>[]{providerInterface},
                (proxy, method, args) -> null
        );

        org.springframework.context.support.GenericApplicationContext context =
                new org.springframework.context.support.GenericApplicationContext();
        context.setClassLoader(providerInterface.getClassLoader());
        context.getBeanFactory().registerSingleton("smsChannelProvider", providerStub);
        context.refresh();

        // 1. 纯 DB 模式（未配 default-channel 默认为 mock，且无静态 mock 通道、未开沙箱与 allowMock）：应豁免
        MockEnvironment pureDbEnv = new MockEnvironment();
        pureDbEnv.setActiveProfiles("prod");
        pureDbEnv.setProperty("ateng.boot.sms.enabled", "true");
        assertThat(checker.checkSanity(pureDbEnv, context))
                .noneMatch(w -> w.contains("ateng.boot.sms"));

        // 2. load-balance + 纯 DB（无静态通道）：应豁免
        MockEnvironment lbDynamicEnv = new MockEnvironment();
        lbDynamicEnv.setActiveProfiles("prod");
        lbDynamicEnv.setProperty("ateng.boot.sms.default-channel", "load-balance");
        assertThat(checker.checkSanity(lbDynamicEnv, context))
                .noneMatch(w -> w.contains("ateng.boot.sms"));

        // 3. 即使有 SmsChannelProvider，但显式配置了静态 mock 通道：仍告警
        MockEnvironment explicitStaticMockEnv = new MockEnvironment();
        explicitStaticMockEnv.setActiveProfiles("prod");
        explicitStaticMockEnv.setProperty("ateng.boot.sms.channels.mock.supplier", "mock");
        assertThat(checker.checkSanity(explicitStaticMockEnv, context))
                .anyMatch(w -> w.contains("[SECURITY-WARN]") && w.contains("ateng.boot.sms.default-channel"));

        // 4. 有 SmsChannelProvider 但开启了 sandbox.enabled / sandbox.log-only / allow-mock-in-prod：不豁免且明确告警
        MockEnvironment sandboxEnv = new MockEnvironment();
        sandboxEnv.setActiveProfiles("prod");
        sandboxEnv.setProperty("ateng.boot.sms.sandbox.enabled", "true");
        assertThat(checker.checkSanity(sandboxEnv, context))
                .anyMatch(w -> w.contains("[SECURITY-WARN]") && w.contains("ateng.boot.sms.sandbox.enabled"));

        MockEnvironment logOnlyEnv = new MockEnvironment();
        logOnlyEnv.setActiveProfiles("prod");
        logOnlyEnv.setProperty("ateng.boot.sms.sandbox.log-only", "true");
        assertThat(checker.checkSanity(logOnlyEnv, context))
                .anyMatch(w -> w.contains("[SECURITY-WARN]") && w.contains("ateng.boot.sms.sandbox.log-only"));

        MockEnvironment allowMockEnv = new MockEnvironment();
        allowMockEnv.setActiveProfiles("prod");
        allowMockEnv.setProperty("ateng.boot.sms.default-channel", "aliyun");
        allowMockEnv.setProperty("ateng.boot.sms.allow-mock-in-prod", "true");
        assertThat(checker.checkSanity(allowMockEnv, context))
                .anyMatch(w -> w.contains("[SECURITY-WARN]") && w.contains("ateng.boot.sms.allow-mock-in-prod"));

        context.close();
    }

    @Test
    @DisplayName("生产 Profile 下当 Mail 开启 sandbox.enabled 或 sandbox.log-only 时输出安全警告")
    void shouldWarnWhenMailSandboxOrLogOnlyEnabledInProd() {
        WebProperties properties = new WebProperties();
        ProductionSanityChecker checker = new ProductionSanityChecker(properties);

        MockEnvironment sandboxEnabledEnv = new MockEnvironment();
        sandboxEnabledEnv.setActiveProfiles("prod");
        sandboxEnabledEnv.setProperty("ateng.boot.mail.sandbox.enabled", "true");
        assertThat(checker.checkSanity(sandboxEnabledEnv, null))
                .anyMatch(w -> w.contains("[SECURITY-WARN]") && w.contains("ateng.boot.mail.sandbox.enabled"));

        MockEnvironment logOnlyEnv = new MockEnvironment();
        logOnlyEnv.setActiveProfiles("prod");
        logOnlyEnv.setProperty("ateng.boot.mail.sandbox.log-only", "true");
        assertThat(checker.checkSanity(logOnlyEnv, null))
                .anyMatch(w -> w.contains("[SECURITY-WARN]") && w.contains("ateng.boot.mail.sandbox.log-only"));

        MockEnvironment disabledMailEnv = new MockEnvironment();
        disabledMailEnv.setActiveProfiles("prod");
        disabledMailEnv.setProperty("ateng.boot.mail.enabled", "false");
        disabledMailEnv.setProperty("ateng.boot.mail.sandbox.enabled", "true");
        disabledMailEnv.setProperty("ateng.boot.mail.sandbox.log-only", "true");
        assertThat(checker.checkSanity(disabledMailEnv, null))
                .noneMatch(w -> w.contains("ateng.boot.mail"));

        MockEnvironment safeMailEnv = new MockEnvironment();
        safeMailEnv.setActiveProfiles("prod");
        safeMailEnv.setProperty("ateng.boot.mail.sandbox.enabled", "false");
        safeMailEnv.setProperty("ateng.boot.mail.sandbox.log-only", "false");
        assertThat(checker.checkSanity(safeMailEnv, null))
                .noneMatch(w -> w.contains("ateng.boot.mail"));
    }
}
