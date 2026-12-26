package io.github.atengk.boot.job.local.processor;

import io.github.atengk.boot.job.local.annotation.LocalJob;
import io.github.atengk.boot.job.local.enums.TriggerType;
import io.github.atengk.boot.job.local.handler.MethodInvokingJobHandler;
import io.github.atengk.boot.job.local.model.JobDefinition;
import io.github.atengk.boot.job.local.properties.JobLocalProperties;
import io.github.atengk.boot.job.local.registry.LocalJobRegistry;
import io.github.atengk.boot.job.local.util.DurationParser;
import io.github.atengk.boot.job.local.util.JobIdentitySupport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.EmbeddedValueResolverAware;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.util.ReflectionUtils;
import org.springframework.util.StringUtils;
import org.springframework.util.StringValueResolver;

import java.lang.reflect.Method;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * {@link LocalJob} 注解 Bean 后置处理器
 * <p>
 * 负责在 Spring 容器生命周期中扫描受管 Bean 上标注的 {@link LocalJob} 方法，解析 Spring 占位符、
 * 校验显式时区与纯手动任务声明，并将其注册到 {@link LocalJobRegistry}。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-25
 */
public class LocalJobAnnotationBeanPostProcessor implements BeanPostProcessor, SmartInitializingSingleton, EmbeddedValueResolverAware {

    private static final Logger log = LoggerFactory.getLogger(LocalJobAnnotationBeanPostProcessor.class);

    private final ObjectProvider<LocalJobRegistry> registryProvider;
    private final ObjectProvider<JobLocalProperties> propertiesProvider;
    private final List<Consumer<LocalJobRegistry>> pendingRegistrations = new CopyOnWriteArrayList<>();
    private StringValueResolver embeddedValueResolver;

    public LocalJobAnnotationBeanPostProcessor(ObjectProvider<LocalJobRegistry> registryProvider) {
        this(registryProvider, null);
    }

    public LocalJobAnnotationBeanPostProcessor(ObjectProvider<LocalJobRegistry> registryProvider,
                                               ObjectProvider<JobLocalProperties> propertiesProvider) {
        this.registryProvider = registryProvider;
        this.propertiesProvider = propertiesProvider;
    }

    @Override
    public void setEmbeddedValueResolver(StringValueResolver resolver) {
        this.embeddedValueResolver = resolver;
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
        Class<?> targetClass = AopUtils.getTargetClass(bean);
        ReflectionUtils.doWithMethods(targetClass, method -> {
            // 跳过编译器生成的桥接/合成方法，避免泛型接口实现类触发重复扫描注册
            if (method.isBridge() || method.isSynthetic()) {
                return;
            }
            LocalJob localJob = AnnotatedElementUtils.findMergedAnnotation(method, LocalJob.class);
            if (localJob != null) {
                processMethod(bean, targetClass, method, localJob);
            }
        });
        return bean;
    }

