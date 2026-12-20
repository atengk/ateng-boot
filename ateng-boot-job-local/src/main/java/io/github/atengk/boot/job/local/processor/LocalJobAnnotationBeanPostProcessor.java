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
        String resolvedRetryInterval = resolveText(annotation.retryInterval());
        String resolvedLeaseTime = resolveText(annotation.clusterLockLeaseTime());
        String resolvedMinHoldTime = resolveText(annotation.clusterLockMinHoldTime());
        String resolvedFallback = resolveText(annotation.fallbackMethod());
        String resolvedDescription = resolveText(annotation.description());
        String resolvedZone = JobIdentitySupport.normalizeAndValidateZone(resolveText(annotation.zone()));
        Boolean resolvedAutoRenew = parseOptionalBoolean(jobName, resolveText(annotation.clusterLockAutoRenew()));

        TriggerType triggerType = resolveTriggerType(
                jobName, resolvedCron, resolvedFixedRate, resolvedFixedDelay, annotation.manual());

        JobDefinition definition = JobDefinition.builder()
                .jobName(jobName)
                .triggerType(triggerType)
                .cron(StringUtils.hasText(resolvedCron) ? resolvedCron : null)
                .fixedRate(DurationParser.parse(resolvedFixedRate))
                .fixedDelay(DurationParser.parse(resolvedFixedDelay))
                .initialDelay(DurationParser.parse(resolvedInitialDelay))
                .zone(resolvedZone)
                .strategy(annotation.strategy())
                .timeout(DurationParser.parse(resolvedTimeout))
                .maxRetries(annotation.maxRetries())
                .retryInterval(DurationParser.parse(resolvedRetryInterval, Duration.ofSeconds(1)))
                .clusterLock(annotation.clusterLock())
                .clusterLockLeaseTime(DurationParser.parse(resolvedLeaseTime, Duration.ofMinutes(5)))
                .clusterLockMinHoldTime(DurationParser.parse(resolvedMinHoldTime))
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
                for (Consumer<LocalJobRegistry> action : pendingRegistrations) {
                    try {
                        action.accept(registry);
                    } catch (Throwable t) {
                        log.error("Failed to register queued @LocalJob: {}", t.getMessage(), t);
                    }
                }
                pendingRegistrations.clear();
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
        if (StringUtils.hasText(cron)) {
            return TriggerType.CRON;
        }
        if (StringUtils.hasText(fixedRate)) {
            return TriggerType.FIXED_RATE;
        }
        if (StringUtils.hasText(fixedDelay)) {
            return TriggerType.FIXED_DELAY;
        }
        if (manual) {
            return TriggerType.MANUAL;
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
