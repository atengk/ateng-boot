package io.github.atengk.boot.sample.storage.config;

import io.github.atengk.boot.storage.driver.StorageDriver;
import io.github.atengk.boot.storage.exception.StorageException;
import io.github.atengk.boot.storage.exception.StorageResultCode;
import io.github.atengk.boot.storage.factory.StorageDriverFactory;
import io.github.atengk.boot.storage.model.PrefixCleanupResult;
import io.github.atengk.boot.storage.model.PresignedDownloadRequest;
import io.github.atengk.boot.storage.model.PresignedUploadRequest;
import io.github.atengk.boot.storage.model.PresignedUrl;
import io.github.atengk.boot.storage.model.StorageChunkPart;
import io.github.atengk.boot.storage.model.StorageCursorPage;
import io.github.atengk.boot.storage.model.StorageObject;
import io.github.atengk.boot.storage.model.StorageUploadRequest;
import io.github.atengk.boot.storage.properties.StorageProperties;
import io.github.atengk.boot.storage.properties.StorageSourceProperties;
import io.github.atengk.boot.storage.util.StorageHashUtil;
import io.github.atengk.boot.storage.util.StorageSecurityUtil;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 对象存储样例工程离线测试桩配置
 * <p>
 * 当且仅当非 local 环境（CI / 默认单测）时激活，提供基于内存的 Mock S3 存储驱动，
 * 保障 100% 离线自洽与全自洽单测运行，避免在未配置外部物理 S3/MinIO 时产生连接报错与健康探测失败。
 * 当激活 local Profile 时，本配置类自动失效，无缝让渡给真实 S3 自动装配。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-29
 */
@TestConfiguration
@Profile("!local")
public class SampleStorageTestS3Config {

    @Bean
    @Primary
    public StorageDriverFactory storageDriverFactory(StorageProperties properties) {
        String primary = properties.getPrimary();
        if (primary == null || primary.isBlank()) {
            primary = "default";
        }
        StorageDriverFactory factory = new StorageDriverFactory(primary);

        // 注册配置中的除 s3 外的其它驱动（如 default、backup）
        Map<String, StorageSourceProperties> sources = properties.getSources();
        if (sources != null && !sources.isEmpty()) {
            for (Map.Entry<String, StorageSourceProperties> entry : sources.entrySet()) {
                if (!"s3".equalsIgnoreCase(entry.getKey())) {
                    factory.registerDriver(entry.getKey(),
                            StorageDriverFactory.createDriver(entry.getKey(), entry.getValue(), properties.getMaxChunkSize()));
                }
            }
        }

        // 注册内存 Mock S3 驱动
        factory.registerDriver("s3", new MockS3StorageDriver());
        return factory;
    }

    /**
     * 离线内存模拟 S3 驱动实现（与 S3Driver 完整契约对称，支撑单套双模测试全量断言）
     */
    public static class MockS3StorageDriver implements StorageDriver {

        private final Map<String, byte[]> storage = new ConcurrentHashMap<>();
        private final Map<String, StorageObject> metadata = new ConcurrentHashMap<>();
        private final Map<String, Map<String, String>> tags = new ConcurrentHashMap<>();
        private final Map<String, Map<Integer, byte[]>> chunkSessions = new ConcurrentHashMap<>();

        @Override
        public StorageObject upload(String path, InputStream in, String contentType, long size) {
            return upload(StorageUploadRequest.builder()
                    .path(path)
                    .inputStream(in)
                    .contentType(contentType)
                    .size(size)
                    .build());
        }

        @Override
        public StorageObject upload(String path, InputStream in, String contentType, long size, Map<String, String> userMetadata, boolean publicRead) {
            return upload(StorageUploadRequest.builder()
                    .path(path)
                    .inputStream(in)
                    .contentType(contentType)
                    .size(size)
                    .userMetadata(userMetadata)
                    .publicRead(publicRead)
                    .build());
        }

