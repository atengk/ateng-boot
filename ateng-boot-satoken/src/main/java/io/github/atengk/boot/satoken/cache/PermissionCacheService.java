package io.github.atengk.boot.satoken.cache;

import cn.dev33.satoken.stp.StpUtil;
import io.github.atengk.boot.core.concurrent.ConcurrentLruCache;
import io.github.atengk.boot.redis.cache.spi.TwoLevelCache;
import io.github.atengk.boot.redis.cache.twolevel.TwoLevelCacheManager;
import io.github.atengk.boot.redis.cache.twolevel.l1.L1MemoryCache;
import io.github.atengk.boot.satoken.cluster.broadcaster.SaTokenClusterBroadcaster;
import io.github.atengk.boot.satoken.cluster.enums.SaTokenClusterEventType;
import io.github.atengk.boot.satoken.model.ParsedLoginId;
import io.github.atengk.boot.satoken.util.LoginHelper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.connection.RedisClusterConnection;
import org.springframework.data.redis.connection.RedisClusterNode;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 高性能两级级联权限与角色即时热刷新治理服务
 * <p>
 * 采用自适应适配器模式（Adaptive Adapter Pattern）：
 * 1. 当容器中检测到 {@link TwoLevelCacheManager} 时，100% 委派给 {@link TwoLevelCache}，
 *    全面复用其 64-条带并发锁（消除队头阻塞）、本地 LRU/Caffeine 微缓存、防雪崩 Jitter TTL、防穿透哨兵与 Redis Pub/Sub 广播驱逐；
 * 2. 当容器未注入 {@link TwoLevelCacheManager} 但存在 {@link StringRedisTemplate} 时，降级为常规单层 Redis 缓存；
 * 3. 当未引入 Redis 的纯单机/H2 单测环境下，平滑回退至内置有界 LRU 内存缓存，保障 100% 离线自洽。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-17
 */
@Slf4j
public class PermissionCacheService {

    public static final String CACHE_SPACE_NAME = "satoken:permissions";
    public static final String CACHE_PREFIX = "ateng:satoken:cache:";
    public static final String USER_ROLES_PREFIX = CACHE_PREFIX + "user-roles:";
    public static final String ROLE_PERMS_PREFIX = CACHE_PREFIX + "role-perms:";
    public static final String USER_PERMS_PREFIX = CACHE_PREFIX + "user-perms:";

    private final ObjectProvider<TwoLevelCacheManager> twoLevelCacheManagerProvider;
    private final ObjectProvider<StringRedisTemplate> redisTemplateProvider;
    private final ObjectProvider<SaTokenClusterBroadcaster> broadcasterProvider;
    private final ReentrantLock adapterLock = new ReentrantLock();

    private volatile PermissionCacheAdapter adapter;

    public PermissionCacheService() {
        this(null, null, null);
    }

    public PermissionCacheService(ObjectProvider<StringRedisTemplate> redisTemplateProvider) {
        this(null, redisTemplateProvider, null);
    }

    public PermissionCacheService(ObjectProvider<StringRedisTemplate> redisTemplateProvider,
                                  ObjectProvider<SaTokenClusterBroadcaster> broadcasterProvider) {
        this(null, redisTemplateProvider, broadcasterProvider);
    }

    public PermissionCacheService(ObjectProvider<TwoLevelCacheManager> twoLevelCacheManagerProvider,
                                  ObjectProvider<StringRedisTemplate> redisTemplateProvider,
                                  ObjectProvider<SaTokenClusterBroadcaster> broadcasterProvider) {
        this.twoLevelCacheManagerProvider = twoLevelCacheManagerProvider;
        this.redisTemplateProvider = redisTemplateProvider;
        this.broadcasterProvider = broadcasterProvider;
    }

    /**
     * 适配器显式注入构造器（专供单元测试与定制化适配）
     *
     * @param adapter 权限缓存适配器
     */
    public PermissionCacheService(PermissionCacheAdapter adapter) {
        this.twoLevelCacheManagerProvider = null;
        this.redisTemplateProvider = null;
        this.broadcasterProvider = null;
        this.adapter = adapter;
    }

