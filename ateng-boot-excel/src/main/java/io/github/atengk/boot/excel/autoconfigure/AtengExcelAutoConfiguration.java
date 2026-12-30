package io.github.atengk.boot.excel.autoconfigure;

import io.github.atengk.boot.excel.async.AsyncExportTaskService;
import io.github.atengk.boot.excel.async.InMemoryAsyncExportTaskService;
import io.github.atengk.boot.excel.async.RedisAsyncExportTaskService;
import io.github.atengk.boot.excel.async.storage.ExportFileStorage;
import io.github.atengk.boot.excel.async.storage.LocalFileSystemStorage;
import io.github.atengk.boot.excel.metrics.ExcelMetricsRecorder;
import io.github.atengk.boot.excel.properties.ExcelProperties;
import io.github.atengk.boot.excel.spi.DictProvider;
import org.apache.fesod.sheet.FesodSheet;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * Excel 基础设施自动装配类
 *
 * @author Ateng
 * @since 2026-10-16
 */
@AutoConfiguration
@AutoConfigureAfter(name = {
        "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration",
        "org.springframework.boot.autoconfigure.context.MessageSourceAutoConfiguration"
})
@ConditionalOnClass(FesodSheet.class)
@ConditionalOnProperty(prefix = "ateng.boot.excel", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(ExcelProperties.class)
public class AtengExcelAutoConfiguration {

    /**
     * 静态门面与进程级策略对称生命周期守护器
     *
     * @return 生命周期守护 Bean
     */
    @Bean
    @ConditionalOnMissingBean
    public ExcelStaticFacadesLifecycle excelStaticFacadesLifecycle() {
        return new ExcelStaticFacadesLifecycle();
    }

    /**
     * 容器初始化完成后自动将受管配置、字典提供者、指标记录器及安全护栏注入静态门面并纳入生命周期托管
     *
     * @param properties              配置属性
     * @param dictProviderProvider    字典提供者 SPI
     * @param metricsRecorderProvider 低基数指标记录器 SPI
     * @param lifecycle               静态门面生命周期守护器
     * @return SmartInitializingSingleton 实例
     */
    @Bean
    @ConditionalOnMissingBean(name = "excelStaticFacadeInitializer")
    public SmartInitializingSingleton excelStaticFacadeInitializer(
            ExcelProperties properties,
            ObjectProvider<DictProvider> dictProviderProvider,
            ObjectProvider<ExcelMetricsRecorder> metricsRecorderProvider,
            ExcelStaticFacadesLifecycle lifecycle) {
        return () -> {
            if (properties != null) {
                lifecycle.registerProperties(properties);
            }
            if (dictProviderProvider != null) {
                dictProviderProvider.ifAvailable(lifecycle::registerDictProvider);
            }
            if (metricsRecorderProvider != null) {
                metricsRecorderProvider.ifAvailable(lifecycle::registerMetricsRecorder);
            }
        };
    }

    @Bean
    @ConditionalOnMissingBean(ExportFileStorage.class)
    @ConditionalOnProperty(prefix = "ateng.boot.excel.async-export", name = "enabled", havingValue = "true", matchIfMissing = true)
    public ExportFileStorage exportFileStorage(ExcelProperties properties) {
        return new LocalFileSystemStorage(properties);
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.data.redis.core.StringRedisTemplate")
    @ConditionalOnProperty(prefix = "ateng.boot.excel.async-export", name = "enabled", havingValue = "true", matchIfMissing = true)
    public static class RedisAsyncExportConfiguration {

        @Bean
        @ConditionalOnBean(StringRedisTemplate.class)
        @ConditionalOnMissingBean(AsyncExportTaskService.class)
        @ConditionalOnProperty(prefix = "ateng.boot.excel.async-export.redis", name = "enabled", havingValue = "true", matchIfMissing = true)
        public AsyncExportTaskService redisAsyncExportTaskService(
                ExcelProperties properties,
                StringRedisTemplate redisTemplate,
                ExportFileStorage fileStorage,
                ObjectProvider<Environment> environmentProvider) {
            return new RedisAsyncExportTaskService(properties, redisTemplate, fileStorage,
                    environmentProvider != null ? environmentProvider.getIfAvailable() : null);
        }
    }

    @Bean
    @ConditionalOnMissingBean(AsyncExportTaskService.class)
    @ConditionalOnProperty(prefix = "ateng.boot.excel.async-export", name = "enabled", havingValue = "true", matchIfMissing = true)
    public AsyncExportTaskService asyncExportTaskService(
            ExcelProperties properties,
            ExportFileStorage fileStorage,
            ObjectProvider<Environment> environmentProvider) {
        return new InMemoryAsyncExportTaskService(properties, fileStorage,
                environmentProvider != null ? environmentProvider.getIfAvailable() : null);
    }
}