        @Override
        public StorageObject upload(StorageUploadRequest request) {
            if (request == null) {
                throw new StorageException(StorageResultCode.UPLOAD_FAILED, "上传请求不能为空");
            }
            String cleanPath = StorageSecurityUtil.normalizePath(request.getPath());
            if (!request.isOverwrite() && storage.containsKey(cleanPath)) {
                throw new StorageException(StorageResultCode.STORAGE_OBJECT_ALREADY_EXISTS,
                        "目标存储对象已存在，禁止覆盖写入: " + cleanPath);
            }
            try {
                byte[] bytes = request.getInputStream().readAllBytes();
                storage.put(cleanPath, bytes);
                String etag = StorageHashUtil.md5Hex(new ByteArrayInputStream(bytes));
                StorageObject obj = StorageObject.builder()
                        .path(cleanPath)
                        .filename(cleanPath.contains("/") ? cleanPath.substring(cleanPath.lastIndexOf('/') + 1) : cleanPath)
                        .size((long) bytes.length)
                        .etag(etag)
                        .contentType(request.getContentType() != null && !request.getContentType().isBlank()
                                ? request.getContentType()
                                : StorageSecurityUtil.determineContentType(cleanPath))
                        .storageClass(request.getStorageClass() != null ? request.getStorageClass() : "STANDARD")
                        .serverSideEncryption(request.getServerSideEncryption() != null ? request.getServerSideEncryption() : "AES256")
                        .userMetadata(request.getUserMetadata() != null && !request.getUserMetadata().isEmpty()
                                ? new ConcurrentHashMap<>(request.getUserMetadata())
                                : Collections.emptyMap())
                        .lastModified(Instant.now())
                        .build();
                metadata.put(cleanPath, obj);
                if (request.getTags() != null && !request.getTags().isEmpty()) {
                    tags.put(cleanPath, new ConcurrentHashMap<>(request.getTags()));
                }
                return obj;
            } catch (StorageException e) {
                throw e;
            } catch (Exception e) {
                throw new StorageException(StorageResultCode.OPERATION_FAILED, "Mock 上传失败", e);
            }
        }

        @Override
        public String getUrl(String path) {
            return "http://localhost:9000/ateng-test/" + StorageSecurityUtil.normalizePath(path);
        }

        @Override
        public InputStream download(String path) {
            String cleanPath = StorageSecurityUtil.normalizePath(path);
            byte[] data = storage.get(cleanPath);
            if (data == null) {
                throw new StorageException(StorageResultCode.OBJECT_NOT_FOUND, "Mock 对象不存在: " + cleanPath);
            }
            return new ByteArrayInputStream(data);
        }

        @Override
        public InputStream download(String path, long startOffset, long length) {
            String cleanPath = StorageSecurityUtil.normalizePath(path);
            byte[] data = storage.get(cleanPath);
            if (data == null) {
                throw new StorageException(StorageResultCode.OBJECT_NOT_FOUND, "Mock 对象不存在: " + cleanPath);
            }
            int from = (int) Math.min(startOffset, data.length);
            int to = (int) Math.min(startOffset + length, data.length);
            byte[] slice = Arrays.copyOfRange(data, from, to);
            return new ByteArrayInputStream(slice);
        }

        @Override
        public StorageObject getMetadata(String path) {
            String cleanPath = StorageSecurityUtil.normalizePath(path);
            StorageObject obj = metadata.get(cleanPath);
            if (obj == null) {
                throw new StorageException(StorageResultCode.OBJECT_NOT_FOUND, "Mock 对象不存在: " + cleanPath);
            }
            return obj;
        }

        @Override
        public Map<String, String> getObjectTags(String path) {
            String cleanPath = StorageSecurityUtil.normalizePath(path);
            return tags.getOrDefault(cleanPath, Collections.emptyMap());
        }

