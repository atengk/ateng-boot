package io.github.atengk.boot.excel.properties;

import io.github.atengk.boot.core.enums.AsyncExecutionMode;
import io.github.atengk.boot.excel.enums.AsyncOwnerIsolation;
import lombok.Data;
import org.springframework.boot.context.properties.NestedConfigurationProperty;

import java.time.Duration;

/**
 * Excel 异步导出任务配置属性
 *
 * @author Ateng
 * @since 2026-10-17
 */
@Data
public class ExcelAsyncExportProperties {

    /**
     * 是否启用异步导出中心（默认 true）
     */
    private boolean enabled = true;

    /**
     * 异步导出文件临时存放目录（留空时使用系统临时目录下的 ateng-excel-async 目录）
     */
    private String tempDir;

    /**
     * 异步导出下载链接前缀（默认 "/api/excel/async-download?taskId="）
     */
    private String downloadUrlPrefix = "/api/excel/async-download?taskId=";

    /**
     * 临时文件默认保留过期时长（默认 24h，支持 24h、1d 等标准 Duration 格式）
     */
    private Duration retentionPeriod = Duration.ofHours(24);

    /**
     * 任务单次执行租约超时时间（默认 30m，执行中定期自动续期，节点宕机超期后查询自动原子标记为 FAILED）
     */
    private Duration leaseTimeout = Duration.ofMinutes(30);

    /**
     * 单机内存任务中心最大保留任务数上限（默认 10,000，底层基于 Core ConcurrentLruCache 淘汰防 OOM）
     */
    private int maxMemoryTasks = 10_000;

    /**
     * 异步执行器线程模型（默认 AUTO：JDK 21+ 且开启虚拟线程时自动切虚拟线程，否则使用受管平台线程池）
     */
    private AsyncExecutionMode executionMode = AsyncExecutionMode.AUTO;

    /**
     * 任务查询、取消与下载的属主隔离策略（默认 NONE 保持向后兼容；多租户生产环境推荐配置 TENANT 或 USER_AND_TENANT）
     */
    private AsyncOwnerIsolation ownerIsolation = AsyncOwnerIsolation.NONE;

    /**
     * Redis 分布式任务中心配置
     */
    @NestedConfigurationProperty
    private ExcelAsyncExportRedisProperties redis = new ExcelAsyncExportRedisProperties();

    /**
     * 异步执行线程池核心线程数（默认 4）
     */
    private int corePoolSize = 4;

    /**
     * 异步执行线程池最大线程数（默认 8）
     */
    private int maxPoolSize = 8;

    /**
     * 任务等待队列容量（默认 200）
     */
    private int queueCapacity = 200;
}
