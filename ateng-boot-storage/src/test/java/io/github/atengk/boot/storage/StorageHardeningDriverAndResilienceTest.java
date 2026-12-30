package io.github.atengk.boot.storage;

import io.github.atengk.boot.core.context.AsyncContext;
import io.github.atengk.boot.storage.annotation.Storage;
import io.github.atengk.boot.storage.aspect.StorageAspect;
import io.github.atengk.boot.storage.autoconfigure.AtengStorageAutoConfiguration;
import io.github.atengk.boot.storage.autoconfigure.StorageMetricsConfiguration;
import io.github.atengk.boot.storage.cleaner.StorageChunkCleaner;
import io.github.atengk.boot.storage.cleaner.StorageLifecycleLockProvider;
import io.github.atengk.boot.storage.context.StorageContextHolder;
import io.github.atengk.boot.storage.driver.LocalDriver;
import io.github.atengk.boot.storage.driver.S3ClientCustomizer;
import io.github.atengk.boot.storage.driver.S3Driver;
import io.github.atengk.boot.storage.driver.S3PresignerCustomizer;
import io.github.atengk.boot.storage.driver.StorageDriver;
import io.github.atengk.boot.storage.exception.StorageException;
import io.github.atengk.boot.storage.exception.StorageResultCode;
import io.github.atengk.boot.storage.factory.StorageDriverFactory;
import io.github.atengk.boot.storage.health.StorageHealthIndicator;
import io.github.atengk.boot.storage.interceptor.StorageInterceptor;
import io.github.atengk.boot.storage.interceptor.StorageOperationContext;
import io.github.atengk.boot.storage.metrics.StorageMetrics;
import io.github.atengk.boot.storage.metrics.StorageMetricsRecorder;
import io.github.atengk.boot.storage.model.HashAlgorithm;
import io.github.atengk.boot.storage.model.StorageChunkPart;
import io.github.atengk.boot.storage.model.StorageCursorPage;
import io.github.atengk.boot.storage.model.StorageObject;
import io.github.atengk.boot.storage.model.StorageUploadRequest;
import io.github.atengk.boot.storage.properties.LocalStorageProperties;
import io.github.atengk.boot.storage.properties.S3StorageProperties;
import io.github.atengk.boot.storage.properties.StorageProperties;
import io.github.atengk.boot.storage.properties.StorageSourceProperties;
import io.github.atengk.boot.storage.template.StorageTemplate;
import io.github.atengk.boot.storage.util.StorageHashUtil;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.Status;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.annotation.AliasFor;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.Errors;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.AbortMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CompleteMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CompleteMultipartUploadResponse;
import software.amazon.awssdk.services.s3.model.CopyObjectRequest;
import software.amazon.awssdk.services.s3.model.CopyPartResult;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadResponse;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectsRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectsResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.ListPartsRequest;
import software.amazon.awssdk.services.s3.model.ListPartsResponse;
import software.amazon.awssdk.services.s3.model.Part;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;
import software.amazon.awssdk.services.s3.model.S3Error;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.S3Object;
import software.amazon.awssdk.services.s3.model.UploadPartCopyRequest;
import software.amazon.awssdk.services.s3.model.UploadPartCopyResponse;
import software.amazon.awssdk.services.s3.model.UploadPartRequest;
import software.amazon.awssdk.services.s3.model.UploadPartResponse;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 存储驱动韧性、S3 高级协议、拦截器/指标可观测性、配置校验与健康探针全覆盖对抗单测
 *
 * @author Ateng
 * @since 2026-12-26
 */
@DisplayName("存储驱动韧性、S3 协议、指标可观测与治理加固对抗测试")
class StorageHardeningDriverAndResilienceTest {

    @TempDir
    Path tempDir;

    @AfterEach
    void cleanupContext() {
        StorageContextHolder.clear();
    }

    // ==========================================
    // 1. LocalDriver: .meta 持久化、损坏降级、孤儿清理、ETag 阈值、游标、分片锁与路径绑定
    // ==========================================

