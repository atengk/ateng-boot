package io.github.atengk.boot.job.xxl.autoconfigure;

import com.xxl.job.core.executor.impl.XxlJobSpringExecutor;
import io.github.atengk.boot.job.xxl.actuator.XxlJobEndpoint;
import io.github.atengk.boot.job.xxl.actuator.XxlJobHealthIndicator;
import io.github.atengk.boot.job.xxl.aspect.XxlJobContextAspect;
import io.github.atengk.boot.job.xxl.executor.AtengXxlJobSpringExecutor;
import io.github.atengk.boot.job.xxl.governor.JobRuntimeGovernor;
import io.github.atengk.boot.job.xxl.logback.XxlJobLogbackAppenderRegistrar;
import io.github.atengk.boot.job.xxl.metrics.XxlJobMetricsBinder;
import io.github.atengk.boot.job.xxl.properties.XxlJobProperties;
import io.github.atengk.boot.job.xxl.template.TenantJobTemplate;
import io.github.atengk.boot.job.xxl.watchdog.LocalWatchdog;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * XXL-Job 自动装配防御性与条件装配单测
 *
 * @author Ateng
 * @since 2026-10-31
 */
class AtengXxlJobAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AtengXxlJobAutoConfiguration.class));

    @Test
    @DisplayName("零配置引入 Starter 时全量自动装配静默旁路，不挂载任何执行器、探针、日志镜像与运维端点")
    void testZeroConfigFullBypass() {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(AtengXxlJobAutoConfiguration.class);
            assertThat(context).doesNotHaveBean(XxlJobProperties.class);
            assertThat(context).doesNotHaveBean(XxlJobSpringExecutor.class);
            assertThat(context).doesNotHaveBean(XxlJobLogbackAppenderRegistrar.class);
            assertThat(context).doesNotHaveBean(XxlJobHealthIndicator.class);
            assertThat(context).doesNotHaveBean(XxlJobEndpoint.class);
            assertThat(context).doesNotHaveBean(XxlJobContextAspect.class);
        });
    }

    @Test
    @DisplayName("显式启用 enabled=true 但未配置 admin-addresses 时：本地切面/模板就绪，远程执行器/日志镜像/探针/端点统一旁路")
    void testDefaultBypassWhenAdminAddressesMissing() {
        contextRunner
                .withPropertyValues("ateng.boot.job.xxl.enabled=true")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(XxlJobProperties.class);

                    XxlJobProperties properties = context.getBean(XxlJobProperties.class);
                    assertThat(properties.isEnabled()).isTrue();
                    assertThat(properties.getAppname()).isEqualTo("xxl-job-executor-ateng");
                    assertThat(properties.getPort()).isEqualTo(9999);
                    assertThat(properties.getLogRetentionDays()).isEqualTo(30);
                    assertThat(properties.getTimeout()).isEqualTo(Duration.ofSeconds(30));

                    // 未配置 admin-addresses 时，依赖远程执行器的组件统一平滑旁路退让
                    assertThat(context).doesNotHaveBean(XxlJobSpringExecutor.class);
                    assertThat(context).doesNotHaveBean(XxlJobLogbackAppenderRegistrar.class);
                    assertThat(context).doesNotHaveBean(XxlJobHealthIndicator.class);
                    assertThat(context).doesNotHaveBean(XxlJobEndpoint.class);

                    // 本地纯内存切面与模板能力正常装配
                    assertThat(context).hasSingleBean(LocalWatchdog.class);
                    assertThat(context).hasSingleBean(XxlJobContextAspect.class);
                    assertThat(context).hasSingleBean(JobRuntimeGovernor.class);
                    assertThat(context).hasSingleBean(TenantJobTemplate.class);
                });
    }

    @Test
    @DisplayName("测试按需关闭日志镜像、四维上下文切面与运维端点开关")
    void testDisableLogMirrorAndContextAspect() {
        contextRunner
                .withPropertyValues(
                        "ateng.boot.job.xxl.admin-addresses=http://127.0.0.1:8080/xxl-job-admin",
                        "ateng.boot.job.xxl.log-mirror-enabled=false",
                        "ateng.boot.job.xxl.context-aspect-enabled=false",
                        "ateng.boot.job.xxl.endpoint-enabled=false"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(XxlJobLogbackAppenderRegistrar.class);
                    assertThat(context).doesNotHaveBean(XxlJobContextAspect.class);
                    assertThat(context).doesNotHaveBean(XxlJobEndpoint.class);
                    assertThat(context).hasSingleBean(XxlJobHealthIndicator.class);
                });
    }

    @Test
    @DisplayName("测试显式配置 enabled=false 时：即使存在 admin-addresses 仍彻底禁用全部装配")
    void testDisabledProperty() {
        contextRunner
                .withPropertyValues("ateng.boot.job.xxl.enabled=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(XxlJobProperties.class);
                    assertThat(context).doesNotHaveBean(XxlJobSpringExecutor.class);
                });

        contextRunner
                .withPropertyValues(
                        "ateng.boot.job.xxl.enabled=false",
                        "ateng.boot.job.xxl.admin-addresses=http://127.0.0.1:8080/xxl-job-admin"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(AtengXxlJobAutoConfiguration.class);
                    assertThat(context).doesNotHaveBean(XxlJobProperties.class);
                    assertThat(context).doesNotHaveBean(XxlJobSpringExecutor.class);
                    assertThat(context).doesNotHaveBean(XxlJobContextAspect.class);
                    assertThat(context).doesNotHaveBean(XxlJobHealthIndicator.class);
                    assertThat(context).doesNotHaveBean(XxlJobEndpoint.class);
                });
    }

    @Test
    @DisplayName("仅配置 appname（无 admin-addresses 与 enabled=true）时仍保持零配置静默旁路")
    void testAppnameOnlyStillBypassesWithoutAdminOrEnabled() {
        contextRunner
                .withPropertyValues("ateng.boot.job.xxl.appname=standalone-app")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(AtengXxlJobAutoConfiguration.class);
                    assertThat(context).doesNotHaveBean(XxlJobProperties.class);
                    assertThat(context).doesNotHaveBean(XxlJobSpringExecutor.class);
                    assertThat(context).doesNotHaveBean(XxlJobContextAspect.class);
                    assertThat(context).doesNotHaveBean(XxlJobEndpoint.class);
                });
    }

    @Test
    @DisplayName("测试配置 admin-addresses 时：成功装配 XxlJobSpringExecutor")
    void testAutoConfiguredExecutorWhenConfigured() {
        contextRunner
                .withPropertyValues(
                        "ateng.boot.job.xxl.admin-addresses=http://127.0.0.1:8080/xxl-job-admin",
                        "ateng.boot.job.xxl.appname=order-service-executor",
                        "ateng.boot.job.xxl.access-token=test-token-123",
                        "ateng.boot.job.xxl.port=9998",
                        "ateng.boot.job.xxl.log-retention-days=15",
                        "ateng.boot.job.xxl.timeout=10s"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(XxlJobSpringExecutor.class);
                    assertThat(context).hasSingleBean(XxlJobHealthIndicator.class);
                    assertThat(context).hasSingleBean(XxlJobEndpoint.class);
                    assertThat(context).hasSingleBean(XxlJobLogbackAppenderRegistrar.class);

                    XxlJobSpringExecutor executor = context.getBean(XxlJobSpringExecutor.class);
                    assertThat(executor).isInstanceOf(AtengXxlJobSpringExecutor.class);
                    assertThat(executor.getAppname()).isEqualTo("order-service-executor");
                    assertThat(executor.getAccessToken()).isEqualTo("test-token-123");
                    assertThat(executor.getPort()).isEqualTo(9998);
                });
    }

    @Test
    @DisplayName("测试配置 admin-addresses 但未配置 access-token 时：Token 保持为 null，不私自硬编码默认值")
    void testExecutorWithoutAccessTokenLeavesTokenNull() {
        contextRunner
                .withPropertyValues(
                        "ateng.boot.job.xxl.admin-addresses=http://127.0.0.1:8080/xxl-job-admin"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(XxlJobSpringExecutor.class);
                    XxlJobSpringExecutor executor = context.getBean(XxlJobSpringExecutor.class);
                    assertThat(executor.getAccessToken()).isNull();
                    assertThat(executor.getGlueEnabled()).isFalse();
                    assertThat(context).hasSingleBean(TenantJobTemplate.class);
                });

        contextRunner
                .withPropertyValues(
                        "ateng.boot.job.xxl.admin-addresses=http://127.0.0.1:8080/xxl-job-admin",
                        "ateng.boot.job.xxl.glue-enabled=true"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    XxlJobSpringExecutor executor = context.getBean(XxlJobSpringExecutor.class);
                    assertThat(executor.getGlueEnabled()).isTrue();
                });
    }

    @Test
    @DisplayName("测试开启 require-access-token=true 但未配置令牌时：容器启动快速失败拦截")
    void testRequireAccessTokenFailFast() {
        contextRunner
                .withPropertyValues(
                        "ateng.boot.job.xxl.admin-addresses=http://127.0.0.1:8080/xxl-job-admin",
                        "ateng.boot.job.xxl.require-access-token=true"
                )
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalArgumentException.class)
                            .hasRootCauseMessage("XXL-Job 启用了强制安全令牌校验 (requireAccessToken=true)，但未配置有效 AccessToken ('ateng.boot.job.xxl.access-token')！");
                });
    }

    @Test
    @DisplayName("测试用户自定义 @Bean 时：@ConditionalOnMissingBean 生效并由用户完全接管")
    void testCustomBeanTakesPrecedence() {
        contextRunner
                .withUserConfiguration(CustomExecutorConfiguration.class)
                .withPropertyValues("ateng.boot.job.xxl.admin-addresses=http://127.0.0.1:8080/xxl-job-admin")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(XxlJobSpringExecutor.class);
                    assertThat(context).hasSingleBean(XxlJobHealthIndicator.class);
                    assertThat(context).hasSingleBean(XxlJobEndpoint.class);
                    assertThat(context).hasSingleBean(XxlJobLogbackAppenderRegistrar.class);

                    XxlJobSpringExecutor executor = context.getBean(XxlJobSpringExecutor.class);
                    assertThat(executor.getAppname()).isEqualTo("custom-user-executor");
                });
    }

    @Configuration(proxyBeanMethods = false)
    static class CustomExecutorConfiguration {
        @Bean
        public XxlJobSpringExecutor customXxlJobExecutor() {
            XxlJobSpringExecutor executor = new XxlJobSpringExecutor();
            executor.setAppname("custom-user-executor");
            executor.setAdminAddresses("http://127.0.0.1:8080/custom");
            executor.setAccessToken("custom-token");
            executor.setLogPath(System.getProperty("java.io.tmpdir"));
            return executor;
        }
    }

}
