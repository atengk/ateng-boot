package io.github.atengk.boot.storage.driver;

import io.github.atengk.boot.storage.properties.S3StorageProperties;
import software.amazon.awssdk.services.s3.S3ClientBuilder;

/**
 * 云原生 S3 客户端构建定制器 SPI
 * <p>
 * 允许业务方在 {@link S3Driver} 构建底层 {@code S3Client} 之前以非侵入方式附加自定义配置
 * （例如私有 CA/自签名 TLS 证书、HTTP 代理、重试退避策略或观测拦截器）。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
@FunctionalInterface
public interface S3ClientCustomizer {

    /**
     * 定制底层 {@link S3ClientBuilder}
     *
     * @param builder    AWS SDK S3 客户端构建器（已完成基础配置装配）
     * @param properties 当前存储源对应的 S3 配置属性
     */
    void customize(S3ClientBuilder builder, S3StorageProperties properties);
}
