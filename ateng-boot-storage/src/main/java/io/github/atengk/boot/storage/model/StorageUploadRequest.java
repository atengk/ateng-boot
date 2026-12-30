package io.github.atengk.boot.storage.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.InputStream;
import java.util.Map;

/**
 * 统一文件上传请求对象
 * 收敛路径、流载荷、MIME 类型、用户自定义元数据、访问权限及覆盖控制参数
 *
 * @author Ateng
 * @since 2026-11-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class StorageUploadRequest {

    /**
     * 目标对象相对路径（如 2026/11/14/avatar.png）
     */
    private String path;

    /**
     * 对象内容输入流
     */
    private InputStream inputStream;

    /**
     * MIME 内容类型（为空时由驱动自动推导）
     */
    private String contentType;

    /**
     * 数据流字节大小（未知时传 {@code -1}）
     */
    @Builder.Default
    private long size = -1L;

    /**
     * 用户自定义元数据键值对
     */
    private Map<String, String> userMetadata;

    /**
     * 是否赋予公共读取权限
     */
    private boolean publicRead;

    /**
     * 当目标对象已存在时是否允许覆盖写入（默认 {@code true}）
     */
    @Builder.Default
    private boolean overwrite = true;

    /**
     * 对象级存储类别覆盖值（可选，如 STANDARD、STANDARD_IA、GLACIER；为空时遵循驱动默认配置）
     */
    private String storageClass;

    /**
     * 对象级服务端加密算法覆盖值（可选，如 AES256、aws:kms；为空时遵循驱动默认配置）
     */
    private String serverSideEncryption;

    /**
     * 对象级 KMS 密钥标识覆盖值（可选，配合 aws:kms 使用；为空时遵循驱动默认配置）
     */
    private String kmsKeyId;

    /**
     * 对象响应缓存控制头（可选，如 {@code public, max-age=31536000, immutable}）
     */
    private String cacheControl;

    /**
     * 对象默认内容处置头（可选，如 {@code attachment; filename="report.pdf"}）
     */
    private String contentDisposition;

    /**
     * 对象级业务标签键值对（可选，S3 优先随上传单次 RTT 原子写入）
     */
    private Map<String, String> tags;

    /**
     * 期望内容十六进制摘要值（可选；非空时边上传边零拷贝计算哈希，不匹配时清理并抛出 {@code STORAGE_HASH_MISMATCH}）
     */
    private String expectedHash;

    /**
     * 端到端完整性校验散列算法（仅在 {@link #expectedHash} 非空时生效，默认 {@link HashAlgorithm#SHA256}）
     */
    @Builder.Default
    private HashAlgorithm hashAlgorithm = HashAlgorithm.SHA256;

}
