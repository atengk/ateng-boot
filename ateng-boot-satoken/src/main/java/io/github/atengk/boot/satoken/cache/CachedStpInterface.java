package io.github.atengk.boot.satoken.cache;

import cn.dev33.satoken.model.wrapperInfo.SaDisableWrapperInfo;
import cn.dev33.satoken.stp.StpInterface;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.satoken.metrics.SaTokenMetricsRecorder;
import io.github.atengk.boot.satoken.model.ParsedLoginId;
import io.github.atengk.boot.satoken.properties.SaTokenProperties;
import io.github.atengk.boot.satoken.util.LoginHelper;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

/**
 * Sa-Token 两级高并发权限与角色缓存数据源适配器
 * <p>
 * 实现 [用户ID -> 角色编码集] 与 [角色编码 -> 权限码集] 两级缓存切片，并增强以下工业级防线：
 * <ul>
 *     <li><b>按 Key 单飞防击穿（Single-Flight）</b>：缓存冷启动或热刷新瞬间，同一 Key 的高并发请求合并为单次回源 DB；</li>
 *     <li><b>空哨兵零永久键防线</b>：当 {@code empty-ttl <= 0} 时跳过空哨兵写入，彻底杜绝 Redis 写入永不过期 {@code __EMPTY__} 键；</li>
 *     <li><b>零双重 Jitter</b>：检测到已委派 {@code TwoLevelCache} 时将防雪崩 Jitter 全权交给两级缓存，避免双重叠乘拉长 TTL；</li>
 *     <li><b>Sa-Token 1.46.0 封禁回源适配</b>：覆写 {@link #isDisabled}，自动在主体归属租户上下文内回源 {@link UserRolePermissionLoader#isDisabled}。</li>
 * </ul>
 * </p>
 *
 * @author Ateng
 * @since 2026-10-17
 */
@Slf4j
public class CachedStpInterface implements StpInterface {

    /**
     * 空集合哨兵常量，用于防缓存穿透
     */
    public static final String EMPTY_SENTINEL = "__EMPTY__";

    private final UserRolePermissionLoader loader;
    private final PermissionCacheService cacheService;
    private final SaTokenProperties properties;
    private final SaTokenMetricsRecorder metricsRecorder;

    /**
     * 按缓存 Key 单飞合并表，防止冷启动或缓存刚刷新时并发线程同时击穿数据库
     */
    private final ConcurrentHashMap<String, InFlightLoad> inFlightLoads = new ConcurrentHashMap<>();

    public CachedStpInterface(UserRolePermissionLoader loader,
                              PermissionCacheService cacheService,
                              SaTokenProperties properties) {
        this(loader, cacheService, properties, SaTokenMetricsRecorder.NOOP);
    }

    public CachedStpInterface(UserRolePermissionLoader loader,
                              PermissionCacheService cacheService,
                              SaTokenProperties properties,
                              SaTokenMetricsRecorder metricsRecorder) {
        this.loader = loader;
        this.cacheService = cacheService;
        this.properties = properties;
        this.metricsRecorder = metricsRecorder != null ? metricsRecorder : SaTokenMetricsRecorder.NOOP;
    }

    @Override
    public List<String> getRoleList(Object loginId, String loginType) {
        if (loginId == null) {
            return Collections.emptyList();
        }
        ParsedLoginId parsed = LoginHelper.parseCompositeLoginId(loginId, loginType);
        String ownerTenantId = resolveOwnerTenantId(parsed, loginType);
        return getRoleList(parsed, loginType, ownerTenantId);
    }

    private List<String> getRoleList(ParsedLoginId parsed, String loginType, String ownerTenantId) {
        String userId = parsed != null ? parsed.userId() : null;
        if (userId == null || userId.isBlank()) {
            return Collections.emptyList();
        }
        String cacheKey = PermissionCacheService.buildUserRolesKey(userId, loginType, ownerTenantId);
        return getOrLoadCachedList(cacheKey, () -> runInTenantScope(ownerTenantId, () ->
                ownerTenantId != null
                        ? loader.loadRolesByUserId(userId, loginType, ownerTenantId)
                        : loader.loadRolesByUserId(userId, loginType)));
    }

