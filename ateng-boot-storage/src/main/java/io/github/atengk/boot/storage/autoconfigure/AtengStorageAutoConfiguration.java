package io.github.atengk.boot.storage.autoconfigure;

import io.github.atengk.boot.core.autoconfigure.AtengAsyncAutoConfiguration;
import io.github.atengk.boot.core.context.AsyncContextSnapshotProvider;
import io.github.atengk.boot.storage.aspect.StorageAspect;
import io.github.atengk.boot.storage.cleaner.StorageChunkCleaner;
import io.github.atengk.boot.storage.cleaner.StorageLifecycleCleaner;
import io.github.atengk.boot.storage.cleaner.StorageLifecycleLockProvider;
import io.github.atengk.boot.storage.context.StorageContextHolder;
import io.github.atengk.boot.storage.context.StorageTaskDecorator;
import io.github.atengk.boot.storage.controller.LocalStorageDownloadController;
import io.github.atengk.boot.storage.controller.LocalStorageUploadController;
import io.github.atengk.boot.storage.driver.S3ClientCustomizer;
import io.github.atengk.boot.storage.driver.S3Driver;
import io.github.atengk.boot.storage.driver.S3PresignerCustomizer;
import io.github.atengk.boot.storage.driver.StorageDriver;
import io.github.atengk.boot.storage.factory.StorageDriverFactory;
import io.github.atengk.boot.storage.guard.StorageGuard;
import io.github.atengk.boot.storage.health.StorageHealthIndicator;
import io.github.atengk.boot.storage.interceptor.StorageInterceptor;
import io.github.atengk.boot.storage.metrics.StorageMetricsRecorder;
import io.github.atengk.boot.storage.properties.StorageProperties;
import io.github.atengk.boot.storage.properties.StorageSourceProperties;
import io.github.atengk.boot.storage.template.StorageOperations;
import io.github.atengk.boot.storage.template.StorageTemplate;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.aop.PointcutAdvisor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.AutoConfigureBefore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Role;
import org.springframework.core.annotation.AnnotationAwareOrderComparator;
import org.springframework.core.task.TaskDecorator;
import org.springframework.scheduling.TaskScheduler;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * 存储基础设施自动装配类
 * <p>
 * 支持单源平铺与多源 {@code sources} 智能双模装配、单源 S3 连接池零重复复用与所有权隔离、
 * 可插拔拦截器链、纯依赖注入低基数可观测指标、AOP 组合元注解切面与五维异步上下文透传。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-17
 */
