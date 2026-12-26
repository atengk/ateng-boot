package io.github.atengk.boot.storage.template;

import io.github.atengk.boot.core.model.PageQuery;
import io.github.atengk.boot.core.model.PageResult;
import io.github.atengk.boot.core.util.FileUtil;
import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.core.util.TransactionUtil;
import io.github.atengk.boot.storage.context.StorageContextHolder;
import io.github.atengk.boot.storage.driver.LocalDriver;
import io.github.atengk.boot.storage.driver.StorageDriver;
import io.github.atengk.boot.storage.event.StorageDeletedEvent;
import io.github.atengk.boot.storage.event.StorageUploadedEvent;
import io.github.atengk.boot.storage.exception.StorageException;
import io.github.atengk.boot.storage.exception.StorageResultCode;
import io.github.atengk.boot.storage.factory.StorageDriverFactory;
import io.github.atengk.boot.storage.guard.StorageGuard;
import io.github.atengk.boot.storage.interceptor.StorageInterceptor;
import io.github.atengk.boot.storage.interceptor.StorageOperationContext;
import io.github.atengk.boot.storage.metrics.StorageMetricsRecorder;
import io.github.atengk.boot.storage.model.HashAlgorithm;
import io.github.atengk.boot.storage.model.PrefixCleanupResult;
import io.github.atengk.boot.storage.model.PresignedDownloadRequest;
import io.github.atengk.boot.storage.model.PresignedUploadRequest;
import io.github.atengk.boot.storage.model.PresignedUrl;
import io.github.atengk.boot.storage.model.StorageChunkPart;
import io.github.atengk.boot.storage.model.StorageCursorPage;
import io.github.atengk.boot.storage.model.StorageObject;
import io.github.atengk.boot.storage.model.StorageUploadRequest;
import io.github.atengk.boot.storage.resource.StorageResource;
import io.github.atengk.boot.storage.util.StorageHashUtil;
import io.github.atengk.boot.storage.util.StorageSecurityUtil;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.ApplicationEventPublisherAware;
import org.springframework.core.annotation.AnnotationAwareOrderComparator;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 存储操作核心受管高阶门面
 * <p>
 * 负责全链路参数清洗、安全防卫、可插拔拦截器链、低基数可观测性埋点、端到端流式完整性校验、
 * Web 文件适配、Spring 资源桥接、事务协同、生命周期事件广播与多存储源动态路由调度。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-17
 */
@Slf4j
public class StorageTemplate implements StorageOperations, ApplicationEventPublisherAware {

    private static final DateTimeFormatter ARCHIVE_DATE_FORMATTER = DateTimeFormatter.ofPattern("yyyy/MM/dd");

    private final StorageDriver defaultDriver;

    private final StorageDriver rootPrimaryDriver;

    private final StorageDriverFactory factory;

    private final Map<String, StorageDriver> driverMap;

    private final boolean bound;

    private final String boundSourceKey;

    private ApplicationEventPublisher eventPublisher;

    private StorageGuard storageGuard;

    private StorageMetricsRecorder metricsRecorder = StorageMetricsRecorder.NOOP;

    private List<StorageInterceptor> interceptors = Collections.emptyList();

    private Duration maxPresignDuration = StorageSecurityUtil.DEFAULT_MAX_PRESIGN_DURATION;

    private int maxListKeys = 10_000;

    // ==========================================
    // 构造函数与依赖装配
    // ==========================================

    public StorageTemplate(StorageDriver defaultDriver) {
        this(defaultDriver, null, Collections.emptyMap(), false, null);
    }

    public StorageTemplate(StorageDriverFactory factory) {
        this(factory != null ? factory.getPrimaryDriver() : null, factory,
                factory != null ? factory.getAllDrivers() : Collections.emptyMap(), false, null);
    }

    public StorageTemplate(StorageDriver defaultDriver, StorageDriverFactory factory) {
        this(defaultDriver, factory, factory != null ? factory.getAllDrivers() : Collections.emptyMap(), false, null);
    }

    public StorageTemplate(StorageDriver defaultDriver, Map<String, StorageDriver> driverMap) {
        this(defaultDriver, null, driverMap, false, null);
    }

    public StorageTemplate(StorageDriver defaultDriver, StorageDriverFactory factory,
                           Map<String, StorageDriver> driverMap, boolean bound) {
        this(defaultDriver, factory, driverMap, bound, null);
    }

    public StorageTemplate(StorageDriver defaultDriver, StorageDriverFactory factory,
                           Map<String, StorageDriver> driverMap, boolean bound, String boundSourceKey) {
        this(defaultDriver, defaultDriver, factory, driverMap, bound, boundSourceKey);
    }

    private StorageTemplate(StorageDriver defaultDriver, StorageDriver rootPrimaryDriver, StorageDriverFactory factory,
                            Map<String, StorageDriver> driverMap, boolean bound, String boundSourceKey) {
        if (defaultDriver == null) {
            throw new IllegalArgumentException("Default StorageDriver must not be null");
        }
        this.defaultDriver = defaultDriver;
        this.rootPrimaryDriver = rootPrimaryDriver != null ? rootPrimaryDriver : defaultDriver;
        this.factory = factory;
        this.driverMap = (driverMap != null && !driverMap.isEmpty())
                ? new HashMap<>(driverMap)
                : Collections.emptyMap();
        this.bound = bound;
        this.boundSourceKey = boundSourceKey;
    }

    @Override
    public void setApplicationEventPublisher(ApplicationEventPublisher applicationEventPublisher) {
        this.eventPublisher = applicationEventPublisher;
    }

    public StorageGuard getStorageGuard() {
        return this.storageGuard;
    }

    public void setStorageGuard(StorageGuard storageGuard) {
        this.storageGuard = storageGuard;
    }

    public StorageMetricsRecorder getMetricsRecorder() {
        return this.metricsRecorder;
    }

    public void setMetricsRecorder(StorageMetricsRecorder metricsRecorder) {
        this.metricsRecorder = metricsRecorder != null ? metricsRecorder : StorageMetricsRecorder.NOOP;
    }

    public List<StorageInterceptor> getInterceptors() {
        return this.interceptors;
    }

    public void setInterceptors(List<StorageInterceptor> interceptors) {
        if (interceptors == null || interceptors.isEmpty()) {
            this.interceptors = Collections.emptyList();
            return;
        }
        List<StorageInterceptor> sorted = new ArrayList<>();
        for (StorageInterceptor interceptor : interceptors) {
            if (interceptor != null) {
                sorted.add(interceptor);
            }
        }
        AnnotationAwareOrderComparator.sort(sorted);
        this.interceptors = Collections.unmodifiableList(sorted);
    }

    public Duration getMaxPresignDuration() {
        return this.maxPresignDuration;
    }

    public void setMaxPresignDuration(Duration maxPresignDuration) {
        if (maxPresignDuration != null && !maxPresignDuration.isNegative() && !maxPresignDuration.isZero()) {
            this.maxPresignDuration = maxPresignDuration;
        }
    }

    public int getMaxListKeys() {
        return this.maxListKeys;
    }

    public void setMaxListKeys(int maxListKeys) {
        this.maxListKeys = maxListKeys;
    }

    // ==========================================
    // 动态多源路由与绑定句柄
    // ==========================================

    @Override
    public StorageOperations use(String sourceKey) {
        if (sourceKey == null || sourceKey.isBlank()) {
            if (this.bound) {
                return createPrimaryBoundTemplate();
            }
            return this;
        }
        if ("primary".equalsIgnoreCase(sourceKey) || "default".equalsIgnoreCase(sourceKey)) {
            return createPrimaryBoundTemplate();
        }
        StorageDriver targetDriver = resolveNamedDriver(sourceKey.trim());
        return createBoundTemplate(targetDriver, sourceKey.trim());
    }

    private StorageDriver resolveNamedDriver(String sourceKey) {
        if ("primary".equalsIgnoreCase(sourceKey) || "default".equalsIgnoreCase(sourceKey)) {
            return this.factory != null ? this.factory.getPrimaryDriver() : this.rootPrimaryDriver;
        }
        StorageDriver targetDriver = null;
        if (this.factory != null) {
            targetDriver = this.factory.getDriver(sourceKey);
        } else if (this.driverMap != null) {
            targetDriver = this.driverMap.get(sourceKey);
        }
        if (targetDriver == null) {
            throw new StorageException(StorageResultCode.STORAGE_SOURCE_NOT_FOUND, "未找到指定的存储源: " + sourceKey);
        }
        return targetDriver;
    }

    private StorageTemplate createPrimaryBoundTemplate() {
        StorageDriver primaryDriver = this.factory != null
                ? this.factory.getPrimaryDriver()
                : this.rootPrimaryDriver;
        String primaryKey = (this.factory != null && this.factory.getPrimary() != null)
                ? this.factory.getPrimary()
                : "primary";
        return createBoundTemplate(primaryDriver, primaryKey);
    }

