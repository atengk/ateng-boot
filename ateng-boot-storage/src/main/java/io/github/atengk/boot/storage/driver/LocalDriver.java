package io.github.atengk.boot.storage.driver;

import io.github.atengk.boot.core.concurrent.ConcurrentLruCache;
import io.github.atengk.boot.core.util.FileUtil;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.storage.exception.StorageException;
import io.github.atengk.boot.storage.exception.StorageResultCode;
import io.github.atengk.boot.storage.guard.StorageGuard;
import io.github.atengk.boot.storage.model.HashAlgorithm;
import io.github.atengk.boot.storage.model.PrefixCleanupResult;
import io.github.atengk.boot.storage.model.PresignedDownloadRequest;
import io.github.atengk.boot.storage.model.PresignedUploadRequest;
import io.github.atengk.boot.storage.model.PresignedUrl;
import io.github.atengk.boot.storage.model.StorageChunkPart;
import io.github.atengk.boot.storage.model.StorageCursorPage;
import io.github.atengk.boot.storage.model.StorageObject;
import io.github.atengk.boot.storage.model.StorageUploadRequest;
import io.github.atengk.boot.storage.util.StorageHashUtil;
import io.github.atengk.boot.storage.util.StorageSecurityUtil;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.util.unit.DataSize;