    @Test
    @DisplayName("LocalDriver .meta/ sidecar 跨重启持久化、损坏降级、孤儿清理、copy 保留标签与同路径短路")
    void testLocalDriverMetaSidecarResilienceAndSymmetry() throws Exception {
        LocalStorageProperties localProps = new LocalStorageProperties();
        localProps.setBasePath(tempDir.toString());
        localProps.setMetadataPersistenceEnabled(true);
        localProps.setMetadataCacheMaxSize(100);
        localProps.setListEtagMaxFileSize(DataSize.ofBytes(16));

        LocalDriver driver1 = new LocalDriver(
                tempDir.toString(), null, null,
                LocalDriver.DEFAULT_DOWNLOAD_ENDPOINT, LocalDriver.DEFAULT_UPLOAD_ENDPOINT, null,
                null, true, 100, DataSize.ofBytes(16), 100);
        byte[] content = "0123456789ABCDEFGHIJ".getBytes(StandardCharsets.UTF_8); // 20B > 16B ETag 阈值
        StorageUploadRequest uploadReq = StorageUploadRequest.builder()
                .path("docs/report.txt")
                .inputStream(new ByteArrayInputStream(content))
                .contentType("text/plain")
                .size(content.length)
                .userMetadata(Map.of("author", "Ateng"))
                .tags(Map.of("env", "prod", "tier", "hot"))
                .cacheControl("max-age=3600")
                .contentDisposition("inline")
                .build();
        StorageObject uploaded = driver1.upload(uploadReq);
        assertThat(uploaded.getEtag()).isNotBlank();
        assertThat(driver1.getObjectTags("docs/report.txt")).containsEntry("env", "prod").containsEntry("tier", "hot");

        // 1. 模拟应用重启：构造全新 LocalDriver 实例，验证 .meta/ sidecar 完整恢复元数据与标签
        LocalDriver driver2 = new LocalDriver(
                tempDir.toString(), null, null,
                LocalDriver.DEFAULT_DOWNLOAD_ENDPOINT, LocalDriver.DEFAULT_UPLOAD_ENDPOINT, null,
                null, true, 100, DataSize.ofBytes(16), 100);
        StorageObject reloaded = driver2.getMetadata("docs/report.txt");
        assertThat(reloaded.getUserMetadata()).containsEntry("author", "Ateng");
        assertThat(driver2.getObjectTags("docs/report.txt")).containsEntry("env", "prod").containsEntry("tier", "hot");

        // 2. list() 对超大文件在缓存外不触发昂贵 MD5 重算；这里额外写一个绕过上传的裸文件 > 16B 验证 list 跳过 ETag
        Path bigRaw = tempDir.resolve("docs/raw-big.bin");
        Files.write(bigRaw, new byte[32]);
        List<StorageObject> listed = driver2.list("docs", true);
        StorageObject rawObj = listed.stream().filter(o -> o.getPath().equals("docs/raw-big.bin")).findFirst().orElseThrow();
        assertThat(rawObj.getEtag()).isNullOrEmpty();

        // 3. copy() 对称保留 tags 与 userMetadata，且 copy(p,p) / move(p,p) 安全短路不自删
        assertThat(driver2.copy("docs/report.txt", "docs/report-copy.txt")).isTrue();
        assertThat(driver2.getObjectTags("docs/report-copy.txt")).containsEntry("env", "prod").containsEntry("tier", "hot");
        assertThat(driver2.copy("docs/report.txt", "docs/report.txt")).isTrue();
        assertThat(driver2.move("docs/report.txt", "docs/report.txt")).isTrue();
        assertThat(driver2.exists("docs/report.txt")).isTrue();

        // 4. 损坏的 .meta/*.json 降级为 WARN，绝不阻断正常 download / getMetadata
        Path metaDir = tempDir.resolve(".meta");
        try (var stream = Files.list(metaDir)) {
            for (Path metaFile : stream.toList()) {
                Files.writeString(metaFile, "{corrupted-json", StandardCharsets.UTF_8);
            }
        }
        LocalDriver driver3 = new LocalDriver(
                tempDir.toString(), null, null,
                LocalDriver.DEFAULT_DOWNLOAD_ENDPOINT, LocalDriver.DEFAULT_UPLOAD_ENDPOINT, null,
                null, true, 100, DataSize.ofBytes(16), 100);
        try (java.io.InputStream in = driver3.download("docs/report.txt")) {
            assertThat(in.readAllBytes()).isEqualTo(content);
        }
        assertThat(driver3.getMetadata("docs/report.txt").getSize()).isEqualTo(content.length);

        // 5. 孤儿 .meta/ 清理：先为临时文件写入有效 sidecar，再绕过驱动直接物理删文件，最后调用 cleanOrphanMetaFiles 回收
        driver3.upload("docs/orphan-target.txt", new ByteArrayInputStream("abc".getBytes()), "text/plain", 3);
        driver3.setObjectTags("docs/orphan-target.txt", Map.of("k", "v"));
        Files.delete(tempDir.resolve("docs/orphan-target.txt"));
        int cleanedOrphans = driver3.cleanOrphanMetaFiles();
        assertThat(cleanedOrphans).isGreaterThanOrEqualTo(1);
    }

    @Test
    @DisplayName("LocalDriver 游标分页 listCursor、listUploadedChunks、会话目标路径绑定与空删除幂等")
    void testLocalDriverCursorPaginationChunksAndDeleteIdempotency() {
        LocalDriver driver = new LocalDriver(tempDir.toString());
        for (int i = 1; i <= 5; i++) {
            driver.upload("page/f" + i + ".txt", new ByteArrayInputStream(("v" + i).getBytes()), "text/plain", 2);
        }

        // 1. listCursor 逐页遍历（每页 2 条）
        List<String> collected = new ArrayList<>();
        String token = null;
        int rounds = 0;
        do {
            StorageCursorPage page = driver.listCursor("page", token, 2, true);
            page.getObjects().forEach(o -> collected.add(o.getPath()));
            token = page.getNextContinuationToken();
            rounds++;
        } while (token != null);
        assertThat(rounds).isEqualTo(3);
        assertThat(collected).containsExactly("page/f1.txt", "page/f2.txt", "page/f3.txt", "page/f4.txt", "page/f5.txt");

        // 2. 分片列举 listUploadedChunks + 目标路径篡改拦截
        String uploadId = driver.initiateChunkedUpload("chunks/video.bin", "application/octet-stream", Map.of("biz", "v1"), false);
        driver.uploadChunk(uploadId, 2, new ByteArrayInputStream("BBB".getBytes()), 3);
        driver.uploadChunk(uploadId, 1, new ByteArrayInputStream("AAAA".getBytes()), 4);
        List<StorageChunkPart> parts = driver.listUploadedChunks(uploadId);
        assertThat(parts).hasSize(2);
        assertThat(parts.get(0).getChunkIndex()).isEqualTo(1);
        assertThat(parts.get(0).getSize()).isEqualTo(4L);
        assertThat(parts.get(1).getChunkIndex()).isEqualTo(2);
        assertThat(parts.get(1).getSize()).isEqualTo(3L);

        // 传入与 init 阶段不匹配的 targetPath -> 立即阻断 INVALID_PATH (40001)
        assertThatThrownBy(() -> driver.completeChunkedUpload(uploadId, "chunks/hijacked.bin", 2))
                .isInstanceOf(StorageException.class)
                .extracting(e -> ((StorageException) e).getResultCode())
                .isEqualTo(StorageResultCode.INVALID_PATH);

        StorageObject merged = driver.completeChunkedUpload(uploadId, "chunks/video.bin", 2);
        assertThat(merged.getSize()).isEqualTo(7L);
        assertThat(merged.getUserMetadata()).containsEntry("biz", "v1");

        // 3. delete("") / deleteBatch 含空白元素天然幂等安全且绝不误删已有对象或根目录
        assertThat(driver.delete("")).isTrue();
        assertThat(driver.delete("   ")).isTrue();
        assertThat(driver.exists("page/f2.txt")).isTrue();
        assertThat(driver.deleteBatch(List.of("", "  ", "page/f1.txt"))).isTrue();
        assertThat(driver.exists("page/f1.txt")).isFalse();
        assertThat(driver.exists("page/f2.txt")).isTrue();
    }

