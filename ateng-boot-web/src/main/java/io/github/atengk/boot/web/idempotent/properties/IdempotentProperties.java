package io.github.atengk.boot.web.idempotent.properties;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.NestedConfigurationProperty;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.Errors;
import org.springframework.validation.Validator;

import java.time.Duration;

/**
 * 接口防重幂等运行时配置属性
 * 实现 Spring 原生 {@link Validator}，在启动期校验内存容量、清理周期、文件指纹体积上限与键前缀合法性
 *
 * @author Ateng
 * @since 2026-10-16
 */
@Data
@ConfigurationProperties(prefix = "ateng.boot.web.idempotent")
public class IdempotentProperties implements Validator {

    /**
     * 是否启用接口防重幂等切面与存储引擎
     */
    private boolean enabled = true;

    /**
     * 存储全局 Key 前缀
     */
    private String keyPrefix = "idempotent:";

    /**
     * 底层存储（Redis/Redisson）发生网络或驱动故障时是否降级放行（默认 false 阻断请求；true 记录告警并降级至内存存储）
     */
    private boolean failOpen = false;

    /**
     * 自动指纹模式下对 {@code MultipartFile} 执行有界流式 SHA-256 内容摘要的单文件体积上限（默认 4MB）。
     * 设为 {@code 0B} 或文件体积超过该上限时，自动降级为仅基于文件名、体积与 Content-Type 元数据生成指纹。
     */
    private DataSize maxMultipartFingerprintSize = DataSize.ofMegabytes(4);

    /**
     * 单机内存存储配置
     */
    @NestedConfigurationProperty
    private InMemory inMemory = new InMemory();

    @Override
    public boolean supports(Class<?> clazz) {
        return IdempotentProperties.class.isAssignableFrom(clazz);
    }

    @Override
    public void validate(Object target, Errors errors) {
        IdempotentProperties props = (IdempotentProperties) target;
        if (props.keyPrefix != null && (props.keyPrefix.indexOf('\r') >= 0 || props.keyPrefix.indexOf('\n') >= 0)) {
            errors.rejectValue("keyPrefix", "invalid.keyPrefix",
                    "ateng.boot.web.idempotent.key-prefix 不允许包含换行符");
        }
        if (props.maxMultipartFingerprintSize == null || props.maxMultipartFingerprintSize.isNegative()) {
            errors.rejectValue("maxMultipartFingerprintSize", "invalid.maxMultipartFingerprintSize",
                    "ateng.boot.web.idempotent.max-multipart-fingerprint-size 不能为空且不能为负数");
        }
        if (props.inMemory != null) {
            if (props.inMemory.getMaxCapacity() < 1) {
                errors.rejectValue("inMemory.maxCapacity", "invalid.inMemory.maxCapacity",
                        "ateng.boot.web.idempotent.in-memory.max-capacity 必须 >= 1");
            }
            Duration interval = props.inMemory.getCleanInterval();
            if (interval == null || interval.isZero() || interval.isNegative()) {
                errors.rejectValue("inMemory.cleanInterval", "invalid.inMemory.cleanInterval",
                        "ateng.boot.web.idempotent.in-memory.clean-interval 必须大于 0");
            }
        }
    }

    /**
     * 单机内存存储配置参数
     */
    @Data
    public static class InMemory {

        /**
         * 内存最大元素容量软上限（超过后触发主动过期淘汰与溢出剔除，防止 OOM，默认 100,000）
         */
        private int maxCapacity = 100_000;

        /**
         * 后台定期过期淘汰扫描周期
         */
        private Duration cleanInterval = Duration.ofSeconds(60);
    }
}
