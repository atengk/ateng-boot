package io.github.atengk.boot.realtime.group;

import io.github.atengk.boot.realtime.model.SessionKey;
import io.github.atengk.boot.realtime.session.RealtimeSession;
import io.github.atengk.boot.realtime.session.RealtimeSessionListener;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.socket.CloseStatus;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 实时通信客户端单机会话分组与频道订阅受管注册表
 * <p>
 * 全量使用 {@link ConcurrentHashMap#compute} / {@link ConcurrentHashMap#computeIfPresent} 桶锁原子维护正反向索引，
 * 彻底消除 {@code computeIfAbsent().add()} 与 {@code remove(k, emptySet)} 并发交错导致的孤立集合与成员蒸发缺陷；
 * 实现 {@link RealtimeSessionListener} 在会话断开时确定性排空名下所属分组。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-21
 */
@Slf4j
public class RealtimeGroupManager implements RealtimeSessionListener {

    /**
     * 房间/群组正向索引: groupId -> Set<SessionKey>
     */
    private final ConcurrentHashMap<String, Set<SessionKey>> groupSessions = new ConcurrentHashMap<>();

    /**
     * 会话所属群组反向索引: SessionKey -> Set<groupId>
     */
    private final ConcurrentHashMap<SessionKey, Set<String>> sessionGroups = new ConcurrentHashMap<>();

    /**
     * 将指定会话加入指定分组/房间
     */
    public boolean joinGroup(String groupId, SessionKey sessionKey) {
        if (groupId == null || groupId.isBlank() || sessionKey == null) {
            return false;
        }
        String cleanGroupId = groupId.trim();
        boolean[] added = {false};
        groupSessions.compute(cleanGroupId, (k, existing) -> {
            Set<SessionKey> set = existing != null ? existing : ConcurrentHashMap.newKeySet();
            added[0] = set.add(sessionKey);
            return set;
        });
        sessionGroups.compute(sessionKey, (k, existing) -> {
            Set<String> set = existing != null ? existing : ConcurrentHashMap.newKeySet();
            set.add(cleanGroupId);
            return set;
        });
        if (added[0]) {
            log.debug("[Realtime] 会话加入分组: groupId={}, sessionKey={}", cleanGroupId, sessionKey);
        }
        return added[0];
    }

    /**
     * 将指定会话移出指定分组/房间
     */
    public boolean leaveGroup(String groupId, SessionKey sessionKey) {
        if (groupId == null || groupId.isBlank() || sessionKey == null) {
            return false;
        }
        String cleanGroupId = groupId.trim();
        boolean[] removed = {false};
        groupSessions.computeIfPresent(cleanGroupId, (k, existing) -> {
            removed[0] = existing.remove(sessionKey);
            return existing.isEmpty() ? null : existing;
        });
        sessionGroups.computeIfPresent(sessionKey, (k, existing) -> {
            existing.remove(cleanGroupId);
            return existing.isEmpty() ? null : existing;
        });
        if (removed[0]) {
            log.debug("[Realtime] 会话离开分组: groupId={}, sessionKey={}", cleanGroupId, sessionKey);
        }
        return removed[0];
    }

    /**
     * 将指定会话从其加入的所有分组中一次性注销移出
     */
    public Set<String> leaveAllGroups(SessionKey sessionKey) {
        if (sessionKey == null) {
            return Collections.emptySet();
        }
        Set<String> groups = sessionGroups.remove(sessionKey);
        if (groups == null || groups.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> snapshot = new HashSet<>(groups);
        for (String groupId : snapshot) {
            groupSessions.computeIfPresent(groupId, (k, existing) -> {
                existing.remove(sessionKey);
                return existing.isEmpty() ? null : existing;
            });
        }
        log.debug("[Realtime] 会话排空所属全量分组: sessionKey={}, groupCount={}", sessionKey, snapshot.size());
        return Collections.unmodifiableSet(snapshot);
    }

    /**
     * 获取指定群组名下的所有会话坐标（空安全，绝不返回 null）
     */
    public Set<SessionKey> getGroupSessions(String groupId) {
        if (groupId == null || groupId.isBlank()) {
            return Collections.emptySet();
        }
        Set<SessionKey> members = groupSessions.get(groupId.trim());
        if (members == null || members.isEmpty()) {
            return Collections.emptySet();
        }
        return Collections.unmodifiableSet(new HashSet<>(members));
    }

    /**
     * 获取指定群组的成员在线连接数
     */
    public int getGroupMemberCount(String groupId) {
        if (groupId == null || groupId.isBlank()) {
            return 0;
        }
        Set<SessionKey> members = groupSessions.get(groupId.trim());
        return members != null ? members.size() : 0;
    }

    /**
     * 获取指定会话已加入的所有分组标识集合
     */
    public Set<String> getSessionGroups(SessionKey sessionKey) {
        if (sessionKey == null) {
            return Collections.emptySet();
        }
        Set<String> groups = sessionGroups.get(sessionKey);
        if (groups == null || groups.isEmpty()) {
            return Collections.emptySet();
        }
        return Collections.unmodifiableSet(new HashSet<>(groups));
    }

    /**
     * {@link #getSessionGroups(SessionKey)} 的语义别名（空安全，绝不返回 null）
     */
    public Set<String> getGroupsBySession(SessionKey sessionKey) {
        return getSessionGroups(sessionKey);
    }

    /**
     * 获取当前节点全量活跃分组标识集合
     */
    public Set<String> getAllGroupIds() {
        if (groupSessions.isEmpty()) {
            return Collections.emptySet();
        }
        return Collections.unmodifiableSet(new HashSet<>(groupSessions.keySet()));
    }

    /**
     * 解散指定群组/房间，移出本节点名下所有成员会话（分布式子类中同时删除 Redis 群组索引）
     */
    public Set<SessionKey> dismissGroup(String groupId) {
        return dismissGroupMemoryOnly(groupId);
    }

    /**
     * 仅在本节点内存中解散指定群组（专供远端节点接收 {@code DISMISS_GROUP} 广播时调用，严禁重复删除远端 Redis 误伤重建群组）
     */
    public Set<SessionKey> dismissGroupLocally(String groupId) {
        return dismissGroupMemoryOnly(groupId);
    }

    protected final Set<SessionKey> dismissGroupMemoryOnly(String groupId) {
        if (groupId == null || groupId.isBlank()) {
            return Collections.emptySet();
        }
        String cleanGroupId = groupId.trim();
        Set<SessionKey> members = groupSessions.remove(cleanGroupId);
        if (members == null || members.isEmpty()) {
            return Collections.emptySet();
        }
        Set<SessionKey> snapshot = new HashSet<>(members);
        for (SessionKey sessionKey : snapshot) {
            sessionGroups.computeIfPresent(sessionKey, (k, existing) -> {
                existing.remove(cleanGroupId);
                return existing.isEmpty() ? null : existing;
            });
        }
        log.debug("[Realtime] 本地解散分组: groupId={}, memberCount={}", cleanGroupId, snapshot.size());
        return Collections.unmodifiableSet(snapshot);
    }

    /**
     * 获取全集群指定群组的在线成员总数（单机保底实现，返回当前单机节点数量）
     */
    public int getClusterGroupMemberCount(String groupId) {
        return getGroupMemberCount(groupId);
    }

    /**
     * 获取全集群指定群组名下的所有会话坐标集合（单机保底实现，返回当前单机节点成员）
     */
    public Set<SessionKey> getClusterGroupMembers(String groupId) {
        return getGroupSessions(groupId);
    }

    /**
     * 清空全量分组信息
     */
    public void clear() {
        groupSessions.clear();
        sessionGroups.clear();
    }

    @Override
    public void onSessionClosed(RealtimeSession session) {
        if (session != null) {
            leaveAllGroups(session.getSessionKey());
        }
    }

    @Override
    public void onSessionClosed(RealtimeSession session, CloseStatus status) {
        onSessionClosed(session);
    }
}