        @Override
        public void setObjectTags(String path, Map<String, String> newTags) {
            String cleanPath = StorageSecurityUtil.normalizePath(path);
            tags.put(cleanPath, new ConcurrentHashMap<>(newTags != null ? newTags : Collections.emptyMap()));
        }

        @Override
        public void deleteObjectTags(String path) {
            String cleanPath = StorageSecurityUtil.normalizePath(path);
            tags.remove(cleanPath);
        }

        @Override
        public boolean exists(String path) {
            if (path == null || path.isBlank()) {
                return false;
            }
            return storage.containsKey(StorageSecurityUtil.normalizePath(path));
        }

        @Override
        public boolean delete(String path) {
            if (path == null || path.isBlank()) {
                return true;
            }
            String cleanPath = StorageSecurityUtil.normalizePath(path);
            storage.remove(cleanPath);
            metadata.remove(cleanPath);
            tags.remove(cleanPath);
            return true;
        }

        @Override
        public boolean deleteBatch(List<String> paths) {
            if (paths != null) {
                paths.forEach(this::delete);
            }
            return true;
        }

        @Override
        public boolean deletePrefix(String prefix) {
            String clean = StorageSecurityUtil.validatePrefixForDeletion(prefix);
            storage.keySet().removeIf(k -> k.startsWith(clean));
            metadata.keySet().removeIf(k -> k.startsWith(clean));
            tags.keySet().removeIf(k -> k.startsWith(clean));
            return true;
        }

        @Override
        public boolean copy(String sourcePath, String targetPath) {
            String cleanSource = StorageSecurityUtil.normalizePath(sourcePath);
            String cleanTarget = StorageSecurityUtil.normalizePath(targetPath);
            byte[] data = storage.get(cleanSource);
            if (data == null) {
                return false;
            }
            if (cleanSource.equals(cleanTarget)) {
                return true;
            }
            storage.put(cleanTarget, Arrays.copyOf(data, data.length));
            StorageObject srcMeta = metadata.get(cleanSource);
            if (srcMeta != null) {
                Map<String, String> copiedUserMeta = srcMeta.getUserMetadata() != null
                        ? new ConcurrentHashMap<>(srcMeta.getUserMetadata())
                        : Collections.emptyMap();
                metadata.put(cleanTarget, StorageObject.builder()
                        .path(cleanTarget)
                        .filename(cleanTarget.contains("/") ? cleanTarget.substring(cleanTarget.lastIndexOf('/') + 1) : cleanTarget)
                        .size(srcMeta.getSize())
                        .etag(srcMeta.getEtag())
                        .contentType(srcMeta.getContentType())
                        .storageClass(srcMeta.getStorageClass())
                        .serverSideEncryption(srcMeta.getServerSideEncryption())
                        .userMetadata(copiedUserMeta)
                        .lastModified(Instant.now())
                        .build());
            }
            Map<String, String> srcTags = tags.get(cleanSource);
            if (srcTags != null) {
                tags.put(cleanTarget, new ConcurrentHashMap<>(srcTags));
            }
            return true;
        }

        @Override
        public boolean move(String sourcePath, String targetPath) {
            String cleanSource = StorageSecurityUtil.normalizePath(sourcePath);
            String cleanTarget = StorageSecurityUtil.normalizePath(targetPath);
            if (!storage.containsKey(cleanSource)) {
                return false;
            }
            if (cleanSource.equals(cleanTarget)) {
                return true;
            }
            if (copy(cleanSource, cleanTarget)) {
                delete(cleanSource);
                return true;
            }
            return false;
        }

        @Override
        public List<StorageObject> list(String prefix, boolean recursive) {
            String cleanPrefix = (prefix != null && !prefix.isBlank()) ? StorageSecurityUtil.normalizePath(prefix) : "";
            return metadata.values().stream()
                    .filter(o -> cleanPrefix.isEmpty() || o.getPath().startsWith(cleanPrefix))
                    .sorted(Comparator.comparing(StorageObject::getPath))
                    .toList();
        }

