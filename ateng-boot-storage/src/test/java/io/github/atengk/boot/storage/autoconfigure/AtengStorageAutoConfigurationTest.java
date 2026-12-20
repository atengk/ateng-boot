package io.github.atengk.boot.storage.autoconfigure;

import io.github.atengk.boot.core.autoconfigure.AtengAsyncAutoConfiguration;
import io.github.atengk.boot.core.context.AsyncContextSnapshotProvider;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.satoken.interceptor.AtengSaTokenInterceptor;
import io.github.atengk.boot.satoken.processor.AnonymousUrlProcessor;
import io.github.atengk.boot.satoken.properties.SaTokenProperties;
import io.github.atengk.boot.satoken.spi.SaTokenWhitelistProvider;
import io.github.atengk.boot.storage.cleaner.StorageLifecycleCleaner;
import io.github.atengk.boot.storage.cleaner.StorageLifecycleLockProvider;
import io.github.atengk.boot.storage.context.StorageContextHolder;
import io.github.atengk.boot.storage.controller.LocalStorageDownloadController;
import io.github.atengk.boot.storage.controller.LocalStorageUploadController;
import io.github.atengk.boot.storage.driver.LocalDriver;
import io.github.atengk.boot.storage.driver.StorageDriver;
import io.github.atengk.boot.storage.exception.StorageException;
import io.github.atengk.boot.storage.guard.StorageGuard;
import io.github.atengk.boot.storage.health.StorageHealthIndicator;
import io.github.atengk.boot.storage.model.StorageLifecycleCleanupSummary;
import io.github.atengk.boot.storage.properties.StorageProperties;
import io.github.atengk.boot.storage.template.StorageOperations;
import io.github.atengk.boot.storage.template.StorageTemplate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.AutoConfigureBefore;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * AtengStorageAutoConfiguration 自动装配测试
 *
 * @author Ateng
 * @since 2026-10-17
 */
