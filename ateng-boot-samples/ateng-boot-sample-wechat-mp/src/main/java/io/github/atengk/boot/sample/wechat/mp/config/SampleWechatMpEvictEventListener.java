package io.github.atengk.boot.sample.wechat.mp.config;

import io.github.atengk.boot.sample.wechat.mp.vo.ConfigEvictEventVO;
import io.github.atengk.boot.wechat.mp.event.WechatMpConfigEvictedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedDeque;

/**
 * 零凭据 {@link WechatMpConfigEvictedEvent} 领域事件监听器
 * 缓存最近 20 条热驱逐记录供管理演示接口回查与集成测试断言
 *
 * @author Ateng
 * @since 2026-12-24
 */
@Component
public class SampleWechatMpEvictEventListener {

    private static final int MAX_EVENTS = 20;

    private final ConcurrentLinkedDeque<ConfigEvictEventVO> recentEvents = new ConcurrentLinkedDeque<>();

    @EventListener
    public void onEvicted(WechatMpConfigEvictedEvent event) {
        if (event == null) {
            return;
        }
        ConfigEvictEventVO vo = ConfigEvictEventVO.builder()
                .appKey(event.getAppKey())
                .appId(event.getAppId())
                .clearAll(event.isClearAll())
                .accessTokenEvicted(event.isAccessTokenEvicted())
                .fromCluster(event.isFromCluster())
                .timestamp(Instant.now().toEpochMilli())
                .build();
        recentEvents.addFirst(vo);
        while (recentEvents.size() > MAX_EVENTS) {
            recentEvents.pollLast();
        }
    }

    /**
     * 获取最近收到的驱逐事件不可变快照
     *
     * @return 按时间倒序排列的事件列表
     */
    public List<ConfigEvictEventVO> getRecentEvents() {
        return Collections.unmodifiableList(new ArrayList<>(recentEvents));
    }

    /**
     * 清空已记录的事件快照
     */
    public void clear() {
        recentEvents.clear();
    }
}