        @Override
        public StorageCursorPage listCursor(String prefix, String continuationToken, int maxKeys, boolean recursive) {
            int limit = maxKeys > 0 ? Math.min(maxKeys, 1000) : 1000;
            String afterPath = (continuationToken != null && !continuationToken.isBlank())
                    ? new String(Base64.getUrlDecoder().decode(continuationToken.trim()), StandardCharsets.UTF_8)
                    : null;
            List<StorageObject> all = list(prefix, recursive);
            List<StorageObject> page = new ArrayList<>();
            boolean truncated = false;
            String lastPath = null;
            for (StorageObject item : all) {
                if (afterPath != null && item.getPath().compareTo(afterPath) <= 0) {
                    continue;
                }
                if (page.size() >= limit) {
                    truncated = true;
                    break;
                }
                page.add(item);
                lastPath = item.getPath();
            }
            String nextToken = (truncated && lastPath != null)
                    ? Base64.getUrlEncoder().withoutPadding().encodeToString(lastPath.getBytes(StandardCharsets.UTF_8))
                    : null;
            return StorageCursorPage.builder()
                    .objects(Collections.unmodifiableList(page))
                    .nextContinuationToken(nextToken)
                    .truncated(truncated)
                    .maxKeys(limit)
                    .build();
        }

        @Override
        public PrefixCleanupResult cleanExpiredObjects(
                String prefix, Duration maxAge, int batchSize, int maxDeletePerRun, boolean pruneEmptyDirectories, Instant now) {
            String safePrefix = StorageSecurityUtil.validateLifecyclePrefix(prefix);
            Instant effectiveNow = now != null ? now : Instant.now();
            Instant cutoff = effectiveNow.minus(maxAge);
            long scanned = 0;
            long expired = 0;
            long deleted = 0;
            boolean truncated = false;
            List<StorageObject> candidates = list(safePrefix, true);
            for (StorageObject obj : candidates) {
                scanned++;
                if (obj.getLastModified() != null && obj.getLastModified().isBefore(cutoff)) {
                    if (maxDeletePerRun > 0 && expired >= maxDeletePerRun) {
                        truncated = true;
                        break;
                    }
                    expired++;
                    if (delete(obj.getPath())) {
                        deleted++;
                    }
                }
            }
            return PrefixCleanupResult.builder()
                    .prefix(safePrefix)
                    .scannedCount(scanned)
                    .expiredCount(expired)
                    .deletedCount(deleted)
                    .failedCount(0L)
                    .prunedDirectoryCount(0L)
                    .truncated(truncated)
                    .elapsedMillis(1L)
                    .build();
        }

        @Override
        public PresignedUrl getPresignedUrl(PresignedDownloadRequest request) {
            String filename = request.getDownloadFilename();
            String cd = (filename != null && !filename.isBlank())
                    ? "attachment; filename=\"" + filename + "\""
                    : "attachment";
            String presigned = "http://localhost:9000/ateng-test/" + request.getPath() + "?response-content-disposition=" + cd;
            return PresignedUrl.builder()
                    .url(presigned)
                    .expiration(Instant.now().plus(request.getDuration()))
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
            Duration duration = (request.getDuration() != null && !request.getDuration().isNegative() && !request.getDuration().isZero())
                    ? request.getDuration()
                    : Duration.ofMinutes(15);

            Map<String, String> signedHeaders = new LinkedHashMap<>();
            if (request.getContentType() != null && !request.getContentType().isBlank()) {
                signedHeaders.put("Content-Type", request.getContentType().trim());
            }
            if (request.getHeaders() != null && !request.getHeaders().isEmpty()) {
                request.getHeaders().forEach((k, v) -> {
                    if (k != null && v != null) {
                        signedHeaders.put(k, v);
                    }
                });
            }

            String signedHeaderParam = request.getContentLength() != null ? "content-length%3Bhost" : "host";
            String presigned = "http://localhost:9000/ateng-test/" + cleanPath
                    + "?X-Amz-Algorithm=AWS4-HMAC-SHA256&X-Amz-SignedHeaders=" + signedHeaderParam
                    + "&X-Amz-Signature=mock-sig";
            return PresignedUrl.builder()
                    .url(presigned)
                    .expiration(Instant.now().plus(duration))
                    .httpMethod("PUT")
                    .headers(signedHeaders)
                    .build();
        }