import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLEncoder;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 本地磁盘文件存储驱动实现
 * <p>
 * 基于 Java NIO，全面提供以下工业级能力：
 * </p>
 * <ul>
 *     <li><b>符号链接逃逸防卫</b>：复用 Core {@link FileUtil#resolveSafePath} 执行 {@code toRealPath()} 与悬空符号链接 Fail-Closed 校验；</li>
 *     <li><b>原子写入与失败零破坏</b>：全路径（单文件上传、预签名直传暂存、分片落盘与分片合并）均走同目录临时文件 + {@code ATOMIC_MOVE}，异常零损既有旧文件；</li>
 *     <li><b>有界内存 + Sidecar 元数据持久化</b>：扩展元数据（{@code contentType} / {@code userMetadata} / {@code tags} / ETag 缓存）采用 Core {@link ConcurrentLruCache} + {@code .meta/<sha256>.json} 持久化与分段 {@link ReentrantLock} 并发治理，重启不丢且免疫堆内存泄漏；</li>
 *     <li><b>海量目录防 OOM 与防 IO 风暴</b>：原生游标分页 {@link #listCursor}、全量上限护栏与列表期大文件 ETag 阈值跳过；</li>
 *     <li><b>大文件分片断点续传与安全复核</b>：路径会话绑定、按 {@code uploadId} 分段合并锁、{@link #listUploadedChunks} 与合并替换前就地安全复核。</li>
 * </ul>
 *
 * @author Ateng
 * @since 2026-10-17
 */
@Slf4j
@Getter
public class LocalDriver implements StorageDriver {

    /**
     * 默认预签名下载端点路径
     */
    public static final String DEFAULT_DOWNLOAD_ENDPOINT = "/storage/local/download";

    /**
     * 默认预签名写入直传端点路径
     */
    public static final String DEFAULT_UPLOAD_ENDPOINT = "/storage/local/upload";

    /**
     * 默认本地扩展元数据有界 LRU 缓存容量
     */
    public static final int DEFAULT_METADATA_CACHE_MAX_SIZE = 10_000;

    /**
     * 默认列表期计算 MD5 ETag 的单文件体积阈值 (4MB)
     */
    public static final long DEFAULT_LIST_ETAG_MAX_FILE_SIZE_BYTES = DataSize.ofMegabytes(4).toBytes();

    /**
     * 默认全量列举上限 (10000)
     */
    public static final int DEFAULT_MAX_LIST_KEYS = 10_000;

    private static final String CHUNKS_DIR_NAME = ".chunks";
    private static final String META_DIR_NAME = ".meta";
    private static final String CHUNK_SESSION_META_FILE = ".session.json";
    private static final Pattern UPLOAD_ID_PATTERN = Pattern.compile("^[a-zA-Z0-9_-]+$");
    private static final Pattern CHUNK_FILE_PATTERN = Pattern.compile("^chunk_(\\d+)$");
    private static final int LOCK_STRIPES = 64;

    /**
     * 本地存储物理基准根目录
     */
    private final Path basePath;

    /**
     * 访问域名或基础 URL（用于构建外链）
     */
    private final String domain;

    /**
     * 预签名 HMAC 密钥（用于防盗链与时效控制）
     */
    private final String secretKey;

    /**
     * 预签名只读安全下载端点路径
     */
    private final String downloadEndpoint;

    /**
     * 预签名写入安全直传端点路径
     */
    private final String uploadEndpoint;

    /**
     * 绑定的命名存储源标识（多源模式下用于生成带 source 参数的外链）
     */
    private final String sourceName;

    /**
     * 单分片上传允许的最大字节上限
     */
    private final long maxChunkSizeBytes;

    /**
     * 是否开启 .meta/ sidecar 持久化
     */
    private final boolean metadataPersistenceEnabled;

    /**
     * 列表期计算 MD5 ETag 的单文件体积阈值（字节）
     */
    private final long listEtagMaxFileSizeBytes;

    /**
     * 全量 list() 保护上限（<= 0 表示不限制）
     */
    private final int maxListKeys;

    /**
     * 本地扩展元数据有界并发 LRU 缓存（杜绝无界 Map 引发堆内存泄漏）
     */
    private final ConcurrentLruCache<String, LocalObjectMeta> metaCache;

    /**
     * 按路径哈希分段的 ReentrantLock 池（保护 .meta/ 读改写并发一致性，免疫虚拟线程 Pinning）
     */
    private final ReentrantLock[] metaLocks;

    /**
     * 按 uploadId 哈希分段的 ReentrantLock 池（防止同一会话并发重复合并竞态）
     */
    private final ReentrantLock[] chunkMergeLocks;

    // ==========================================
    // 构造函数（全量保持向后兼容）
    // ==========================================

    public LocalDriver(String basePath) {
        this(basePath, null, null, DEFAULT_DOWNLOAD_ENDPOINT, DEFAULT_UPLOAD_ENDPOINT, null);
    }

    public LocalDriver(String basePath, String domain) {
        this(basePath, domain, null, DEFAULT_DOWNLOAD_ENDPOINT, DEFAULT_UPLOAD_ENDPOINT, null);
    }

    public LocalDriver(String basePath, String domain, String secretKey) {
        this(basePath, domain, secretKey, DEFAULT_DOWNLOAD_ENDPOINT, DEFAULT_UPLOAD_ENDPOINT, null);
    }

    public LocalDriver(String basePath, String domain, String secretKey, String downloadEndpoint) {
        this(basePath, domain, secretKey, downloadEndpoint, DEFAULT_UPLOAD_ENDPOINT, null);
    }

    public LocalDriver(String basePath, String domain, String secretKey, String downloadEndpoint, String uploadEndpoint) {
        this(basePath, domain, secretKey, downloadEndpoint, uploadEndpoint, null);
    }

    public LocalDriver(String basePath, String domain, String secretKey, String downloadEndpoint, String uploadEndpoint, String sourceName) {
        this(basePath, domain, secretKey, downloadEndpoint, uploadEndpoint, sourceName, null);
    }

    public LocalDriver(String basePath, String domain, String secretKey, String downloadEndpoint, String uploadEndpoint, String sourceName, DataSize maxChunkSize) {
        this(basePath, domain, secretKey, downloadEndpoint, uploadEndpoint, sourceName, maxChunkSize,
                true, DEFAULT_METADATA_CACHE_MAX_SIZE, DataSize.ofBytes(DEFAULT_LIST_ETAG_MAX_FILE_SIZE_BYTES), DEFAULT_MAX_LIST_KEYS);
    }

    /**
     * 完整生产参数构造本地磁盘驱动
     *
     * @param basePath                   本地存储物理基准路径
     * @param domain                     访问域名或基础 URL
     * @param secretKey                  签名密钥（留空时自动生成安全随机密钥）
     * @param downloadEndpoint           预签名安全下载端点
     * @param uploadEndpoint             预签名安全直传端点
     * @param sourceName                 绑定的命名存储源名称（多源模式下使用）
     * @param maxChunkSize               单个分片允许的最大容量上限（为空时回退 100MB）
     * @param metadataPersistenceEnabled 是否开启 .meta/ sidecar 持久化
     * @param metadataCacheMaxSize       元数据内存 LRU 缓存容量上限
     * @param listEtagMaxFileSize        列表期计算 MD5 ETag 的文件大小阈值
     * @param maxListKeys                全量 list() 保护上限（<= 0 表示不限制）
     */
    public LocalDriver(String basePath,
                       String domain,
                       String secretKey,
                       String downloadEndpoint,
                       String uploadEndpoint,
                       String sourceName,
                       DataSize maxChunkSize,
                       boolean metadataPersistenceEnabled,
                       int metadataCacheMaxSize,
                       DataSize listEtagMaxFileSize,
                       int maxListKeys) {
        if (basePath == null || basePath.isBlank()) {
            throw new StorageException(StorageResultCode.INVALID_PATH, "本地存储基础路径 basePath 不能为空");
        }
        try {
            this.basePath = Paths.get(basePath).toAbsolutePath().normalize();
            if (!Files.exists(this.basePath)) {
                Files.createDirectories(this.basePath);
            }
        } catch (IOException e) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "初始化本地存储目录失败: " + basePath, e);
        }
        this.domain = domain;
        this.secretKey = (secretKey != null && !secretKey.isBlank())
                ? secretKey
                : StorageSecurityUtil.generateRandomSecretKey();
        this.downloadEndpoint = (downloadEndpoint != null && !downloadEndpoint.isBlank())
                ? downloadEndpoint
                : DEFAULT_DOWNLOAD_ENDPOINT;
        this.uploadEndpoint = (uploadEndpoint != null && !uploadEndpoint.isBlank())
                ? uploadEndpoint
                : DEFAULT_UPLOAD_ENDPOINT;
        this.sourceName = (sourceName != null && !sourceName.isBlank())
                ? sourceName.trim()
                : null;
        this.maxChunkSizeBytes = StorageSecurityUtil.resolveMaxChunkSizeBytes(maxChunkSize);
        this.metadataPersistenceEnabled = metadataPersistenceEnabled;
        int effectiveCacheSize = metadataCacheMaxSize > 0 ? metadataCacheMaxSize : DEFAULT_METADATA_CACHE_MAX_SIZE;
        this.metaCache = new ConcurrentLruCache<>(effectiveCacheSize);
        this.listEtagMaxFileSizeBytes = (listEtagMaxFileSize != null && listEtagMaxFileSize.toBytes() >= 0)
                ? listEtagMaxFileSize.toBytes()
                : DEFAULT_LIST_ETAG_MAX_FILE_SIZE_BYTES;
        this.maxListKeys = maxListKeys;
        this.metaLocks = initLockStripes();
        this.chunkMergeLocks = initLockStripes();
    }

    private static ReentrantLock[] initLockStripes() {
        ReentrantLock[] locks = new ReentrantLock[LOCK_STRIPES];
        for (int i = 0; i < LOCK_STRIPES; i++) {
            locks[i] = new ReentrantLock();
        }
        return locks;
    }

    private ReentrantLock stripeLock(ReentrantLock[] pool, String key) {
        int idx = (key != null ? key.hashCode() : 0) & (LOCK_STRIPES - 1);
        return pool[idx];
    }

    // ==========================================
    // 原子上传与预签名暂存提交
    // ==========================================

    @Override
    public StorageObject upload(String path, InputStream in, String contentType, long size) {
        return writeObject(path, in, contentType, null, null, null, null, null, null, true);
    }

    @Override
    public StorageObject upload(String path, InputStream in, String contentType, long size, Map<String, String> userMetadata) {
        return writeObject(path, in, contentType, userMetadata, null, null, null, null, null, true);
    }

    @Override
    public StorageObject uploadIfAbsent(String path, InputStream in, String contentType, long size, Map<String, String> userMetadata, boolean publicRead) {
        return writeObject(path, in, contentType, userMetadata, null, null, null, null, null, false);
    }

    @Override
    public StorageObject upload(StorageUploadRequest request) {
        if (request == null) {
            throw new StorageException(StorageResultCode.UPLOAD_FAILED, "上传请求对象不能为空");
        }
        return writeObject(
                request.getPath(),
                request.getInputStream(),
                request.getContentType(),
                request.getUserMetadata(),
                request.getTags(),
                request.getCacheControl(),
                request.getContentDisposition(),
                request.getExpectedHash(),
                request.getHashAlgorithm(),
                request.isOverwrite()
        );
    }

    /**
     * 为本地预签名直传创建与目标文件位于同一文件系统的受管临时暂存文件
     * <p>
     * 供 {@link io.github.atengk.boot.storage.controller.LocalStorageUploadController} 执行非破坏写入：
     * 仅在长度、签名与安全防卫全部通过后再原子替换目标文件，杜绝失败时删毁既有合法文件。
     * </p>
     */
    public Path createStagingTempFile(String cleanPath) throws IOException {
        Path targetFile = resolveAndVerify(cleanPath);
        Path parent = targetFile.getParent();
        if (parent != null && !Files.exists(parent)) {
            Files.createDirectories(parent);
        }
        return Files.createTempFile(parent != null ? parent : this.basePath, ".ateng-upload-", ".tmp");
    }

    /**
     * 将已校验通过的暂存临时文件原子提交为正式目标对象并更新持久化元数据
     */
    public StorageObject commitStagingFile(Path tempFile,
                                           String cleanPath,
                                           String contentType,
                                           Map<String, String> userMetadata,
                                           Map<String, String> tags,
                                           boolean overwrite) {
        Path targetFile = resolveAndVerify(cleanPath);
        try {
            moveTempIntoTarget(tempFile, targetFile, cleanPath, overwrite);
            return finalizeMetadataAfterWrite(cleanPath, targetFile, contentType, userMetadata, tags, null, null);
        } catch (FileAlreadyExistsException e) {
            throw new StorageException(StorageResultCode.STORAGE_OBJECT_ALREADY_EXISTS, "目标存储对象已存在，禁止覆盖写入: " + cleanPath, e);
        } catch (IOException e) {
            throw new StorageException(StorageResultCode.UPLOAD_FAILED, "原子提交本地暂存文件失败: " + cleanPath, e);
        }
    }

    private StorageObject writeObject(String path,
                                      InputStream in,
                                      String contentType,
                                      Map<String, String> userMetadata,
                                      Map<String, String> tags,
                                      String cacheControl,
                                      String contentDisposition,
                                      String expectedHash,
                                      HashAlgorithm hashAlgorithm,
                                      boolean overwrite) {
        if (in == null) {
            throw new StorageException(StorageResultCode.UPLOAD_FAILED, "上传对象输入流不能为空");
        }
        String cleanPath = StorageSecurityUtil.normalizePath(path);
        Path targetFile = resolveAndVerify(cleanPath);
        if (!overwrite && Files.exists(targetFile)) {
            throw new StorageException(StorageResultCode.STORAGE_OBJECT_ALREADY_EXISTS, "目标存储对象已存在，禁止覆盖写入: " + cleanPath);
        }

        Path tempFile = null;
        try {
            Path parent = targetFile.getParent();
            if (parent != null && !Files.exists(parent)) {
                Files.createDirectories(parent);
            }
            tempFile = Files.createTempFile(parent != null ? parent : this.basePath, ".ateng-upload-", ".tmp");

            String cleanExpectedHash = (expectedHash != null && !expectedHash.isBlank()) ? expectedHash.trim() : null;
            HashAlgorithm effectiveHashAlgo = hashAlgorithm != null ? hashAlgorithm : HashAlgorithm.SHA256;
            StorageHashUtil.HashingInputStream hashingIn = cleanExpectedHash != null
                    ? StorageHashUtil.wrap(in, effectiveHashAlgo)
                    : null;
            InputStream effectiveIn = hashingIn != null ? hashingIn : in;

            try (OutputStream out = Files.newOutputStream(tempFile,
                    StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
                effectiveIn.transferTo(out);
            }

            // 在原子替换前完成端到端哈希校验：不匹配则仅删除 .tmp，既有旧文件毫发无损
            if (hashingIn != null) {
                String actualHash = hashingIn.getHashHex();
                if (!StorageHashUtil.verifyHash(actualHash, cleanExpectedHash)) {
                    throw new StorageException(StorageResultCode.STORAGE_HASH_MISMATCH,
                            "上传对象完整性散列校验失败（已拦截，未影响既有对象）: path=" + cleanPath
                                    + ", algorithm=" + effectiveHashAlgo
                                    + ", expected=" + cleanExpectedHash + ", actual=" + actualHash);
                }
            }

            moveTempIntoTarget(tempFile, targetFile, cleanPath, overwrite);
            tempFile = null;
            return finalizeMetadataAfterWrite(cleanPath, targetFile, contentType, userMetadata, tags, cacheControl, contentDisposition);
        } catch (StorageException e) {
            throw e;
        } catch (FileAlreadyExistsException e) {
            throw new StorageException(StorageResultCode.STORAGE_OBJECT_ALREADY_EXISTS, "目标存储对象已存在，禁止覆盖写入: " + cleanPath, e);
        } catch (IOException e) {
            throw new StorageException(StorageResultCode.UPLOAD_FAILED, "文件写入本地磁盘失败: " + cleanPath, e);
        } finally {
            deleteQuietly(tempFile);
        }
    }

    private void moveTempIntoTarget(Path tempFile, Path targetFile, String cleanPath, boolean overwrite) throws IOException {
        if (overwrite) {
            try {
                Files.move(tempFile, targetFile, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tempFile, targetFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } else {
            // 非覆盖模式优先采用内核级原子硬链（存在即抛 FileAlreadyExistsException 防 TOCTOU 竞态）并删除暂存文件；
            // 不支持硬链的文件系统回退 Files.move 非替换模式
            try {
                Files.createLink(targetFile, tempFile);
                deleteQuietly(tempFile);
            } catch (UnsupportedOperationException | SecurityException ex) {
                if (Files.exists(targetFile)) {
                    throw new FileAlreadyExistsException(cleanPath);
                }
                Files.move(tempFile, targetFile);
            }
        }
    }

    private StorageObject finalizeMetadataAfterWrite(String cleanPath,
                                                     Path targetFile,
                                                     String contentType,
                                                     Map<String, String> userMetadata,
                                                     Map<String, String> tags,
                                                     String cacheControl,
                                                     String contentDisposition) throws IOException {
        // 统一以物理落盘真实字节数为准，不盲信调用方声明 size
        long actualSize = Files.size(targetFile);
        String finalContentType = (contentType != null && !contentType.isBlank())
                ? contentType.trim()
                : StorageSecurityUtil.determineContentType(cleanPath);
        Instant lastModified = Files.getLastModifiedTime(targetFile).toInstant();
        String etag = calculateEtag(targetFile);
        Map<String, String> immutableMetadata = (userMetadata != null && !userMetadata.isEmpty())
                ? Map.copyOf(userMetadata)
                : Collections.emptyMap();
        Map<String, String> immutableTags = (tags != null && !tags.isEmpty())
                ? Map.copyOf(tags)
                : Collections.emptyMap();

        LocalObjectMeta meta = new LocalObjectMeta(
                cleanPath,
                finalContentType,
                immutableMetadata.isEmpty() ? null : new LinkedHashMap<>(immutableMetadata),
                immutableTags.isEmpty() ? null : new LinkedHashMap<>(immutableTags),
                etag,
                actualSize,
                lastModified.toEpochMilli(),
                cacheControl,
                contentDisposition
        );
        saveObjectMeta(cleanPath, meta);

        return StorageObject.builder()
                .path(cleanPath)
                .filename(FileUtil.cleanFilename(cleanPath))
                .size(actualSize)
                .contentType(finalContentType)
                .etag(etag)
                .userMetadata(immutableMetadata)
                .lastModified(lastModified)
                .build();
    }

    // ==========================================
    // 健康探测、诊断与下载
    // ==========================================

    @Override
    public void ping() throws Exception {
        if (!Files.exists(this.basePath)) {
            throw new StorageException(StorageResultCode.STORAGE_HEALTH_CHECK_FAILED, "本地存储基准目录不存在: " + this.basePath);
        }
        if (!Files.isDirectory(this.basePath)) {
            throw new StorageException(StorageResultCode.STORAGE_HEALTH_CHECK_FAILED, "本地存储基准路径不是目录: " + this.basePath);
        }
        if (!Files.isWritable(this.basePath)) {
            throw new StorageException(StorageResultCode.STORAGE_HEALTH_CHECK_FAILED, "本地存储基准目录无写入权限: " + this.basePath);
        }
    }

    @Override
    public Map<String, Object> getDiagnostics() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("type", "local");
        map.put("basePath", this.basePath.toString());
        map.put("metadataPersistenceEnabled", this.metadataPersistenceEnabled);
        return map;
    }

    public Path getBasePath() {
        return this.basePath;
    }

    @Override
    public InputStream download(String path) {
        String cleanPath = StorageSecurityUtil.normalizePath(path);
        Path targetFile = resolveAndVerify(cleanPath);
        if (!Files.exists(targetFile) || Files.isDirectory(targetFile)) {
            evictObjectMetaIfOrphan(cleanPath);
            throw new StorageException(StorageResultCode.OBJECT_NOT_FOUND, "存储对象不存在: " + cleanPath);
        }
        try {
            return Files.newInputStream(targetFile);
        } catch (IOException e) {
            throw new StorageException(StorageResultCode.DOWNLOAD_FAILED, "读取本地文件流失败: " + cleanPath, e);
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
        Path targetFile = resolveAndVerify(cleanPath);
        if (!Files.exists(targetFile) || Files.isDirectory(targetFile)) {
            evictObjectMetaIfOrphan(cleanPath);
            throw new StorageException(StorageResultCode.OBJECT_NOT_FOUND, "存储对象不存在: " + cleanPath);
        }
        try {
            long fileSize = Files.size(targetFile);
            if (startOffset >= fileSize) {
                throw new StorageException(StorageResultCode.OPERATION_FAILED,
                        "下载起始偏移量超出文件大小: offset=" + startOffset + ", fileSize=" + fileSize);
            }
            FileChannel channel = FileChannel.open(targetFile, StandardOpenOption.READ);
            try {
                channel.position(startOffset);
                InputStream rawStream = Channels.newInputStream(channel);
                return new BoundedInputStream(rawStream, length);
            } catch (Exception e) {
                try {
                    channel.close();
                } catch (IOException closeEx) {
                    log.warn("分段读取异常释放 FileChannel 失败: path={}", cleanPath, closeEx);
                }
                throw e;
            }
        } catch (IOException e) {
            throw new StorageException(StorageResultCode.DOWNLOAD_FAILED, "分段读取本地文件失败: " + cleanPath, e);
        }
    }

    @Override
    public StorageObject getMetadata(String path) {
        String cleanPath = StorageSecurityUtil.normalizePath(path);
        Path targetFile = resolveAndVerify(cleanPath);
        if (!Files.exists(targetFile) || Files.isDirectory(targetFile)) {
            evictObjectMetaIfOrphan(cleanPath);
            throw new StorageException(StorageResultCode.OBJECT_NOT_FOUND, "存储对象不存在: " + cleanPath);
        }
        return buildObjectMetadata(cleanPath, targetFile, true);
    }

    private StorageObject buildObjectMetadata(String cleanPath, Path targetFile, boolean forceCalculateEtag) {
        try {
            long size = Files.size(targetFile);
            Instant lastModified = Files.getLastModifiedTime(targetFile).toInstant();
            long mtimeMillis = lastModified.toEpochMilli();
            LocalObjectMeta meta = loadObjectMeta(cleanPath);

            String contentType = (meta != null && meta.getContentType() != null && !meta.getContentType().isBlank())
                    ? meta.getContentType()
                    : StorageSecurityUtil.determineContentType(cleanPath);
            Map<String, String> userMetadata = (meta != null && meta.getUserMetadata() != null && !meta.getUserMetadata().isEmpty())
                    ? Map.copyOf(meta.getUserMetadata())
                    : Collections.emptyMap();

            String etag = resolveEtag(cleanPath, targetFile, meta, size, mtimeMillis, forceCalculateEtag);

            return StorageObject.builder()
                    .path(cleanPath)
                    .filename(FileUtil.cleanFilename(cleanPath))
                    .size(size)
                    .contentType(contentType)
                    .etag(etag)
                    .userMetadata(userMetadata)
                    .lastModified(lastModified)
                    .build();
        } catch (IOException e) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "获取本地文件元数据失败: " + cleanPath, e);
        }
    }

    private String resolveEtag(String cleanPath,
                               Path targetFile,
                               LocalObjectMeta meta,
                               long size,
                               long mtimeMillis,
                               boolean forceCalculate) {
        // 1. 优先复用与当前物理文件 (size, mtime) 精确吻合的 sidecar/LRU 缓存 ETag（零磁盘读取）
        if (meta != null
                && meta.getEtag() != null && !meta.getEtag().isEmpty()
                && Long.valueOf(size).equals(meta.getEtagFileSize())
                && Long.valueOf(mtimeMillis).equals(meta.getEtagLastModifiedMillis())) {
            return meta.getEtag();
        }
        // 2. 列表检索模式若文件超过阈值且未命中缓存，跳过全盘 MD5 避免 IO 风暴
        if (!forceCalculate && this.listEtagMaxFileSizeBytes > 0 && size > this.listEtagMaxFileSizeBytes) {
            return "";
        }
        String calculated = calculateEtag(targetFile);
        if (!calculated.isEmpty() && meta != null) {
            // 在路径分段锁内基于最新缓存副本回填 ETag，杜绝旧快照覆盖并发写入的 tags / userMetadata
            ReentrantLock lock = stripeLock(this.metaLocks, cleanPath);
            lock.lock();
            try {
                LocalObjectMeta latest = this.metaCache.get(cleanPath);
                LocalObjectMeta targetMeta = (latest != null ? latest : meta).copy();
                targetMeta.setEtag(calculated);
                targetMeta.setEtagFileSize(size);
                targetMeta.setEtagLastModifiedMillis(mtimeMillis);
                this.metaCache.put(cleanPath, targetMeta);
            } finally {
                if (lock.isHeldByCurrentThread()) {
                    lock.unlock();
                }
            }
        }
        return calculated;
    }

    // ==========================================
    // 对象标签、存在性、删除、复制与移动
    // ==========================================

    @Override
    public Map<String, String> getObjectTags(String path) {
        if (path == null || path.isBlank()) {
            throw new StorageException(StorageResultCode.INVALID_PATH, "存储路径不能为空");
        }
        String cleanPath = StorageSecurityUtil.normalizePath(path);
        Path targetFile = resolveAndVerify(cleanPath);
        if (!Files.exists(targetFile) || Files.isDirectory(targetFile)) {
            evictObjectMetaIfOrphan(cleanPath);
            throw new StorageException(StorageResultCode.OBJECT_NOT_FOUND, "存储对象不存在: " + cleanPath);
        }
        LocalObjectMeta meta = loadObjectMeta(cleanPath);
        if (meta == null || meta.getTags() == null || meta.getTags().isEmpty()) {
            return Collections.emptyMap();
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(meta.getTags()));
    }

    @Override
    public void setObjectTags(String path, Map<String, String> tags) {
        if (path == null || path.isBlank()) {
            throw new StorageException(StorageResultCode.INVALID_PATH, "存储路径不能为空");
        }
        if (tags == null || tags.isEmpty()) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "设置对象标签不能为空");
        }
        String cleanPath = StorageSecurityUtil.normalizePath(path);
        Path targetFile = resolveAndVerify(cleanPath);
        if (!Files.exists(targetFile) || Files.isDirectory(targetFile)) {
            throw new StorageException(StorageResultCode.OBJECT_NOT_FOUND, "存储对象不存在: " + cleanPath);
        }
        updateObjectMetaAtomically(cleanPath, existing -> {
            LocalObjectMeta next = existing != null ? existing.copy() : new LocalObjectMeta();
            next.setPath(cleanPath);
            if (next.getContentType() == null || next.getContentType().isBlank()) {
                next.setContentType(StorageSecurityUtil.determineContentType(cleanPath));
            }
            next.setTags(new LinkedHashMap<>(tags));
            return next;
        });
    }

    @Override
    public void deleteObjectTags(String path) {
        if (path == null || path.isBlank()) {
            throw new StorageException(StorageResultCode.INVALID_PATH, "存储路径不能为空");
        }
        String cleanPath = StorageSecurityUtil.normalizePath(path);
        updateObjectMetaAtomically(cleanPath, existing -> {
            if (existing == null || existing.getTags() == null || existing.getTags().isEmpty()) {
                return existing;
            }
            LocalObjectMeta next = existing.copy();
            next.setTags(null);
            return next;
        });
    }

    @Override
    public boolean exists(String path) {
        if (path == null || path.isBlank()) {
            return false;
        }
        try {
            String cleanPath = StorageSecurityUtil.normalizePath(path);
            Path targetFile = resolveAndVerify(cleanPath);
            return Files.exists(targetFile) && !Files.isDirectory(targetFile);
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public boolean delete(String path) {
        if (path == null || path.isBlank()) {
            return true;
        }
        try {
            String cleanPath = StorageSecurityUtil.normalizePath(path);
            Path targetFile = resolveAndVerify(cleanPath);
            if (!Files.exists(targetFile)) {
                evictObjectMeta(cleanPath);
                return true;
            }
            Files.deleteIfExists(targetFile);
            evictObjectMeta(cleanPath);
            return true;
        } catch (StorageException e) {
            throw e;
        } catch (IOException e) {
            throw new StorageException(StorageResultCode.DELETE_FAILED, "删除本地存储对象失败: " + path, e);
        }
    }

    @Override
    public boolean deleteBatch(List<String> paths) {
        if (paths == null || paths.isEmpty()) {
            return true;
        }
        for (String path : paths) {
            delete(path);
        }
        return true;
    }

    @Override
    public boolean deletePrefix(String prefix) {
        String cleanPrefix = StorageSecurityUtil.validatePrefixForDeletion(prefix);
        Path target = resolveAndVerify(cleanPrefix);
        try {
            if (cleanPrefix.endsWith("/")) {
                if (Files.exists(target) && Files.isDirectory(target)) {
                    deleteRecursively(target);
                }
            } else {
                if (Files.exists(target)) {
                    deleteRecursively(target);
                }
                Path parent = target.getParent();
                if (parent != null && Files.exists(parent) && Files.isDirectory(parent)) {
                    String prefixName = target.getFileName().toString();
                    try (Stream<Path> stream = Files.list(parent)) {
                        stream.filter(p -> p.getFileName().toString().startsWith(prefixName))
                                .forEach(this::deleteRecursively);
                    }
                }
            }
            return true;
        } catch (IOException e) {
            throw new StorageException(StorageResultCode.DELETE_FAILED, "批量删除本地存储对象失败: " + prefix, e);
        }
    }

    @Override
    public boolean deleteDirectory(String dirPath) {
        String cleanDir = StorageSecurityUtil.validatePrefixForDeletion(dirPath);
        Path target = resolveAndVerify(cleanDir);
        if (Files.exists(target) && Files.isDirectory(target)) {
            deleteRecursively(target);
        }
        return true;
    }

    @Override
    public boolean copy(String sourcePath, String targetPath) {
        if (sourcePath == null || sourcePath.isBlank()) {
            throw new StorageException(StorageResultCode.INVALID_PATH, "源文件路径不能为空");
        }
        if (targetPath == null || targetPath.isBlank()) {
            throw new StorageException(StorageResultCode.INVALID_PATH, "目标文件路径不能为空");
        }
        String cleanSource = StorageSecurityUtil.normalizePath(sourcePath);
        String cleanTarget = StorageSecurityUtil.normalizePath(targetPath);
        Path src = resolveAndVerify(cleanSource);
        if (!Files.exists(src) || Files.isDirectory(src)) {
            throw new StorageException(StorageResultCode.OBJECT_NOT_FOUND, "源文件不存在或为目录: " + sourcePath);
        }
        if (cleanSource.equals(cleanTarget)) {
            return true;
        }
        Path dst = resolveAndVerify(cleanTarget);
        Path tempFile = null;
        try {
            if (dst.getParent() != null && !Files.exists(dst.getParent())) {
                Files.createDirectories(dst.getParent());
            }
            tempFile = Files.createTempFile(dst.getParent() != null ? dst.getParent() : this.basePath, ".ateng-copy-", ".tmp");
            Files.copy(src, tempFile, StandardCopyOption.REPLACE_EXISTING);
            moveTempIntoTarget(tempFile, dst, cleanTarget, true);
            tempFile = null;
            transferObjectMeta(cleanSource, cleanTarget, dst, false);
            return true;
        } catch (IOException e) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "复制本地文件失败: " + sourcePath + " -> " + targetPath, e);
        } finally {
            deleteQuietly(tempFile);
        }
    }

    @Override
    public boolean move(String sourcePath, String targetPath) {
        if (sourcePath == null || sourcePath.isBlank()) {
            throw new StorageException(StorageResultCode.INVALID_PATH, "源文件路径不能为空");
        }
        if (targetPath == null || targetPath.isBlank()) {
            throw new StorageException(StorageResultCode.INVALID_PATH, "目标文件路径不能为空");
        }
        String cleanSource = StorageSecurityUtil.normalizePath(sourcePath);
        String cleanTarget = StorageSecurityUtil.normalizePath(targetPath);
        Path src = resolveAndVerify(cleanSource);
        if (!Files.exists(src) || Files.isDirectory(src)) {
            throw new StorageException(StorageResultCode.OBJECT_NOT_FOUND, "源文件不存在或为目录: " + sourcePath);
        }
        if (cleanSource.equals(cleanTarget)) {
            return true;
        }
        Path dst = resolveAndVerify(cleanTarget);
        try {
            if (dst.getParent() != null && !Files.exists(dst.getParent())) {
                Files.createDirectories(dst.getParent());
            }
            try {
                Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING);
            }
            transferObjectMeta(cleanSource, cleanTarget, dst, true);
            return true;
        } catch (IOException e) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "移动本地文件失败: " + sourcePath + " -> " + targetPath, e);
        }
    }

    /**
     * 对称复制或迁移全部扩展元数据（含 contentType / userMetadata / tags / ETag 缓存，与 S3 CopyObject 100% 行为对齐）
     */
    private void transferObjectMeta(String cleanSource, String cleanTarget, Path targetFile, boolean move) {
        LocalObjectMeta sourceMeta = loadObjectMeta(cleanSource);
        if (sourceMeta != null) {
            LocalObjectMeta copied = sourceMeta.copy();
            copied.setPath(cleanTarget);
            try {
                copied.setEtagFileSize(Files.size(targetFile));
                copied.setEtagLastModifiedMillis(Files.getLastModifiedTime(targetFile).toInstant().toEpochMilli());
            } catch (IOException ignored) {
            }
            saveObjectMeta(cleanTarget, copied);
        } else {
            evictObjectMeta(cleanTarget);
        }
        if (move) {
            evictObjectMeta(cleanSource);
        }
    }

    // ==========================================
    // 目录列举与原生游标真分页
    // ==========================================

    @Override
    public List<StorageObject> list(String prefix, boolean recursive) {
        String cleanPrefix = (prefix != null && !prefix.isBlank())
                ? StorageSecurityUtil.normalizePath(prefix)
                : "";
        Path targetDir = resolveAndVerify(cleanPrefix);
        if (!Files.exists(targetDir)) {
            return Collections.emptyList();
        }
        if (Files.isRegularFile(targetDir)) {
            return List.of(buildObjectMetadata(cleanPrefix, targetDir, false));
        }

        List<Path> sortedPaths = collectSortedEntries(targetDir, recursive);
        if (this.maxListKeys > 0 && sortedPaths.size() > this.maxListKeys) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED,
                    "本地存储全量列举对象数量超出安全上限 (" + this.maxListKeys
                            + ")，请改用游标真分页 listCursor() 或流式遍历 forEachObject(): prefix=" + prefix);
        }
        List<StorageObject> result = new ArrayList<>(sortedPaths.size());
        for (Path p : sortedPaths) {
            result.add(toListStorageObject(p));
        }
        return result;
    }

    @Override
    public StorageCursorPage listCursor(String prefix, String continuationToken, int maxKeys, boolean recursive) {
        int effectiveMaxKeys = maxKeys > 0 ? Math.min(maxKeys, 1000) : 1000;
        String afterRelPath = decodeCursorToken(continuationToken);

        String cleanPrefix = (prefix != null && !prefix.isBlank())
                ? StorageSecurityUtil.normalizePath(prefix)
                : "";
        Path targetDir = resolveAndVerify(cleanPrefix);
        if (!Files.exists(targetDir)) {
            return StorageCursorPage.builder()
                    .objects(Collections.emptyList())
                    .nextContinuationToken(null)
                    .truncated(false)
                    .maxKeys(effectiveMaxKeys)
                    .build();
        }
        if (Files.isRegularFile(targetDir)) {
            if (afterRelPath != null && cleanPrefix.compareTo(afterRelPath) <= 0) {
                return StorageCursorPage.builder()
                        .objects(Collections.emptyList())
                        .nextContinuationToken(null)
                        .truncated(false)
                        .maxKeys(effectiveMaxKeys)
                        .build();
            }
            return StorageCursorPage.builder()
                    .objects(List.of(buildObjectMetadata(cleanPrefix, targetDir, false)))
                    .nextContinuationToken(null)
                    .truncated(false)
                    .maxKeys(effectiveMaxKeys)
                    .build();
        }

        List<Path> sortedPaths = collectSortedEntries(targetDir, recursive);
        List<StorageObject> pageItems = new ArrayList<>(Math.min(effectiveMaxKeys, sortedPaths.size()));
        boolean truncated = false;
        String lastRelPath = null;

        for (Path p : sortedPaths) {
            String relPath = this.basePath.relativize(p).toString().replace('\\', '/');
            if (afterRelPath != null && relPath.compareTo(afterRelPath) <= 0) {
                continue;
            }
            if (pageItems.size() >= effectiveMaxKeys) {
                truncated = true;
                break;
            }
            pageItems.add(toListStorageObject(p));
            lastRelPath = relPath;
        }

        String nextToken = (truncated && lastRelPath != null)
                ? Base64.getUrlEncoder().withoutPadding().encodeToString(lastRelPath.getBytes(StandardCharsets.UTF_8))
                : null;
        return StorageCursorPage.builder()
                .objects(Collections.unmodifiableList(pageItems))
                .nextContinuationToken(nextToken)
                .truncated(truncated)
                .maxKeys(effectiveMaxKeys)
                .build();
    }

    private String decodeCursorToken(String continuationToken) {
        if (continuationToken == null || continuationToken.isBlank()) {
            return null;
        }
        try {
            byte[] decoded = Base64.getUrlDecoder().decode(continuationToken.trim());
            String relPath = new String(decoded, StandardCharsets.UTF_8);
            StorageSecurityUtil.assertNoControlChars(relPath, "游标令牌");
            return relPath;
        } catch (IllegalArgumentException e) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "非法游标令牌: " + continuationToken, e);
        }
    }

    private List<Path> collectSortedEntries(Path targetDir, boolean recursive) {
        try {
            if (!recursive) {
                try (Stream<Path> stream = Files.list(targetDir)) {
                    return stream
                            .filter(p -> !isHiddenOrSystemFile(p.getFileName().toString()))
                            .sorted(Comparator.comparing(p -> this.basePath.relativize(p).toString().replace('\\', '/')))
                            .toList();
                }
            }
            try (Stream<Path> stream = Files.walk(targetDir)) {
                return stream
                        .filter(p -> !p.equals(targetDir))
                        .filter(Files::isRegularFile)
                        .filter(p -> !hasHiddenOrSystemSegment(targetDir.relativize(p)))
                        .sorted(Comparator.comparing(p -> this.basePath.relativize(p).toString().replace('\\', '/')))
                        .toList();
            }
        } catch (IOException e) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "列举本地存储目录失败: " + targetDir, e);
        }
    }

    private StorageObject toListStorageObject(Path p) {
        String relPath = this.basePath.relativize(p).toString().replace('\\', '/');
        if (Files.isDirectory(p)) {
            Instant lastModified = Instant.EPOCH;
            try {
                lastModified = Files.getLastModifiedTime(p).toInstant();
            } catch (IOException e) {
                log.debug("获取本地目录修改时间失败: path={}, cause={}", p, e.getMessage());
            }
            return StorageObject.builder()
                    .path(relPath)
                    .filename(p.getFileName().toString())
                    .directory(true)
                    .size(0L)
                    .lastModified(lastModified)
                    .build();
        }
        return buildObjectMetadata(relPath, p, false);
    }

    // ==========================================
    // 永久外链与 HMAC-SHA256 预签名签发
    // ==========================================

    @Override
    public String getUrl(String path) {
        String cleanPath = StorageSecurityUtil.normalizePath(path);
        return StorageSecurityUtil.formatDomainUrl(this.domain, cleanPath);
    }

    @Override
    public PresignedUrl getPresignedUrl(PresignedDownloadRequest request) {
        if (request == null || request.getPath() == null || request.getPath().isBlank()) {
            throw new StorageException(StorageResultCode.INVALID_PATH, "预签名下载路径不能为空");
        }
        String cleanPath = StorageSecurityUtil.normalizePath(request.getPath());
        Duration effectiveDuration = resolveEffectiveDuration(request.getDuration());
        Instant expiration = Instant.now().plus(effectiveDuration);
        long expires = expiration.getEpochSecond();

        String effectiveSource = resolveEffectiveSource(request.getSource());

        String payload = StorageSecurityUtil.buildPresignedDownloadSignaturePayload(
                cleanPath, expires, request.getDownloadFilename(), request.getResponseContentType(),
                request.getResponseContentDisposition(), effectiveSource);
        String signature = StorageSecurityUtil.hmacSha256(payload, this.secretKey);
        StringBuilder urlBuilder = new StringBuilder();
        urlBuilder.append(buildEndpointUrl(downloadEndpoint, DEFAULT_DOWNLOAD_ENDPOINT))
                .append("?path=").append(StorageSecurityUtil.encodeUrlPath(cleanPath))
                .append("&expires=").append(expires)
                .append("&signature=").append(signature);

        if (request.getDownloadFilename() != null && !request.getDownloadFilename().isBlank()) {
            urlBuilder.append("&filename=").append(URLEncoder.encode(request.getDownloadFilename().trim(), StandardCharsets.UTF_8));
        }
        if (request.getResponseContentType() != null && !request.getResponseContentType().isBlank()) {
            urlBuilder.append("&contentType=").append(URLEncoder.encode(request.getResponseContentType().trim(), StandardCharsets.UTF_8));
        }
        if (request.getResponseContentDisposition() != null && !request.getResponseContentDisposition().isBlank()) {
            urlBuilder.append("&disposition=").append(URLEncoder.encode(request.getResponseContentDisposition().trim(), StandardCharsets.UTF_8));
        }
        appendSourceQuery(urlBuilder, effectiveSource);

        return PresignedUrl.builder()
                .url(urlBuilder.toString())
                .expiration(expiration)
                .httpMethod("GET")
                .build();
    }

    @Override
    public PresignedUrl getPresignedUploadUrl(PresignedUploadRequest request) {
        if (request == null) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "预签名直传请求参数不能为空");
        }
        String cleanPath = StorageSecurityUtil.normalizePath(request.getPath());
        StorageSecurityUtil.validatePresignedUploadConstraints(
                request.getContentLength(), request.getMaxSizeBytes(), request.getHeaders());
        Duration effectiveDuration = resolveEffectiveDuration(request.getDuration());
        Instant expiration = Instant.now().plus(effectiveDuration);
        long expires = expiration.getEpochSecond();
        String contentType = (request.getContentType() != null && !request.getContentType().isBlank())
                ? request.getContentType().trim()
                : "";
        long maxBytes = request.getMaxSizeBytes() > 0 ? request.getMaxSizeBytes() : -1;
        Long contentLength = request.getContentLength();

        String effectiveSource = resolveEffectiveSource(request.getSource());
        Map<String, String> customHeaders = request.getHeaders();
        List<String> signedHeaderNames = StorageSecurityUtil.extractSignedHeaderNames(customHeaders);

        // 签名计算规则：由 StorageSecurityUtil 统一构造并与 LocalStorageUploadController 保持严格对称
        String signPayload = StorageSecurityUtil.buildPresignedUploadSignaturePayload(
                cleanPath, expires, contentType, maxBytes, effectiveSource, contentLength, customHeaders);
        String signature = StorageSecurityUtil.hmacSha256(signPayload, this.secretKey);

        StringBuilder urlBuilder = new StringBuilder();
        urlBuilder.append(buildEndpointUrl(uploadEndpoint, DEFAULT_UPLOAD_ENDPOINT))
                .append("?path=").append(StorageSecurityUtil.encodeUrlPath(cleanPath))
                .append("&expires=").append(expires)
                .append("&signature=").append(signature);
        if (!contentType.isBlank()) {
            urlBuilder.append("&contentType=").append(URLEncoder.encode(contentType, StandardCharsets.UTF_8));
        }
        if (maxBytes > 0) {
            urlBuilder.append("&maxBytes=").append(maxBytes);
        }
        if (contentLength != null) {
            urlBuilder.append("&contentLength=").append(contentLength);
        }
        if (!signedHeaderNames.isEmpty()) {
            urlBuilder.append("&signedHeaders=").append(URLEncoder.encode(String.join(",", signedHeaderNames), StandardCharsets.UTF_8));
        }
        appendSourceQuery(urlBuilder, effectiveSource);

        Map<String, String> responseHeaders = new LinkedHashMap<>();
        if (!contentType.isBlank()) {
            responseHeaders.put("Content-Type", contentType);
        }
        if (customHeaders != null && !customHeaders.isEmpty()) {
            responseHeaders.putAll(customHeaders);
        }

        return PresignedUrl.builder()
                .url(urlBuilder.toString())
                .expiration(expiration)
                .httpMethod("PUT")
                .headers(responseHeaders)
                .build();
    }

    @Override
    public PresignedUrl getPresignedUploadPartUrl(String path, String uploadId, int chunkIndex, Duration duration) {
        String cleanPath = StorageSecurityUtil.normalizePath(path);
        validateUploadId(uploadId);
        if (chunkIndex < 1) {
            throw new StorageException(StorageResultCode.STORAGE_CHUNK_INVALID, "分片索引必须 >= 1 (1-based)，当前为: " + chunkIndex);
        }
        Path chunkDir = resolveChunkDir(uploadId);
        if (!Files.exists(chunkDir)) {
            throw new StorageException(StorageResultCode.STORAGE_CHUNK_EXPIRED, "未找到分片上传会话或已被清理: " + uploadId);
        }

        Duration effectiveDuration = resolveEffectiveDuration(duration);
        Instant expiration = Instant.now().plus(effectiveDuration);
        long expires = expiration.getEpochSecond();

        String effectiveSource = resolveEffectiveSource(null);

        String signPayload = StorageSecurityUtil.buildPresignedUploadPartSignaturePayload(
                cleanPath, expires, uploadId, chunkIndex, effectiveSource);
        String signature = StorageSecurityUtil.hmacSha256(signPayload, this.secretKey);

        StringBuilder urlBuilder = new StringBuilder();
        urlBuilder.append(buildEndpointUrl(uploadEndpoint, DEFAULT_UPLOAD_ENDPOINT))
                .append("?path=").append(StorageSecurityUtil.encodeUrlPath(cleanPath))
                .append("&expires=").append(expires)
                .append("&uploadId=").append(uploadId)
                .append("&chunkIndex=").append(chunkIndex)
                .append("&signature=").append(signature);
        appendSourceQuery(urlBuilder, effectiveSource);

        return PresignedUrl.builder()
                .url(urlBuilder.toString())
                .expiration(expiration)
                .httpMethod("PUT")
                .build();
    }

    private Duration resolveEffectiveDuration(Duration duration) {
        return (duration != null && !duration.isNegative() && !duration.isZero())
                ? duration
                : Duration.ofMinutes(15);
    }

    private String resolveEffectiveSource(String requestedSource) {
        if (requestedSource != null && !requestedSource.isBlank()) {
            return requestedSource.trim();
        }
        return (this.sourceName != null && !this.sourceName.isBlank()) ? this.sourceName : null;
    }

    private void appendSourceQuery(StringBuilder urlBuilder, String effectiveSource) {
        if (effectiveSource != null && !effectiveSource.isBlank()) {
            urlBuilder.append("&source=").append(URLEncoder.encode(effectiveSource, StandardCharsets.UTF_8));
        }
    }

    private String buildEndpointUrl(String endpoint, String defaultEndpoint) {
        String baseUrl = (domain != null && !domain.isBlank()) ? domain.trim() : "";
        if (baseUrl.endsWith("/")) {
            baseUrl = baseUrl.substring(0, baseUrl.length() - 1);
        }
        return baseUrl + StorageSecurityUtil.normalizeEndpointPath(endpoint, defaultEndpoint);
    }

    /**
     * 校验并将安全路径解析为物理 Path，复用 Core {@link FileUtil#resolveSafePath} 防御目录穿越与符号链接逃逸
     */
    private Path resolveAndVerify(String cleanPath) {
        if (cleanPath == null || cleanPath.isEmpty()) {
            return this.basePath;
        }
        try {
            return FileUtil.resolveSafePath(this.basePath, cleanPath);
        } catch (IllegalArgumentException e) {
            throw new StorageException(StorageResultCode.INVALID_PATH,
                    "目标路径超出存储根目录边界或存在符号链接逃逸风险: " + cleanPath, e);
        }
    }

    private String calculateEtag(Path file) {
        try {
            return StorageHashUtil.md5Hex(file);
        } catch (Exception e) {
            log.debug("计算本地文件 ETag 失败: path={}, cause={}", file, e.getMessage());
            return "";
        }
    }

    // ==========================================
    // 大文件分片上传、断点查片与并发原子合并
    // ==========================================

    @Override
    public String initiateChunkedUpload(String path) {
        return initiateChunkedUpload(path, null, null, false);
    }

    @Override
    public String initiateChunkedUpload(String path, String contentType, Map<String, String> userMetadata, boolean publicRead) {
        if (path == null || path.isBlank()) {
            throw new StorageException(StorageResultCode.INVALID_PATH, "分片上传目标路径不能为空");
        }
        String cleanPath = StorageSecurityUtil.normalizePath(path);
        String uploadId = UUID.randomUUID().toString().replace("-", "");
        Path chunkDir = resolveChunkDir(uploadId);
        try {
            Files.createDirectories(chunkDir);
            ChunkSessionMeta sessionMeta = new ChunkSessionMeta(
                    cleanPath,
                    (contentType != null && !contentType.isBlank()) ? contentType.trim() : null,
                    (userMetadata != null && !userMetadata.isEmpty()) ? new LinkedHashMap<>(userMetadata) : null,
                    publicRead,
                    Instant.now().toEpochMilli()
            );
            writeJsonAtomically(chunkDir.resolve(CHUNK_SESSION_META_FILE), sessionMeta);
        } catch (IOException e) {
            deleteRecursively(chunkDir);
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "创建分片暂存目录失败: " + uploadId, e);
        }
        return uploadId;
    }

    @Override
    public void uploadChunk(String uploadId, int chunkIndex, InputStream in, long size) {
        if (in == null) {
            throw new StorageException(StorageResultCode.UPLOAD_FAILED, "分片数据输入流不能为空");
        }
        validateUploadId(uploadId);
        if (chunkIndex < 1) {
            throw new StorageException(StorageResultCode.STORAGE_CHUNK_INVALID, "分片索引必须 >= 1 (1-based)，当前为: " + chunkIndex);
        }
        Path chunkDir = resolveChunkDir(uploadId);
        if (!Files.exists(chunkDir)) {
            throw new StorageException(StorageResultCode.STORAGE_CHUNK_EXPIRED, "未找到分片上传会话或已过期清理: " + uploadId);
        }
        StorageSecurityUtil.validateChunkSize(size, this.maxChunkSizeBytes);
        Path chunkFile = chunkDir.resolve("chunk_" + chunkIndex);
        Path tempChunkFile = null;
        try {
            tempChunkFile = Files.createTempFile(chunkDir, ".chunk_" + chunkIndex + "_", ".tmp");
            try (OutputStream out = Files.newOutputStream(tempChunkFile,
                    StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
                StorageSecurityUtil.copyWithMaxBytes(in, out, this.maxChunkSizeBytes);
            }
            moveTempIntoTarget(tempChunkFile, chunkFile, "chunk_" + chunkIndex, true);
            tempChunkFile = null;
        } catch (StorageException e) {
            throw e;
        } catch (IOException e) {
            throw new StorageException(StorageResultCode.UPLOAD_FAILED, "写入第 " + chunkIndex + " 个分片失败: " + uploadId, e);
        } finally {
            deleteQuietly(tempChunkFile);
        }
    }

    @Override
    public List<StorageChunkPart> listUploadedChunks(String uploadId) {
        validateUploadId(uploadId);
        Path chunkDir = resolveChunkDir(uploadId);
        if (!Files.exists(chunkDir) || !Files.isDirectory(chunkDir)) {
            throw new StorageException(StorageResultCode.STORAGE_CHUNK_EXPIRED, "未找到分片上传会话或已过期清理: " + uploadId);
        }
        List<StorageChunkPart> parts = new ArrayList<>();
        try (Stream<Path> stream = Files.list(chunkDir)) {
            for (Path p : stream.toList()) {
                if (!Files.isRegularFile(p)) {
                    continue;
                }
                String name = p.getFileName().toString();
                Matcher matcher = CHUNK_FILE_PATTERN.matcher(name);
                if (!matcher.matches()) {
                    continue;
                }
                int index = Integer.parseInt(matcher.group(1));
                long chunkSize = Files.size(p);
                Instant lastModified = Files.getLastModifiedTime(p).toInstant();
                parts.add(StorageChunkPart.builder()
                        .chunkIndex(index)
                        .size(chunkSize)
                        .etag("")
                        .lastModified(lastModified)
                        .build());
            }
        } catch (IOException e) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "列举本地已上传分片失败: " + uploadId, e);
        }
        parts.sort(Comparator.comparingInt(StorageChunkPart::getChunkIndex));
        return Collections.unmodifiableList(parts);
    }

    @Override
    public StorageObject completeChunkedUpload(String uploadId, String targetPath, int totalChunks) {
        return completeChunkedUpload(uploadId, targetPath, totalChunks, null);
    }

    /**
     * 完成分片上传并在原子替换目标文件前就地执行可选安全防卫复核（复核不通过零破坏既有旧文件）
     */
    public StorageObject completeChunkedUpload(String uploadId, String targetPath, int totalChunks, StorageGuard guard) {
        validateUploadId(uploadId);
        if (totalChunks < 1) {
            throw new StorageException(StorageResultCode.STORAGE_CHUNK_INVALID, "分片总片数必须 >= 1，当前为: " + totalChunks);
        }
        String cleanPath = StorageSecurityUtil.normalizePath(targetPath);

        ReentrantLock lock = stripeLock(this.chunkMergeLocks, uploadId);
        lock.lock();
        Path tempMergedFile = null;
        try {
            Path chunkDir = resolveChunkDir(uploadId);
            if (!Files.exists(chunkDir)) {
                throw new StorageException(StorageResultCode.STORAGE_CHUNK_EXPIRED, "未找到分片上传会话或已过期清理: " + uploadId);
            }

            // 1. 校验会话路径绑定（存在 .session.json 时防止跨路径非法合并）
            ChunkSessionMeta sessionMeta = readChunkSessionMetaSafely(chunkDir);
            if (sessionMeta != null && sessionMeta.getTargetPath() != null && !sessionMeta.getTargetPath().isBlank()
                    && !sessionMeta.getTargetPath().equals(cleanPath)) {
                throw new StorageException(StorageResultCode.INVALID_PATH,
                        "分片会话目标路径不匹配：会话绑定路径为 [" + sessionMeta.getTargetPath() + "]，实际合并路径为 [" + cleanPath + "]");
            }

            // 2. 严格校验 1 ~ totalChunks 连续性
            for (int i = 1; i <= totalChunks; i++) {
                Path chunkFile = chunkDir.resolve("chunk_" + i);
                if (!Files.exists(chunkFile)) {
                    throw new StorageException(StorageResultCode.STORAGE_CHUNK_MISSING,
                            "分片合并失败，缺失第 " + i + " 个分片（预期总片数: " + totalChunks + "）");
                }
            }

            Path targetFile = resolveAndVerify(cleanPath);
            if (targetFile.getParent() != null && !Files.exists(targetFile.getParent())) {
                Files.createDirectories(targetFile.getParent());
            }

            // 3. 正序流式拼接合并至同目录 .tmp 临时文件（绝不提前破坏既有线上文件）
            tempMergedFile = Files.createTempFile(
                    targetFile.getParent() != null ? targetFile.getParent() : this.basePath,
                    ".ateng-merge-", ".tmp");
            try (FileChannel outChannel = FileChannel.open(tempMergedFile,
                    StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
                for (int i = 1; i <= totalChunks; i++) {
                    Path chunkFile = chunkDir.resolve("chunk_" + i);
                    try (FileChannel inChannel = FileChannel.open(chunkFile, StandardOpenOption.READ)) {
                        long chunkSize = inChannel.size();
                        long transferred = 0;
                        while (transferred < chunkSize) {
                            long bytes = inChannel.transferTo(transferred, chunkSize - transferred, outChannel);
                            if (bytes <= 0) {
                                break;
                            }
                            transferred += bytes;
                        }
                    }
                }
            }

            long mergedSize = Files.size(tempMergedFile);

            // 4. 在原子替换目标文件前就地执行 StorageGuard 复核（零网络开销、不破坏旧文件）
            if (guard != null && guard.isEnabled() && guard.getProperties().isInspectChunkedComplete()) {
                inspectLocalMergedTempFile(guard, cleanPath, tempMergedFile, mergedSize);
            }

            // 5. 原子替换正式目标文件并落盘扩展元数据
            moveTempIntoTarget(tempMergedFile, targetFile, cleanPath, true);
            tempMergedFile = null;

            String finalContentType = (sessionMeta != null && sessionMeta.getContentType() != null && !sessionMeta.getContentType().isBlank())
                    ? sessionMeta.getContentType()
                    : StorageSecurityUtil.determineContentType(cleanPath);
            Map<String, String> sessionUserMetadata = sessionMeta != null ? sessionMeta.getUserMetadata() : null;
            StorageObject result = finalizeMetadataAfterWrite(
                    cleanPath, targetFile, finalContentType, sessionUserMetadata, null, null, null);

            // 6. 合并成功后即时清理临时碎片会话
            deleteRecursively(chunkDir);
            return result;
        } catch (StorageException e) {
            throw e;
        } catch (IOException e) {
            throw new StorageException(StorageResultCode.UPLOAD_FAILED, "合并分片写入目标文件失败: " + cleanPath, e);
        } finally {
            deleteQuietly(tempMergedFile);
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    private void inspectLocalMergedTempFile(StorageGuard guard, String cleanPath, Path tempMergedFile, long mergedSize) throws IOException {
        guard.validateFileSize(mergedSize);
        String ext = FileUtil.getExtName(cleanPath).toLowerCase(Locale.ROOT);
        long maxSvgBytes = guard.resolveMaxSvgInspectBytes();
        boolean isSvgExt = guard.getProperties().isBlockActiveSvg() && "svg".equals(ext);
        if (isSvgExt && mergedSize > maxSvgBytes) {
            guard.inspectCompletedContent(cleanPath, mergedSize, new byte[0], true);
            return;
        }
        int sampleLimit = isSvgExt
                ? (int) Math.min(mergedSize, maxSvgBytes)
                : StorageGuard.MAX_MAGIC_BUFFER_SIZE;
        byte[] sampleBytes = readPrefixBytes(tempMergedFile, sampleLimit);
        boolean truncated = mergedSize > sampleBytes.length;

        if (!isSvgExt && guard.getProperties().isBlockActiveSvg()
                && StorageGuard.sniff(sampleBytes) == io.github.atengk.boot.storage.guard.StorageFileType.SVG) {
            if (mergedSize > maxSvgBytes) {
                guard.inspectCompletedContent(cleanPath, mergedSize, sampleBytes, true);
                return;
            }
            sampleBytes = readPrefixBytes(tempMergedFile, (int) mergedSize);
            truncated = mergedSize > sampleBytes.length;
        }
        guard.inspectCompletedContent(cleanPath, mergedSize, sampleBytes, truncated);
    }

    private byte[] readPrefixBytes(Path file, int limit) throws IOException {
        if (limit <= 0) {
            return new byte[0];
        }
        try (InputStream in = Files.newInputStream(file)) {
            return in.readNBytes(limit);
        }
    }

    @Override
    public void abortChunkedUpload(String uploadId) {
        validateUploadId(uploadId);
        Path chunkDir = resolveChunkDir(uploadId);
        deleteRecursively(chunkDir);
    }

    private void validateUploadId(String uploadId) {
        if (uploadId == null || uploadId.isBlank() || !UPLOAD_ID_PATTERN.matcher(uploadId).matches()) {
            throw new StorageException(StorageResultCode.INVALID_PATH, "非法的分片上传会话标识 uploadId: " + uploadId);
        }
    }

    private Path resolveChunkDir(String uploadId) {
        return this.basePath.resolve(CHUNKS_DIR_NAME).resolve(uploadId).normalize();
    }

    private ChunkSessionMeta readChunkSessionMetaSafely(Path chunkDir) {
        Path metaFile = chunkDir.resolve(CHUNK_SESSION_META_FILE);
        if (!Files.exists(metaFile) || !Files.isRegularFile(metaFile)) {
            return null;
        }
        try {
            byte[] bytes = Files.readAllBytes(metaFile);
            if (bytes.length == 0) {
                return null;
            }
            return JsonUtil.parseObject(bytes, ChunkSessionMeta.class);
        } catch (Exception e) {
            log.warn("读取本地分片会话元信息失败（已降级忽略）: file={}, cause={}", metaFile, e.getMessage());
            return null;
        }
    }

    // ==========================================
    // .meta/ Sidecar 持久化与有界 LRU 治理
    // ==========================================

    private Path resolveMetaFile(String cleanPath) {
        String hash = StorageHashUtil.sha256Hex(new ByteArrayInputStream(cleanPath.getBytes(StandardCharsets.UTF_8)));
        return this.basePath.resolve(META_DIR_NAME).resolve(hash + ".json").normalize();
    }

    private LocalObjectMeta loadObjectMeta(String cleanPath) {
        LocalObjectMeta cached = this.metaCache.get(cleanPath);
        if (cached != null) {
            return cached.copy();
        }
        if (!this.metadataPersistenceEnabled) {
            return null;
        }
        Path metaFile = resolveMetaFile(cleanPath);
        if (!Files.exists(metaFile) || !Files.isRegularFile(metaFile)) {
            return null;
        }
        ReentrantLock lock = stripeLock(this.metaLocks, cleanPath);
        lock.lock();
        try {
            LocalObjectMeta doubleChecked = this.metaCache.get(cleanPath);
            if (doubleChecked != null) {
                return doubleChecked.copy();
            }
            if (!Files.exists(metaFile) || !Files.isRegularFile(metaFile)) {
                return null;
            }
            byte[] bytes = Files.readAllBytes(metaFile);
            if (bytes.length == 0) {
                return null;
            }
            LocalObjectMeta loaded = JsonUtil.parseObject(bytes, LocalObjectMeta.class);
            if (loaded != null) {
                this.metaCache.put(cleanPath, loaded.copy());
                return loaded.copy();
            }
            return null;
        } catch (Exception e) {
            // 损坏的 sidecar 绝不阻断正常 download / getMetadata
            log.warn("读取本地对象扩展元数据 sidecar 损坏或失败（已降级为空元数据）: path={}, file={}, cause={}",
                    cleanPath, metaFile, e.getMessage());
            return null;
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    private void saveObjectMeta(String cleanPath, LocalObjectMeta meta) {
        ReentrantLock lock = stripeLock(this.metaLocks, cleanPath);
        lock.lock();
        try {
            if (meta == null) {
                this.metaCache.remove(cleanPath);
                deleteSidecarSafely(cleanPath);
                return;
            }
            this.metaCache.put(cleanPath, meta.copy());
            if (this.metadataPersistenceEnabled) {
                Path metaFile = resolveMetaFile(cleanPath);
                writeJsonAtomically(metaFile, meta);
            }
        } catch (Exception e) {
            log.warn("持久化本地对象扩展元数据 sidecar 失败（内存缓存已更新）: path={}, cause={}", cleanPath, e.getMessage());
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    private void updateObjectMetaAtomically(String cleanPath, java.util.function.UnaryOperator<LocalObjectMeta> updater) {
        ReentrantLock lock = stripeLock(this.metaLocks, cleanPath);
        lock.lock();
        try {
            LocalObjectMeta current = this.metaCache.get(cleanPath);
            if (current == null && this.metadataPersistenceEnabled) {
                Path metaFile = resolveMetaFile(cleanPath);
                if (Files.exists(metaFile) && Files.isRegularFile(metaFile)) {
                    try {
                        byte[] bytes = Files.readAllBytes(metaFile);
                        if (bytes.length > 0) {
                            current = JsonUtil.parseObject(bytes, LocalObjectMeta.class);
                        }
                    } catch (Exception e) {
                        log.warn("更新本地元数据时解析旧 sidecar 失败（已忽略旧文件）: path={}, cause={}", cleanPath, e.getMessage());
                    }
                }
            }
            LocalObjectMeta updated = updater.apply(current);
            if (updated == null) {
                this.metaCache.remove(cleanPath);
                deleteSidecarSafely(cleanPath);
            } else {
                this.metaCache.put(cleanPath, updated.copy());
                if (this.metadataPersistenceEnabled) {
                    writeJsonAtomically(resolveMetaFile(cleanPath), updated);
                }
            }
        } catch (Exception e) {
            log.warn("更新本地对象扩展元数据失败: path={}, cause={}", cleanPath, e.getMessage());
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    private void evictObjectMeta(String cleanPath) {
        ReentrantLock lock = stripeLock(this.metaLocks, cleanPath);
        lock.lock();
        try {
            this.metaCache.remove(cleanPath);
            deleteSidecarSafely(cleanPath);
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    private void evictObjectMetaIfOrphan(String cleanPath) {
        if (cleanPath == null || cleanPath.isBlank()) {
            return;
        }
        if (this.metaCache.get(cleanPath) != null || (this.metadataPersistenceEnabled && Files.exists(resolveMetaFile(cleanPath)))) {
            evictObjectMeta(cleanPath);
        }
    }

    private void deleteSidecarSafely(String cleanPath) {
        if (!this.metadataPersistenceEnabled) {
            return;
        }
        deleteQuietly(resolveMetaFile(cleanPath));
    }

    private void writeJsonAtomically(Path targetFile, Object payload) throws IOException {
        Path parent = targetFile.getParent();
        if (parent != null && !Files.exists(parent)) {
            Files.createDirectories(parent);
        }
        Path tempFile = Files.createTempFile(parent != null ? parent : this.basePath, ".meta-", ".tmp");
        try {
            Files.write(tempFile, JsonUtil.toJsonBytes(payload),
                    StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);
            try {
                Files.move(tempFile, targetFile, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tempFile, targetFile, StandardCopyOption.REPLACE_EXISTING);
            }
            tempFile = null;
        } finally {
            deleteQuietly(tempFile);
        }
    }

    /**
     * 扫描并清理指向已不存在物理文件的孤儿 .meta/ sidecar 文件
     */
    public int cleanOrphanMetaFiles() {
        if (!this.metadataPersistenceEnabled) {
            return 0;
        }
        Path metaDir = this.basePath.resolve(META_DIR_NAME);
        if (!Files.exists(metaDir) || !Files.isDirectory(metaDir)) {
            return 0;
        }
        int cleaned = 0;
        try (Stream<Path> stream = Files.list(metaDir)) {
            List<Path> metaFiles = stream.filter(Files::isRegularFile).toList();
            for (Path metaFile : metaFiles) {
                String filename = metaFile.getFileName().toString();
                if (!filename.endsWith(".json")) {
                    continue;
                }
                try {
                    byte[] bytes = Files.readAllBytes(metaFile);
                    LocalObjectMeta meta = bytes.length > 0 ? JsonUtil.parseObject(bytes, LocalObjectMeta.class) : null;
                    if (meta == null || meta.getPath() == null || meta.getPath().isBlank()) {
                        if (Files.deleteIfExists(metaFile)) {
                            cleaned++;
                        }
                        continue;
                    }
                    if (!exists(meta.getPath())) {
                        this.metaCache.remove(meta.getPath());
                        if (Files.deleteIfExists(metaFile)) {
                            cleaned++;
                        }
                    }
                } catch (Exception e) {
                    log.debug("清理孤儿元数据 sidecar 跳过异常文件: file={}, cause={}", metaFile, e.getMessage());
                }
            }
        } catch (IOException e) {
            log.warn("扫描本地元数据目录清理孤儿文件失败: dir={}, cause={}", metaDir, e.getMessage());
        }
        return cleaned;
    }

    // ==========================================
    // 递归清理、孤儿分片清理与生命周期过期清理
    // ==========================================

    private void deleteRecursively(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (Stream<Path> stream = Files.walk(dir)) {
            stream.sorted(Comparator.reverseOrder())
                    .forEach(p -> {
                        try {
                            evictMetadataForPath(p);
                            Files.deleteIfExists(p);
                        } catch (IOException e) {
                            log.warn("删除本地文件失败: path={}, cause={}", p, e.getMessage());
                        }
                    });
        } catch (IOException e) {
            log.warn("递归删除本地路径时遍历失败: dir={}, cause={}", dir, e.getMessage());
        }
    }

    private void evictMetadataForPath(Path path) {
        if (path == null || !path.startsWith(this.basePath) || path.equals(this.basePath)) {
            return;
        }
        String cleanKey = this.basePath.relativize(path).toString().replace('\\', '/');
        if (!cleanKey.isEmpty()
                && !CHUNKS_DIR_NAME.equals(cleanKey) && !cleanKey.startsWith(CHUNKS_DIR_NAME + "/")
                && !META_DIR_NAME.equals(cleanKey) && !cleanKey.startsWith(META_DIR_NAME + "/")) {
            evictObjectMeta(cleanKey);
        }
    }

    private boolean isHiddenOrSystemFile(String name) {
        if (name == null || name.isBlank()) {
            return false;
        }
        return name.startsWith(".") || "desktop.ini".equalsIgnoreCase(name) || "thumbs.db".equalsIgnoreCase(name);
    }

    @Override
    public int cleanExpiredChunkSessions(Duration maxAge) {
        Duration effectiveMaxAge = (maxAge != null && !maxAge.isNegative() && !maxAge.isZero())
                ? maxAge
                : Duration.ofHours(24);
        Path chunksBaseDir = this.basePath.resolve(CHUNKS_DIR_NAME);
        int cleanedCount = 0;
        if (Files.exists(chunksBaseDir) && Files.isDirectory(chunksBaseDir)) {
            Instant threshold = Instant.now().minus(effectiveMaxAge);
            try (Stream<Path> stream = Files.list(chunksBaseDir)) {
                List<Path> sessionDirs = stream.filter(Files::isDirectory).toList();
                for (Path sessionDir : sessionDirs) {
                    Instant lastModified = getLastModifiedTimeSafely(sessionDir);
                    if (lastModified != null && lastModified.isBefore(threshold)) {
                        deleteRecursively(sessionDir);
                        cleanedCount++;
                    }
                }
            } catch (IOException e) {
                log.warn("扫描并清理本地孤儿分片会话失败: dir={}, cause={}", chunksBaseDir, e.getMessage());
            }
        }
        // 同步巡检回收孤儿 .meta/ 文件
        cleanOrphanMetaFiles();
        return cleanedCount;
    }

    @Override
    public PrefixCleanupResult cleanExpiredObjects(
            String prefix,
            Duration maxAge,
            int batchSize,
            int maxDeletePerRun,
            boolean pruneEmptyDirectories,
            Instant now) {
        String safePrefix = StorageSecurityUtil.validateLifecyclePrefix(prefix);
        if (maxAge == null || maxAge.isNegative() || maxAge.isZero()) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "生命周期清理 TTL maxAge 必须大于 0");
        }
        String cleanDirKey = safePrefix.substring(0, safePrefix.length() - 1);
        Path prefixDir = resolveAndVerify(cleanDirKey);
        if (prefixDir.equals(this.basePath) || !prefixDir.startsWith(this.basePath)) {
            throw new StorageException(StorageResultCode.INVALID_PATH,
                    "生命周期清理目标路径禁止指向或逃逸存储根目录: " + prefix);
        }

        Instant effectiveNow = now != null ? now : Instant.now();
        Instant cutoff = effectiveNow.minus(maxAge);
        int effectiveBatchSize = batchSize > 0 ? Math.min(batchSize, 1000) : 500;
        long startNanos = System.nanoTime();

        if (!Files.exists(prefixDir, LinkOption.NOFOLLOW_LINKS)
                || !Files.isDirectory(prefixDir, LinkOption.NOFOLLOW_LINKS)) {
            return PrefixCleanupResult.builder()
                    .prefix(safePrefix)
                    .elapsedMillis((System.nanoTime() - startNanos) / 1_000_000L)
                    .build();
        }

        long scannedCount = 0;
        long expiredCount = 0;
        long deletedCount = 0;
        long failedCount = 0;
        long prunedDirectoryCount = 0;
        boolean truncated = false;

        List<Path> batch = new ArrayList<>(effectiveBatchSize);
        try (Stream<Path> walk = Files.walk(prefixDir)) {
            Iterator<Path> iterator = walk.iterator();
            while (iterator.hasNext()) {
                Path candidate = iterator.next();
                if (candidate.equals(prefixDir) || !Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                if (hasHiddenOrSystemSegment(prefixDir.relativize(candidate))) {
                    continue;
                }
                scannedCount++;
                Instant lastModified;
                try {
                    lastModified = Files.getLastModifiedTime(candidate, LinkOption.NOFOLLOW_LINKS).toInstant();
                } catch (IOException e) {
                    log.warn("读取本地对象最后修改时间失败，跳过本次过期判断: path={}, cause={}", candidate, e.getMessage());
                    continue;
                }
                if (lastModified.isBefore(cutoff)) {
                    if (maxDeletePerRun > 0 && expiredCount >= maxDeletePerRun) {
                        truncated = true;
                        break;
                    }
                    expiredCount++;
                    batch.add(candidate);
                    if (batch.size() >= effectiveBatchSize) {
                        long[] batchResult = flushLocalExpiredBatch(batch);
                        deletedCount += batchResult[0];
                        failedCount += batchResult[1];
                        batch.clear();
                    }
                }
            }
        } catch (IOException e) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "扫描本地过期对象失败: " + safePrefix, e);
        }

        if (!batch.isEmpty()) {
            long[] batchResult = flushLocalExpiredBatch(batch);
            deletedCount += batchResult[0];
            failedCount += batchResult[1];
            batch.clear();
        }

        if (pruneEmptyDirectories && Files.exists(prefixDir, LinkOption.NOFOLLOW_LINKS)) {
            prunedDirectoryCount = pruneEmptyDirectoriesSafely(prefixDir);
        }

        long elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000L;
        return PrefixCleanupResult.builder()
                .prefix(safePrefix)
                .scannedCount(scannedCount)
                .expiredCount(expiredCount)
                .deletedCount(deletedCount)
                .failedCount(failedCount)
                .prunedDirectoryCount(prunedDirectoryCount)
                .truncated(truncated)
                .elapsedMillis(elapsedMillis)
                .build();
    }

    private boolean hasHiddenOrSystemSegment(Path relativePath) {
        for (Path part : relativePath) {
            if (isHiddenOrSystemFile(part.toString())) {
                return true;
            }
        }
        return false;
    }

    private long[] flushLocalExpiredBatch(List<Path> batch) {
        long deleted = 0;
        long failed = 0;
        for (Path file : batch) {
            try {
                if (Files.deleteIfExists(file)) {
                    deleted++;
                }
                evictMetadataForPath(file);
            } catch (Exception e) {
                failed++;
                log.warn("清理本地过期对象失败，已隔离继续后续清理: path={}, cause={}", file, e.getMessage());
            }
        }
        return new long[]{deleted, failed};
    }

    private long pruneEmptyDirectoriesSafely(Path prefixDir) {
        long pruned = 0;
        List<Path> dirs;
        try (Stream<Path> walk = Files.walk(prefixDir)) {
            dirs = walk.filter(d -> Files.isDirectory(d, LinkOption.NOFOLLOW_LINKS))
                    .sorted(Comparator.reverseOrder())
                    .toList();
        } catch (IOException e) {
            log.warn("遍历待回收空目录失败: dir={}, cause={}", prefixDir, e.getMessage());
            return 0;
        }
        for (Path dir : dirs) {
            if (dir.equals(this.basePath) || !dir.startsWith(prefixDir)) {
                continue;
            }
            try (Stream<Path> children = Files.list(dir)) {
                if (children.findAny().isEmpty() && Files.deleteIfExists(dir)) {
                    pruned++;
                }
            } catch (DirectoryNotEmptyException ignored) {
                // 并发上传竞态导致目录非空，静默跳过
            } catch (IOException e) {
                log.warn("回收本地空子目录失败: dir={}, cause={}", dir, e.getMessage());
            }
        }
        return pruned;
    }

    private Instant getLastModifiedTimeSafely(Path sessionDir) {
        try {
            Instant maxTime = Files.getLastModifiedTime(sessionDir).toInstant();
            try (Stream<Path> files = Files.list(sessionDir)) {
                for (Path p : files.toList()) {
                    // 忽略内部元信息与隐藏文件（如 .session.json），仅以会话目录及实际分片文件的活跃时间判定过期
                    if (isHiddenOrSystemFile(p.getFileName().toString())) {
                        continue;
                    }
                    Instant t = Files.getLastModifiedTime(p).toInstant();
                    if (t.isAfter(maxTime)) {
                        maxTime = t;
                    }
                }
            }
            return maxTime;
        } catch (Exception e) {
            log.debug("获取会话目录最后修改时间失败: sessionDir={}, cause={}", sessionDir, e.getMessage());
            return null;
        }
    }

    private void deleteQuietly(Path file) {
        if (file == null) {
            return;
        }
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
        }
    }

    // ==========================================
    // 内部持久化模型与受限分段输入流
    // ==========================================

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    static class LocalObjectMeta {
        private String path;
        private String contentType;
        private Map<String, String> userMetadata;
        private Map<String, String> tags;
        private String etag;
        private Long etagFileSize;
        private Long etagLastModifiedMillis;
        private String cacheControl;
        private String contentDisposition;

        LocalObjectMeta copy() {
            return new LocalObjectMeta(
                    this.path,
                    this.contentType,
                    this.userMetadata != null ? new LinkedHashMap<>(this.userMetadata) : null,
                    this.tags != null ? new LinkedHashMap<>(this.tags) : null,
                    this.etag,
                    this.etagFileSize,
                    this.etagLastModifiedMillis,
                    this.cacheControl,
                    this.contentDisposition
            );
        }
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    static class ChunkSessionMeta {
        private String targetPath;
        private String contentType;
        private Map<String, String> userMetadata;
        private boolean publicRead;
        private long createdAtMillis;
    }

    /**
     * 具备严格长度上限的受限包装输入流
     */
    private static class BoundedInputStream extends FilterInputStream {
        private long remaining;

        BoundedInputStream(InputStream in, long limit) {
            super(in);
            this.remaining = limit;
        }

        @Override
        public int read() throws IOException {
            if (remaining <= 0) {
                return -1;
            }
            int result = in.read();
            if (result != -1) {
                remaining--;
            }
            return result;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (remaining <= 0) {
                return -1;
            }
            int toRead = (int) Math.min(len, remaining);
            int result = in.read(b, off, toRead);
            if (result != -1) {
                remaining -= result;
            }
            return result;
        }

        @Override
        public long skip(long n) throws IOException {
            long toSkip = Math.min(n, remaining);
            long skipped = in.skip(toSkip);
            remaining -= skipped;
            return skipped;
        }

        @Override
        public int available() throws IOException {
            return (int) Math.min(in.available(), remaining);
        }
    }
}
