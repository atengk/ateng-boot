package io.github.atengk.boot.auditdiff;

import io.github.atengk.boot.auditdiff.annotation.DiffField;
import io.github.atengk.boot.auditdiff.annotation.DiffObject;
import io.github.atengk.boot.auditdiff.autoconfigure.AtengAuditDiffAutoConfiguration;
import io.github.atengk.boot.auditdiff.core.AuditDiffDispatcher;
import io.github.atengk.boot.auditdiff.core.AuditDiffEngine;
import io.github.atengk.boot.auditdiff.event.AuditDiffRecordedEvent;
import io.github.atengk.boot.auditdiff.exception.AuditDiffException;
import io.github.atengk.boot.auditdiff.exception.AuditDiffResultCode;
import io.github.atengk.boot.auditdiff.model.AuditDiffOptions;
import io.github.atengk.boot.auditdiff.model.AuditDiffRecord;
import io.github.atengk.boot.auditdiff.model.AuditDiffResult;
import io.github.atengk.boot.auditdiff.properties.AuditDiffProperties;
import io.github.atengk.boot.auditdiff.spi.AuditDiffOperatorProvider;
import io.github.atengk.boot.auditdiff.spi.AuditDiffStorageProvider;
import io.github.atengk.boot.auditdiff.spi.DefaultAuditDiffStorageProvider;
import io.github.atengk.boot.auditdiff.spi.DefaultDiffSummaryFormatter;
import io.github.atengk.boot.auditdiff.template.AuditDiffTemplate;
import io.github.atengk.boot.core.context.MessageContextPropagator;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.spi.CurrentUserProvider;
import io.github.atengk.boot.core.util.AsyncUtil;
import lombok.AllArgsConstructor;
import lombok.Data;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link AuditDiffDispatcher} 主线程冻结、事务提交/回滚、异步上下文透传与旁路隔离黑盒测试
 *
 * @author Ateng
 * @since 2026-12-14
 */
class AuditDiffDispatchAndTransactionTest {

    @AfterEach
    void tearDown() {
        MDC.clear();
        UserContextHolder.clear();
        UserContextHolder.setUserProvider(null);
        TenantContextHolder.clear();
    }

