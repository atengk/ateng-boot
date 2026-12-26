package io.github.atengk.boot.realtime.satoken;

import cn.dev33.satoken.listener.SaTokenEventCenter;
import cn.dev33.satoken.listener.SaTokenListener;
import cn.dev33.satoken.stp.StpUtil;
import cn.dev33.satoken.stp.parameter.SaLoginParameter;
import cn.dev33.satoken.stp.parameter.SaLogoutParameter;
import io.github.atengk.boot.realtime.auth.DefaultRealtimeUserIdResolver;
import io.github.atengk.boot.realtime.auth.RealtimeHandshakeTicketService;
import io.github.atengk.boot.realtime.auth.RealtimeTokenFingerprintUtil;
import io.github.atengk.boot.realtime.auth.RealtimeUserIdResolver;
import io.github.atengk.boot.realtime.auth.RealtimeUserIdentity;
import io.github.atengk.boot.realtime.constant.RealtimeCloseStatus;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import io.github.atengk.boot.realtime.template.RealtimeTemplate;
import io.github.atengk.boot.realtime.websocket.RealtimeWebSocketEndpointSupport;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Sa-Token 1.46.0 安全事件联动侦听器
 * <p>
 * 全量对齐 Sa-Token 1.46.0 生命周期回调与工业级安全防线：
 * <ul>
 *     <li>前置快照预捕：覆写 {@code doBeforeLogout}/{@code doBeforeKickout}/{@code doBeforeReplaced}，
 *         在 Sa-Token 删除 Account-Session 前借助有界 LRU 缓存预捕获租户与归一化身份，防止删后退化为跨租户误踢；</li>
 *     <li>多端精准驱逐：携带具体 {@code tokenValue} 的 {@code doLogout}/{@code doReplaced} 仅按不可逆 SHA-256
 *         {@code tokenFingerprint} 精确切断对应设备，保留其余合法设备在线；账号级注销、{@code doKickout} 与匹配
 *         {@code kickout-disable-services}（默认仅 {@code "login"}）的 {@code doDisable} 触发账号级全端切断并联动撤销预签短票据；</li>
 *     <li>多端点体系联动：自动纳管全局 {@code auth.login-type} 与全部 WebSocket 附加端点 {@code login-type}；</li>
 *     <li>对称资源清理：实现 {@link DisposableBean} 在容器销毁时从静态 {@link SaTokenEventCenter} 对称摘除自身，杜绝内存泄漏。</li>
 * </ul>
 * </p>
 *
 * @author Ateng
 * @since 2026-10-21
 */
@Slf4j
public class RealtimeSaTokenListener implements SaTokenListener, DisposableBean {

    private static final int PRE_CAPTURE_CACHE_MAX_SIZE = 4096;
    private static final String DEFAULT_DISABLE_SERVICE = "login";

    private final RealtimeTemplate directTemplate;
    private final ObjectProvider<RealtimeTemplate> templateProvider;
    private final ObjectProvider<RealtimeHandshakeTicketService> ticketServiceProvider;
    private final RealtimeProperties properties;
    private final RealtimeUserIdResolver userIdResolver;