    // ==========================================
    // 2. S3Driver 生产韧性：同路径防自删、批量 errors()、Multipart Copy、未知长分片溢写、游标防死循环、所有权关闭、自定义器
    // ==========================================

    @Test
    @DisplayName("S3Driver 同路径 move/copy 防自删、deleteBatch 检查 errors()、单 RTT 标签上传与所有权隔离 close")
    void testS3DriverSamePathDeleteErrorsTagsAndOwnership() {
        S3Client s3Client = mock(S3Client.class);
        S3Presigner presigner = mock(S3Presigner.class);
        S3StorageProperties props = new S3StorageProperties();
        props.setBucket("test-bucket");
        props.setEndpoint("http://127.0.0.1:9000");

        // ownsClient=false, ownsPresigner=false -> close() 绝不关闭 Spring 共享 Bean
        S3Driver sharedDriver = new S3Driver(s3Client, presigner, false, false, props, null, 1000);
        sharedDriver.close();
        verify(s3Client, never()).close();
        verify(presigner, never()).close();

        // 1. move(p,p) 与 copy(p,p) 验证存在后安全短路，绝不误删源对象！
        when(s3Client.headObject(any(HeadObjectRequest.class))).thenReturn(HeadObjectResponse.builder().contentLength(10L).build());
        assertThat(sharedDriver.move("same/a.txt", "same/a.txt")).isTrue();
        assertThat(sharedDriver.copy("same/a.txt", "same/a.txt")).isTrue();
        verify(s3Client, never()).deleteObject(any(DeleteObjectRequest.class));
        verify(s3Client, never()).copyObject(any(CopyObjectRequest.class));

        // 2. deleteBatch 返回非空 errors() 必须明确失败（AccessDenied -> 40025）
        when(s3Client.deleteObjects(any(DeleteObjectsRequest.class))).thenReturn(
                DeleteObjectsResponse.builder()
                        .errors(S3Error.builder().key("locked/a.txt").code("AccessDenied").message("denied").build())
                        .build());
        assertThatThrownBy(() -> sharedDriver.deleteBatch(List.of("locked/a.txt")))
                .isInstanceOf(StorageException.class)
                .extracting(e -> ((StorageException) e).getResultCode())
                .isEqualTo(StorageResultCode.STORAGE_ACCESS_DENIED);

        // 3. StorageUploadRequest 单 RTT 携带 tags / storageClass / SSE-KMS / CacheControl
        when(s3Client.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                .thenReturn(PutObjectResponse.builder().eTag("\"etag-1\"").build());
        byte[] payload = "hello-s3".getBytes(StandardCharsets.UTF_8);
        StorageObject obj = sharedDriver.upload(StorageUploadRequest.builder()
                .path("docs/kms.txt")
                .inputStream(new ByteArrayInputStream(payload))
                .contentType("text/plain")
                .size(payload.length)
                .storageClass("STANDARD_IA")
                .serverSideEncryption("aws:kms")
                .kmsKeyId("arn:aws:kms:us-east-1:123:key/abc")
                .cacheControl("no-cache")
                .tags(Map.of("env", "prod"))
                .build());
        assertThat(obj.getEtag()).isEqualTo("etag-1");
        ArgumentCaptor<PutObjectRequest> putCaptor = ArgumentCaptor.forClass(PutObjectRequest.class);
        verify(s3Client).putObject(putCaptor.capture(), any(RequestBody.class));
        PutObjectRequest capturedPut = putCaptor.getValue();
        assertThat(capturedPut.storageClassAsString()).isEqualTo("STANDARD_IA");
        assertThat(capturedPut.serverSideEncryptionAsString()).isEqualTo("aws:kms");
        assertThat(capturedPut.ssekmsKeyId()).isEqualTo("arn:aws:kms:us-east-1:123:key/abc");
        assertThat(capturedPut.cacheControl()).isEqualTo("no-cache");
        assertThat(capturedPut.tagging()).contains("env=prod");
    }

    @Test
    @DisplayName("S3Driver 超阈值自动 Multipart Copy、未知长分片 >4MB 临时文件溢写、游标防死循环与精准分片错误码")
    void testS3DriverMultipartCopySpillStalledCursorAndChunkErrors() {
        S3Client s3Client = mock(S3Client.class);
        S3StorageProperties props = new S3StorageProperties();
        props.setBucket("big-bucket");
        props.setEndpoint("http://127.0.0.1:9000");
        props.setDefaultStorageClass("STANDARD_IA");
        props.setDefaultServerSideEncryption("aws:kms");
        props.setKmsKeyId("kms-key-default");
        // 将 Multipart Copy 阈值降为 10MB、单分片 6MB 便于毫秒级单测触发
        props.setMultipartCopyThreshold(DataSize.ofMegabytes(10));
        props.setMultipartCopyPartSize(DataSize.ofMegabytes(6));

        S3Driver driver = new S3Driver(s3Client, null, false, false, props, DataSize.ofMegabytes(20), 100);

        // 1. 超阈值 Copy（15MB > 10MB）-> 触发 CreateMultipartUpload（继承源 contentType/userMetadata）+ 3 次 UploadPartCopy + CompleteMultipartUpload
        long fifteenMb = 15L * 1024 * 1024;
        when(s3Client.headObject(any(HeadObjectRequest.class))).thenReturn(
                HeadObjectResponse.builder()
                        .contentLength(fifteenMb)
                        .contentType("application/x-iso9660-image")
                        .metadata(Map.of("origin", "archive-v1"))
                        .build());
        when(s3Client.createMultipartUpload(any(CreateMultipartUploadRequest.class)))
                .thenReturn(CreateMultipartUploadResponse.builder().uploadId("mp-copy-1").build());
        when(s3Client.uploadPartCopy(any(UploadPartCopyRequest.class)))
                .thenReturn(UploadPartCopyResponse.builder().copyPartResult(CopyPartResult.builder().eTag("\"p-etag\"").build()).build());
        when(s3Client.completeMultipartUpload(any(CompleteMultipartUploadRequest.class)))
                .thenReturn(CompleteMultipartUploadResponse.builder().eTag("\"final-copy\"").build());

        assertThat(driver.copy("huge/src.iso", "huge/dst.iso")).isTrue();
        verify(s3Client, times(3)).uploadPartCopy(any(UploadPartCopyRequest.class));
        verify(s3Client).completeMultipartUpload(any(CompleteMultipartUploadRequest.class));

        // 2. initiateChunkedUpload 自动继承默认 storageClass / SSE / KMS，且首次 copy 的 CreateMultipartUpload 继承源元数据
        String token = driver.initiateChunkedUpload("mp/data.bin", "application/octet-stream", Map.of("k", "v"), false);
        ArgumentCaptor<CreateMultipartUploadRequest> createCaptor = ArgumentCaptor.forClass(CreateMultipartUploadRequest.class);
        verify(s3Client, times(2)).createMultipartUpload(createCaptor.capture());
        CreateMultipartUploadRequest copyCreateReq = createCaptor.getAllValues().get(0);
        assertThat(copyCreateReq.contentType()).isEqualTo("application/x-iso9660-image");
        assertThat(copyCreateReq.metadata()).containsEntry("origin", "archive-v1");
        CreateMultipartUploadRequest initReq = createCaptor.getAllValues().get(1);
        assertThat(initReq.storageClassAsString()).isEqualTo("STANDARD_IA");
        assertThat(initReq.serverSideEncryptionAsString()).isEqualTo("aws:kms");
        assertThat(initReq.ssekmsKeyId()).isEqualTo("kms-key-default");

        // 3. 未知流长分片 (size=-1) > 4MB 自动溢写临时文件并使用 RequestBody.fromFile 防止堆 OOM
        when(s3Client.uploadPart(any(UploadPartRequest.class), any(RequestBody.class)))
                .thenReturn(UploadPartResponse.builder().eTag("\"spilled-etag\"").build());
        byte[] fiveMb = new byte[5 * 1024 * 1024];
        driver.uploadChunk(token, 1, new ByteArrayInputStream(fiveMb), -1);
        verify(s3Client).uploadPart(any(UploadPartRequest.class), any(RequestBody.class));

        // 4. listUploadedChunks & listCursor & 游标停滞防死循环熔断
        when(s3Client.listParts(any(ListPartsRequest.class))).thenReturn(
                ListPartsResponse.builder()
                        .parts(Part.builder().partNumber(1).eTag("\"e1\"").size(5242880L).lastModified(Instant.now()).build())
                        .isTruncated(false)
                        .build());
        List<StorageChunkPart> parts = driver.listUploadedChunks(token);
        assertThat(parts).hasSize(1);
        assertThat(parts.get(0).getChunkIndex()).isEqualTo(1);

        // 游标停滞（返回相同 token 且 isTruncated=true）-> 立即快速失败熔断，绝不死循环；listCursor 遇空 token 同理熔断不静默丢页
        when(s3Client.listObjectsV2(any(ListObjectsV2Request.class))).thenReturn(
                ListObjectsV2Response.builder()
                        .contents(S3Object.builder().key("stalled/a.txt").size(1L).lastModified(Instant.now()).build())
                        .isTruncated(true)
                        .nextContinuationToken("same-token")
                        .build());
        assertThatThrownBy(() -> driver.list("stalled/", true))
                .isInstanceOf(StorageException.class)
                .hasMessageContaining("游标停滞");

        when(s3Client.listObjectsV2(any(ListObjectsV2Request.class))).thenReturn(
                ListObjectsV2Response.builder()
                        .contents(S3Object.builder().key("stalled/a.txt").size(1L).lastModified(Instant.now()).build())
                        .isTruncated(true)
                        .nextContinuationToken(null)
                        .build());
        assertThatThrownBy(() -> driver.listCursor("stalled/", null, 10, true))
                .isInstanceOf(StorageException.class)
                .hasMessageContaining("游标停滞或缺失");

        // 5. abortChunkedUpload 遇到 NoSuchUpload (404) 保持幂等静默成功
        S3Exception noSuchUpload = (S3Exception) S3Exception.builder()
                .statusCode(404)
                .awsErrorDetails(AwsErrorDetails.builder().errorCode("NoSuchUpload").errorMessage("not found").build())
                .build();
        when(s3Client.abortMultipartUpload(any(AbortMultipartUploadRequest.class))).thenThrow(noSuchUpload);
        driver.abortChunkedUpload(token); // 绝不抛错

        // 6. uploadPart 遇到 NoSuchUpload -> 40022; EntityTooSmall -> 40013
        when(s3Client.uploadPart(any(UploadPartRequest.class), any(RequestBody.class))).thenThrow(noSuchUpload);
        assertThatThrownBy(() -> driver.uploadChunk(token, 2, new ByteArrayInputStream("x".getBytes()), 1))
                .isInstanceOf(StorageException.class)
                .extracting(e -> ((StorageException) e).getResultCode())
                .isEqualTo(StorageResultCode.STORAGE_CHUNK_EXPIRED);

        S3Exception entityTooSmall = (S3Exception) S3Exception.builder()
                .statusCode(400)
                .awsErrorDetails(AwsErrorDetails.builder().errorCode("EntityTooSmall").errorMessage("part too small").build())
                .build();
        when(s3Client.completeMultipartUpload(any(CompleteMultipartUploadRequest.class))).thenThrow(entityTooSmall);
        assertThatThrownBy(() -> driver.completeChunkedUpload(token, "mp/data.bin", 1))
                .isInstanceOf(StorageException.class)
                .extracting(e -> ((StorageException) e).getResultCode())
                .isEqualTo(StorageResultCode.STORAGE_CHUNK_INVALID);
    }

    @Test
    @DisplayName("S3Driver 自定义器 SPI（S3ClientCustomizer / S3PresignerCustomizer）、STS sessionToken 与非法端点 Fail-Fast")
    void testS3CustomizersStsAndEndpointValidation() {
        S3StorageProperties props = new S3StorageProperties();
        props.setEndpoint("http://127.0.0.1:9000");
        props.setRegion("us-east-1");
        props.setAccessKey("ak-test");
        props.setSecretKey("sk-test");
        props.setSessionToken("sts-session-token-xyz");
        props.setBucket("custom-bucket");
        props.setChunkedEncodingEnabled(false);
        props.setChecksumValidationEnabled(false);

        AtomicBoolean clientCustomized = new AtomicBoolean(false);
        AtomicBoolean presignerCustomized = new AtomicBoolean(false);
        S3ClientCustomizer clientCustomizer = (builder, p) -> clientCustomized.set(true);
        S3PresignerCustomizer presignerCustomizer = (builder, p) -> presignerCustomized.set(true);

        S3Client client = S3Driver.createS3Client(props, List.of(clientCustomizer));
        S3Presigner presigner = S3Driver.createS3Presigner(props, List.of(presignerCustomizer));
        try {
            assertThat(client).isNotNull();
            assertThat(presigner).isNotNull();
            assertThat(clientCustomized.get()).isTrue();
            assertThat(presignerCustomized.get()).isTrue();
        } finally {
            client.close();
            presigner.close();
        }

        // 非法 endpoint URI -> 启动/构造立即 Fail-Fast
        S3StorageProperties badProps = new S3StorageProperties();
        badProps.setEndpoint("ftp://not-http-endpoint");
        badProps.setBucket("b");
        assertThatThrownBy(() -> S3Driver.createS3Client(badProps))
                .isInstanceOf(StorageException.class)
                .extracting(e -> ((StorageException) e).getResultCode())
                .isEqualTo(StorageResultCode.OPERATION_FAILED);
    }

    // ==========================================
    // 3. StorageTemplate: 完整性哈希校验、流式直写/响应、forEachObject、Interceptor、Micrometer 低基数指标
    // ==========================================

    @Test
    @DisplayName("StorageTemplate 完整性校验（expectedHash 通过/不匹配 40021）、downloadTo/downloadToResponse 与 forEachObject")
    void testTemplateHashIntegrityDownloadToAndForEach() throws Exception {
        LocalDriver driver = new LocalDriver(tempDir.toString());
        StorageTemplate template = new StorageTemplate(driver);

        byte[] data = "Ateng Storage Integrity Payload 2026".getBytes(StandardCharsets.UTF_8);
        String goodSha256 = StorageHashUtil.sha256Hex(new ByteArrayInputStream(data));

        // 1. 写入一个已有文件，测试哈希不匹配不破坏旧文件且返回 40021
        template.uploadBytes("verify/doc.txt", "OLD_SAFE".getBytes(StandardCharsets.UTF_8), "text/plain");
        assertThatThrownBy(() -> template.upload(StorageUploadRequest.builder()
                .path("verify/doc.txt")
                .inputStream(new ByteArrayInputStream(data))
                .contentType("text/plain")
                .size(data.length)
                .expectedHash("0000000000000000000000000000000000000000000000000000000000000000")
                .hashAlgorithm(HashAlgorithm.SHA256)
                .build()))
                .isInstanceOf(StorageException.class)
                .extracting(e -> ((StorageException) e).getResultCode())
                .isEqualTo(StorageResultCode.STORAGE_HASH_MISMATCH);
        assertThat(template.downloadString("verify/doc.txt")).isEqualTo("OLD_SAFE");

        // 2. 正确 SHA-256 校验放行落盘
        StorageObject saved = template.upload(StorageUploadRequest.builder()
                .path("verify/doc.txt")
                .inputStream(new ByteArrayInputStream(data))
                .contentType("text/plain")
                .size(data.length)
                .expectedHash(goodSha256)
                .hashAlgorithm(HashAlgorithm.SHA256)
                .build());
        assertThat(saved.getSize()).isEqualTo(data.length);

        // 3. downloadTo(OutputStream) & downloadTo(Path) 原子落盘
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        long copied1 = template.downloadTo("verify/doc.txt", baos);
        assertThat(copied1).isEqualTo(data.length);
        assertThat(baos.toByteArray()).isEqualTo(data);

        Path targetFile = tempDir.resolve("downloaded/doc.txt");
        long copied2 = template.downloadTo("verify/doc.txt", targetFile);
        assertThat(copied2).isEqualTo(data.length);
        assertThat(Files.readAllBytes(targetFile)).isEqualTo(data);

        // 4. downloadToResponse 输出 nosniff、attachment 与完整内容
        MockHttpServletResponse response = new MockHttpServletResponse();
        template.downloadToResponse("verify/doc.txt", response, "报表.txt");
        assertThat(response.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(response.getHeader(HttpHeaders.CONTENT_DISPOSITION)).contains("attachment");
        assertThat(response.getContentAsByteArray()).isEqualTo(data);

        // 5. forEachObject 全量遍历统计
        template.uploadString("iter/a.txt", "1");
        template.uploadString("iter/b.txt", "2");
        template.uploadString("iter/c.txt", "3");
        List<String> visited = new ArrayList<>();
        template.forEachObject("iter", true, obj -> visited.add(obj.getPath()));
        assertThat(visited).containsExactly("iter/a.txt", "iter/b.txt", "iter/c.txt");
    }

    @Test
    @DisplayName("StorageInterceptor 前置 Fail-Fast / 后置 Fail-Safe 与 StorageMetrics 低基数 Micrometer 指标埋点")
    void testInterceptorsAndLowCardinalityMetrics() {
        LocalDriver driver = new LocalDriver(tempDir.toString());
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        StorageMetrics metrics = new StorageMetrics(registry);

        List<String> trace = new ArrayList<>();
        StorageInterceptor auditInterceptor = new StorageInterceptor() {
            @Override
            public void beforeUpload(StorageOperationContext ctx) {
                trace.add("before:" + ctx.getPath());
                if (ctx.getPath().contains("blocked")) {
                    throw new StorageException(StorageResultCode.STORAGE_ACCESS_DENIED, "租户配额已满");
                }
            }

            @Override
            public void afterUpload(StorageOperationContext ctx) {
                trace.add("after:" + ctx.getPath() + ":" + (ctx.getError() == null ? "ok" : "err"));
                // 模拟后置审计下游异常 -> 必须 Fail-Safe 隔离，不冲垮主业务
                throw new IllegalStateException("audit downstream down");
            }
        };

        StorageTemplate template = new StorageTemplate(driver);
        template.setInterceptors(List.of(auditInterceptor));
        template.setMetricsRecorder(metrics);

        // 1. 正常上传：afterUpload 异常被隔离、文件正常落盘且记录指标
        template.uploadString("metrics/ok.txt", "hello-metrics");
        assertThat(template.exists("metrics/ok.txt")).isTrue();
        assertThat(trace).containsExactly("before:metrics/ok.txt", "after:metrics/ok.txt:ok");

        // 2. 前置拦截阻断：绝不落盘
        assertThatThrownBy(() -> template.uploadString("metrics/blocked.txt", "denied"))
                .isInstanceOf(StorageException.class)
                .extracting(e -> ((StorageException) e).getResultCode())
                .isEqualTo(StorageResultCode.STORAGE_ACCESS_DENIED);
        assertThat(template.exists("metrics/blocked.txt")).isFalse();

        // 3. 验证 4 个低基数 Micrometer 指标精确记录（不含 path 等高基数标签）
        Timer uploadOkTimer = registry.find(StorageMetrics.OPERATION_DURATION_METRIC)
                .tag(StorageMetrics.TAG_OP, "upload")
                .tag(StorageMetrics.TAG_DRIVER, "local")
                .tag(StorageMetrics.TAG_OUTCOME, "success")
                .timer();
        assertThat(uploadOkTimer).isNotNull();
        assertThat(uploadOkTimer.count()).isEqualTo(1L);

        Counter uploadBytes = registry.find(StorageMetrics.BYTES_TOTAL_METRIC)
                .tag(StorageMetrics.TAG_DIRECTION, "upload")
                .tag(StorageMetrics.TAG_DRIVER, "local")
                .counter();
        assertThat(uploadBytes).isNotNull();
        assertThat(uploadBytes.count()).isEqualTo("hello-metrics".length());

        // 验证 StorageMetricsConfiguration 在有 MeterRegistry 时自动装配，关闭 metrics.enabled=false 时静默退出
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(StorageMetricsConfiguration.class, AtengStorageAutoConfiguration.class))
                .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
                .withPropertyValues("ateng.boot.storage.local.base-path=" + tempDir.resolve("ctx-storage"));
        runner.run(ctx -> assertThat(ctx).hasSingleBean(StorageMetricsRecorder.class));
        runner.withPropertyValues("ateng.boot.storage.metrics.enabled=false")
                .run(ctx -> assertThat(ctx).doesNotHaveBean(StorageMetricsRecorder.class));
    }

    // ==========================================
    // 4. 配置纯 Spring Validator、工厂对称注销、Aspect 组合元注解、AsyncContext 防双重捕获、Cleaner、Health 脱敏
    // ==========================================

    @Test
    @DisplayName("StorageProperties 纯 Spring Validator 仅校验活跃源：纯 Local 放行、非法 S3/负数 Duration 精准报错")
    void testStoragePropertiesValidator() {
        // 1. 纯 Local 场景不配 S3 bucket 必须校验通过
        StorageProperties localOnly = new StorageProperties();
        localOnly.setType("local");
        localOnly.getLocal().setBasePath(tempDir.toString());
        Errors okErrors = new BeanPropertyBindingResult(localOnly, "storageProperties");
        localOnly.validate(localOnly, okErrors);
        assertThat(okErrors.hasErrors()).isFalse();

        // 2. 活跃源为 S3 但缺失 bucket、非法 endpoint、分片 <5MB、负数 maxPresignDuration -> 全部拦截
        StorageProperties badS3 = new StorageProperties();
        badS3.setType("s3");
        badS3.setMaxPresignDuration(Duration.ofSeconds(-5));
        badS3.getS3().setEndpoint("invalid-uri");
        badS3.getS3().setBucket("");
        badS3.getS3().setMultipartPartSize(DataSize.ofMegabytes(1));
        Errors badErrors = new BeanPropertyBindingResult(badS3, "storageProperties");
        badS3.validate(badS3, badErrors);
        assertThat(badErrors.getFieldError("maxPresignDuration")).isNotNull();
        assertThat(badErrors.getFieldError("s3.endpoint")).isNotNull();
        assertThat(badErrors.getFieldError("s3.bucket")).isNotNull();
        assertThat(badErrors.getFieldError("s3.multipartPartSize")).isNotNull();

        // 3. 多源模式只校验已配置的 sources 节点
        StorageProperties multi = new StorageProperties();
        StorageSourceProperties src = new StorageSourceProperties();
        src.setType("s3");
        src.getS3().setEndpoint("http://127.0.0.1:9000");
        src.getS3().setBucket("");
        multi.setSources(Map.of("bad-s3", src));
        Errors multiErrors = new BeanPropertyBindingResult(multi, "storageProperties");
        multi.validate(multi, multiErrors);
        assertThat(multiErrors.getFieldError("sources[bad-s3].s3.bucket")).isNotNull();
    }

    @Test
    @DisplayName("StorageDriverFactory 对称注销与覆盖旧驱动优雅释放")
    void testDriverFactorySymmetricUnregisterAndOverwriteClose() {
        StorageDriver d1 = mock(StorageDriver.class);
        StorageDriver d2 = mock(StorageDriver.class);
        StorageDriverFactory factory = new StorageDriverFactory("primary");
        factory.registerDriver("primary", d1);
        factory.registerDriver("primary", d2); // 覆盖应自动关闭旧实例 d1
        verify(d1).close();

        assertThat(factory.unregisterDriver("primary")).isTrue();
        verify(d2).close();
        assertThat(factory.containsDriver("primary")).isFalse();
        assertThat(factory.unregisterDriver("not-exists")).isFalse();
    }

    @Target({ElementType.METHOD, ElementType.TYPE})
    @Retention(RetentionPolicy.RUNTIME)
    @Storage("archive")
    @interface ArchiveStorage {
        @AliasFor(annotation = Storage.class, attribute = "value")
        String value() default "archive";
    }

    interface AnnotatedStorageService {
        @Storage("iface-source")
        String readFromInterfaceAnnotation();

        String readFromMetaAnnotation();
    }

    static class AnnotatedStorageServiceImpl implements AnnotatedStorageService {
        @Override
        public String readFromInterfaceAnnotation() {
            return StorageContextHolder.get();
        }

        @Override
        @ArchiveStorage("meta-archive")
        public String readFromMetaAnnotation() {
            return StorageContextHolder.get();
        }
    }

    @Test
    @DisplayName("StorageAspect 支持组合元注解（@AliasFor）与接口契约声明注解（JDK 与 CGLIB 双代理）并严格恢复现场")
    void testStorageAspectMetaAndInterfaceAnnotations() {
        for (boolean cglib : List.of(false, true)) {
            AspectJProxyFactory proxyFactory = new AspectJProxyFactory(new AnnotatedStorageServiceImpl());
            proxyFactory.setProxyTargetClass(cglib);
            proxyFactory.addAspect(new StorageAspect());
            proxyFactory.addAdvisor(StorageAspect.createInterfacePointcutAdvisor());
            AnnotatedStorageService proxy = proxyFactory.getProxy();

            StorageContextHolder.set("outer");
            assertThat(proxy.readFromMetaAnnotation()).isEqualTo("meta-archive");
            assertThat(StorageContextHolder.get()).isEqualTo("outer");
            assertThat(proxy.readFromInterfaceAnnotation()).isEqualTo("iface-source");
            assertThat(StorageContextHolder.get()).isEqualTo("outer");
        }
    }

    @Test
    @DisplayName("StorageContextHolder.wrap 幂等防双重包装，且在未注册/已注册 Provider 均稳定透传")
    void testStorageContextHolderWrapIdempotency() {
        StorageContextHolder.set("tenant-s3");
        Runnable base = () -> assertThat(StorageContextHolder.get()).isEqualTo("tenant-s3");
        Runnable once = StorageContextHolder.wrap(base);
        Runnable twice = StorageContextHolder.wrap(once);
        // 幂等校验：连续 wrap 返回同一实例，避免与 TaskDecorator 嵌套重复捕获
        assertThat(twice).isSameAs(once);
        assertThat(AsyncContext.wrap(once)).isSameAs(once);

        StorageContextHolder.clear();
        once.run();
        assertThat(StorageContextHolder.get()).isNull();
    }

    @Test
    @DisplayName("StorageChunkCleaner 分布式锁协同、指标埋点与致命 VirtualMachineError 穿透")
    void testStorageChunkCleanerLockMetricsAndVmError() {
        StorageProperties props = new StorageProperties();
        StorageDriver driver = mock(StorageDriver.class);
        when(driver.cleanExpiredChunkSessions(any())).thenReturn(3);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        StorageMetrics metrics = new StorageMetrics(registry);

        TaskScheduler noopScheduler = mock(TaskScheduler.class);
        when(noopScheduler.scheduleWithFixedDelay(any(), any(Instant.class), any(Duration.class)))
                .thenReturn(mock(ScheduledFuture.class));

        AtomicInteger lockCalls = new AtomicInteger(0);
        StorageLifecycleLockProvider lockProvider = (key, lease, task) -> {
            lockCalls.incrementAndGet();
            task.run();
            return true;
        };

        StorageChunkCleaner cleaner = new StorageChunkCleaner(
                props,
                providerOf(null),
                providerOf(driver),
                providerOf(noopScheduler),
                providerOf(lockProvider),
                providerOf(metrics));
        try {
            int cleaned = cleaner.triggerClean();
            assertThat(cleaned).isEqualTo(3);
            assertThat(lockCalls.get()).isEqualTo(1);

            Counter cleanupCounter = registry.find(StorageMetrics.CLEANUP_OBJECTS_METRIC)
                    .tag(StorageMetrics.TAG_KIND, "chunk")
                    .tag(StorageMetrics.TAG_OUTCOME, "deleted")
                    .counter();
            assertThat(cleanupCounter).isNotNull();
            assertThat(cleanupCounter.count()).isEqualTo(3.0);

            // VirtualMachineError 必须原样抛出，严禁吞咽
            doThrow(new OutOfMemoryError("simulated oom")).when(driver).cleanExpiredChunkSessions(any());
            assertThatThrownBy(cleaner::triggerClean).isInstanceOf(OutOfMemoryError.class);
        } finally {
            cleaner.destroy();
        }
    }

    @Test
    @DisplayName("StorageHealthIndicator 扩展凭据脱敏（URL/Authorization/SigV4）、缓存 TTL 防刷与 VirtualMachineError 放行")
    void testStorageHealthIndicatorRedactionCacheAndVmError() throws Exception {
        StorageDriver driver = mock(StorageDriver.class);
        doThrow(new RuntimeException(
                "Connect failed to https://admin:SuperPass123@s3.internal:9000/bucket?"
                        + "X-Amz-Signature=deadbeef999&X-Amz-Security-Token=ststoken888 "
                        + "Authorization: AWS4-HMAC-SHA256 Credential=AKIA12345/20261226, SignedHeaders=host, Signature=cafebabe998877"))
                .when(driver).ping();

        StorageHealthIndicator indicator = new StorageHealthIndicator(
                providerOf(null), providerOf(driver), Duration.ofSeconds(10));

        Health h1 = indicator.health();
        Health h2 = indicator.health(); // 命中 10s 缓存
        assertThat(h1.getStatus()).isEqualTo(Status.DOWN);
        assertThat(h2).isSameAs(h1);
        verify(driver, times(1)).ping();

        String errorMsg = String.valueOf(h1.getDetails().get("error"));
        assertThat(errorMsg)
                .doesNotContain("SuperPass123")
                .doesNotContain("deadbeef999")
                .doesNotContain("ststoken888")
                .doesNotContain("AKIA12345")
                .doesNotContain("cafebabe998877")
                .contains("****:****@");

        // 实时模式遇到 VirtualMachineError 必须放行
        StorageDriver oomDriver = mock(StorageDriver.class);
        doThrow(new OutOfMemoryError("fatal")).when(oomDriver).ping();
        StorageHealthIndicator realtimeIndicator = new StorageHealthIndicator(
                providerOf(null), providerOf(oomDriver), Duration.ZERO);
        assertThatThrownBy(realtimeIndicator::health).isInstanceOf(OutOfMemoryError.class);
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> providerOf(T instance) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(instance);
        when(provider.getIfAvailable(any())).thenAnswer(inv -> {
            if (instance != null) {
                return instance;
            }
            java.util.function.Supplier<T> supplier = inv.getArgument(0);
            return supplier.get();
        });
        return provider;
    }
}