    @Test
    void shouldDispatchAfterCommitWithAsyncContextAndSkipOnRollback() throws Exception {
        MDC.put(MessageContextPropagator.MDC_TRACE_ID_KEY, "trace-tx-1001");
        TenantContextHolder.setTenantId("tenant-acme");
        UserContextHolder.setUserProvider(new CurrentUserProvider() {
            @Override
            public String getCurrentUser() {
                return "u-9001";
            }

            @Override
            public String getOriginalUser() {
                return "admin-001";
            }

            @Override
            public boolean isRunAs() {
                return true;
            }
        });

        List<AuditDiffRecord> storedRecords = new CopyOnWriteArrayList<>();
        List<String> asyncTraceIds = new CopyOnWriteArrayList<>();
        List<String> asyncTenants = new CopyOnWriteArrayList<>();
        List<String> asyncUsers = new CopyOnWriteArrayList<>();
        List<AuditDiffRecordedEvent> events = new CopyOnWriteArrayList<>();
        CountDownLatch commitLatch = new CountDownLatch(2);

        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengAuditDiffAutoConfiguration.class))
                .withUserConfiguration(TxTestConfig.class)
                .withBean(AuditDiffOperatorProvider.class, () -> () -> "张三(代办)")
                .withBean(AuditDiffStorageProvider.class, () -> record -> {
                    asyncTraceIds.add(MDC.get(MessageContextPropagator.MDC_TRACE_ID_KEY));
                    asyncTenants.add(TenantContextHolder.getTenantId());
                    asyncUsers.add(UserContextHolder.getUserId());
                    storedRecords.add(record);
                    commitLatch.countDown();
                })
                .withBean(ApplicationListener.class, () -> (ApplicationListener<AuditDiffRecordedEvent>) event -> {
                    events.add(event);
                    commitLatch.countDown();
                })
                .run(context -> {
                    AuditDiffTemplate template = context.getBean(AuditDiffTemplate.class);
                    TransactionTemplate txTemplate = new TransactionTemplate(context.getBean(InMemoryTxManager.class));

                    // 1. 事务回滚：应零记录落盘与零领域事件
                    assertThatThrownBy(() -> txTemplate.executeWithoutResult(status -> {
                        template.diffAndRecord(
                                new ProfileEntity(10L, "旧昵称"),
                                new ProfileEntity(10L, "回滚昵称")
                        );
                        throw new IllegalStateException("force rollback");
                    })).isInstanceOf(IllegalStateException.class);

                    assertThat(storedRecords).isEmpty();
                    assertThat(events).isEmpty();

                    // 2. 事务提交：提交前未分发，提交后异步收到且上下文完好透传
                    AuditDiffRecord frozen = txTemplate.execute(status -> {
                        AuditDiffRecord rec = template.builder("PROFILE", "10")
                                .compareObject(new ProfileEntity(10L, "旧昵称"), new ProfileEntity(10L, "新昵称"))
                                .extra("clientIp", "10.0.0.8")
                                .buildAndRecord();
                        assertThat(storedRecords).isEmpty();
                        return rec;
                    });

                    assertThat(frozen).isNotNull();
                    assertThat(frozen.getRecordId()).isNotBlank();
                    assertThat(frozen.getTraceId()).isEqualTo("trace-tx-1001");
                    assertThat(frozen.getTenantId()).isEqualTo("tenant-acme");
                    assertThat(frozen.getOperatorUserId()).isEqualTo("u-9001");
                    assertThat(frozen.getOperatorUserName()).isEqualTo("张三(代办)");
                    assertThat(frozen.getOriginalUserId()).isEqualTo("admin-001");
                    assertThat(frozen.isRunAs()).isTrue();
                    assertThat(frozen.getExtra()).containsEntry("clientIp", "10.0.0.8");

                    assertThat(commitLatch.await(5, TimeUnit.SECONDS)).isTrue();
                    assertThat(storedRecords).hasSize(1);
                    assertThat(events).hasSize(1);
                    assertThat(asyncTraceIds).containsExactly("trace-tx-1001");
                    assertThat(asyncTenants).containsExactly("tenant-acme");
                    assertThat(asyncUsers).containsExactly("u-9001");
                });
    }

    @Test
    void shouldSupportSyncModeNoTxFallbackZeroChangeSkipAndBypassErrors() {
        List<AuditDiffRecord> stored = new CopyOnWriteArrayList<>();
        AuditDiffProperties props = new AuditDiffProperties();
        props.getDispatch().setAsync(false);
        props.getDispatch().setAfterCommit(true);

        AuditDiffDispatcher dispatcher = new AuditDiffDispatcher(
                props,
                record -> {
                    stored.add(record);
                    throw new RuntimeException("storage write failed");
                },
                () -> "系统操作员",
                event -> {
                    throw new RuntimeException("event listener failed");
                },
                null
        );
        AuditDiffTemplate template = new AuditDiffTemplate(
                new AuditDiffEngine(props, new DefaultDiffSummaryFormatter()),
                dispatcher
        );

        // 1. 无变更默认静默跳过
        AuditDiffRecord skipped = template.diffAndRecord(
                new ProfileEntity(1L, "同值"),
                new ProfileEntity(1L, "同值")
        );
        assertThat(skipped).isNull();
        assertThat(stored).isEmpty();

        // 2. 开启 recordWhenUnchanged 后放行并支持单次操作人覆盖，且存储与事件异常严格旁路隔离不外抛
        AuditDiffRecord forced = template.diffAndRecord(
                new ProfileEntity(1L, "同值"),
                new ProfileEntity(1L, "同值"),
                AuditDiffOptions.builder()
                        .recordWhenUnchanged(true)
                        .operatorUserId("override-88")
                        .operatorUserName("覆写操作员")
                        .extra(Map.of("source", "manual-check"))
                        .build()
        );
        assertThat(forced).isNotNull();
        assertThat(forced.getOperatorUserId()).isEqualTo("override-88");
        assertThat(forced.getOperatorUserName()).isEqualTo("覆写操作员");
        assertThat(stored).hasSize(1);

        // 3. 参数为空快速失败
        assertThatThrownBy(() -> template.record((AuditDiffResult) null))
                .isInstanceOf(AuditDiffException.class)
                .extracting("resultCode")
                .isEqualTo(AuditDiffResultCode.INVALID_PARAMETER);
    }

    @Test
    void shouldAutoConfigureDefaultStorageAndFailOnMissingCustomExecutor() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengAuditDiffAutoConfiguration.class))
                .run(context -> {
                    assertThat(context).hasSingleBean(AuditDiffStorageProvider.class);
                    assertThat(context.getBean(AuditDiffStorageProvider.class))
                            .isInstanceOf(DefaultAuditDiffStorageProvider.class);
                    assertThat(context).hasSingleBean(AuditDiffDispatcher.class);
                    assertThat(context).hasSingleBean(AuditDiffOperatorProvider.class);
                });

        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengAuditDiffAutoConfiguration.class))
                .withPropertyValues("ateng.boot.audit-diff.dispatch.executor-bean-name=missingExecutorBean")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void shouldFailFastOnMissingBizTypeAndIsolateOverriddenOperatorContext() {
        AuditDiffProperties props = new AuditDiffProperties();
        props.getDispatch().setAsync(false);
        props.getDispatch().setAfterCommit(false);

        UserContextHolder.setUserProvider(new CurrentUserProvider() {
            @Override
            public String getCurrentUser() {
                return "u-9001";
            }

            @Override
            public String getOriginalUser() {
                return "admin-001";
            }

            @Override
            public boolean isRunAs() {
                return true;
            }
        });

        AuditDiffDispatcher dispatcher = new AuditDiffDispatcher(
                props,
                record -> {
                },
                () -> "张三(代办)",
                null,
                null
        );
        AuditDiffTemplate template = new AuditDiffTemplate(
                new AuditDiffEngine(props, new DefaultDiffSummaryFormatter()),
                dispatcher
        );

        // 1. 缺失 bizType 的手动构建或空白结果应立即 Fail-Fast
        assertThatThrownBy(() -> template.builder()
                .compareField("name", "名称", "A", "B")
                .buildAndRecord())
                .isInstanceOf(AuditDiffException.class)
                .extracting("resultCode")
                .isEqualTo(AuditDiffResultCode.INVALID_PARAMETER);

        assertThatThrownBy(() -> template.record(AuditDiffResult.empty(" ", "空", "1", null)))
                .isInstanceOf(AuditDiffException.class)
                .extracting("resultCode")
                .isEqualTo(AuditDiffResultCode.INVALID_PARAMETER);

        // 2. 仅覆写 operatorUserId 为不同用户时，严禁混搭当前线程登录态姓名与模拟态
        AuditDiffRecord overridden = template.diffAndRecord(
                new ProfileEntity(1L, "A"),
                new ProfileEntity(1L, "B"),
                AuditDiffOptions.builder().operatorUserId("batch-job-01").build()
        );
        assertThat(overridden).isNotNull();
        assertThat(overridden.getOperatorUserId()).isEqualTo("batch-job-01");
        assertThat(overridden.getOperatorUserName()).isNull();
        assertThat(overridden.getOriginalUserId()).isNull();
        assertThat(overridden.isRunAs()).isFalse();
    }

    @Test
    void shouldHandleConcurrentDiffAndDispatchThreadSafely() throws Exception {
        AuditDiffProperties props = new AuditDiffProperties();
        props.getDispatch().setAsync(false);
        props.getDispatch().setAfterCommit(false);

        AtomicInteger storedCount = new AtomicInteger(0);
        AuditDiffDispatcher dispatcher = new AuditDiffDispatcher(
                props,
                record -> storedCount.incrementAndGet(),
                () -> null,
                null,
                null
        );
        AuditDiffTemplate template = new AuditDiffTemplate(
                new AuditDiffEngine(props, new DefaultDiffSummaryFormatter()),
                dispatcher
        );

        int threads = 8;
        int loopsPerThread = 20;
        CountDownLatch startGate = new CountDownLatch(1);
        CountDownLatch doneLatch = new CountDownLatch(threads);
        List<Throwable> errors = new CopyOnWriteArrayList<>();

        for (int t = 0; t < threads; t++) {
            final int threadIndex = t;
            AsyncUtil.getExecutor().execute(() -> {
                try {
                    startGate.await();
                    for (int i = 0; i < loopsPerThread; i++) {
                        AuditDiffRecord record = template.diffAndRecord(
                                "PROFILE",
                                "id-" + threadIndex + "-" + i,
                                new ProfileEntity((long) i, "before-" + i),
                                new ProfileEntity((long) i, "after-" + threadIndex + "-" + i)
                        );
                        if (record == null || record.getItems().size() != 1) {
                            throw new AssertionError("并发 Diff 结果异常");
                        }
                    }
                } catch (Throwable ex) {
                    errors.add(ex);
                } finally {
                    doneLatch.countDown();
                }
            });
        }

        startGate.countDown();
        assertThat(doneLatch.await(10, TimeUnit.SECONDS)).isTrue();
        assertThat(errors).isEmpty();
        assertThat(storedCount.get()).isEqualTo(threads * loopsPerThread);
    }

    @Data
    @AllArgsConstructor
    @DiffObject(bizType = "PROFILE", name = "用户资料")
    static class ProfileEntity {
        private Long id;
        @DiffField(label = "昵称")
        private String nickname;
    }

    @Configuration(proxyBeanMethods = false)
    static class TxTestConfig {
        @Bean
        InMemoryTxManager inMemoryTxManager() {
            return new InMemoryTxManager();
        }
    }

    static class InMemoryTxManager extends AbstractPlatformTransactionManager {
        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
        }
    }
}
