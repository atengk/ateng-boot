package io.github.atengk.boot.job.xxl.aspect;

import com.xxl.job.core.context.XxlJobContext;
import com.xxl.job.core.handler.annotation.XxlJob;
import io.github.atengk.boot.core.autoconfigure.AtengAsyncAutoConfiguration;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.job.xxl.annotation.AtengXxlJob;
import io.github.atengk.boot.job.xxl.autoconfigure.AtengXxlJobAutoConfiguration;
import io.github.atengk.boot.job.xxl.enums.JobTenantMode;
import io.github.atengk.boot.job.xxl.properties.XxlJobProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.aop.AopAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.EnableAspectJAutoProxy;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * XXL-Job 四维上下文全链路透传与清理切面单测
 *
 * @author Ateng
 * @since 2026-10-31
 */
@SpringBootTest(classes = XxlJobContextAspectTest.TestConfig.class)
class XxlJobContextAspectTest {

    @Autowired
    private SampleJobService sampleJobService;

    @AfterEach
    void tearDown() {
        XxlJobContext.setXxlJobContext(null);
        TenantContextHolder.clear();
        UserContextHolder.clear();
        MDC.clear();
    }

    @Test
    @DisplayName("测试标准 @XxlJob 任务：自动注入 32 位无锁 traceId 与默认 SYSTEM 操作人，执行后严格清理现场")
    void testStandardJobContextInjectionAndCleanup() {
        // 前置断言无上下文
        assertThat(MDC.get("traceId")).isNull();
        assertThat(UserContextHolder.get()).isNull();
        assertThat(TenantContextHolder.getTenantId()).isNull();

        sampleJobService.executeStandardJob();

        // 终态严格断言无泄露
        assertThat(MDC.get("traceId")).isNull();
        assertThat(UserContextHolder.get()).isNull();
        assertThat(TenantContextHolder.getTenantId()).isNull();
    }

    @Test
    @DisplayName("测试 @AtengXxlJob 且 tenantMode=IGNORE 时：自动跳过行级租户过滤 (isIgnoreTenant=true)")
    void testIgnoreTenantJob() {
        sampleJobService.executeIgnoreTenantJob();

        // 终态还原
        assertThat(TenantContextHolder.isIgnoreTenant()).isFalse();
        assertThat(MDC.get("traceId")).isNull();
    }

    @Test
    @DisplayName("测试 @AtengXxlJob 且 tenantMode=PARAM 时：自动从调度参数中提取 tenantId 并绑定")
    void testParamTenantJob() {
        // 模拟 XXL-Job 调度中心传入参数
        XxlJobContext context = new XxlJobContext(101L, "tenantId=tenant_abc_123", 2001L, System.currentTimeMillis(), "test.log", 0, 1);
        XxlJobContext.setXxlJobContext(context);

        sampleJobService.executeParamTenantJob();

        // 终态还原
        assertThat(TenantContextHolder.getTenantId()).isNull();
        assertThat(MDC.get("traceId")).isNull();
    }

    @Test
    @DisplayName("测试 JSON 格式调度参数：自动提取 traceId 与 tenantId，同时默认禁止入参覆写 userId")
    void testJsonParamJob() {
        String jsonParam = "{\"traceId\":\"custom-trace-888\",\"userId\":\"finance-admin\",\"tenantId\":\"tenant-999\"}";
        XxlJobContext context = new XxlJobContext(102L, jsonParam, 2002L, System.currentTimeMillis(), "test.log", 0, 1);
        XxlJobContext.setXxlJobContext(context);

        sampleJobService.executeJsonJob();

        // 终态还原
        assertThat(TenantContextHolder.getTenantId()).isNull();
        assertThat(UserContextHolder.get()).isNull();
        assertThat(MDC.get("traceId")).isNull();
    }

    @Test
    @DisplayName("测试任务发生异常时：异常正常向外抛出且上下文现场绝对安全清理，杜绝线程污染")
    void testFailingJobCleanup() {
        XxlJobContext context = new XxlJobContext(103L, "tenantId=err_tenant", 2003L, System.currentTimeMillis(), "test.log", 0, 1);
        XxlJobContext.setXxlJobContext(context);

        assertThatThrownBy(() -> sampleJobService.executeFailingJob())
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Intentional task failure");

        // 即使抛错，终态仍然必须完全清理
        assertThat(TenantContextHolder.getTenantId()).isNull();
        assertThat(UserContextHolder.get()).isNull();
        assertThat(MDC.get("traceId")).isNull();
    }

