package io.github.atengk.boot.excel.async;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * Excel 异步导出任务模型
 * <p>
 * 封装任务标识、当前状态、生成进度、落盘路径及错误信息。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-17
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ExportTask implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 任务全局唯一 ID
     */
    private String taskId;

    /**
     * 任务名称或业务描述
     */
    private String taskName;

    /**
     * 任务状态（volatile 保证单机模式多线程轮询实时可见）
     */
    @Builder.Default
    private volatile ExportTaskStatus status = ExportTaskStatus.PENDING;

    /**
     * 执行进度百分比 (0 - 100)
     */
    @Builder.Default
    private volatile int progress = 0;

    /**
     * 存储相对路径标识（历史上曾存放物理路径，现已收敛为相对 storageKey，严禁暴露宿主机绝对路径）
     */
    private volatile String filePath;

    /**
     * 文件下载链接（若业务存储在 OSS 等可回填）
     */
    private volatile String downloadUrl;

    /**
     * 底层存储标识键（如本地相对路径 {@code yyyy/MM/dd/<taskId>.xlsx} 或 OSS ObjectKey）
     */
    private volatile String storageKey;

    /**
     * 执行租约超时时间（用于节点宕机或死任务探测）
     */
    private volatile LocalDateTime leaseExpireTime;

    /**
     * 生成的文件大小（字节数）
     */
    private volatile Long fileSize;

    /**
     * 失败原因描述
     */
    private volatile String errorMsg;

    /**
     * 任务提交时的操作用户 ID（供属主隔离策略校验，可为 null）
     */
    private String userId;

    /**
     * 任务提交时的所属租户 ID（供属主隔离策略校验，可为 null）
     */
    private String tenantId;

    /**
     * 任务提交时的全链路追踪 ID（MDC traceId，可为 null）
     */
    private String traceId;

    /**
     * 任务创建时间
     */
    @Builder.Default
    private LocalDateTime createTime = LocalDateTime.now();

    /**
     * 任务结束时间
     */
    private volatile LocalDateTime finishTime;
}
