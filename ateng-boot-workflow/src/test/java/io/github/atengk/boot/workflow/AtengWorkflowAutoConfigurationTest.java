package io.github.atengk.boot.workflow;

import io.github.atengk.boot.workflow.autoconfigure.AtengWorkflowAutoConfiguration;
import io.github.atengk.boot.workflow.repository.memory.InMemoryWorkflowStore;
import io.github.atengk.boot.workflow.spi.WorkflowAssigneeResolver;
import io.github.atengk.boot.workflow.spi.WorkflowLockHandle;
import io.github.atengk.boot.workflow.spi.WorkflowLockProvider;
import io.github.atengk.boot.workflow.spi.WorkflowOperatorProvider;
import io.github.atengk.boot.workflow.spi.WorkflowTenantProvider;
import io.github.atengk.boot.workflow.template.WorkflowTemplate;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 工作流防御性自动装配上下文测试
 *
 * @author Ateng
 * @since 2026-12-14
 */
class AtengWorkflowAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AtengWorkflowAutoConfiguration.class));

    @Test
    void shouldAutoConfigureWithInMemoryFallbackByDefault() {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(WorkflowTemplate.class);
            assertThat(context).hasSingleBean(InMemoryWorkflowStore.class);
            assertThat(context).hasSingleBean(WorkflowTenantProvider.class);
            assertThat(context).hasSingleBean(WorkflowOperatorProvider.class);
            assertThat(context).hasSingleBean(WorkflowLockProvider.class);
        });
    }

    @Test
    void shouldBackOffWhenDisabled() {
        contextRunner.withPropertyValues("ateng.boot.workflow.enabled=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(WorkflowTemplate.class);
                    assertThat(context).doesNotHaveBean(InMemoryWorkflowStore.class);
                });
    }

    @Test
    void shouldFailFastWhenStorageModeDisallowsInMemoryWithoutPersistence() {
        contextRunner.withPropertyValues("ateng.boot.workflow.storage-mode=CUSTOM_ONLY")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void shouldFailFastOnInvalidTablePrefix() {
        contextRunner.withPropertyValues("ateng.boot.workflow.table-prefix=123bad;")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void shouldAllowCustomSpiOverride() {
        WorkflowLockProvider customLock = new WorkflowLockProvider() {
            @Override
            public WorkflowLockHandle tryLock(String tenantId, Long instanceId, Duration waitTimeout, Duration leaseTime) {
                return new WorkflowLockHandle("custom", "tok", 0);
            }

            @Override
            public void unlock(WorkflowLockHandle handle) {
            }
        };
        WorkflowAssigneeResolver customResolver = ctx -> List.of("custom-user");

        contextRunner
                .withBean(WorkflowLockProvider.class, () -> customLock)
                .withBean(WorkflowAssigneeResolver.class, () -> customResolver)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(WorkflowLockProvider.class)).isSameAs(customLock);
                    assertThat(context.getBean(WorkflowAssigneeResolver.class)).isSameAs(customResolver);
                });
    }
}
