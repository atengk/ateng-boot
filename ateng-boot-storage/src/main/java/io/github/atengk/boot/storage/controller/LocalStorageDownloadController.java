package io.github.atengk.boot.storage.controller;

import io.github.atengk.boot.storage.driver.LocalDriver;
import io.github.atengk.boot.storage.driver.StorageDriver;
import io.github.atengk.boot.storage.exception.StorageException;
import io.github.atengk.boot.storage.exception.StorageResultCode;
import io.github.atengk.boot.storage.factory.StorageDriverFactory;
import io.github.atengk.boot.storage.interceptor.StorageInterceptor;
import io.github.atengk.boot.storage.interceptor.StorageOperationContext;
import io.github.atengk.boot.storage.metrics.StorageMetricsRecorder;
import io.github.atengk.boot.storage.model.StorageObject;
import io.github.atengk.boot.storage.properties.StorageProperties;
import io.github.atengk.boot.storage.resource.StorageResource;
import io.github.atengk.boot.storage.util.StorageSecurityUtil;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.annotation.AnnotationAwareOrderComparator;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpRange;
import org.springframework.http.HttpStatus;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Supplier;

/**
 * 本地存储预签名防盗链只读安全下载端点
 * <p>
 * 校验 HMAC-SHA256 签名与时效，支持多存储源按 {@code source} 动态路由本地驱动，
 * 提供完整 HTTP 协议语义（{@code GET}/{@code HEAD}、{@code X-Content-Type-Options: nosniff}、
 * {@code Accept-Ranges: bytes}、{@code ETag}/{@code Last-Modified}、{@code If-None-Match -> 304}、
 * {@code Range -> 206 Partial Content / 416}）并协同 {@link StorageInterceptor} 与 {@link StorageMetricsRecorder}。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-17
 */
@Slf4j
@RestController
public class LocalStorageDownloadController {

    private final StorageProperties properties;
    private final Supplier<StorageDriverFactory> factorySupplier;
    private final Supplier<StorageDriver> defaultDriverSupplier;
    private final StorageMetricsRecorder metricsRecorder;
    private final List<StorageInterceptor> interceptors;

    /**
     * 单源向后兼容构造函数
     */
    public LocalStorageDownloadController(StorageProperties properties, StorageDriver storageDriver) {
        this(properties, () -> null, () -> storageDriver, StorageMetricsRecorder.NOOP, Collections.emptyList());
    }

    /**
     * 多源工厂直接装配构造函数
     */
    public LocalStorageDownloadController(StorageProperties properties, StorageDriverFactory driverFactory) {
        this(properties, () -> driverFactory, () -> null, StorageMetricsRecorder.NOOP, Collections.emptyList());
    }

    /**
     * Spring 自动装配三参向后兼容构造函数
     */
    public LocalStorageDownloadController(
            StorageProperties properties,
            ObjectProvider<StorageDriverFactory> driverFactoryProvider,
            ObjectProvider<StorageDriver> defaultDriverProvider) {
        this(properties, driverFactoryProvider, defaultDriverProvider, null, null);
    }

    /**
     * Spring 自动装配完整构造函数（接入可选指标记录器与拦截器链）
     */
    @Autowired
    public LocalStorageDownloadController(
            StorageProperties properties,
            ObjectProvider<StorageDriverFactory> driverFactoryProvider,
            ObjectProvider<StorageDriver> defaultDriverProvider,
            ObjectProvider<StorageMetricsRecorder> metricsRecorderProvider,
            ObjectProvider<StorageInterceptor> interceptorsProvider) {
        this(
                properties,
                () -> driverFactoryProvider != null ? driverFactoryProvider.getIfAvailable() : null,
                () -> defaultDriverProvider != null ? defaultDriverProvider.getIfAvailable() : null,
                metricsRecorderProvider != null ? metricsRecorderProvider.getIfAvailable(() -> StorageMetricsRecorder.NOOP) : StorageMetricsRecorder.NOOP,
                resolveSortedInterceptors(interceptorsProvider)
        );
    }

