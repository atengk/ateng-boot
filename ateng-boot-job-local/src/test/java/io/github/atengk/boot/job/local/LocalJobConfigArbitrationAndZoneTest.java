package io.github.atengk.boot.job.local;

import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.job.local.actuator.LocalJobEndpoint;
import io.github.atengk.boot.job.local.annotation.LocalJob;
import io.github.atengk.boot.job.local.config.AtengJobLocalAutoConfiguration;
import io.github.atengk.boot.job.local.enums.JobStatus;
import io.github.atengk.boot.job.local.enums.OverlappingStrategy;
import io.github.atengk.boot.job.local.enums.TriggerType;
import io.github.atengk.boot.job.local.model.JobContext;
import io.github.atengk.boot.job.local.model.JobDefinition;
import io.github.atengk.boot.job.local.model.JobExecutionRecord;
import io.github.atengk.boot.job.local.model.JobInfo;
import io.github.atengk.boot.job.local.model.JobResult;
import io.github.atengk.boot.job.local.storage.JobMetadataRepository;
import io.github.atengk.boot.job.local.template.LocalJobTemplate;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 占位符解析、三层配置仲裁（DB > YAML > 注解）、默认参数合并、显式时区与纯手动任务测试
 *
 * @author Ateng
 * @since 2026-12-16
 */