    private StorageTemplate createBoundTemplate(StorageDriver targetDriver, String targetSourceKey) {
        StorageTemplate sub = new StorageTemplate(targetDriver, this.rootPrimaryDriver, this.factory, this.driverMap, true, targetSourceKey);
        sub.setApplicationEventPublisher(this.eventPublisher);
        sub.setStorageGuard(this.storageGuard);
        sub.setMetricsRecorder(this.metricsRecorder);
        sub.setInterceptors(this.interceptors);
        sub.setMaxPresignDuration(this.maxPresignDuration);
        sub.setMaxListKeys(this.maxListKeys);
        return sub;
    }

    // ==========================================
    // 上传与事务回滚补偿
    // ==========================================

    @Override
    public StorageObject upload(String path, InputStream in) {
        return upload(path, in, null, -1);
    }

    @Override
    public StorageObject upload(String path, InputStream in, String contentType) {
        return upload(path, in, contentType, -1);
    }

    @Override
    public StorageObject upload(String path, InputStream in, String contentType, long size) {
        return upload(path, in, contentType, size, null);
    }

    @Override
    public StorageObject upload(String path, InputStream in, String contentType, long size, Map<String, String> userMetadata) {
        return upload(path, in, contentType, size, userMetadata, false);
    }

    @Override
    public StorageObject upload(String path, InputStream in, String contentType, long size, Map<String, String> userMetadata, boolean publicRead) {
        return executeUpload(StorageUploadRequest.builder()
                .path(path)
                .inputStream(in)
                .contentType(contentType)
                .size(size)
                .userMetadata(userMetadata)
                .publicRead(publicRead)
                .overwrite(true)
                .build(), true);
    }

    @Override
    public StorageObject upload(StorageUploadRequest request) {
        return executeUpload(request, request != null && request.isOverwrite());
    }

    @Override
    public StorageObject uploadIfAbsent(MultipartFile file, String path) {
        return uploadMultipartFile(path, file, null, false, false);
    }

    @Override
    public StorageObject uploadIfAbsent(InputStream in, String path, String contentType, long size) {
        return executeUpload(StorageUploadRequest.builder()
                .path(path)
                .inputStream(in)
                .contentType(contentType)
                .size(size)
                .overwrite(false)
                .build(), false);
    }

    @Override
    public StorageObject uploadIfAbsent(StorageUploadRequest request) {
        return executeUpload(request, false);
    }

    @Override
    public StorageObject uploadWithRollbackDelete(MultipartFile file, String path) {
        StorageObject uploaded = upload(path, file);
        registerRollbackDelete(uploaded.getPath());
        return uploaded;
    }

    @Override
    public StorageObject uploadWithRollbackDelete(InputStream in, String path, String contentType, long size) {
        StorageObject uploaded = upload(path, in, contentType, size);
        registerRollbackDelete(uploaded.getPath());
        return uploaded;
    }

    @Override
    public StorageObject uploadWithRollbackDelete(StorageUploadRequest request) {
        StorageObject uploaded = upload(request);
        registerRollbackDelete(uploaded.getPath());
        return uploaded;
    }

    @Override
    public void registerRollbackDelete(String path) {
        String cleanPath = StorageSecurityUtil.normalizePath(path);
        StorageTemplate boundHandle = captureBoundHandle();
        TransactionUtil.executeAfterRollback(() ->
                executeSafelyInTx(boundHandle, "事务回滚补偿删除孤儿对象", cleanPath, () -> boundHandle.delete(cleanPath)));
    }

    private StorageObject executeUpload(StorageUploadRequest request, boolean overwrite) {
        if (request == null) {
            throw new StorageException(StorageResultCode.UPLOAD_FAILED, "上传请求对象不能为空");
        }
        if (request.getPath() == null || request.getPath().isBlank()) {
            throw new StorageException(StorageResultCode.INVALID_PATH, "目标存储路径不能为空");
        }
        if (request.getInputStream() == null) {
            throw new StorageException(StorageResultCode.UPLOAD_FAILED, "上传对象输入流不能为空");
        }

        String cleanPath = StorageSecurityUtil.normalizePath(request.getPath());
        StorageDriver driver = getDriver();
        String sourceKey = getCurrentSourceKey();
        String driverTag = StorageSecurityUtil.resolveDriverMetricTag(driver);
        long startNanos = System.nanoTime();

        // 1. 构建拦截器上下文并执行前置拦截（Fail-Fast），允许拦截器增补元数据/标签/Content-Type
        Map<String, String> mutableMetadata = request.getUserMetadata() != null
                ? new LinkedHashMap<>(request.getUserMetadata())
                : null;
        Map<String, String> mutableTags = request.getTags() != null
                ? new LinkedHashMap<>(request.getTags())
                : null;
        StorageOperationContext interceptorCtx = StorageOperationContext.builder()
                .sourceKey(sourceKey)
                .operation(StorageOperationContext.OP_UPLOAD)
                .channel(StorageOperationContext.CHANNEL_TEMPLATE)
                .path(cleanPath)
                .contentType(request.getContentType())
                .size(request.getSize())
                .userMetadata(mutableMetadata)
                .tags(mutableTags)
                .build();

        StorageObject metadata = null;
        Throwable failure = null;
        try {
            invokeBeforeUpload(interceptorCtx);

            String effectiveContentType = interceptorCtx.getContentType();
            Map<String, String> effectiveUserMetadata = interceptorCtx.getUserMetadata();
            Map<String, String> effectiveTags = interceptorCtx.getTags();
            InputStream effectiveStream = request.getInputStream();

            // 2. 安全防卫（含已知容量前置检验、魔数/SVG 扫描、未知流运行时有界计数流熔断）
            if (this.storageGuard != null && this.storageGuard.isEnabled()) {
                if (request.getSize() > 0) {
                    this.storageGuard.validateFileSize(request.getSize());
                }
                StorageGuard.GuardResult guardResult = this.storageGuard.inspect(cleanPath, effectiveStream, effectiveContentType);
                effectiveStream = guardResult.getGuardedStream();
                if ((effectiveContentType == null || effectiveContentType.isBlank() || "application/octet-stream".equals(effectiveContentType))
                        && guardResult.getDetectedMimeType() != null) {
                    effectiveContentType = guardResult.getDetectedMimeType();
                }
            }

            // 3. 端到端完整性流式哈希包装（零额外堆缓冲）
            String expectedHash = (request.getExpectedHash() != null && !request.getExpectedHash().isBlank())
                    ? request.getExpectedHash().trim()
                    : null;
            HashAlgorithm hashAlgorithm = request.getHashAlgorithm() != null ? request.getHashAlgorithm() : HashAlgorithm.SHA256;
            boolean driverHandlesHashAtomically = (expectedHash != null && driver instanceof LocalDriver);
            StorageHashUtil.HashingInputStream hashingStream = null;
            if (expectedHash != null && !driverHandlesHashAtomically) {
                hashingStream = StorageHashUtil.wrap(effectiveStream, hashAlgorithm);
                effectiveStream = hashingStream;
            }

            // 4. 按是否存在对象级扩展控制选择精确驱动方法（向后兼容既有 mock 驱动单测）
            StorageUploadRequest effectiveRequest = StorageUploadRequest.builder()
                    .path(cleanPath)
                    .inputStream(effectiveStream)
                    .contentType(effectiveContentType)
                    .size(request.getSize())
                    .userMetadata(effectiveUserMetadata)
                    .publicRead(request.isPublicRead())
                    .overwrite(overwrite)
                    .storageClass(request.getStorageClass())
                    .serverSideEncryption(request.getServerSideEncryption())
                    .kmsKeyId(request.getKmsKeyId())
                    .cacheControl(request.getCacheControl())
                    .contentDisposition(request.getContentDisposition())
                    .tags(effectiveTags)
                    .expectedHash(driverHandlesHashAtomically ? expectedHash : null)
                    .hashAlgorithm(hashAlgorithm)
                    .build();

            if (hasExtendedUploadOptions(effectiveRequest) || driverHandlesHashAtomically) {
                metadata = driver.upload(effectiveRequest);
            } else {
                metadata = overwrite
                        ? driver.upload(cleanPath, effectiveStream, effectiveContentType, request.getSize(), effectiveUserMetadata, request.isPublicRead())
                        : driver.uploadIfAbsent(cleanPath, effectiveStream, effectiveContentType, request.getSize(), effectiveUserMetadata, request.isPublicRead());
            }

            // 5. 若由模板层负责流式完整性比对，校验不通过立即清理刚落盘对象并抛 40021
            if (hashingStream != null) {
                String actualHash = hashingStream.getHashHex();
                if (!StorageHashUtil.verifyHash(actualHash, expectedHash)) {
                    this.metricsRecorder.recordSecurityBlocked("hash_mismatch");
                    cleanupHashMismatchObjectSafely(driver, cleanPath);
                    throw new StorageException(StorageResultCode.STORAGE_HASH_MISMATCH,
                            "上传对象完整性散列校验失败（已清理受损对象）: path=" + cleanPath
                                    + ", algorithm=" + hashAlgorithm + ", expected=" + expectedHash + ", actual=" + actualHash);
                }
            }

            // 6. 上报成功指标并广播审计事件
            long bytesUploaded = (metadata != null && metadata.getSize() != null && metadata.getSize() > 0)
                    ? metadata.getSize()
                    : Math.max(0L, request.getSize());
            Duration elapsed = Duration.ofNanos(System.nanoTime() - startNanos);
            this.metricsRecorder.recordOperation("upload", driverTag, "success", elapsed);
            if (bytesUploaded > 0) {
                this.metricsRecorder.recordBytes("upload", driverTag, bytesUploaded);
            }

            if (metadata != null) {
                publishEventSafely(new StorageUploadedEvent(this, sourceKey, metadata.getPath(), metadata.getSize(), metadata.getContentType()));
            }
            return metadata;
        } catch (Throwable ex) {
            failure = ex;
            this.metricsRecorder.recordOperation("upload", driverTag, "error", Duration.ofNanos(System.nanoTime() - startNanos));
            if (ex instanceof StorageException se && se.getResultCode() == StorageResultCode.STORAGE_HASH_MISMATCH && driver instanceof LocalDriver) {
                this.metricsRecorder.recordSecurityBlocked("hash_mismatch");
            }
            throw ex;
        } finally {
            interceptorCtx.setResult(metadata);
            interceptorCtx.setError(failure);
            interceptorCtx.setDuration(Duration.ofNanos(System.nanoTime() - startNanos));
            invokeAfterUpload(interceptorCtx);
        }
    }

