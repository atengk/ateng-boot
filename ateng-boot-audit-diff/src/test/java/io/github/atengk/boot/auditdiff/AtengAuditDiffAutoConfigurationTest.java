package io.github.atengk.boot.auditdiff;

import io.github.atengk.boot.auditdiff.autoconfigure.AtengAuditDiffAutoConfiguration;
import io.github.atengk.boot.auditdiff.core.AuditDiffEngine;
import io.github.atengk.boot.auditdiff.properties.AuditDiffProperties;
import io.github.atengk.boot.auditdiff.spi.DefaultDiffSummaryFormatter;
import io.github.atengk.boot.auditdiff.spi.DiffSummaryFormatter;
import io.github.atengk.boot.auditdiff.template.AuditDiffTemplate;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link AtengAuditDiffAutoConfiguration} 防御性条件装配测试
 *
 * @author Ateng
 * @since 2026-12-14
 */
class AtengAuditDiffAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AtengAuditDiffAutoConfiguration.class));

    @Test
    void shouldAutoConfigureDefaultBeansWhenEnabled() {
        contextRunner
                .withPropertyValues(
                        "ateng.boot.audit-diff.default-scan-mode=ANNOTATED_ONLY",
                        "ateng.boot.audit-diff.treat-blank-as-null=true",
                        "ateng.boot.audit-diff.max-summary-length=300"
                )
                .run(context -> {
                    assertThat(context).hasSingleBean(AuditDiffProperties.class);
                    assertThat(context).hasSingleBean(DiffSummaryFormatter.class);
                    assertThat(context).hasSingleBean(AuditDiffEngine.class);
                    assertThat(context).hasSingleBean(AuditDiffTemplate.class);
                    assertThat(context.getBean(DiffSummaryFormatter.class)).isInstanceOf(DefaultDiffSummaryFormatter.class);
                    AuditDiffProperties props = context.getBean(AuditDiffProperties.class);
                    assertThat(props.isTreatBlankAsNull()).isTrue();
                    assertThat(props.getMaxSummaryLength()).isEqualTo(300);
                });
    }

    @Test
    void shouldBackOffWhenDisabled() {
        contextRunner
                .withPropertyValues("ateng.boot.audit-diff.enabled=false")
                .run(context -> {
                    assertThat(context).doesNotHaveBean(AuditDiffTemplate.class);
                    assertThat(context).doesNotHaveBean(AuditDiffEngine.class);
                    assertThat(context).doesNotHaveBean(DiffSummaryFormatter.class);
                });
    }

    @Test
    void shouldBackOffWhenCustomBeansProvided() {
        DiffSummaryFormatter customFormatter = (result, maxLen) -> "CUSTOM:" + result.getBizType();
        contextRunner
                .withBean(DiffSummaryFormatter.class, () -> customFormatter)
                .run(context -> assertThat(context.getBean(DiffSummaryFormatter.class)).isSameAs(customFormatter));

        AuditDiffEngine customEngine = new AuditDiffEngine(new AuditDiffProperties(), customFormatter);
        contextRunner
                .withBean(AuditDiffEngine.class, () -> customEngine)
                .run(context -> assertThat(context.getBean(AuditDiffEngine.class)).isSameAs(customEngine));

        AuditDiffTemplate customTemplate = new AuditDiffTemplate(customEngine);
        contextRunner
                .withBean(AuditDiffTemplate.class, () -> customTemplate)
                .run(context -> assertThat(context.getBean(AuditDiffTemplate.class)).isSameAs(customTemplate));
    }

    @Test
    void shouldFailFastOnInvalidConfiguration() {
        contextRunner
                .withPropertyValues("ateng.boot.audit-diff.max-depth=99")
                .run(context -> assertThat(context).hasFailed());

        contextRunner
                .withPropertyValues("ateng.boot.audit-diff.time-zone=Mars/Olympus")
                .run(context -> assertThat(context).hasFailed());
    }
}
