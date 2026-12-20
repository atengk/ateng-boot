package io.github.atengk.boot.job.xxl.actuator;

import com.xxl.job.core.context.XxlJobHelper;
import com.xxl.job.core.handler.annotation.XxlJob;
import io.github.atengk.boot.core.concurrent.NamedThreadFactory;
import io.github.atengk.boot.job.xxl.helper.XxlJobTestHelper;
import io.github.atengk.boot.job.xxl.helper.XxlJobTestHelper.XxlJobTestResult;
import io.github.atengk.boot.job.xxl.metrics.XxlJobMetricsBinder;
import io.github.atengk.boot.job.xxl.properties.XxlJobProperties;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.Status;
import org.springframework.context.support.GenericApplicationContext;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * XXL-Job Actuator 健康探针、Micrometer 度量与本地脱网测试门面单元测试
 *
 * @author Ateng
 * @since 2026-10-31
 */
class XxlJobActuatorAndMetricsTest {

    @Test
    @DisplayName("测试健康探针：显式禁用时报告 DISABLED")
    void testHealthIndicatorDisabled() {
        XxlJobProperties properties = new XxlJobProperties();
        properties.setEnabled(false);

        XxlJobHealthIndicator indicator = new XxlJobHealthIndicator(properties, null);
        Health health = indicator.health();

        assertEquals(Status.UP, health.getStatus());
        assertEquals("DISABLED", health.getDetails().get("status"));
    }

    @Test
    @DisplayName("测试健康探针：未配置调度中心地址时报告 UP(BYPASSED) 静默旁路防容器打挂")
    void testHealthIndicatorBypassed() {
        XxlJobProperties properties = new XxlJobProperties();
        properties.setEnabled(true);
        properties.setAdminAddresses("");

        XxlJobHealthIndicator indicator = new XxlJobHealthIndicator(properties, null);
        Health health = indicator.health();

        assertEquals(Status.UP, health.getStatus());
        assertEquals("BYPASSED", health.getDetails().get("status"));
    }

    @Test
    @DisplayName("测试健康探针：配置了地址但执行器未就绪时报告 NOT_INITIALIZED")
    void testHealthIndicatorNotInitialized() {
        XxlJobProperties properties = new XxlJobProperties();
        properties.setEnabled(true);
        properties.setAdminAddresses("http://127.0.0.1:8080/xxl-job-admin");

        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        XxlJobHealthIndicator indicator = new XxlJobHealthIndicator(properties, beanFactory.getBeanProvider(com.xxl.job.core.executor.impl.XxlJobSpringExecutor.class));
        Health health = indicator.health();

        assertEquals(Status.DOWN, health.getStatus());
        assertEquals("NOT_INITIALIZED", health.getDetails().get("status"));
    }

    @Test
    @DisplayName("测试 Micrometer 监控指标采集与百分位数分布")
    void testMetricsBinderRecordExecution() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        XxlJobMetricsBinder binder = new XxlJobMetricsBinder();
        binder.bindTo(registry);

        binder.recordExecution("demoJob", XxlJobMetricsBinder.STATUS_SUCCESS, "tenant-100", Duration.ofMillis(120));
        binder.recordExecution("demoJob", XxlJobMetricsBinder.STATUS_SUCCESS, "tenant-100", Duration.ofMillis(180));
        binder.recordExecution("demoJob", XxlJobMetricsBinder.STATUS_FAILURE, "tenant-100", Duration.ofMillis(50));

        Timer successTimer = registry.find(XxlJobMetricsBinder.METRIC_NAME)
                .tag(XxlJobMetricsBinder.TAG_HANDLER, "demoJob")
                .tag(XxlJobMetricsBinder.TAG_STATUS, XxlJobMetricsBinder.STATUS_SUCCESS)
                .timer();

        assertNotNull(successTimer);
        assertEquals(2, successTimer.count());
        assertNull(successTimer.getId().getTag(XxlJobMetricsBinder.TAG_TENANT), "默认应省略高基数 tenant Tag");

        Timer failureTimer = registry.find(XxlJobMetricsBinder.METRIC_NAME)
                .tag(XxlJobMetricsBinder.TAG_HANDLER, "demoJob")
                .tag(XxlJobMetricsBinder.TAG_STATUS, XxlJobMetricsBinder.STATUS_FAILURE)
                .timer();

