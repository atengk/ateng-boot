package io.github.atengk.boot.storage.cleaner;

import io.github.atengk.boot.storage.driver.LocalDriver;
import io.github.atengk.boot.storage.driver.S3Driver;
import io.github.atengk.boot.storage.driver.StorageDriver;
import io.github.atengk.boot.storage.exception.StorageException;
import io.github.atengk.boot.storage.exception.StorageResultCode;
import io.github.atengk.boot.storage.factory.StorageDriverFactory;
import io.github.atengk.boot.storage.model.PrefixCleanupResult;
import io.github.atengk.boot.storage.model.StorageLifecycleCleanupSummary;
import io.github.atengk.boot.storage.properties.LifecycleCleanerProperties;
import io.github.atengk.boot.storage.properties.StorageProperties;
import io.github.atengk.boot.storage.template.StorageTemplate;
import io.github.atengk.boot.storage.util.StorageSecurityUtil;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectsRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectsResponse;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.S3Error;
import software.amazon.awssdk.services.s3.model.S3Object;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 通用可配置前缀对象 TTL 过期清理单元测试
 * 覆盖 LocalDriver、Mock S3Driver、防误删根目录硬护栏、多源故障隔离、并发防重入与分布式锁 SPI
 *
 * @author Ateng
 * @since 2026-12-14
 */
@DisplayName("StorageLifecycleCleaner 前缀 TTL 清理测试")
class StorageLifecycleCleanerTest {

    private static final Instant BASE_NOW = Instant.parse("2026-12-14T00:00:00Z");

