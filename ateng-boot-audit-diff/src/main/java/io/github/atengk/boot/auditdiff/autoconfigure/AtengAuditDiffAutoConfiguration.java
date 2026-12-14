package io.github.atengk.boot.auditdiff.autoconfigure;

import io.github.atengk.boot.auditdiff.core.AuditDiffEngine;
import io.github.atengk.boot.auditdiff.properties.AuditDiffProperties;
import io.github.atengk.boot.auditdiff.spi.DefaultDiffSummaryFormatter;
import io.github.atengk.boot.auditdiff.spi.DiffDictResolver;
import io.github.atengk.boot.auditdiff.spi.DiffSummaryFormatter;
import io.github.atengk.boot.auditdiff.template.AuditDiffTemplate;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * 轻量显式对象级字段变更 Diff 自动装配配置类
 *
 * @author Ateng
 * @since 2026-12-14
 */
@AutoConfiguration
@ConditionalOnProperty(prefix = "ateng.boot.audit-diff", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(AuditDiffProperties.class)
@RequiredArgsConstructor
public class AtengAuditDiffAutoConfiguration implements InitializingBean {

    private final AuditDiffProperties properties;

    /**
     * 启动期立即执行配置边界预检（Fail-Fast）
     */
    @Override
    public void afterPropertiesSet() {
        properties.validate();
    }

    /**
     * 注册默认人类可读变更摘要格式化器
     *
     * @return 默认摘要格式化器实例
     */
    @Bean
    @ConditionalOnMissingBean(DiffSummaryFormatter.class)
    public DiffSummaryFormatter diffSummaryFormatter() {
        return new DefaultDiffSummaryFormatter();
    }

    /**
     * 注册纯无状态对象级字段比对计算引擎（自动装配可选的批量字典解析 SPI）
     *
     * @param summaryFormatter     摘要格式化器
     * @param dictResolverProvider 可选动态字典解析 SPI 提供者
     * @return 比对计算引擎实例
     */
    @Bean
    @ConditionalOnMissingBean(AuditDiffEngine.class)
    public AuditDiffEngine auditDiffEngine(DiffSummaryFormatter summaryFormatter,
                                           ObjectProvider<DiffDictResolver> dictResolverProvider) {
        return new AuditDiffEngine(properties, summaryFormatter, dictResolverProvider.getIfAvailable());
    }

    /**
     * 注册对象变更审计唯一编程式主操作门面
     *
     * @param auditDiffEngine 比对计算引擎
     * @return 主操作门面实例
     */
    @Bean
    @ConditionalOnMissingBean(AuditDiffTemplate.class)
    public AuditDiffTemplate auditDiffTemplate(AuditDiffEngine auditDiffEngine) {
        return new AuditDiffTemplate(auditDiffEngine);
    }
}