    /**
     * 有界 LRU 前置身份预捕缓存（虚拟线程友好 ReentrantLock 守护）
     */
    private final ReentrantLock preCaptureLock = new ReentrantLock();
    private final Map<String, RealtimeUserIdentity> preCapturedIdentities = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, RealtimeUserIdentity> eldest) {
            return size() > PRE_CAPTURE_CACHE_MAX_SIZE;
        }
    };

    public RealtimeSaTokenListener(RealtimeTemplate realtimeTemplate) {
        this(realtimeTemplate, new RealtimeProperties(), new DefaultRealtimeUserIdResolver());
    }

    public RealtimeSaTokenListener(RealtimeTemplate realtimeTemplate,
                                   RealtimeProperties properties,
                                   RealtimeUserIdResolver userIdResolver) {
        this.directTemplate = Objects.requireNonNull(realtimeTemplate, "realtimeTemplate must not be null");
        this.templateProvider = null;
        this.ticketServiceProvider = null;
        this.properties = properties != null ? properties : new RealtimeProperties();
        this.userIdResolver = Objects.requireNonNull(userIdResolver, "userIdResolver must not be null");
    }

    public RealtimeSaTokenListener(ObjectProvider<RealtimeTemplate> templateProvider,
                                   RealtimeProperties properties,
                                   RealtimeUserIdResolver userIdResolver,
                                   ObjectProvider<RealtimeHandshakeTicketService> ticketServiceProvider) {
        this.directTemplate = null;
        this.templateProvider = Objects.requireNonNull(templateProvider, "templateProvider must not be null");
        this.ticketServiceProvider = ticketServiceProvider;
        this.properties = properties != null ? properties : new RealtimeProperties();
        this.userIdResolver = Objects.requireNonNull(userIdResolver, "userIdResolver must not be null");
    }

    @Override
    public void doLogin(String loginType, Object loginId, String tokenValue, SaLoginParameter loginParameter) {
        // 登录事件无需切断连接
    }

    @Override
    public void doBeforeLogout(String loginType, Object loginId, String tokenValue, SaLogoutParameter logoutParameter) {
        preCaptureIdentity(loginType, loginId, tokenValue);
    }

    @Override
    public void doLogout(String loginType, Object loginId, String tokenValue) {
        // 单端登出携带具体 tokenValue 时仅精准切断对应令牌指纹；无 tokenValue（账号级注销）切断目标体系全部连接
        handleKickout(loginType, loginId, tokenValue, true, "账号登出 (doLogout)");
    }

    @Override
    public void doBeforeKickout(String loginType, Object loginId, String tokenValue, SaLogoutParameter logoutParameter) {
        preCaptureIdentity(loginType, loginId, tokenValue);
    }

    @Override
    public void doKickout(String loginType, Object loginId, String tokenValue) {
        handleKickout(loginType, loginId, tokenValue, false, "管理端强制踢人 (doKickout)");
    }

    @Override
    public void doBeforeReplaced(String loginType, Object loginId, String tokenValue, SaLogoutParameter logoutParameter) {
        preCaptureIdentity(loginType, loginId, tokenValue);
    }

    @Override
    public void doReplaced(String loginType, Object loginId, String tokenValue) {
        handleKickout(loginType, loginId, tokenValue, true, "顶人下线 (doReplaced)");
    }

    @Override
    public void doDisable(String loginType, Object loginId, String service, int level, long disableTime) {
        if (!isKickoutDisableService(properties, service)) {
            log.debug("[Realtime] 忽略非登录封禁服务事件，保留现有实时长连接: loginType={}, loginId={}, service={}, level={}",
                    loginType, loginId, service, level);
            return;
        }
        handleKickout(loginType, loginId, null, false,
                "账号封禁 (doDisable, service=" + service + ", level=" + level + ")");
    }

    @Override
    public void doUntieDisable(String loginType, Object loginId, String service) {
        // 解封事件无需切断
    }

    @Override
    public void doOpenSafe(String loginType, String tokenValue, String service, long safeTime) {
        // 二级认证开启
    }

    @Override
    public void doCloseSafe(String loginType, String tokenValue, String service) {
        // 二级认证关闭
    }

    @Override
    public void doCreateSession(String id) {
        // Session 创建
    }

    @Override
    public void doLogoutSession(String id) {
        // Session 注销
    }

    @Override
    public void doRenewTimeout(String loginType, Object loginId, String tokenValue, long timeout) {
        // Token 续期（已严格对齐 Sa-Token 1.46.0 参数顺序）
    }

    @Override
    public void destroy() {
        try {
            SaTokenEventCenter.removeListener(this);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError err) {
                throw err;
            }
            log.debug("[Realtime] 容器销毁时从 SaTokenEventCenter 摘除监听器出现非致命异常: {}", t.getMessage());
        }
        preCaptureLock.lock();
        try {
            preCapturedIdentities.clear();
        } finally {
            if (preCaptureLock.isHeldByCurrentThread()) {
                preCaptureLock.unlock();
            }
        }
    }

    private void preCaptureIdentity(String loginType, Object loginId, String tokenValue) {
        if (loginId == null) {
            return;
        }
        String actualLoginType = normalizeLoginType(loginType);
        if (!isManagedLoginType(properties, actualLoginType)) {
            return;
        }
        try {
            RealtimeUserIdentity identity = userIdResolver.resolve(actualLoginType, loginId, null);
            if (identity != null && identity.hasUserId()) {
                String cacheKey = buildPreCaptureKey(actualLoginType, loginId, tokenValue);
                preCaptureLock.lock();
                try {
                    preCapturedIdentities.put(cacheKey, identity);
                } finally {
                    if (preCaptureLock.isHeldByCurrentThread()) {
                        preCaptureLock.unlock();
                    }
                }
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError err) {
                throw err;
            }
            log.debug("[Realtime] 前置事件预捕获身份快照异常（已忽略）: loginType={}, loginId={}, error={}",
                    actualLoginType, loginId, t.getMessage());
        }
    }

    private RealtimeUserIdentity consumePreCapturedIdentity(String loginType, Object loginId, String tokenValue) {
        String keyWithToken = buildPreCaptureKey(loginType, loginId, tokenValue);
        String keyAccount = buildPreCaptureKey(loginType, loginId, null);
        preCaptureLock.lock();
        try {
            RealtimeUserIdentity found = preCapturedIdentities.remove(keyWithToken);
            if (found == null && !keyWithToken.equals(keyAccount)) {
                found = preCapturedIdentities.remove(keyAccount);
            }
            return found;
        } finally {
            if (preCaptureLock.isHeldByCurrentThread()) {
                preCaptureLock.unlock();
            }
        }
    }

    private static String buildPreCaptureKey(String loginType, Object loginId, String tokenValue) {
        String fp = RealtimeTokenFingerprintUtil.fingerprint(tokenValue);
        return loginType + "|" + loginId + "|" + (fp != null ? fp : "*");
    }

    private void handleKickout(String loginType, Object loginId, String tokenValue, boolean singleTokenScoped, String reason) {
        if (loginId == null) {
            return;
        }
        String actualLoginType = normalizeLoginType(loginType);
        if (!isManagedLoginType(properties, actualLoginType)) {
            log.debug("[Realtime] 忽略非受管账号体系 Sa-Token 安全事件: managedTypes={}, actualLoginType={}, reason={}",
                    RealtimeWebSocketEndpointSupport.resolveManagedLoginTypes(properties), loginType, reason);
            return;
        }
        try {
            RealtimeUserIdentity identity = consumePreCapturedIdentity(actualLoginType, loginId, tokenValue);
            if (identity == null || !identity.hasUserId()) {
                identity = userIdResolver.resolve(actualLoginType, loginId, null);
            }
            if (identity == null || !identity.hasUserId()) {
                log.warn("[Realtime] Sa-Token 安全事件身份归一化为空，跳过强退: loginType={}, loginId={}, reason={}",
                        actualLoginType, loginId, reason);
                return;
            }
            String tokenFingerprint = singleTokenScoped ? RealtimeTokenFingerprintUtil.fingerprint(tokenValue) : null;
            revokePreIssuedTickets(actualLoginType, identity.userId(), tokenFingerprint);
            RealtimeTemplate template = resolveTemplate();
            if (template == null) {
                return;
            }
            dispatchKickout(
                    template,
                    properties,
                    actualLoginType,
                    identity.userId(),
                    identity.tenantId(),
                    tokenFingerprint,
                    reason,
                    false
            );
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError err) {
                throw err;
            }
            log.warn("[Realtime] 处理 Sa-Token 安全下线联动切断异常，受控防御防止阻断业务事务: loginType={}, loginId={}, reason={}, error={}",
                    actualLoginType, loginId, reason, t.getMessage());
        }
    }

    private void revokePreIssuedTickets(String loginType, String userId, String tokenFingerprint) {
        if (ticketServiceProvider == null) {
            return;
        }
        try {
            RealtimeHandshakeTicketService ticketService = ticketServiceProvider.getIfAvailable();
            if (ticketService == null) {
                return;
            }
            if (tokenFingerprint != null) {
                ticketService.revokeTokenTickets(loginType, tokenFingerprint);
            } else {
                ticketService.revokeUserTickets(loginType, userId);
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError err) {
                throw err;
            }
            log.debug("[Realtime] 联动撤销预签发短票据异常（已忽略）: loginType={}, userId={}, error={}",
                    loginType, userId, t.getMessage());
        }
    }

    private RealtimeTemplate resolveTemplate() {
        if (directTemplate != null) {
            return directTemplate;
        }
        return templateProvider != null ? templateProvider.getIfAvailable() : null;
    }

    static void dispatchKickout(RealtimeTemplate realtimeTemplate,
                                RealtimeProperties properties,
                                String loginType,
                                String userId,
                                Long tenantId,
                                String tokenFingerprint,
                                String reason,
                                boolean localOnly) {
        if (realtimeTemplate == null || userId == null || userId.isBlank()) {
            return;
        }
        String actualLoginType = normalizeLoginType(loginType);
        if (!isManagedLoginType(properties, actualLoginType)) {
            log.debug("[Realtime] 忽略非受管账号体系安全下线同步事件: managedTypes={}, actualLoginType={}, reason={}",
                    RealtimeWebSocketEndpointSupport.resolveManagedLoginTypes(properties), actualLoginType, reason);
            return;
        }
        try {
            log.info("[Realtime] 捕获 Sa-Token 安全下线事件，触发{}切断: loginType={}, userId={}, tenantId={}, singleToken={}, reason={}",
                    localOnly ? "本节点本地" : "跨集群", actualLoginType, userId, tenantId, tokenFingerprint != null, reason);
            if (localOnly) {
                realtimeTemplate.kickoutUserLocally(userId, tenantId, actualLoginType, tokenFingerprint, RealtimeCloseStatus.USER_KICKED_OUT);
            } else if (tokenFingerprint != null) {
                realtimeTemplate.kickoutUserByToken(userId, tenantId, actualLoginType, tokenFingerprint, RealtimeCloseStatus.USER_KICKED_OUT);
            } else if (tenantId != null) {
                realtimeTemplate.kickoutUser(userId, tenantId, actualLoginType, RealtimeCloseStatus.USER_KICKED_OUT);
            } else {
                realtimeTemplate.kickoutUser(userId, (Long) null, actualLoginType, RealtimeCloseStatus.USER_KICKED_OUT);
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError err) {
                throw err;
            }
            log.warn("[Realtime] 处理 Sa-Token 安全下线联动切断异常，受控防御防止阻断业务事务: loginType={}, userId={}, reason={}, error={}",
                    actualLoginType, userId, reason, t.getMessage());
        }
    }

    static boolean isManagedLoginType(RealtimeProperties properties, String actualLoginType) {
        Set<String> managed = RealtimeWebSocketEndpointSupport.resolveManagedLoginTypes(properties);
        return managed.contains(normalizeLoginType(actualLoginType));
    }

    static boolean isKickoutDisableService(RealtimeProperties properties, String service) {
        String normalizedService = (service == null || service.isBlank()) ? DEFAULT_DISABLE_SERVICE : service.trim();
        Collection<String> configured = (properties != null && properties.getAuth() != null)
                ? properties.getAuth().getKickoutDisableServices()
                : null;
        if (configured == null || configured.isEmpty()) {
            return DEFAULT_DISABLE_SERVICE.equalsIgnoreCase(normalizedService);
        }
        for (String item : configured) {
            if (item != null && !item.isBlank() && item.trim().equalsIgnoreCase(normalizedService)) {
                return true;
            }
        }
        return false;
    }

    static String resolveExpectedLoginType(RealtimeProperties properties) {
        RealtimeProperties.AuthProperties authProps = properties != null ? properties.getAuth() : null;
        if (authProps == null || authProps.getLoginType() == null || authProps.getLoginType().isBlank()) {
            return StpUtil.TYPE;
        }
        return authProps.getLoginType().trim();
    }

    static String normalizeLoginType(String loginType) {
        return (loginType == null || loginType.isBlank()) ? StpUtil.TYPE : loginType.trim();
    }
}