    @Override
    public List<String> getPermissionList(Object loginId, String loginType) {
        if (loginId == null) {
            return Collections.emptyList();
        }
        ParsedLoginId parsed = LoginHelper.parseCompositeLoginId(loginId, loginType);
        String userId = parsed.userId();
        if (userId == null || userId.isBlank()) {
            return Collections.emptyList();
        }
        String ownerTenantId = resolveOwnerTenantId(parsed, loginType);

        // 1. 获取用户所属角色列表
        List<String> roles = getRoleList(parsed, loginType, ownerTenantId);

        // 2. 汇总各角色关联的权限集
        Set<String> permissionSet = new LinkedHashSet<>();
        if (roles != null && !roles.isEmpty()) {
            for (String roleCode : roles) {
                if (roleCode == null || roleCode.isBlank()) {
                    continue;
                }
                permissionSet.addAll(getPermissionsByRole(roleCode, loginType, ownerTenantId));
            }
        }

        // 3. 汇总用户个人特有的额外直属权限集
        permissionSet.addAll(getDirectPermissions(parsed, loginType, ownerTenantId));

        return new ArrayList<>(permissionSet);
    }

    @Override
    public SaDisableWrapperInfo isDisabled(Object loginId, String service, String loginType) {
        if (loginId == null || loader == null) {
            return SaDisableWrapperInfo.createNotDisabled();
        }
        ParsedLoginId parsed = LoginHelper.parseCompositeLoginId(loginId, loginType);
        String userId = parsed != null ? parsed.userId() : null;
        if (userId == null || userId.isBlank()) {
            return SaDisableWrapperInfo.createNotDisabled();
        }
        String ownerTenantId = resolveOwnerTenantId(parsed, loginType);
        boolean disabled = runInTenantScope(ownerTenantId,
                () -> loader.isDisabled(userId, service, loginType, ownerTenantId));
        if (!disabled) {
            return SaDisableWrapperInfo.createNotDisabled();
        }
        long cacheSeconds = resolveSeconds(properties != null && properties.getPermissionCache() != null
                ? properties.getPermissionCache().getTimeout() : null);
        long effectiveTtl = cacheSeconds > 0L ? cacheSeconds : 300L;
        return SaDisableWrapperInfo.createDisabled(effectiveTtl, 1);
    }

    /**
     * 根据角色编码从二级缓存或业务数据源获取权限码集合
     *
     * @param roleCode 角色编码
     * @return 权限码集合
     */
    public List<String> getPermissionsByRole(String roleCode) {
        return getPermissionsByRole(roleCode, null);
    }

    /**
     * 根据角色编码与账号体系标识从二级缓存或业务数据源获取权限码集合
     *
     * @param roleCode  角色编码
     * @param loginType 账号体系类型标识
     * @return 权限码集合
     */
    public List<String> getPermissionsByRole(String roleCode, String loginType) {
        return getPermissionsByRole(roleCode, loginType, null);
    }

    private List<String> getPermissionsByRole(String roleCode, String loginType, String explicitOwnerTenantId) {
        if (roleCode == null || roleCode.isBlank()) {
            return Collections.emptyList();
        }
        if (isTenantScopedEnabled()) {
            String tenantId = (explicitOwnerTenantId != null && !explicitOwnerTenantId.isBlank())
                    ? explicitOwnerTenantId.trim()
                    : resolveCurrentTenantId(loginType);
            if (tenantId != null) {
                String cacheKey = PermissionCacheService.buildRolePermsKey(roleCode, loginType, tenantId);
                return getOrLoadCachedList(cacheKey, () -> runInTenantScope(tenantId,
                        () -> loader.loadPermissionsByRole(roleCode, loginType, tenantId)));
            }
        }
        String cacheKey = PermissionCacheService.buildRolePermsKey(roleCode, loginType);
        return getOrLoadCachedList(cacheKey, () -> runInTenantScope(explicitOwnerTenantId, () ->
                (loginType == null || loginType.isBlank())
                        ? loader.loadPermissionsByRole(roleCode)
                        : loader.loadPermissionsByRole(roleCode, loginType)));
    }

    private String resolveOwnerTenantId(ParsedLoginId parsed, String loginType) {
        if (parsed != null && parsed.hasTenant()) {
            return parsed.tenantId().trim();
        }
        if (isTenantScopedEnabled()) {
            return resolveCurrentTenantId(loginType);
        }
        return null;
    }

    private <T> T runInTenantScope(String tenantId, Supplier<T> supplier) {
        if (tenantId == null || tenantId.isBlank()) {
            return supplier.get();
        }
        return TenantContextHolder.runWithTenant(tenantId.trim(), supplier);
    }

