package io.github.atengk.boot.storage.driver;

import io.github.atengk.boot.storage.properties.S3StorageProperties;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

/**
 * 云原生 S3 预签名客户端构建定制器 SPI
 * <p>
 * 允许业务方在 {@link S3Driver} 构建底层 {@code S3Presigner} 之前附加自定义凭证提供器、端点或签名配置。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
@FunctionalInterface
public interface S3PresignerCustomizer {

    /**
     * 定制底层 {@link S3Presigner.Builder}
     *
     * @param builder    AWS SDK S3 预签名客户端构建器（已完成基础配置装配）
     * @param properties 当前存储源对应的 S3 配置属性
     */
    void customize(S3Presigner.Builder builder, S3StorageProperties properties);
}
