package io.github.atengk.boot.sms.limiter;

import java.io.Serializable;
import java.util.Collections;
import java.util.List;

/**
 * 短信滑动窗口频控预扣凭证
 * <p>
 * 封装单次 {@link SmsRateLimiter#acquireWithPermit} 实际写入的频控键与成员标识，
 * 用于短信发送明确失败时精准回滚当次预扣配额（不影响并发其它请求）。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-07
 */
public final class SmsRateLimitPermit implements Serializable {

    private static final long serialVersionUID = 1L;
    private static final SmsRateLimitPermit EMPTY = new SmsRateLimitPermit(Collections.emptyList());

    private final List<PermitEntry> entries;

    public SmsRateLimitPermit(List<PermitEntry> entries) {
        this.entries = entries == null || entries.isEmpty()
                ? Collections.emptyList()
                : List.copyOf(entries);
    }

    /**
     * 返回空凭证（无任何需要回滚的记录）
     *
     * @return 空凭证实例
     */
    public static SmsRateLimitPermit empty() {
        return EMPTY;
    }

    /**
     * 获取本次预扣的所有明细项
     *
     * @return 不可变预扣明细列表
     */
    public List<PermitEntry> getEntries() {
        return entries;
    }

    /**
     * 判断当前凭证是否为空
     *
     * @return true 表示未包含任何预扣条目
     */
    public boolean isEmpty() {
        return entries.isEmpty();
    }

    /**
     * 单条限流窗口写入明细
     *
     * @param key       底层存储键（内存键或完整 Redis Key）
     * @param memberId  Redis ZSet 唯一成员标识（内存实现可为空）
     * @param timestamp 写入时间戳（毫秒）
     */
    public record PermitEntry(String key, String memberId, long timestamp) implements Serializable {
    }
}