    private boolean isTenantScopedEnabled() {
        return properties != null
                && properties.getPermissionCache() != null
                && properties.getPermissionCache().isTenantScoped();
    }

    private String resolveCurrentTenantId(String loginType) {
        try {
            String sessionTenantId = (loginType == null || loginType.isBlank())
                    ? LoginHelper.getTenantId()
                    : LoginHelper.getTenantId(loginType);
            if (sessionTenantId != null && !sessionTenantId.isBlank()) {
                return sessionTenantId.trim();
            }
        } catch (Exception ex) {
            log.debug("读取会话租户标识失败，回退至上下文租户: loginType={}, error={}", loginType, ex.toString());
        }
        String contextTenantId = TenantContextHolder.getTenantId();
        return (contextTenantId != null && !contextTenantId.isBlank()) ? contextTenantId.trim() : null;
    }

    /**
     * 根据用户 ID 从辅助缓存或业务数据源获取个人直属权限码集合
     *
     * @param userId 用户唯一标识
     * @return 直属权限码集合
     */
    public List<String> getDirectPermissions(String userId) {
        return getDirectPermissions(userId, null);
    }

    /**
     * 根据用户 ID 与账号体系标识从辅助缓存或业务数据源获取个人直属权限码集合
     *
     * @param userId    用户唯一标识
     * @param loginType 账号体系类型标识
     * @return 直属权限码集合
     */
    public List<String> getDirectPermissions(String userId, String loginType) {
        if (userId == null || userId.isBlank()) {
            return Collections.emptyList();
        }
        ParsedLoginId parsed = LoginHelper.parseCompositeLoginId(userId, loginType);
        String ownerTenantId = resolveOwnerTenantId(parsed, loginType);
        return getDirectPermissions(parsed, loginType, ownerTenantId);
    }

    private List<String> getDirectPermissions(ParsedLoginId parsed, String loginType, String ownerTenantId) {
        String plainUserId = parsed != null ? parsed.userId() : null;
        if (plainUserId == null || plainUserId.isBlank()) {
            return Collections.emptyList();
        }
        String cacheKey = PermissionCacheService.buildUserPermsKey(plainUserId, loginType, ownerTenantId);
        return getOrLoadCachedList(cacheKey, () -> runInTenantScope(ownerTenantId, () ->
                ownerTenantId != null
                        ? loader.loadDirectPermissionsByUserId(plainUserId, loginType, ownerTenantId)
                        : loader.loadDirectPermissionsByUserId(plainUserId, loginType)));
    }

    private List<String> getOrLoadCachedList(String cacheKey, Supplier<List<String>> sourceSupplier) {
        // 1. 快路径：查询缓存
        String cachedVal = cacheService.get(cacheKey);
        if (cachedVal != null) {
            if (EMPTY_SENTINEL.equals(cachedVal)) {
                metricsRecorder.recordPermissionCache("cache", "empty_hit");
                return Collections.emptyList();
            }
            metricsRecorder.recordPermissionCache("cache", "hit");
            return deserializeList(cachedVal);
        }

        // 2. 按 Key 单飞合并：同 Key 高并发冷启动仅放行 1 个线程回源数据库，其余线程复用结果
        Thread currentThread = Thread.currentThread();
        InFlightLoad created = new InFlightLoad(currentThread);
        InFlightLoad existing = inFlightLoads.putIfAbsent(cacheKey, created);
        if (existing != null) {
            if (existing.ownerThread == currentThread) {
                // 同线程递归调用安全直通，避免自死锁
                return loadAndPopulateCache(cacheKey, sourceSupplier);
            }
            return awaitInFlightLoad(existing);
        }

        try {
            // 二次检查缓存，消除前序单飞刚写回的微小竞态窗口
            String rechecked = cacheService.get(cacheKey);
            if (rechecked != null) {
                List<String> recheckedList;
                if (EMPTY_SENTINEL.equals(rechecked)) {
                    metricsRecorder.recordPermissionCache("cache", "empty_hit");
                    recheckedList = Collections.emptyList();
                } else {
                    metricsRecorder.recordPermissionCache("cache", "hit");
                    recheckedList = deserializeList(rechecked);
                }
                created.future.complete(recheckedList);
                return recheckedList;
            }

            List<String> loaded = loadAndPopulateCache(cacheKey, sourceSupplier);
            created.future.complete(loaded);
            return loaded;
        } catch (Throwable ex) {
            created.future.completeExceptionally(ex);
            rethrowUnchecked(ex);
            return Collections.emptyList();
        } finally {
            inFlightLoads.remove(cacheKey, created);
        }
    }

