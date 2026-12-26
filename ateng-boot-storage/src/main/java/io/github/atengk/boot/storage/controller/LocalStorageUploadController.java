package io.github.atengk.boot.storage.controller;

import io.github.atengk.boot.storage.driver.LocalDriver;
import io.github.atengk.boot.storage.driver.StorageDriver;
import io.github.atengk.boot.storage.event.StorageUploadedEvent;
import io.github.atengk.boot.storage.exception.StorageException;
import io.github.atengk.boot.storage.exception.StorageResultCode;
import io.github.atengk.boot.storage.factory.StorageDriverFactory;
import io.github.atengk.boot.storage.guard.StorageGuard;
import io.github.atengk.boot.storage.interceptor.StorageInterceptor;
import io.github.atengk.boot.storage.interceptor.StorageOperationContext;
import io.github.atengk.boot.storage.metrics.StorageMetricsRecorder;
import io.github.atengk.boot.storage.model.StorageObject;
import io.github.atengk.boot.storage.properties.StorageProperties;
import io.github.atengk.boot.storage.util.StorageSecurityUtil;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.annotation.AnnotationAwareOrderComparator;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 本地存储预签名防盗链直传写入安全端点
 * <p>
 * 基于 HTTP PUT 接收客户端直传数据，提供完整企业级防线：
 * </p>
 * <ul>
 *     <li>HMAC-SHA256 防篡改验签与自定义 {@code signedHeaders} 对称校验；</li>
 *     <li>全局 {@code guard.max-file-size}、预签名 {@code maxBytes} 与精确 {@code contentLength} 三重体积约束；</li>
 *     <li>非破坏原子暂存写盘（先写同目录 {@code .tmp}，全部校验通过后 {@code ATOMIC_MOVE} 替换目标，异常绝不损毁既有旧文件）；</li>
 *     <li>直传成功广播 {@link StorageUploadedEvent} 并对称接入 {@link StorageInterceptor} 与 {@link StorageMetricsRecorder}。</li>
 * </ul>
 *
 * @author Ateng
 * @since 2026-10-20
 */
@Slf4j
@RestController
public class LocalStorageUploadController {

    private final StorageProperties properties;
    private final StorageDriver defaultDriver;
    private final ObjectProvider<StorageDriverFactory> driverFactoryProvider;
    private final StorageGuard storageGuard;
    private final ApplicationEventPublisher eventPublisher;
    private final StorageMetricsRecorder metricsRecorder;
    private final List<StorageInterceptor> interceptors;

    /**
     * 常用单源环境构造函数
     */
    public LocalStorageUploadController(StorageProperties properties, StorageDriver defaultDriver) {
        this(properties, defaultDriver, null, null, null, null, null);
    }

    /**
     * 四参向后兼容构造函数
     */
    public LocalStorageUploadController(
            StorageProperties properties,
            StorageDriver defaultDriver,
            ObjectProvider<StorageDriverFactory> driverFactoryProvider,
            ObjectProvider<StorageGuard> storageGuardProvider) {
        this(properties, defaultDriver, driverFactoryProvider, storageGuardProvider, null, null, null);
    }

    /**
     * Spring 完整依赖装配构造函数
     */
    @Autowired
    public LocalStorageUploadController(
            StorageProperties properties,
            StorageDriver defaultDriver,
            ObjectProvider<StorageDriverFactory> driverFactoryProvider,
            ObjectProvider<StorageGuard> storageGuardProvider,
            ApplicationEventPublisher eventPublisher,
            ObjectProvider<StorageMetricsRecorder> metricsRecorderProvider,
            ObjectProvider<StorageInterceptor> interceptorsProvider) {
        this.properties = properties;
        this.defaultDriver = defaultDriver;
        this.driverFactoryProvider = driverFactoryProvider;
        this.storageGuard = (storageGuardProvider != null && storageGuardProvider.getIfAvailable() != null)
                ? storageGuardProvider.getIfAvailable()
                : (properties != null && properties.getGuard() != null)
                    ? new StorageGuard(properties.getGuard())
                    : new StorageGuard();
        this.eventPublisher = eventPublisher;
        this.metricsRecorder = metricsRecorderProvider != null
                ? metricsRecorderProvider.getIfAvailable(() -> StorageMetricsRecorder.NOOP)
                : StorageMetricsRecorder.NOOP;
        this.interceptors = resolveSortedInterceptors(interceptorsProvider);
    }