    /**
     * 读取指定缓存 key 的字符串值
     *
     * @param key 缓存键
     * @return 缓存值，不存在或已过期返回 null
     */
    public String get(String key) {
        if (key == null) {
            return null;
        }
        return getAdapter().get(key);
    }

    /**
     * 写入指定缓存 key 与过期时间
     *
     * @param key            缓存键
     * @param value          缓存值
     * @param timeoutSeconds 过期秒数
     */
    public void set(String key, String value, long timeoutSeconds) {
        if (key == null) {
            return;
        }
        getAdapter().set(key, value, timeoutSeconds);
    }

    /**
     * 写入指定缓存 key 与过期时间（Duration 强类型重载）
     *
     * @param key     缓存键
     * @param value   缓存值
     * @param timeout 过期时间
     */
    public void set(String key, String value, Duration timeout) {
        if (key == null) {
            return;
        }
        long seconds = (timeout != null && !timeout.isZero() && !timeout.isNegative()) ? timeout.toSeconds() : -1;
        set(key, value, seconds);
    }

    /**
     * 删除指定缓存键
     *
     * @param key 缓存键
     */
    public void delete(String key) {
        if (key == null) {
            return;
        }
        getAdapter().delete(key);
    }

    /**
     * 判断是否为默认账号体系（null、空白或 "login"）
     *
     * @param loginType 账号体系类型标识
     * @return true 表示默认账号体系
     */
    public static boolean isDefaultLoginType(String loginType) {
        return loginType == null || loginType.isBlank() || StpUtil.TYPE.equals(loginType.trim());
    }

    /**
     * 构建用户角色列表缓存键（默认体系保持兼容格式，非默认体系按 loginType 物理隔离）
     *
     * @param userId    用户唯一标识
     * @param loginType 账号体系类型标识
     * @return 权限缓存键
     */
    public static String buildUserRolesKey(String userId, String loginType) {
        return buildScopedKey(loginType, "user-roles:", userId);
    }