    private LocalStorageDownloadController(
            StorageProperties properties,
            Supplier<StorageDriverFactory> factorySupplier,
            Supplier<StorageDriver> defaultDriverSupplier,
            StorageMetricsRecorder metricsRecorder,
            List<StorageInterceptor> interceptors) {
        this.properties = properties;
        this.factorySupplier = factorySupplier;
        this.defaultDriverSupplier = defaultDriverSupplier;
        this.metricsRecorder = metricsRecorder != null ? metricsRecorder : StorageMetricsRecorder.NOOP;
        this.interceptors = interceptors != null ? interceptors : Collections.emptyList();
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
     * 预签名只读安全下载端点（6 参向后兼容便捷重载）
     */
    public ResponseEntity<Resource> download(
            String path,
            long expires,
            String signature,
            String filename,
            String contentType,
            String disposition) {
        return download(path, expires, signature, filename, contentType, disposition, null, null);
    }

    /**
     * 预签名只读安全下载端点（7 参向后兼容便捷重载）
     */
    public ResponseEntity<Resource> download(
            String path,
            long expires,
            String signature,
            String filename,
            String contentType,
            String disposition,
            String source) {
        return download(path, expires, signature, filename, contentType, disposition, source, null);
    }

    /**
     * 预签名只读安全下载端点（完整支持 GET/HEAD、nosniff、ETag/304、Range 206 与多源动态路由）
     */
    @RequestMapping(
            value = "${ateng.boot.storage.local.download-endpoint:/storage/local/download}",
            method = {RequestMethod.GET, RequestMethod.HEAD}
    )
    public ResponseEntity<Resource> download(
            @RequestParam("path") String path,
            @RequestParam("expires") long expires,
            @RequestParam("signature") String signature,
            @RequestParam(value = "filename", required = false) String filename,
            @RequestParam(value = "contentType", required = false) String contentType,
            @RequestParam(value = "disposition", required = false) String disposition,
            @RequestParam(value = "source", required = false) String source,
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
            log.warn("预签名下载路径非法或包含路径遍历攻击: rawPath={}, cause={}", path, e.getMessage());
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).build();
        }

        // 2. 时效性有效校验（过期阻断返回 403）
        long now = Instant.now().getEpochSecond();
        if (now > expires) {
            metricsRecorder.recordSecurityBlocked("signature");
            log.warn("预签名下载外链已过期: path={}, expires={}, now={}", cleanPath, expires, now);
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }

        // 3. 按 source 动态解析目标本地驱动（非 LocalDriver 直接抛出语义化 StorageException，未知源返回 400）
        LocalDriver localDriver = LocalStorageEndpointSupport.resolveLocalDriver(
                factorySupplier.get(), defaultDriverSupplier.get(), source);
        if (localDriver == null) {
            log.warn("未找到对应的本地存储驱动: source={}", source);
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).build();
        }

        // 4. 签名合法性防篡改校验（签名无效返回 403）
        String secretKey = LocalStorageEndpointSupport.resolveSecretKey(localDriver, properties);
        String signatureSource = LocalStorageEndpointSupport.normalizeOptionalSource(source);
        String payload;
        try {
            payload = StorageSecurityUtil.buildPresignedDownloadSignaturePayload(
                    cleanPath, expires, filename, contentType, disposition, signatureSource);
        } catch (StorageException e) {
            metricsRecorder.recordSecurityBlocked("signature");
            log.warn("预签名下载参数包含非法控制字符: path={}, cause={}", cleanPath, e.getMessage());
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).build();
        }
        if (secretKey == null || secretKey.isBlank() || !StorageSecurityUtil.verifyHmacSha256(payload, secretKey, signature)) {
            metricsRecorder.recordSecurityBlocked("signature");
            log.warn("预签名下载外链签名校验失败或已被篡改: path={}, expires={}, source={}", cleanPath, expires, signatureSource);
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }

        // 5. 对象存在性检查
        if (!localDriver.exists(cleanPath)) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }

        // 6. 触发 StorageInterceptor.beforeDownload（Fail-Fast）
        String effectiveSourceKey = (signatureSource != null && !signatureSource.isBlank()) ? signatureSource : "primary";
        StorageOperationContext interceptorCtx = StorageOperationContext.builder()
                .sourceKey(effectiveSourceKey)
                .operation(StorageOperationContext.OP_DOWNLOAD)
                .channel(StorageOperationContext.CHANNEL_PRESIGNED_DIRECT)
                .path(cleanPath)
                .build();

        Throwable failure = null;
        try {
            for (StorageInterceptor interceptor : this.interceptors) {
                interceptor.beforeDownload(interceptorCtx);
            }

            StorageObject metadata = localDriver.getMetadata(cleanPath);
            StorageResource resource = new StorageResource(cleanPath, localDriver, metadata);
            long contentLength = metadata.getSize() != null ? metadata.getSize() : 0L;

            // 校验并解析 MediaType（非法 Content-Type 返回 400 而非 500）
            String effectiveContentType = (contentType != null && !contentType.isBlank())
                    ? contentType.replace("\r", "").replace("\n", "").trim()
                    : resource.getContentType();
            MediaType mediaType;
            try {
                mediaType = MediaType.parseMediaType(effectiveContentType);
            } catch (InvalidMediaTypeException ex) {
                log.warn("预签名下载请求指定了非法的 MediaType: contentType={}", effectiveContentType);
                return ResponseEntity.status(HttpStatus.BAD_REQUEST).build();
            }

            String effectiveDisposition;
            if (disposition != null && !disposition.isBlank()) {
                effectiveDisposition = disposition.replace("\r", "").replace("\n", "").trim();
            } else if (filename != null && !filename.isBlank()) {
                effectiveDisposition = StorageSecurityUtil.formatContentDisposition(filename);
            } else {
                effectiveDisposition = StorageSecurityUtil.formatContentDisposition(resource.getFilename());
            }

            String quotedEtag = formatQuotedEtag(metadata.getEtag());
            long lastModifiedEpoch = metadata.getLastModified() != null ? metadata.getLastModified().toEpochMilli() : -1L;
            boolean isHead = request != null && HttpMethod.HEAD.matches(request.getMethod());

            // 7. 条件缓存校验：If-None-Match 命中 ETag 返回 304 Not Modified
            String ifNoneMatch = request != null ? request.getHeader(HttpHeaders.IF_NONE_MATCH) : null;
            if (quotedEtag != null && isEtagMatched(ifNoneMatch, quotedEtag)) {
                ResponseEntity.BodyBuilder notModified = ResponseEntity.status(HttpStatus.NOT_MODIFIED)
                        .header("X-Content-Type-Options", "nosniff")
                        .header(HttpHeaders.ACCEPT_RANGES, "bytes")
                        .eTag(quotedEtag);
                if (lastModifiedEpoch > 0) {
                    notModified.lastModified(lastModifiedEpoch);
                }
                metricsRecorder.recordOperation("download", "local", "success", Duration.ofNanos(System.nanoTime() - startNanos));
                return notModified.build();
            }

            // 8. HEAD 请求仅下发标准元数据响应头，不打开文件流
            if (isHead) {
                ResponseEntity.BodyBuilder headBuilder = ResponseEntity.ok()
                        .header("X-Content-Type-Options", "nosniff")
                        .header(HttpHeaders.ACCEPT_RANGES, "bytes")
                        .header(HttpHeaders.CONTENT_DISPOSITION, effectiveDisposition)
                        .contentType(mediaType)
                        .contentLength(contentLength);
                if (quotedEtag != null) {
                    headBuilder.eTag(quotedEtag);
                }
                if (lastModifiedEpoch > 0) {
                    headBuilder.lastModified(lastModifiedEpoch);
                }
                metricsRecorder.recordOperation("download", "local", "success", Duration.ofNanos(System.nanoTime() - startNanos));
                return headBuilder.build();
            }

            // 9. HTTP Range 206 断点续传处理（避免手工硬写总文件 Content-Length 导致 Range 损坏）
            String rangeHeader = request != null ? request.getHeader(HttpHeaders.RANGE) : null;
            if (rangeHeader != null && !rangeHeader.isBlank()) {
                return buildRangeResponse(localDriver, cleanPath, contentLength, rangeHeader,
                        mediaType, effectiveDisposition, quotedEtag, lastModifiedEpoch, startNanos);
            }

            // 10. 常规完整流式响应
            ResponseEntity.BodyBuilder okBuilder = ResponseEntity.ok()
                    .header("X-Content-Type-Options", "nosniff")
                    .header(HttpHeaders.ACCEPT_RANGES, "bytes")
                    .header(HttpHeaders.CONTENT_DISPOSITION, effectiveDisposition)
                    .contentType(mediaType)
                    .contentLength(contentLength);
            if (quotedEtag != null) {
                okBuilder.eTag(quotedEtag);
            }
            if (lastModifiedEpoch > 0) {
                okBuilder.lastModified(lastModifiedEpoch);
            }
            metricsRecorder.recordOperation("download", "local", "success", Duration.ofNanos(System.nanoTime() - startNanos));
            if (contentLength > 0) {
                metricsRecorder.recordBytes("download", "local", contentLength);
            }
            return okBuilder.body(resource);
        } catch (StorageException e) {
            failure = e;
            metricsRecorder.recordOperation("download", "local", "error", Duration.ofNanos(System.nanoTime() - startNanos));
            var rc = e.getResultCode();
            if (rc == StorageResultCode.OBJECT_NOT_FOUND) {
                return ResponseEntity.notFound().build();
            }
            if (rc == StorageResultCode.INVALID_PATH) {
                return ResponseEntity.status(HttpStatus.BAD_REQUEST).build();
            }
            if (rc == StorageResultCode.STORAGE_ACCESS_DENIED || rc == StorageResultCode.PRESIGNED_URL_INVALID) {
                log.warn("预签名下载被拦截或业务拒绝: path={}, code={}, cause={}", cleanPath, e.getCode(), e.getMessage());
                return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
            }
            log.error("预签名下载存储读取异常: path={}, code={}, cause={}", cleanPath, e.getCode(), e.getMessage(), e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        } catch (Exception e) {
            failure = e;
            metricsRecorder.recordOperation("download", "local", "error", Duration.ofNanos(System.nanoTime() - startNanos));
            log.error("读取预签名下载本地文件流异常: path={}", cleanPath, e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        } finally {
            interceptorCtx.setError(failure);
            interceptorCtx.setDuration(Duration.ofNanos(System.nanoTime() - startNanos));
            invokeAfterDownloadSafely(interceptorCtx);
        }
    }

    private ResponseEntity<Resource> buildRangeResponse(LocalDriver localDriver,
                                                        String cleanPath,
                                                        long contentLength,
                                                        String rangeHeader,
                                                        MediaType mediaType,
                                                        String effectiveDisposition,
                                                        String quotedEtag,
                                                        long lastModifiedEpoch,
                                                        long startNanos) {
        if (contentLength <= 0) {
            return ResponseEntity.status(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE)
                    .header(HttpHeaders.CONTENT_RANGE, "bytes */0")
                    .header("X-Content-Type-Options", "nosniff")
                    .build();
        }
        List<HttpRange> ranges;
        try {
            ranges = HttpRange.parseRanges(rangeHeader);
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.status(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE)
                    .header(HttpHeaders.CONTENT_RANGE, "bytes */" + contentLength)
                    .header("X-Content-Type-Options", "nosniff")
                    .build();
        }
        if (ranges.isEmpty()) {
            return ResponseEntity.status(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE)
                    .header(HttpHeaders.CONTENT_RANGE, "bytes */" + contentLength)
                    .header("X-Content-Type-Options", "nosniff")
                    .build();
        }

        HttpRange range = ranges.get(0);
        long start = range.getRangeStart(contentLength);
        long end = range.getRangeEnd(contentLength);
        if (start < 0 || start >= contentLength || start > end) {
            return ResponseEntity.status(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE)
                    .header(HttpHeaders.CONTENT_RANGE, "bytes */" + contentLength)
                    .header("X-Content-Type-Options", "nosniff")
                    .build();
        }

        long rangeLength = end - start + 1;
        InputStream sliceStream = localDriver.download(cleanPath, start, rangeLength);
        try {
            ResponseEntity.BodyBuilder partial = ResponseEntity.status(HttpStatus.PARTIAL_CONTENT)
                    .header("X-Content-Type-Options", "nosniff")
                    .header(HttpHeaders.ACCEPT_RANGES, "bytes")
                    .header(HttpHeaders.CONTENT_DISPOSITION, effectiveDisposition)
                    .header(HttpHeaders.CONTENT_RANGE, "bytes " + start + "-" + end + "/" + contentLength)
                    .contentType(mediaType)
                    .contentLength(rangeLength);
            if (quotedEtag != null) {
                partial.eTag(quotedEtag);
            }
            if (lastModifiedEpoch > 0) {
                partial.lastModified(lastModifiedEpoch);
            }
            metricsRecorder.recordOperation("download", "local", "success", Duration.ofNanos(System.nanoTime() - startNanos));
            metricsRecorder.recordBytes("download", "local", rangeLength);
            return partial.body(new InputStreamResource(sliceStream));
        } catch (Throwable ex) {
            try {
                sliceStream.close();
            } catch (IOException ignored) {
            }
            throw ex;
        }
    }

    private static String formatQuotedEtag(String rawEtag) {
        if (rawEtag == null || rawEtag.isBlank()) {
            return null;
        }
        String clean = rawEtag.trim();
        if (clean.startsWith("\"") && clean.endsWith("\"") && clean.length() >= 2) {
            return clean;
        }
        return "\"" + clean.replace("\"", "") + "\"";
    }

    private static boolean isEtagMatched(String ifNoneMatch, String quotedEtag) {
        if (ifNoneMatch == null || ifNoneMatch.isBlank() || quotedEtag == null) {
            return false;
        }
        String trimmedHeader = ifNoneMatch.trim();
        if ("*".equals(trimmedHeader)) {
            return true;
        }
        String targetBare = stripWeakAndQuotes(quotedEtag);
        for (String candidate : trimmedHeader.split(",")) {
            if (targetBare.equals(stripWeakAndQuotes(candidate))) {
                return true;
            }
        }
        return false;
    }

    private static String stripWeakAndQuotes(String tag) {
        String clean = tag.trim();
        if (clean.startsWith("W/") || clean.startsWith("w/")) {
            clean = clean.substring(2).trim();
        }
        if (clean.startsWith("\"") && clean.endsWith("\"") && clean.length() >= 2) {
            clean = clean.substring(1, clean.length() - 1);
        }
        return clean;
    }

    private void invokeAfterDownloadSafely(StorageOperationContext ctx) {
        for (StorageInterceptor interceptor : this.interceptors) {
            try {
                interceptor.afterDownload(ctx);
            } catch (Throwable ex) {
                if (ex instanceof VirtualMachineError err) {
                    throw err;
                }
                log.warn("StorageInterceptor.afterDownload 执行异常 (Fail-Safe 隔离): interceptor={}, path={}, error={}",
                        interceptor.getClass().getName(), ctx.getPath(), ex.getMessage());
            }
        }
    }
}
