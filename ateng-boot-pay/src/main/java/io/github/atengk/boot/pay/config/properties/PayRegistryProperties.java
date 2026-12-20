package io.github.atengk.boot.pay.config.properties;

import lombok.Data;

import java.io.Serializable;
import java.time.Duration;

/**
 * 多商户多应用命名注册表动态加载与防串户策略配置属性
 *
 * @author Ateng
 * @since 2026-12-16
 */
@Data
public class PayRegistryProperties implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 当显式路由键与上下文/租户均未命中具体商户时，是否允许回退到全局默认商户（默认 true 向后兼容）。
     * 多租户严格隔离场景建议设为 false，未命中即 Fail-Closed 抛出未配置异常以严防资金串户。
     */
    private boolean fallbackToDefault = true;

    /**
     * 动态加载商户配置本地 LRU 缓存最大容量上限（<= 0 时关闭动态缓存，每次透传 Provider），默认 1024
     */
    private int dynamicCacheMaxSize = 1024;

    /**
     * 动态加载商户配置缓存过期时长（null 或 <= 0 表示不过期，仅按 LRU 容量淘汰），默认 30 分钟
     */
    private Duration dynamicCacheTtl = Duration.ofMinutes(30);

    /**
     * 动态加载未命中（返回空）时的短时负缓存过期时长（null 或 <= 0 表示关闭负缓存），默认 30 秒
     */
    private Duration negativeCacheTtl = Duration.ofSeconds(30);

    /**
     * 判断是否启用动态缓存
     *
     * @return true 表示启用有界 LRU 动态缓存
     */
    public boolean isDynamicCacheEnabled() {
        return dynamicCacheMaxSize > 0;
    }
}