    /**
     * 构建租户隔离维度的用户角色列表缓存键
     * <p>
     * 当 {@code tenantId} 为空或空白时安全回退至既有键格式；
     * 非空时生成 {@code ateng:satoken:cache:[<loginType>:]user-roles:<tenantId>:<userId>}。
     * </p>
     *
     * @param userId    剥离租户前缀后的业务侧纯净用户唯一标识
     * @param loginType 账号体系类型标识
     * @param tenantId  租户唯一标识
     * @return 权限缓存键
     */
    public static String buildUserRolesKey(String userId, String loginType, String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            return buildUserRolesKey(userId, loginType);
        }
        return buildScopedKey(loginType, "user-roles:", tenantId.trim() + ":" + userId);
    }

    /**
     * 构建角色权限列表缓存键（默认体系保持兼容格式，非默认体系按 loginType 物理隔离）
     *
     * @param roleCode  角色编码
     * @param loginType 账号体系类型标识
     * @return 权限缓存键
     */
    public static String buildRolePermsKey(String roleCode, String loginType) {
        return buildScopedKey(loginType, "role-perms:", roleCode);
    }

    /**
     * 构建租户隔离维度的角色权限列表缓存键
     * <p>
     * 当 {@code tenantId} 为空或空白时安全回退至既有键格式；
     * 非空时生成 {@code ateng:satoken:cache:[<loginType>:]role-perms:<tenantId>:<roleCode>}。
     * </p>
     *
     * @param roleCode  角色编码
     * @param loginType 账号体系类型标识
     * @param tenantId  租户唯一标识
     * @return 权限缓存键
     */
    public static String buildRolePermsKey(String roleCode, String loginType, String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            return buildRolePermsKey(roleCode, loginType);
        }
        return buildScopedKey(loginType, "role-perms:", tenantId.trim() + ":" + roleCode);
    }

    /**
     * 构建用户直属权限列表缓存键（默认体系保持兼容格式，非默认体系按 loginType 物理隔离）
     *
     * @param userId    用户唯一标识
     * @param loginType 账号体系类型标识
     * @return 权限缓存键
     */
    public static String buildUserPermsKey(String userId, String loginType) {
        return buildScopedKey(loginType, "user-perms:", userId);
    }

    /**
     * 构建租户隔离维度的用户直属权限列表缓存键
     * <p>
     * 当 {@code tenantId} 为空或空白时安全回退至既有键格式；
     * 非空时生成 {@code ateng:satoken:cache:[<loginType>:]user-perms:<tenantId>:<userId>}。
     * </p>
     *
     * @param userId    剥离租户前缀后的业务侧纯净用户唯一标识
     * @param loginType 账号体系类型标识
     * @param tenantId  租户唯一标识
     * @return 权限缓存键
     */
    public static String buildUserPermsKey(String userId, String loginType, String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            return buildUserPermsKey(userId, loginType);
        }
        return buildScopedKey(loginType, "user-perms:", tenantId.trim() + ":" + userId);
    }

    private static String buildScopedKey(String loginType, String segment, String key) {
        if (isDefaultLoginType(loginType)) {
            return CACHE_PREFIX + segment + key;
        }
        return CACHE_PREFIX + loginType.trim() + ":" + segment + key;
    }

    /**
     * 即时刷新指定用户的角色与直属权限缓存
     *
     * @param userId 用户唯一标识
     */
    public void refreshUserPermissions(String userId) {
        refreshUserPermissions(null, userId);
    }

    /**
     * 即时刷新指定账号体系下用户的角色与直属权限缓存
     * <p>
     * 兼容历史直接传入复合 {@code {tenantId}_{userId}}：若对应活跃会话归属非空租户，将连带精准清理租户隔离维度键。
     * </p>
     *
     * @param loginType 账号体系类型标识
     * @param userId    用户唯一标识（或复合 loginId）
     */
    public void refreshUserPermissions(String loginType, String userId) {
        if (userId == null || userId.isBlank()) {
            return;
        }
        refreshUserPermissions(loginType, null, userId);

        ParsedLoginId parsed = LoginHelper.parseCompositeLoginId(userId, loginType);
        if (parsed.hasTenant() && parsed.userId() != null && !parsed.userId().isBlank()) {
            refreshUserPermissions(loginType, parsed.tenantId(), parsed.userId());
        }
    }

    /**
     * 即时刷新指定账号体系与租户下用户的角色与直属权限缓存
     *
     * @param loginType 账号体系类型标识
     * @param tenantId  租户唯一标识（为空时按非租户隔离键刷新）
     * @param userId    剥离租户前缀后的纯净用户唯一标识
     */
    public void refreshUserPermissions(String loginType, String tenantId, String userId) {
        if (userId == null || userId.isBlank()) {
            return;
        }
        String normalizedTenant = (tenantId != null && !tenantId.isBlank()) ? tenantId.trim() : null;
        String userRolesKey = buildUserRolesKey(userId, loginType, normalizedTenant);
        String userPermsKey = buildUserPermsKey(userId, loginType, normalizedTenant);

        delete(userRolesKey);
        delete(userPermsKey);
        clearLocalUserCache(loginType, normalizedTenant, userId);
        log.info("即时清理用户权限缓存完成: loginType={}, tenantId={}, userId={}",
                isDefaultLoginType(loginType) ? StpUtil.TYPE : loginType.trim(), normalizedTenant, userId);

        broadcastRefresh(SaTokenClusterEventType.USER_PERMISSION_REFRESH, loginType, normalizedTenant, userId);
    }

    /**
     * 即时刷新指定角色关联的权限码集合缓存
     *
     * @param roleCode 角色编码
     */
    public void refreshRolePermissions(String roleCode) {
        refreshRolePermissions(null, roleCode);
    }

    /**
     * 即时刷新指定账号体系下角色关联的权限码集合缓存
     *
     * @param loginType 账号体系类型标识
     * @param roleCode  角色编码
     */
    public void refreshRolePermissions(String loginType, String roleCode) {
        refreshRolePermissions(loginType, null, roleCode);
    }

    /**
     * 即时刷新指定账号体系与租户下角色关联的权限码集合缓存
     *
     * @param loginType 账号体系类型标识
     * @param tenantId  租户唯一标识（为空时按非租户隔离键刷新）
     * @param roleCode  角色编码
     */
    public void refreshRolePermissions(String loginType, String tenantId, String roleCode) {
        if (roleCode == null || roleCode.isBlank()) {
            return;
        }
        String normalizedTenant = (tenantId != null && !tenantId.isBlank()) ? tenantId.trim() : null;
        String rolePermsKey = buildRolePermsKey(roleCode, loginType, normalizedTenant);
        delete(rolePermsKey);
        clearLocalRoleCache(loginType, normalizedTenant, roleCode);
        log.info("即时清理角色权限缓存完成: loginType={}, tenantId={}, roleCode={}",
                isDefaultLoginType(loginType) ? StpUtil.TYPE : loginType.trim(), normalizedTenant, roleCode);

        broadcastRefresh(SaTokenClusterEventType.ROLE_PERMISSION_REFRESH, loginType, normalizedTenant, roleCode);
    }

    private void broadcastRefresh(SaTokenClusterEventType eventType, String loginType, String tenantId, String targetKey) {
        // TwoLevelCacheManager 底层 evict() 已自带跨节点 L1 Pub/Sub 失效广播，跳过二次重复广播
        if (broadcasterProvider == null || isTwoLevelAdapterActive()) {
            return;
        }
        broadcasterProvider.ifAvailable(b -> {
            if (tenantId != null && !tenantId.isBlank()) {
                String normalizedLoginType = isDefaultLoginType(loginType) ? null : loginType.trim();
                b.broadcast(eventType, normalizedLoginType, tenantId.trim(), targetKey, null);
            } else if (isDefaultLoginType(loginType)) {
                b.broadcast(eventType, targetKey);
            } else {
                b.broadcast(eventType, loginType.trim(), targetKey);
            }
        });
    }

    /**
     * 清理全域两级权限与角色缓存
     */
    public void clearAll() {
        getAdapter().clearAll();
        log.info("全域两级权限缓存已全部清空");

        // TwoLevelCacheManager.clear() 已自带全网 L1 清空广播，非 TwoLevel 模式下由集群广播器兜底
        if (broadcasterProvider != null && !isTwoLevelAdapterActive()) {
            broadcasterProvider.ifAvailable(b -> b.broadcast(SaTokenClusterEventType.ALL_CACHE_CLEAR, null));
        }
    }

    /**
     * 精准清理指定用户的本地内存权限缓存（异地节点协同）
     *
     * @param userId 用户唯一标识
     */
    public void clearLocalUserCache(String userId) {
        clearLocalUserCache(null, userId);
    }

    /**
     * 精准清理指定账号体系下用户的本地内存权限缓存（异地节点协同）
     *
     * @param loginType 账号体系类型标识
     * @param userId    用户唯一标识
     */
    public void clearLocalUserCache(String loginType, String userId) {
        if (userId == null || userId.isBlank()) {
            return;
        }
        clearLocalUserCache(loginType, null, userId);

        ParsedLoginId parsed = LoginHelper.parseCompositeLoginId(userId, loginType);
        if (parsed.hasTenant() && parsed.userId() != null && !parsed.userId().isBlank()) {
            clearLocalUserCache(loginType, parsed.tenantId(), parsed.userId());
        }
    }

    /**
     * 精准清理指定账号体系与租户下用户的本地内存权限缓存（异地节点协同）
     *
     * @param loginType 账号体系类型标识
     * @param tenantId  租户唯一标识
     * @param userId    剥离租户前缀后的纯净用户唯一标识
     */
    public void clearLocalUserCache(String loginType, String tenantId, String userId) {
        if (userId == null || userId.isBlank()) {
            return;
        }
        getAdapter().evictLocal(buildUserRolesKey(userId, loginType, tenantId));
        getAdapter().evictLocal(buildUserPermsKey(userId, loginType, tenantId));
    }

    /**
     * 精准清理指定角色的本地内存权限缓存（异地节点协同）
     *
     * @param roleCode 角色编码
     */
    public void clearLocalRoleCache(String roleCode) {
        clearLocalRoleCache(null, roleCode);
    }

    /**
     * 精准清理指定账号体系下角色的本地内存权限缓存（异地节点协同）
     *
     * @param loginType 账号体系类型标识
     * @param roleCode  角色编码
     */
    public void clearLocalRoleCache(String loginType, String roleCode) {
        clearLocalRoleCache(loginType, null, roleCode);
    }

    /**
     * 精准清理指定账号体系与租户下角色的本地内存权限缓存（异地节点协同）
     *
     * @param loginType 账号体系类型标识
     * @param tenantId  租户唯一标识
     * @param roleCode  角色编码
     */
    public void clearLocalRoleCache(String loginType, String tenantId, String roleCode) {
        if (roleCode == null || roleCode.isBlank()) {
            return;
        }
        getAdapter().evictLocal(buildRolePermsKey(roleCode, loginType, tenantId));
    }

    /**
     * 清理本地所有内存权限缓存（异地节点协同）
     */
    public void clearLocalAllCache() {
        getAdapter().clearLocal();
    }

    /**
     * 清理指定用户的角色与直属权限缓存（别名方法）
     *
     * @param userId 用户唯一标识
     */
    public void clearUserCache(String userId) {
        refreshUserPermissions(userId);
    }

    /**
     * 清理指定账号体系下用户的角色与直属权限缓存（别名方法）
     *
     * @param loginType 账号体系类型标识
     * @param userId    用户唯一标识
     */
    public void clearUserCache(String loginType, String userId) {
        refreshUserPermissions(loginType, userId);
    }

    /**
     * 清理指定账号体系与租户下用户的角色与直属权限缓存（别名方法）
     *
     * @param loginType 账号体系类型标识
     * @param tenantId  租户唯一标识
     * @param userId    剥离租户前缀后的纯净用户唯一标识
     */
    public void clearUserCache(String loginType, String tenantId, String userId) {
        refreshUserPermissions(loginType, tenantId, userId);
    }

    /**
     * 清理指定用户的角色与直属权限缓存（Long 用户标识重载）
     *
     * @param userId 用户唯一标识
     */
    public void clearUserCache(Long userId) {
        if (userId != null) {
            refreshUserPermissions(String.valueOf(userId));
        }
    }

    /**
     * 清理指定账号体系下用户的角色与直属权限缓存（Long 用户标识重载）
     *
     * @param loginType 账号体系类型标识
     * @param userId    用户唯一标识
     */
    public void clearUserCache(String loginType, Long userId) {
        if (userId != null) {
            refreshUserPermissions(loginType, String.valueOf(userId));
        }
    }

    /**
     * 清理指定账号体系与租户下用户的角色与直属权限缓存（Long 用户标识重载）
     *
     * @param loginType 账号体系类型标识
     * @param tenantId  租户唯一标识
     * @param userId    用户唯一标识
     */
    public void clearUserCache(String loginType, String tenantId, Long userId) {
        if (userId != null) {
            refreshUserPermissions(loginType, tenantId, String.valueOf(userId));
        }
    }

    /**
     * 清理指定角色的权限码集合缓存（别名方法）
     *
     * @param roleCode 角色编码
     */
    public void clearRoleCache(String roleCode) {
        refreshRolePermissions(roleCode);
    }

    /**
     * 清理指定账号体系下角色的权限码集合缓存（别名方法）
     *
     * @param loginType 账号体系类型标识
     * @param roleCode  角色编码
     */
    public void clearRoleCache(String loginType, String roleCode) {
        refreshRolePermissions(loginType, roleCode);
    }

    /**
     * 清理指定账号体系与租户下角色的权限码集合缓存（别名方法）
     *
     * @param loginType 账号体系类型标识
     * @param tenantId  租户唯一标识
     * @param roleCode  角色编码
     */
    public void clearRoleCache(String loginType, String tenantId, String roleCode) {
        refreshRolePermissions(loginType, tenantId, roleCode);
    }

    /**
     * 清理全域两级权限与角色缓存（别名方法）
     */
    public void clearAllCache() {
        clearAll();
    }

    /**
     * 获取底层本地内存缓存容器大小（辅助调试与监控）
     *
     * @return 本地缓存项数量
     */
    public int getLocalCacheSize() {
        return getAdapter().getLocalCacheSize();
    }

    /**
     * 判断当前是否已激活 {@code ateng-boot-redis} 两级缓存适配器（供调用方避免叠加双重防雪崩 Jitter）
     *
     * @return true 表示底层正委派给 {@link TwoLevelPermissionCacheAdapter}
     */
    public boolean isTwoLevelAdapterActive() {
        return getAdapter() instanceof TwoLevelPermissionCacheAdapter;
    }

    /**
     * 获取当前生效的权限缓存适配器（ReentrantLock 双重检查加锁单例懒加载，防虚拟线程 Pinning）
     */
    public PermissionCacheAdapter getAdapter() {
        PermissionCacheAdapter current = this.adapter;
        if (current == null) {
            adapterLock.lock();
            try {
                current = this.adapter;
                if (current == null) {
                    this.adapter = current = resolveAdapter();
                }
            } finally {
                if (adapterLock.isHeldByCurrentThread()) {
                    adapterLock.unlock();
                }
            }
        }
        return current;
    }

    private PermissionCacheAdapter resolveAdapter() {
        if (twoLevelCacheManagerProvider != null) {
            try {
                TwoLevelCacheManager manager = twoLevelCacheManagerProvider.getIfAvailable();
                if (manager != null) {
                    TwoLevelCache tlc = manager.getTwoLevelCache(CACHE_SPACE_NAME);
                    if (tlc != null) {
                        log.info("PermissionCacheService 成功启用 TwoLevelCacheManager 两级权限缓存空间 [{}]", CACHE_SPACE_NAME);
                        return new TwoLevelPermissionCacheAdapter(tlc);
                    }
                }
            } catch (Throwable t) {
                log.warn("无法装载 TwoLevelCacheManager，降级检查其他缓存模式: {}", t.getMessage());
            }
        }

        if (redisTemplateProvider != null) {
            try {
                StringRedisTemplate redisTemplate = redisTemplateProvider.getIfAvailable();
                if (redisTemplate != null) {
                    log.info("PermissionCacheService 启用 StringRedisTemplate 单层分布式权限缓存");
                    return new RedisPermissionCacheAdapter(redisTemplate);
                }
            } catch (Throwable t) {
                log.warn("无法装载 StringRedisTemplate，降级为内存模式: {}", t.getMessage());
            }
        }

        log.info("PermissionCacheService 启用原生 JVM 有界内存缓存降级模式");
        return new InMemoryPermissionCacheAdapter();
    }

    /**
     * 权限缓存底层存储适配契约
     */
    public interface PermissionCacheAdapter {
        String get(String key);
        void set(String key, String value, long timeoutSeconds);
        void delete(String key);
        void clearAll();
        void evictLocal(String key);
        void clearLocal();
        int getLocalCacheSize();
    }

    /**
     * ateng-boot-redis 两级缓存适配器（L1 本地内存 + L2 Redis + 64条带锁 + Pub/Sub 广播驱逐）
     */
    public static class TwoLevelPermissionCacheAdapter implements PermissionCacheAdapter {
        private final TwoLevelCache twoLevelCache;

        public TwoLevelPermissionCacheAdapter(TwoLevelCache twoLevelCache) {
            this.twoLevelCache = twoLevelCache;
        }

        @Override
        public String get(String key) {
            return twoLevelCache.get(key, String.class);
        }

        @Override
        public void set(String key, String value, long timeoutSeconds) {
            if (timeoutSeconds > 0) {
                twoLevelCache.put(key, value, Duration.ofSeconds(timeoutSeconds));
            } else {
                twoLevelCache.put(key, value);
            }
        }

        @Override
        public void delete(String key) {
            twoLevelCache.evict(key);
        }

        @Override
        public void clearAll() {
            twoLevelCache.clear();
        }

        @Override
        public void evictLocal(String key) {
            twoLevelCache.evictLocal(key);
        }

        @Override
        public void clearLocal() {
            twoLevelCache.clearLocal();
        }

        @Override
        public int getLocalCacheSize() {
            if (twoLevelCache.getNativeCache() instanceof L1MemoryCache l1) {
                return (int) l1.size();
            }
            return 0;
        }

        public TwoLevelCache getTwoLevelCache() {
            return twoLevelCache;
        }
    }

    /**
     * 基于 StringRedisTemplate 的常规单层分布式缓存适配器（带本地 L1 单调 LRU 微缓存防穿透，支持 Cluster 分片安全清理）
     */
    public static class RedisPermissionCacheAdapter implements PermissionCacheAdapter {
        private static final long MAX_L1_MICRO_TTL_MILLIS = 5_000L;
        private static final int CLEAR_BATCH_SIZE = 500;
        private static final int CLEAR_SCAN_MAX_KEYS = 50_000;

        private final StringRedisTemplate redisTemplate;
        private final InMemoryPermissionCacheAdapter localFallback = new InMemoryPermissionCacheAdapter();

        public RedisPermissionCacheAdapter(StringRedisTemplate redisTemplate) {
            this.redisTemplate = redisTemplate;
        }

        @Override
        public String get(String key) {
            if (key == null) {
                return null;
            }
            // 1. 优先读取进程内 L1 微缓存
            String localVal = localFallback.get(key);
            if (localVal != null) {
                return localVal;
            }
            // 2. 本地未命中，穿透读取 L2 Redis
            String remoteVal = redisTemplate.opsForValue().get(key);
            if (remoteVal != null) {
                // 按 L2 实际剩余 PTTL 夹紧本地 L1 微缓存 TTL（最长 5 秒），防止远程即将过期键在本地延长存活
                Duration localTtl = resolveClampedL1Ttl(key);
                if (localTtl != null) {
                    localFallback.set(key, remoteVal, localTtl);
                }
            }
            return remoteVal;
        }

        private Duration resolveClampedL1Ttl(String key) {
            try {
                Long pttlMs = redisTemplate.getExpire(key, TimeUnit.MILLISECONDS);
                if (pttlMs != null && pttlMs == -2L) {
                    return null;
                }
                if (pttlMs == null || pttlMs <= 0L) {
                    return Duration.ofMillis(MAX_L1_MICRO_TTL_MILLIS);
                }
                return Duration.ofMillis(Math.min(MAX_L1_MICRO_TTL_MILLIS, pttlMs));
            } catch (Exception ex) {
                log.debug("读取 Redis 权限缓存 PTTL 失败，回退默认微缓存窗口: key={}, error={}", key, ex.getMessage());
                return Duration.ofMillis(MAX_L1_MICRO_TTL_MILLIS);
            }
        }

        @Override
        public void set(String key, String value, long timeoutSeconds) {
            if (key == null || timeoutSeconds == 0L) {
                return;
            }
            if (timeoutSeconds > 0L) {
                redisTemplate.opsForValue().set(key, value, timeoutSeconds, TimeUnit.SECONDS);
            } else {
                redisTemplate.opsForValue().set(key, value);
            }
            // 同步写入本地 L1 微缓存（最长 5 秒短 TTL 防脱靶）
            long localTtlSeconds = timeoutSeconds > 0L ? Math.min(timeoutSeconds, 5L) : 5L;
            localFallback.set(key, value, Duration.ofSeconds(localTtlSeconds));
        }

        @Override
        public void delete(String key) {
            if (key == null) {
                return;
            }
            redisTemplate.delete(key);
            localFallback.delete(key);
        }

        @Override
        public void clearAll() {
            ScanOptions scanOptions = ScanOptions.scanOptions().match(CACHE_PREFIX + "*").count(CLEAR_BATCH_SIZE).build();
            List<String> batch = new ArrayList<>(CLEAR_BATCH_SIZE);
            redisTemplate.execute((RedisCallback<Void>) connection -> {
                if (connection instanceof RedisClusterConnection clusterConnection) {
                    int scanned = 0;
                    Iterable<RedisClusterNode> nodes = clusterConnection.clusterGetNodes();
                    if (nodes != null) {
                        for (RedisClusterNode node : nodes) {
                            if (node == null || !node.isMaster()) {
                                continue;
                            }
                            try (Cursor<byte[]> cursor = clusterConnection.scan(node, scanOptions)) {
                                scanned = drainAndUnlinkBatch(cursor, batch, scanned);
                            } catch (Exception e) {
                                log.warn("清理权限缓存 Cluster 分片游标扫描异常: node={}", node.asString(), e);
                            }
                            if (scanned >= CLEAR_SCAN_MAX_KEYS) {
                                log.warn("清理权限缓存 Cluster 扫描触发单次最大键数上限 {}", CLEAR_SCAN_MAX_KEYS);
                                break;
                            }
                        }
                    }
                } else {
                    try (Cursor<byte[]> cursor = connection.keyCommands().scan(scanOptions)) {
                        int scanned = drainAndUnlinkBatch(cursor, batch, 0);
                        if (scanned >= CLEAR_SCAN_MAX_KEYS) {
                            log.warn("清理权限缓存游标扫描触发单次最大键数上限 {}", CLEAR_SCAN_MAX_KEYS);
                        }
                    } catch (Exception e) {
                        log.warn("清理权限缓存游标扫描异常: ", e);
                    }
                }
                return null;
            });
            if (!batch.isEmpty()) {
                unlinkOrDelete(batch);
                batch.clear();
            }
            localFallback.clearAll();
        }

        private int drainAndUnlinkBatch(Cursor<byte[]> cursor, List<String> batch, int scanned) {
            if (cursor == null) {
                return scanned;
            }
            while (cursor.hasNext() && scanned < CLEAR_SCAN_MAX_KEYS) {
                String k = redisTemplate.getStringSerializer().deserialize(cursor.next());
                if (k != null && !k.isBlank()) {
                    batch.add(k);
                    scanned++;
                    if (batch.size() >= CLEAR_BATCH_SIZE) {
                        unlinkOrDelete(batch);
                        batch.clear();
                    }
                }
            }
            return scanned;
        }

        private void unlinkOrDelete(List<String> keys) {
            try {
                redisTemplate.unlink(keys);
            } catch (Exception ex) {
                log.debug("Redis UNLINK 不可用，降级为 DEL 清理权限缓存: {}", ex.getMessage());
                redisTemplate.delete(keys);
            }
        }

        @Override
        public void evictLocal(String key) {
            localFallback.evictLocal(key);
        }

        @Override
        public void clearLocal() {
            localFallback.clearLocal();
        }

        @Override
        public int getLocalCacheSize() {
            return localFallback.getLocalCacheSize();
        }
    }

    /**
     * 原生 JVM 有界单调 LRU 内存缓存适配器（复用 {@code ateng-boot-core} {@link ConcurrentLruCache}，无 Redis 单机/单测 100% 离线自洽）
     */
    public static class InMemoryPermissionCacheAdapter implements PermissionCacheAdapter {
        private static final int MAX_LOCAL_CACHE_SIZE = 10_000;
        private final ConcurrentLruCache<String, String> lruCache = new ConcurrentLruCache<>(MAX_LOCAL_CACHE_SIZE);

        @Override
        public String get(String key) {
            if (key == null) {
                return null;
            }
            return lruCache.get(key);
        }

        @Override
        public void set(String key, String value, long timeoutSeconds) {
            if (key == null || value == null || timeoutSeconds == 0L) {
                return;
            }
            if (timeoutSeconds > 0L) {
                lruCache.put(key, value, Duration.ofSeconds(timeoutSeconds));
            } else {
                lruCache.put(key, value);
            }
        }

        /**
         * 支持毫秒级精确 TTL 的本地缓存写入（供单层 Redis 适配器微缓存夹紧复用）
         */
        void set(String key, String value, Duration ttl) {
            if (key == null || value == null) {
                return;
            }
            if (ttl == null || ttl.isZero()) {
                lruCache.put(key, value);
            } else if (!ttl.isNegative()) {
                lruCache.put(key, value, ttl);
            }
        }

        @Override
        public void delete(String key) {
            if (key == null) {
                return;
            }
            lruCache.remove(key);
        }

        @Override
        public void clearAll() {
            lruCache.clear();
        }

        @Override
        public void evictLocal(String key) {
            delete(key);
        }

        @Override
        public void clearLocal() {
            clearAll();
        }

        @Override
        public int getLocalCacheSize() {
            return lruCache.size();
        }
    }

    /**
     * 本地内存缓存项封装
     */
    public static class LocalCacheItem {
        private final String value;
        private final long expireAt;

        public LocalCacheItem(String value, long expireAt) {
            this.value = value;
            this.expireAt = expireAt;
        }

        public String getValue() {
            return value;
        }

        public boolean isExpired() {
            return expireAt > 0 && System.currentTimeMillis() > expireAt;
        }
    }
}