    private boolean hasExtendedUploadOptions(StorageUploadRequest request) {
        return (request.getStorageClass() != null && !request.getStorageClass().isBlank())
                || (request.getServerSideEncryption() != null && !request.getServerSideEncryption().isBlank())
                || (request.getKmsKeyId() != null && !request.getKmsKeyId().isBlank())
                || (request.getCacheControl() != null && !request.getCacheControl().isBlank())
                || (request.getContentDisposition() != null && !request.getContentDisposition().isBlank())
                || (request.getTags() != null && !request.getTags().isEmpty());
    }

    private void cleanupHashMismatchObjectSafely(StorageDriver driver, String cleanPath) {
        try {
            driver.delete(cleanPath);
        } catch (Throwable cleanupEx) {
            if (cleanupEx instanceof VirtualMachineError err) {
                throw err;
            }
            log.warn("完整性校验失败后清理受损对象异常: path={}, error={}", cleanPath, cleanupEx.getMessage());
        }
    }

    @Override
    public StorageObject uploadPublic(String path, InputStream in) {
        return uploadPublic(path, in, null, -1);
    }

    @Override
    public StorageObject uploadPublic(String path, InputStream in, String contentType) {
        return uploadPublic(path, in, contentType, -1);
    }

    @Override
    public StorageObject uploadPublic(String path, InputStream in, String contentType, long size) {
        return upload(path, in, contentType, size, null, true);
    }

    @Override
    public StorageObject uploadPublic(String path, MultipartFile file) {
        return uploadMultipartFile(path, file, null, true, true);
    }

