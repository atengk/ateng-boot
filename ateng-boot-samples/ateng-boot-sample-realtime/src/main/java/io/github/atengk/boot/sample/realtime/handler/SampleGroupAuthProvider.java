package io.github.atengk.boot.sample.realtime.handler;

import io.github.atengk.boot.realtime.group.RealtimeGroupAuthProvider;
import io.github.atengk.boot.realtime.session.RealtimeSession;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 样例应用群组主动订阅权限校验 SPI 实现
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Slf4j
@Component
public class SampleGroupAuthProvider implements RealtimeGroupAuthProvider {

    @Override
    public boolean canJoin(RealtimeSession session, String groupId) {
        if (session == null || groupId == null || groupId.isBlank()) {
            return false;
        }
        String normalizedGroup = groupId.trim();
        if (normalizedGroup.startsWith("admin:") || normalizedGroup.startsWith("secret:")) {
            log.warn("[Sample-GroupAuth] 拒绝订阅高敏内部群组: groupId={}, sessionKey={}",
                    normalizedGroup, session.getSessionKey());
            return false;
        }
        if (normalizedGroup.startsWith("screen:")) {
            return session.hasScope("screen:view")
                    && (session.hasScope("screen:all") || session.hasScope(normalizedGroup));
        }
        return !session.isReadOnly();
    }

    @Override
    public boolean canLeave(RealtimeSession session, String groupId) {
        return !"screen:locked".equals(groupId);
    }
}