    private void processMethod(Object bean, Class<?> targetClass, Method method, LocalJob annotation) {
        String jobName = resolveJobName(targetClass, method, annotation);
        String resolvedCron = resolveText(annotation.cron());
        String resolvedFixedRate = resolveText(annotation.fixedRate());
        String resolvedFixedDelay = resolveText(annotation.fixedDelay());
        String resolvedInitialDelay = resolveText(annotation.initialDelay());
        String resolvedTimeout = resolveText(annotation.timeout());
        String resolvedSlowThreshold = resolveText(annotation.slowThreshold());
        String resolvedRetryInterval = resolveText(annotation.retryInterval());
        String resolvedLeaseTime = resolveText(annotation.clusterLockLeaseTime());
        String resolvedMinHoldTime = resolveText(annotation.clusterLockMinHoldTime());
        String resolvedFallback = resolveText(annotation.fallbackMethod());
        String resolvedDescription = resolveText(annotation.description());
        String resolvedZone = JobIdentitySupport.normalizeAndValidateZone(resolveText(annotation.zone()));
        Boolean resolvedAutoRenew = parseOptionalBoolean(jobName, resolveText(annotation.clusterLockAutoRenew()));

        TriggerType triggerType = resolveTriggerType(
                jobName, resolvedCron, resolvedFixedRate, resolvedFixedDelay, annotation.manual());

        Duration fixedRate = DurationParser.parse(resolvedFixedRate);
        Duration fixedDelay = DurationParser.parse(resolvedFixedDelay);
        Duration initialDelay = DurationParser.parse(resolvedInitialDelay);
        Duration timeout = DurationParser.parse(resolvedTimeout);
        Duration slowThreshold = DurationParser.parse(resolvedSlowThreshold);
        Duration retryInterval = DurationParser.parse(resolvedRetryInterval, Duration.ofSeconds(1));
        Duration leaseTime = DurationParser.parse(resolvedLeaseTime);
        Duration minHoldTime = DurationParser.parse(resolvedMinHoldTime);

        validateAnnotationDurationsAndRetries(jobName, annotation.maxRetries(), fixedRate, fixedDelay,
                initialDelay, timeout, slowThreshold, retryInterval, leaseTime, minHoldTime);

        JobDefinition definition = JobDefinition.builder()
                .jobName(jobName)
                .triggerType(triggerType)
                .cron(StringUtils.hasText(resolvedCron) ? resolvedCron : null)
                .fixedRate(fixedRate)
                .fixedDelay(fixedDelay)
                .initialDelay(initialDelay)
                .zone(resolvedZone)
                .strategy(annotation.strategy())
                .timeout(timeout)
                .slowThreshold(slowThreshold)
                .maxRetries(annotation.maxRetries())
                .retryInterval(retryInterval)
                .clusterLock(annotation.clusterLock())
                .clusterLockLeaseTime(leaseTime)
                .clusterLockMinHoldTime(minHoldTime)
                .clusterLockAutoRenew(resolvedAutoRenew)
                .fallbackMethod(StringUtils.hasText(resolvedFallback) ? resolvedFallback : null)
                .tenantConcurrency(annotation.tenantConcurrency() > 0 ? annotation.tenantConcurrency() : 1)
                .description(resolvedDescription != null ? resolvedDescription : "")
                .enabled(annotation.enabled())
                .tenantMode(annotation.tenantMode())
                .build();

        MethodInvokingJobHandler handler = new MethodInvokingJobHandler(bean, method);

        Consumer<LocalJobRegistry> registrationAction = registry -> {
            registry.register(definition, handler);
            log.info("Discovered @LocalJob on method [{}#{}] as job [{}] with trigger [{}]",
                    targetClass.getSimpleName(), method.getName(), jobName, definition.getTriggerType());
        };

        LocalJobRegistry registry = registryProvider != null ? registryProvider.getIfAvailable() : null;
        if (registry != null) {
            registrationAction.accept(registry);
        } else {
            log.debug("LocalJobRegistry not yet available for method [{}#{}], queuing for post-initialization",
                    targetClass.getSimpleName(), method.getName());
            pendingRegistrations.add(registrationAction);
        }
    }

    @Override
    public void afterSingletonsInstantiated() {
        if (!pendingRegistrations.isEmpty()) {
            LocalJobRegistry registry = registryProvider != null ? registryProvider.getIfAvailable() : null;
            if (registry != null) {
                log.info("Flushing {} queued @LocalJob registrations to LocalJobRegistry", pendingRegistrations.size());
                try {
                    for (Consumer<LocalJobRegistry> action : pendingRegistrations) {
                        // 与即时注册路径保持一致的 Fail-Fast 语义，不再吞咽重名/非法 Cron 等致命配置错误
                        action.accept(registry);
                    }
                } finally {
                    pendingRegistrations.clear();
                }
            } else {
                log.warn("LocalJobRegistry is still unavailable after all singletons instantiated!");
            }
        }
    }

    private String resolveText(String raw) {
        if (raw == null) {
            return null;
        }
        String resolved = (embeddedValueResolver != null && !raw.isEmpty())
                ? embeddedValueResolver.resolveStringValue(raw)
                : raw;
        return resolved != null ? resolved.trim() : null;
    }

    private String resolveJobName(Class<?> targetClass, Method method, LocalJob annotation) {
        String name = resolveText(annotation.name());
        if (StringUtils.hasText(name)) {
            return name;
        }
        String value = resolveText(annotation.value());
        if (StringUtils.hasText(value)) {
            return value;
        }
        return targetClass.getSimpleName() + "#" + method.getName();
    }