@AutoConfiguration
@AutoConfigureBefore(
        value = AtengAsyncAutoConfiguration.class,
        name = "io.github.atengk.boot.satoken.autoconfigure.AtengSaTokenAutoConfiguration"
)
@AutoConfigureAfter(
        value = StorageMetricsConfiguration.class,
        name = "io.github.atengk.boot.observability.autoconfigure.AtengHealthAutoConfiguration"
)
@ConditionalOnClass(StorageDriver.class)
@ConditionalOnProperty(prefix = "ateng.boot.storage", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(StorageProperties.class)
@Import(LocalStorageSaTokenWhitelistConfiguration.class)
public class AtengStorageAutoConfiguration {

    /**
     * 存储驱动单例工厂 Bean 装配
     * <p>
     * 顶层单源 {@code type=s3} 时自动复用容器内唯一 {@code S3Client} / {@code S3Presigner} Bean（支持用户自定义），
     * 彻底消除重复创建双套 HTTP 连接池与越权双重关闭风险；多源 {@code sources.*} 结合定制器 SPI 独立装配并由工厂纳管释放。
     * </p>
     */
    @Bean
    @ConditionalOnMissingBean(StorageDriverFactory.class)
    public StorageDriverFactory storageDriverFactory(StorageProperties properties, ApplicationContext applicationContext) {
        String primary = properties.getPrimary();
        if (primary == null || primary.isBlank()) {
            primary = "primary";
        }
        StorageDriverFactory factory = new StorageDriverFactory(primary);
        boolean hasAwsS3 = isAwsS3Present(applicationContext.getClassLoader());
        List<?> s3ClientCustomizers = hasAwsS3 ? S3BeanLookupHelper.findClientCustomizers(applicationContext) : Collections.emptyList();
        List<?> s3PresignerCustomizers = hasAwsS3 ? S3BeanLookupHelper.findPresignerCustomizers(applicationContext) : Collections.emptyList();

        // 1. 若配置了 sources 多源字典，逐源独立创建驱动
        Map<String, StorageSourceProperties> sources = properties.getSources();
        if (sources != null && !sources.isEmpty()) {
            for (Map.Entry<String, StorageSourceProperties> entry : sources.entrySet()) {
                factory.registerDriver(entry.getKey(), StorageDriverFactory.createDriver(
                        entry.getKey(),
                        entry.getValue(),
                        properties.getMaxChunkSize(),
                        properties.getMaxListKeys(),
                        null,
                        null,
                        s3ClientCustomizers,
                        s3PresignerCustomizers
                ));
            }
        }

        // 2. 若工厂中尚未精确注册 primary 键，使用顶层单源配置补齐（顶层为 s3 时复用容器内 S3Client / S3Presigner Bean）
        if (!factory.getAllDrivers().containsKey(primary)) {
            StorageSourceProperties fallbackSource = new StorageSourceProperties();
            fallbackSource.setType(properties.getType());
            fallbackSource.setLocal(properties.getLocal());
            fallbackSource.setS3(properties.getS3());

            Object sharedS3Client = null;
            Object sharedS3Presigner = null;
            if (hasAwsS3 && "s3".equalsIgnoreCase(properties.getType())) {
                sharedS3Client = S3BeanLookupHelper.findSingleS3Client(applicationContext);
                sharedS3Presigner = S3BeanLookupHelper.findSingleS3Presigner(applicationContext);
            }

            factory.registerDriver(primary, StorageDriverFactory.createDriver(
                    null,
                    fallbackSource,
                    properties.getMaxChunkSize(),
                    properties.getMaxListKeys(),
                    sharedS3Client,
                    sharedS3Presigner,
                    s3ClientCustomizers,
                    s3PresignerCustomizers
            ));
        }

        return factory;
    }

    /**
     * 默认主存储驱动 Bean 装配（从工厂获取 primary 驱动，保持单驱动注入 100% 向后兼容）
     */
    @Bean
    @ConditionalOnMissingBean(StorageDriver.class)
    public StorageDriver storageDriver(StorageDriverFactory factory) {
        return factory.getPrimaryDriver();
    }

    /**
     * 存储安全防卫与文件魔数嗅探器 Bean 装配（纯依赖注入可选指标记录器）
     */
    @Bean
    @ConditionalOnMissingBean(StorageGuard.class)
    public StorageGuard storageGuard(StorageProperties properties,
                                     ObjectProvider<StorageMetricsRecorder> metricsRecorderProvider) {
        StorageMetricsRecorder recorder = metricsRecorderProvider.getIfAvailable(() -> StorageMetricsRecorder.NOOP);
        return new StorageGuard(properties.getGuard(), recorder);
    }

    /**
     * 存储核心操作门面 Bean 装配
     */
    @Bean
    @ConditionalOnMissingBean(StorageOperations.class)
    public StorageTemplate storageTemplate(StorageDriver defaultDriver,
                                           StorageDriverFactory factory,
                                           StorageGuard storageGuard,
                                           StorageProperties properties,
                                           ObjectProvider<StorageMetricsRecorder> metricsRecorderProvider,
                                           ObjectProvider<StorageInterceptor> interceptorsProvider) {
        StorageTemplate template = new StorageTemplate(defaultDriver, factory);
        template.setStorageGuard(storageGuard);
        template.setMetricsRecorder(metricsRecorderProvider.getIfAvailable(() -> StorageMetricsRecorder.NOOP));
        template.setMaxPresignDuration(properties.getMaxPresignDuration());
        template.setMaxListKeys(properties.getMaxListKeys());
        List<StorageInterceptor> interceptors = new ArrayList<>();
        interceptorsProvider.orderedStream().forEach(interceptors::add);
        if (!interceptors.isEmpty()) {
            template.setInterceptors(interceptors);
        }
        return template;
    }

    /**
     * 声明式多存储源切换切面 Bean 装配
     */
    @Bean
    @ConditionalOnClass(Aspect.class)
    @ConditionalOnMissingBean(StorageAspect.class)
    public StorageAspect storageAspect() {
        return new StorageAspect();
    }

    /**
     * 声明式接口契约级 {@code @Storage} 补位切点通知器 Bean 装配（兼容 JDK 动态代理下仅标注于接口的场景）
     */
    @Bean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    @ConditionalOnClass(PointcutAdvisor.class)
    @ConditionalOnMissingBean(name = "storageInterfaceAnnotationAdvisor")
    public static PointcutAdvisor storageInterfaceAnnotationAdvisor() {
        return StorageAspect.createInterfacePointcutAdvisor();
    }

    /**
     * 存储上下文感知异步任务装饰器 Bean 装配
     */
    @Bean
    @ConditionalOnMissingBean(TaskDecorator.class)
    public StorageTaskDecorator storageTaskDecorator() {
        return new StorageTaskDecorator();
    }

    /**
     * 存储源异步上下文快照提供者 Bean 装配（接入 Core 五维异步上下文自动透传）
     */
    @Bean
    @ConditionalOnClass(AsyncContextSnapshotProvider.class)
    @ConditionalOnMissingBean(StorageContextHolder.StorageAsyncContextSnapshotProvider.class)
    public AsyncContextSnapshotProvider storageAsyncContextSnapshotProvider() {
        return new StorageContextHolder.StorageAsyncContextSnapshotProvider();
    }

    /**
     * 孤儿分片碎片生命周期治理与定时清理守护组件 Bean 装配
     */
    @Bean
    @ConditionalOnMissingBean(StorageChunkCleaner.class)
    @ConditionalOnProperty(prefix = "ateng.boot.storage.chunk-cleaner", name = "enabled", havingValue = "true", matchIfMissing = true)
    public StorageChunkCleaner storageChunkCleaner(
            StorageProperties properties,
            ObjectProvider<StorageDriverFactory> driverFactoryProvider,
            ObjectProvider<StorageDriver> defaultDriverProvider,
            ObjectProvider<TaskScheduler> taskSchedulerProvider,
            ObjectProvider<StorageLifecycleLockProvider> lockProvider,
            ObjectProvider<StorageMetricsRecorder> metricsRecorderProvider) {
        return new StorageChunkCleaner(
                properties, driverFactoryProvider, defaultDriverProvider, taskSchedulerProvider, lockProvider, metricsRecorderProvider);
    }

    /**
     * 通用可配置前缀对象 TTL 过期清理守护组件 Bean 装配（默认关闭，需显式开启）
     */
    @Bean
    @ConditionalOnMissingBean(StorageLifecycleCleaner.class)
    @ConditionalOnProperty(prefix = "ateng.boot.storage.lifecycle-cleaner", name = "enabled", havingValue = "true")
    public StorageLifecycleCleaner storageLifecycleCleaner(
            StorageProperties properties,
            ObjectProvider<StorageDriverFactory> driverFactoryProvider,
            ObjectProvider<StorageDriver> defaultDriverProvider,
            ObjectProvider<TaskScheduler> taskSchedulerProvider,
            ObjectProvider<StorageLifecycleLockProvider> lockProvider,
            ObjectProvider<StorageMetricsRecorder> metricsRecorderProvider) {
        return new StorageLifecycleCleaner(
                properties, driverFactoryProvider, defaultDriverProvider, taskSchedulerProvider, lockProvider, metricsRecorderProvider);
    }

    /**
     * S3 独立客户端静态嵌套配置类（支持用户自定义 S3Client / S3Presigner Bean 覆盖与 Customizer 扩展）
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(S3Client.class)
    @ConditionalOnProperty(prefix = "ateng.boot.storage", name = "type", havingValue = "s3")
    static class S3StorageConfiguration {

        @Bean
        @ConditionalOnMissingBean(S3Client.class)
        public S3Client s3Client(StorageProperties properties,
                                 ObjectProvider<S3ClientCustomizer> customizersProvider) {
            List<S3ClientCustomizer> customizers = new ArrayList<>();
            customizersProvider.orderedStream().forEach(customizers::add);
            return S3Driver.createS3Client(properties.getS3(), customizers);
        }

        @Bean
        @ConditionalOnMissingBean(S3Presigner.class)
        @ConditionalOnClass(S3Presigner.class)
        public S3Presigner s3Presigner(StorageProperties properties,
                                       ObjectProvider<S3PresignerCustomizer> customizersProvider) {
            List<S3PresignerCustomizer> customizers = new ArrayList<>();
            customizersProvider.orderedStream().forEach(customizers::add);
            return S3Driver.createS3Presigner(properties.getS3(), customizers);
        }
    }

    /**
     * 本地存储预签名下载与直传端点自动装配配置
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.web.servlet.DispatcherServlet")
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnProperty(prefix = "ateng.boot.storage.local", name = "endpoint-enabled", havingValue = "true", matchIfMissing = true)
    @Conditional(LocalStorageEndpointCondition.class)
    static class LocalStorageEndpointConfiguration {

        @Bean
        @ConditionalOnMissingBean(LocalStorageDownloadController.class)
        @ConditionalOnProperty(prefix = "ateng.boot.storage.local", name = "download-endpoint-enabled", havingValue = "true", matchIfMissing = true)
        public LocalStorageDownloadController localStorageDownloadController(
                StorageProperties properties,
                ObjectProvider<StorageDriverFactory> driverFactoryProvider,
                ObjectProvider<StorageDriver> defaultDriverProvider,
                ObjectProvider<StorageMetricsRecorder> metricsRecorderProvider,
                ObjectProvider<StorageInterceptor> interceptorsProvider) {
            return new LocalStorageDownloadController(
                    properties, driverFactoryProvider, defaultDriverProvider, metricsRecorderProvider, interceptorsProvider);
        }

        @Bean
        @ConditionalOnMissingBean(LocalStorageUploadController.class)
        @ConditionalOnProperty(prefix = "ateng.boot.storage.local", name = "upload-endpoint-enabled", havingValue = "true", matchIfMissing = true)
        public LocalStorageUploadController localStorageUploadController(
                StorageProperties properties,
                ObjectProvider<StorageDriver> defaultDriverProvider,
                ObjectProvider<StorageDriverFactory> driverFactoryProvider,
                ObjectProvider<StorageGuard> storageGuardProvider,
                ApplicationEventPublisher eventPublisher,
                ObjectProvider<StorageMetricsRecorder> metricsRecorderProvider,
                ObjectProvider<StorageInterceptor> interceptorsProvider) {
            return new LocalStorageUploadController(
                    properties, defaultDriverProvider.getIfAvailable(), driverFactoryProvider, storageGuardProvider,
                    eventPublisher, metricsRecorderProvider, interceptorsProvider);
        }
    }

    /**
     * Spring Boot Actuator 存储健康探针自动装配配置
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(HealthIndicator.class)
    @ConditionalOnProperty(prefix = "management.health.storage", name = "enabled", havingValue = "true", matchIfMissing = true)
    public static class StorageHealthIndicatorConfiguration {

        @Bean
        @ConditionalOnMissingBean(
                value = StorageHealthIndicator.class,
                type = "io.github.atengk.boot.observability.health.StorageHealthIndicator",
                name = "storageHealthIndicator"
        )
        public StorageHealthIndicator storageHealthIndicator(
                StorageProperties properties,
                ObjectProvider<StorageDriverFactory> driverFactoryProvider,
                ObjectProvider<StorageDriver> defaultDriverProvider) {
            Duration cacheTtl = (properties != null && properties.getHealth() != null)
                    ? properties.getHealth().getCacheTtl()
                    : Duration.ZERO;
            return new StorageHealthIndicator(driverFactoryProvider, defaultDriverProvider, cacheTtl);
        }
    }

    private static boolean isAwsS3Present(ClassLoader classLoader) {
        try {
            Class.forName("software.amazon.awssdk.services.s3.S3Client", false, classLoader);
            return true;
        } catch (Throwable ex) {
            return false;
        }
    }

    /**
     * 隔离类加载的 S3 容器 Bean 查找辅助类（确保在未引入 AWS SDK 时绝不触发 NoClassDefFoundError）
     */
    private static final class S3BeanLookupHelper {

        static Object findSingleS3Client(ApplicationContext ctx) {
            return ctx.getBeanProvider(S3Client.class).getIfUnique();
        }

        static Object findSingleS3Presigner(ApplicationContext ctx) {
            try {
                Class.forName("software.amazon.awssdk.services.s3.presigner.S3Presigner", false, ctx.getClassLoader());
                return ctx.getBeanProvider(S3Presigner.class).getIfUnique();
            } catch (Throwable ex) {
                return null;
            }
        }

        static List<S3ClientCustomizer> findClientCustomizers(ApplicationContext ctx) {
            List<S3ClientCustomizer> list = new ArrayList<>();
            ctx.getBeanProvider(S3ClientCustomizer.class).orderedStream().forEach(list::add);
            AnnotationAwareOrderComparator.sort(list);
            return list;
        }

        static List<S3PresignerCustomizer> findPresignerCustomizers(ApplicationContext ctx) {
            List<S3PresignerCustomizer> list = new ArrayList<>();
            ctx.getBeanProvider(S3PresignerCustomizer.class).orderedStream().forEach(list::add);
            AnnotationAwareOrderComparator.sort(list);
            return list;
        }
    }
}