@DisplayName("AtengStorageAutoConfiguration 自动装配测试")
class AtengStorageAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AtengStorageAutoConfiguration.class));

    @Test
    @DisplayName("默认非 Web 配置下自动装配 StorageDriver 与 StorageTemplate Bean")
    void testDefaultAutoConfiguration() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(StorageDriver.class);
            assertThat(context).hasSingleBean(StorageOperations.class);
            assertThat(context).hasSingleBean(StorageTemplate.class);
            assertThat(context).hasSingleBean(StorageProperties.class);
            assertThat(context).hasSingleBean(StorageGuard.class);
            assertThat(context).doesNotHaveBean(LocalStorageDownloadController.class);
        });
    }

    @Test
    @DisplayName("Servlet Web 环境下自动装配 LocalStorageDownloadController 端点")
    void testWebAutoConfiguration() {
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengStorageAutoConfiguration.class))
                .run(context -> {
                    assertThat(context).hasSingleBean(StorageDriver.class);
                    assertThat(context).hasSingleBean(StorageTemplate.class);
                    assertThat(context).hasSingleBean(LocalStorageDownloadController.class);
                });
    }

    @Test
    @DisplayName("配置 ateng.boot.storage.enabled=false 时禁用自动装配")
    void testDisabledAutoConfiguration() {
        contextRunner
                .withPropertyValues("ateng.boot.storage.enabled=false")
                .run(context -> {
                    assertThat(context).doesNotHaveBean(StorageDriver.class);
                    assertThat(context).doesNotHaveBean(StorageOperations.class);
                    assertThat(context).doesNotHaveBean(StorageTemplate.class);
                    assertThat(context).doesNotHaveBean(LocalStorageDownloadController.class);
                });
    }

    @Test
    @DisplayName("用户自定义 StorageDriver 时不会被自动装配覆盖")
    void testCustomDriverTakesPrecedence(@TempDir Path tempDir) {
        contextRunner
                .withUserConfiguration(CustomDriverConfig.class)
                .withPropertyValues("test.custom.dir=" + tempDir.toString())
                .run(context -> {
                    assertThat(context).hasSingleBean(StorageDriver.class);
                    StorageDriver driver = context.getBean(StorageDriver.class);
                    assertThat(driver).isInstanceOf(LocalDriver.class);
                });
    }

    @Test
    @DisplayName("配置 ateng.boot.storage.type=s3 时自动装配 S3Client、S3Presigner 与 S3Driver")
    void testS3AutoConfiguration() {
        contextRunner
                .withPropertyValues(
                        "ateng.boot.storage.type=s3",
                        "ateng.boot.storage.s3.bucket=test-bucket",
                        "ateng.boot.storage.s3.endpoint=http://127.0.0.1:9000",
                        "ateng.boot.storage.s3.access-key=minioadmin",
                        "ateng.boot.storage.s3.secret-key=minioadmin",
                        "ateng.boot.storage.s3.region=us-east-1"
                )
                .run(context -> {
                    assertThat(context).hasSingleBean(software.amazon.awssdk.services.s3.S3Client.class);
                    assertThat(context).hasSingleBean(software.amazon.awssdk.services.s3.presigner.S3Presigner.class);
                    assertThat(context).hasSingleBean(StorageDriver.class);
                    assertThat(context.getBean(StorageDriver.class)).isInstanceOf(io.github.atengk.boot.storage.driver.S3Driver.class);
                    assertThat(context).hasSingleBean(StorageTemplate.class);
                    assertThat(context).doesNotHaveBean(LocalStorageDownloadController.class);
                });
    }

    @Test
    @DisplayName("配置多源 sources 模式下自动装配 StorageDriverFactory、StorageAspect 与 StorageTaskDecorator")
    void testMultiSourceAutoConfiguration(@TempDir Path tempDir1, @TempDir Path tempDir2) {
        contextRunner
                .withPropertyValues(
                        "ateng.boot.storage.primary=source1",
                        "ateng.boot.storage.sources.source1.type=local",
                        "ateng.boot.storage.sources.source1.local.base-path=" + tempDir1.toString(),
                        "ateng.boot.storage.sources.source2.type=local",
                        "ateng.boot.storage.sources.source2.local.base-path=" + tempDir2.toString()
                )
                .run(context -> {
                    assertThat(context).hasSingleBean(io.github.atengk.boot.storage.factory.StorageDriverFactory.class);
                    io.github.atengk.boot.storage.factory.StorageDriverFactory factory =
                            context.getBean(io.github.atengk.boot.storage.factory.StorageDriverFactory.class);
                    assertThat(factory.getPrimary()).isEqualTo("source1");
                    assertThat(factory.containsDriver("source1")).isTrue();
                    assertThat(factory.containsDriver("source2")).isTrue();

                    assertThat(context).hasSingleBean(StorageDriver.class);
                    assertThat(context).hasSingleBean(StorageTemplate.class);
                    assertThat(context).hasSingleBean(io.github.atengk.boot.storage.aspect.StorageAspect.class);
                    assertThat(context).hasSingleBean(io.github.atengk.boot.storage.context.StorageTaskDecorator.class);
                });
    }

    @Test
    @DisplayName("配置 ateng.boot.storage.max-chunk-size 时正确绑定 DataSize 并透传至 LocalDriver")
    void testMaxChunkSizeBindingAndPropagation(@TempDir Path tempDir) {
        contextRunner
                .withPropertyValues(
                        "ateng.boot.storage.type=local",
                        "ateng.boot.storage.local.base-path=" + tempDir.toString(),
                        "ateng.boot.storage.max-chunk-size=25MB"
                )
                .run(context -> {
                    StorageProperties props = context.getBean(StorageProperties.class);
                    assertThat(props.getMaxChunkSize()).isEqualTo(org.springframework.util.unit.DataSize.ofMegabytes(25));
                    LocalDriver localDriver = (LocalDriver) context.getBean(StorageDriver.class);
                    assertThat(localDriver.getMaxChunkSizeBytes()).isEqualTo(25L * 1024 * 1024);
                });
    }

    @AfterEach
    void clearContextHolders() {
        MDC.clear();
        UserContextHolder.clear();
        TenantContextHolder.clear();
        StorageContextHolder.clear();
    }

    @Test
    @DisplayName("AtengStorageAutoConfiguration 显式标注 @AutoConfigureBefore(AtengAsyncAutoConfiguration.class)")
    void testAutoConfigureBeforeAtengAsyncAutoConfiguration() {
        AutoConfigureBefore annotation = AtengStorageAutoConfiguration.class.getAnnotation(AutoConfigureBefore.class);
        assertThat(annotation).isNotNull();
        assertThat(annotation.value()).contains(AtengAsyncAutoConfiguration.class);
    }

    @Test
    @DisplayName("联动 AtengAsyncAutoConfiguration 自动注册 AsyncContextSnapshotProvider 并实现五维上下文透传与彻底清理")
    void testFiveDimensionalAsyncContextPropagationWithCoreAutoConfiguration() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengAsyncAutoConfiguration.class, AtengStorageAutoConfiguration.class))
                .withPropertyValues(
                        "ateng.boot.async.core-pool-size=1",
                        "ateng.boot.async.max-pool-size=1"
                )
                .run(context -> {
                    assertThat(context).hasBean("storageAsyncContextSnapshotProvider");
                    assertThat(context.getBean(AsyncContextSnapshotProvider.class))
                            .isInstanceOf(StorageContextHolder.StorageAsyncContextSnapshotProvider.class);

                    record CapturedContext(
                            String traceId,
                            String userId,
                            String tenantId,
                            boolean ignoreTenant,
                            String storageSource
                    ) {}

                    Executor taskExecutor = context.getBean("taskExecutor", Executor.class);

                    MDC.put("traceId", "trace-5d-001");
                    UserContextHolder.setUserId("user-1001");
                    TenantContextHolder.setTenantId("tenant-2002");
                    TenantContextHolder.setIgnoreTenant(true);
                    StorageContextHolder.set("minio-secure");

                    CapturedContext propagated = CompletableFuture.supplyAsync(() -> new CapturedContext(
                            MDC.get("traceId"),
                            UserContextHolder.getUserId(),
                            TenantContextHolder.getTenantId(),
                            TenantContextHolder.isIgnoreTenant(),
                            StorageContextHolder.getDataSource()
                    ), taskExecutor).get(5, TimeUnit.SECONDS);

                    assertThat(propagated).isEqualTo(new CapturedContext(
                            "trace-5d-001", "user-1001", "tenant-2002", true, "minio-secure"));

                    // 清理父线程所有上下文后复用同一单线程，验证工作线程 ThreadLocal 被彻底清理无残留
                    MDC.clear();
                    UserContextHolder.clear();
                    TenantContextHolder.clear();
                    StorageContextHolder.clear();

                    CapturedContext afterCleanup = CompletableFuture.supplyAsync(() -> new CapturedContext(
                            MDC.get("traceId"),
                            UserContextHolder.getExplicit(),
                            TenantContextHolder.getExplicit(),
                            TenantContextHolder.isIgnoreTenant(),
                            StorageContextHolder.getDataSource()
                    ), taskExecutor).get(5, TimeUnit.SECONDS);

                    assertThat(afterCleanup).isEqualTo(new CapturedContext(null, null, null, false, null));
                });
    }

    @Test
    @DisplayName("混合多源主源为 S3 且包含命名 local 副源时自动挂载本地预签名下载与直传端点")
    void testMixedS3PrimaryWithLocalSecondaryMountsLocalEndpoints(@TempDir Path archiveDir) {
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengStorageAutoConfiguration.class))
                .withPropertyValues(
                        "ateng.boot.storage.type=s3",
                        "ateng.boot.storage.primary=s3Main",
                        "ateng.boot.storage.sources.s3Main.type=s3",
                        "ateng.boot.storage.sources.s3Main.s3.bucket=primary-bucket",
                        "ateng.boot.storage.sources.s3Main.s3.endpoint=http://127.0.0.1:9000",
                        "ateng.boot.storage.sources.s3Main.s3.access-key=minioadmin",
                        "ateng.boot.storage.sources.s3Main.s3.secret-key=minioadmin",
                        "ateng.boot.storage.sources.s3Main.s3.region=us-east-1",
                        "ateng.boot.storage.sources.localArchive.type=local",
                        "ateng.boot.storage.sources.localArchive.local.base-path=" + archiveDir,
                        "ateng.boot.storage.sources.localArchive.local.domain=http://localhost:8080",
                        "ateng.boot.storage.sources.localArchive.local.secret-key=archive-key-2026"
                )
                .run(context -> {
                    StorageProperties props = context.getBean(StorageProperties.class);
                    assertThat(props.getLocal().isEndpointEnabled()).isTrue();
                    assertThat(context).hasSingleBean(LocalStorageDownloadController.class);
                    assertThat(context).hasSingleBean(LocalStorageUploadController.class);
                    assertThat(context.getBean(StorageDriver.class))
                            .isInstanceOf(io.github.atengk.boot.storage.driver.S3Driver.class);
                });
    }

    @Test
    @DisplayName("纯 S3 单源或全 S3 多源在 Servlet Web 环境下不挂载本地预签名下载与直传端点")
    void testPureS3WebDoesNotMountLocalEndpoints() {
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengStorageAutoConfiguration.class))
                .withPropertyValues(
                        "ateng.boot.storage.type=s3",
                        "ateng.boot.storage.s3.bucket=test-bucket",
                        "ateng.boot.storage.s3.endpoint=http://127.0.0.1:9000",
                        "ateng.boot.storage.s3.access-key=minioadmin",
                        "ateng.boot.storage.s3.secret-key=minioadmin",
                        "ateng.boot.storage.s3.region=us-east-1"
                )
                .run(context -> {
                    assertThat(context).doesNotHaveBean(LocalStorageDownloadController.class);
                    assertThat(context).doesNotHaveBean(LocalStorageUploadController.class);
                });

        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengStorageAutoConfiguration.class))
                .withPropertyValues(
                        "ateng.boot.storage.primary=s3Main",
                        "ateng.boot.storage.sources.s3Main.type=s3",
                        "ateng.boot.storage.sources.s3Main.s3.bucket=bucket-a",
                        "ateng.boot.storage.sources.s3Main.s3.endpoint=http://127.0.0.1:9000",
                        "ateng.boot.storage.sources.s3Main.s3.access-key=minioadmin",
                        "ateng.boot.storage.sources.s3Main.s3.secret-key=minioadmin",
                        "ateng.boot.storage.sources.s3Main.s3.region=us-east-1",
                        "ateng.boot.storage.sources.s3Backup.type=s3",
                        "ateng.boot.storage.sources.s3Backup.s3.bucket=bucket-b",
                        "ateng.boot.storage.sources.s3Backup.s3.endpoint=http://127.0.0.1:9000",
                        "ateng.boot.storage.sources.s3Backup.s3.access-key=minioadmin",
                        "ateng.boot.storage.sources.s3Backup.s3.secret-key=minioadmin",
                        "ateng.boot.storage.sources.s3Backup.s3.region=us-east-1"
                )
                .run(context -> {
                    assertThat(context).doesNotHaveBean(LocalStorageDownloadController.class);
                    assertThat(context).doesNotHaveBean(LocalStorageUploadController.class);
                });
    }

    @Test
    @DisplayName("配置 ateng.boot.storage.local.endpoint-enabled=false 时单源与混合多源均禁用本地端点装配")
    void testLocalEndpointDisabledSuppressesBothControllers(@TempDir Path archiveDir) {
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengStorageAutoConfiguration.class))
                .withPropertyValues(
                        "ateng.boot.storage.type=local",
                        "ateng.boot.storage.local.base-path=" + archiveDir,
                        "ateng.boot.storage.local.endpoint-enabled=false"
                )
                .run(context -> {
                    assertThat(context).doesNotHaveBean(LocalStorageDownloadController.class);
                    assertThat(context).doesNotHaveBean(LocalStorageUploadController.class);
                });

        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengStorageAutoConfiguration.class))
                .withPropertyValues(
                        "ateng.boot.storage.primary=s3Main",
                        "ateng.boot.storage.local.endpoint-enabled=false",
                        "ateng.boot.storage.sources.s3Main.type=s3",
                        "ateng.boot.storage.sources.s3Main.s3.bucket=primary-bucket",
                        "ateng.boot.storage.sources.s3Main.s3.endpoint=http://127.0.0.1:9000",
                        "ateng.boot.storage.sources.s3Main.s3.access-key=minioadmin",
                        "ateng.boot.storage.sources.s3Main.s3.secret-key=minioadmin",
                        "ateng.boot.storage.sources.s3Main.s3.region=us-east-1",
                        "ateng.boot.storage.sources.localArchive.type=local",
                        "ateng.boot.storage.sources.localArchive.local.base-path=" + archiveDir
                )
                .run(context -> {
                    assertThat(context).doesNotHaveBean(LocalStorageDownloadController.class);
                    assertThat(context).doesNotHaveBean(LocalStorageUploadController.class);
                });
    }

    @Configuration
    static class CustomDriverConfig {
        @Bean
        public StorageDriver customStorageDriver() {
            return new LocalDriver(System.getProperty("java.io.tmpdir"));
        }
    }

    @Test
    @DisplayName("支持单独关闭 upload-endpoint-enabled 或 download-endpoint-enabled 以便上层自建 API 权限控制")
    void testIndependentEndpointEnabledSwitches(@TempDir Path archiveDir) {
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengStorageAutoConfiguration.class))
                .withPropertyValues(
                        "ateng.boot.storage.type=local",
                        "ateng.boot.storage.local.base-path=" + archiveDir,
                        "ateng.boot.storage.local.upload-endpoint-enabled=false"
                )
                .run(context -> {
                    assertThat(context).hasSingleBean(LocalStorageDownloadController.class);
                    assertThat(context).doesNotHaveBean(LocalStorageUploadController.class);
                });

        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengStorageAutoConfiguration.class))
                .withPropertyValues(
                        "ateng.boot.storage.type=local",
                        "ateng.boot.storage.local.base-path=" + archiveDir,
                        "ateng.boot.storage.local.download-endpoint-enabled=false"
                )
                .run(context -> {
                    assertThat(context).doesNotHaveBean(LocalStorageDownloadController.class);
                    assertThat(context).hasSingleBean(LocalStorageUploadController.class);
                });
    }

    @Test
    @DisplayName("默认不注册 Sa-Token 白名单提供者；显式开启开关时分别按需注册并规范化路径")
    void testSaTokenWhitelistOptInSwitches(@TempDir Path archiveDir) {
        // 1. 默认均关闭（向后兼容不放宽安全边界）
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengStorageAutoConfiguration.class))
                .withPropertyValues(
                        "ateng.boot.storage.type=local",
                        "ateng.boot.storage.local.base-path=" + archiveDir
                )
                .run(context -> {
                    assertThat(context).doesNotHaveBean(SaTokenWhitelistProvider.class);
                });

        // 2. 仅开启下载白名单并自定义端点路径（验证前导斜杠补齐与尾斜杠剔除）
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengStorageAutoConfiguration.class))
                .withPropertyValues(
                        "ateng.boot.storage.type=local",
                        "ateng.boot.storage.local.base-path=" + archiveDir,
                        "ateng.boot.storage.local.download-endpoint=files/download/",
                        "ateng.boot.storage.local.whitelist-presigned-download=true"
                )
                .run(context -> {
                    assertThat(context).hasBean("localStorageDownloadWhitelistProvider");
                    assertThat(context).doesNotHaveBean("localStorageUploadWhitelistProvider");
                    SaTokenWhitelistProvider provider = context.getBean("localStorageDownloadWhitelistProvider", SaTokenWhitelistProvider.class);
                    assertThat(provider.getWhitelist()).containsExactly("/files/download");
                });

        // 3. 仅开启上传白名单
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengStorageAutoConfiguration.class))
                .withPropertyValues(
                        "ateng.boot.storage.type=local",
                        "ateng.boot.storage.local.base-path=" + archiveDir,
                        "ateng.boot.storage.local.upload-endpoint=/custom/upload",
                        "ateng.boot.storage.local.whitelist-presigned-upload=true"
                )
                .run(context -> {
                    assertThat(context).doesNotHaveBean("localStorageDownloadWhitelistProvider");
                    assertThat(context).hasBean("localStorageUploadWhitelistProvider");
                    SaTokenWhitelistProvider provider = context.getBean("localStorageUploadWhitelistProvider", SaTokenWhitelistProvider.class);
                    assertThat(provider.getWhitelist()).containsExactly("/custom/upload");
                });

        // 4. 对应端点被禁用或纯 S3 模式下，即使白名单开关为 true 也不注册白名单提供者
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengStorageAutoConfiguration.class))
                .withPropertyValues(
                        "ateng.boot.storage.type=local",
                        "ateng.boot.storage.local.base-path=" + archiveDir,
                        "ateng.boot.storage.local.download-endpoint-enabled=false",
                        "ateng.boot.storage.local.upload-endpoint-enabled=false",
                        "ateng.boot.storage.local.whitelist-presigned-download=true",
                        "ateng.boot.storage.local.whitelist-presigned-upload=true"
                )
                .run(context -> assertThat(context).doesNotHaveBean(SaTokenWhitelistProvider.class));

        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengStorageAutoConfiguration.class))
                .withPropertyValues(
                        "ateng.boot.storage.type=s3",
                        "ateng.boot.storage.s3.bucket=test-bucket",
                        "ateng.boot.storage.s3.endpoint=http://127.0.0.1:9000",
                        "ateng.boot.storage.s3.access-key=minioadmin",
                        "ateng.boot.storage.s3.secret-key=minioadmin",
                        "ateng.boot.storage.s3.region=us-east-1",
                        "ateng.boot.storage.local.whitelist-presigned-download=true",
                        "ateng.boot.storage.local.whitelist-presigned-upload=true"
                )
                .run(context -> assertThat(context).doesNotHaveBean(SaTokenWhitelistProvider.class));
    }

    @Test
    @DisplayName("下载与上传端点同路径且白名单开关一开一关时启动快速失败防穿透")
    void testSameEndpointPathWhitelistConflictFailsFast(@TempDir Path archiveDir) {
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengStorageAutoConfiguration.class))
                .withPropertyValues(
                        "ateng.boot.storage.type=local",
                        "ateng.boot.storage.local.base-path=" + archiveDir,
                        "ateng.boot.storage.local.download-endpoint=/storage/local/shared",
                        "ateng.boot.storage.local.upload-endpoint=/storage/local/shared/",
                        "ateng.boot.storage.local.whitelist-presigned-download=true",
                        "ateng.boot.storage.local.whitelist-presigned-upload=false"
                )
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalStateException.class)
                            .hasStackTraceContaining("同路径");
                });

        // 若两者同时开启白名单，或上传端点已单独关闭，则不构成意外穿透可正常启动
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengStorageAutoConfiguration.class))
                .withPropertyValues(
                        "ateng.boot.storage.type=local",
                        "ateng.boot.storage.local.base-path=" + archiveDir,
                        "ateng.boot.storage.local.download-endpoint=/storage/local/shared",
                        "ateng.boot.storage.local.upload-endpoint=/storage/local/shared",
                        "ateng.boot.storage.local.upload-endpoint-enabled=false",
                        "ateng.boot.storage.local.whitelist-presigned-download=true",
                        "ateng.boot.storage.local.whitelist-presigned-upload=false"
                )
                .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    @DisplayName("未引入 ateng-boot-satoken 类路径时隔离类加载不触发 NoClassDefFoundError")
    void testWithoutSaTokenClasspathIsolation(@TempDir Path archiveDir) {
        FilteredClassLoader withoutSaToken = new FilteredClassLoader(
                candidate -> candidate.startsWith("io.github.atengk.boot.satoken.")
                        || candidate.startsWith("cn.dev33.satoken."));

        new WebApplicationContextRunner()
                .withClassLoader(withoutSaToken)
                .withConfiguration(AutoConfigurations.of(AtengStorageAutoConfiguration.class))
                .withPropertyValues(
                        "ateng.boot.storage.type=local",
                        "ateng.boot.storage.local.base-path=" + archiveDir,
                        "ateng.boot.storage.local.whitelist-presigned-download=true",
                        "ateng.boot.storage.local.whitelist-presigned-upload=true"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(LocalStorageDownloadController.class);
                    assertThat(context).hasSingleBean(LocalStorageUploadController.class);
                });
    }

    @Test
    @DisplayName("联合 AnonymousUrlProcessor 时与业务自定义白名单叠加汇聚生效")
    void testIntegrationWithAtengSaTokenAndCustomWhitelistProvider(@TempDir Path archiveDir) {
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengStorageAutoConfiguration.class))
                .withUserConfiguration(SaTokenWhitelistBridgeTestConfig.class, CustomBusinessWhitelistConfig.class)
                .withPropertyValues(
                        "ateng.boot.storage.type=local",
                        "ateng.boot.storage.local.base-path=" + archiveDir,
                        "ateng.boot.storage.local.download-endpoint=/api/storage/download",
                        "ateng.boot.storage.local.whitelist-presigned-download=true",
                        "ateng.boot.storage.local.whitelist-presigned-upload=false",
                        "ateng.boot.satoken.interceptor.check-login=true"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    AtengSaTokenInterceptor interceptor = context.getBean(AtengSaTokenInterceptor.class);
                    assertThat(interceptor.isWhitelisted("/api/storage/download")).isTrue();
                    assertThat(interceptor.isWhitelisted("/custom/public/ping")).isTrue();
                    assertThat(interceptor.isWhitelisted("/storage/local/upload")).isFalse();
                });
    }

    @Configuration
    @EnableConfigurationProperties(SaTokenProperties.class)
    static class SaTokenWhitelistBridgeTestConfig {
        @Bean
        public AtengSaTokenInterceptor atengSaTokenInterceptor(SaTokenProperties properties) {
            return new AtengSaTokenInterceptor(properties);
        }

        @Bean
        public AnonymousUrlProcessor anonymousUrlProcessor(
                ApplicationContext applicationContext,
                SaTokenProperties properties,
                AtengSaTokenInterceptor interceptor,
                ObjectProvider<SaTokenWhitelistProvider> providers) {
            return new AnonymousUrlProcessor(applicationContext, properties, interceptor, providers);
        }
    }

    @Configuration
    static class CustomBusinessWhitelistConfig {
        @Bean
        public SaTokenWhitelistProvider customBusinessWhitelistProvider() {
            return () -> Set.of("/custom/public/ping");
        }
    }

    @Test
    @DisplayName("AtengStorageAutoConfiguration 显式声明 @AutoConfigureAfter(AtengHealthAutoConfiguration)")
    void testAutoConfigureAfterAtengHealthAutoConfiguration() {
        AutoConfigureAfter annotation = AtengStorageAutoConfiguration.class.getAnnotation(AutoConfigureAfter.class);
        assertThat(annotation).isNotNull();
        assertThat(annotation.name())
                .contains("io.github.atengk.boot.observability.autoconfigure.AtengHealthAutoConfiguration");
    }

    @Test
    @DisplayName("类路径不存在 ateng-boot-observability 时，独立正常装配基础 StorageHealthIndicator 且零类加载异常")
    void testStorageHealthIndicatorWithoutObservabilityClasspath(@TempDir Path tempDir) {
        FilteredClassLoader withoutObservability = new FilteredClassLoader(
                candidate -> candidate.startsWith("io.github.atengk.boot.observability."));

        new ApplicationContextRunner()
                .withClassLoader(withoutObservability)
                .withConfiguration(AutoConfigurations.of(AtengStorageAutoConfiguration.class))
                .withPropertyValues(
                        "ateng.boot.storage.type=local",
                        "ateng.boot.storage.local.base-path=" + tempDir
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(StorageHealthIndicator.class);
                    assertThat(context).hasBean("storageHealthIndicator");
                });
    }

    @Test
    @DisplayName("容器已存在自定义 storageHealthIndicator Bean 时不重复覆盖装配")
    void testCustomStorageHealthIndicatorTakesPrecedence(@TempDir Path tempDir) {
        contextRunner
                .withUserConfiguration(CustomStorageHealthIndicatorConfig.class)
                .withPropertyValues(
                        "ateng.boot.storage.type=local",
                        "ateng.boot.storage.local.base-path=" + tempDir
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(StorageHealthIndicator.class);
                    HealthIndicator indicator = context.getBean("storageHealthIndicator", HealthIndicator.class);
                    assertThat(indicator.health().getDetails()).containsEntry("custom", true);
                });
    }

    @Configuration
    static class CustomStorageHealthIndicatorConfig {
        @Bean
        public HealthIndicator storageHealthIndicator() {
            return () -> Health.up().withDetail("custom", true).build();
        }
    }

    @Test
    @DisplayName("默认情况下不自动装配 StorageLifecycleCleaner，保持 100% 向后兼容")
    void testLifecycleCleanerDisabledByDefault(@TempDir Path tempDir) {
        contextRunner
                .withPropertyValues(
                        "ateng.boot.storage.type=local",
                        "ateng.boot.storage.local.base-path=" + tempDir
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(StorageLifecycleCleaner.class);
                });
    }

    @Test
    @DisplayName("显式开启 lifecycle-cleaner 后正确装配属性、协同锁 SPI 并端到端清理本地过期对象")
    void testLifecycleCleanerEnabledEndToEndWithLocalDriver(@TempDir Path tempDir) throws Exception {
        AtomicBoolean lockUsed = new AtomicBoolean(false);
        StorageLifecycleLockProvider lockProvider = (lockKey, leaseTime, action) -> {
            lockUsed.set(true);
            action.run();
            return true;
        };

        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengStorageAutoConfiguration.class))
                .withBean(StorageLifecycleLockProvider.class, () -> lockProvider)
                .withPropertyValues(
                        "ateng.boot.storage.type=local",
                        "ateng.boot.storage.local.base-path=" + tempDir,
                        "ateng.boot.storage.lifecycle-cleaner.enabled=true",
                        "ateng.boot.storage.lifecycle-cleaner.interval=30m",
                        "ateng.boot.storage.lifecycle-cleaner.default-batch-size=100",
                        "ateng.boot.storage.lifecycle-cleaner.max-delete-per-run=50",
                        "ateng.boot.storage.lifecycle-cleaner.rules[0].name=export-temp",
                        "ateng.boot.storage.lifecycle-cleaner.rules[0].prefix=temp/export",
                        "ateng.boot.storage.lifecycle-cleaner.rules[0].max-age=1h"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(StorageLifecycleCleaner.class);

                    StorageProperties props = context.getBean(StorageProperties.class);
                    assertThat(props.getLifecycleCleaner().isEnabled()).isTrue();
                    assertThat(props.getLifecycleCleaner().getInterval()).isEqualTo(Duration.ofMinutes(30));
                    assertThat(props.getLifecycleCleaner().getDefaultBatchSize()).isEqualTo(100);
                    assertThat(props.getLifecycleCleaner().getMaxDeletePerRun()).isEqualTo(50);
                    assertThat(props.getLifecycleCleaner().getRules()).hasSize(1);

                    StorageDriver driver = context.getBean(StorageDriver.class);
                    Instant now = Instant.parse("2026-12-14T00:00:00Z");
                    driver.upload("temp/export/old.txt",
                            new ByteArrayInputStream("old".getBytes(StandardCharsets.UTF_8)), "text/plain", 3);
                    driver.upload("temp/export/fresh.txt",
                            new ByteArrayInputStream("new".getBytes(StandardCharsets.UTF_8)), "text/plain", 3);
                    Files.setLastModifiedTime(tempDir.resolve("temp/export/old.txt"),
                            FileTime.from(now.minus(Duration.ofHours(2))));
                    Files.setLastModifiedTime(tempDir.resolve("temp/export/fresh.txt"),
                            FileTime.from(now.minus(Duration.ofMinutes(10))));

                    StorageLifecycleCleaner cleaner = context.getBean(StorageLifecycleCleaner.class);
                    StorageLifecycleCleanupSummary summary = cleaner.triggerClean(now);

                    assertThat(lockUsed).isTrue();
                    assertThat(summary.isSkipped()).isFalse();
                    assertThat(summary.getTotalDeleted()).isEqualTo(1L);
                    assertThat(driver.exists("temp/export/old.txt")).isFalse();
                    assertThat(driver.exists("temp/export/fresh.txt")).isTrue();
                });
    }

    @Test
    @DisplayName("开启 lifecycle-cleaner 且配置根路径 / 或 .. 路径穿越时启动阶段 Fail-Fast 阻断")
    void testLifecycleCleanerFailsFastOnUnsafeRulePrefix(@TempDir Path tempDir) {
        for (String unsafePrefix : new String[]{"/", "../escape"}) {
            new ApplicationContextRunner()
                    .withConfiguration(AutoConfigurations.of(AtengStorageAutoConfiguration.class))
                    .withPropertyValues(
                            "ateng.boot.storage.type=local",
                            "ateng.boot.storage.local.base-path=" + tempDir,
                            "ateng.boot.storage.lifecycle-cleaner.enabled=true",
                            "ateng.boot.storage.lifecycle-cleaner.rules[0].prefix=" + unsafePrefix,
                            "ateng.boot.storage.lifecycle-cleaner.rules[0].max-age=1h"
                    )
                    .run(context -> {
                        assertThat(context).hasFailed();
                        assertThat(context.getStartupFailure()).hasRootCauseInstanceOf(StorageException.class);
                    });
        }
    }
}
