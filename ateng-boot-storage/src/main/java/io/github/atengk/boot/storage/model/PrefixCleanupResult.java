package io.github.atengk.boot.storage.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * 单条前缀规则 TTL 过期对象清理结果模型
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class PrefixCleanupResult implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 执行清理的存储源标识（默认单源时可能为 "default" 或规则绑定源名）
     */
    private String source;

    /**
     * 规范化后的生命周期清理安全目录前缀（始终以 "/" 结尾）
     */
    private String prefix;

    /**
     * 本次扫描匹配到的有效文件对象总数
     */
    private long scannedCount;

    /**
     * 本次判定已超期且纳入清理批次的对象数量
     */
    private long expiredCount;

    /**
     * 本次实际成功删除的对象数量
     */
    private long deletedCount;

    /**
     * 本次删除失败的对象数量（单条失败不阻断后续批次）
     */
    private long failedCount;

    /**
     * 本次在前缀目录内部安全回收的空子目录数量
     */
    private long prunedDirectoryCount;

    /**
     * 是否因达到单轮最大删除上限而提前截断（为 true 时表示仍有待清理对象需下轮继续）
     */
    private boolean truncated;

    /**
     * 本次前缀规则清理执行耗时（毫秒）
     */
    private long elapsedMillis;
}
