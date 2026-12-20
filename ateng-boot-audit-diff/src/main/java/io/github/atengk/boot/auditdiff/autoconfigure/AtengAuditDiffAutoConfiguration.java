package io.github.atengk.boot.auditdiff.autoconfigure;

import io.github.atengk.boot.auditdiff.core.AuditDiffDispatcher;
import io.github.atengk.boot.auditdiff.core.AuditDiffEngine;
import io.github.atengk.boot.auditdiff.exception.AuditDiffException;
import io.github.atengk.boot.auditdiff.exception.AuditDiffResultCode;
import io.github.atengk.boot.auditdiff.properties.AuditDiffProperties;
import io.github.atengk.boot.auditdiff.spi.AuditDiffOperatorProvider;
import io.github.atengk.boot.auditdiff.spi.AuditDiffStorageProvider;
import io.github.atengk.boot.auditdiff.spi.DefaultAuditDiffStorageProvider;
import io.github.atengk.boot.auditdiff.spi.DefaultDiffSummaryFormatter;
import io.github.atengk.boot.auditdiff.spi.DiffDictResolver;
import io.github.atengk.boot.auditdiff.spi.DiffFieldRedactor;
import io.github.atengk.boot.auditdiff.spi.DiffSummaryFormatter;
import io.github.atengk.boot.auditdiff.template.AuditDiffTemplate;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.util.StringUtils;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executor;

/**
 * 轻量显式对象级字段变更 Diff 自动装配配置类
 *
 * @author Ateng
 * @since 2026-12-14
 */
@AutoConfiguration(afterName = {
        "io.github.atengk.boot.core.autoconfigure.AtengCoreAutoConfiguration",
        "io.github.atengk.boot.core.autoconfigure.AtengAsyncAutoConfiguration",
        "org.springframework.boot.autoconfigure.task.TaskExecutionAutoConfiguration"
})
@ConditionalOnClass({AuditDiffTemplate.class, AuditDiffEngine.class})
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
     * 注册默认操作人解析 SPI（桥接 Core UserContextHolder）
     *
     * @return 默认操作人解析器实例
     */
    @Bean
    @ConditionalOnMissingBean(AuditDiffOperatorProvider.class)
    public AuditDiffOperatorProvider auditDiffOperatorProvider() {
        return () -> null;
    }

    /**
     * 注册默认审计记录存储保底实现（SLF4J 紧凑 JSON）
     *
     * @return 默认审计存储提供者实例
     */
    @Bean
    @ConditionalOnMissingBean(AuditDiffStorageProvider.class)
    public AuditDiffStorageProvider auditDiffStorageProvider() {
        return new DefaultAuditDiffStorageProvider();
    }

    /**
     * 注册纯无状态对象级字段比对计算引擎（自动装配可选批量字典 SPI 与动态遮蔽 SPI 链）
     *
     * @param summaryFormatter     摘要格式化器
     * @param dictResolverProvider 可选动态字典解析 SPI 提供者
     * @param redactorsProvider    有序动态遮蔽钩子 SPI 列表提供者
     * @return 比对计算引擎实例
     */
    @Bean
    @ConditionalOnMissingBean(AuditDiffEngine.class)
    public AuditDiffEngine auditDiffEngine(DiffSummaryFormatter summaryFormatter,
                                           ObjectProvider<DiffDictResolver> dictResolverProvider,
                                           ObjectProvider<List<DiffFieldRedactor>> redactorsProvider) {
        List<DiffFieldRedactor> redactors = redactorsProvider.getIfAvailable(Collections::emptyList);
        return new AuditDiffEngine(properties, summaryFormatter, dictResolverProvider.getIfAvailable(), redactors);
    }

    /**
     * 注册变更审计记录主线程上下文冻结与事务提交后异步分发协调器
     *
     * @param storageProvider  审计记录持久化 SPI
     * @param operatorProvider 操作人解析 SPI
     * @param eventPublisher   Spring 应用事件发布器
     * @param applicationContext Spring 上下文（用于按名称定位自定义 Executor Bean）
     * @return 分发协调器实例
     */
    @Bean
    @ConditionalOnMissingBean(AuditDiffDispatcher.class)
    public AuditDiffDispatcher auditDiffDispatcher(AuditDiffStorageProvider storageProvider,
                                                   AuditDiffOperatorProvider operatorProvider,
                                                   ApplicationEventPublisher eventPublisher,
                                                   ApplicationContext applicationContext) {
        Executor customExecutor = resolveCustomExecutor(applicationContext);
        return new AuditDiffDispatcher(properties, storageProvider, operatorProvider, eventPublisher, customExecutor);
    }

    /**
     * 注册对象变更审计唯一编程式主操作门面
     *
     * @param auditDiffEngine     比对计算引擎
     * @param auditDiffDispatcher 分发协调器
     * @return 主操作门面实例
     */
    @Bean
    @ConditionalOnMissingBean(AuditDiffTemplate.class)
    public AuditDiffTemplate auditDiffTemplate(AuditDiffEngine auditDiffEngine,
                                               AuditDiffDispatcher auditDiffDispatcher) {
        return new AuditDiffTemplate(auditDiffEngine, auditDiffDispatcher);
    }

    private Executor resolveCustomExecutor(ApplicationContext applicationContext) {
        String beanName = properties.getDispatch().getExecutorBeanName();
        if (!StringUtils.hasText(beanName)) {
            return null;
        }
        String trimmedName = beanName.trim();
        try {
            return applicationContext.getBean(trimmedName, Executor.class);
        } catch (BeansException ex) {
            throw new AuditDiffException(AuditDiffResultCode.CONFIG_INVALID,
                    "未找到配置指定的异步线程池 Bean [" + trimmedName + "]", ex);
        }
    }
}
