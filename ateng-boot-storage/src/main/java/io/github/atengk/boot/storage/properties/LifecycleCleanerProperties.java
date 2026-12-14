package io.github.atengk.boot.storage.properties;

import lombok.Data;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * 通用前缀对象 TTL 生命周期过期清理配置属性
 * 默认关闭（enabled = false），支持配置多条按前缀与过期时长（maxAge）清理的规则、分批删除上限与并发防重入参数
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
public class LifecycleCleanerProperties {

    /**
     * 是否启用通用前缀对象 TTL 过期清理后台定时任务（默认 false，显式开启生效）
     */
    private boolean enabled = false;

    /**
     * 后台定时扫描周期（默认 1 小时）
     */
    private Duration interval = Duration.ofHours(1);

    /**
     * 应用启动后首次执行清理任务的延迟时间（默认 1 分钟）
     */
    private Duration initialDelay = Duration.ofMinutes(1);

    /**
     * 启动阶段校验到非法前缀或非法 TTL 规则时是否快速失败抛异常阻断启动（默认 true）
     */
    private boolean failFastOnInvalidRule = true;

    /**
     * Local 驱动清理超期对象后是否同步回收规则前缀内部的空子目录（默认 true）
     */
    private boolean pruneEmptyDirectories = true;

    /**
     * 默认单批次删除对象上限（默认 500，S3 驱动内部自动收敛不超过 1000）
     */
    private int defaultBatchSize = 500;

    /**
     * 单轮扫描单条规则允许删除的最大对象数量（<= 0 表示不限制）
     */
    private int maxDeletePerRun = 0;

    /**
     * 协同分布式锁 SPI 时的锁租约时长（默认 10 分钟）
     */
    private Duration lockLeaseTime = Duration.ofMinutes(10);

    /**
     * 可配置的前缀 TTL 过期清理规则清单
     */
    private List<PrefixRule> rules = new ArrayList<>();

    /**
     * 单条前缀对象 TTL 清理规则配置项
     */
    @Data
    public static class PrefixRule {

        /**
         * 规则名称（可选，便于日志与可观测追踪）
         */
        private String name;

        /**
         * 目标存储源标识（可选；为空时对所有已注册存储源执行该规则）
         */
        private String source;

        /**
         * 目标对象存储安全子前缀（必填，如 "temp/export/"，禁止根路径或路径穿越）
         */
        private String prefix;

        /**
         * 对象最大存活寿命（必填且必须大于 0；lastModified 早于 now - maxAge 时判定过期）
         */
        private Duration maxAge;

        /**
         * 是否启用本条清理规则（默认 true）
         */
        private boolean enabled = true;

        /**
         * 规则级覆盖单批删除大小（为空时回退至 {@link LifecycleCleanerProperties#defaultBatchSize}）
         */
        private Integer batchSize;

        /**
         * 规则级覆盖单轮最大删除数（为空时回退至 {@link LifecycleCleanerProperties#maxDeletePerRun}）
         */
        private Integer maxDeletePerRun;

        /**
         * 规则级覆盖是否清理空子目录（为空时回退至 {@link LifecycleCleanerProperties#pruneEmptyDirectories}）
         */
        private Boolean pruneEmptyDirectories;
    }
}