    @Override
    public StorageObject upload(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new StorageException(StorageResultCode.UPLOAD_FAILED, "上传文件不能为空");
        }
        String archivePath = buildDateArchivePath(file.getOriginalFilename());
        return upload(archivePath, file);
    }

    @Override
    public StorageObject upload(String path, MultipartFile file) {
        return upload(path, file, null);
    }

    private String buildDateArchivePath(String originalFilename) {
        String dateDir = ARCHIVE_DATE_FORMATTER.format(LocalDate.now());
        String uuid = IdUtil.fastSimpleUUID();
        String ext = FileUtil.getExtName(originalFilename);
        String filename = ext.isEmpty() ? uuid : uuid + "." + ext;
        return dateDir + "/" + filename;
    }

    @Override
    public StorageObject upload(String path, MultipartFile file, Map<String, String> userMetadata) {
        return uploadMultipartFile(path, file, userMetadata, false, true);
    }

    private StorageObject uploadMultipartFile(String path, MultipartFile file, Map<String, String> userMetadata, boolean publicRead, boolean overwrite) {
        if (file == null || file.isEmpty()) {
            throw new StorageException(StorageResultCode.UPLOAD_FAILED, "上传文件不能为空");
        }
        String targetPath = path;
        String originalFilename = file.getOriginalFilename();
        if (targetPath == null || targetPath.isBlank()) {
            targetPath = originalFilename;
        } else if (targetPath.endsWith("/") || targetPath.endsWith("\\")) {
            targetPath = targetPath + FileUtil.cleanFilename(originalFilename);
        }

        try (InputStream in = file.getInputStream()) {
            return executeUpload(StorageUploadRequest.builder()
                    .path(targetPath)
                    .inputStream(in)
                    .contentType(file.getContentType())
                    .size(file.getSize())
                    .userMetadata(userMetadata)
                    .publicRead(publicRead)
                    .overwrite(overwrite)
                    .build(), overwrite);
        } catch (IOException e) {
            throw new StorageException(StorageResultCode.UPLOAD_FAILED, "读取 MultipartFile 输入流失败: " + originalFilename, e);
        }
    }

    // ==========================================
    // 下载、流式落盘与响应写出
    // ==========================================

    @Override
    public InputStream download(String path) {
        String cleanPath = StorageSecurityUtil.normalizePath(path);
        StorageDriver driver = getDriver();
        String driverTag = StorageSecurityUtil.resolveDriverMetricTag(driver);
        long startNanos = System.nanoTime();
        StorageOperationContext ctx = StorageOperationContext.builder()
                .sourceKey(getCurrentSourceKey())
                .operation(StorageOperationContext.OP_DOWNLOAD)
                .channel(StorageOperationContext.CHANNEL_TEMPLATE)
                .path(cleanPath)
                .build();

        Throwable failure = null;
        try {
            invokeBeforeDownload(ctx);
            InputStream stream = driver.download(cleanPath);
            this.metricsRecorder.recordOperation("download", driverTag, "success", Duration.ofNanos(System.nanoTime() - startNanos));
            return stream;
        } catch (Throwable ex) {
            failure = ex;
            this.metricsRecorder.recordOperation("download", driverTag, "error", Duration.ofNanos(System.nanoTime() - startNanos));
            throw ex;
        } finally {
            ctx.setError(failure);
            ctx.setDuration(Duration.ofNanos(System.nanoTime() - startNanos));
            invokeAfterDownload(ctx);
        }
    }

    @Override
    public InputStream download(String path, long startOffset, long length) {
        if (startOffset < 0) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "下载起始偏移量不能为负数: " + startOffset);
        }
        if (length <= 0) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "下载读取长度必须大于 0: " + length);
        }
        String cleanPath = StorageSecurityUtil.normalizePath(path);
        StorageDriver driver = getDriver();
        String driverTag = StorageSecurityUtil.resolveDriverMetricTag(driver);
        long startNanos = System.nanoTime();
        StorageOperationContext ctx = StorageOperationContext.builder()
                .sourceKey(getCurrentSourceKey())
                .operation(StorageOperationContext.OP_DOWNLOAD)
                .channel(StorageOperationContext.CHANNEL_TEMPLATE)
                .path(cleanPath)
                .size(length)
                .build();

        Throwable failure = null;
        try {
            invokeBeforeDownload(ctx);
            InputStream stream = driver.download(cleanPath, startOffset, length);
            this.metricsRecorder.recordOperation("download", driverTag, "success", Duration.ofNanos(System.nanoTime() - startNanos));
            return stream;
        } catch (Throwable ex) {
            failure = ex;
            this.metricsRecorder.recordOperation("download", driverTag, "error", Duration.ofNanos(System.nanoTime() - startNanos));
            throw ex;
        } finally {
            ctx.setError(failure);
            ctx.setDuration(Duration.ofNanos(System.nanoTime() - startNanos));
            invokeAfterDownload(ctx);
        }
    }

    @Override
    public long downloadTo(String path, OutputStream out) {
        if (out == null) {
            throw new StorageException(StorageResultCode.DOWNLOAD_FAILED, "目标输出流不能为空");
        }
        StorageDriver driver = getDriver();
        String driverTag = StorageSecurityUtil.resolveDriverMetricTag(driver);
        try (InputStream in = download(path)) {
            if (in == null) {
                throw new StorageException(StorageResultCode.DOWNLOAD_FAILED, "读取存储对象输入流为空: " + path);
            }
            long copied = in.transferTo(out);
            out.flush();
            if (copied > 0) {
                this.metricsRecorder.recordBytes("download", driverTag, copied);
            }
            return copied;
        } catch (IOException e) {
            throw new StorageException(StorageResultCode.DOWNLOAD_FAILED, "流式下载写出目标输出流失败: " + path, e);
        }
    }

    @Override
    public long downloadTo(String path, Path targetFile) {
        if (targetFile == null) {
            throw new StorageException(StorageResultCode.DOWNLOAD_FAILED, "本地目标落盘路径不能为空");
        }
        Path normalizedTarget = targetFile.toAbsolutePath().normalize();
        Path parentDir = normalizedTarget.getParent();
        Path tempFile = null;
        try {
            if (parentDir != null) {
                Files.createDirectories(parentDir);
            }
            tempFile = (parentDir != null)
                    ? Files.createTempFile(parentDir, ".ateng-download-", ".tmp")
                    : Files.createTempFile(".ateng-download-", ".tmp");
            long copied;
            try (OutputStream fileOut = Files.newOutputStream(tempFile)) {
                copied = downloadTo(path, fileOut);
            }
            try {
                Files.move(tempFile, normalizedTarget, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tempFile, normalizedTarget, StandardCopyOption.REPLACE_EXISTING);
            }
            tempFile = null;
            return copied;
        } catch (StorageException e) {
            throw e;
        } catch (IOException e) {
            throw new StorageException(StorageResultCode.DOWNLOAD_FAILED,
                    "流式下载原子落盘失败: path=" + path + ", target=" + normalizedTarget, e);
        } finally {
            if (tempFile != null) {
                try {
                    Files.deleteIfExists(tempFile);
                } catch (IOException ignored) {
                }
            }
        }
    }

    @Override
    public void downloadToResponse(String path, HttpServletResponse response, String downloadFilename) {
        if (response == null) {
            throw new StorageException(StorageResultCode.DOWNLOAD_FAILED, "HttpServletResponse 不能为空");
        }
        String cleanPath = StorageSecurityUtil.normalizePath(path);
        // 1. 先探测元数据并打开流，避免对象不存在时提前写入响应头污染错误响应
        StorageObject meta = getMetadata(cleanPath);
        String effectiveFilename = (downloadFilename != null && !downloadFilename.isBlank())
                ? downloadFilename.trim()
                : FileUtil.cleanFilename(cleanPath);
        String contentType = (meta != null && meta.getContentType() != null && !meta.getContentType().isBlank())
                ? meta.getContentType()
                : StorageSecurityUtil.determineContentType(cleanPath);
        StorageDriver driver = getDriver();
        String driverTag = StorageSecurityUtil.resolveDriverMetricTag(driver);

        try (InputStream in = download(cleanPath)) {
            if (in == null) {
                throw new StorageException(StorageResultCode.DOWNLOAD_FAILED, "读取存储对象输入流为空: " + cleanPath);
            }
            response.setHeader("X-Content-Type-Options", "nosniff");
            response.setContentType(contentType);
            response.setHeader("Content-Disposition", StorageSecurityUtil.formatContentDisposition(effectiveFilename));
            if (meta != null && meta.getSize() != null && meta.getSize() >= 0) {
                response.setContentLengthLong(meta.getSize());
            }
            OutputStream out = response.getOutputStream();
            long copied = in.transferTo(out);
            out.flush();
            if (copied > 0) {
                this.metricsRecorder.recordBytes("download", driverTag, copied);
            }
        } catch (IOException e) {
            throw new StorageException(StorageResultCode.DOWNLOAD_FAILED, "写出 HTTP 下载响应失败: " + cleanPath, e);
        }
    }

    @Override
    public StorageResource getResource(String path) {
        StorageDriver driver = getDriver();
        String sourceKey = getCurrentSourceKey();
        return new StorageResource(path, driver, this.storageGuard, metadata ->
                publishEventSafely(new StorageUploadedEvent(
                        this, sourceKey, metadata.getPath(), metadata.getSize(), metadata.getContentType())));
    }

    @Override
    public StorageObject getMetadata(String path) {
        return getDriver().getMetadata(path);
    }

    @Override
    public Map<String, String> getObjectTags(String path) {
        if (path == null || path.isBlank()) {
            throw new StorageException(StorageResultCode.INVALID_PATH, "存储路径不能为空");
        }
        return getDriver().getObjectTags(path);
    }

    @Override
    public void setObjectTags(String path, Map<String, String> tags) {
        if (path == null || path.isBlank()) {
            throw new StorageException(StorageResultCode.INVALID_PATH, "存储路径不能为空");
        }
        if (tags == null || tags.isEmpty()) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "设置对象标签不能为空");
        }
        getDriver().setObjectTags(path, tags);
    }

    @Override
    public void deleteObjectTags(String path) {
        if (path == null || path.isBlank()) {
            throw new StorageException(StorageResultCode.INVALID_PATH, "存储路径不能为空");
        }
        getDriver().deleteObjectTags(path);
    }

    @Override
    public boolean exists(String path) {
        return getDriver().exists(path);
    }

    // ==========================================
    // 删除、批量删除与事务后置清理
    // ==========================================

    @Override
    public boolean delete(String path) {
        if (path == null || path.isBlank()) {
            // 天然幂等：空路径直接静默返回 true，不触发 normalizePath 异常与无效事件
            return true;
        }
        String cleanPath = StorageSecurityUtil.normalizePath(path);
        StorageDriver driver = getDriver();
        String sourceKey = getCurrentSourceKey();
        String driverTag = StorageSecurityUtil.resolveDriverMetricTag(driver);
        long startNanos = System.nanoTime();
        StorageOperationContext ctx = StorageOperationContext.builder()
                .sourceKey(sourceKey)
                .operation(StorageOperationContext.OP_DELETE)
                .channel(StorageOperationContext.CHANNEL_TEMPLATE)
                .path(cleanPath)
                .build();

        Throwable failure = null;
        try {
            invokeBeforeDelete(ctx);
            boolean result = driver.delete(cleanPath);
            this.metricsRecorder.recordOperation("delete", driverTag, result ? "success" : "error",
                    Duration.ofNanos(System.nanoTime() - startNanos));
            if (result) {
                publishEventSafely(new StorageDeletedEvent(this, sourceKey, cleanPath));
            }
            return result;
        } catch (Throwable ex) {
            failure = ex;
            this.metricsRecorder.recordOperation("delete", driverTag, "error", Duration.ofNanos(System.nanoTime() - startNanos));
            throw ex;
        } finally {
            ctx.setError(failure);
            ctx.setDuration(Duration.ofNanos(System.nanoTime() - startNanos));
            invokeAfterDelete(ctx);
        }
    }

    @Override
    public boolean deleteBatch(List<String> paths) {
        if (paths == null || paths.isEmpty()) {
            return true;
        }
        List<String> cleanPaths = new ArrayList<>(paths.size());
        for (String path : paths) {
            if (path != null && !path.isBlank()) {
                cleanPaths.add(StorageSecurityUtil.normalizePath(path));
            }
        }
        if (cleanPaths.isEmpty()) {
            return true;
        }

        StorageDriver driver = getDriver();
        String sourceKey = getCurrentSourceKey();
        String driverTag = StorageSecurityUtil.resolveDriverMetricTag(driver);
        long startNanos = System.nanoTime();

        List<StorageOperationContext> contexts = new ArrayList<>(cleanPaths.size());
        Throwable failure = null;
        try {
            if (!this.interceptors.isEmpty()) {
                for (String cleanPath : cleanPaths) {
                    StorageOperationContext ctx = StorageOperationContext.builder()
                            .sourceKey(sourceKey)
                            .operation(StorageOperationContext.OP_DELETE)
                            .channel(StorageOperationContext.CHANNEL_TEMPLATE)
                            .path(cleanPath)
                            .build();
                    contexts.add(ctx);
                    invokeBeforeDelete(ctx);
                }
            }
            boolean result = driver.deleteBatch(cleanPaths);
            this.metricsRecorder.recordOperation("delete", driverTag, result ? "success" : "error",
                    Duration.ofNanos(System.nanoTime() - startNanos));
            if (result) {
                for (String cleanPath : cleanPaths) {
                    publishEventSafely(new StorageDeletedEvent(this, sourceKey, cleanPath));
                }
            }
            return result;
        } catch (Throwable ex) {
            failure = ex;
            this.metricsRecorder.recordOperation("delete", driverTag, "error", Duration.ofNanos(System.nanoTime() - startNanos));
            throw ex;
        } finally {
            Duration elapsed = Duration.ofNanos(System.nanoTime() - startNanos);
            for (StorageOperationContext ctx : contexts) {
                ctx.setError(failure);
                ctx.setDuration(elapsed);
                invokeAfterDelete(ctx);
            }
        }
    }

    @Override
    public void deleteAfterCommit(String path) {
        String cleanPath = StorageSecurityUtil.normalizePath(path);
        StorageTemplate boundHandle = captureBoundHandle();
        TransactionUtil.executeAfterCommit(() ->
                executeSafelyInTx(boundHandle, "事务提交后延迟删除对象", cleanPath, () -> boundHandle.delete(cleanPath)));
    }

    @Override
    public void deleteBatchAfterCommit(List<String> paths) {
        if (paths == null || paths.isEmpty()) {
            return;
        }
        List<String> snapshotPaths = new ArrayList<>(paths.size());
        for (String path : paths) {
            if (path != null && !path.isBlank()) {
                snapshotPaths.add(StorageSecurityUtil.normalizePath(path));
            }
        }
        if (snapshotPaths.isEmpty()) {
            return;
        }
        List<String> immutablePaths = Collections.unmodifiableList(snapshotPaths);
        StorageTemplate boundHandle = captureBoundHandle();
        TransactionUtil.executeAfterCommit(() ->
                executeSafelyInTx(boundHandle, "事务提交后批量延迟删除对象", immutablePaths, () -> boundHandle.deleteBatch(immutablePaths)));
    }

    private StorageTemplate captureBoundHandle() {
        return createBoundTemplate(getDriver(), getCurrentSourceKey());
    }

    private void executeSafelyInTx(StorageTemplate boundHandle, String action, Object target, Runnable task) {
        try {
            task.run();
        } catch (Throwable ex) {
            if (ex instanceof VirtualMachineError err) {
                throw err;
            }
            log.error("{} 失败（已隔离防止阻断主事务收尾）: sourceKey={}, target={}, error={}",
                    action, boundHandle.getCurrentSourceKey(), target, ex.getMessage(), ex);
        }
    }

    @Override
    public boolean deletePrefix(String prefix) {
        StorageDriver driver = getDriver();
        String driverTag = StorageSecurityUtil.resolveDriverMetricTag(driver);
        long startNanos = System.nanoTime();
        try {
            boolean result = driver.deletePrefix(prefix);
            this.metricsRecorder.recordOperation("delete", driverTag, result ? "success" : "error",
                    Duration.ofNanos(System.nanoTime() - startNanos));
            if (result && prefix != null && !prefix.isBlank()) {
                publishEventSafely(new StorageDeletedEvent(this, getCurrentSourceKey(), prefix.trim()));
            }
            return result;
        } catch (Throwable ex) {
            this.metricsRecorder.recordOperation("delete", driverTag, "error", Duration.ofNanos(System.nanoTime() - startNanos));
            throw ex;
        }
    }

    @Override
    public boolean deleteDirectory(String dirPath) {
        StorageDriver driver = getDriver();
        String driverTag = StorageSecurityUtil.resolveDriverMetricTag(driver);
        long startNanos = System.nanoTime();
        try {
            boolean result = driver.deleteDirectory(dirPath);
            this.metricsRecorder.recordOperation("delete", driverTag, result ? "success" : "error",
                    Duration.ofNanos(System.nanoTime() - startNanos));
            if (result && dirPath != null && !dirPath.isBlank()) {
                publishEventSafely(new StorageDeletedEvent(this, getCurrentSourceKey(), dirPath.trim()));
            }
            return result;
        } catch (Throwable ex) {
            this.metricsRecorder.recordOperation("delete", driverTag, "error", Duration.ofNanos(System.nanoTime() - startNanos));
            throw ex;
        }
    }

    // ==========================================
    // 复制、移动与跨源传输
    // ==========================================

    @Override
    public boolean copy(String sourcePath, String targetPath) {
        StorageDriver driver = getDriver();
        String driverTag = StorageSecurityUtil.resolveDriverMetricTag(driver);
        long startNanos = System.nanoTime();
        try {
            boolean result = driver.copy(sourcePath, targetPath);
            this.metricsRecorder.recordOperation("copy", driverTag, result ? "success" : "error",
                    Duration.ofNanos(System.nanoTime() - startNanos));
            if (result) {
                publishUploadedEventSafely(targetPath);
            }
            return result;
        } catch (Throwable ex) {
            this.metricsRecorder.recordOperation("copy", driverTag, "error", Duration.ofNanos(System.nanoTime() - startNanos));
            throw ex;
        }
    }

    @Override
    public boolean move(String sourcePath, String targetPath) {
        String cleanSource = StorageSecurityUtil.normalizePath(sourcePath);
        String cleanTarget = StorageSecurityUtil.normalizePath(targetPath);
        StorageDriver driver = getDriver();
        String driverTag = StorageSecurityUtil.resolveDriverMetricTag(driver);
        long startNanos = System.nanoTime();
        try {
            boolean result = driver.move(cleanSource, cleanTarget);
            this.metricsRecorder.recordOperation("move", driverTag, result ? "success" : "error",
                    Duration.ofNanos(System.nanoTime() - startNanos));
            if (result && !cleanSource.equals(cleanTarget)) {
                publishUploadedEventSafely(cleanTarget);
                publishEventSafely(new StorageDeletedEvent(this, getCurrentSourceKey(), cleanSource));
            }
            return result;
        } catch (Throwable ex) {
            this.metricsRecorder.recordOperation("move", driverTag, "error", Duration.ofNanos(System.nanoTime() - startNanos));
            throw ex;
        }
    }

    @Override
    public StorageObject copyTo(String sourcePath, String targetSourceKey, String targetPath) {
        return transferTo(sourcePath, targetSourceKey, targetPath, false);
    }

    @Override
    public StorageObject moveTo(String sourcePath, String targetSourceKey, String targetPath) {
        return transferTo(sourcePath, targetSourceKey, targetPath, true);
    }

    private StorageObject transferTo(String sourcePath, String targetSourceKey, String targetPath, boolean deleteSource) {
        if (targetSourceKey == null || targetSourceKey.isBlank()) {
            throw new StorageException(StorageResultCode.STORAGE_SOURCE_NOT_FOUND, "目标存储源标识不能为空");
        }
        StorageOperations targetOps = use(targetSourceKey);
        StorageTemplate targetTemplate = (StorageTemplate) targetOps;
        String cleanSourcePath = StorageSecurityUtil.normalizePath(sourcePath);
        String cleanTargetPath = StorageSecurityUtil.normalizePath(targetPath);

        StorageDriver sourceDriver = getDriver();
        StorageDriver targetDriver = targetTemplate.getDriver();
        // 1. 同物理驱动引用时直接短路委派给同源 copy/move，避免流回传开销
        if (sourceDriver == targetDriver) {
            boolean samePath = cleanSourcePath.equals(cleanTargetPath);
            boolean ok = deleteSource
                    ? sourceDriver.move(cleanSourcePath, cleanTargetPath)
                    : sourceDriver.copy(cleanSourcePath, cleanTargetPath);
            if (!ok) {
                throw new StorageException(StorageResultCode.OPERATION_FAILED,
                        (deleteSource ? "同存储源移动对象失败: " : "同存储源复制对象失败: ") + cleanSourcePath + " -> " + cleanTargetPath);
            }
            if (!samePath) {
                targetTemplate.publishUploadedEventSafely(cleanTargetPath);
                if (deleteSource) {
                    publishEventSafely(new StorageDeletedEvent(this, getCurrentSourceKey(), cleanSourcePath));
                }
            }
            return targetDriver.getMetadata(cleanTargetPath);
        }

        // 2. 跨物理驱动时读取源元数据、标签与流并在 try-with-resources 中完成目标写盘，确保流释放后才删除源对象
        StorageObject sourceMeta = sourceDriver.getMetadata(cleanSourcePath);
        Map<String, String> sourceTags = readSourceTagsSafely(sourceDriver, cleanSourcePath);
        StorageObject uploaded;
        try (InputStream in = sourceDriver.download(cleanSourcePath)) {
            long size = sourceMeta.getSize() != null ? sourceMeta.getSize() : -1L;
            StorageUploadRequest uploadRequest = StorageUploadRequest.builder()
                    .path(cleanTargetPath)
                    .inputStream(in)
                    .contentType(sourceMeta.getContentType())
                    .size(size)
                    .userMetadata(sourceMeta.getUserMetadata())
                    .tags(sourceTags)
                    .overwrite(true)
                    .build();
            uploaded = targetTemplate.upload(uploadRequest);
        } catch (IOException e) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED,
                    "跨存储源流式传输关闭输入流失败: " + cleanSourcePath + " -> " + cleanTargetPath, e);
        }

        if (deleteSource && sourceDriver.delete(cleanSourcePath)) {
            publishEventSafely(new StorageDeletedEvent(this, getCurrentSourceKey(), cleanSourcePath));
        }
        return uploaded;
    }

    private Map<String, String> readSourceTagsSafely(StorageDriver sourceDriver, String cleanSourcePath) {
        try {
            Map<String, String> tags = sourceDriver.getObjectTags(cleanSourcePath);
            return (tags != null && !tags.isEmpty()) ? tags : null;
        } catch (UnsupportedOperationException ignored) {
            return null;
        } catch (Exception ex) {
            log.debug("跨存储源传输读取源对象标签失败（已降级跳过）: path={}, cause={}", cleanSourcePath, ex.getMessage());
            return null;
        }
    }

    private void publishUploadedEventSafely(String targetPath) {
        StorageObject meta = null;
        try {
            meta = getMetadata(targetPath);
        } catch (Exception ignored) {
        }
        Long size = meta != null ? meta.getSize() : -1L;
        String contentType = meta != null ? meta.getContentType() : null;
        publishEventSafely(new StorageUploadedEvent(this, getCurrentSourceKey(), StorageSecurityUtil.normalizePath(targetPath), size, contentType));
    }

    // ==========================================
    // 常用载荷便捷存取
    // ==========================================

    @Override
    public StorageObject uploadString(String path, String content, Charset charset) {
        if (content == null) {
            throw new StorageException(StorageResultCode.UPLOAD_FAILED, "上传文本内容不能为空");
        }
        Charset effectiveCharset = charset != null ? charset : StandardCharsets.UTF_8;
        byte[] bytes = content.getBytes(effectiveCharset);
        String contentType = "text/plain;charset=" + effectiveCharset.name();
        return upload(path, new ByteArrayInputStream(bytes), contentType, bytes.length);
    }

    @Override
    public String downloadString(String path, Charset charset) {
        Charset effectiveCharset = charset != null ? charset : StandardCharsets.UTF_8;
        byte[] bytes = downloadBytes(path);
        return new String(bytes, effectiveCharset);
    }

    @Override
    public StorageObject uploadBytes(String path, byte[] bytes, String contentType) {
        if (bytes == null) {
            throw new StorageException(StorageResultCode.UPLOAD_FAILED, "上传字节数组不能为空");
        }
        return upload(path, new ByteArrayInputStream(bytes), contentType, bytes.length);
    }

    @Override
    public byte[] downloadBytes(String path) {
        StorageDriver driver = getDriver();
        String driverTag = StorageSecurityUtil.resolveDriverMetricTag(driver);
        try (InputStream in = download(path)) {
            if (in == null) {
                throw new StorageException(StorageResultCode.DOWNLOAD_FAILED, "读取存储对象输入流为空: " + path);
            }
            byte[] bytes = in.readAllBytes();
            if (bytes.length > 0) {
                this.metricsRecorder.recordBytes("download", driverTag, bytes.length);
            }
            return bytes;
        } catch (IOException e) {
            throw new StorageException(StorageResultCode.DOWNLOAD_FAILED, "读取对象字节流失败: " + path, e);
        }
    }

    @Override
    public StorageObject uploadJson(String path, Object pojo) {
        if (pojo == null) {
            throw new StorageException(StorageResultCode.UPLOAD_FAILED, "上传 JSON 对象不能为空");
        }
        byte[] bytes = JsonUtil.toJsonBytes(pojo);
        return upload(path, new ByteArrayInputStream(bytes), "application/json;charset=UTF-8", bytes.length);
    }

    @Override
    public <T> T downloadJson(String path, Class<T> clazz) {
        if (clazz == null) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "反序列化目标 Class 不能为空");
        }
        byte[] bytes = downloadBytes(path);
        return JsonUtil.parseObject(bytes, clazz);
    }

    // ==========================================
    // 列举、游标真分页与流式遍历
    // ==========================================

    @Override
    public List<StorageObject> list(String prefix, boolean recursive) {
        StorageDriver driver = getDriver();
        String driverTag = StorageSecurityUtil.resolveDriverMetricTag(driver);
        long startNanos = System.nanoTime();
        try {
            List<StorageObject> result = driver.list(prefix, recursive);
            if (this.maxListKeys > 0 && result != null && result.size() > this.maxListKeys) {
                throw new StorageException(StorageResultCode.OPERATION_FAILED,
                        "全量列举对象数量超出安全上限 (" + this.maxListKeys
                                + ")，请改用游标真分页 listCursor() 或流式遍历 forEachObject() 以防 OOM: prefix=" + prefix);
            }
            this.metricsRecorder.recordOperation("list", driverTag, "success", Duration.ofNanos(System.nanoTime() - startNanos));
            return result != null ? result : Collections.emptyList();
        } catch (Throwable ex) {
            this.metricsRecorder.recordOperation("list", driverTag, "error", Duration.ofNanos(System.nanoTime() - startNanos));
            throw ex;
        }
    }

    @Override
    public PageResult<StorageObject> listPage(String prefix, PageQuery pageQuery, boolean recursive) {
        long current = (pageQuery != null && pageQuery.getCurrent() >= 1) ? pageQuery.getCurrent() : 1L;
        long size = (pageQuery != null && pageQuery.getSize() >= 1) ? pageQuery.getSize() : 10L;

        List<StorageObject> all = list(prefix, recursive);
        long total = all.size();
        if (total == 0) {
            return PageResult.of(Collections.emptyList(), 0, current, size);
        }

        long skip = (current - 1) * size;
        List<StorageObject> pageRecords = all.stream()
                .skip(skip)
                .limit(size)
                .toList();

        return PageResult.of(pageRecords, total, current, size);
    }

    @Override
    public StorageCursorPage listCursor(String prefix, String continuationToken, int maxKeys, boolean recursive) {
        if (maxKeys <= 0) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "游标分页 maxKeys 必须大于 0: " + maxKeys);
        }
        StorageDriver driver = getDriver();
        String driverTag = StorageSecurityUtil.resolveDriverMetricTag(driver);
        long startNanos = System.nanoTime();
        try {
            StorageCursorPage page = driver.listCursor(prefix, continuationToken, maxKeys, recursive);
            this.metricsRecorder.recordOperation("list", driverTag, "success", Duration.ofNanos(System.nanoTime() - startNanos));
            return page;
        } catch (Throwable ex) {
            this.metricsRecorder.recordOperation("list", driverTag, "error", Duration.ofNanos(System.nanoTime() - startNanos));
            throw ex;
        }
    }

    @Override
    public void forEachObject(String prefix, boolean recursive, Consumer<StorageObject> consumer) {
        Objects.requireNonNull(consumer, "consumer 不能为空");
        StorageDriver driver = getDriver();
        String driverTag = StorageSecurityUtil.resolveDriverMetricTag(driver);
        long startNanos = System.nanoTime();
        try {
            driver.forEachObject(prefix, recursive, consumer);
            this.metricsRecorder.recordOperation("list", driverTag, "success", Duration.ofNanos(System.nanoTime() - startNanos));
        } catch (Throwable ex) {
            this.metricsRecorder.recordOperation("list", driverTag, "error", Duration.ofNanos(System.nanoTime() - startNanos));
            throw ex;
        }
    }

    // ==========================================
    // 外链与预签名签发（含跨源路由与有效期护栏）
    // ==========================================

    @Override
    public String getUrl(String path) {
        return getDriver().getUrl(path);
    }

    @Override
    public PresignedUrl getPresignedUrl(String path, Duration duration) {
        StorageSecurityUtil.validatePresignDuration(duration, this.maxPresignDuration);
        StorageDriver driver = getDriver();
        return recordPresign(driver, () -> driver.getPresignedUrl(path, duration));
    }

    @Override
    public PresignedUrl getPresignedUrl(String path, Duration duration, String downloadFilename) {
        StorageSecurityUtil.validatePresignDuration(duration, this.maxPresignDuration);
        StorageDriver driver = getDriver();
        return recordPresign(driver, () -> driver.getPresignedUrl(path, duration, downloadFilename));
    }

    @Override
    public PresignedUrl getPresignedUrl(PresignedDownloadRequest request) {
        if (request == null) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "预签名下载请求不能为空");
        }
        Duration effectiveDuration = request.getDuration() != null ? request.getDuration() : Duration.ofMinutes(15);
        StorageSecurityUtil.validatePresignDuration(effectiveDuration, this.maxPresignDuration);
        StorageDriver targetDriver = resolvePresignDriver(request.getSource());
        return recordPresign(targetDriver, () -> targetDriver.getPresignedUrl(request));
    }

    @Override
    public PresignedUrl getPresignedUploadUrl(String path, Duration duration) {
        StorageSecurityUtil.validatePresignDuration(duration, this.maxPresignDuration);
        StorageDriver driver = getDriver();
        return recordPresign(driver, () -> driver.getPresignedUploadUrl(path, duration));
    }

    @Override
    public PresignedUrl getPresignedUploadUrl(PresignedUploadRequest request) {
        if (request == null) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "预签名直传请求不能为空");
        }
        Duration effectiveDuration = request.getDuration() != null ? request.getDuration() : Duration.ofMinutes(15);
        StorageSecurityUtil.validatePresignDuration(effectiveDuration, this.maxPresignDuration);
        StorageDriver targetDriver = resolvePresignDriver(request.getSource());
        return recordPresign(targetDriver, () -> targetDriver.getPresignedUploadUrl(request));
    }

    @Override
    public PresignedUrl getPresignedUploadPartUrl(String path, String uploadId, int chunkIndex, Duration duration) {
        StorageSecurityUtil.validatePresignDuration(duration, this.maxPresignDuration);
        StorageDriver driver = getDriver();
        return recordPresign(driver, () -> driver.getPresignedUploadPartUrl(path, uploadId, chunkIndex, duration));
    }

    /**
     * 解析预签名目标驱动：当 request.source 非空时自动路由至对应源；
     * 若当前句柄已通过 {@link #use(String)} 显式绑定且与 request.source 冲突，则 Fail-Fast 阻断防止静默错签
     */
    private StorageDriver resolvePresignDriver(String requestSource) {
        if (requestSource == null || requestSource.isBlank()) {
            return getDriver();
        }
        String trimmed = requestSource.trim();
        if (this.bound && this.boundSourceKey != null && !this.boundSourceKey.isBlank()
                && !this.boundSourceKey.equalsIgnoreCase(trimmed)) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED,
                    "显式绑定的存储源 [" + this.boundSourceKey + "] 与预签名请求指定的 source [" + trimmed + "] 冲突");
        }
        return resolveNamedDriver(trimmed);
    }

    private PresignedUrl recordPresign(StorageDriver driver, java.util.function.Supplier<PresignedUrl> action) {
        String driverTag = StorageSecurityUtil.resolveDriverMetricTag(driver);
        long startNanos = System.nanoTime();
        try {
            PresignedUrl url = action.get();
            this.metricsRecorder.recordOperation("presign", driverTag, "success", Duration.ofNanos(System.nanoTime() - startNanos));
            return url;
        } catch (Throwable ex) {
            this.metricsRecorder.recordOperation("presign", driverTag, "error", Duration.ofNanos(System.nanoTime() - startNanos));
            throw ex;
        }
    }

    // ==========================================
    // 多文件流式 ZIP 打包（防 Zip Slip、CRLF 与错误响应污染）
    // ==========================================

    @Override
    public void downloadAsZip(List<String> paths, OutputStream out) {
        List<Map.Entry<String, String>> entries = buildZipEntriesFromList(paths);
        downloadAsZipInternal(entries, out);
    }

    @Override
    public void downloadAsZip(Map<String, String> pathMap, OutputStream out) {
        List<Map.Entry<String, String>> entries = buildZipEntriesFromMap(pathMap);
        downloadAsZipInternal(entries, out);
    }

    @Override
    public void downloadAsZip(List<String> paths, HttpServletResponse response, String zipFilename) {
        if (response == null) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "HttpServletResponse 不能为空");
        }
        List<Map.Entry<String, String>> entries = buildZipEntriesFromList(paths);
        // 前置校验所有源文件存在且条目名无 Zip Slip 风险，全部通过后才写入响应头防止污染错误响应
        List<Map.Entry<String, String>> validatedEntries = validateZipEntries(entries);
        prepareZipResponse(response, zipFilename);
        try {
            writeValidatedZipStream(validatedEntries, response.getOutputStream());
        } catch (IOException e) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "获取 HTTP 响应输出流失败: " + e.getMessage(), e);
        }
    }

    @Override
    public void downloadAsZip(Map<String, String> pathMap, HttpServletResponse response, String zipFilename) {
        if (response == null) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "HttpServletResponse 不能为空");
        }
        List<Map.Entry<String, String>> entries = buildZipEntriesFromMap(pathMap);
        List<Map.Entry<String, String>> validatedEntries = validateZipEntries(entries);
        prepareZipResponse(response, zipFilename);
        try {
            writeValidatedZipStream(validatedEntries, response.getOutputStream());
        } catch (IOException e) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "获取 HTTP 响应输出流失败: " + e.getMessage(), e);
        }
    }

    private List<Map.Entry<String, String>> buildZipEntriesFromList(List<String> paths) {
        if (paths == null || paths.isEmpty()) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "打包 ZIP 路径列表不能为空");
        }
        List<Map.Entry<String, String>> entries = new ArrayList<>();
        for (String path : paths) {
            if (path != null && !path.isBlank()) {
                entries.add(new AbstractMap.SimpleImmutableEntry<>(path, path));
            }
        }
        if (entries.isEmpty()) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "打包 ZIP 条目列表不能为空");
        }
        return entries;
    }

    private List<Map.Entry<String, String>> buildZipEntriesFromMap(Map<String, String> pathMap) {
        if (pathMap == null || pathMap.isEmpty()) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "打包 ZIP 路径映射表不能为空");
        }
        return new ArrayList<>(pathMap.entrySet());
    }

    private void downloadAsZipInternal(List<Map.Entry<String, String>> entries, OutputStream out) {
        if (out == null) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "打包 ZIP 输出流不能为空");
        }
        List<Map.Entry<String, String>> validatedEntries = validateZipEntries(entries);
        writeValidatedZipStream(validatedEntries, out);
    }

    /**
     * 前置校验所有待打包条目：路径归一化防穿越、ZIP 内部条目名防 Zip Slip、以及源文件存在性全量核验
     */
    private List<Map.Entry<String, String>> validateZipEntries(List<Map.Entry<String, String>> entries) {
        if (entries == null || entries.isEmpty()) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "打包 ZIP 条目列表不能为空");
        }
        List<Map.Entry<String, String>> validated = new ArrayList<>(entries.size());
        Set<String> usedEntryNames = new HashSet<>();
        for (Map.Entry<String, String> entry : entries) {
            String rawSourcePath = entry.getKey();
            String cleanSourcePath = StorageSecurityUtil.normalizePath(rawSourcePath);
            if (!exists(cleanSourcePath)) {
                throw new StorageException(StorageResultCode.OBJECT_NOT_FOUND, "打包 ZIP 失败，指定文件不存在: " + rawSourcePath);
            }
            String rawEntryName = (entry.getValue() != null && !entry.getValue().isBlank())
                    ? entry.getValue()
                    : cleanSourcePath;
            String safeEntryName = resolveUniqueZipEntryName(rawEntryName, usedEntryNames);
            validated.add(new AbstractMap.SimpleImmutableEntry<>(cleanSourcePath, safeEntryName));
        }
        return validated;
    }

    private void writeValidatedZipStream(List<Map.Entry<String, String>> validatedEntries, OutputStream out) {
        StorageDriver driver = getDriver();
        String driverTag = StorageSecurityUtil.resolveDriverMetricTag(driver);
        long totalBytes = 0L;
        try (ZipOutputStream zos = new ZipOutputStream(out, StandardCharsets.UTF_8)) {
            for (Map.Entry<String, String> entry : validatedEntries) {
                String cleanSourcePath = entry.getKey();
                String entryName = entry.getValue();
                ZipEntry zipEntry = new ZipEntry(entryName);
                zos.putNextEntry(zipEntry);
                try (InputStream in = download(cleanSourcePath)) {
                    if (in == null) {
                        throw new StorageException(StorageResultCode.DOWNLOAD_FAILED, "读取存储对象输入流为空: " + cleanSourcePath);
                    }
                    totalBytes += in.transferTo(zos);
                }
                zos.closeEntry();
            }
            zos.finish();
            if (totalBytes > 0) {
                this.metricsRecorder.recordBytes("download", driverTag, totalBytes);
            }
        } catch (IOException e) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "流式生成 ZIP 压缩包失败: " + e.getMessage(), e);
        }
    }

    private void prepareZipResponse(HttpServletResponse response, String zipFilename) {
        String cleanRaw = (zipFilename != null)
                ? zipFilename.replace("\r", "").replace("\n", "").replace("\0", "").trim()
                : "";
        String finalFilename = cleanRaw.isEmpty() ? "archive.zip" : cleanRaw;
        if (!finalFilename.toLowerCase(Locale.ROOT).endsWith(".zip")) {
            finalFilename = finalFilename + ".zip";
        }
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setContentType("application/zip");
        response.setHeader("Content-Disposition", StorageSecurityUtil.formatContentDisposition(finalFilename));
    }

    private String resolveUniqueZipEntryName(String rawEntryName, Set<String> usedEntryNames) {
        // 复用严格路径归一化拦截 ..、控制字符与盘符，彻底杜绝 Zip Slip 漏洞
        String sanitized = StorageSecurityUtil.normalizePath(rawEntryName);
        if (usedEntryNames.add(sanitized)) {
            return sanitized;
        }
        int dotIndex = sanitized.lastIndexOf('.');
        int slashIndex = sanitized.lastIndexOf('/');
        boolean hasExt = dotIndex > slashIndex + 1;
        String baseName = hasExt ? sanitized.substring(0, dotIndex) : sanitized;
        String ext = hasExt ? sanitized.substring(dotIndex) : "";
        int counter = 1;
        String candidate;
        do {
            candidate = baseName + " (" + counter + ")" + ext;
            counter++;
        } while (!usedEntryNames.add(candidate));
        return candidate;
    }

    // ==========================================
    // 大文件分片上传、断点查片与合并安全复核
    // ==========================================

    @Override
    public String initiateChunkedUpload(String path) {
        if (this.storageGuard != null && this.storageGuard.isEnabled()) {
            this.storageGuard.validatePathAndExtension(path);
        }
        return getDriver().initiateChunkedUpload(path);
    }

    @Override
    public String initiateChunkedUpload(String path, String contentType, Map<String, String> userMetadata, boolean publicRead) {
        if (this.storageGuard != null && this.storageGuard.isEnabled()) {
            this.storageGuard.validatePathAndExtension(path);
        }
        return getDriver().initiateChunkedUpload(path, contentType, userMetadata, publicRead);
    }

    @Override
    public void uploadChunk(String uploadId, int chunkIndex, InputStream in, long size) {
        getDriver().uploadChunk(uploadId, chunkIndex, in, size);
    }

    @Override
    public List<StorageChunkPart> listUploadedChunks(String uploadId) {
        return getDriver().listUploadedChunks(uploadId);
    }

    @Override
    public StorageObject completeChunkedUpload(String uploadId, String targetPath, int totalChunks) {
        String cleanTargetPath = StorageSecurityUtil.normalizePath(targetPath);
        if (this.storageGuard != null && this.storageGuard.isEnabled()) {
            this.storageGuard.validatePathAndExtension(cleanTargetPath);
        }

        StorageDriver driver = getDriver();
        String sourceKey = getCurrentSourceKey();
        String driverTag = StorageSecurityUtil.resolveDriverMetricTag(driver);
        long startNanos = System.nanoTime();
        StorageOperationContext ctx = StorageOperationContext.builder()
                .sourceKey(sourceKey)
                .operation(StorageOperationContext.OP_UPLOAD)
                .channel(StorageOperationContext.CHANNEL_TEMPLATE)
                .path(cleanTargetPath)
                .build();

        StorageObject obj = null;
        Throwable failure = null;
        try {
            invokeBeforeUpload(ctx);
            if (driver instanceof LocalDriver localDriver && this.storageGuard != null && this.storageGuard.isEnabled()) {
                // Local 驱动在原子替换目标文件前就地校验 .tmp 合并文件，失败零破坏已有旧文件
                obj = localDriver.completeChunkedUpload(uploadId, cleanTargetPath, totalChunks, this.storageGuard);
            } else {
                obj = driver.completeChunkedUpload(uploadId, cleanTargetPath, totalChunks);
                // S3 或其他驱动合并后拉取头部（SVG 拉取至多 maxSvgInspectSize）复核，不通过立即删档
                inspectCompletedChunkedObjectIfNeeded(driver, obj, cleanTargetPath);
            }

            Duration elapsed = Duration.ofNanos(System.nanoTime() - startNanos);
            this.metricsRecorder.recordOperation("chunk_complete", driverTag, "success", elapsed);
            if (obj != null && obj.getSize() != null && obj.getSize() > 0) {
                this.metricsRecorder.recordBytes("upload", driverTag, obj.getSize());
            }
            if (obj != null) {
                publishEventSafely(new StorageUploadedEvent(this, sourceKey, obj.getPath(), obj.getSize(), obj.getContentType()));
            }
            return obj;
        } catch (Throwable ex) {
            failure = ex;
            this.metricsRecorder.recordOperation("chunk_complete", driverTag, "error", Duration.ofNanos(System.nanoTime() - startNanos));
            throw ex;
        } finally {
            ctx.setResult(obj);
            ctx.setError(failure);
            ctx.setDuration(Duration.ofNanos(System.nanoTime() - startNanos));
            invokeAfterUpload(ctx);
        }
    }

    private void inspectCompletedChunkedObjectIfNeeded(StorageDriver driver, StorageObject obj, String cleanTargetPath) {
        if (obj == null || this.storageGuard == null || !this.storageGuard.isEnabled()
                || !this.storageGuard.getProperties().isInspectChunkedComplete()) {
            return;
        }
        String objPath = (obj.getPath() != null && !obj.getPath().isBlank()) ? obj.getPath() : cleanTargetPath;
        long actualSize = obj.getSize() != null ? obj.getSize() : 0L;
        String ext = FileUtil.getExtName(objPath).toLowerCase(Locale.ROOT);
        boolean mayNeedFullSvg = this.storageGuard.getProperties().isBlockActiveSvg() && "svg".equals(ext);
        long maxSvgBytes = this.storageGuard.resolveMaxSvgInspectBytes();

        try {
            // 先校大小，超限直接清理免拉流
            this.storageGuard.validateFileSize(actualSize);
            if (mayNeedFullSvg && actualSize > maxSvgBytes) {
                this.storageGuard.inspectCompletedContent(objPath, actualSize, new byte[0], true);
                return;
            }
            int sampleLimit = mayNeedFullSvg
                    ? (int) Math.min(actualSize > 0 ? actualSize : maxSvgBytes, maxSvgBytes)
                    : StorageGuard.MAX_MAGIC_BUFFER_SIZE;
            byte[] sampleBytes = new byte[0];
            boolean truncated = false;
            if (actualSize > 0 && sampleLimit > 0) {
                sampleBytes = readObjectPrefixSafely(driver, objPath, sampleLimit);
                truncated = actualSize > sampleBytes.length;
                // 若非 .svg 后缀但头部嗅探为 SVG，且开启主动 SVG 扫描，拉取完整内容复核
                if (!mayNeedFullSvg && this.storageGuard.getProperties().isBlockActiveSvg()
                        && StorageGuard.sniff(sampleBytes) == io.github.atengk.boot.storage.guard.StorageFileType.SVG) {
                    if (actualSize > maxSvgBytes) {
                        this.storageGuard.inspectCompletedContent(objPath, actualSize, sampleBytes, true);
                        return;
                    }
                    sampleBytes = readObjectPrefixSafely(driver, objPath, (int) actualSize);
                    truncated = actualSize > sampleBytes.length;
                }
            }
            this.storageGuard.inspectCompletedContent(objPath, actualSize, sampleBytes, truncated);
        } catch (StorageException guardEx) {
            try {
                driver.delete(objPath);
            } catch (Throwable cleanupEx) {
                if (cleanupEx instanceof VirtualMachineError err) {
                    throw err;
                }
                log.warn("分片合并安全复核拦截后删除脏对象失败: path={}, error={}", objPath, cleanupEx.getMessage());
            }
            throw guardEx;
        }
    }

    private byte[] readObjectPrefixSafely(StorageDriver driver, String objPath, int limit) {
        if (limit <= 0) {
            return new byte[0];
        }
        try (InputStream in = openPrefixStream(driver, objPath, limit)) {
            return in != null ? in.readNBytes(limit) : new byte[0];
        } catch (IOException e) {
            throw new StorageException(StorageResultCode.UPLOAD_FAILED, "分片合并后读取对象头部执行安全复核失败: " + objPath, e);
        }
    }

    private InputStream openPrefixStream(StorageDriver driver, String objPath, int limit) {
        try {
            return driver.download(objPath, 0L, limit);
        } catch (UnsupportedOperationException ex) {
            return driver.download(objPath);
        }
    }

    @Override
    public void abortChunkedUpload(String uploadId) {
        getDriver().abortChunkedUpload(uploadId);
    }

    @Override
    public int cleanExpiredChunkSessions(Duration maxAge) {
        return getDriver().cleanExpiredChunkSessions(maxAge);
    }

    @Override
    public PrefixCleanupResult cleanExpiredObjects(
            String prefix,
            Duration maxAge,
            int batchSize,
            int maxDeletePerRun,
            boolean pruneEmptyDirectories) {
        PrefixCleanupResult result = getDriver().cleanExpiredObjects(
                prefix, maxAge, batchSize, maxDeletePerRun, pruneEmptyDirectories);
        return result != null ? result.toBuilder().source(getCurrentSourceKey()).build() : null;
    }

    @Override
    public boolean ping() {
        try {
            getDriver().ping();
            return true;
        } catch (Exception e) {
            log.warn("存储驱动连通性探测失败: {}", e.getMessage());
            return false;
        }
    }

    @Override
    public Map<String, Object> getDiagnostics() {
        return getDriver().getDiagnostics();
    }

    // ==========================================
    // 路由解析、拦截器链与事件广播辅助方法
    // ==========================================

    public String getCurrentSourceKey() {
        if (this.bound && this.boundSourceKey != null && !this.boundSourceKey.isBlank()) {
            return this.boundSourceKey;
        }
        String contextSource = StorageContextHolder.get();
        if (contextSource != null && !contextSource.isBlank()) {
            return contextSource;
        }
        if (this.factory != null && this.factory.getPrimary() != null) {
            return this.factory.getPrimary();
        }
        return "primary";
    }

    protected void publishEventSafely(ApplicationEvent event) {
        if (this.eventPublisher == null || event == null) {
            return;
        }
        try {
            this.eventPublisher.publishEvent(event);
        } catch (Throwable ex) {
            if (ex instanceof VirtualMachineError err) {
                throw err;
            }
            log.warn("发布存储生命周期事件失败或外部监听器执行异常 (Fail-Safe 隔离): event={}, error={}", event, ex.getMessage(), ex);
        }
    }

    protected StorageDriver getDriver() {
        if (this.bound) {
            return this.defaultDriver;
        }
        String contextSource = StorageContextHolder.get();
        if (contextSource != null && !contextSource.isBlank()) {
            String trimmed = contextSource.trim();
            if ("primary".equalsIgnoreCase(trimmed) || "default".equalsIgnoreCase(trimmed)) {
                return this.factory != null ? this.factory.getPrimaryDriver() : this.rootPrimaryDriver;
            }
            if (this.factory != null) {
                return this.factory.getDriver(trimmed);
            }
            StorageDriver driver = this.driverMap.get(trimmed);
            if (driver != null) {
                return driver;
            }
            throw new StorageException(StorageResultCode.STORAGE_SOURCE_NOT_FOUND, "未找到上下文指定的存储源: " + contextSource);
        }
        return this.defaultDriver;
    }

    private void invokeBeforeUpload(StorageOperationContext ctx) {
        for (StorageInterceptor interceptor : this.interceptors) {
            interceptor.beforeUpload(ctx);
        }
    }

    private void invokeAfterUpload(StorageOperationContext ctx) {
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

    private void invokeBeforeDownload(StorageOperationContext ctx) {
        for (StorageInterceptor interceptor : this.interceptors) {
            interceptor.beforeDownload(ctx);
        }
    }

    private void invokeAfterDownload(StorageOperationContext ctx) {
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

    private void invokeBeforeDelete(StorageOperationContext ctx) {
        for (StorageInterceptor interceptor : this.interceptors) {
            interceptor.beforeDelete(ctx);
        }
    }

    private void invokeAfterDelete(StorageOperationContext ctx) {
        for (StorageInterceptor interceptor : this.interceptors) {
            try {
                interceptor.afterDelete(ctx);
            } catch (Throwable ex) {
                if (ex instanceof VirtualMachineError err) {
                    throw err;
                }
                log.warn("StorageInterceptor.afterDelete 执行异常 (Fail-Safe 隔离): interceptor={}, path={}, error={}",
                        interceptor.getClass().getName(), ctx.getPath(), ex.getMessage());
            }
        }
    }
}