@DisplayName("LocalJob 配置仲裁、占位符、显式时区与 manual 任务测试")
class LocalJobConfigArbitrationAndZoneTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AtengJobLocalAutoConfiguration.class));

    @AfterEach
    void tearDown() {
        MDC.clear();
        UserContextHolder.clear();
        TenantContextHolder.clear();
    }

    @Test
    @DisplayName("支持 @LocalJob 全属性 ${...} 占位符解析、显式 zone 时区、manual=true 纯手动任务及漏配周期 Fail-Fast")
    void testPlaceholdersZoneAndManualJob() {
        contextRunner
                .withUserConfiguration(PlaceholderAndZoneJobsConfig.class)
                .withPropertyValues(
                        "ateng.boot.job.local.zone=UTC",
                        "test.job.cron=0 0 4 * * ?",
                        "test.job.zone=Asia/Shanghai",
                        "test.job.auto-renew=false",
                        "test.job.desc=占位符解析任务"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    LocalJobTemplate template = context.getBean(LocalJobTemplate.class);
                    LocalJobEndpoint endpoint = context.getBean(LocalJobEndpoint.class);

                    JobInfo placeholderJob = template.getJob("placeholderCronJob");
                    assertThat(placeholderJob).isNotNull();
                    assertThat(placeholderJob.getCron()).isEqualTo("0 0 4 * * ?");
                    assertThat(placeholderJob.getZone()).isEqualTo("Asia/Shanghai");
                    assertThat(placeholderJob.isClusterLockAutoRenew()).isFalse();
                    assertThat(placeholderJob.getDescription()).isEqualTo("占位符解析任务");

                    // 验证 Cron nextExecutionTime 严格按 Asia/Shanghai 04:00:00 计算（UTC 为前一日 20:00）
                    ZonedDateTime nextInShanghai = ZonedDateTime.ofInstant(
                            placeholderJob.getNextExecutionTime(), ZoneId.of("Asia/Shanghai"));
                    assertThat(nextInShanghai.getHour()).isEqualTo(4);
                    assertThat(nextInShanghai.getMinute()).isEqualTo(0);

                    // 验证未显式指定 zone 的 Cron 任务继承全局 zone=UTC
                    JobInfo globalZoneJob = template.getJob("inheritGlobalZoneJob");
                    assertThat(globalZoneJob.getZone()).isEqualTo("UTC");
                    ZonedDateTime nextInUtc = ZonedDateTime.ofInstant(
                            globalZoneJob.getNextExecutionTime(), ZoneId.of("UTC"));
                    assertThat(nextInUtc.getHour()).isEqualTo(5);

                    // 验证带 ZoneId 的预演重载与 Actuator ?zone= 参数（锚点设为东京 08:59:59，下一次 09:00:00 对应 UTC 00:00:00）
                    Instant anchor = Instant.parse("2026-12-15T23:59:59Z");
                    List<Instant> tokyoTimes = template.getNextExecutionTimes(
                            "0 0 9 * * ?", 2, anchor, ZoneId.of("Asia/Tokyo"));
                    assertThat(tokyoTimes).hasSize(2);
                    assertThat(tokyoTimes.get(0)).isEqualTo(Instant.parse("2026-12-16T00:00:00Z")); // 东京 09:00 = UTC 00:00

                    Map<String, Object> endpointPreview = endpoint.listJobs("0 0 9 * * ?", 1, "Asia/Tokyo");
                    assertThat(endpointPreview.get("valid")).isEqualTo(true);
                    assertThat(endpointPreview.get("zone")).isEqualTo("Asia/Tokyo");

                    // 验证 manual=true 纯手动任务无需 Cron 即可正常注册与手动触发
                    JobInfo manualJob = template.getJob("pureManualJob");
                    assertThat(manualJob).isNotNull();
                    assertThat(manualJob.getTriggerType()).isEqualTo(TriggerType.MANUAL);
                    assertThat(manualJob.getNextExecutionTime()).isNull();
                    JobResult manualResult = template.trigger("pureManualJob", Map.of("reason", "ops-fix"));
                    assertThat(manualResult.isSuccess()).isTrue();
                    assertThat(manualResult.getMessage()).contains("ops-fix");
                });

        // 漏配任何触发周期且 manual=false 时必须启动期 Fail-Fast
        contextRunner
                .withUserConfiguration(InvalidMissingTriggerJobConfig.class)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).hasRootCauseInstanceOf(IllegalArgumentException.class);
                });
    }

    @Test
    @DisplayName("严格三层仲裁（DB > YAML jobs.* > @LocalJob）、defaultParams 浅合并与保留键安全守卫")
    void testThreeTierArbitrationAndDefaultParamsMerge() {
        contextRunner
                .withUserConfiguration(ArbitrationConfig.class)
                .withPropertyValues(
                        "ateng.boot.job.local.prefer-database-config=true",
                        "ateng.boot.job.local.allow-context-override-from-params=false",
                        // YAML 覆写 yamlOverriddenJob 的周期、策略、续期与默认 DTO 入参（同时企图注入 traceId 应被安全拦截）
                        "ateng.boot.job.local.jobs.yamlOverriddenJob.cron=0 0 6 * * ?",
                        "ateng.boot.job.local.jobs.yamlOverriddenJob.strategy=QUEUE",
                        "ateng.boot.job.local.jobs.yamlOverriddenJob.zone=Asia/Shanghai",
                        "ateng.boot.job.local.jobs.yamlOverriddenJob.cluster-lock-auto-renew=false",
                        "ateng.boot.job.local.jobs.yamlOverriddenJob.params.tableName=t_order_yaml",
                        "ateng.boot.job.local.jobs.yamlOverriddenJob.params.retentionDays=30",
                        "ateng.boot.job.local.jobs.yamlOverriddenJob.params.traceId=forged-trace-id",
                        // YAML 同时尝试修改 dbWinnerJob，但 DB 中已有权威记录，DB 应胜出
                        "ateng.boot.job.local.jobs.dbWinnerJob.cron=0 0 7 * * ?",
                        "ateng.boot.job.local.jobs.dbWinnerJob.enabled=true"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    LocalJobTemplate template = context.getBean(LocalJobTemplate.class);
                    ArbitrationTasks bean = context.getBean(ArbitrationTasks.class);

                    // 1. YAML 覆写 @LocalJob 成功
                    JobInfo yamlJob = template.getJob("yamlOverriddenJob");
                    assertThat(yamlJob.getTriggerType()).isEqualTo(TriggerType.CRON);
                    assertThat(yamlJob.getCron()).isEqualTo("0 0 6 * * ?");
                    assertThat(yamlJob.getStrategy()).isEqualTo(OverlappingStrategy.QUEUE);
                    assertThat(yamlJob.getZone()).isEqualTo("Asia/Shanghai");
                    assertThat(yamlJob.isClusterLockAutoRenew()).isFalse();

                    // 默认参数生效 + 保留键 traceId 无法被 defaultParams 伪造覆写
                    JobResult defaultRes = template.trigger("yamlOverriddenJob");
                    assertThat(defaultRes.isSuccess()).isTrue();
                    assertThat(defaultRes.getMessage()).isEqualTo("t_order_yaml:30");
                    assertThat(bean.lastCapturedTraceId.get()).isNotEqualTo("forged-trace-id").hasSize(32);

                    // 运行期传入参数浅合并（覆盖 retentionDays=90，未传 tableName 继续复用 YAML 默认 t_order_yaml）
                    JobResult mergedRes = template.trigger("yamlOverriddenJob", Map.of("retentionDays", 90));
                    assertThat(mergedRes.isSuccess()).isTrue();
                    assertThat(mergedRes.getMessage()).isEqualTo("t_order_yaml:90");

                    // 2. DB 记录（PAUSED + fixedRate=45s）严正胜出 YAML 与注解
                    JobInfo dbJob = template.getJob("dbWinnerJob");
                    assertThat(dbJob.getStatus()).isEqualTo(JobStatus.PAUSED);
                    assertThat(dbJob.getTriggerType()).isEqualTo(TriggerType.FIXED_RATE);
                    assertThat(dbJob.getFixedRate()).isEqualTo(Duration.ofSeconds(45));
                    assertThat(dbJob.getCron()).isNull();
                });
    }

    @Data
    static class ArchiveDto {
        @NotBlank
        private String tableName;
        @Min(1)
        private int retentionDays;
    }

    @Configuration(proxyBeanMethods = false)
    static class PlaceholderAndZoneJobsConfig {
        @Bean
        PlaceholderJobs placeholderJobs() {
            return new PlaceholderJobs();
        }
    }

    @Component
    static class PlaceholderJobs {
        @LocalJob(
                name = "placeholderCronJob",
                cron = "${test.job.cron}",
                zone = "${test.job.zone}",
                clusterLock = true,
                clusterLockAutoRenew = "${test.job.auto-renew}",
                description = "${test.job.desc}"
        )
        public void placeholderCronJob() {
        }

        @LocalJob(name = "inheritGlobalZoneJob", cron = "0 0 5 * * ?")
        public void inheritGlobalZoneJob() {
        }

        @LocalJob(name = "pureManualJob", manual = true, description = "手工运维补账")
        public JobResult pureManualJob(JobContext ctx) {
            return JobResult.success("manual:" + ctx.getParams().get("reason"));
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class InvalidMissingTriggerJobConfig {
        @Bean
        BrokenJob brokenJob() {
            return new BrokenJob();
        }
    }

    static class BrokenJob {
        @LocalJob(name = "missingTriggerJob")
        public void missingTrigger() {
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class ArbitrationConfig {

        @Bean
        JobMetadataRepository customMetadataRepository() {
            Map<String, JobDefinition> db = new ConcurrentHashMap<>();
            db.put("dbWinnerJob", JobDefinition.builder()
                    .jobName("dbWinnerJob")
                    .triggerType(TriggerType.FIXED_RATE)
                    .fixedRate(Duration.ofSeconds(45))
                    .status(JobStatus.PAUSED)
                    .enabled(false)
                    .build());

            return new JobMetadataRepository() {
                @Override
                public void save(JobDefinition definition) {
                    db.put(definition.getJobName(), definition.copy());
                }

                @Override
                public Optional<JobDefinition> findByJobName(String jobName) {
                    return Optional.ofNullable(db.get(jobName)).map(JobDefinition::copy);
                }

                @Override
                public boolean updateStatus(String jobName, JobStatus status) {
                    return false;
                }

                @Override
                public boolean updateCron(String jobName, String newCron) {
                    return false;
                }

                @Override
                public List<JobDefinition> findAll() {
                    return List.copyOf(db.values());
                }

                @Override
                public boolean delete(String jobName) {
                    return db.remove(jobName) != null;
                }
            };
        }

        @Bean
        ArbitrationTasks arbitrationTasks() {
            return new ArbitrationTasks();
        }
    }

    static class ArbitrationTasks {
        final AtomicReference<String> lastCapturedTraceId = new AtomicReference<>();

        @LocalJob(name = "yamlOverriddenJob", fixedDelay = "10s", strategy = OverlappingStrategy.DISCARD)
        public JobResult yamlOverriddenJob(ArchiveDto dto, JobContext ctx) {
            lastCapturedTraceId.set(ctx.getTraceId());
            return JobResult.success(dto.getTableName() + ":" + dto.getRetentionDays());
        }

        @LocalJob(name = "dbWinnerJob", cron = "0 0 1 * * ?")
        public void dbWinnerJob() {
        }
    }
}
