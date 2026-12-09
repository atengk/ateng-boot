package io.github.atengk.boot.sample.web;

import io.github.atengk.boot.web.ready.ProductionSanityChecker;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.core.env.Environment;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Web 场景工程生产环境 Profile 安全防呆端到端集成测试
 *
 * @author Ateng
 * @since 2026-10-30
 */
@SpringBootTest(properties = "spring.profiles.active=prod")
@DisplayName("Web 场景工程 prod Profile 安全防呆端到端实测")
class WebProductionSanitySampleTest {

    @Autowired
    private ProductionSanityChecker sanityChecker;

    @Autowired
    private Environment environment;

    @Autowired
    private ApplicationContext applicationContext;

    @Test
    @DisplayName("全真验证：在 prod Profile 下 ProductionSanityChecker 成功探测到在线文档并触发安全警示")
    void shouldTriggerSanityWarningsInProdProfile() {
        assertThat(sanityChecker).isNotNull();
        assertThat(sanityChecker.isProductionProfile(environment)).isTrue();

        List<String> warnings = sanityChecker.checkSanity(environment, applicationContext);
        assertThat(warnings).isNotEmpty();
        assertThat(warnings).anyMatch(w -> w.contains("[SECURITY-WARN]") && w.contains("Swagger/OpenAPI"));
    }

    @Test
    @DisplayName("全真验证：在 prod Profile 下拦截邮件沙箱/仅日志告警，并豁免纯 DB 短信通道注册表")
    void shouldCheckMailSandboxAndPureDbSmsInProdProfile() throws Exception {
        org.springframework.mock.env.MockEnvironment mailEnv = new org.springframework.mock.env.MockEnvironment()
                .withProperty("spring.profiles.active", "prod")
                .withProperty("ateng.boot.mail.sandbox.enabled", "true")
                .withProperty("ateng.boot.mail.sandbox.log-only", "true")
                .withProperty("ateng.boot.sms.default-channel", "mock")
                .withProperty("ateng.boot.sms.sandbox.enabled", "false")
                .withProperty("ateng.boot.sms.sandbox.log-only", "false")
                .withProperty("ateng.boot.sms.allow-mock-in-prod", "false");
        List<String> mailWarnings = sanityChecker.checkSanity(mailEnv, applicationContext);
        assertThat(mailWarnings).anyMatch(w -> w.contains("ateng.boot.mail.sandbox.enabled") && w.contains("安全沙箱"));
        assertThat(mailWarnings).anyMatch(w -> w.contains("ateng.boot.mail.sandbox.log-only") && w.contains("log-only"));

        Class<?> smsProviderType = new net.bytebuddy.ByteBuddy()
                .makeInterface()
                .name("io.github.atengk.boot.sms.registry.SmsChannelProvider")
                .make()
                .load(getClass().getClassLoader(), net.bytebuddy.dynamic.loading.ClassLoadingStrategy.Default.CHILD_FIRST)
                .getLoaded();
        Object proxyProvider = java.lang.reflect.Proxy.newProxyInstance(
                smsProviderType.getClassLoader(),
                new Class<?>[]{smsProviderType},
                (proxy, method, args) -> null
        );
        ClassLoader originalCl = Thread.currentThread().getContextClassLoader();
        try (org.springframework.context.support.GenericApplicationContext smsCtx =
                     new org.springframework.context.support.GenericApplicationContext()) {
            smsCtx.getBeanFactory().registerSingleton("smsChannelProvider", proxyProvider);
            smsCtx.refresh();
            Thread.currentThread().setContextClassLoader(smsProviderType.getClassLoader());
            List<String> smsWarnings = sanityChecker.checkSanity(mailEnv, smsCtx);
            assertThat(smsWarnings).noneMatch(w -> w.contains("ateng.boot.sms.default-channel"));
            assertThat(smsWarnings).anyMatch(w -> w.contains("ateng.boot.mail.sandbox.enabled"));
        } finally {
            Thread.currentThread().setContextClassLoader(originalCl);
        }
    }
}