        @Override
        public void ping() {
            // Mock 默认连通，保障 Actuator health 在 CI 环境下 100% 离线自洽为 UP
        }

        @Override
        public Map<String, Object> getDiagnostics() {
            return Map.of("type", "s3", "endpoint", "http://localhost:9000", "bucket", "ateng-test");
        }

        @Override
        public String initiateChunkedUpload(String path) {
            return initiateChunkedUpload(path, null, null, false);
        }

        @Override
        public String initiateChunkedUpload(String path, String contentType, Map<String, String> userMetadata, boolean publicRead) {
            StorageSecurityUtil.normalizePath(path);
            String uploadId = "mock-upload-id-" + System.nanoTime();
            chunkSessions.put(uploadId, new ConcurrentHashMap<>());
            return uploadId;
        }

        @Override
        public void uploadChunk(String uploadId, int chunkIndex, InputStream in, long size) {
            Map<Integer, byte[]> session = chunkSessions.get(uploadId);
            if (session == null) {
                throw new StorageException(StorageResultCode.STORAGE_CHUNK_EXPIRED, "Mock 分片会话不存在或已中止: " + uploadId);
            }
            try {
                session.put(chunkIndex, in.readAllBytes());
            } catch (Exception e) {
                throw new StorageException(StorageResultCode.UPLOAD_FAILED, "Mock 分片写入失败", e);
            }
        }

        @Override
        public List<StorageChunkPart> listUploadedChunks(String uploadId) {
            Map<Integer, byte[]> session = chunkSessions.get(uploadId);
            if (session == null) {
                throw new StorageException(StorageResultCode.STORAGE_CHUNK_EXPIRED, "Mock 分片会话不存在: " + uploadId);
            }
            Map<Integer, byte[]> sorted = new TreeMap<>(session);
            List<StorageChunkPart> result = new ArrayList<>(sorted.size());
            for (Map.Entry<Integer, byte[]> entry : sorted.entrySet()) {
                byte[] chunkBytes = entry.getValue();
                result.add(StorageChunkPart.builder()
                        .chunkIndex(entry.getKey())
                        .size((long) chunkBytes.length)
                        .etag(StorageHashUtil.md5Hex(new ByteArrayInputStream(chunkBytes)))
                        .lastModified(Instant.now())
                        .build());
            }
            return Collections.unmodifiableList(result);
        }

        @Override
        public StorageObject completeChunkedUpload(String uploadId, String targetPath, int totalChunks) {
            Map<Integer, byte[]> session = chunkSessions.remove(uploadId);
            if (session == null) {
                throw new StorageException(StorageResultCode.STORAGE_CHUNK_EXPIRED, "Mock 分片会话不存在: " + uploadId);
            }
            ByteArrayOutputStream merged = new ByteArrayOutputStream();
            for (int i = 1; i <= totalChunks; i++) {
                byte[] part = session.get(i);
                if (part == null) {
                    throw new StorageException(StorageResultCode.STORAGE_CHUNK_MISSING, "缺失分片: " + i);
                }
                merged.writeBytes(part);
            }
            byte[] all = merged.toByteArray();
            return upload(targetPath, new ByteArrayInputStream(all), StorageSecurityUtil.determineContentType(targetPath), all.length);
        }

        @Override
        public void abortChunkedUpload(String uploadId) {
            chunkSessions.remove(uploadId);
        }
    }
}