    private List<String> loadAndPopulateCache(String cacheKey, Supplier<List<String>> sourceSupplier) {
        metricsRecorder.recordPermissionCache("loader", "miss");
        List<String> loaded = sourceSupplier.get();
        long emptyTtlSeconds = resolveSeconds(properties != null && properties.getPermissionCache() != null
                ? properties.getPermissionCache().getEmptyTtl() : null);
        if (loaded == null || loaded.isEmpty()) {
            // 仅当 emptyTtl > 0 时才写入空哨兵；<= 0 表示禁用空哨兵缓存，严禁写入永不过期 __EMPTY__ 键
            if (emptyTtlSeconds > 0L) {
                cacheService.set(cacheKey, EMPTY_SENTINEL, emptyTtlSeconds);
            }
            return Collections.emptyList();
        }

        List<String> cleanList = loaded.stream()
                .filter(item -> item != null && !item.isBlank())
                .distinct()
                .toList();
        if (cleanList.isEmpty()) {
            if (emptyTtlSeconds > 0L) {
                cacheService.set(cacheKey, EMPTY_SENTINEL, emptyTtlSeconds);
            }
            return Collections.emptyList();
        }

        long baseTimeoutSeconds = resolveSeconds(properties != null && properties.getPermissionCache() != null
                ? properties.getPermissionCache().getTimeout() : null);
        long effectiveBase = baseTimeoutSeconds > 0L ? baseTimeoutSeconds : 300L;
        // 当底层已启用 TwoLevelCache 时由其内部统一执行防雪崩 Jitter，避免外层叠加双重 Jitter
        long ttl = cacheService.isTwoLevelAdapterActive()
                ? effectiveBase
                : calculateTtlWithJitter(effectiveBase);
        cacheService.set(cacheKey, serializeList(cleanList), ttl);
        return cleanList;
    }

    private List<String> awaitInFlightLoad(InFlightLoad flight) {
        try {
            return flight.future.get();
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待并发权限回源加载被中断", ie);
        } catch (ExecutionException ee) {
            Throwable cause = ee.getCause() != null ? ee.getCause() : ee;
            rethrowUnchecked(cause);
            return Collections.emptyList();
        }
    }

    @SuppressWarnings("unchecked")
    private static <E extends Throwable> void rethrowUnchecked(Throwable ex) throws E {
        throw (E) ex;
    }

    private static long resolveSeconds(java.time.Duration duration) {
        return duration != null ? duration.toSeconds() : 0L;
    }

    /**
     * 计算带 10%~20% 动态随机 Jitter 浮动的防雪崩 TTL
     *
     * @param baseTimeoutSeconds 基础 TTL（秒）
     * @return 带 Jitter 浮动的 TTL（秒）
     */
    private long calculateTtlWithJitter(long baseTimeoutSeconds) {
        if (baseTimeoutSeconds <= 0) {
            return 300L;
        }
        long minJitter = Math.max(1, baseTimeoutSeconds / 10);
        long maxJitter = Math.max(minJitter + 1, baseTimeoutSeconds / 5);
        long jitter = ThreadLocalRandom.current().nextLong(minJitter, maxJitter + 1);
        return baseTimeoutSeconds + jitter;
    }

    /**
     * 序列化字符串列表为纯净 JSON 字符串
     */
    private String serializeList(List<String> list) {
        try {
            return JsonUtil.toJsonString(list);
        } catch (Exception e) {
            log.warn("序列化权限列表异常: ", e);
            return "[]";
        }
    }

    /**
     * 反序列化纯净 JSON 字符串为字符串列表
     */
    private List<String> deserializeList(String json) {
        try {
            return JsonUtil.parseList(json, String.class);
        } catch (Exception e) {
            log.warn("反序列化权限列表异常: json={}", json, e);
            return Collections.emptyList();
        }
    }

    private static final class InFlightLoad {
        private final Thread ownerThread;
        private final CompletableFuture<List<String>> future = new CompletableFuture<>();

        private InFlightLoad(Thread ownerThread) {
            this.ownerThread = ownerThread;
        }
    }
}
