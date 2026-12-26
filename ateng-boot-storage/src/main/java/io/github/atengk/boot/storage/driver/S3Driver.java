package io.github.atengk.boot.storage.driver;

import io.github.atengk.boot.core.util.BatchSliceUtil;
import io.github.atengk.boot.core.util.FileUtil;
import io.github.atengk.boot.storage.exception.StorageException;
import io.github.atengk.boot.storage.exception.StorageResultCode;
import io.github.atengk.boot.storage.model.PrefixCleanupResult;
import io.github.atengk.boot.storage.model.PresignedDownloadRequest;
import io.github.atengk.boot.storage.model.PresignedUploadRequest;
import io.github.atengk.boot.storage.model.PresignedUrl;
import io.github.atengk.boot.storage.model.StorageChunkPart;
import io.github.atengk.boot.storage.model.StorageCursorPage;
import io.github.atengk.boot.storage.model.StorageObject;
import io.github.atengk.boot.storage.model.StorageUploadRequest;
import io.github.atengk.boot.storage.properties.S3StorageProperties;
import io.github.atengk.boot.storage.util.S3ChunkTokenUtil;
import io.github.atengk.boot.storage.util.StorageSecurityUtil;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.util.unit.DataSize;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentials;
import software.amazon.awssdk.auth.credentials.AwsSessionCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.apache.ApacheHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.AbortMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CommonPrefix;
import software.amazon.awssdk.services.s3.model.CompleteMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CompleteMultipartUploadResponse;
import software.amazon.awssdk.services.s3.model.CompletedMultipartUpload;
import software.amazon.awssdk.services.s3.model.CompletedPart;
import software.amazon.awssdk.services.s3.model.CopyObjectRequest;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadResponse;
import software.amazon.awssdk.services.s3.model.Delete;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectTaggingRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectsRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectsResponse;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectTaggingRequest;
import software.amazon.awssdk.services.s3.model.GetObjectTaggingResponse;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.ListMultipartUploadsRequest;
import software.amazon.awssdk.services.s3.model.ListMultipartUploadsResponse;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.ListPartsRequest;
import software.amazon.awssdk.services.s3.model.ListPartsResponse;
import software.amazon.awssdk.services.s3.model.MultipartUpload;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.ObjectCannedACL;
import software.amazon.awssdk.services.s3.model.ObjectIdentifier;
import software.amazon.awssdk.services.s3.model.Part;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;
import software.amazon.awssdk.services.s3.model.PutObjectTaggingRequest;
import software.amazon.awssdk.services.s3.model.S3Error;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.S3Object;
import software.amazon.awssdk.services.s3.model.Tag;
import software.amazon.awssdk.services.s3.model.Tagging;
import software.amazon.awssdk.services.s3.model.UploadPartCopyRequest;
import software.amazon.awssdk.services.s3.model.UploadPartCopyResponse;
import software.amazon.awssdk.services.s3.model.UploadPartRequest;
import software.amazon.awssdk.services.s3.model.UploadPartResponse;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.PresignedGetObjectRequest;
import software.amazon.awssdk.services.s3.presigner.model.PresignedPutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.model.PresignedUploadPartRequest;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.UploadPartPresignRequest;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 标准 S3 兼容协议对象存储驱动实现
 * <p>
 * 支持自建 MinIO、RustFS、AWS S3、阿里云 OSS、腾讯云 COS、华为云 OBS 等 S3 兼容服务，具备以下工业级能力：
 * </p>
 * <ul>
 *     <li><b>连接池生命周期所有权隔离</b>：通过 {@code ownsClient} / {@code ownsPresigner} 区分自建与 Spring 注入 Bean，杜绝重复连接池与双重关闭；</li>
 *     <li><b>云原生生产配置全覆盖</b>：支持 STS 临时凭证（{@code sessionToken}）、SSE-KMS（{@code kmsKeyId}）、OSS/COS 兼容开关（{@code chunkedEncodingEnabled} / {@code checksumValidationEnabled}）、连接池空闲/TTL/Keep-Alive 及 {@link S3ClientCustomizer} / {@link S3PresignerCustomizer} 定制扩展；</li>
 *     <li><b>大对象安全传输</b>：双阶自适应流式上传（可配分片大小）、未知长分片超阈值溢写受管临时文件防 OOM、超 5GB 自动切换服务端 Multipart Copy、同路径 copy/move 防自删；</li>
 *     <li><b>海量列举与游标防死循环</b>：原生 {@link #listCursor} 真游标分页、全量 {@code maxListKeys} 护栏与全部分页循环停滞游标熔断；</li>
 *     <li><b>精准错误识别与转译</b>：{@code deleteBatch} 严查 {@code DeleteObjectsResponse.errors()}，细分 {@code NoSuchUpload -> 40022}、{@code EntityTooSmall -> 40013}、{@code 403 AccessDenied -> 40025}。</li>
 * </ul>
 *
 * @author Ateng
 * @since 2026-10-17
 */
@Slf4j
@Getter
public class S3Driver implements StorageDriver {

    /**
     * AWS S3 分片上传规范最小分片容量 (5MB = 5,242,880 字节)
     */
    public static final int MIN_MULTIPART_PART_SIZE = 5 * 1024 * 1024;

    /**
     * AWS S3 批量删除请求单批允许的最大对象键数量上限 (1000)
     */
    public static final int MAX_DELETE_BATCH_SIZE = 1000;

    /**
     * 默认触发服务端分片复制（Multipart Copy）的体积阈值 (5GB)
     */
    public static final long DEFAULT_MULTIPART_COPY_THRESHOLD_BYTES = DataSize.ofGigabytes(5).toBytes();

    /**
     * 默认服务端分片复制单分片跨度大小 (100MB)
     */
    public static final long DEFAULT_MULTIPART_COPY_PART_SIZE_BYTES = DataSize.ofMegabytes(100).toBytes();

    /**
     * 未知流长分片上传在堆内存中允许的最大缓冲阈值 (4MB)，超过后自动溢写受管临时文件避免大堆尖峰 OOM
     */
    private static final int CHUNK_MEMORY_SPILL_THRESHOLD_BYTES = 4 * 1024 * 1024;

    /**
     * 默认全量 list() 上限 (10000)
     */
    public static final int DEFAULT_MAX_LIST_KEYS = 10_000;

    private final S3Client s3Client;
    private final S3Presigner s3Presigner;
    private final boolean ownsClient;
    private final boolean ownsPresigner;
    private final String bucket;
    private final String domain;
    private final String secretKey;
    private final String endpoint;
    private final String presignEndpoint;
    private final boolean pathStyle;
    private final boolean autoCreateBucket;
    private final String defaultStorageClass;
    private final String defaultServerSideEncryption;
    private final String defaultKmsKeyId;
    private final long maxChunkSizeBytes;
    private final int multipartPartSizeBytes;
    private final long multipartCopyThresholdBytes;
    private final long multipartCopyPartSizeBytes;
    private final int maxListKeys;

    // ==========================================
    // 构造函数（全量保持向后兼容）
    // ==========================================

    public S3Driver(S3Client s3Client, String bucket) {
        this(s3Client, null, bucket, null, null, null, true);
    }

    public S3Driver(S3Client s3Client, S3Presigner s3Presigner, String bucket) {
        this(s3Client, s3Presigner, bucket, null, null, null, true);
    }

    public S3Driver(S3Client s3Client, S3Presigner s3Presigner, String bucket, String domain) {
        this(s3Client, s3Presigner, bucket, domain, null, null, true);
    }

    public S3Driver(S3Client s3Client, S3Presigner s3Presigner, String bucket, String domain, String secretKey) {
        this(s3Client, s3Presigner, bucket, domain, secretKey, null, true);
    }

    public S3Driver(S3Client s3Client, S3Presigner s3Presigner, String bucket, String domain, String secretKey, String endpoint, boolean pathStyle) {
        this(s3Client, s3Presigner, bucket, domain, secretKey, endpoint, pathStyle, false, null, null);
    }

    public S3Driver(S3Client s3Client, S3Presigner s3Presigner, String bucket, String domain, String secretKey,
                    String endpoint, boolean pathStyle, boolean autoCreateBucket,
                    String defaultStorageClass, String defaultServerSideEncryption) {
        this(s3Client, s3Presigner, bucket, domain, secretKey, endpoint, pathStyle, autoCreateBucket,
                defaultStorageClass, defaultServerSideEncryption, null);
    }

    public S3Driver(S3Client s3Client, S3Presigner s3Presigner, String bucket, String domain, String secretKey,
                    String endpoint, boolean pathStyle, boolean autoCreateBucket,
                    String defaultStorageClass, String defaultServerSideEncryption, DataSize maxChunkSize) {
        this(s3Client, s3Presigner, bucket, domain, secretKey, endpoint, null, pathStyle, autoCreateBucket,
                defaultStorageClass, defaultServerSideEncryption, maxChunkSize);
    }

    public S3Driver(S3Client s3Client, S3Presigner s3Presigner, String bucket, String domain, String secretKey,
                    String endpoint, String presignEndpoint, boolean pathStyle, boolean autoCreateBucket,
                    String defaultStorageClass, String defaultServerSideEncryption, DataSize maxChunkSize) {
        this(s3Client, s3Presigner, true, true, bucket, domain, secretKey, endpoint, presignEndpoint, pathStyle,
                autoCreateBucket, defaultStorageClass, defaultServerSideEncryption, null, maxChunkSize,
                null, null, null, DEFAULT_MAX_LIST_KEYS);
    }

    /**
     * 基于配置属性与客户端所有权标志构造 S3Driver（推荐用于自动装配与多源工厂）
     */
    public S3Driver(S3Client s3Client,
                    S3Presigner s3Presigner,
                    boolean ownsClient,
                    boolean ownsPresigner,
                    S3StorageProperties properties,
                    DataSize maxChunkSize,
                    int maxListKeys) {
        this(
                s3Client,
                s3Presigner,
                ownsClient,
                ownsPresigner,
                properties != null ? properties.getBucket() : null,
                properties != null ? properties.getDomain() : null,
                properties != null ? properties.getSecretKey() : null,
                properties != null ? properties.getEndpoint() : null,
                properties != null ? properties.getPresignEndpoint() : null,
                properties == null || properties.isPathStyle(),
                properties != null && properties.isAutoCreateBucket(),
                properties != null ? properties.getDefaultStorageClass() : null,
                properties != null ? properties.getDefaultServerSideEncryption() : null,
                properties != null ? properties.getKmsKeyId() : null,
                maxChunkSize,
                properties != null ? properties.getMultipartPartSize() : null,
                properties != null ? properties.getMultipartCopyThreshold() : null,
                properties != null ? properties.getMultipartCopyPartSize() : null,
                maxListKeys
        );
    }

    /**
     * 全参生产构造函数（含所有权隔离、KMS 密钥、自适应分片与 Multipart Copy 阈值治理）
     */
    public S3Driver(S3Client s3Client,
                    S3Presigner s3Presigner,
                    boolean ownsClient,
                    boolean ownsPresigner,
                    String bucket,
                    String domain,
                    String secretKey,
                    String endpoint,
                    String presignEndpoint,
                    boolean pathStyle,
                    boolean autoCreateBucket,
                    String defaultStorageClass,
                    String defaultServerSideEncryption,
                    String defaultKmsKeyId,
                    DataSize maxChunkSize,
                    DataSize multipartPartSize,
                    DataSize multipartCopyThreshold,
                    DataSize multipartCopyPartSize,
                    int maxListKeys) {
        if (s3Client == null) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "S3Client 不能为空");
        }
        if (bucket == null || bucket.isBlank()) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "S3 存储桶名称 bucket 不能为空");
        }
        this.s3Client = s3Client;
        this.s3Presigner = s3Presigner;
        this.ownsClient = ownsClient;
        this.ownsPresigner = ownsPresigner;
        this.bucket = bucket.trim();
        this.domain = domain;
        this.secretKey = (secretKey != null && !secretKey.isBlank())
                ? secretKey.trim()
                : StorageSecurityUtil.generateRandomSecretKey();
        this.endpoint = (endpoint != null && !endpoint.isBlank()) ? endpoint.trim() : null;
        this.presignEndpoint = (presignEndpoint != null && !presignEndpoint.isBlank()) ? presignEndpoint.trim() : null;
        this.pathStyle = pathStyle;
        this.autoCreateBucket = autoCreateBucket;
        this.defaultStorageClass = normalizeOptional(defaultStorageClass);
        this.defaultServerSideEncryption = normalizeOptional(defaultServerSideEncryption);
        this.defaultKmsKeyId = normalizeOptional(defaultKmsKeyId);
        this.maxChunkSizeBytes = StorageSecurityUtil.resolveMaxChunkSizeBytes(maxChunkSize);
        long resolvedPartSize = (multipartPartSize != null && multipartPartSize.toBytes() >= MIN_MULTIPART_PART_SIZE)
                ? Math.min(multipartPartSize.toBytes(), Integer.MAX_VALUE / 2L)
                : MIN_MULTIPART_PART_SIZE;
        this.multipartPartSizeBytes = (int) resolvedPartSize;
        this.multipartCopyThresholdBytes = (multipartCopyThreshold != null && multipartCopyThreshold.toBytes() >= MIN_MULTIPART_PART_SIZE)
                ? multipartCopyThreshold.toBytes()
                : DEFAULT_MULTIPART_COPY_THRESHOLD_BYTES;
        this.multipartCopyPartSizeBytes = (multipartCopyPartSize != null && multipartCopyPartSize.toBytes() >= MIN_MULTIPART_PART_SIZE)
                ? multipartCopyPartSize.toBytes()
                : DEFAULT_MULTIPART_COPY_PART_SIZE_BYTES;
        this.maxListKeys = maxListKeys;
    }

    // ==========================================
    // 客户端静态工厂与 Customizer 扩展
    // ==========================================

    /**
     * 根据 S3StorageProperties 构建 S3Client 实例
     */
    public static S3Client createS3Client(S3StorageProperties properties) {
        return createS3Client(properties, Collections.emptyList());
    }

    /**
     * 根据 S3StorageProperties 与可选 {@link S3ClientCustomizer} 列表构建生产级 S3Client 实例
     */
    public static S3Client createS3Client(S3StorageProperties properties, List<S3ClientCustomizer> customizers) {
        if (properties == null) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "S3 配置属性不能为空");
        }
        S3ClientBuilder builder = S3Client.builder();
        if (properties.getRegion() != null && !properties.getRegion().isBlank()) {
            builder.region(Region.of(properties.getRegion().trim()));
        }
        if (properties.getEndpoint() != null && !properties.getEndpoint().isBlank()) {
            builder.endpointOverride(parseHttpEndpoint(properties.getEndpoint(), "endpoint"));
        }
        AwsCredentials credentials = buildCredentials(properties);
        if (credentials != null) {
            builder.credentialsProvider(StaticCredentialsProvider.create(credentials));
        }

        S3Configuration.Builder s3ConfigBuilder = S3Configuration.builder()
                .pathStyleAccessEnabled(properties.isPathStyle());
        if (properties.getChunkedEncodingEnabled() != null) {
            s3ConfigBuilder.chunkedEncodingEnabled(properties.getChunkedEncodingEnabled());
        }
        if (properties.getChecksumValidationEnabled() != null) {
            s3ConfigBuilder.checksumValidationEnabled(properties.getChecksumValidationEnabled());
        }
        builder.serviceConfiguration(s3ConfigBuilder.build());

        // 装配生产级 ApacheHttpClient 传输层与连接池全周期超时治理
        ApacheHttpClient.Builder httpClientBuilder = ApacheHttpClient.builder()
                .tcpKeepAlive(properties.isTcpKeepAlive());
        if (properties.getConnectTimeout() != null) {
            httpClientBuilder.connectionTimeout(properties.getConnectTimeout());
        }
        if (properties.getSocketTimeout() != null) {
            httpClientBuilder.socketTimeout(properties.getSocketTimeout());
        }
        if (properties.getConnectionAcquisitionTimeout() != null) {
            httpClientBuilder.connectionAcquisitionTimeout(properties.getConnectionAcquisitionTimeout());
        }
        if (properties.getConnectionMaxIdleTime() != null) {
            httpClientBuilder.connectionMaxIdleTime(properties.getConnectionMaxIdleTime());
        }
        if (properties.getConnectionTimeToLive() != null) {
            httpClientBuilder.connectionTimeToLive(properties.getConnectionTimeToLive());
        }
        if (properties.getMaxConnections() > 0) {
            httpClientBuilder.maxConnections(properties.getMaxConnections());
        }
        builder.httpClientBuilder(httpClientBuilder);

        if (properties.getApiCallTimeout() != null) {
            builder.overrideConfiguration(conf -> conf.apiCallTimeout(properties.getApiCallTimeout())
                    .apiCallAttemptTimeout(properties.getSocketTimeout()));
        }

        if (customizers != null && !customizers.isEmpty()) {
            for (S3ClientCustomizer customizer : customizers) {
                if (customizer != null) {
                    customizer.customize(builder, properties);
                }
            }
        }

        return builder.build();
    }

    /**
     * 根据 S3StorageProperties 构建 S3Presigner 实例
     */
    public static S3Presigner createS3Presigner(S3StorageProperties properties) {
        return createS3Presigner(properties, Collections.emptyList());
    }

    /**
     * 根据 S3StorageProperties 与可选 {@link S3PresignerCustomizer} 列表构建 S3Presigner 实例
     */
    public static S3Presigner createS3Presigner(S3StorageProperties properties, List<S3PresignerCustomizer> customizers) {
        if (properties == null) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "S3 配置属性不能为空");
        }
        S3Presigner.Builder builder = S3Presigner.builder();
        if (properties.getRegion() != null && !properties.getRegion().isBlank()) {
            builder.region(Region.of(properties.getRegion().trim()));
        }
        if (properties.getPresignEndpoint() != null && !properties.getPresignEndpoint().isBlank()) {
            builder.endpointOverride(parseHttpEndpoint(properties.getPresignEndpoint(), "presignEndpoint"));
        } else if (properties.getEndpoint() != null && !properties.getEndpoint().isBlank()) {
            builder.endpointOverride(parseHttpEndpoint(properties.getEndpoint(), "endpoint"));
        }
        AwsCredentials credentials = buildCredentials(properties);
        if (credentials != null) {
            builder.credentialsProvider(StaticCredentialsProvider.create(credentials));
        }
        S3Configuration.Builder s3ConfigBuilder = S3Configuration.builder()
                .pathStyleAccessEnabled(properties.isPathStyle());
        if (properties.getChunkedEncodingEnabled() != null) {
            s3ConfigBuilder.chunkedEncodingEnabled(properties.getChunkedEncodingEnabled());
        }
        if (properties.getChecksumValidationEnabled() != null) {
            s3ConfigBuilder.checksumValidationEnabled(properties.getChecksumValidationEnabled());
        }
        builder.serviceConfiguration(s3ConfigBuilder.build());

        if (customizers != null && !customizers.isEmpty()) {
            for (S3PresignerCustomizer customizer : customizers) {
                if (customizer != null) {
                    customizer.customize(builder, properties);
                }
            }
        }
        return builder.build();
    }

    private static AwsCredentials buildCredentials(S3StorageProperties properties) {
        if (properties.getAccessKey() == null || properties.getAccessKey().isBlank()) {
            return null;
        }
        String accessKey = properties.getAccessKey().trim();
        String secret = properties.getSecretKey() != null ? properties.getSecretKey() : "";
        if (properties.getSessionToken() != null && !properties.getSessionToken().isBlank()) {
            return AwsSessionCredentials.create(accessKey, secret, properties.getSessionToken().trim());
        }
        return AwsBasicCredentials.create(accessKey, secret);
    }

    private static URI parseHttpEndpoint(String rawEndpoint, String fieldName) {
        String trimmed = rawEndpoint.trim();
        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (IllegalArgumentException e) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED,
                    "非法的 S3 " + fieldName + " 地址: " + trimmed, e);
        }
        String scheme = uri.getScheme();
        String host = uri.getHost();
        if (scheme == null
                || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))
                || host == null || host.isBlank()) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED,
                    "S3 " + fieldName + " 必须是合法的 http/https 绝对 URI（含主机名）: " + trimmed);
        }
        return uri;
    }

    // ==========================================
    // 上传与双阶自适应流式上传（含对象级控制与单 RTT 标签）
    // ==========================================

    @Override
    public StorageObject upload(String path, InputStream in, String contentType, long size) {
        return upload(path, in, contentType, size, null, false);
    }

    @Override
    public StorageObject upload(String path, InputStream in, String contentType, long size, Map<String, String> userMetadata) {
        return upload(path, in, contentType, size, userMetadata, false);
    }

    @Override
    public StorageObject upload(String path, InputStream in, String contentType, long size, Map<String, String> userMetadata, boolean publicRead) {
        return uploadInternal(StorageUploadRequest.builder()
                .path(path)
                .inputStream(in)
                .contentType(contentType)
                .size(size)
                .userMetadata(userMetadata)
                .publicRead(publicRead)
                .overwrite(true)
                .build());
    }

    @Override
    public StorageObject uploadIfAbsent(String path, InputStream in, String contentType, long size, Map<String, String> userMetadata, boolean publicRead) {
        return uploadInternal(StorageUploadRequest.builder()
                .path(path)
                .inputStream(in)
                .contentType(contentType)
                .size(size)
                .userMetadata(userMetadata)
                .publicRead(publicRead)
                .overwrite(false)
                .build());
    }

    @Override
    public StorageObject upload(StorageUploadRequest request) {
        if (request == null) {
            throw new StorageException(StorageResultCode.UPLOAD_FAILED, "上传请求对象不能为空");
        }
        return uploadInternal(request);
    }

    private StorageObject uploadInternal(StorageUploadRequest request) {
        if (request.getInputStream() == null) {
            throw new StorageException(StorageResultCode.UPLOAD_FAILED, "上传对象输入流不能为空");
        }
        String cleanPath = StorageSecurityUtil.normalizePath(request.getPath());
        boolean overwrite = request.isOverwrite();
        if (!overwrite && exists(cleanPath)) {
            throw new StorageException(StorageResultCode.STORAGE_OBJECT_ALREADY_EXISTS, "目标存储对象已存在，禁止覆盖写入: " + cleanPath);
        }

        String finalContentType = (request.getContentType() != null && !request.getContentType().isBlank())
                ? request.getContentType().trim()
                : StorageSecurityUtil.determineContentType(cleanPath);
        String effectiveStorageClass = resolveOptional(request.getStorageClass(), this.defaultStorageClass);
        String effectiveSse = resolveOptional(request.getServerSideEncryption(), this.defaultServerSideEncryption);
        String effectiveKmsKeyId = resolveOptional(request.getKmsKeyId(), this.defaultKmsKeyId);
        String effectiveCacheControl = normalizeOptional(request.getCacheControl());
        String effectiveDisposition = normalizeOptional(request.getContentDisposition());
        Map<String, String> userMetadata = request.getUserMetadata();
        Map<String, String> tags = request.getTags();
        long size = request.getSize();

        if (size >= 0) {
            try {
                RequestBody requestBody = (size == 0)
                        ? RequestBody.empty()
                        : RequestBody.fromInputStream(request.getInputStream(), size);
                PutObjectRequest putRequest = buildPutObjectRequest(
                        cleanPath, finalContentType, userMetadata, request.isPublicRead(), overwrite,
                        effectiveStorageClass, effectiveSse, effectiveKmsKeyId,
                        effectiveCacheControl, effectiveDisposition, tags);
                PutObjectResponse response = this.s3Client.putObject(putRequest, requestBody);
                String etag = stripQuotes(response.eTag());

                return StorageObject.builder()
                        .path(cleanPath)
                        .filename(FileUtil.cleanFilename(cleanPath))
                        .size(size)
                        .contentType(finalContentType)
                        .etag(etag)
                        .userMetadata(userMetadata != null && !userMetadata.isEmpty() ? Map.copyOf(userMetadata) : Collections.emptyMap())
                        .storageClass(effectiveStorageClass)
                        .serverSideEncryption(effectiveSse)
                        .lastModified(Instant.now())
                        .build();
            } catch (Exception e) {
                throw translateException(e, cleanPath, "上传对象到 S3 失败");
            }
        }
        return uploadAdaptiveStream(cleanPath, request.getInputStream(), finalContentType, userMetadata,
                request.isPublicRead(), overwrite, effectiveStorageClass, effectiveSse, effectiveKmsKeyId,
                effectiveCacheControl, effectiveDisposition, tags);
    }

    /**
     * 未知长度流双阶自适应流式上传（按 multipartPartSizeBytes 恒定单缓冲防 OOM）
     */
    private StorageObject uploadAdaptiveStream(String cleanPath,
                                               InputStream in,
                                               String finalContentType,
                                               Map<String, String> userMetadata,
                                               boolean publicRead,
                                               boolean overwrite,
                                               String storageClass,
                                               String sse,
                                               String kmsKeyId,
                                               String cacheControl,
                                               String contentDisposition,
                                               Map<String, String> tags) {
        int partSize = this.multipartPartSizeBytes;
        byte[] firstBuffer = new byte[partSize];
        int firstRead;
        try {
            firstRead = in.readNBytes(firstBuffer, 0, partSize);
        } catch (IOException e) {
            throw new StorageException(StorageResultCode.UPLOAD_FAILED, "读取待上传流失败: " + cleanPath, e);
        }

        if (firstRead < partSize) {
            return putSingleObject(cleanPath, firstBuffer, firstRead, finalContentType, userMetadata, publicRead, overwrite,
                    storageClass, sse, kmsKeyId, cacheControl, contentDisposition, tags);
        }

        int nextByte;
        try {
            nextByte = in.read();
        } catch (IOException e) {
            throw new StorageException(StorageResultCode.UPLOAD_FAILED, "探查上传流结束标识失败: " + cleanPath, e);
        }
        if (nextByte == -1) {
            return putSingleObject(cleanPath, firstBuffer, firstRead, finalContentType, userMetadata, publicRead, overwrite,
                    storageClass, sse, kmsKeyId, cacheControl, contentDisposition, tags);
        }

        String uploadId = null;
        try {
            CreateMultipartUploadRequest.Builder createBuilder = CreateMultipartUploadRequest.builder()
                    .bucket(this.bucket)
                    .key(cleanPath)
                    .contentType(finalContentType);
            if (publicRead) {
                createBuilder.acl(ObjectCannedACL.PUBLIC_READ);
            }
            if (userMetadata != null && !userMetadata.isEmpty()) {
                createBuilder.metadata(userMetadata);
            }
            if (storageClass != null) {
                createBuilder.storageClass(storageClass);
            }
            if (sse != null) {
                createBuilder.serverSideEncryption(sse);
            }
            if (kmsKeyId != null) {
                createBuilder.ssekmsKeyId(kmsKeyId);
            }
            if (cacheControl != null) {
                createBuilder.cacheControl(cacheControl);
            }
            if (contentDisposition != null) {
                createBuilder.contentDisposition(contentDisposition);
            }
            if (tags != null && !tags.isEmpty()) {
                createBuilder.tagging(buildSdkTagging(tags));
            }
            CreateMultipartUploadResponse createResponse = this.s3Client.createMultipartUpload(createBuilder.build());
            uploadId = createResponse.uploadId();

            List<CompletedPart> completedParts = new ArrayList<>();
            long totalSize = 0;

            completedParts.add(uploadPartChunk(uploadId, cleanPath, 1, firstBuffer, partSize));
            totalSize += partSize;

            int partNumber = 2;
            byte[] buffer = firstBuffer;
            while (nextByte != -1) {
                buffer[0] = (byte) nextByte;
                int additionalRead = in.readNBytes(buffer, 1, partSize - 1);
                int currentPartLength = 1 + additionalRead;

                if (currentPartLength < partSize) {
                    completedParts.add(uploadPartChunk(uploadId, cleanPath, partNumber, buffer, currentPartLength));
                    totalSize += currentPartLength;
                    break;
                }

                nextByte = in.read();
                if (nextByte == -1) {
                    completedParts.add(uploadPartChunk(uploadId, cleanPath, partNumber, buffer, partSize));
                    totalSize += partSize;
                    break;
                }

                completedParts.add(uploadPartChunk(uploadId, cleanPath, partNumber, buffer, partSize));
                totalSize += partSize;
                partNumber++;
            }

            CompleteMultipartUploadRequest.Builder completeBuilder = CompleteMultipartUploadRequest.builder()
                    .bucket(this.bucket)
                    .key(cleanPath)
                    .uploadId(uploadId)
                    .multipartUpload(CompletedMultipartUpload.builder().parts(completedParts).build());
            if (!overwrite) {
                completeBuilder.overrideConfiguration(c -> c.putHeader("If-None-Match", "*"));
            }
            CompleteMultipartUploadResponse completeResponse = this.s3Client.completeMultipartUpload(completeBuilder.build());
            String etag = stripQuotes(completeResponse.eTag());

            return StorageObject.builder()
                    .path(cleanPath)
                    .filename(FileUtil.cleanFilename(cleanPath))
                    .size(totalSize)
                    .contentType(finalContentType)
                    .etag(etag)
                    .userMetadata(userMetadata != null && !userMetadata.isEmpty() ? Map.copyOf(userMetadata) : Collections.emptyMap())
                    .storageClass(storageClass)
                    .serverSideEncryption(sse)
                    .lastModified(Instant.now())
                    .build();
        } catch (Exception e) {
            if (uploadId != null) {
                abortMultipartUploadQuietly(cleanPath, uploadId);
            }
            throw translateException(e, cleanPath, "自适应分片流式上传到 S3 失败");
        }
    }

    private StorageObject putSingleObject(String cleanPath,
                                          byte[] buffer,
                                          int length,
                                          String finalContentType,
                                          Map<String, String> userMetadata,
                                          boolean publicRead,
                                          boolean overwrite,
                                          String storageClass,
                                          String sse,
                                          String kmsKeyId,
                                          String cacheControl,
                                          String contentDisposition,
                                          Map<String, String> tags) {
        try {
            PutObjectRequest putRequest = buildPutObjectRequest(
                    cleanPath, finalContentType, userMetadata, publicRead, overwrite,
                    storageClass, sse, kmsKeyId, cacheControl, contentDisposition, tags);
            RequestBody requestBody = (length == 0)
                    ? RequestBody.empty()
                    : RequestBody.fromRemainingByteBuffer(ByteBuffer.wrap(buffer, 0, length));
            PutObjectResponse response = this.s3Client.putObject(putRequest, requestBody);
            String etag = stripQuotes(response.eTag());

            return StorageObject.builder()
                    .path(cleanPath)
                    .filename(FileUtil.cleanFilename(cleanPath))
                    .size((long) length)
                    .contentType(finalContentType)
                    .etag(etag)
                    .userMetadata(userMetadata != null && !userMetadata.isEmpty() ? Map.copyOf(userMetadata) : Collections.emptyMap())
                    .storageClass(storageClass)
                    .serverSideEncryption(sse)
                    .lastModified(Instant.now())
                    .build();
        } catch (Exception e) {
            throw translateException(e, cleanPath, "上传对象到 S3 失败");
        }
    }

    private PutObjectRequest buildPutObjectRequest(String cleanPath,
                                                   String finalContentType,
                                                   Map<String, String> userMetadata,
                                                   boolean publicRead,
                                                   boolean overwrite,
                                                   String storageClass,
                                                   String sse,
                                                   String kmsKeyId,
                                                   String cacheControl,
                                                   String contentDisposition,
                                                   Map<String, String> tags) {
        PutObjectRequest.Builder builder = PutObjectRequest.builder()
                .bucket(this.bucket)
                .key(cleanPath)
                .contentType(finalContentType);
        if (publicRead) {
            builder.acl(ObjectCannedACL.PUBLIC_READ);
        }
        if (userMetadata != null && !userMetadata.isEmpty()) {
            builder.metadata(userMetadata);
        }
        if (storageClass != null) {
            builder.storageClass(storageClass);
        }
        if (sse != null) {
            builder.serverSideEncryption(sse);
        }
        if (kmsKeyId != null) {
            builder.ssekmsKeyId(kmsKeyId);
        }
        if (cacheControl != null) {
            builder.cacheControl(cacheControl);
        }
        if (contentDisposition != null) {
            builder.contentDisposition(contentDisposition);
        }
        if (tags != null && !tags.isEmpty()) {
            builder.tagging(buildSdkTagging(tags));
        }
        if (!overwrite) {
            builder.overrideConfiguration(c -> c.putHeader("If-None-Match", "*"));
        }
        return builder.build();
    }

    private Tagging buildSdkTagging(Map<String, String> tags) {
        List<Tag> tagList = tags.entrySet().stream()
                .filter(entry -> entry.getKey() != null && !entry.getKey().isBlank())
                .map(entry -> Tag.builder()
                        .key(entry.getKey())
                        .value(entry.getValue() != null ? entry.getValue() : "")
                        .build())
                .toList();
        return Tagging.builder().tagSet(tagList).build();
    }

    private CompletedPart uploadPartChunk(String uploadId, String key, int partNumber, byte[] buffer, int length) {
        UploadPartRequest partRequest = UploadPartRequest.builder()
                .bucket(this.bucket)
                .key(key)
                .uploadId(uploadId)
                .partNumber(partNumber)
                .contentLength((long) length)
                .build();
        UploadPartResponse partResp = this.s3Client.uploadPart(
                partRequest,
                RequestBody.fromRemainingByteBuffer(ByteBuffer.wrap(buffer, 0, length))
        );
        return CompletedPart.builder().partNumber(partNumber).eTag(partResp.eTag()).build();
    }

    // ==========================================
    // 外链、下载、元数据与对象标签
    // ==========================================

    @Override
    public String getUrl(String path) {
        String cleanPath = StorageSecurityUtil.normalizePath(path);
        if (domain != null && !domain.isBlank()) {
            return StorageSecurityUtil.formatDomainUrl(this.domain, cleanPath);
        }
        String encodedPath = StorageSecurityUtil.encodeUrlPath(cleanPath);
        if (endpoint != null && !endpoint.isBlank()) {
            String cleanEndpoint = endpoint.endsWith("/") ? endpoint.substring(0, endpoint.length() - 1) : endpoint;
            if (pathStyle) {
                return cleanEndpoint + "/" + bucket + "/" + encodedPath;
            }
            try {
                URI uri = URI.create(cleanEndpoint);
                String scheme = uri.getScheme() != null ? uri.getScheme() : "https";
                String host = uri.getHost() != null ? uri.getHost() : cleanEndpoint;
                int port = uri.getPort();
                String portPart = port > 0 ? ":" + port : "";
                return scheme + "://" + bucket + "." + host + portPart + "/" + encodedPath;
            } catch (Exception e) {
                return cleanEndpoint + "/" + bucket + "/" + encodedPath;
            }
        }
        return "https://" + bucket + ".s3.amazonaws.com/" + encodedPath;
    }

    @Override
    public InputStream download(String path) {
        String cleanPath = StorageSecurityUtil.normalizePath(path);
        try {
            GetObjectRequest getRequest = GetObjectRequest.builder()
                    .bucket(this.bucket)
                    .key(cleanPath)
                    .build();
            return this.s3Client.getObject(getRequest);
        } catch (Exception e) {
            throw translateException(e, cleanPath, "从 S3 下载对象失败");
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
        // 防范 startOffset + length - 1 发生 long 整数上溢
        long endOffset = (length - 1 > Long.MAX_VALUE - startOffset)
                ? Long.MAX_VALUE
                : (startOffset + length - 1);
        String rangeHeader = "bytes=" + startOffset + "-" + endOffset;
        try {
            GetObjectRequest getRequest = GetObjectRequest.builder()
                    .bucket(this.bucket)
                    .key(cleanPath)
                    .range(rangeHeader)
                    .build();
            return this.s3Client.getObject(getRequest);
        } catch (Exception e) {
            throw translateException(e, cleanPath, "从 S3 分段读取字节范围失败: " + rangeHeader);
        }
    }

    @Override
    public StorageObject getMetadata(String path) {
        String cleanPath = StorageSecurityUtil.normalizePath(path);
        try {
            HeadObjectRequest headRequest = HeadObjectRequest.builder()
                    .bucket(this.bucket)
                    .key(cleanPath)
                    .build();
            HeadObjectResponse response = this.s3Client.headObject(headRequest);
            String contentType = (response.contentType() != null && !response.contentType().isBlank())
                    ? response.contentType()
                    : StorageSecurityUtil.determineContentType(cleanPath);
            String etag = stripQuotes(response.eTag());
            Map<String, String> userMeta = (response.metadata() != null && !response.metadata().isEmpty())
                    ? Map.copyOf(response.metadata())
                    : Collections.emptyMap();
            String storageClass = response.storageClassAsString();
            String serverSideEncryption = response.serverSideEncryptionAsString();

            return StorageObject.builder()
                    .path(cleanPath)
                    .filename(FileUtil.cleanFilename(cleanPath))
                    .size(response.contentLength())
                    .contentType(contentType)
                    .etag(etag)
                    .userMetadata(userMeta)
                    .storageClass(storageClass)
                    .serverSideEncryption(serverSideEncryption)
                    .lastModified(response.lastModified())
                    .build();
        } catch (Exception e) {
            throw translateException(e, cleanPath, "获取 S3 对象元数据失败");
        }
    }

    @Override
    public Map<String, String> getObjectTags(String path) {
        if (path == null || path.isBlank()) {
            throw new StorageException(StorageResultCode.INVALID_PATH, "存储路径不能为空");
        }
        String cleanPath = StorageSecurityUtil.normalizePath(path);
        try {
            GetObjectTaggingRequest request = GetObjectTaggingRequest.builder()
                    .bucket(this.bucket)
                    .key(cleanPath)
                    .build();
            GetObjectTaggingResponse response = this.s3Client.getObjectTagging(request);
            if (response.hasTagSet() && response.tagSet() != null && !response.tagSet().isEmpty()) {
                Map<String, String> map = new LinkedHashMap<>();
                for (Tag tag : response.tagSet()) {
                    map.put(tag.key(), tag.value());
                }
                return Collections.unmodifiableMap(map);
            }
            return Collections.emptyMap();
        } catch (NoSuchKeyException e) {
            throw new StorageException(StorageResultCode.OBJECT_NOT_FOUND, "存储对象不存在: " + cleanPath, e);
        } catch (Exception e) {
            throw translateException(e, cleanPath, "获取 S3 对象标签失败");
        }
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
        try {
            PutObjectTaggingRequest request = PutObjectTaggingRequest.builder()
                    .bucket(this.bucket)
                    .key(cleanPath)
                    .tagging(buildSdkTagging(tags))
                    .build();
            this.s3Client.putObjectTagging(request);
        } catch (NoSuchKeyException e) {
            throw new StorageException(StorageResultCode.OBJECT_NOT_FOUND, "存储对象不存在: " + cleanPath, e);
        } catch (Exception e) {
            throw translateException(e, cleanPath, "设置 S3 对象标签失败");
        }
    }

    @Override
    public void deleteObjectTags(String path) {
        if (path == null || path.isBlank()) {
            throw new StorageException(StorageResultCode.INVALID_PATH, "存储路径不能为空");
        }
        String cleanPath = StorageSecurityUtil.normalizePath(path);
        try {
            DeleteObjectTaggingRequest request = DeleteObjectTaggingRequest.builder()
                    .bucket(this.bucket)
                    .key(cleanPath)
                    .build();
            this.s3Client.deleteObjectTagging(request);
        } catch (NoSuchKeyException e) {
            // 天然幂等
        } catch (S3Exception e) {
            if (e.statusCode() == 404 || isNotFoundCode(e)) {
                return;
            }
            throw translateException(e, cleanPath, "删除 S3 对象标签失败");
        } catch (Exception e) {
            throw translateException(e, cleanPath, "删除 S3 对象标签失败");
        }
    }

    // ==========================================
    // 健康探测、诊断与删除（严查 deleteBatch errors）
    // ==========================================

    @Override
    public void ping() throws Exception {
        try {
            HeadBucketRequest headRequest = HeadBucketRequest.builder()
                    .bucket(this.bucket)
                    .build();
            this.s3Client.headBucket(headRequest);
        } catch (NoSuchBucketException e) {
            if (this.autoCreateBucket) {
                log.info("S3 存储桶不存在，触发自愈自动创建 Bucket: bucket={}", this.bucket);
                createBucketSilently();
                return;
            }
            throw new StorageException(StorageResultCode.STORAGE_HEALTH_CHECK_FAILED,
                    "S3 存储桶不存在: bucket=" + this.bucket + " (可通过 ateng.boot.storage.s3.auto-create-bucket=true 开启自动建桶)", e);
        } catch (S3Exception e) {
            if (e.statusCode() == 404 && this.autoCreateBucket) {
                log.info("S3 存储桶返回 404 不存在，触发自愈自动创建 Bucket: bucket={}", this.bucket);
                createBucketSilently();
                return;
            }
            String diag = buildS3ExceptionDiagnostics(e);
            throw new StorageException(StorageResultCode.STORAGE_HEALTH_CHECK_FAILED, diag, e);
        } catch (Exception e) {
            throw new StorageException(StorageResultCode.STORAGE_HEALTH_CHECK_FAILED,
                    "S3 存储服务连通性探测失败: bucket=" + this.bucket + ", cause=" + e.getMessage(), e);
        }
    }

    private void createBucketSilently() {
        try {
            CreateBucketRequest createRequest = CreateBucketRequest.builder()
                    .bucket(this.bucket)
                    .build();
            this.s3Client.createBucket(createRequest);
            log.info("S3 存储桶自愈创建成功: bucket={}", this.bucket);
        } catch (Exception e) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED,
                    "S3 存储桶自愈创建失败: bucket=" + this.bucket + ", cause=" + e.getMessage(), e);
        }
    }

    private String buildS3ExceptionDiagnostics(S3Exception e) {
        int statusCode = e.statusCode();
        String awsMsg = e.awsErrorDetails() != null ? e.awsErrorDetails().errorMessage() : e.getMessage();
        String errorCode = e.awsErrorDetails() != null ? e.awsErrorDetails().errorCode() : "UNKNOWN";
        if (statusCode == 403 || "AccessDenied".equalsIgnoreCase(errorCode)) {
            return "S3 访问被拒绝 (403 AccessDenied): 凭据可能无效或对 Bucket [" + this.bucket + "] 缺乏访问权限";
        }
        if (statusCode == 404 || "NoSuchBucket".equalsIgnoreCase(errorCode)) {
            return "S3 存储桶不存在 (404 NoSuchBucket): bucket=" + this.bucket + " (可开启 auto-create-bucket=true 自愈建桶)";
        }
        return "S3 服务端返回异常 [HTTP " + statusCode + ", " + errorCode + "]: " + awsMsg;
    }

    @Override
    public Map<String, Object> getDiagnostics() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("type", "s3");
        map.put("bucket", this.bucket);
        map.put("pathStyle", this.pathStyle);
        map.put("autoCreateBucket", this.autoCreateBucket);
        if (this.endpoint != null && !this.endpoint.isBlank()) {
            map.put("endpoint", this.endpoint);
        }
        if (hasPresignEndpoint()) {
            map.put("presignEndpoint", this.presignEndpoint);
        }
        if (this.domain != null && !this.domain.isBlank()) {
            map.put("domain", this.domain);
        }
        if (this.defaultStorageClass != null) {
            map.put("defaultStorageClass", this.defaultStorageClass);
        }
        if (this.defaultServerSideEncryption != null) {
            map.put("defaultServerSideEncryption", this.defaultServerSideEncryption);
        }
        if (this.defaultKmsKeyId != null) {
            map.put("defaultKmsKeyId", this.defaultKmsKeyId);
        }
        return map;
    }

    @Override
    public boolean exists(String path) {
        if (path == null || path.isBlank()) {
            return false;
        }
        String cleanPath = StorageSecurityUtil.normalizePath(path);
        try {
            HeadObjectRequest headRequest = HeadObjectRequest.builder()
                    .bucket(this.bucket)
                    .key(cleanPath)
                    .build();
            this.s3Client.headObject(headRequest);
            return true;
        } catch (NoSuchKeyException e) {
            return false;
        } catch (S3Exception e) {
            if (e.statusCode() == 404 || isNotFoundCode(e)) {
                return false;
            }
            throw translateException(e, cleanPath, "检查 S3 对象是否存在失败");
        } catch (Exception e) {
            throw translateException(e, cleanPath, "检查 S3 对象是否存在失败");
        }
    }

    @Override
    public boolean delete(String path) {
        if (path == null || path.isBlank()) {
            return true;
        }
        String cleanPath = StorageSecurityUtil.normalizePath(path);
        try {
            DeleteObjectRequest deleteRequest = DeleteObjectRequest.builder()
                    .bucket(this.bucket)
                    .key(cleanPath)
                    .build();
            this.s3Client.deleteObject(deleteRequest);
            return true;
        } catch (NoSuchKeyException e) {
            return true;
        } catch (S3Exception e) {
            if (e.statusCode() == 404 || isNotFoundCode(e)) {
                return true;
            }
            throw translateException(e, cleanPath, "删除 S3 对象失败");
        } catch (Exception e) {
            throw translateException(e, cleanPath, "删除 S3 对象失败");
        }
    }

    @Override
    public boolean deleteBatch(List<String> paths) {
        if (paths == null || paths.isEmpty()) {
            return true;
        }
        List<ObjectIdentifier> toDelete = paths.stream()
                .filter(p -> p != null && !p.isBlank())
                .map(p -> ObjectIdentifier.builder().key(StorageSecurityUtil.normalizePath(p)).build())
                .toList();
        if (toDelete.isEmpty()) {
            return true;
        }
        try {
            BatchSliceUtil.forEachSlice(toDelete, MAX_DELETE_BATCH_SIZE, this::flushDeleteBatch);
            return true;
        } catch (StorageException e) {
            throw e;
        } catch (Exception e) {
            throw translateException(e, String.join(",", paths), "批量删除 S3 对象失败");
        }
    }

    @Override
    public boolean deletePrefix(String prefix) {
        String cleanPrefix = StorageSecurityUtil.validatePrefixForDeletion(prefix);
        try {
            List<ObjectIdentifier> batch = new ArrayList<>(MAX_DELETE_BATCH_SIZE);
            ListObjectsV2Request listReq = ListObjectsV2Request.builder()
                    .bucket(this.bucket)
                    .prefix(cleanPrefix)
                    .build();

            software.amazon.awssdk.services.s3.paginators.ListObjectsV2Iterable paginator = null;
            try {
                paginator = this.s3Client.listObjectsV2Paginator(listReq);
            } catch (Exception e) {
                log.debug("调用 listObjectsV2Paginator 异常，回退至普通分页: {}", e.getMessage());
            }

            if (paginator != null) {
                java.util.Set<String> seenTokens = new java.util.HashSet<>();
                for (ListObjectsV2Response page : paginator) {
                    processDeletePage(page, batch);
                    if (page != null && Boolean.TRUE.equals(page.isTruncated())) {
                        String nextToken = page.nextContinuationToken();
                        if (nextToken == null || nextToken.isBlank() || !seenTokens.add(nextToken)) {
                            throw new StorageException(StorageResultCode.OPERATION_FAILED,
                                    "按前缀批量删除 S3 对象检测到分页游标停滞或重复，已熔断防止死循环: prefix=" + cleanPrefix);
                        }
                    }
                }
            } else {
                String continuationToken = null;
                while (true) {
                    ListObjectsV2Request req = listReq.toBuilder().continuationToken(continuationToken).build();
                    ListObjectsV2Response listResp = this.s3Client.listObjectsV2(req);
                    if (listResp == null) {
                        break;
                    }
                    processDeletePage(listResp, batch);
                    if (!Boolean.TRUE.equals(listResp.isTruncated())) {
                        break;
                    }
                    String nextToken = listResp.nextContinuationToken();
                    if (nextToken == null || nextToken.isBlank() || nextToken.equals(continuationToken)) {
                        throw new StorageException(StorageResultCode.OPERATION_FAILED,
                                "按前缀批量删除 S3 对象检测到分页游标停滞，已熔断防止死循环: prefix=" + cleanPrefix);
                    }
                    continuationToken = nextToken;
                }
            }

            if (!batch.isEmpty()) {
                flushDeleteBatch(batch);
                batch.clear();
            }
            return true;
        } catch (StorageException e) {
            throw e;
        } catch (Exception e) {
            throw translateException(e, prefix, "按前缀批量删除 S3 对象失败");
        }
    }

    private void processDeletePage(ListObjectsV2Response page, List<ObjectIdentifier> batch) {
        if (page != null && page.hasContents()) {
            for (S3Object obj : page.contents()) {
                batch.add(ObjectIdentifier.builder().key(obj.key()).build());
                if (batch.size() >= MAX_DELETE_BATCH_SIZE) {
                    flushDeleteBatch(batch);
                    batch.clear();
                }
            }
        }
    }

    @Override
    public boolean deleteDirectory(String dirPath) {
        String cleanDir = StorageSecurityUtil.validatePrefixForDeletion(dirPath);
        String dirPrefix = cleanDir.endsWith("/") ? cleanDir : cleanDir + "/";
        deletePrefix(dirPrefix);
        delete(cleanDir);
        return true;
    }

    /**
     * 执行单批 S3 DeleteObjects，并严查响应中的 {@code errors()} 防止部分拒绝（如 AccessDenied）被静默吞咽
     */
    private void flushDeleteBatch(List<ObjectIdentifier> identifiers) {
        if (identifiers == null || identifiers.isEmpty()) {
            return;
        }
        DeleteObjectsRequest deleteRequest = DeleteObjectsRequest.builder()
                .bucket(this.bucket)
                .delete(Delete.builder().objects(identifiers).quiet(true).build())
                .build();
        DeleteObjectsResponse response = this.s3Client.deleteObjects(deleteRequest);
        if (response != null && response.hasErrors() && response.errors() != null && !response.errors().isEmpty()) {
            List<String> errorDetails = new ArrayList<>();
            boolean allAccessDenied = true;
            for (S3Error err : response.errors()) {
                if (err == null || "NoSuchKey".equalsIgnoreCase(err.code())) {
                    continue;
                }
                if (!"AccessDenied".equalsIgnoreCase(err.code())) {
                    allAccessDenied = false;
                }
                errorDetails.add(err.key() + "[" + err.code() + ":" + err.message() + "]");
            }
            if (!errorDetails.isEmpty()) {
                StorageResultCode resultCode = allAccessDenied
                        ? StorageResultCode.STORAGE_ACCESS_DENIED
                        : StorageResultCode.DELETE_FAILED;
                throw new StorageException(resultCode,
                        "批量删除 S3 对象存在部分失败项: bucket=" + this.bucket + ", errors=" + String.join("; ", errorDetails));
            }
        }
    }

    // ==========================================
    // 复制与移动（同路径防自删 + 超 5GB Multipart Copy）
    // ==========================================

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

        // 同路径复制短路保护：确认对象存在后直接返回，规避严格 S3 报 InvalidRequest
        if (cleanSource.equals(cleanTarget)) {
            if (!exists(cleanSource)) {
                throw new StorageException(StorageResultCode.OBJECT_NOT_FOUND, "源存储对象不存在: " + sourcePath);
            }
            return true;
        }

        try {
            HeadObjectResponse sourceHead = tryHeadSourceForCopy(cleanSource, sourcePath);
            long sourceSize = (sourceHead != null && sourceHead.contentLength() != null) ? sourceHead.contentLength() : -1L;
            if (sourceSize > this.multipartCopyThresholdBytes) {
                copyMultipartObject(cleanSource, cleanTarget, sourceSize, sourceHead);
                return true;
            }

            CopyObjectRequest.Builder copyRequestBuilder = CopyObjectRequest.builder()
                    .sourceBucket(this.bucket)
                    .sourceKey(cleanSource)
                    .destinationBucket(this.bucket)
                    .destinationKey(cleanTarget);
            if (this.defaultStorageClass != null) {
                copyRequestBuilder.storageClass(this.defaultStorageClass);
            }
            if (this.defaultServerSideEncryption != null) {
                copyRequestBuilder.serverSideEncryption(this.defaultServerSideEncryption);
            }
            if (this.defaultKmsKeyId != null) {
                copyRequestBuilder.ssekmsKeyId(this.defaultKmsKeyId);
            }
            this.s3Client.copyObject(copyRequestBuilder.build());
            return true;
        } catch (StorageException e) {
            throw e;
        } catch (NoSuchKeyException e) {
            throw new StorageException(StorageResultCode.OBJECT_NOT_FOUND, "源存储对象不存在: " + sourcePath, e);
        } catch (S3Exception e) {
            if (e.statusCode() == 404 || isNotFoundCode(e)) {
                throw new StorageException(StorageResultCode.OBJECT_NOT_FOUND, "源存储对象不存在: " + sourcePath, e);
            }
            throw translateException(e, cleanSource + " -> " + cleanTarget, "复制 S3 对象失败");
        } catch (Exception e) {
            throw translateException(e, cleanSource + " -> " + cleanTarget, "复制 S3 对象失败");
        }
    }

    /**
     * 轻量探测源对象头信息以决定是否升级为服务端 Multipart Copy 并继承源对象元数据；
     * 若未 stub headObject 的单元测试返回 null，返回 null 保持走标准单请求 copyObject 向后兼容
     */
    private HeadObjectResponse tryHeadSourceForCopy(String cleanSource, String rawSourcePath) {
        try {
            return this.s3Client.headObject(HeadObjectRequest.builder()
                    .bucket(this.bucket)
                    .key(cleanSource)
                    .build());
        } catch (NoSuchKeyException e) {
            throw new StorageException(StorageResultCode.OBJECT_NOT_FOUND, "源存储对象不存在: " + rawSourcePath, e);
        } catch (S3Exception e) {
            if (e.statusCode() == 404 || isNotFoundCode(e)) {
                throw new StorageException(StorageResultCode.OBJECT_NOT_FOUND, "源存储对象不存在: " + rawSourcePath, e);
            }
            log.debug("探测 S3 复制源对象头信息失败，回退单请求 CopyObject: key={}, cause={}", cleanSource, e.getMessage());
            return null;
        } catch (Exception e) {
            log.debug("探测 S3 复制源对象头信息异常，回退单请求 CopyObject: key={}, cause={}", cleanSource, e.getMessage());
            return null;
        }
    }

    /**
     * 超大对象（> multipartCopyThresholdBytes）服务端零回传分片复制（Multipart Copy），完整继承源对象 ContentType 与 userMetadata
     */
    private void copyMultipartObject(String cleanSource, String cleanTarget, long sourceSize, HeadObjectResponse sourceHead) {
        String uploadId = null;
        try {
            String resolvedContentType = (sourceHead != null && sourceHead.contentType() != null && !sourceHead.contentType().isBlank())
                    ? sourceHead.contentType()
                    : StorageSecurityUtil.determineContentType(cleanTarget);
            CreateMultipartUploadRequest.Builder createBuilder = CreateMultipartUploadRequest.builder()
                    .bucket(this.bucket)
                    .key(cleanTarget)
                    .contentType(resolvedContentType);
            if (sourceHead != null && sourceHead.hasMetadata() && sourceHead.metadata() != null && !sourceHead.metadata().isEmpty()) {
                createBuilder.metadata(sourceHead.metadata());
            }
            if (this.defaultStorageClass != null) {
                createBuilder.storageClass(this.defaultStorageClass);
            }
            if (this.defaultServerSideEncryption != null) {
                createBuilder.serverSideEncryption(this.defaultServerSideEncryption);
            }
            if (this.defaultKmsKeyId != null) {
                createBuilder.ssekmsKeyId(this.defaultKmsKeyId);
            }
            CreateMultipartUploadResponse createResp = this.s3Client.createMultipartUpload(createBuilder.build());
            uploadId = createResp.uploadId();

            List<CompletedPart> completedParts = new ArrayList<>();
            long bytePosition = 0L;
            int partNumber = 1;
            while (bytePosition < sourceSize) {
                long lastByte = Math.min(bytePosition + this.multipartCopyPartSizeBytes - 1L, sourceSize - 1L);
                UploadPartCopyRequest copyPartReq = UploadPartCopyRequest.builder()
                        .sourceBucket(this.bucket)
                        .sourceKey(cleanSource)
                        .destinationBucket(this.bucket)
                        .destinationKey(cleanTarget)
                        .uploadId(uploadId)
                        .partNumber(partNumber)
                        .copySourceRange("bytes=" + bytePosition + "-" + lastByte)
                        .build();
                UploadPartCopyResponse copyPartResp = this.s3Client.uploadPartCopy(copyPartReq);
                String etag = copyPartResp.copyPartResult() != null ? copyPartResp.copyPartResult().eTag() : null;
                completedParts.add(CompletedPart.builder().partNumber(partNumber).eTag(etag).build());
                bytePosition = lastByte + 1L;
                partNumber++;
            }

            this.s3Client.completeMultipartUpload(CompleteMultipartUploadRequest.builder()
                    .bucket(this.bucket)
                    .key(cleanTarget)
                    .uploadId(uploadId)
                    .multipartUpload(CompletedMultipartUpload.builder().parts(completedParts).build())
                    .build());
        } catch (Exception e) {
            if (uploadId != null) {
                abortMultipartUploadQuietly(cleanTarget, uploadId);
            }
            throw translateException(e, cleanSource + " -> " + cleanTarget, "服务端分片复制 S3 超大对象失败");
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
        // 严防 move(p, p) 先复制再删除源对象导致线上数据永久自毁
        if (cleanSource.equals(cleanTarget)) {
            if (!exists(cleanSource)) {
                throw new StorageException(StorageResultCode.OBJECT_NOT_FOUND, "源存储对象不存在: " + sourcePath);
            }
            return true;
        }
        copy(cleanSource, cleanTarget);
        delete(cleanSource);
        return true;
    }

    // ==========================================
    // 海量列举、原生游标真分页与停滞游标护栏
    // ==========================================

    @Override
    public List<StorageObject> list(String prefix, boolean recursive) {
        String cleanPrefix = (prefix != null && !prefix.isBlank())
                ? StorageSecurityUtil.normalizePath(prefix)
                : "";
        String s3Prefix = cleanPrefix.isEmpty()
                ? ""
                : (cleanPrefix.endsWith("/") ? cleanPrefix : cleanPrefix + "/");

        try {
            List<StorageObject> results = new ArrayList<>();
            String continuationToken = null;
            while (true) {
                ListObjectsV2Request.Builder requestBuilder = ListObjectsV2Request.builder()
                        .bucket(this.bucket)
                        .continuationToken(continuationToken);

                if (!s3Prefix.isEmpty()) {
                    requestBuilder.prefix(s3Prefix);
                }
                if (!recursive) {
                    requestBuilder.delimiter("/");
                }

                ListObjectsV2Response response = this.s3Client.listObjectsV2(requestBuilder.build());
                if (response == null) {
                    break;
                }

                collectListPageObjects(response, s3Prefix, recursive, results);
                if (this.maxListKeys > 0 && results.size() > this.maxListKeys) {
                    throw new StorageException(StorageResultCode.OPERATION_FAILED,
                            "S3 全量列举对象数量超出安全上限 (" + this.maxListKeys
                                    + ")，请改用游标真分页 listCursor() 或流式遍历 forEachObject() 以防 OOM: prefix=" + prefix);
                }

                if (!Boolean.TRUE.equals(response.isTruncated())) {
                    break;
                }
                String nextToken = response.nextContinuationToken();
                if (nextToken == null || nextToken.isBlank() || nextToken.equals(continuationToken)) {
                    throw new StorageException(StorageResultCode.OPERATION_FAILED,
                            "列举 S3 对象检测到游标停滞或重复，已熔断防止死循环: prefix=" + prefix);
                }
                continuationToken = nextToken;
            }

            if (results.isEmpty() && !cleanPrefix.isEmpty() && exists(cleanPrefix)) {
                return List.of(getMetadata(cleanPrefix));
            }

            results.sort(Comparator.comparing(StorageObject::getPath));
            return results;
        } catch (StorageException e) {
            throw e;
        } catch (Exception e) {
            throw translateException(e, prefix, "列举 S3 对象列表失败");
        }
    }

    @Override
    public StorageCursorPage listCursor(String prefix, String continuationToken, int maxKeys, boolean recursive) {
        int effectiveMaxKeys = maxKeys > 0 ? Math.min(maxKeys, 1000) : 1000;
        String cleanPrefix = (prefix != null && !prefix.isBlank())
                ? StorageSecurityUtil.normalizePath(prefix)
                : "";
        String s3Prefix = cleanPrefix.isEmpty()
                ? ""
                : (cleanPrefix.endsWith("/") ? cleanPrefix : cleanPrefix + "/");

        try {
            ListObjectsV2Request.Builder requestBuilder = ListObjectsV2Request.builder()
                    .bucket(this.bucket)
                    .maxKeys(effectiveMaxKeys);
            if (continuationToken != null && !continuationToken.isBlank()) {
                requestBuilder.continuationToken(continuationToken.trim());
            }
            if (!s3Prefix.isEmpty()) {
                requestBuilder.prefix(s3Prefix);
            }
            if (!recursive) {
                requestBuilder.delimiter("/");
            }

            ListObjectsV2Response response = this.s3Client.listObjectsV2(requestBuilder.build());
            if (response == null) {
                return StorageCursorPage.builder()
                        .objects(Collections.emptyList())
                        .nextContinuationToken(null)
                        .truncated(false)
                        .maxKeys(effectiveMaxKeys)
                        .build();
            }

            List<StorageObject> items = new ArrayList<>();
            collectListPageObjects(response, s3Prefix, recursive, items);
            if (items.isEmpty() && (continuationToken == null || continuationToken.isBlank())
                    && !cleanPrefix.isEmpty() && !Boolean.TRUE.equals(response.isTruncated()) && exists(cleanPrefix)) {
                items.add(getMetadata(cleanPrefix));
            }

            boolean truncated = Boolean.TRUE.equals(response.isTruncated());
            String nextToken = truncated ? response.nextContinuationToken() : null;
            if (truncated) {
                if (nextToken == null || nextToken.isBlank()
                        || (continuationToken != null && nextToken.equals(continuationToken.trim()))) {
                    throw new StorageException(StorageResultCode.OPERATION_FAILED,
                            "游标分页列举 S3 对象检测到游标停滞或缺失，已熔断防止死循环或静默丢页: prefix=" + prefix);
                }
            }
            return StorageCursorPage.builder()
                    .objects(Collections.unmodifiableList(items))
                    .nextContinuationToken(nextToken)
                    .truncated(truncated)
                    .maxKeys(effectiveMaxKeys)
                    .build();
        } catch (StorageException e) {
            throw e;
        } catch (Exception e) {
            throw translateException(e, prefix, "游标分页列举 S3 对象失败");
        }
    }

    private void collectListPageObjects(ListObjectsV2Response response, String s3Prefix, boolean recursive, List<StorageObject> results) {
        if (!recursive && response.hasCommonPrefixes()) {
            for (CommonPrefix cp : response.commonPrefixes()) {
                String dirKey = cp.prefix();
                if (dirKey.endsWith("/")) {
                    dirKey = dirKey.substring(0, dirKey.length() - 1);
                }
                String dirName = dirKey.contains("/") ? dirKey.substring(dirKey.lastIndexOf('/') + 1) : dirKey;
                if (!isHiddenOrSystemKey(dirKey, s3Prefix)) {
                    results.add(StorageObject.builder()
                            .path(dirKey)
                            .filename(dirName)
                            .directory(true)
                            .size(0L)
                            .lastModified(Instant.EPOCH)
                            .build());
                }
            }
        }
        if (response.hasContents()) {
            for (S3Object s3Obj : response.contents()) {
                String key = s3Obj.key();
                if (key.endsWith("/") || key.equals(s3Prefix)) {
                    continue;
                }
                if (isHiddenOrSystemKey(key, s3Prefix)) {
                    continue;
                }
                results.add(StorageObject.builder()
                        .path(key)
                        .filename(FileUtil.cleanFilename(key))
                        .size(s3Obj.size())
                        .contentType(StorageSecurityUtil.determineContentType(key))
                        .etag(stripQuotes(s3Obj.eTag()))
                        .storageClass(s3Obj.storageClassAsString())
                        .lastModified(s3Obj.lastModified())
                        .directory(false)
                        .build());
            }
        }
    }

    // ==========================================
    // 预签名外链签发
    // ==========================================

    @Override
    public PresignedUrl getPresignedUrl(PresignedDownloadRequest request) {
        if (this.s3Presigner == null) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "未配置 S3Presigner，无法生成预签名下载外链");
        }
        if (request == null || request.getPath() == null || request.getPath().isBlank()) {
            throw new StorageException(StorageResultCode.INVALID_PATH, "预签名下载路径不能为空");
        }
        String cleanPath = StorageSecurityUtil.normalizePath(request.getPath());
        Duration duration = request.getDuration();
        Duration effectiveDuration = (duration != null && !duration.isNegative() && !duration.isZero())
                ? duration
                : Duration.ofMinutes(15);
        try {
            GetObjectRequest.Builder getRequestBuilder = GetObjectRequest.builder()
                    .bucket(this.bucket)
                    .key(cleanPath);

            if (request.getResponseContentType() != null && !request.getResponseContentType().isBlank()) {
                getRequestBuilder.responseContentType(request.getResponseContentType().trim());
            }

            String disposition = request.getResponseContentDisposition();
            if (disposition != null && !disposition.isBlank()) {
                getRequestBuilder.responseContentDisposition(disposition.trim());
            } else if (request.getDownloadFilename() != null && !request.getDownloadFilename().isBlank()) {
                getRequestBuilder.responseContentDisposition(StorageSecurityUtil.formatContentDisposition(request.getDownloadFilename()));
            }

            GetObjectPresignRequest presignRequest = GetObjectPresignRequest.builder()
                    .signatureDuration(effectiveDuration)
                    .getObjectRequest(getRequestBuilder.build())
                    .build();
            PresignedGetObjectRequest presigned = this.s3Presigner.presignGetObject(presignRequest);
            String finalUrl = resolvePresignedUrl(presigned.url().toString());

            return PresignedUrl.builder()
                    .url(finalUrl)
                    .expiration(presigned.expiration())
                    .httpMethod("GET")
                    .build();
        } catch (Exception e) {
            throw translateException(e, cleanPath, "生成 S3 预签名下载外链失败");
        }
    }

    @Override
    public PresignedUrl getPresignedUploadUrl(String path, Duration duration) {
        return getPresignedUploadUrl(PresignedUploadRequest.builder()
                .path(path)
                .duration(duration)
                .build());
    }

    @Override
    public PresignedUrl getPresignedUploadUrl(PresignedUploadRequest request) {
        if (this.s3Presigner == null) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "未配置 S3Presigner，无法生成预签名上传外链");
        }
        if (request == null) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "预签名直传请求参数不能为空");
        }
        String cleanPath = StorageSecurityUtil.normalizePath(request.getPath());
        StorageSecurityUtil.validatePresignedUploadConstraints(
                request.getContentLength(), request.getMaxSizeBytes(), request.getHeaders());
        Duration effectiveDuration = (request.getDuration() != null && !request.getDuration().isNegative() && !request.getDuration().isZero())
                ? request.getDuration()
                : Duration.ofMinutes(15);
        try {
            PutObjectRequest.Builder putRequestBuilder = PutObjectRequest.builder()
                    .bucket(this.bucket)
                    .key(cleanPath);

            if (request.getContentLength() != null) {
                putRequestBuilder.contentLength(request.getContentLength());
            }

            Map<String, String> signedHeaders = new LinkedHashMap<>();
            if (request.getContentType() != null && !request.getContentType().isBlank()) {
                String ct = request.getContentType().trim();
                putRequestBuilder.contentType(ct);
                signedHeaders.put("Content-Type", ct);
            }
            if (request.getHeaders() != null && !request.getHeaders().isEmpty()) {
                request.getHeaders().forEach((k, v) -> {
                    if (k != null && v != null) {
                        putRequestBuilder.overrideConfiguration(c -> c.putHeader(k, v));
                        signedHeaders.put(k, v);
                    }
                });
            }

            PutObjectPresignRequest presignRequest = PutObjectPresignRequest.builder()
                    .signatureDuration(effectiveDuration)
                    .putObjectRequest(putRequestBuilder.build())
                    .build();
            PresignedPutObjectRequest presigned = this.s3Presigner.presignPutObject(presignRequest);
            String finalUrl = resolvePresignedUrl(presigned.url().toString());

            return PresignedUrl.builder()
                    .url(finalUrl)
                    .expiration(presigned.expiration())
                    .httpMethod("PUT")
                    .headers(signedHeaders)
                    .build();
        } catch (Exception e) {
            throw translateException(e, cleanPath, "生成 S3 预签名直传外链失败");
        }
    }

    @Override
    public PresignedUrl getPresignedUploadPartUrl(String path, String uploadId, int chunkIndex, Duration duration) {
        if (this.s3Presigner == null) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "未配置 S3Presigner，无法生成预签名分片直传外链");
        }
        if (uploadId == null || uploadId.isBlank()) {
            throw new StorageException(StorageResultCode.INVALID_PATH, "分片上传会话标识 uploadId 不能为空");
        }
        if (chunkIndex < 1) {
            throw new StorageException(StorageResultCode.STORAGE_CHUNK_INVALID, "分片索引必须 >= 1 (1-based)，当前为: " + chunkIndex);
        }
        S3ChunkTokenUtil.S3ChunkToken token = S3ChunkTokenUtil.decode(uploadId, this.secretKey);
        String key = token.path();
        String rawUploadId = token.rawUploadId();

        if (path != null && !path.isBlank()) {
            String cleanPath = StorageSecurityUtil.normalizePath(path);
            if (!cleanPath.equals(key)) {
                throw new StorageException(StorageResultCode.INVALID_PATH,
                        "分片直传路径与上传会话绑定的路径不一致: expected=" + key + ", actual=" + cleanPath);
            }
        }

        Duration effectiveDuration = (duration != null && !duration.isNegative() && !duration.isZero())
                ? duration
                : Duration.ofMinutes(15);
        try {
            UploadPartRequest uploadPartRequest = UploadPartRequest.builder()
                    .bucket(this.bucket)
                    .key(key)
                    .uploadId(rawUploadId)
                    .partNumber(chunkIndex)
                    .build();

            UploadPartPresignRequest presignRequest = UploadPartPresignRequest.builder()
                    .signatureDuration(effectiveDuration)
                    .uploadPartRequest(uploadPartRequest)
                    .build();

            PresignedUploadPartRequest presigned = this.s3Presigner.presignUploadPart(presignRequest);
            String finalUrl = resolvePresignedUrl(presigned.url().toString());

            return PresignedUrl.builder()
                    .url(finalUrl)
                    .expiration(presigned.expiration())
                    .httpMethod("PUT")
                    .build();
        } catch (Exception e) {
            throw translateException(e, key, "生成 S3 预签名分片直传外链失败 (chunk=" + chunkIndex + ")");
        }
    }

    // ==========================================
    // 大文件分片上传、断点查片与生命周期清理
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
        String effectiveContentType = (contentType != null && !contentType.isBlank())
                ? contentType.trim()
                : StorageSecurityUtil.determineContentType(cleanPath);
        try {
            CreateMultipartUploadRequest.Builder builder = CreateMultipartUploadRequest.builder()
                    .bucket(this.bucket)
                    .key(cleanPath)
                    .contentType(effectiveContentType);
            if (publicRead) {
                builder.acl(ObjectCannedACL.PUBLIC_READ);
            }
            if (userMetadata != null && !userMetadata.isEmpty()) {
                builder.metadata(userMetadata);
            }
            if (this.defaultStorageClass != null) {
                builder.storageClass(this.defaultStorageClass);
            }
            if (this.defaultServerSideEncryption != null) {
                builder.serverSideEncryption(this.defaultServerSideEncryption);
            }
            if (this.defaultKmsKeyId != null) {
                builder.ssekmsKeyId(this.defaultKmsKeyId);
            }
            CreateMultipartUploadResponse resp = this.s3Client.createMultipartUpload(builder.build());
            return S3ChunkTokenUtil.encode(cleanPath, resp.uploadId(), this.secretKey);
        } catch (Exception e) {
            throw translateException(e, cleanPath, "初始化 S3 分片上传会话失败");
        }
    }

    @Override
    public void uploadChunk(String uploadId, int chunkIndex, InputStream in, long size) {
        if (in == null) {
            throw new StorageException(StorageResultCode.UPLOAD_FAILED, "分片数据输入流不能为空");
        }
        if (uploadId == null || uploadId.isBlank()) {
            throw new StorageException(StorageResultCode.INVALID_PATH, "分片上传会话标识 uploadId 不能为空");
        }
        if (chunkIndex < 1) {
            throw new StorageException(StorageResultCode.STORAGE_CHUNK_INVALID, "分片索引必须 >= 1 (1-based)，当前为: " + chunkIndex);
        }
        StorageSecurityUtil.validateChunkSize(size, this.maxChunkSizeBytes);
        S3ChunkTokenUtil.S3ChunkToken token = S3ChunkTokenUtil.decode(uploadId, this.secretKey);
        String key = token.path();
        String rawUploadId = token.rawUploadId();

        Path spillFile = null;
        try {
            RequestBody body;
            long contentLength = size;
            if (size == 0) {
                body = RequestBody.empty();
            } else if (size > 0) {
                body = RequestBody.fromInputStream(in, size);
            } else {
                // 未知流长：<= 4MB 留在堆内存；超过 4MB 自动溢写受管临时文件并通过 RequestBody.fromFile 上传，彻底杜绝 100MB 堆尖峰 OOM
                SpillPayload spilled = readUnknownLengthChunkWithSpill(in);
                spillFile = spilled.spillFile();
                contentLength = spilled.length();
                if (spillFile != null) {
                    body = RequestBody.fromFile(spillFile);
                } else if (contentLength == 0) {
                    body = RequestBody.empty();
                } else {
                    body = RequestBody.fromBytes(spilled.bytes());
                }
            }

            UploadPartRequest.Builder partReqBuilder = UploadPartRequest.builder()
                    .bucket(this.bucket)
                    .key(key)
                    .uploadId(rawUploadId)
                    .partNumber(chunkIndex);
            if (contentLength >= 0) {
                partReqBuilder.contentLength(contentLength);
            }
            this.s3Client.uploadPart(partReqBuilder.build(), body);
        } catch (StorageException e) {
            throw e;
        } catch (IOException e) {
            throw new StorageException(StorageResultCode.UPLOAD_FAILED, "读取分片数据输入流异常: " + uploadId, e);
        } catch (Exception e) {
            throw translateException(e, key, "上传 S3 分片失败 (chunk=" + chunkIndex + ")");
        } finally {
            if (spillFile != null) {
                try {
                    Files.deleteIfExists(spillFile);
                } catch (IOException ignored) {
                }
            }
        }
    }

    private SpillPayload readUnknownLengthChunkWithSpill(InputStream in) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(8192);
        byte[] buffer = new byte[16384];
        long totalRead = 0L;
        Path tempFile = null;
        OutputStream fileOut = null;
        try {
            int read;
            while ((read = in.read(buffer)) != -1) {
                totalRead += read;
                if (this.maxChunkSizeBytes > 0 && totalRead > this.maxChunkSizeBytes) {
                    throw new StorageException(StorageResultCode.STORAGE_SIZE_EXCEEDED,
                            "分片数据流体积超出允许的最大上限: maxBytes=" + this.maxChunkSizeBytes);
                }
                if (fileOut == null && totalRead > CHUNK_MEMORY_SPILL_THRESHOLD_BYTES) {
                    tempFile = Files.createTempFile("ateng-s3-chunk-", ".tmp");
                    fileOut = Files.newOutputStream(tempFile, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);
                    baos.writeTo(fileOut);
                    baos.reset();
                }
                if (fileOut != null) {
                    fileOut.write(buffer, 0, read);
                } else {
                    baos.write(buffer, 0, read);
                }
            }
            if (fileOut != null) {
                fileOut.close();
                fileOut = null;
                return new SpillPayload(tempFile, null, totalRead);
            }
            return new SpillPayload(null, baos.toByteArray(), totalRead);
        } catch (Throwable ex) {
            if (fileOut != null) {
                try {
                    fileOut.close();
                } catch (IOException ignored) {
                }
            }
            if (tempFile != null) {
                try {
                    Files.deleteIfExists(tempFile);
                } catch (IOException ignored) {
                }
            }
            throw ex;
        }
    }

    private record SpillPayload(Path spillFile, byte[] bytes, long length) {
    }

    @Override
    public List<StorageChunkPart> listUploadedChunks(String uploadId) {
        if (uploadId == null || uploadId.isBlank()) {
            throw new StorageException(StorageResultCode.INVALID_PATH, "分片上传会话标识 uploadId 不能为空");
        }
        S3ChunkTokenUtil.S3ChunkToken token = S3ChunkTokenUtil.decode(uploadId, this.secretKey);
        String key = token.path();
        String rawUploadId = token.rawUploadId();

        List<StorageChunkPart> parts = new ArrayList<>();
        try {
            Integer partNumberMarker = null;
            while (true) {
                ListPartsRequest.Builder listPartsBuilder = ListPartsRequest.builder()
                        .bucket(this.bucket)
                        .key(key)
                        .uploadId(rawUploadId);
                if (partNumberMarker != null) {
                    listPartsBuilder.partNumberMarker(partNumberMarker);
                }
                ListPartsResponse resp = this.s3Client.listParts(listPartsBuilder.build());
                if (resp == null) {
                    break;
                }
                if (resp.hasParts() && resp.parts() != null) {
                    for (Part p : resp.parts()) {
                        parts.add(StorageChunkPart.builder()
                                .chunkIndex(p.partNumber() != null ? p.partNumber() : 0)
                                .size(p.size() != null ? p.size() : 0L)
                                .etag(stripQuotes(p.eTag()))
                                .lastModified(p.lastModified())
                                .build());
                    }
                }
                if (!Boolean.TRUE.equals(resp.isTruncated())) {
                    break;
                }
                Integer nextMarker = resp.nextPartNumberMarker();
                if (nextMarker == null || Objects.equals(nextMarker, partNumberMarker)) {
                    throw new StorageException(StorageResultCode.OPERATION_FAILED,
                            "查询 S3 已上传分片列表检测到分页游标停滞，已熔断防止死循环: key=" + key);
                }
                partNumberMarker = nextMarker;
            }
            parts.sort(Comparator.comparingInt(StorageChunkPart::getChunkIndex));
            return Collections.unmodifiableList(parts);
        } catch (StorageException e) {
            throw e;
        } catch (Exception e) {
            throw translateException(e, key, "查询 S3 已上传分片清单失败");
        }
    }

    @Override
    public StorageObject completeChunkedUpload(String uploadId, String targetPath, int totalChunks) {
        if (uploadId == null || uploadId.isBlank()) {
            throw new StorageException(StorageResultCode.INVALID_PATH, "分片上传会话标识 uploadId 不能为空");
        }
        if (totalChunks < 1) {
            throw new StorageException(StorageResultCode.STORAGE_CHUNK_INVALID, "分片总片数必须 >= 1，当前为: " + totalChunks);
        }
        S3ChunkTokenUtil.S3ChunkToken token = S3ChunkTokenUtil.decode(uploadId, this.secretKey);
        String key = token.path();
        String rawUploadId = token.rawUploadId();

        if (targetPath != null && !targetPath.isBlank()) {
            String cleanTargetPath = StorageSecurityUtil.normalizePath(targetPath);
            if (!cleanTargetPath.equals(key)) {
                throw new StorageException(StorageResultCode.STORAGE_CHUNK_INVALID,
                        "分片上传目标路径不匹配: tokenPath=" + key + ", targetPath=" + cleanTargetPath);
            }
        }

        List<CompletedPart> completedParts = new ArrayList<>(totalChunks);
        try {
            Map<Integer, String> s3Parts = new HashMap<>();
            Integer partNumberMarker = null;
            while (true) {
                ListPartsRequest.Builder listPartsBuilder = ListPartsRequest.builder()
                        .bucket(this.bucket)
                        .key(key)
                        .uploadId(rawUploadId);
                if (partNumberMarker != null) {
                    listPartsBuilder.partNumberMarker(partNumberMarker);
                }
                ListPartsResponse listPartsResp = this.s3Client.listParts(listPartsBuilder.build());
                if (listPartsResp == null) {
                    break;
                }
                if (listPartsResp.hasParts()) {
                    for (Part p : listPartsResp.parts()) {
                        s3Parts.put(p.partNumber(), stripQuotes(p.eTag()));
                    }
                }
                if (!Boolean.TRUE.equals(listPartsResp.isTruncated())) {
                    break;
                }
                Integer nextMarker = listPartsResp.nextPartNumberMarker();
                if (nextMarker == null || Objects.equals(nextMarker, partNumberMarker)) {
                    throw new StorageException(StorageResultCode.OPERATION_FAILED,
                            "查询 S3 分片列表检测到游标停滞，已熔断防止死循环: key=" + key);
                }
                partNumberMarker = nextMarker;
            }

            for (int i = 1; i <= totalChunks; i++) {
                String etag = s3Parts.get(i);
                if (etag == null || etag.isBlank()) {
                    throw new StorageException(StorageResultCode.STORAGE_CHUNK_MISSING,
                            "S3 分片合并失败，缺失第 " + i + " 个分片（预期总片数: " + totalChunks + "）");
                }
                completedParts.add(CompletedPart.builder().partNumber(i).eTag(etag).build());
            }
        } catch (StorageException e) {
            throw e;
        } catch (Exception e) {
            throw translateException(e, key, "查询 S3 分片列表失败");
        }

        try {
            CompletedMultipartUpload multipartUpload = CompletedMultipartUpload.builder()
                    .parts(completedParts)
                    .build();
            CompleteMultipartUploadRequest completeReq = CompleteMultipartUploadRequest.builder()
                    .bucket(this.bucket)
                    .key(key)
                    .uploadId(rawUploadId)
                    .multipartUpload(multipartUpload)
                    .build();
            this.s3Client.completeMultipartUpload(completeReq);
            return getMetadata(key);
        } catch (Exception e) {
            throw translateException(e, key, "完成 S3 分片合并失败");
        }
    }

    @Override
    public void abortChunkedUpload(String uploadId) {
        if (uploadId == null || uploadId.isBlank()) {
            return;
        }
        String key = null;
        String rawUploadId = uploadId;
        try {
            S3ChunkTokenUtil.S3ChunkToken token = S3ChunkTokenUtil.decode(uploadId, this.secretKey);
            key = token.path();
            rawUploadId = token.rawUploadId();
        } catch (Exception e) {
            log.debug("分片上传 uploadId 无法作为 S3 签名 Token 解码，尝试作为原生 S3 uploadId 分页反查: uploadId={}, cause={}",
                    uploadId, e.getMessage());
        }

        if (key == null) {
            key = findKeyByRawMultipartUploadId(uploadId);
        }

        if (key != null) {
            try {
                this.s3Client.abortMultipartUpload(AbortMultipartUploadRequest.builder()
                        .bucket(this.bucket)
                        .key(key)
                        .uploadId(rawUploadId)
                        .build());
            } catch (S3Exception s3Ex) {
                // 天然幂等：会话已不存在或已被清理（NoSuchUpload / 404）静默通过
                if (s3Ex.statusCode() == 404 || "NoSuchUpload".equalsIgnoreCase(getErrorCode(s3Ex)) || isNotFoundCode(s3Ex)) {
                    return;
                }
                throw translateException(s3Ex, key, "中止 S3 分片上传会话失败");
            } catch (Exception e) {
                throw translateException(e, key, "中止 S3 分片上传会话失败");
            }
        } else {
            log.debug("未定位到活跃的 S3 分片上传会话（视为已中止或不存在）: uploadId={}", uploadId);
        }
    }

    private String findKeyByRawMultipartUploadId(String rawUploadId) {
        try {
            String keyMarker = null;
            String uploadIdMarker = null;
            while (true) {
                ListMultipartUploadsRequest.Builder builder = ListMultipartUploadsRequest.builder()
                        .bucket(this.bucket);
                if (keyMarker != null) {
                    builder.keyMarker(keyMarker);
                }
                if (uploadIdMarker != null) {
                    builder.uploadIdMarker(uploadIdMarker);
                }
                ListMultipartUploadsResponse uploadsResp = this.s3Client.listMultipartUploads(builder.build());
                if (uploadsResp == null) {
                    return null;
                }
                if (uploadsResp.hasUploads() && uploadsResp.uploads() != null) {
                    for (MultipartUpload u : uploadsResp.uploads()) {
                        if (rawUploadId.equals(u.uploadId())) {
                            return u.key();
                        }
                    }
                }
                if (!Boolean.TRUE.equals(uploadsResp.isTruncated())) {
                    return null;
                }
                String nextKeyMarker = uploadsResp.nextKeyMarker();
                String nextUploadIdMarker = uploadsResp.nextUploadIdMarker();
                if ((nextKeyMarker == null && nextUploadIdMarker == null)
                        || (Objects.equals(nextKeyMarker, keyMarker) && Objects.equals(nextUploadIdMarker, uploadIdMarker))) {
                    log.warn("分页反查 S3 原生分片上传会话检测到游标停滞，提前中止遍历: uploadId={}", rawUploadId);
                    return null;
                }
                keyMarker = nextKeyMarker;
                uploadIdMarker = nextUploadIdMarker;
            }
        } catch (Exception e) {
            log.warn("分页反查 S3 原生分片上传会话所属 Key 失败: uploadId={}, cause={}", rawUploadId, e.getMessage());
            return null;
        }
    }

    @Override
    public int cleanExpiredChunkSessions(Duration maxAge) {
        Duration effectiveMaxAge = (maxAge != null && !maxAge.isNegative() && !maxAge.isZero())
                ? maxAge
                : Duration.ofHours(24);
        Instant threshold = Instant.now().minus(effectiveMaxAge);
        int cleanedCount = 0;
        try {
            String keyMarker = null;
            String uploadIdMarker = null;
            while (true) {
                ListMultipartUploadsRequest.Builder builder = ListMultipartUploadsRequest.builder()
                        .bucket(this.bucket);
                if (keyMarker != null) {
                    builder.keyMarker(keyMarker);
                }
                if (uploadIdMarker != null) {
                    builder.uploadIdMarker(uploadIdMarker);
                }
                ListMultipartUploadsResponse resp = this.s3Client.listMultipartUploads(builder.build());
                if (resp == null) {
                    break;
                }
                if (resp.hasUploads() && resp.uploads() != null) {
                    for (MultipartUpload u : resp.uploads()) {
                        if (u.initiated() != null && u.initiated().isBefore(threshold)) {
                            try {
                                this.s3Client.abortMultipartUpload(AbortMultipartUploadRequest.builder()
                                        .bucket(this.bucket)
                                        .key(u.key())
                                        .uploadId(u.uploadId())
                                        .build());
                                cleanedCount++;
                            } catch (Exception e) {
                                log.warn("清理超时 S3 分片上传会话失败: key={}, uploadId={}, cause={}", u.key(), u.uploadId(), e.getMessage());
                            }
                        }
                    }
                }
                if (!Boolean.TRUE.equals(resp.isTruncated())) {
                    break;
                }
                String nextKeyMarker = resp.nextKeyMarker();
                String nextUploadIdMarker = resp.nextUploadIdMarker();
                if ((nextKeyMarker == null && nextUploadIdMarker == null)
                        || (Objects.equals(nextKeyMarker, keyMarker) && Objects.equals(nextUploadIdMarker, uploadIdMarker))) {
                    log.warn("扫描超时 S3 分片上传会话检测到分页游标停滞，已提前终止本轮遍历");
                    break;
                }
                keyMarker = nextKeyMarker;
                uploadIdMarker = nextUploadIdMarker;
            }
        } catch (Exception e) {
            log.error("扫描与清理超时 S3 分片上传会话发生异常: cause={}", e.getMessage(), e);
        }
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
        Instant effectiveNow = now != null ? now : Instant.now();
        Instant cutoff = effectiveNow.minus(maxAge);
        int effectiveBatchSize = batchSize > 0
                ? Math.min(batchSize, MAX_DELETE_BATCH_SIZE)
                : Math.min(500, MAX_DELETE_BATCH_SIZE);
        long startNanos = System.nanoTime();

        long scannedCount = 0;
        long expiredCount = 0;
        long deletedCount = 0;
        long failedCount = 0;
        boolean truncated = false;
        List<ObjectIdentifier> batch = new ArrayList<>(effectiveBatchSize);
        String continuationToken = null;

        try {
            while (true) {
                ListObjectsV2Request request = ListObjectsV2Request.builder()
                        .bucket(this.bucket)
                        .prefix(safePrefix)
                        .continuationToken(continuationToken)
                        .build();
                ListObjectsV2Response response = this.s3Client.listObjectsV2(request);
                if (response == null) {
                    break;
                }
                if (response.hasContents() && response.contents() != null) {
                    for (S3Object s3Obj : response.contents()) {
                        if (s3Obj == null) {
                            continue;
                        }
                        String key = s3Obj.key();
                        if (key == null || key.endsWith("/") || key.equals(safePrefix)
                                || isHiddenOrSystemKey(key, safePrefix)) {
                            continue;
                        }
                        scannedCount++;
                        Instant lastModified = s3Obj.lastModified();
                        if (lastModified != null && lastModified.isBefore(cutoff)) {
                            if (maxDeletePerRun > 0 && expiredCount >= maxDeletePerRun) {
                                truncated = true;
                                break;
                            }
                            expiredCount++;
                            batch.add(ObjectIdentifier.builder().key(key).build());
                            if (batch.size() >= effectiveBatchSize) {
                                long[] res = flushExpiredDeleteBatch(batch);
                                deletedCount += res[0];
                                failedCount += res[1];
                                batch.clear();
                            }
                        }
                    }
                }
                if (truncated || !Boolean.TRUE.equals(response.isTruncated())) {
                    break;
                }
                String nextToken = response.nextContinuationToken();
                if (nextToken == null || nextToken.isBlank() || nextToken.equals(continuationToken)) {
                    throw new StorageException(StorageResultCode.OPERATION_FAILED,
                            "生命周期清理扫描 S3 对象检测到分页游标停滞，已熔断防止死循环: prefix=" + safePrefix);
                }
                continuationToken = nextToken;
            }

            if (!batch.isEmpty()) {
                long[] res = flushExpiredDeleteBatch(batch);
                deletedCount += res[0];
                failedCount += res[1];
                batch.clear();
            }
        } catch (StorageException e) {
            throw e;
        } catch (Exception e) {
            throw translateException(e, safePrefix, "扫描清理 S3 过期对象失败");
        }

        long elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000L;
        return PrefixCleanupResult.builder()
                .prefix(safePrefix)
                .scannedCount(scannedCount)
                .expiredCount(expiredCount)
                .deletedCount(deletedCount)
                .failedCount(failedCount)
                .prunedDirectoryCount(0L)
                .truncated(truncated)
                .elapsedMillis(elapsedMillis)
                .build();
    }

    private long[] flushExpiredDeleteBatch(List<ObjectIdentifier> identifiers) {
        if (identifiers == null || identifiers.isEmpty()) {
            return new long[]{0L, 0L};
        }
        int total = identifiers.size();
        try {
            DeleteObjectsRequest deleteRequest = DeleteObjectsRequest.builder()
                    .bucket(this.bucket)
                    .delete(Delete.builder().objects(new ArrayList<>(identifiers)).quiet(true).build())
                    .build();
            DeleteObjectsResponse resp = this.s3Client.deleteObjects(deleteRequest);
            long failed = 0;
            if (resp != null && resp.hasErrors() && resp.errors() != null) {
                for (S3Error err : resp.errors()) {
                    if (err == null || "NoSuchKey".equalsIgnoreCase(err.code())) {
                        continue;
                    }
                    failed++;
                    log.warn("批量删除 S3 过期对象单条失败: bucket={}, key={}, code={}, message={}",
                            this.bucket, err.key(), err.code(), err.message());
                }
            }
            long deleted = Math.max(0L, total - failed);
            return new long[]{deleted, failed};
        } catch (Exception batchEx) {
            log.warn("批量删除 S3 过期对象失败，降级为逐条删除: bucket={}, count={}, cause={}",
                    this.bucket, total, batchEx.getMessage());
            long deleted = 0;
            long failed = 0;
            for (ObjectIdentifier identifier : identifiers) {
                String key = identifier.key();
                try {
                    if (delete(key)) {
                        deleted++;
                    } else {
                        failed++;
                    }
                } catch (Exception singleEx) {
                    failed++;
                    log.warn("降级逐条删除 S3 过期对象失败，已隔离继续后续清理: bucket={}, key={}, cause={}",
                            this.bucket, key, singleEx.getMessage());
                }
            }
            return new long[]{deleted, failed};
        }
    }

    // ==========================================
    // 异常转译、所有权释放与辅助方法
    // ==========================================

    private StorageException translateException(Exception e, String path, String actionDescription) {
        if (e instanceof StorageException se) {
            return se;
        }
        if (e instanceof NoSuchKeyException) {
            return new StorageException(StorageResultCode.OBJECT_NOT_FOUND, "存储对象不存在: " + path, e);
        }
        if (e instanceof S3Exception s3Ex) {
            String errorCode = getErrorCode(s3Ex);
            if ("NoSuchUpload".equalsIgnoreCase(errorCode)) {
                return new StorageException(StorageResultCode.STORAGE_CHUNK_EXPIRED,
                        "S3 分片上传会话已过期或不存在: " + path, e);
            }
            if ("EntityTooSmall".equalsIgnoreCase(errorCode)
                    || "InvalidPart".equalsIgnoreCase(errorCode)
                    || "InvalidPartOrder".equalsIgnoreCase(errorCode)) {
                return new StorageException(StorageResultCode.STORAGE_CHUNK_INVALID,
                        "S3 分片数据或序号不符合协议规范 [" + errorCode + "]: " + path, e);
            }
            if (s3Ex.statusCode() == 412 || s3Ex.statusCode() == 409
                    || "PreconditionFailed".equalsIgnoreCase(errorCode)
                    || "ConditionalRequestConflict".equalsIgnoreCase(errorCode)) {
                return new StorageException(StorageResultCode.STORAGE_OBJECT_ALREADY_EXISTS,
                        "目标存储对象已存在，禁止覆盖写入: " + path, e);
            }
            if (s3Ex.statusCode() == 403
                    || "AccessDenied".equalsIgnoreCase(errorCode)
                    || "SignatureDoesNotMatch".equalsIgnoreCase(errorCode)
                    || "InvalidAccessKeyId".equalsIgnoreCase(errorCode)) {
                return new StorageException(StorageResultCode.STORAGE_ACCESS_DENIED,
                        "S3 访问被拒绝 (403 " + errorCode + "): " + path, e);
            }
            if (s3Ex.statusCode() == 404 || isNotFoundCode(s3Ex)) {
                return new StorageException(StorageResultCode.OBJECT_NOT_FOUND, "存储对象或存储桶不存在: " + path, e);
            }
            String errorMsg = s3Ex.awsErrorDetails() != null ? s3Ex.awsErrorDetails().errorMessage() : s3Ex.getMessage();
            return new StorageException(StorageResultCode.OPERATION_FAILED,
                    String.format("%s [%s]: %s", actionDescription, errorCode, errorMsg), e);
        }
        if (e instanceof AwsServiceException awsEx) {
            return new StorageException(StorageResultCode.OPERATION_FAILED,
                    actionDescription + " (AWS异常): " + awsEx.getMessage(), e);
        }
        return new StorageException(StorageResultCode.OPERATION_FAILED,
                actionDescription + ": " + e.getMessage(), e);
    }

    private boolean isNotFoundCode(S3Exception s3Ex) {
        String code = getErrorCode(s3Ex);
        return "NoSuchKey".equalsIgnoreCase(code)
                || "NoSuchBucket".equalsIgnoreCase(code)
                || "NotFound".equalsIgnoreCase(code);
    }

    private String getErrorCode(S3Exception s3Ex) {
        if (s3Ex.awsErrorDetails() != null && s3Ex.awsErrorDetails().errorCode() != null) {
            return s3Ex.awsErrorDetails().errorCode();
        }
        return "UNKNOWN";
    }

    private void abortMultipartUploadQuietly(String key, String uploadId) {
        try {
            this.s3Client.abortMultipartUpload(AbortMultipartUploadRequest.builder()
                    .bucket(this.bucket)
                    .key(key)
                    .uploadId(uploadId)
                    .build());
        } catch (Exception abortEx) {
            log.warn("中止 S3 分片会话清理失败: bucket={}, key={}, uploadId={}", this.bucket, key, uploadId, abortEx);
        }
    }

    private String stripQuotes(String etag) {
        if (etag == null) {
            return "";
        }
        String trimmed = etag.trim();
        if (trimmed.length() >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            return trimmed.substring(1, trimmed.length() - 1);
        }
        return trimmed;
    }

    private boolean hasPresignEndpoint() {
        return this.presignEndpoint != null;
    }

    private String resolvePresignedUrl(String rawPresignedUrl) {
        return hasPresignEndpoint() ? rawPresignedUrl : applyDomain(rawPresignedUrl, this.domain);
    }

    private String applyDomain(String rawUrl, String customDomain) {
        if (customDomain == null || customDomain.isBlank()) {
            return rawUrl;
        }
        try {
            URI originalUri = URI.create(rawUrl);
            String domainPrefix = customDomain.trim();
            if (domainPrefix.endsWith("/")) {
                domainPrefix = domainPrefix.substring(0, domainPrefix.length() - 1);
            }
            String path = originalUri.getRawPath() != null ? originalUri.getRawPath() : "";
            String query = originalUri.getRawQuery() != null ? "?" + originalUri.getRawQuery() : "";
            return domainPrefix + path + query;
        } catch (Exception e) {
            return rawUrl;
        }
    }

    private boolean isHiddenOrSystemKey(String key, String prefix) {
        if (key == null || key.isBlank()) {
            return false;
        }
        String relKey = (prefix != null && !prefix.isBlank() && key.startsWith(prefix))
                ? key.substring(prefix.length())
                : key;
        while (relKey.startsWith("/")) {
            relKey = relKey.substring(1);
        }
        for (String seg : relKey.split("/")) {
            if (seg.startsWith(".") || "desktop.ini".equalsIgnoreCase(seg) || "thumbs.db".equalsIgnoreCase(seg)) {
                return true;
            }
        }
        return false;
    }

    private static String normalizeOptional(String raw) {
        return (raw != null && !raw.isBlank()) ? raw.trim() : null;
    }

    private static String resolveOptional(String preferred, String fallback) {
        String p = normalizeOptional(preferred);
        return p != null ? p : fallback;
    }

    /**
     * 释放底层连接池与预签名客户端：严格遵循所有权隔离，绝不越权关闭由 Spring 容器外部注入的共享 Bean
     */
    @Override
    public void close() {
        if (this.ownsClient && this.s3Client != null) {
            try {
                this.s3Client.close();
            } catch (Exception e) {
                log.debug("关闭自建 S3Client 客户端发生异常: {}", e.getMessage());
            }
        }
        if (this.ownsPresigner && this.s3Presigner != null) {
            try {
                this.s3Presigner.close();
            } catch (Exception e) {
                log.debug("关闭自建 S3Presigner 预签名器发生异常: {}", e.getMessage());
            }
        }
    }
}
