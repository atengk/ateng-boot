package io.github.atengk.boot.storage.util;

import io.github.atengk.boot.storage.exception.StorageException;
import io.github.atengk.boot.storage.exception.StorageResultCode;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * S3 分片上传集群无状态自包含签名 Token 工具
 * <p>
 * 支持将目标路径 {@code cleanPath} 与云端 {@code rawS3UploadId} 安全签名为防篡改的 Base64Url 字符串，
 * 破除多 Pod / K8s 集群扩缩容环境下的本地内存 Session 黏性与集群漂移故障。
 * </p>
 * <ul>
 *     <li><b>V2 编码格式（默认签发）</b>：{@code Base64Url("v2:" + Base64Url(cleanPath) + "." + Base64Url(rawUploadId) + "." + hmac)}，
 *     免疫路径或原生 uploadId 中包含 {@code ::} 等特殊分隔符引发的拆段碰撞；</li>
 *     <li><b>V1 向下兼容解码</b>：平滑识别历史滚动发布期间签发的 {@code cleanPath::rawUploadId::hmac} 三段式 Token。</li>
 * </ul>
 *
 * @author Ateng
 * @since 2026-10-20
 */
public final class S3ChunkTokenUtil {

    private static final String V1_SEPARATOR = "::";
    private static final String V2_PREFIX = "v2:";
    private static final String V2_SEPARATOR = ".";

    private S3ChunkTokenUtil() {
    }

    /**
     * 将 {@code cleanPath} 与 {@code rawS3UploadId} 编码为带有 HMAC-SHA256 防篡改签名的 V2 无状态 Token
     *
     * @param cleanPath     清洗后的存储相对路径
     * @param rawS3UploadId S3 底层返回的原生 uploadId
     * @param secretKey     用于 HMAC-SHA256 签名的密钥
     * @return URL 安全的 Base64 无状态 Token 字符串
     */
    public static String encode(String cleanPath, String rawS3UploadId, String secretKey) {
        if (cleanPath == null || cleanPath.isBlank()) {
            throw new StorageException(StorageResultCode.INVALID_PATH, "编码分片 Token 失败：目标路径不能为空");
        }
        if (rawS3UploadId == null || rawS3UploadId.isBlank()) {
            throw new StorageException(StorageResultCode.INVALID_PATH, "编码分片 Token 失败：S3 原生 uploadId 不能为空");
        }
        if (secretKey == null || secretKey.isBlank()) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "编码分片 Token 失败：签名密钥不能为空");
        }

        Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
        String encodedPath = encoder.encodeToString(cleanPath.getBytes(StandardCharsets.UTF_8));
        String encodedUploadId = encoder.encodeToString(rawS3UploadId.getBytes(StandardCharsets.UTF_8));
        String dataToSign = V2_PREFIX + encodedPath + V2_SEPARATOR + encodedUploadId;
        String hmac = StorageSecurityUtil.hmacSha256(dataToSign, secretKey);
        String payload = dataToSign + V2_SEPARATOR + hmac;

        return encoder.encodeToString(payload.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 解码并验证无状态 Token 的签名完整性（同时兼容 V2 与 V1 历史格式）
     *
     * @param token     待解码的 Base64Url Token
     * @param secretKey 用于 HMAC-SHA256 验签的密钥
     * @return 包含 {@code cleanPath} 与 {@code rawS3UploadId} 的 Token 模型
     * @throws StorageException 若 Token 为空、格式非法或签名已被篡改
     */
    public static S3ChunkToken decode(String token, String secretKey) {
        if (token == null || token.isBlank()) {
            throw new StorageException(StorageResultCode.INVALID_PATH, "分片上传会话标识 uploadId 不能为空");
        }
        if (secretKey == null || secretKey.isBlank()) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "解码分片 Token 失败：验签密钥不能为空");
        }

        String payload;
        try {
            byte[] bytes = Base64.getUrlDecoder().decode(token.trim());
            payload = new String(bytes, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw new StorageException(StorageResultCode.PRESIGNED_URL_INVALID,
                    "非法或损坏的分片上传 Token (Base64 解码失败): " + token, e);
        }

        if (payload.startsWith(V2_PREFIX)) {
            return decodeV2(payload, token, secretKey);
        }
        return decodeV1(payload, token, secretKey);
    }

    private static S3ChunkToken decodeV2(String payload, String rawToken, String secretKey) {
        String body = payload.substring(V2_PREFIX.length());
        String[] parts = body.split("\\.", -1);
        if (parts.length != 3) {
            throw new StorageException(StorageResultCode.PRESIGNED_URL_INVALID,
                    "分片上传 Token 格式不符合三段式规范: " + rawToken);
        }
        String encodedPath = parts[0];
        String encodedUploadId = parts[1];
        String hmac = parts[2];
        if (encodedPath.isBlank() || encodedUploadId.isBlank() || hmac.isBlank()) {
            throw new StorageException(StorageResultCode.PRESIGNED_URL_INVALID, "分片上传 Token 载荷字段缺失");
        }

        String dataToSign = V2_PREFIX + encodedPath + V2_SEPARATOR + encodedUploadId;
        if (!StorageSecurityUtil.verifyHmacSha256(dataToSign, secretKey, hmac)) {
            throw new StorageException(StorageResultCode.PRESIGNED_URL_INVALID, "分片上传 Token 签名无效或已被篡改");
        }

        try {
            Base64.Decoder decoder = Base64.getUrlDecoder();
            String path = new String(decoder.decode(encodedPath), StandardCharsets.UTF_8);
            String rawUploadId = new String(decoder.decode(encodedUploadId), StandardCharsets.UTF_8);
            if (path.isBlank() || rawUploadId.isBlank()) {
                throw new StorageException(StorageResultCode.PRESIGNED_URL_INVALID, "分片上传 Token 载荷字段缺失");
            }
            return new S3ChunkToken(path, rawUploadId);
        } catch (IllegalArgumentException e) {
            throw new StorageException(StorageResultCode.PRESIGNED_URL_INVALID,
                    "非法或损坏的分片上传 Token (Base64 解码失败): " + rawToken, e);
        }
    }

    private static S3ChunkToken decodeV1(String payload, String rawToken, String secretKey) {
        String[] parts = payload.split(V1_SEPARATOR, -1);
        if (parts.length != 3) {
            throw new StorageException(StorageResultCode.PRESIGNED_URL_INVALID,
                    "分片上传 Token 格式不符合三段式规范: " + rawToken);
        }

        String path = parts[0];
        String rawUploadId = parts[1];
        String hmac = parts[2];

        if (path.isBlank() || rawUploadId.isBlank() || hmac.isBlank()) {
            throw new StorageException(StorageResultCode.PRESIGNED_URL_INVALID, "分片上传 Token 载荷字段缺失");
        }

        String dataToSign = path + V1_SEPARATOR + rawUploadId;
        if (!StorageSecurityUtil.verifyHmacSha256(dataToSign, secretKey, hmac)) {
            throw new StorageException(StorageResultCode.PRESIGNED_URL_INVALID, "分片上传 Token 签名无效或已被篡改");
        }

        return new S3ChunkToken(path, rawUploadId);
    }

    /**
     * 自包含 Token 解码结果
     *
     * @param path        已清洗的目标存储路径
     * @param rawUploadId S3 原生 uploadId
     */
    public record S3ChunkToken(String path, String rawUploadId) {
    }
}
