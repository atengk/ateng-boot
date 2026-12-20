package io.github.atengk.boot.ai.properties;

import lombok.Data;

import java.time.Duration;

/**
 * AI 模型与向量注册表有界淘汰与生命周期强类型配置属性
 *
 * @author Ateng
 * @since 2026-12-16
 */
@Data
public class AiRegistryProperties {

    /**
     * 动态模型最大缓存数量上限（<= 0 表示不限制，默认 0；默认静态基础模型豁免淘汰）
     */
    private int maxSize = 0;

    /**
     * 动态模型空闲或存活过期时间（null 或 <= 0 表示不过期；默认静态基础模型豁免过期）
     */
    private Duration ttl;
}