    private TriggerType resolveTriggerType(String jobName, String cron, String fixedRate, String fixedDelay, boolean manual) {
        int declaredTriggers = 0;
        TriggerType selected = null;
        if (StringUtils.hasText(cron)) {
            declaredTriggers++;
            selected = TriggerType.CRON;
        }
        if (StringUtils.hasText(fixedRate)) {
            declaredTriggers++;
            selected = TriggerType.FIXED_RATE;
        }
        if (StringUtils.hasText(fixedDelay)) {
            declaredTriggers++;
            selected = TriggerType.FIXED_DELAY;
        }
        if (manual) {
            declaredTriggers++;
            selected = TriggerType.MANUAL;
        }
        if (declaredTriggers > 1) {
            throw new IllegalArgumentException(
                    "Job [" + jobName + "] must declare at most one trigger source among [cron], [fixedRate], [fixedDelay], and [manual = true]"
            );
        }
        if (selected != null) {
            return selected;
        }
        JobLocalProperties props = propertiesProvider != null ? propertiesProvider.getIfAvailable() : null;
        JobLocalProperties.JobOverrideProperties override = (props != null && props.getJobs() != null)
                ? props.getJobs().get(jobName)
                : null;
        if (override != null) {
            if (StringUtils.hasText(override.getCron())) {
                return TriggerType.CRON;
            }
            if (override.getFixedRate() != null) {
                return TriggerType.FIXED_RATE;
            }
            if (override.getFixedDelay() != null) {
                return TriggerType.FIXED_DELAY;
            }
        }
        throw new IllegalArgumentException(
                "Job [" + jobName + "] must specify at least one of [cron], [fixedRate], or [fixedDelay], or declare manual = true"
        );
    }

    private void validateAnnotationDurationsAndRetries(String jobName,
                                                       int maxRetries,
                                                       Duration fixedRate,
                                                       Duration fixedDelay,
                                                       Duration initialDelay,
                                                       Duration timeout,
                                                       Duration slowThreshold,
                                                       Duration retryInterval,
                                                       Duration leaseTime,
                                                       Duration minHoldTime) {
        if (maxRetries < 0) {
            throw new IllegalArgumentException("Job [" + jobName + "] maxRetries must be >= 0, got: " + maxRetries);
        }
        if (fixedRate != null && (fixedRate.isZero() || fixedRate.isNegative())) {
            throw new IllegalArgumentException("Job [" + jobName + "] fixedRate must be positive, got: " + fixedRate);
        }
        if (fixedDelay != null && (fixedDelay.isZero() || fixedDelay.isNegative())) {
            throw new IllegalArgumentException("Job [" + jobName + "] fixedDelay must be positive, got: " + fixedDelay);
        }
        if (initialDelay != null && initialDelay.isNegative()) {
            throw new IllegalArgumentException("Job [" + jobName + "] initialDelay must not be negative, got: " + initialDelay);
        }
        if (timeout != null && (timeout.isZero() || timeout.isNegative())) {
            throw new IllegalArgumentException("Job [" + jobName + "] timeout must be positive, got: " + timeout);
        }
        if (slowThreshold != null && (slowThreshold.isZero() || slowThreshold.isNegative())) {
            throw new IllegalArgumentException("Job [" + jobName + "] slowThreshold must be positive, got: " + slowThreshold);
        }
        if (slowThreshold != null && timeout != null && slowThreshold.compareTo(timeout) >= 0) {
            throw new IllegalArgumentException(
                    "Job [" + jobName + "] slowThreshold (" + slowThreshold + ") must be strictly less than timeout (" + timeout + ")");
        }
        if (retryInterval != null && retryInterval.isNegative()) {
            throw new IllegalArgumentException("Job [" + jobName + "] retryInterval must not be negative, got: " + retryInterval);
        }
        if (leaseTime != null && (leaseTime.isZero() || leaseTime.isNegative())) {
            throw new IllegalArgumentException("Job [" + jobName + "] clusterLockLeaseTime must be positive, got: " + leaseTime);
        }
        if (minHoldTime != null && minHoldTime.isNegative()) {
            throw new IllegalArgumentException("Job [" + jobName + "] clusterLockMinHoldTime must not be negative, got: " + minHoldTime);
        }
        if (minHoldTime != null && leaseTime != null && minHoldTime.compareTo(leaseTime) > 0) {
            throw new IllegalArgumentException(
                    "Job [" + jobName + "] clusterLockMinHoldTime (" + minHoldTime + ") must not exceed clusterLockLeaseTime (" + leaseTime + ")");
        }
    }

    private Boolean parseOptionalBoolean(String jobName, String rawValue) {
        if (!StringUtils.hasText(rawValue)) {
            return null;
        }
        String normalized = rawValue.trim().toLowerCase();
        if ("true".equals(normalized)) {
            return Boolean.TRUE;
        }
        if ("false".equals(normalized)) {
            return Boolean.FALSE;
        }
        throw new IllegalArgumentException(
                "Job [" + jobName + "] has invalid clusterLockAutoRenew boolean value: [" + rawValue + "]");
    }
}
