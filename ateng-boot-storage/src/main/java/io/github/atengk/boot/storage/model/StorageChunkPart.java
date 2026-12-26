package io.github.atengk.boot.storage.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

/**
 * 已上传分片明细模型
 * <p>
 * 用于大文件分片断点续传场景下查询服务端已成功落盘的分片清单，辅助客户端跳过已完成分片并校验完整性。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class StorageChunkPart {

    /**
     * 分片正序编号（1-based，从 1 开始）
     */
    private int chunkIndex;

    /**
     * 该分片物理字节大小（单位：字节）
     */
    private long size;

    /**
     * 分片内容摘要标识（S3 返回服务侧 Part ETag，Local 返回空或内容摘要）
     */
    private String etag;

    /**
     * 分片最后写入时间
     */
    private Instant lastModified;
}