    private static ByteArrayInputStream bytes(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("LocalDriver: 精准清理超期对象并保留未超期、边界时间及同级/根目录对象")
    void testLocalDriverCleansExpiredAndRetainsFreshAndBoundaryAndSiblings(@TempDir Path tempDir) throws Exception {
        LocalDriver driver = new LocalDriver(tempDir.toString(), null, "test-secret");
        Duration maxAge = Duration.ofHours(2);
        Instant cutoff = BASE_NOW.minus(maxAge);

        driver.upload("temp/export/expired-1.txt", bytes("old1"), "text/plain", 4);
        driver.upload("temp/export/sub/expired-2.txt", bytes("old2"), "text/plain", 4);
        driver.upload("temp/export/boundary.txt", bytes("bnd"), "text/plain", 3);
        driver.upload("temp/export/fresh.txt", bytes("new"), "text/plain", 3);
        driver.upload("temp/export-archive/old.txt", bytes("arch"), "text/plain", 4);
        driver.upload("root-old.txt", bytes("root"), "text/plain", 4);

        Files.setLastModifiedTime(tempDir.resolve("temp/export/expired-1.txt"), FileTime.from(cutoff.minusSeconds(60)));
        Files.setLastModifiedTime(tempDir.resolve("temp/export/sub/expired-2.txt"), FileTime.from(cutoff.minusSeconds(1)));
        Files.setLastModifiedTime(tempDir.resolve("temp/export/boundary.txt"), FileTime.from(cutoff));
        Files.setLastModifiedTime(tempDir.resolve("temp/export/fresh.txt"), FileTime.from(cutoff.plusSeconds(1)));
        Files.setLastModifiedTime(tempDir.resolve("temp/export-archive/old.txt"), FileTime.from(cutoff.minusSeconds(3600)));
        Files.setLastModifiedTime(tempDir.resolve("root-old.txt"), FileTime.from(cutoff.minusSeconds(3600)));

        // 写入隐藏系统文件，确保不被清理扫描误判
        Files.writeString(tempDir.resolve("temp/export/.DS_Store"), "mac-meta");

        PrefixCleanupResult result = driver.cleanExpiredObjects("temp/export", maxAge, 500, 0, true, BASE_NOW);

        assertEquals("temp/export/", result.getPrefix());
        assertEquals(4, result.getScannedCount());
        assertEquals(2, result.getExpiredCount());
        assertEquals(2, result.getDeletedCount());
        assertEquals(0, result.getFailedCount());
        assertFalse(result.isTruncated());
        assertTrue(result.getPrunedDirectoryCount() >= 1);

        assertFalse(driver.exists("temp/export/expired-1.txt"));
        assertFalse(driver.exists("temp/export/sub/expired-2.txt"));
        assertFalse(Files.exists(tempDir.resolve("temp/export/sub")));
        assertTrue(driver.exists("temp/export/boundary.txt"));
        assertTrue(driver.exists("temp/export/fresh.txt"));
        assertTrue(driver.exists("temp/export-archive/old.txt"));
        assertTrue(driver.exists("root-old.txt"));
        assertTrue(Files.exists(tempDir.resolve("temp/export/.DS_Store")));
    }

    @Test
    @DisplayName("LocalDriver: 重复清理幂等性与批量上限分批推进")
    void testLocalDriverIdempotentAndBatchLimitProgression(@TempDir Path tempDir) throws Exception {
        LocalDriver driver = new LocalDriver(tempDir.toString(), null, "test-secret");
        Duration maxAge = Duration.ofMinutes(30);
        Instant expiredTime = BASE_NOW.minus(Duration.ofHours(1));

        for (int i = 1; i <= 5; i++) {
            String path = "temp/batch/file-" + i + ".tmp";
            driver.upload(path, bytes("data-" + i), "text/plain", -1);
            Files.setLastModifiedTime(tempDir.resolve(path), FileTime.from(expiredTime));
        }

        // 第一轮限制最多删除 3 个（batchSize=2），触发截断标志
        PrefixCleanupResult firstRound = driver.cleanExpiredObjects("temp/batch", maxAge, 2, 3, false, BASE_NOW);
        assertEquals(3, firstRound.getExpiredCount());
        assertEquals(3, firstRound.getDeletedCount());
        assertTrue(firstRound.isTruncated());

        // 第二轮推进删除剩余 2 个，本轮未截断
        PrefixCleanupResult secondRound = driver.cleanExpiredObjects("temp/batch", maxAge, 2, 3, true, BASE_NOW);
        assertEquals(2, secondRound.getScannedCount());
        assertEquals(2, secondRound.getExpiredCount());
        assertEquals(2, secondRound.getDeletedCount());
        assertFalse(secondRound.isTruncated());

        // 第三轮重复清理幂等返回 0
        PrefixCleanupResult thirdRound = driver.cleanExpiredObjects("temp/batch", maxAge, 2, 3, true, BASE_NOW);
        assertEquals(0, thirdRound.getScannedCount());
        assertEquals(0, thirdRound.getExpiredCount());
        assertEquals(0, thirdRound.getDeletedCount());
        assertFalse(thirdRound.isTruncated());
    }

    @Test
    @DisplayName("LocalDriver: pruneEmptyDirectories 开关控制空子目录是否回收且不越界")
    void testLocalDriverPruneEmptyDirectoriesToggle(@TempDir Path tempDir) throws Exception {
        LocalDriver driver = new LocalDriver(tempDir.toString(), null, "test-secret");
        Duration maxAge = Duration.ofHours(1);
        Instant expiredTime = BASE_NOW.minus(Duration.ofHours(2));

        driver.upload("temp/keep-dir/sub/old.txt", bytes("1"), "text/plain", 1);
        Files.setLastModifiedTime(tempDir.resolve("temp/keep-dir/sub/old.txt"), FileTime.from(expiredTime));

        PrefixCleanupResult withoutPrune = driver.cleanExpiredObjects("temp/keep-dir", maxAge, 100, 0, false, BASE_NOW);
        assertEquals(1, withoutPrune.getDeletedCount());
        assertEquals(0, withoutPrune.getPrunedDirectoryCount());
        assertTrue(Files.exists(tempDir.resolve("temp/keep-dir/sub")));

        driver.upload("temp/prune-dir/sub/old.txt", bytes("1"), "text/plain", 1);
        Files.setLastModifiedTime(tempDir.resolve("temp/prune-dir/sub/old.txt"), FileTime.from(expiredTime));

        PrefixCleanupResult withPrune = driver.cleanExpiredObjects("temp/prune-dir", maxAge, 100, 0, true, BASE_NOW);
        assertEquals(1, withPrune.getDeletedCount());
        assertEquals(2, withPrune.getPrunedDirectoryCount());
        assertFalse(Files.exists(tempDir.resolve("temp/prune-dir/sub")));
        assertFalse(Files.exists(tempDir.resolve("temp/prune-dir")));
        // 父目录 temp 与根目录 basePath 绝不回收
        assertTrue(Files.exists(tempDir.resolve("temp")));
        assertTrue(Files.exists(tempDir));
    }

    @Test
    @DisplayName("S3Driver: 多页分页列举并精准分批删除超期对象")
    void testS3DriverPaginatedListAndBatchCleanup() {
        S3Client s3Client = mock(S3Client.class);
        S3Driver s3Driver = new S3Driver(s3Client, null, "test-bucket", null, "secret");
        Duration maxAge = Duration.ofHours(2);
        Instant cutoff = BASE_NOW.minus(maxAge);

        ListObjectsV2Response page1 = ListObjectsV2Response.builder()
                .isTruncated(true)
                .nextContinuationToken("token-2")
                .contents(
                        S3Object.builder().key("temp/export/").lastModified(cutoff.minusSeconds(100)).build(),
                        S3Object.builder().key("temp/export/.keep").lastModified(cutoff.minusSeconds(100)).build(),
                        S3Object.builder().key("temp/export/old-1.csv").lastModified(cutoff.minusSeconds(10)).build(),
                        S3Object.builder().key("temp/export/fresh-1.csv").lastModified(cutoff.plusSeconds(10)).build()
                )
                .build();

        ListObjectsV2Response page2 = ListObjectsV2Response.builder()
                .isTruncated(false)
                .contents(
                        S3Object.builder().key("temp/export/old-2.csv").lastModified(cutoff.minusSeconds(5)).build(),
                        S3Object.builder().key("temp/export/old-3.csv").lastModified(cutoff.minusSeconds(1)).build(),
                        S3Object.builder().key("temp/export/boundary.csv").lastModified(cutoff).build()
                )
                .build();

        when(s3Client.listObjectsV2(any(ListObjectsV2Request.class))).thenReturn(page1, page2);
        when(s3Client.deleteObjects(any(DeleteObjectsRequest.class))).thenReturn(DeleteObjectsResponse.builder().build());

        PrefixCleanupResult result = s3Driver.cleanExpiredObjects("/temp/export", maxAge, 2, 0, true, BASE_NOW);

        assertEquals("temp/export/", result.getPrefix());
        assertEquals(5, result.getScannedCount());
        assertEquals(3, result.getExpiredCount());
        assertEquals(3, result.getDeletedCount());
        assertEquals(0, result.getFailedCount());
        assertFalse(result.isTruncated());

        ArgumentCaptor<ListObjectsV2Request> listCaptor = ArgumentCaptor.forClass(ListObjectsV2Request.class);
        verify(s3Client, times(2)).listObjectsV2(listCaptor.capture());
        assertEquals("temp/export/", listCaptor.getAllValues().get(0).prefix());
        assertEquals("token-2", listCaptor.getAllValues().get(1).continuationToken());

        ArgumentCaptor<DeleteObjectsRequest> deleteCaptor = ArgumentCaptor.forClass(DeleteObjectsRequest.class);
        verify(s3Client, times(2)).deleteObjects(deleteCaptor.capture());
        assertEquals(2, deleteCaptor.getAllValues().get(0).delete().objects().size());
        assertEquals(1, deleteCaptor.getAllValues().get(1).delete().objects().size());
    }

    @Test
    @DisplayName("S3Driver: 协议批次上限收敛、maxDeletePerRun 截断与重复幂等清理")
    void testS3DriverBatchCapAndMaxDeletePerRunAndIdempotency() {
        S3Client s3Client = mock(S3Client.class);
        S3Driver s3Driver = new S3Driver(s3Client, null, "test-bucket", null, "secret");
        Duration maxAge = Duration.ofHours(1);
        Instant expiredTime = BASE_NOW.minus(Duration.ofHours(3));

        List<S3Object> manyObjects = new ArrayList<>(1005);
        for (int i = 0; i < 1005; i++) {
            manyObjects.add(S3Object.builder().key("temp/many/obj-" + i).lastModified(expiredTime).build());
        }
        ListObjectsV2Response largePage = ListObjectsV2Response.builder()
                .isTruncated(false)
                .contents(manyObjects)
                .build();
        ListObjectsV2Response emptyPage = ListObjectsV2Response.builder()
                .isTruncated(false)
                .contents(List.of())
                .build();

        when(s3Client.listObjectsV2(any(ListObjectsV2Request.class)))
                .thenReturn(largePage, largePage, emptyPage);
        when(s3Client.deleteObjects(any(DeleteObjectsRequest.class)))
                .thenReturn(DeleteObjectsResponse.builder().build());

        // 1. batchSize=2000 超过 S3 单批 1000 上限时自动收敛
        PrefixCleanupResult capResult = s3Driver.cleanExpiredObjects("temp/many", maxAge, 2000, 0, true, BASE_NOW);
        assertEquals(1005, capResult.getDeletedCount());
        assertFalse(capResult.isTruncated());

        ArgumentCaptor<DeleteObjectsRequest> deleteCaptor = ArgumentCaptor.forClass(DeleteObjectsRequest.class);
        verify(s3Client, times(2)).deleteObjects(deleteCaptor.capture());
        assertEquals(1000, deleteCaptor.getAllValues().get(0).delete().objects().size());
        assertEquals(5, deleteCaptor.getAllValues().get(1).delete().objects().size());

        // 2. maxDeletePerRun=2 触发截断
        PrefixCleanupResult limitResult = s3Driver.cleanExpiredObjects("temp/many", maxAge, 500, 2, true, BASE_NOW);
        assertEquals(2, limitResult.getExpiredCount());
        assertEquals(2, limitResult.getDeletedCount());
        assertTrue(limitResult.isTruncated());

        // 3. 空页幂等不触发 deleteObjects
        PrefixCleanupResult emptyResult = s3Driver.cleanExpiredObjects("temp/many", maxAge, 500, 0, true, BASE_NOW);
        assertEquals(0, emptyResult.getDeletedCount());
        verify(s3Client, times(3)).deleteObjects(any(DeleteObjectsRequest.class));
    }

    @Test
    @DisplayName("S3Driver: 批量返回错误明细识别与整批异常降级逐条删除隔离")
    void testS3DriverErrorToleranceAndSingleDeleteFallback() {
        S3Client s3Client = mock(S3Client.class);
        S3Driver s3Driver = new S3Driver(s3Client, null, "test-bucket", null, "secret");
        Duration maxAge = Duration.ofHours(1);
        Instant expiredTime = BASE_NOW.minus(Duration.ofHours(2));

        ListObjectsV2Response page = ListObjectsV2Response.builder()
                .isTruncated(false)
                .contents(
                        S3Object.builder().key("temp/err/k1").lastModified(expiredTime).build(),
                        S3Object.builder().key("temp/err/k2").lastModified(expiredTime).build(),
                        S3Object.builder().key("temp/err/k3").lastModified(expiredTime).build()
                )
                .build();

        // 场景 A: deleteObjects 返回 NoSuchKey(幂等成功) 与 AccessDenied(失败)
        DeleteObjectsResponse partialErrors = DeleteObjectsResponse.builder()
                .errors(
                        S3Error.builder().key("temp/err/k1").code("NoSuchKey").message("Not Found").build(),
                        S3Error.builder().key("temp/err/k2").code("AccessDenied").message("Denied").build()
                )
                .build();
        when(s3Client.listObjectsV2(any(ListObjectsV2Request.class))).thenReturn(page);
        when(s3Client.deleteObjects(any(DeleteObjectsRequest.class))).thenReturn(partialErrors);

        PrefixCleanupResult partialResult = s3Driver.cleanExpiredObjects("temp/err", maxAge, 10, 0, false, BASE_NOW);
        assertEquals(2, partialResult.getDeletedCount());
        assertEquals(1, partialResult.getFailedCount());

        // 场景 B: deleteObjects 抛异常，自动降级逐条 deleteObject 且单条故障隔离
        when(s3Client.deleteObjects(any(DeleteObjectsRequest.class))).thenThrow(new RuntimeException("Batch IO error"));
        when(s3Client.deleteObject(any(DeleteObjectRequest.class)))
                .thenReturn(null)
                .thenThrow(new RuntimeException("Single key error"))
                .thenReturn(null);

        PrefixCleanupResult fallbackResult = s3Driver.cleanExpiredObjects("temp/err", maxAge, 10, 0, false, BASE_NOW);
        assertEquals(2, fallbackResult.getDeletedCount());
        assertEquals(1, fallbackResult.getFailedCount());
        verify(s3Client, times(3)).deleteObject(any(DeleteObjectRequest.class));
    }

    @Test
    @DisplayName("防误删硬护栏: 拒绝空前缀、根目录 /、.. 路径穿越、隐藏段、通配符及非正 TTL")
    @SuppressWarnings("unchecked")
    void testRejectsUnsafePrefixesAndInvalidMaxAge(@TempDir Path tempDir) throws Exception {
        LocalDriver localDriver = new LocalDriver(tempDir.toString(), null, "test-secret");
        localDriver.upload("root-protected.txt", bytes("keep"), "text/plain", 4);

        S3Client s3Client = mock(S3Client.class);
        S3Driver s3Driver = new S3Driver(s3Client, null, "test-bucket", null, "secret");

        List<String> unsafePrefixes = new ArrayList<>();
        unsafePrefixes.add(null);
        unsafePrefixes.add("");
        unsafePrefixes.add("   ");
        unsafePrefixes.add("/");
        unsafePrefixes.add("///");
        unsafePrefixes.add("\\");
        unsafePrefixes.add(".");
        unsafePrefixes.add("/.");
        unsafePrefixes.add("./");
        unsafePrefixes.add("..");
        unsafePrefixes.add("../root");
        unsafePrefixes.add("temp/../secret");
        unsafePrefixes.add("temp/./a");
        unsafePrefixes.add("temp/*");
        unsafePrefixes.add("temp?x");
        unsafePrefixes.add("C:/temp");
        unsafePrefixes.add(".chunks");
        unsafePrefixes.add(".hidden/a");

        ObjectProvider<StorageDriverFactory> factoryProvider = mock(ObjectProvider.class);
        ObjectProvider<StorageDriver> defaultDriverProvider = mock(ObjectProvider.class);

        for (String unsafe : unsafePrefixes) {
            StorageException utilEx = assertThrows(StorageException.class,
                    () -> StorageSecurityUtil.validateLifecyclePrefix(unsafe),
                    "validateLifecyclePrefix 应拦截: " + unsafe);
            assertEquals(StorageResultCode.INVALID_PATH, utilEx.getResultCode());

            StorageException localEx = assertThrows(StorageException.class,
                    () -> localDriver.cleanExpiredObjects(unsafe, Duration.ofHours(1), 100, 0, true, BASE_NOW),
                    "LocalDriver 应拦截: " + unsafe);
            assertEquals(StorageResultCode.INVALID_PATH, localEx.getResultCode());

            StorageException s3Ex = assertThrows(StorageException.class,
                    () -> s3Driver.cleanExpiredObjects(unsafe, Duration.ofHours(1), 100, 0, true, BASE_NOW),
                    "S3Driver 应拦截: " + unsafe);
            assertEquals(StorageResultCode.INVALID_PATH, s3Ex.getResultCode());

            StorageProperties props = new StorageProperties();
            props.getLifecycleCleaner().setEnabled(true);
            LifecycleCleanerProperties.PrefixRule rule = new LifecycleCleanerProperties.PrefixRule();
            rule.setPrefix(unsafe);
            rule.setMaxAge(Duration.ofHours(1));
            props.getLifecycleCleaner().setRules(List.of(rule));

            StorageException cleanerEx = assertThrows(StorageException.class,
                    () -> new StorageLifecycleCleaner(props, factoryProvider, defaultDriverProvider),
                    "StorageLifecycleCleaner 构造期应 Fail-Fast 拦截: " + unsafe);
            assertEquals(StorageResultCode.INVALID_PATH, cleanerEx.getResultCode());
        }

        verifyNoInteractions(s3Client);
        assertTrue(localDriver.exists("root-protected.txt"));

        // 校验非法 maxAge
        for (Duration badMaxAge : new Duration[]{null, Duration.ZERO, Duration.ofSeconds(-5)}) {
            StorageException ex = assertThrows(StorageException.class,
                    () -> localDriver.cleanExpiredObjects("temp/safe", badMaxAge, 100, 0, true, BASE_NOW));
            assertEquals(StorageResultCode.OPERATION_FAILED, ex.getResultCode());
        }
    }

    @Test
    @DisplayName("failFastOnInvalidRule=false 时跳过非法规则并正常执行合法规则，确保根目录零受损")
    @SuppressWarnings("unchecked")
    void testFailFastFalseSkipsInvalidRuleAndRunsValidRule(@TempDir Path tempDir) throws Exception {
        LocalDriver driver = new LocalDriver(tempDir.toString(), null, "test-secret");
        Instant expiredTime = BASE_NOW.minus(Duration.ofHours(3));
        driver.upload("root-keep.txt", bytes("root"), "text/plain", 4);
        driver.upload("temp/safe/old.txt", bytes("old"), "text/plain", 3);
        Files.setLastModifiedTime(tempDir.resolve("root-keep.txt"), FileTime.from(expiredTime));
        Files.setLastModifiedTime(tempDir.resolve("temp/safe/old.txt"), FileTime.from(expiredTime));

        StorageProperties props = new StorageProperties();
        props.getLifecycleCleaner().setEnabled(true);
        props.getLifecycleCleaner().setFailFastOnInvalidRule(false);

        LifecycleCleanerProperties.PrefixRule badRule = new LifecycleCleanerProperties.PrefixRule();
        badRule.setName("bad-root");
        badRule.setPrefix("/");
        badRule.setMaxAge(Duration.ofHours(1));

        LifecycleCleanerProperties.PrefixRule validRule = new LifecycleCleanerProperties.PrefixRule();
        validRule.setName("valid-safe");
        validRule.setPrefix("temp/safe");
        validRule.setMaxAge(Duration.ofHours(1));
        props.getLifecycleCleaner().setRules(List.of(badRule, validRule));

        ObjectProvider<StorageDriverFactory> factoryProvider = mock(ObjectProvider.class);
        ObjectProvider<StorageDriver> defaultProvider = mock(ObjectProvider.class);
        when(defaultProvider.getIfAvailable()).thenReturn(driver);

        StorageLifecycleCleaner cleaner = new StorageLifecycleCleaner(props, factoryProvider, defaultProvider);
        try {
            StorageLifecycleCleanupSummary summary = cleaner.triggerClean(BASE_NOW);
            assertFalse(summary.isSkipped());
            assertEquals(1, summary.getTotalDeleted());
            assertFalse(driver.exists("temp/safe/old.txt"));
            assertTrue(driver.exists("root-keep.txt"));
        } finally {
            cleaner.destroy();
        }
    }

    @Test
    @DisplayName("调度器生命周期: 复用外部 TaskScheduler 并在 destroy 时取消句柄")
    @SuppressWarnings("unchecked")
    void testSchedulesWithProvidedTaskSchedulerAndCancelsOnDestroy() {
        StorageProperties props = new StorageProperties();
        props.getLifecycleCleaner().setEnabled(true);
        props.getLifecycleCleaner().setInterval(Duration.ofMinutes(15));

        ObjectProvider<StorageDriverFactory> factoryProvider = mock(ObjectProvider.class);
        ObjectProvider<StorageDriver> defaultProvider = mock(ObjectProvider.class);
        TaskScheduler taskScheduler = mock(TaskScheduler.class);
        ScheduledFuture<?> future = mock(ScheduledFuture.class);
        doReturn(future).when(taskScheduler).scheduleWithFixedDelay(any(Runnable.class), any(Instant.class), eq(Duration.ofMinutes(15)));

        ObjectProvider<TaskScheduler> schedulerProvider = mock(ObjectProvider.class);
        when(schedulerProvider.getIfAvailable()).thenReturn(taskScheduler);

        StorageLifecycleCleaner cleaner = new StorageLifecycleCleaner(props, factoryProvider, defaultProvider, schedulerProvider);
        verify(taskScheduler).scheduleWithFixedDelay(any(Runnable.class), any(Instant.class), eq(Duration.ofMinutes(15)));

        cleaner.destroy();
        verify(future).cancel(false);
    }

    @Test
    @DisplayName("多存储源精确路由与单源异常故障隔离")
    @SuppressWarnings("unchecked")
    void testMultiSourceRoutingAndFaultIsolation(@TempDir Path tempDir) throws Exception {
        LocalDriver driverA = new LocalDriver(tempDir.toString(), null, "test-secret");
        Instant expiredTime = BASE_NOW.minus(Duration.ofHours(2));
        driverA.upload("temp/a/old.txt", bytes("a"), "text/plain", 1);
        driverA.upload("temp/all/old.txt", bytes("b"), "text/plain", 1);
        Files.setLastModifiedTime(tempDir.resolve("temp/a/old.txt"), FileTime.from(expiredTime));
        Files.setLastModifiedTime(tempDir.resolve("temp/all/old.txt"), FileTime.from(expiredTime));

        StorageDriver faultyDriverB = mock(StorageDriver.class);
        when(faultyDriverB.cleanExpiredObjects(any(), any(), eq(500), eq(0), eq(true), any()))
                .thenThrow(new RuntimeException("S3 timeout"));

        Map<String, StorageDriver> allDrivers = new LinkedHashMap<>();
        allDrivers.put("sourceA", driverA);
        allDrivers.put("sourceB", faultyDriverB);

        StorageDriverFactory factory = mock(StorageDriverFactory.class);
        when(factory.getAllDrivers()).thenReturn(allDrivers);
        when(factory.getDriver("sourceA")).thenReturn(driverA);

        ObjectProvider<StorageDriverFactory> factoryProvider = mock(ObjectProvider.class);
        when(factoryProvider.getIfAvailable()).thenReturn(factory);
        ObjectProvider<StorageDriver> defaultProvider = mock(ObjectProvider.class);

        StorageProperties props = new StorageProperties();
        props.getLifecycleCleaner().setEnabled(true);

        LifecycleCleanerProperties.PrefixRule sourceRule = new LifecycleCleanerProperties.PrefixRule();
        sourceRule.setName("only-source-a");
        sourceRule.setSource("sourceA");
        sourceRule.setPrefix("temp/a");
        sourceRule.setMaxAge(Duration.ofHours(1));

        LifecycleCleanerProperties.PrefixRule globalRule = new LifecycleCleanerProperties.PrefixRule();
        globalRule.setName("all-sources");
        globalRule.setPrefix("temp/all");
        globalRule.setMaxAge(Duration.ofHours(1));

        props.getLifecycleCleaner().setRules(List.of(sourceRule, globalRule));

        StorageLifecycleCleaner cleaner = new StorageLifecycleCleaner(props, factoryProvider, defaultProvider);
        try {
            StorageLifecycleCleanupSummary summary = cleaner.triggerClean(BASE_NOW);
            assertEquals(2, summary.getTotalDeleted());
            assertFalse(driverA.exists("temp/a/old.txt"));
            assertFalse(driverA.exists("temp/all/old.txt"));
            verify(faultyDriverB, never()).cleanExpiredObjects(eq("temp/a/"), any(), eq(500), eq(0), eq(true), any());
            verify(faultyDriverB, times(1)).cleanExpiredObjects(eq("temp/all/"), any(), eq(500), eq(0), eq(true), any());
        } finally {
            cleaner.destroy();
        }
    }

    @Test
    @DisplayName("并发防重入锁与可选分布式锁 SPI 协同控制")
    @SuppressWarnings("unchecked")
    void testDistributedLockProviderAndReentrantGuard(@TempDir Path tempDir) throws Exception {
        LocalDriver driver = new LocalDriver(tempDir.toString(), null, "test-secret");
        Instant expiredTime = BASE_NOW.minus(Duration.ofHours(2));
        driver.upload("temp/lock/old.txt", bytes("x"), "text/plain", 1);
        Files.setLastModifiedTime(tempDir.resolve("temp/lock/old.txt"), FileTime.from(expiredTime));

        StorageProperties props = new StorageProperties();
        props.getLifecycleCleaner().setEnabled(true);
        LifecycleCleanerProperties.PrefixRule rule = new LifecycleCleanerProperties.PrefixRule();
        rule.setPrefix("temp/lock");
        rule.setMaxAge(Duration.ofHours(1));
        props.getLifecycleCleaner().setRules(List.of(rule));

        ObjectProvider<StorageDriverFactory> factoryProvider = mock(ObjectProvider.class);
        ObjectProvider<StorageDriver> defaultProvider = mock(ObjectProvider.class);
        when(defaultProvider.getIfAvailable()).thenReturn(driver);

        AtomicBoolean allowDistributedLock = new AtomicBoolean(false);
        CountDownLatch insideLock = new CountDownLatch(1);
        CountDownLatch releaseLock = new CountDownLatch(1);
        AtomicInteger lockCalls = new AtomicInteger(0);

        StorageLifecycleLockProvider lockSpi = (key, leaseTime, action) -> {
            lockCalls.incrementAndGet();
            assertEquals("ateng:storage:lifecycle-cleaner", key);
            assertNotNull(leaseTime);
            if (!allowDistributedLock.get()) {
                return false;
            }
            insideLock.countDown();
            try {
                releaseLock.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            action.run();
            return true;
        };

        ObjectProvider<StorageLifecycleLockProvider> lockProvider = mock(ObjectProvider.class);
        when(lockProvider.getIfAvailable()).thenReturn(lockSpi);

        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.setThreadNamePrefix("lifecycle-lock-test-");
        executor.initialize();

        StorageLifecycleCleaner cleaner = new StorageLifecycleCleaner(
                props, factoryProvider, defaultProvider, null, lockProvider);
        try {
            // 1. 分布式锁未抢到时直接跳过
            StorageLifecycleCleanupSummary skippedDist = cleaner.triggerClean(BASE_NOW);
            assertTrue(skippedDist.isSkipped());
            assertTrue(driver.exists("temp/lock/old.txt"));

            // 2. 持锁执行期间，另一并发触发立即被 ReentrantLock.tryLock() 拦截跳过
            allowDistributedLock.set(true);
            CompletableFuture<StorageLifecycleCleanupSummary> firstFuture =
                    CompletableFuture.supplyAsync(() -> cleaner.triggerClean(BASE_NOW), executor);
            assertTrue(insideLock.await(5, TimeUnit.SECONDS));

            StorageLifecycleCleanupSummary concurrentSkipped = cleaner.triggerClean(BASE_NOW);
            assertTrue(concurrentSkipped.isSkipped());

            releaseLock.countDown();
            StorageLifecycleCleanupSummary doneSummary = firstFuture.get(5, TimeUnit.SECONDS);
            assertFalse(doneSummary.isSkipped());
            assertEquals(1, doneSummary.getTotalDeleted());
            assertFalse(driver.exists("temp/lock/old.txt"));
            assertEquals(2, lockCalls.get());
        } finally {
            cleaner.destroy();
            executor.shutdown();
        }
    }

    @Test
    @DisplayName("StorageTemplate 编程式 cleanExpiredObjects 门面与切源支持")
    void testStorageTemplateCleanExpiredObjects(@TempDir Path tempDir) throws Exception {
        Path primaryDir = tempDir.resolve("primary");
        Path backupDir = tempDir.resolve("backup");
        Files.createDirectories(primaryDir);
        Files.createDirectories(backupDir);

        LocalDriver primaryDriver = new LocalDriver(primaryDir.toString(), null, "secret-1");
        LocalDriver backupDriver = new LocalDriver(backupDir.toString(), null, "secret-2");
        StorageDriverFactory factory = new StorageDriverFactory("primary", Map.of("primary", primaryDriver, "backup", backupDriver));
        StorageTemplate template = new StorageTemplate(primaryDriver, factory);

        backupDriver.upload("temp/cache/old.bin", bytes("old"), "application/octet-stream", 3);
        Files.setLastModifiedTime(backupDir.resolve("temp/cache/old.bin"),
                FileTime.from(Instant.now().minus(Duration.ofHours(2))));

        PrefixCleanupResult res = template.use("backup").cleanExpiredObjects("temp/cache", Duration.ofMinutes(30));
        assertEquals("backup", res.getSource());
        assertEquals(1, res.getDeletedCount());
        assertFalse(backupDriver.exists("temp/cache/old.bin"));
    }
}
