package io.github.atengk.boot.core.autoconfigure;

import io.github.atengk.boot.core.context.MessageContextPropagator;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.diagnostic.SlowBeanDiagnosticPostProcessor;
import io.github.atengk.boot.core.enums.AsyncExecutionMode;
import io.github.atengk.boot.core.env.LoggingEnvironmentPostProcessor;
import io.github.atengk.boot.core.properties.AsyncPoolProperties;
import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.core.util.SpringUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledForJreRange;
import org.junit.jupiter.api.condition.JRE;
import org.slf4j.MDC;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 动态多业务池注册、受管定时调度器上下文透传、日志容量归一化与慢 Bean 诊断生命周期测试
 *
 * @author Ateng
 * @since 2026-12-25
 */
@DisplayName("自动装配、动态异步池、受管定时调度与运维治理加固测试")
class DynamicAsyncPoolRegistrarTest {

    private final ApplicationContextRunner asyncRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AtengAsyncAutoConfiguration.class, AtengCoreAutoConfiguration.class));

    @AfterEach
    void tearDown() {
        MDC.clear();
        UserContextHolder.clear();
        TenantContextHolder.clear();
        MessageContextPropagator.setAllowInboundIgnoreTenant(false);
        IdUtil.resetSnowflake();
        SpringUtil.clear();
        SlowBeanDiagnosticPostProcessor.clearSlowBeans();
    }

    @Test
    @DisplayName("DynamicAsyncPoolRegistrar 动态注册多个命名业务池与别名，并支持 ateng.boot.core.context.allow-inbound-ignore-tenant 绑定与卸载复位")
    void shouldRegisterNamedPoolsAndBindContextPolicyLifecycle() {
        assertThat(MessageContextPropagator.isAllowInboundIgnoreTenant()).isFalse();

        asyncRunner
                .withPropertyValues(
                        "ateng.boot.async.pools.billing.core-pool-size=2",
                        "ateng.boot.async.pools.billing.max-pool-size=4",
                        "ateng.boot.async.pools.billing.mode=PLATFORM",
                        "ateng.boot.async.pools.notify.core-pool-size=1",
                        "ateng.boot.async.pools.notify.max-pool-size=2",
                        "ateng.boot.async.pools.notify.mode=PLATFORM",
                        "ateng.boot.core.context.allow-inbound-ignore-tenant=true"
                )
                .run(context -> {
                    assertThat(context.containsBean("billingTaskExecutor")).isTrue();
                    assertThat(context.containsBean("billing")).isTrue();
                    assertThat(context.containsBean("notifyTaskExecutor")).isTrue();
                    assertThat(context.containsBean("notify")).isTrue();
                    assertThat(context.getBean("billing")).isSameAs(context.getBean("billingTaskExecutor"));
                    assertThat(context.getBean("billingTaskExecutor")).isInstanceOf(ThreadPoolTaskExecutor.class);
                    assertThat(MessageContextPropagator.isAllowInboundIgnoreTenant()).isTrue();
                });

        // 容器销毁后自动对称恢复默认 Fail-Closed 策略
        assertThat(MessageContextPropagator.isAllowInboundIgnoreTenant()).isFalse();
    }

    @Test
    @DisplayName("虚拟线程执行器前置拒绝非法 concurrencyLimit（0 与小于 -1），不依赖 JDK 21 运行时")
    void shouldRejectInvalidVirtualConcurrencyLimit() {
        AsyncPoolProperties zeroLimit = new AsyncPoolProperties();
        zeroLimit.setMode(AsyncExecutionMode.VIRTUAL);
        zeroLimit.setConcurrencyLimit(0);
        assertThatThrownBy(() -> AsyncExecutorFactory.createVirtualExecutor("bad-zero", zeroLimit))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("concurrencyLimit");

        AsyncPoolProperties negativeLimit = new AsyncPoolProperties();
        negativeLimit.setMode(AsyncExecutionMode.VIRTUAL);
        negativeLimit.setConcurrencyLimit(-2);
        assertThatThrownBy(() -> AsyncExecutorFactory.createVirtualExecutor("bad-neg", negativeLimit))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("concurrencyLimit");
    }

    @Test
    @EnabledForJreRange(min = JRE.JAVA_21)
    @DisplayName("JDK 21+ 虚拟线程执行器实时追踪活跃并发计数并在任务结束后归零")
    void shouldTrackVirtualActiveCountOnJdk21() throws Exception {
        AsyncPoolProperties valid = new AsyncPoolProperties();
        valid.setMode(AsyncExecutionMode.VIRTUAL);
        valid.setConcurrencyLimit(4);
        Executor executor = AsyncExecutorFactory.createVirtualExecutor("obs-vt", valid);
        assertThat(executor).isInstanceOf(AsyncExecutorFactory.ObservableVirtualTaskExecutor.class);
        AsyncExecutorFactory.ObservableVirtualTaskExecutor obs = (AsyncExecutorFactory.ObservableVirtualTaskExecutor) executor;

        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(1);
        AtomicInteger observedActive = new AtomicInteger(0);

        obs.execute(() -> {
            observedActive.set(obs.getActiveCount());
            entered.countDown();
            try {
                release.await(3, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            } finally {
                done.countDown();
            }
        });

        assertThat(entered.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(observedActive.get()).isGreaterThanOrEqualTo(1);
        release.countDown();
        assertThat(done.await(3, TimeUnit.SECONDS)).isTrue();
        // 等待 finally 扣减完成
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (obs.getActiveCount() > 0 && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
        assertThat(obs.getActiveCount()).isZero();
    }

    @Test
    @DisplayName("AsyncExecutorFactory.createScheduledExecutor 自动透传提交线程四维上下文并在结束后清理")
    void shouldPropagateContextInManagedScheduledExecutor() throws Exception {
        ThreadPoolTaskScheduler scheduler = AsyncExecutorFactory.createScheduledExecutor("audit-sched", 2, Duration.ofSeconds(2));
        scheduler.initialize();
        try {
            MDC.put("traceId", "sched-trace-777");
            UserContextHolder.set("sched-user-88");
            TenantContextHolder.setTenantId("sched-tenant-99");

            CountDownLatch latch = new CountDownLatch(1);
            AtomicReference<String> observed = new AtomicReference<>();
            scheduler.schedule(() -> {
                observed.set(MDC.get("traceId") + "|" + UserContextHolder.get() + "|" + TenantContextHolder.getTenantId());
                latch.countDown();
            }, java.time.Instant.now().plusMillis(20));

            // 提交后立即清理主线程，验证调度器捕获的是提交瞬间快照
            MDC.clear();
            UserContextHolder.clear();
            TenantContextHolder.clear();

            assertThat(latch.await(3, TimeUnit.SECONDS)).isTrue();
            assertThat(observed.get()).isEqualTo("sched-trace-777|sched-user-88|sched-tenant-99");
        } finally {
            scheduler.shutdown();
        }
    }

    @Test
    @DisplayName("LoggingEnvironmentPostProcessor 支持 DataSize 单位 B/TB 归一化、80/20 双文件容量拆分与 appName 路径净化")
    void shouldNormalizeDataSizeAndSanitizeAppNameInLoggingPostProcessor() {
        MockEnvironment env = new MockEnvironment();
        env.setProperty("spring.application.name", "../../evil/order:svc");
        env.setProperty("ateng.boot.core.logging.file.enabled", "true");
        env.setProperty("ateng.boot.core.logging.file.max-file-size", "512KB");
        env.setProperty("ateng.boot.core.logging.file.total-size-cap", "1TB");

        LoggingEnvironmentPostProcessor processor = new LoggingEnvironmentPostProcessor();
        processor.postProcessEnvironment(env, new SpringApplication());

        assertThat(env.getProperty("ATENG_LOG_APP_NAME")).doesNotContain("..").doesNotContain("/").doesNotContain(":");
        assertThat(env.getProperty("ATENG_LOG_MAX_FILE_SIZE")).isEqualTo("512KB");
        // 1TB 换算为 1024GB（Logback 不识别 TB/单 B 后缀），80/20 拆分后总容量精确等于 1TB 且无非法单位
        assertThat(env.getProperty("ATENG_LOG_TOTAL_SIZE_CAP")).isEqualTo("1024GB");
        String infoCap = env.getProperty("ATENG_LOG_INFO_TOTAL_SIZE_CAP");
        String errorCap = env.getProperty("ATENG_LOG_ERROR_TOTAL_SIZE_CAP");
        assertThat(infoCap).isNotBlank().doesNotEndWith("TB").matches("^\\d+(KB|MB|GB)?$");
        assertThat(errorCap).isNotBlank().doesNotEndWith("TB").matches("^\\d+(KB|MB|GB)?$");
        assertThat(Long.parseLong(infoCap) + Long.parseLong(errorCap)).isEqualTo(1024L * 1024L * 1024L * 1024L);
    }

    @Test
    @DisplayName("SlowBeanDiagnosticPostProcessor 在 ApplicationReadyEvent 后自动停止追踪，杜绝运行期动态 Prototype Bean 污染诊断表")
    void shouldStopTrackingAfterApplicationReadyEvent() {
        SlowBeanDiagnosticPostProcessor processor = new SlowBeanDiagnosticPostProcessor(Duration.ofMillis(1));
        Object startupBean = new Object();
        processor.postProcessBeforeInitialization(startupBean, "startupSlowBean");
        try {
            Thread.sleep(5);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        processor.postProcessAfterInitialization(startupBean, "startupSlowBean");
        int countAfterStartup = processor.getRecordedSlowBeans().size();
        assertThat(countAfterStartup).isEqualTo(1);

        // 模拟应用进入就绪态
        processor.onApplicationEvent(new ApplicationReadyEvent(new SpringApplication(), new String[0], null, Duration.ofMillis(100)));

        Object runtimePrototype = new Object();
        processor.postProcessBeforeInitialization(runtimePrototype, "runtimePrototypeBean");
        try {
            Thread.sleep(5);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        processor.postProcessAfterInitialization(runtimePrototype, "runtimePrototypeBean");
        assertThat(processor.getRecordedSlowBeans()).hasSize(countAfterStartup);
    }
}