    private static List<StorageInterceptor> resolveSortedInterceptors(ObjectProvider<StorageInterceptor> provider) {
        if (provider == null) {
            return Collections.emptyList();
        }
        List<StorageInterceptor> list = new ArrayList<>();
        provider.orderedStream().forEach(list::add);
        if (list.isEmpty()) {
            return Collections.emptyList();
        }
        AnnotationAwareOrderComparator.sort(list);
        return Collections.unmodifiableList(list);
    }

    /**
     * 预签名写入安全直传端点（支持单文件原子直传、自定义 signedHeaders 验签与分片直传智能聚合）
     */
    @PutMapping("${ateng.boot.storage.local.upload-endpoint:/storage/local/upload}")
    public ResponseEntity<Void> upload(
            @RequestParam("path") String path,
            @RequestParam("expires") long expires,
            @RequestParam("signature") String signature,
            @RequestParam(value = "contentType", required = false) String expectedContentType,
            @RequestParam(value = "maxBytes", required = false, defaultValue = "-1") long maxBytes,
            @RequestParam(value = "contentLength", required = false) Long expectedContentLength,
            @RequestParam(value = "signedHeaders", required = false) String signedHeadersParam,
            @RequestParam(value = "source", required = false) String source,
            @RequestParam(value = "uploadId", required = false) String uploadId,
            @RequestParam(value = "chunkIndex", required = false, defaultValue = "-1") int chunkIndex,
            HttpServletRequest request) {

        long startNanos = System.nanoTime();

        // 1. 基础入参非空与二次路径安全清洗
        if (path == null || path.isBlank()) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).build();
        }
        String cleanPath;
        try {
            cleanPath = StorageSecurityUtil.normalizePath(path);
        } catch (StorageException e) {
            metricsRecorder.recordSecurityBlocked("path_traversal");
            log.warn("预签名直传路径非法或包含路径遍历风险: rawPath={}, cause={}", path, e.getMessage());
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).build();
        }

        // 2. 时效性有效校验（过期阻断返回 403）
        long now = Instant.now().getEpochSecond();
        if (now > expires) {
            metricsRecorder.recordSecurityBlocked("signature");
            log.warn("预签名直传外链已过期: path={}, expires={}, now={}", cleanPath, expires, now);
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }

        // 3. 动态定位目标 LocalDriver 驱动实例
        StorageDriverFactory factory = driverFactoryProvider != null ? driverFactoryProvider.getIfAvailable() : null;
        LocalDriver localDriver = LocalStorageEndpointSupport.resolveLocalDriver(factory, defaultDriver, source);
        if (localDriver == null) {
            log.warn("未找到对应的本地存储驱动: source={}", source);
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).build();
        }

        // 4. 提取可选 signedHeaders 并校验签名合法性（签名无效或必带头缺失/篡改返回 403）
        String secretKey = LocalStorageEndpointSupport.resolveSecretKey(localDriver, properties);
        String normalizedSource = LocalStorageEndpointSupport.normalizeOptionalSource(source);
        boolean isChunked = (uploadId != null && !uploadId.isBlank() && chunkIndex > 0);

        Map<String, String> resolvedSignedHeaders = null;
        if (!isChunked && signedHeadersParam != null && !signedHeadersParam.isBlank()) {
            List<String> requiredNames;
            try {
                requiredNames = StorageSecurityUtil.parseSignedHeaderNames(signedHeadersParam);
            } catch (StorageException e) {
                metricsRecorder.recordSecurityBlocked("signature");
                log.warn("预签名直传 signedHeaders 参数非法: path={}, signedHeaders={}", cleanPath, signedHeadersParam);
                return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
            }
            resolvedSignedHeaders = new LinkedHashMap<>();
            for (String headerName : requiredNames) {
                String actualValue = request.getHeader(headerName);
                if (actualValue == null) {
                    metricsRecorder.recordSecurityBlocked("signature");
                    log.warn("预签名直传缺少必带签名请求头: path={}, missingHeader={}", cleanPath, headerName);
                    return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
                }
                resolvedSignedHeaders.put(headerName, actualValue);
            }
        }

        String signPayload;
        try {
            signPayload = isChunked
                    ? StorageSecurityUtil.buildPresignedUploadPartSignaturePayload(
                            cleanPath, expires, uploadId, chunkIndex, normalizedSource)
                    : StorageSecurityUtil.buildPresignedUploadSignaturePayload(
                            cleanPath, expires, expectedContentType, maxBytes, normalizedSource, expectedContentLength, resolvedSignedHeaders);
        } catch (StorageException e) {
            metricsRecorder.recordSecurityBlocked("signature");
            log.warn("预签名直传构造签名载荷非法: path={}, cause={}", cleanPath, e.getMessage());
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).build();
        }

        if (secretKey == null || secretKey.isBlank() || !StorageSecurityUtil.verifyHmacSha256(signPayload, secretKey, signature)) {
            metricsRecorder.recordSecurityBlocked("signature");
            log.warn("预签名直传外链签名校验失败或已被篡改: path={}, expires={}, isChunked={}", cleanPath, expires, isChunked);
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }

        // 5. 校验 Content-Type（单文件直传且配置了限定类型时）
        String incomingContentType = request.getContentType();
        if (!isChunked && expectedContentType != null && !expectedContentType.isBlank()) {
            if (incomingContentType == null || !isContentTypeMatch(incomingContentType, expectedContentType.trim())) {
                log.warn("预签名直传 Content-Type 不匹配: expected={}, actual={}", expectedContentType, incomingContentType);
                return ResponseEntity.status(HttpStatus.BAD_REQUEST).build();
            }
        }

        // 6. 校验精确字节长度、预签名上限与全局 guard.maxFileSize（Content-Length 报头前置拦截）
        long contentLength = request.getContentLengthLong();
        long guardMaxFileSize = storageGuard.resolveMaxFileSizeBytes();
        long effectiveLimit = resolveEffectiveMaxBytes(maxBytes, expectedContentLength, guardMaxFileSize);

        if (!isChunked && expectedContentLength != null) {
            if (expectedContentLength <= 0) {
                log.warn("预签名直传精确字节长度配置非法: path={}, expectedContentLength={}", cleanPath, expectedContentLength);
                return ResponseEntity.status(HttpStatus.BAD_REQUEST).build();
            }
            if (contentLength >= 0) {
                if (contentLength > expectedContentLength) {
                    metricsRecorder.recordSecurityBlocked("size_exceeded");
                    log.warn("预签名直传文件大小超出精确锁定长度 (Content-Length 拦截): size={}, expectedContentLength={}",
                            contentLength, expectedContentLength);
                    return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).build();
                }
                if (contentLength < expectedContentLength) {
                    log.warn("预签名直传文件大小小于精确锁定长度 (Content-Length 拦截): size={}, expectedContentLength={}",
                            contentLength, expectedContentLength);
                    return ResponseEntity.status(HttpStatus.BAD_REQUEST).build();
                }
            }
        }
        if (!isChunked && effectiveLimit > 0 && contentLength > effectiveLimit) {
            metricsRecorder.recordSecurityBlocked("size_exceeded");
            log.warn("预签名直传文件大小超出限制 (Content-Length 拦截): size={}, effectiveLimit={}", contentLength, effectiveLimit);
            return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).build();
        }

        // 7. 执行流式数据写入与防卫校验
        try (InputStream rawStream = request.getInputStream()) {
            if (isChunked) {
                return handleChunkedDirectUpload(localDriver, uploadId, chunkIndex, rawStream, contentLength, startNanos);
            }
            return handleSingleDirectUpload(localDriver, cleanPath, normalizedSource, incomingContentType,
                    expectedContentLength, effectiveLimit, rawStream, startNanos);
        } catch (IOException e) {
            metricsRecorder.recordOperation("upload", "local", "error", Duration.ofNanos(System.nanoTime() - startNanos));
            log.error("预签名直传文件流写入异常: path={}", cleanPath, e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        }
    }

    private ResponseEntity<Void> handleChunkedDirectUpload(LocalDriver localDriver,
                                                           String uploadId,
                                                           int chunkIndex,
                                                           InputStream rawStream,
                                                           long contentLength,
                                                           long startNanos) {
        try {
            localDriver.uploadChunk(uploadId, chunkIndex, rawStream, contentLength);
            metricsRecorder.recordOperation("upload", "local", "success", Duration.ofNanos(System.nanoTime() - startNanos));
            if (contentLength > 0) {
                metricsRecorder.recordBytes("upload", "local", contentLength);
            }
            return ResponseEntity.ok().build();
        } catch (StorageException e) {
            metricsRecorder.recordOperation("upload", "local", "error", Duration.ofNanos(System.nanoTime() - startNanos));
            if (isSizeExceeded(e)) {
                return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).build();
            }
            if (e.getResultCode() == StorageResultCode.STORAGE_CHUNK_EXPIRED) {
                return ResponseEntity.status(HttpStatus.GONE).build();
            }
            if (e.getResultCode() == StorageResultCode.STORAGE_CHUNK_INVALID
                    || e.getResultCode() == StorageResultCode.INVALID_PATH) {
                return ResponseEntity.status(HttpStatus.BAD_REQUEST).build();
            }
            log.error("预签名分片直传写入失败: uploadId={}, chunkIndex={}", uploadId, chunkIndex, e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        }
    }

    private ResponseEntity<Void> handleSingleDirectUpload(LocalDriver localDriver,
                                                          String cleanPath,
                                                          String normalizedSource,
                                                          String incomingContentType,
                                                          Long expectedContentLength,
                                                          long effectiveLimit,
                                                          InputStream rawStream,
                                                          long startNanos) {
        String effectiveSourceKey = (normalizedSource != null && !normalizedSource.isBlank()) ? normalizedSource : "primary";
        StorageOperationContext interceptorCtx = StorageOperationContext.builder()
                .sourceKey(effectiveSourceKey)
                .operation(StorageOperationContext.OP_UPLOAD)
                .channel(StorageOperationContext.CHANNEL_PRESIGNED_DIRECT)
                .path(cleanPath)
                .contentType(incomingContentType)
                .size(expectedContentLength != null ? expectedContentLength : -1L)
                .build();

        Path tempFile = null;
        StorageObject uploaded = null;
        Throwable failure = null;
        try {
            // 1. 触发 StorageInterceptor.beforeUpload（Fail-Fast）
            for (StorageInterceptor interceptor : this.interceptors) {
                interceptor.beforeUpload(interceptorCtx);
            }

            // 2. 魔数/扩展名/主动 SVG 安全嗅探防卫
            StorageGuard.GuardResult guardResult;
            try {
                guardResult = storageGuard.inspect(cleanPath, rawStream, interceptorCtx.getContentType());
            } catch (StorageException e) {
                failure = e;
                metricsRecorder.recordOperation("upload", "local", "error", Duration.ofNanos(System.nanoTime() - startNanos));
                if (isSizeExceeded(e)) {
                    log.warn("预签名直传文件在安全检查阶段超出体积限制: path={}, cause={}", cleanPath, e.getMessage());
                    return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).build();
                }
                log.warn("预签名直传文件安全嗅探拦截: path={}, cause={}", cleanPath, e.getMessage());
                return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE).build();
            }

            // 3. 写入同文件系统 .tmp 暂存文件（严格非破坏：异常时绝不删毁目标路径已有旧文件）
            tempFile = localDriver.createStagingTempFile(cleanPath);
            BoundedCountingInputStream countingStream = new BoundedCountingInputStream(guardResult.getGuardedStream(), effectiveLimit);
            try (OutputStream out = Files.newOutputStream(tempFile,
                    StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
                countingStream.transferTo(out);
            }

            long actualWritten = countingStream.getBytesRead();
            if (expectedContentLength != null && actualWritten < expectedContentLength) {
                log.warn("预签名直传实际写入字节数小于精确锁定长度（已丢弃暂存文件，未破坏旧对象）: path={}, actual={}, expected={}",
                        cleanPath, actualWritten, expectedContentLength);
                metricsRecorder.recordOperation("upload", "local", "error", Duration.ofNanos(System.nanoTime() - startNanos));
                return ResponseEntity.status(HttpStatus.BAD_REQUEST).build();
            }

            // 4. 全部校验通过后原子替换目标文件并落盘元数据
            String finalContentType = guardResult.getDetectedMimeType();
            if (finalContentType == null || finalContentType.isBlank()) {
                finalContentType = interceptorCtx.getContentType();
            }
            uploaded = localDriver.commitStagingFile(
                    tempFile, cleanPath, finalContentType, interceptorCtx.getUserMetadata(), interceptorCtx.getTags(), true);
            tempFile = null;

            metricsRecorder.recordOperation("upload", "local", "success", Duration.ofNanos(System.nanoTime() - startNanos));
            if (uploaded != null && uploaded.getSize() != null && uploaded.getSize() > 0) {
                metricsRecorder.recordBytes("upload", "local", uploaded.getSize());
            }
            publishUploadedEventSafely(effectiveSourceKey, uploaded);
            return ResponseEntity.ok().build();
        } catch (Throwable e) {
            if (e instanceof VirtualMachineError err) {
                throw err;
            }
            failure = e;
            metricsRecorder.recordOperation("upload", "local", "error", Duration.ofNanos(System.nanoTime() - startNanos));
            if (isSizeExceeded(e)) {
                // StorageGuard 抛出的 STORAGE_SIZE_EXCEEDED 已在 Guard 内部埋点，此处仅对控制器自身计数流超限记录避免双计
                if (isControllerLimitExceeded(e)) {
                    metricsRecorder.recordSecurityBlocked("size_exceeded");
                }
                log.warn("预签名直传文件流超出体积限制（已丢弃暂存文件，未破坏旧对象）: path={}, effectiveLimit={}",
                        cleanPath, effectiveLimit);
                return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).build();
            }
            if (e instanceof StorageException se) {
                var rc = se.getResultCode();
                if (rc == StorageResultCode.STORAGE_FILE_TYPE_MISMATCH || rc == StorageResultCode.STORAGE_FILE_NOT_ALLOWED) {
                    return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE).build();
                }
                if (rc == StorageResultCode.INVALID_PATH) {
                    return ResponseEntity.status(HttpStatus.BAD_REQUEST).build();
                }
                if (rc == StorageResultCode.STORAGE_CHUNK_EXPIRED) {
                    return ResponseEntity.status(HttpStatus.GONE).build();
                }
                if (rc == StorageResultCode.STORAGE_ACCESS_DENIED || rc == StorageResultCode.PRESIGNED_URL_INVALID) {
                    log.warn("预签名直传业务/拦截器拒绝: path={}, code={}, cause={}", cleanPath, se.getCode(), se.getMessage());
                    return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
                }
                log.error("预签名直传存储写入失败: path={}, code={}, cause={}", cleanPath, se.getCode(), se.getMessage(), se);
                return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
            }
            log.error("预签名直传写入失败: path={}", cleanPath, e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        } finally {
            if (tempFile != null) {
                try {
                    Files.deleteIfExists(tempFile);
                } catch (IOException ignored) {
                }
            }
            interceptorCtx.setResult(uploaded);
            interceptorCtx.setError(failure);
            interceptorCtx.setDuration(Duration.ofNanos(System.nanoTime() - startNanos));
            invokeAfterUploadSafely(interceptorCtx);
        }
    }

    private void publishUploadedEventSafely(String sourceKey, StorageObject uploaded) {
        if (this.eventPublisher == null || uploaded == null) {
            return;
        }
        try {
            this.eventPublisher.publishEvent(new StorageUploadedEvent(
                    this, sourceKey, uploaded.getPath(), uploaded.getSize(), uploaded.getContentType()));
        } catch (Throwable ex) {
            if (ex instanceof VirtualMachineError err) {
                throw err;
            }
            log.warn("发布预签名直传 StorageUploadedEvent 异常 (Fail-Safe 隔离): path={}, error={}",
                    uploaded.getPath(), ex.getMessage());
        }
    }

    private void invokeAfterUploadSafely(StorageOperationContext ctx) {
        for (StorageInterceptor interceptor : this.interceptors) {
            try {
                interceptor.afterUpload(ctx);
            } catch (Throwable ex) {
                if (ex instanceof VirtualMachineError err) {
                    throw err;
                }
                log.warn("StorageInterceptor.afterUpload 执行异常 (Fail-Safe 隔离): interceptor={}, path={}, error={}",
                        interceptor.getClass().getName(), ctx.getPath(), ex.getMessage());
            }
        }
    }

    /**
     * 计算流式写入阶段生效的最大允许字节数（三者正值取最小值，确保全局 guard.maxFileSize 永不被绕过）
     */
    private long resolveEffectiveMaxBytes(long maxBytes, Long expectedContentLength, long guardMaxFileSize) {
        long limit = -1L;
        if (maxBytes > 0) {
            limit = maxBytes;
        }
        if (expectedContentLength != null && expectedContentLength > 0) {
            limit = (limit > 0) ? Math.min(limit, expectedContentLength) : expectedContentLength;
        }
        if (guardMaxFileSize > 0) {
            limit = (limit > 0) ? Math.min(limit, guardMaxFileSize) : guardMaxFileSize;
        }
        return limit;
    }

    private boolean isContentTypeMatch(String actual, String expected) {
        String cleanActual = actual.split(";")[0].trim().toLowerCase(java.util.Locale.ROOT);
        String cleanExpected = expected.split(";")[0].trim().toLowerCase(java.util.Locale.ROOT);
        return cleanActual.equals(cleanExpected);
    }

    /**
     * 判定是否由控制器自身 BoundedCountingInputStream 抛出的 MaxUploadSizeExceededException（防止与 StorageGuard 重复计指标）
     */
    private boolean isControllerLimitExceeded(Throwable t) {
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Throwable current = t;
        while (current != null && visited.add(current)) {
            if (current instanceof MaxUploadSizeExceededException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    /**
     * 判定异常是否由上传体积超标引起（支持 cause 环防死循环并识别 StorageException(STORAGE_SIZE_EXCEEDED)）
     */
    private boolean isSizeExceeded(Throwable t) {
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Throwable current = t;
        while (current != null && visited.add(current)) {
            if (current instanceof MaxUploadSizeExceededException) {
                return true;
            }
            if (current instanceof StorageException se && se.getResultCode() == StorageResultCode.STORAGE_SIZE_EXCEEDED) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    /**
     * 运行时体积计数与上限保护流
     */
    private static class BoundedCountingInputStream extends InputStream {
        private final InputStream in;
        private final long maxBytes;
        private long bytesRead = 0;

        public BoundedCountingInputStream(InputStream in, long maxBytes) {
            this.in = in;
            this.maxBytes = maxBytes;
        }

        public long getBytesRead() {
            return bytesRead;
        }

        @Override
        public int read() throws IOException {
            int b = in.read();
            if (b != -1) {
                bytesRead++;
                checkLimit();
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = in.read(b, off, len);
            if (n > 0) {
                bytesRead += n;
                checkLimit();
            }
            return n;
        }

        private void checkLimit() throws MaxUploadSizeExceededException {
            if (maxBytes > 0 && bytesRead > maxBytes) {
                throw new MaxUploadSizeExceededException("上传数据流体积超出允许的最大上限: " + maxBytes + " 字节");
            }
        }

        @Override
        public void close() throws IOException {
            in.close();
        }
    }

    private static class MaxUploadSizeExceededException extends IOException {
        public MaxUploadSizeExceededException(String message) {
            super(message);
        }
    }
}
