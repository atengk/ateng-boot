package io.github.atengk.boot.realtime.spi;

import io.github.atengk.boot.realtime.model.RealtimeMessage;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 实时通信离线消息持久化暂存与补发 SPI 扩展点
 * <p>
 * 保持单租户签名 100% 向后兼容，并扩展多租户隔离重载与批量顺序回存（{@link #restoreOfflineMessages}）；
 * {@link #getOfflineMessagesSince(Object, Long, String)} 严格区分 10~13 位纪元毫秒时间戳与 16~20 位 Snowflake ID，
 * 避免已被淘汰的 Snowflake {@code Last-Event-ID} 被误解析为超大毫秒戳导致全量增量消息静默丢失。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-21
 */
public interface RealtimeOfflineMessageProvider {

    /**
     * 暂存目标用户的离线消息
     */
    void saveOfflineMessage(Object userId, RealtimeMessage<?> message);

    /**
     * 暂存指定租户作用域下目标用户的离线消息（默认透传单租户签名，支持 tenant-isolated 的实现按需覆写）
     */
    default void saveOfflineMessage(Object userId, Long tenantId, RealtimeMessage<?> message) {
        saveOfflineMessage(userId, message);
    }

    /**
     * 一次性原子拉取并清空目标用户的离线暂存消息
     */
    List<RealtimeMessage<?>> pullAndClearOfflineMessages(Object userId);

    /**
     * 一次性原子拉取并清空指定租户作用域下目标用户的离线暂存消息
     */
    default List<RealtimeMessage<?>> pullAndClearOfflineMessages(Object userId, Long tenantId) {
        return pullAndClearOfflineMessages(userId);
    }

    /**
     * 建连补发中途断连时按原顺序与原时间戳批量回存未投递消息
     */
    default void restoreOfflineMessages(Object userId, Long tenantId, List<RealtimeMessage<?>> messages) {
        if (userId == null || messages == null || messages.isEmpty()) {
            return;
        }
        for (RealtimeMessage<?> msg : messages) {
            if (msg != null) {
                saveOfflineMessage(userId, tenantId, msg);
            }
        }
    }

    /**
     * 只读获取目标用户的离线暂存消息（不执行清空，支持 CQS 幂等查询）
     */
    default List<RealtimeMessage<?>> getOfflineMessages(Object userId) {
        return Collections.emptyList();
    }

    /**
     * 只读获取指定租户作用域下目标用户的离线暂存消息
     */
    default List<RealtimeMessage<?>> getOfflineMessages(Object userId, Long tenantId) {
        return getOfflineMessages(userId);
    }

    /**
     * 根据起始时间戳（不含）只读获取指定用户的增量离线消息
     */
    default List<RealtimeMessage<?>> getOfflineMessagesSince(Object userId, long fromTimestamp) {
        return Collections.emptyList();
    }

    /**
     * 根据起始时间戳（不含）只读获取指定租户作用域下目标用户的增量离线消息
     */
    default List<RealtimeMessage<?>> getOfflineMessagesSince(Object userId, Long tenantId, long fromTimestamp) {
        return getOfflineMessagesSince(userId, fromTimestamp);
    }

    /**
     * 根据客户端上报的 Last-Event-ID 只读获取指定用户的增量离线消息
     */
    default List<RealtimeMessage<?>> getOfflineMessagesSince(Object userId, String lastEventId) {
        return getOfflineMessagesSince(userId, null, lastEventId);
    }

    /**
     * 根据客户端上报的 Last-Event-ID 只读获取指定租户作用域下目标用户的增量离线消息
     * <p>
     * 优先在当前未过期队列中按消息 ID 精确锚定游标并截取后续增量；未命中时严格区分：
     * <ul>
     *     <li>{@code 0} 或 10~13 位纪元毫秒戳：按时间戳范围增量检索；</li>
     *     <li>16~20 位纯数字 Snowflake ID（说明基准消息已被 FIFO 淘汰或过期）：回退返回当前队列全部未过期消息，防止全量丢增量；</li>
     *     <li>其他非数字未知标识：安全返回空列表。</li>
     * </ul>
     * </p>
     */
    default List<RealtimeMessage<?>> getOfflineMessagesSince(Object userId, Long tenantId, String lastEventId) {
        if (lastEventId == null || lastEventId.isBlank()) {
            return getOfflineMessages(userId, tenantId);
        }
        String trimmedId = lastEventId.trim();
        List<RealtimeMessage<?>> all = getOfflineMessages(userId, tenantId);
        if (all != null && !all.isEmpty()) {
            for (int i = 0; i < all.size(); i++) {
                RealtimeMessage<?> msg = all.get(i);
                if (trimmedId.equals(msg.getId())) {
                    if (i + 1 < all.size()) {
                        return Collections.unmodifiableList(new ArrayList<>(all.subList(i + 1, all.size())));
                    }
                    return Collections.emptyList();
                }
            }
        }
        if (isAllDigits(trimmedId)) {
            int len = trimmedId.length();
            if (len >= 16 && len <= 20) {
                // 已被淘汰的 18~19 位 Snowflake ID，不再误当毫秒戳比较（避免 score > 1.87e18 全丢增量），回退全部未过期消息
                return all != null ? all : Collections.emptyList();
            }
            if ("0".equals(trimmedId) || (len >= 10 && len <= 13)) {
                try {
                    long timestamp = Long.parseLong(trimmedId);
                    return getOfflineMessagesSince(userId, tenantId, timestamp);
                } catch (NumberFormatException ignored) {
                    return Collections.emptyList();
                }
            }
        }
        return Collections.emptyList();
    }

    /**
     * 清空目标用户的离线暂存消息
     */
    default void clearOfflineMessages(Object userId) {
    }

    /**
     * 清空指定租户作用域下目标用户的离线暂存消息
     */
    default void clearOfflineMessages(Object userId, Long tenantId) {
        clearOfflineMessages(userId);
    }

    /**
     * 获取指定用户当前暂存的离线消息总数
     */
    int getOfflineMessageCount(Object userId);

    /**
     * 获取指定租户作用域下目标用户当前暂存的离线消息总数
     */
    default int getOfflineMessageCount(Object userId, Long tenantId) {
        return getOfflineMessageCount(userId);
    }

    private static boolean isAllDigits(String s) {
        if (s == null || s.isEmpty()) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }
}
