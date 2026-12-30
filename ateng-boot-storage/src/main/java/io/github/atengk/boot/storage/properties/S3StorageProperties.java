package io.github.atengk.boot.storage.properties;

import lombok.Data;
import org.springframework.util.unit.DataSize;

import java.time.Duration;

/**
 * S3 兼容协议存储配置属性
 * 支持自建 MinIO、RustFS、AWS S3、阿里云 OSS、腾讯云 COS、华为云 OBS 等标准 S3 协议对象存储
 *
 * @author Ateng
 * @since 2026-10-17
 */
@Data
public class S3StorageProperties {

    /**
     * S3 服务端点 URL（例如 http://127.0.0.1:9000 或 https://oss-cn-hangzhou.aliyuncs.com）
     */
    private String endpoint;

    /**
     * 独立的预签名外链服务端点 URL（可选，例如公网反代地址 https://s3.example.com）
     * 用于容器内网连接 endpoint 与客户端公网直传域名分离场景；为空时默认回退使用 endpoint
     */
    private String presignEndpoint;

    /**
     * 目标存储桶名称（Bucket）
     */
    private String bucket;

    /**
     * 访问凭据 Access Key
     */
    private String accessKey;

    /**
     * 访问密钥 Secret Key
     */
    private String secretKey;

    /**
     * 临时安全令牌 Session Token（可选；配合 STS 临时凭证使用，非空时启用 {@code AwsSessionCredentials}）
     */
    private String sessionToken;

    /**
     * 地域标识（默认 us-east-1）
     */
    private String region = "us-east-1";

    /**
     * 是否启用路径样式访问（Path-style Access）
     * MinIO/RustFS 等自建存储推荐为 true；公有云如 AWS、阿里云通常推荐为 false（虚拟主机域名方式）
     */
    private boolean pathStyle = true;

    /**
     * 自定义访问域名或 CDN 加速域名（可选，用于拼接预签名外链）
     */
    private String domain;

    /**
     * HTTP 连接建立硬超时（默认 10 秒）
     */
    private Duration connectTimeout = Duration.ofSeconds(10);

    /**
     * 套接字数据读取等待超时（默认 30 秒）
     */
    private Duration socketTimeout = Duration.ofSeconds(30);

    /**
     * 单次 S3 API 调用总体硬超时（默认 60 秒）
     */
    private Duration apiCallTimeout = Duration.ofSeconds(60);

    /**
     * HTTP 连接池最大允许并发连接数（默认 50）
     */
    private int maxConnections = 50;

    /**
     * 从连接池租借获取空闲连接的最长等待超时（默认 10 秒）
     */
    private Duration connectionAcquisitionTimeout = Duration.ofSeconds(10);

    /**
     * 是否在存储桶不存在时自动探测并自愈建桶（默认 false）
     */
    private boolean autoCreateBucket = false;

    /**
     * 上传对象的默认存储类别（可选，如 STANDARD, STANDARD_IA, GLACIER）
     */
    private String defaultStorageClass;

    /**
     * 服务端加密默认算法（可选，如 AES256 或 aws:kms）
     */
    private String defaultServerSideEncryption;

    /**
     * 默认 KMS 加密密钥标识（可选；当服务端加密使用 {@code aws:kms} 时生效）
     */
    private String kmsKeyId;

    /**
     * 是否开启 AWS S3 Chunked Encoding 传输（可选；默认 {@code null} 遵循 SDK 行为，
     * 对接阿里云 OSS、腾讯云 COS 或部分轻量 S3 兼容服务出现签名不兼容时可显式设为 {@code false}）
     */
    private Boolean chunkedEncodingEnabled;

    /**
     * 是否开启 AWS S3 校验和验证（可选；默认 {@code null} 遵循 SDK 行为，按需关闭以适配老版本 S3 兼容网关）
     */
    private Boolean checksumValidationEnabled;

    /**
     * 未知流长自适应上传的单分片缓冲大小（默认 5MB，最小 5MB）
     */
    private DataSize multipartPartSize = DataSize.ofMegabytes(5);

    /**
     * 对象复制触发服务端分片复制（Multipart Copy）的体积阈值（默认 5GB，规避单请求 CopyObject 5GB 协议硬上限）
     */
    private DataSize multipartCopyThreshold = DataSize.ofGigabytes(5);

    /**
     * 服务端分片复制（Multipart Copy）单分片复制跨度大小（默认 100MB，最小 5MB）
     */
    private DataSize multipartCopyPartSize = DataSize.ofMegabytes(100);

    /**
     * HTTP 连接池空闲连接最大存活时长（默认 60 秒）
     */
    private Duration connectionMaxIdleTime = Duration.ofSeconds(60);

    /**
     * HTTP 连接池单个物理连接最大生命周期（默认 5 分钟，避免长连接遇对端 LB 静默回收导致重置）
     */
    private Duration connectionTimeToLive = Duration.ofMinutes(5);

    /**
     * HTTP 传输层是否启用 TCP Keep-Alive 探活（默认 true）
     */
    private boolean tcpKeepAlive = true;
}