        assertNotNull(failureTimer);
        assertEquals(1, failureTimer.count());
    }

    @Test
    @DisplayName("测试 metricsIncludeTenantTag=true 与 metricsMaxCacheSize 有界缓存溢出聚合至 _overflow_ 桶")
    void testMetricsBinderTenantTagAndBoundedOverflowCache() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        XxlJobProperties props = new XxlJobProperties();
        props.setMetricsIncludeTenantTag(true);
        props.setMetricsMaxCacheSize(3);

        XxlJobMetricsBinder binder = new XxlJobMetricsBinder(props);
        binder.bindTo(registry);

        for (int i = 1; i <= 10; i++) {
            binder.recordExecution("handler-" + i, XxlJobMetricsBinder.STATUS_SUCCESS, "tenant-" + i, Duration.ofMillis(10));
        }

        assertEquals(3, binder.getCachedTimerCount());
        Timer overflowTimer = registry.find(XxlJobMetricsBinder.METRIC_NAME)
                .tag(XxlJobMetricsBinder.TAG_HANDLER, XxlJobMetricsBinder.OVERFLOW_TAG_VALUE)
                .tag(XxlJobMetricsBinder.TAG_STATUS, XxlJobMetricsBinder.STATUS_SUCCESS)
                .tag(XxlJobMetricsBinder.TAG_TENANT, XxlJobMetricsBinder.OVERFLOW_TAG_VALUE)
                .timer();
        assertNotNull(overflowTimer);
        assertEquals(7, overflowTimer.count());
    }

    @Test
    @DisplayName("多线程并发压测缓存上限、FAILURE/未知状态归一化至 _overflow_ 桶及 <=0 钳位回退 1024")
    void testConcurrentOverflowAndBoundsClamping() throws Exception {
        XxlJobProperties zeroProps = new XxlJobProperties();
        zeroProps.setMetricsMaxCacheSize(0);
        XxlJobMetricsBinder clampedBinder = new XxlJobMetricsBinder(zeroProps);
        assertEquals(XxlJobMetricsBinder.DEFAULT_MAX_CACHE_SIZE, clampedBinder.getMaxCacheSize());
        assertEquals(XxlJobMetricsBinder.DEFAULT_MAX_CACHE_SIZE, new XxlJobMetricsBinder(false, -5).getMaxCacheSize());

        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        XxlJobMetricsBinder concurrentBinder = new XxlJobMetricsBinder(false, 10);
        concurrentBinder.bindTo(registry);

        int threads = 8;
        int perThread = 50;
        CountDownLatch startGate = new CountDownLatch(1);
        CountDownLatch doneGate = new CountDownLatch(threads);
        ThreadPoolExecutor pool = new ThreadPoolExecutor(
                threads,
                threads,
                0L,
                TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>(),
                new NamedThreadFactory("metrics-concurrent-test", true)
        );
        try {
            for (int t = 0; t < threads; t++) {
                final int threadIdx = t;
                pool.execute(() -> {
                    try {
                        startGate.await(2, TimeUnit.SECONDS);
                        for (int i = 0; i < perThread; i++) {
                            String st = (i % 3 == 0)
                                    ? XxlJobMetricsBinder.STATUS_SUCCESS
                                    : (i % 3 == 1 ? XxlJobMetricsBinder.STATUS_FAILURE : "CUSTOM_STATE_" + i);
                            concurrentBinder.recordExecution(
                                    "job-" + threadIdx + "-" + i,
                                    st,
                                    "t-" + i,
                                    Duration.ofMillis(5)
                            );
                        }
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    } finally {
                        doneGate.countDown();
                    }
                });
            }
            startGate.countDown();
            assertTrue(doneGate.await(5, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }

        assertEquals(10, concurrentBinder.getCachedTimerCount());
        List<Timer> allTimers = List.copyOf(registry.find(XxlJobMetricsBinder.METRIC_NAME).timers());
        long totalCount = allTimers.stream().mapToLong(Timer::count).sum();
        assertEquals((long) threads * perThread, totalCount);

        Set<String> overflowStatuses = allTimers.stream()
                .filter(timer -> XxlJobMetricsBinder.OVERFLOW_TAG_VALUE.equals(timer.getId().getTag(XxlJobMetricsBinder.TAG_HANDLER)))
                .map(timer -> timer.getId().getTag(XxlJobMetricsBinder.TAG_STATUS))
                .collect(Collectors.toSet());
        assertFalse(overflowStatuses.isEmpty());
        assertTrue(overflowStatuses.size() <= 3);
        assertTrue(Set.of(
                XxlJobMetricsBinder.STATUS_SUCCESS,
                XxlJobMetricsBinder.STATUS_FAILURE,
                XxlJobMetricsBinder.OVERFLOW_TAG_VALUE
        ).containsAll(overflowStatuses));
    }

    @Test
    @DisplayName("测试 XxlJobTestHelper 脱网手动执行与上下文清理")
    void testTestHelperTriggerJob() {
        GenericApplicationContext context = new GenericApplicationContext();
        context.registerBean("sampleJobBean", SampleJobBean.class);
        context.refresh();

        XxlJobTestHelper helper = new XxlJobTestHelper();
        helper.setApplicationContext(context);

        // 1. 触发正常任务
        XxlJobTestResult successResult = XxlJobTestHelper.trigger("simpleTestJob", "hello-param");
        assertTrue(successResult.isSuccess());
        assertEquals(200, successResult.handleCode());
        assertTrue(successResult.durationMs() >= 0);

        // 2. 触发失败任务
        XxlJobTestResult failResult = XxlJobTestHelper.trigger("errorTestJob", "err");
        assertFalse(failResult.isSuccess());
        assertEquals(500, failResult.handleCode());
        assertNotNull(failResult.throwable());
        assertEquals("Simulated offline error", failResult.throwable().getMessage());
    }

    @AfterEach
    void tearDown() {
        XxlJobTestHelper.clear();
    }

    @Test
    @DisplayName("测试健康探针：优先探测运行时 Executor 的实际自愈或动态端口")
    void testHealthIndicatorRuntimePortDetection() {
        XxlJobProperties properties = new XxlJobProperties();
        properties.setEnabled(true);
        properties.setAdminAddresses("http://127.0.0.1:8080/xxl-job-admin");
        properties.setPort(9999);

        // 创建 Mock/真实执行器实例，模拟自愈顺延到 10088 端口
        io.github.atengk.boot.job.xxl.executor.AtengXxlJobSpringExecutor executor = new io.github.atengk.boot.job.xxl.executor.AtengXxlJobSpringExecutor();
        executor.setPort(10088);
        executor.setIp("192.168.1.100");

        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("executor", executor);

        XxlJobHealthIndicator indicator = new XxlJobHealthIndicator(properties, beanFactory.getBeanProvider(com.xxl.job.core.executor.impl.XxlJobSpringExecutor.class));
        Health health = indicator.health();

        // 探测未监听端口时为 DOWN，但 detail 中的端口必须是执行器的 10088，而不是 properties 的 9999
        assertEquals(10088, health.getDetails().get("port"));
        assertEquals("192.168.1.100", health.getDetails().get("ip"));
    }

    @Test
    @DisplayName("测试 XxlJobEndpoint Actuator 运维端点交互")
    void testXxlJobEndpointOperations() {
        GenericApplicationContext context = new GenericApplicationContext();
        context.registerBean("sampleJobBean", SampleJobBean.class);
        context.refresh();

        XxlJobTestHelper helper = new XxlJobTestHelper();
        helper.setApplicationContext(context);

        XxlJobProperties properties = new XxlJobProperties();
        properties.setAppname("test-actuator-app");
        properties.setPort(9999);

        XxlJobEndpoint readOnlyEndpoint = new XxlJobEndpoint(properties);
        Map<String, Object> forbiddenTrigger = readOnlyEndpoint.triggerJob("simpleTestJob", "param123", 0, 1, null);
        assertEquals(false, forbiddenTrigger.get("success"));
        assertEquals("FORBIDDEN", forbiddenTrigger.get("status"));

        properties.setEndpointWriteEnabled(true);
        XxlJobEndpoint endpoint = new XxlJobEndpoint(properties);

        // 1. GET /actuator/xxljobs (列表概览)
        Map<String, Object> listResult = endpoint.listJobs();
        assertEquals("test-actuator-app", listResult.get("appname"));
        assertEquals(9999, listResult.get("port"));
        assertTrue((Integer) listResult.get("jobCount") >= 2);

        // 2. GET /actuator/xxljobs/{handler} (单 Handler 详情查询)
        Map<String, Object> detailResult = endpoint.jobDetail("simpleTestJob");
        assertEquals("simpleTestJob", detailResult.get("handler"));
        assertEquals(true, detailResult.get("exists"));
        assertEquals("MethodJobHandler", detailResult.get("handlerType"));
        assertEquals("simpleTestJob", detailResult.get("methodName"));

        Map<String, Object> notFoundDetail = endpoint.jobDetail("nonExistentJob");
        assertEquals("nonExistentJob", notFoundDetail.get("handler"));
        assertEquals(false, notFoundDetail.get("exists"));

        // 3. POST /actuator/xxljobs/{handler} (手动触发执行)
        Map<String, Object> triggerResponse = endpoint.triggerJob("simpleTestJob", "param123", 0, 1, null);
        assertEquals("simpleTestJob", triggerResponse.get("handler"));
        assertEquals(true, triggerResponse.get("success"));
        assertEquals(200, triggerResponse.get("handleCode"));
    }

    public static class SampleJobBean {
        @XxlJob("simpleTestJob")
        public void simpleTestJob() {
            String param = XxlJobHelper.getJobParam();
            XxlJobHelper.handleSuccess("Executed with param: " + param);
        }

        @XxlJob("errorTestJob")
        public void errorTestJob() {
            throw new RuntimeException("Simulated offline error");
        }
    }
}