    @Test
    @DisplayName("测试普通裸业务入参不误吞为 tenantId、allowBareTenantParam 兼容回退及上下文安全开关/空值防卫")
    void testBareTenantParamGuardedAndContextSecuritySwitches() {
        // 1. 默认 allowBareTenantParam=false：普通业务字符串 "daily" / "2026-12-06" / "orders" 不污染 TenantContextHolder
        for (String bareParam : new String[]{"daily", "2026-12-06", "orders"}) {
            XxlJobContext ctx = new XxlJobContext(201L, bareParam, 3001L, System.currentTimeMillis(), "test.log", 0, 1);
            XxlJobContext.setXxlJobContext(ctx);
            try {
                assertThat(sampleJobService.executeCaptureContext())
                        .contains("tenant=null");
            } finally {
                XxlJobContext.setXxlJobContext(null);
            }
        }

        // 2. 开启 allow-bare-tenant-param=true 兼容允许裸单串作为租户回退
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AopAutoConfiguration.class, AtengXxlJobAutoConfiguration.class))
                .withPropertyValues(
                        "ateng.boot.job.xxl.enabled=true",
                        "ateng.boot.job.xxl.allow-bare-tenant-param=true"
                )
                .withBean(SampleJobService.class)
                .run(ctx -> {
                    SampleJobService svc = ctx.getBean(SampleJobService.class);
                    XxlJobContext xCtx = new XxlJobContext(202L, "tenant-bare-01", 3002L, System.currentTimeMillis(), "test.log", 0, 1);
                    XxlJobContext.setXxlJobContext(xCtx);
                    try {
                        assertThat(svc.executeCaptureContext()).contains("tenant=tenant-bare-01");
                    } finally {
                        XxlJobContext.setXxlJobContext(null);
                    }
                });

        // 3. 开启 allow-user-id-from-params=true 允许 userId 注入，而关闭总开关 allow-context-override-from-params=false 全量阻断
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AopAutoConfiguration.class, AtengXxlJobAutoConfiguration.class))
                .withPropertyValues(
                        "ateng.boot.job.xxl.enabled=true",
                        "ateng.boot.job.xxl.allow-user-id-from-params=true"
                )
                .withBean(SampleJobService.class)
                .run(ctx -> {
                    SampleJobService svc = ctx.getBean(SampleJobService.class);
                    XxlJobContext xCtx = new XxlJobContext(203L, "{\"traceId\":\"tr-203\",\"userId\":\"op-203\",\"tenantId\":\"tn-203\"}", 3003L, System.currentTimeMillis(), "test.log", 0, 1);
                    XxlJobContext.setXxlJobContext(xCtx);
                    try {
                        assertThat(svc.executeCaptureContext())
                                .isEqualTo("trace=tr-203|user=op-203|tenant=tn-203");
                    } finally {
                        XxlJobContext.setXxlJobContext(null);
                    }
                });

        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AopAutoConfiguration.class, AtengXxlJobAutoConfiguration.class))
                .withPropertyValues(
                        "ateng.boot.job.xxl.enabled=true",
                        "ateng.boot.job.xxl.allow-context-override-from-params=false",
                        "ateng.boot.job.xxl.allow-user-id-from-params=true",
                        "ateng.boot.job.xxl.allow-bare-tenant-param=true"
                )
                .withBean(SampleJobService.class)
                .run(ctx -> {
                    SampleJobService svc = ctx.getBean(SampleJobService.class);
                    TenantDto dto = new TenantDto("tn-dto-blocked");
                    XxlJobContext xCtx = new XxlJobContext(204L, "{\"traceId\":\"tr-blocked\",\"userId\":\"op-blocked\",\"tenantId\":\"tn-blocked\"}", 3004L, System.currentTimeMillis(), "test.log", 0, 1);
                    XxlJobContext.setXxlJobContext(xCtx);
                    try {
                        String summary = svc.executeCaptureDto(dto);
                        assertThat(summary).doesNotContain("tr-blocked").doesNotContain("op-blocked").endsWith("tenant=null");
                    } finally {
                        XxlJobContext.setXxlJobContext(null);
                    }
                });

        // 4. JSON null / 嵌套对象、URL raw CRLF / undefined / null 与 DTO "null" 不污染上下文
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AopAutoConfiguration.class, AtengXxlJobAutoConfiguration.class))
                .withPropertyValues(
                        "ateng.boot.job.xxl.enabled=true",
                        "ateng.boot.job.xxl.allow-user-id-from-params=true"
                )
                .withBean(SampleJobService.class)
                .run(ctx -> {
                    SampleJobService svc = ctx.getBean(SampleJobService.class);
                    String[] badPayloads = new String[]{
                            "{\"traceId\":null,\"userId\":\"undefined\",\"tenantId\":\"null\"}",
                            "{\"traceId\":{\"k\":1},\"userId\":[1],\"tenantId\":{\"id\":2}}",
                            "traceId=tr\r\n&tenantId=tn\n",
                            "traceId=null&tenantId=undefined"
                    };
                    for (String payload : badPayloads) {
                        XxlJobContext xCtx = new XxlJobContext(205L, payload, 3005L, System.currentTimeMillis(), "test.log", 0, 1);
                        XxlJobContext.setXxlJobContext(xCtx);
                        try {
                            String summary = svc.executeCaptureContext();
                            assertThat(summary).doesNotContain("\r").doesNotContain("\n");
                            assertThat(summary).endsWith("user=SYSTEM|tenant=null");
                        } finally {
                            XxlJobContext.setXxlJobContext(null);
                        }
                    }

                    TenantDto badDto = new TenantDto("undefined");
                    assertThat(svc.executeCaptureDto(badDto)).endsWith("tenant=null");
                    TenantDto nullStrDto = new TenantDto("null");
                    assertThat(svc.executeCaptureDto(nullStrDto)).endsWith("tenant=null");
                });

        // 5. 独立关闭 allow-trace-id-from-params=false，仍保留 tenantId 提取，但忽略入参 traceId 改用自动生成的 32 位 UUID
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AopAutoConfiguration.class, AtengXxlJobAutoConfiguration.class))
                .withPropertyValues(
                        "ateng.boot.job.xxl.enabled=true",
                        "ateng.boot.job.xxl.allow-trace-id-from-params=false"
                )
                .withBean(SampleJobService.class)
                .run(ctx -> {
                    SampleJobService svc = ctx.getBean(SampleJobService.class);
                    XxlJobContext xCtx = new XxlJobContext(206L, "{\"traceId\":\"forged-trace-id\",\"tenantId\":\"tn-206\"}", 3006L, System.currentTimeMillis(), "test.log", 0, 1);
                    XxlJobContext.setXxlJobContext(xCtx);
                    try {
                        String summary = svc.executeCaptureContext();
                        assertThat(summary).doesNotContain("forged-trace-id");
                        assertThat(summary).endsWith("user=SYSTEM|tenant=tn-206");
                    } finally {
                        XxlJobContext.setXxlJobContext(null);
                    }
                });

        // 6. 独立关闭 allow-tenant-id-from-params=false，阻断 JSON 与 DTO 中的 tenantId，同时保留 traceId
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AopAutoConfiguration.class, AtengXxlJobAutoConfiguration.class))
                .withPropertyValues(
                        "ateng.boot.job.xxl.enabled=true",
                        "ateng.boot.job.xxl.allow-tenant-id-from-params=false"
                )
                .withBean(SampleJobService.class)
                .run(ctx -> {
                    SampleJobService svc = ctx.getBean(SampleJobService.class);
                    XxlJobContext xCtx = new XxlJobContext(207L, "{\"traceId\":\"tr-207\",\"tenantId\":\"tn-blocked\"}", 3007L, System.currentTimeMillis(), "test.log", 0, 1);
                    XxlJobContext.setXxlJobContext(xCtx);
                    try {
                        assertThat(svc.executeCaptureDto(new TenantDto("tn-dto-blocked")))
                                .isEqualTo("trace=tr-207|user=SYSTEM|tenant=null");
                    } finally {
                        XxlJobContext.setXxlJobContext(null);
                    }
                });
    }

    @Test
    @DisplayName("受管线程池模式(managed-pool-enabled=true)叠加看门狗超时：红字超时日志写盘且双线程上下文零污染")
    void testManagedPoolWithWatchdogTimeoutWritesLogAndCleansContext(@TempDir Path tempDir) {
        Path logFile = tempDir.resolve("managed-wd.log");
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        AopAutoConfiguration.class,
                        AtengAsyncAutoConfiguration.class,
                        AtengXxlJobAutoConfiguration.class
                ))
                .withPropertyValues(
                        "ateng.boot.job.xxl.enabled=true",
                        "ateng.boot.job.xxl.managed-pool-enabled=true"
                )
                .withBean(SampleJobService.class)
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    SampleJobService svc = ctx.getBean(SampleJobService.class);
                    XxlJobContext xCtx = new XxlJobContext(208L, "tenantId=tn-managed", 3008L, System.currentTimeMillis(), logFile.toString(), 0, 1);
                    XxlJobContext.setXxlJobContext(xCtx);
                    try {
                        assertThatThrownBy(svc::executeManagedTimeoutJob)
                                .isInstanceOf(Throwable.class);
                        assertThat(xCtx.getHandleCode()).isEqualTo(XxlJobContext.HANDLE_CODE_TIMEOUT);
                        assertThat(Files.exists(logFile)).isTrue();
                        assertThat(Files.readString(logFile)).contains("[LOCAL-WATCHDOG]");
                        assertThat(MDC.get("traceId")).isNull();
                        assertThat(TenantContextHolder.getTenantId()).isNull();
                        assertThat(UserContextHolder.getExplicit()).isNull();
                    } finally {
                        XxlJobContext.setXxlJobContext(null);
                    }
                });
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAspectJAutoProxy
    static class TestConfig {
        @Bean
        public XxlJobContextAspect xxlJobContextAspect() {
            return new XxlJobContextAspect();
        }

        @Bean
        public SampleJobService sampleJobService() {
            return new SampleJobService();
        }
    }

    @Service
    static class SampleJobService {

        @XxlJob("standardJob")
        public void executeStandardJob() {
            String traceId = MDC.get("traceId");
            assertThat(traceId).isNotNull();
            assertThat(traceId).hasSize(32);
            assertThat(UserContextHolder.get()).isEqualTo("SYSTEM");
            assertThat(TenantContextHolder.isIgnoreTenant()).isFalse();
        }

        @AtengXxlJob(value = "ignoreTenantJob", tenantMode = JobTenantMode.IGNORE)
        public void executeIgnoreTenantJob() {
            assertThat(TenantContextHolder.isIgnoreTenant()).isTrue();
            assertThat(MDC.get("traceId")).isNotNull();
        }

        @AtengXxlJob(value = "paramTenantJob", tenantMode = JobTenantMode.PARAM)
        public void executeParamTenantJob() {
            assertThat(TenantContextHolder.getTenantId()).isEqualTo("tenant_abc_123");
            assertThat(MDC.get("traceId")).isNotNull();
        }

        @AtengXxlJob(value = "jsonJob", tenantMode = JobTenantMode.PARAM)
        public void executeJsonJob() {
            assertThat(MDC.get("traceId")).isEqualTo("custom-trace-888");
            // allowUserIdFromParams 默认 false：严禁入参覆盖操作人身份
            assertThat(UserContextHolder.get()).isEqualTo("SYSTEM");
            assertThat(TenantContextHolder.getTenantId()).isEqualTo("tenant-999");
        }

        @AtengXxlJob(value = "captureContextJob", tenantMode = JobTenantMode.PARAM)
        public String executeCaptureContext() {
            return "trace=" + MDC.get("traceId")
                    + "|user=" + UserContextHolder.get()
                    + "|tenant=" + TenantContextHolder.getTenantId();
        }

        @AtengXxlJob(value = "captureDtoJob", tenantMode = JobTenantMode.PARAM)
        public String executeCaptureDto(TenantDto dto) {
            return executeCaptureContext();
        }

        @AtengXxlJob("failingJob")
        public void executeFailingJob() {
            assertThat(MDC.get("traceId")).isNotNull();
            assertThat(TenantContextHolder.getTenantId()).isEqualTo("err_tenant");
            throw new IllegalStateException("Intentional task failure");
        }

        @AtengXxlJob(value = "managedTimeoutJob", timeout = "120ms")
        public void executeManagedTimeoutJob() throws InterruptedException {
            Thread.sleep(2000);
        }
    }

    public static class TenantDto {
        private String tenantId;

        public TenantDto() {
        }

        public TenantDto(String tenantId) {
            this.tenantId = tenantId;
        }

        public String getTenantId() {
            return tenantId;
        }

        public void setTenantId(String tenantId) {
            this.tenantId = tenantId;
        }
    }

}
