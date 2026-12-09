package io.github.atengk.boot.mail.properties;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.io.Serializable;
import java.time.Duration;

/**
 * 动态发信账号注册中心与集群热驱逐缓存配置属性
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
public class MailRegistryProperties implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 是否启用动态账号有界 LRU 缓存，默认 true
     */
    private boolean dynamicCacheEnabled = true;

    /**
     * 动态发信账号与底层 JavaMailSenderImpl LRU 缓存最大条目容量，默认 100
     */
    @Min(value = 1, message = "dynamicCacheMaxSize 必须大于或等于 1")
    private int dynamicCacheMaxSize = 100;

    /**
     * 动态账号缓存有效期（超时后自动过期并重新向 MailAccountProvider 加载；0 或 null 表示不按时长过期），默认 30 分钟
     */
    @ValidDuration(allowZero = true, message = "dynamicCacheTtl 不能为负数")
    private Duration dynamicCacheTtl = Duration.ofMinutes(30);

    /**
     * 存在 Redis 时是否启用 Pub/Sub 跨节点集群热驱逐广播，默认 true
     */
    private boolean evictPubSubEnabled = true;

    /**
     * Redis Pub/Sub 集群动态账号驱逐广播频道名
     */
    @NotBlank(message = "evictTopic 不能为空")
    private String evictTopic = "ateng:mail:account:evict";
}
