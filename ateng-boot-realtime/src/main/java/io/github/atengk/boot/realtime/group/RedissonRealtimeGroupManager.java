package io.github.atengk.boot.realtime.group;

import io.github.atengk.boot.realtime.cluster.ClusterNodeHeartbeatSupport;
import io.github.atengk.boot.realtime.cluster.RealtimeRedisKeyResolver;
import io.github.atengk.boot.realtime.model.SessionKey;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.BatchOptions;
import org.redisson.api.RBatch;
import org.redisson.api.RSet;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.springframework.beans.factory.DisposableBean;

import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 基于 Redisson 的分布式三向 Set 群组与频道会话管理器
 * <p>
 * 在继承 {@link RealtimeGroupManager} 单机原子内存索引基础上，维护三类受 {@link RealtimeRedisKeyResolver} 隔离的 Redis Set：
 * <ul>
 *     <li>正向成员索引：{@code group:{groupId}} 存储 {@code SessionKey.format()}；</li>
 *     <li>反向所属索引：{@code session:{sessionKey}:groups} 存储 {@code groupId}；</li>
 *     <li>节点归属索引：{@code node-group-sessions:{nodeId}} 存储本节点持有的群组会话坐标，
 *         在节点 {@code kill -9} 异常宕机时由集群心跳巡检触发 {@link #cleanupDeadNodeGroups(String)} 级联清场，杜绝 Redis 永久残留。</li>
 * </ul>
 * 批清理与大群解散采用 {@link RBatch} Pipeline 降低网络 RTT；覆写 {@link #dismissGroupLocally(String)} 避免远端重复删键误伤重建群组；
 * 实现 {@link DisposableBean} 保障停机幂等清理。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-29
 */
@Slf4j
public class RedissonRealtimeGroupManager extends RealtimeGroupManager implements DisposableBean {

    private static final int BATCH_CHUNK_SIZE = 200;

    private final RedissonClient redissonClient;
    private final RealtimeProperties properties;
    private final RealtimeRedisKeyResolver keyResolver;
    private final String nodeId;
    private final AtomicBoolean destroyed = new AtomicBoolean(false);

    public RedissonRealtimeGroupManager(RedissonClient redissonClient, RealtimeProperties properties) {
        this(redissonClient, properties, RealtimeRedisKeyResolver.NOOP, null);
    }

    public RedissonRealtimeGroupManager(RedissonClient redissonClient,
                                        RealtimeProperties properties,
                                        RealtimeRedisKeyResolver keyResolver,
                                        String nodeId) {
        this.redissonClient = Objects.requireNonNull(redissonClient, "redissonClient must not be null");
        this.properties = Objects.requireNonNull(properties, "properties must not be null");
        this.keyResolver = keyResolver != null ? keyResolver : RealtimeRedisKeyResolver.NOOP;
        this.nodeId = (nodeId != null && !nodeId.isBlank()) ? nodeId.trim() : null;
        log.info("[Realtime] Redisson 分布式群组管理器已就绪 (Distributed Group Manager Enabled, nodeId={})", this.nodeId);
    }

    @Override
    public boolean joinGroup(String groupId, SessionKey sessionKey) {
        if (groupId == null || groupId.isBlank() || sessionKey == null) {
            return false;
        }
        String cleanGroupId = groupId.trim();
        boolean added = super.joinGroup(cleanGroupId, sessionKey);
        try {
            String formattedKey = sessionKey.format();
            String groupKey = getGroupKey(cleanGroupId);
            String sessionGroupsKey = getSessionGroupsKey(sessionKey);
            RBatch batch = tryCreateBatch();
            if (batch != null) {
                batch.getSet(groupKey, StringCodec.INSTANCE).addAsync(formattedKey);
                batch.getSet(sessionGroupsKey, StringCodec.INSTANCE).addAsync(cleanGroupId);
                if (nodeId != null) {
                    batch.getSet(getNodeGroupSessionsKey(nodeId), StringCodec.INSTANCE).addAsync(formattedKey);
                }
                batch.execute();
            } else {
                RSet<String> groupSet = redissonClient.getSet(groupKey, StringCodec.INSTANCE);
                if (groupSet != null) {
                    groupSet.add(formattedKey);
                }
                RSet<String> sessionGroupsSet = redissonClient.getSet(sessionGroupsKey, StringCodec.INSTANCE);
                if (sessionGroupsSet != null) {
                    sessionGroupsSet.add(cleanGroupId);
                }
                if (nodeId != null) {
                    RSet<String> nodeSessionsSet = redissonClient.getSet(getNodeGroupSessionsKey(nodeId), StringCodec.INSTANCE);
                    if (nodeSessionsSet != null) {
                        nodeSessionsSet.add(formattedKey);
                    }
                }
            }
            log.debug("[Realtime-Cluster] 会话成功加入分布式群组: groupId={}, sessionKey={}", cleanGroupId, formattedKey);
        } catch (Throwable e) {
            if (e instanceof VirtualMachineError err) {
                throw err;
            }
            log.warn("[Realtime-Cluster] Redis 记录群组成员异常: groupId={}, sessionKey={}, error={}",
                    cleanGroupId, sessionKey, e.getMessage());
        }
        return added;
    }

    @Override
    public boolean leaveGroup(String groupId, SessionKey sessionKey) {
        if (groupId == null || groupId.isBlank() || sessionKey == null) {
            return false;
        }
        String cleanGroupId = groupId.trim();
        boolean removed = super.leaveGroup(cleanGroupId, sessionKey);
        try {
            String formattedKey = sessionKey.format();
            String groupKey = getGroupKey(cleanGroupId);
            String sessionGroupsKey = getSessionGroupsKey(sessionKey);
            boolean hasRemainingLocalGroups = !getSessionGroups(sessionKey).isEmpty();
            RBatch batch = tryCreateBatch();
            if (batch != null) {
                batch.getSet(groupKey, StringCodec.INSTANCE).removeAsync(formattedKey);
                batch.getSet(sessionGroupsKey, StringCodec.INSTANCE).removeAsync(cleanGroupId);
                if (nodeId != null && !hasRemainingLocalGroups) {
                    batch.getSet(getNodeGroupSessionsKey(nodeId), StringCodec.INSTANCE).removeAsync(formattedKey);
                }
                batch.execute();
            } else {
                RSet<String> groupSet = redissonClient.getSet(groupKey, StringCodec.INSTANCE);
                if (groupSet != null) {
                    groupSet.remove(formattedKey);
                }
                RSet<String> sessionGroupsSet = redissonClient.getSet(sessionGroupsKey, StringCodec.INSTANCE);
                if (sessionGroupsSet != null) {
                    sessionGroupsSet.remove(cleanGroupId);
                }
                if (nodeId != null && !hasRemainingLocalGroups) {
                    RSet<String> nodeSessionsSet = redissonClient.getSet(getNodeGroupSessionsKey(nodeId), StringCodec.INSTANCE);
                    if (nodeSessionsSet != null) {
                        nodeSessionsSet.remove(formattedKey);
                    }
                }
            }
            log.debug("[Realtime-Cluster] 会话成功退出分布式群组: groupId={}, sessionKey={}", cleanGroupId, formattedKey);
        } catch (Throwable e) {
            if (e instanceof VirtualMachineError err) {
                throw err;
            }
            log.warn("[Realtime-Cluster] Redis 移除群组成员异常: groupId={}, sessionKey={}, error={}",
                    cleanGroupId, sessionKey, e.getMessage());
        }
        return removed;
    }

    @Override
    public Set<String> leaveAllGroups(SessionKey sessionKey) {
        if (sessionKey == null) {
            return Collections.emptySet();
        }
        Set<String> localGroups = super.leaveAllGroups(sessionKey);
        try {
            String sessionGroupsKey = getSessionGroupsKey(sessionKey);
            RSet<String> sessionGroupsSet = redissonClient.getSet(sessionGroupsKey, StringCodec.INSTANCE);
            Set<String> redisGroups = sessionGroupsSet != null ? sessionGroupsSet.readAll() : null;
            Set<String> allGroups = new HashSet<>(localGroups);
            if (redisGroups != null && !redisGroups.isEmpty()) {
                allGroups.addAll(redisGroups);
            }
            String formattedKey = sessionKey.format();
            RBatch batch = tryCreateBatch();
            if (batch != null) {
                int pending = 0;
                for (String gid : allGroups) {
                    batch.getSet(getGroupKey(gid), StringCodec.INSTANCE).removeAsync(formattedKey);
                    pending++;
                    if (pending >= BATCH_CHUNK_SIZE) {
                        batch.execute();
                        batch = redissonClient.createBatch(BatchOptions.defaults());
                        pending = 0;
                    }
                }
                batch.getSet(sessionGroupsKey, StringCodec.INSTANCE).deleteAsync();
                if (nodeId != null) {
                    batch.getSet(getNodeGroupSessionsKey(nodeId), StringCodec.INSTANCE).removeAsync(formattedKey);
                }
                batch.execute();
            } else {
                for (String gid : allGroups) {
                    try {
                        RSet<String> groupSet = redissonClient.getSet(getGroupKey(gid), StringCodec.INSTANCE);
                        if (groupSet != null) {
                            groupSet.remove(formattedKey);
                        }
                    } catch (Exception ex) {
                        log.warn("[Realtime-Cluster] Redis 移出会话群组关联异常: groupId={}, sessionKey={}, error={}",
                                gid, sessionKey, ex.getMessage());
                    }
                }
                if (sessionGroupsSet != null) {
                    sessionGroupsSet.delete();
                }
                if (nodeId != null) {
                    RSet<String> nodeSessionsSet = redissonClient.getSet(getNodeGroupSessionsKey(nodeId), StringCodec.INSTANCE);
                    if (nodeSessionsSet != null) {
                        nodeSessionsSet.remove(formattedKey);
                    }
                }
            }
            log.debug("[Realtime-Cluster] 会话成功排空分布式全量群组: sessionKey={}, groupCount={}",
                    sessionKey, allGroups.size());
        } catch (Throwable e) {
            if (e instanceof VirtualMachineError err) {
                throw err;
            }
            log.warn("[Realtime-Cluster] Redis 排空会话全量群组异常: sessionKey={}, error={}", sessionKey, e.getMessage());
        }
        return localGroups;
    }

    @Override
    public int getClusterGroupMemberCount(String groupId) {
        if (groupId == null || groupId.isBlank()) {
            return 0;
        }
        try {
            RSet<String> groupSet = redissonClient.getSet(getGroupKey(groupId.trim()), StringCodec.INSTANCE);
            return groupSet != null ? groupSet.size() : super.getGroupMemberCount(groupId);
        } catch (Throwable e) {
            if (e instanceof VirtualMachineError err) {
                throw err;
            }
            log.warn("[Realtime-Cluster] 查询集群群组成员总数异常: groupId={}, error={}", groupId, e.getMessage());
            return super.getGroupMemberCount(groupId);
        }
    }

    @Override
    public Set<SessionKey> getClusterGroupMembers(String groupId) {
        if (groupId == null || groupId.isBlank()) {
            return Collections.emptySet();
        }
        try {
            RSet<String> groupSet = redissonClient.getSet(getGroupKey(groupId.trim()), StringCodec.INSTANCE);
            Set<String> members = groupSet != null ? groupSet.readAll() : null;
            if (members == null || members.isEmpty()) {
                return Collections.emptySet();
            }
            Set<SessionKey> result = new HashSet<>(members.size());
            for (String m : members) {
                try {
                    result.add(SessionKey.parse(m));
                } catch (Exception ex) {
                    log.warn("[Realtime-Cluster] 解析集群成员 SessionKey 失败: member={}, error={}", m, ex.getMessage());
                }
            }
            return Collections.unmodifiableSet(result);
        } catch (Throwable e) {
            if (e instanceof VirtualMachineError err) {
                throw err;
            }
            log.warn("[Realtime-Cluster] 查询集群群组成员列表异常: groupId={}, error={}", groupId, e.getMessage());
            return super.getGroupSessions(groupId);
        }
    }

    @Override
    public Set<SessionKey> dismissGroup(String groupId) {
        Set<SessionKey> localMembers = dismissGroupMemoryOnly(groupId);
        if (groupId == null || groupId.isBlank()) {
            return localMembers;
        }
        String cleanGroupId = groupId.trim();
        try {
            String groupKey = getGroupKey(cleanGroupId);
            RSet<String> groupSet = redissonClient.getSet(groupKey, StringCodec.INSTANCE);
            Set<String> members = groupSet != null ? groupSet.readAll() : null;
            RBatch batch = tryCreateBatch();
            if (batch != null) {
                int pending = 0;
                if (members != null && !members.isEmpty()) {
                    for (String memberStr : members) {
                        try {
                            SessionKey key = SessionKey.parse(memberStr);
                            batch.getSet(getSessionGroupsKey(key), StringCodec.INSTANCE).removeAsync(cleanGroupId);
                            pending++;
                            if (pending >= BATCH_CHUNK_SIZE) {
                                batch.execute();
                                batch = redissonClient.createBatch(BatchOptions.defaults());
                                pending = 0;
                            }
                        } catch (Exception ex) {
                            log.warn("[Realtime-Cluster] 解析群组成员坐标失败: member={}, error={}", memberStr, ex.getMessage());
                        }
                    }
                }
                batch.getSet(groupKey, StringCodec.INSTANCE).deleteAsync();
                batch.execute();
            } else {
                if (members != null && !members.isEmpty()) {
                    for (String memberStr : members) {
                        try {
                            SessionKey key = SessionKey.parse(memberStr);
                            RSet<String> sessionGroupsSet = redissonClient.getSet(getSessionGroupsKey(key), StringCodec.INSTANCE);
                            if (sessionGroupsSet != null) {
                                sessionGroupsSet.remove(cleanGroupId);
                            }
                        } catch (Exception ex) {
                            log.warn("[Realtime-Cluster] 移除会话群组反向索引异常: member={}, error={}", memberStr, ex.getMessage());
                        }
                    }
                }
                if (groupSet != null) {
                    groupSet.delete();
                }
            }
            log.info("[Realtime-Cluster] Redis 集群解散群组成功: groupId={}, clusterMemberCount={}",
                    cleanGroupId, members != null ? members.size() : 0);
        } catch (Throwable e) {
            if (e instanceof VirtualMachineError err) {
                throw err;
            }
            log.warn("[Realtime-Cluster] Redis 解散群组异常: groupId={}, error={}", cleanGroupId, e.getMessage());
        }
        return localMembers;
    }

    /**
     * 远端节点收到 {@code DISMISS_GROUP} 广播信令时，仅清理本节点内存路由，绝不二次删除 Redis 键误伤并发重建的同名群组
     */
    @Override
    public Set<SessionKey> dismissGroupLocally(String groupId) {
        return dismissGroupMemoryOnly(groupId);
    }

    /**
     * 级联清理失联死节点（例如 {@code kill -9}）遗留在 Redis 中的全量群组正反向 Set 残留
     *
     * @param deadNodeId 失联死节点标识
     */
    public void cleanupDeadNodeGroups(String deadNodeId) {
        if (deadNodeId == null || deadNodeId.isBlank()) {
            return;
        }
        String nodeGroupSessionsKey = getNodeGroupSessionsKey(deadNodeId.trim());
        try {
            RSet<String> nodeSessionsSet = redissonClient.getSet(nodeGroupSessionsKey, StringCodec.INSTANCE);
            if (nodeSessionsSet == null) {
                return;
            }
            Set<String> deadSessionStrings = nodeSessionsSet.readAll();
            if (deadSessionStrings == null || deadSessionStrings.isEmpty()) {
                nodeSessionsSet.delete();
                return;
            }
            int cleanedSessions = 0;
            RBatch batch = tryCreateBatch();
            int pending = 0;
            for (String formattedKey : deadSessionStrings) {
                if (formattedKey == null || formattedKey.isBlank()) {
                    continue;
                }
                try {
                    SessionKey key = SessionKey.parse(formattedKey);
                    String sessionGroupsKey = getSessionGroupsKey(key);
                    RSet<String> sessionGroupsSet = redissonClient.getSet(sessionGroupsKey, StringCodec.INSTANCE);
                    Set<String> groupIds = sessionGroupsSet != null ? sessionGroupsSet.readAll() : null;
                    if (batch != null) {
                        if (groupIds != null) {
                            for (String gid : groupIds) {
                                batch.getSet(getGroupKey(gid), StringCodec.INSTANCE).removeAsync(formattedKey);
                                pending++;
                                if (pending >= BATCH_CHUNK_SIZE) {
                                    batch.execute();
                                    batch = redissonClient.createBatch(BatchOptions.defaults());
                                    pending = 0;
                                }
                            }
                        }
                        batch.getSet(sessionGroupsKey, StringCodec.INSTANCE).deleteAsync();
                        pending++;
                    } else {
                        if (groupIds != null) {
                            for (String gid : groupIds) {
                                RSet<String> groupSet = redissonClient.getSet(getGroupKey(gid), StringCodec.INSTANCE);
                                if (groupSet != null) {
                                    groupSet.remove(formattedKey);
                                }
                            }
                        }
                        if (sessionGroupsSet != null) {
                            sessionGroupsSet.delete();
                        }
                    }
                    cleanedSessions++;
                } catch (Exception ex) {
                    log.debug("[Realtime-Cluster] 清理死节点群组会话残留失败: deadNodeId={}, session={}, error={}",
                            deadNodeId, formattedKey, ex.getMessage());
                }
            }
            if (batch != null) {
                batch.getSet(nodeGroupSessionsKey, StringCodec.INSTANCE).deleteAsync();
                batch.execute();
            } else {
                nodeSessionsSet.delete();
            }
            log.info("[Realtime-Cluster] 已级联清理失联死节点群组残留: deadNodeId={}, cleanedSessions={}",
                    deadNodeId, cleanedSessions);
        } catch (Throwable e) {
            if (e instanceof VirtualMachineError err) {
                throw err;
            }
            log.warn("[Realtime-Cluster] 清理死节点分布式群组残留异常: deadNodeId={}, error={}", deadNodeId, e.getMessage());
        }
    }

    @Override
    public void clear() {
        Set<SessionKey> localSessions = new LinkedHashSet<>();
        for (String groupId : getAllGroupIds()) {
            localSessions.addAll(getGroupSessions(groupId));
        }
        try {
            if (!localSessions.isEmpty()) {
                for (SessionKey sessionKey : localSessions) {
                    try {
                        leaveAllGroups(sessionKey);
                    } catch (Throwable e) {
                        if (e instanceof VirtualMachineError err) {
                            throw err;
                        }
                        log.warn("[Realtime-Cluster] 级联清理会话分布式群组索引异常: sessionKey={}, error={}",
                                sessionKey, e.getMessage());
                    }
                }
            }
            if (nodeId != null) {
                try {
                    RSet<String> nodeSessionsSet = redissonClient.getSet(getNodeGroupSessionsKey(nodeId), StringCodec.INSTANCE);
                    if (nodeSessionsSet != null) {
                        nodeSessionsSet.delete();
                    }
                } catch (Throwable ex) {
                    if (ex instanceof VirtualMachineError err) {
                        throw err;
                    }
                    log.debug("[Realtime-Cluster] 停机删除节点群组会话索引失败: nodeId={}, error={}", nodeId, ex.getMessage());
                }
            }
        } finally {
            super.clear();
        }
        if (!localSessions.isEmpty()) {
            log.info("[Realtime-Cluster] Redis 分布式群组本地与远端关联索引已清空: sessionCount={}", localSessions.size());
        }
    }

    @Override
    public void destroy() {
        if (destroyed.compareAndSet(false, true)) {
            clear();
        }
    }

    private RBatch tryCreateBatch() {
        try {
            return redissonClient.createBatch(BatchOptions.defaults());
        } catch (Throwable e) {
            if (e instanceof VirtualMachineError err) {
                throw err;
            }
            log.debug("[Realtime-Cluster] 创建 Redisson RBatch 失败，回退逐条命令执行: error={}", e.getMessage());
            return null;
        }
    }

    public String getGroupKey(String groupId) {
        String prefix = (properties != null && properties.getCluster() != null && properties.getCluster().getGroupKeyPrefix() != null)
                ? properties.getCluster().getGroupKeyPrefix()
                : "ateng:realtime:cluster:group:";
        return keyResolver.resolveKey(prefix + groupId);
    }

    public String getSessionGroupsKey(SessionKey sessionKey) {
        String prefix = (properties != null && properties.getCluster() != null && properties.getCluster().getSessionGroupsKeyPrefix() != null)
                ? properties.getCluster().getSessionGroupsKeyPrefix()
                : "ateng:realtime:cluster:session:";
        return keyResolver.resolveKey(prefix + sessionKey.format() + ":groups");
    }

    public String getNodeGroupSessionsKey(String targetNodeId) {
        return ClusterNodeHeartbeatSupport.resolveNodeGroupSessionsSetKey(properties, targetNodeId, keyResolver);
    }
}
