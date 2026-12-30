package io.github.atengk.boot.realtime.auth;

import cn.dev33.satoken.SaManager;
import cn.dev33.satoken.session.SaSession;
import cn.dev33.satoken.stp.StpLogic;
import cn.dev33.satoken.stp.StpUtil;
import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.satoken.constant.SaTokenConstant;
import io.github.atengk.boot.satoken.model.ChallengeTokenSnapshot;
import io.github.atengk.boot.satoken.model.LoginUser;
import io.github.atengk.boot.satoken.properties.SaTokenProperties;
import io.github.atengk.boot.satoken.spi.TenantHeaderSwitchValidator;
import io.github.atengk.boot.satoken.util.ChallengeTokenHelper;
import io.github.atengk.boot.satoken.util.LoginHelper;
import io.github.atengk.boot.satoken.util.TempTokenHelper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpStatus;
import org.springframework.util.ClassUtils;

import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * {@code ateng-boot-satoken} 弱依赖隔离桥接助手
 * <p>
 * 仅在类路径存在 {@code LoginHelper} 时才触发内部 {@link Bridge} 类加载，
 * 保障仅引入纯 {@code sa-token-spring-boot3-starter} 的应用在运行时绝不抛出 {@link NoClassDefFoundError}。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-02
 */
@Slf4j
final class AtengSaTokenSupport {

    private static final boolean AVAILABLE = ClassUtils.isPresent(
            "io.github.atengk.boot.satoken.util.LoginHelper",
            AtengSaTokenSupport.class.getClassLoader()
    );

    private AtengSaTokenSupport() {
    }

    static boolean isAvailable() {
        return AVAILABLE;
    }

    static StpLogic getStpLogic(String loginType) {
        if (!AVAILABLE) {
            return null;
        }
        return Bridge.getStpLogic(loginType);
    }

    static LoginUserInfo extractLoginUser(SaSession session) {
        if (!AVAILABLE || session == null) {
            return null;
        }
        return Bridge.extractLoginUser(session);
    }

    static void restoreLoginUserInExtraAttributes(Map<String, Object> extraAttributes) {
        if (!AVAILABLE || extraAttributes == null || extraAttributes.isEmpty()) {
            return;
        }
        Bridge.restoreLoginUserInExtraAttributes(extraAttributes);
    }

    static boolean isAccountDisabled(String loginType, Object loginId, Collection<String> services) {
        if (!AVAILABLE || loginId == null) {
            return false;
        }
        return Bridge.isAccountDisabled(loginType, loginId, services);
    }

    static RealtimeUserIdentity tryResolveFromLoginUser(String rawLoginId, Object loginUser) {
        if (!AVAILABLE || loginUser == null) {
            return null;
        }
        return Bridge.tryResolveFromLoginUser(rawLoginId, loginUser);
    }

    static RealtimeUserIdentity tryResolveFromAccountSession(String loginType, String rawLoginId) {
        if (!AVAILABLE || rawLoginId == null || rawLoginId.isBlank()) {
            return null;
        }
        return Bridge.tryResolveFromAccountSession(loginType, rawLoginId);
    }

    static RealtimeHandshakeTicket buildTicketFromCurrentSession(String endpointId, Set<String> scopes) {
        if (!AVAILABLE) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "当前未引入 ateng-boot-satoken，无法从 Sa-Token 会话签发握手短票据");
        }
        return Bridge.buildTicketFromCurrentSession(endpointId, scopes);
    }

    static Long resolveSwitchedTenantId(RealtimeHandshakeContext context,
                                        String loginType,
                                        Object loginId,
                                        Long originTenantId,
                                        Object rawLoginUser,
                                        String configuredHeaderName,
                                        boolean allowQueryTenantSwitch,
                                        ApplicationContext applicationContext) {
        if (!AVAILABLE) {
            return originTenantId;
        }
        return Bridge.resolveSwitchedTenantId(
                context, loginType, loginId, originTenantId, rawLoginUser,
                configuredHeaderName, allowQueryTenantSwitch, applicationContext);
    }

    static RealtimeHandshakeTicket consumeTempTokenToTicket(String tempToken, String endpointId, Set<String> scopes) {
        if (!AVAILABLE) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "当前未引入 ateng-boot-satoken，无法通过 TempTokenHelper 兑换握手短票据");
        }
        return Bridge.consumeTempTokenToTicket(tempToken, endpointId, scopes);
    }

    static RealtimeHandshakeTicket consumeChallengeTokenToTicket(Object challengeTokenHelper,
                                                                 String challengeToken,
                                                                 String endpointId,
                                                                 Set<String> scopes) {
        if (!AVAILABLE) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "当前未引入 ateng-boot-satoken，无法通过 ChallengeTokenHelper 兑换握手短票据");
        }
        return Bridge.consumeChallengeTokenToTicket(challengeTokenHelper, challengeToken, endpointId, scopes);
    }

    record LoginUserInfo(Object rawLoginUser,
                         String userId,
                         String tenantId,
                         String userName,
                         String userAccount,
                         Set<String> roles,
                         Set<String> permissions) {
    }

    private static final class Bridge {

        private Bridge() {
        }

        private static StpLogic getStpLogic(String loginType) {
            return LoginHelper.getStpLogic(loginType);
        }

        private static LoginUserInfo extractLoginUser(SaSession session) {
            Object rawUser = session.get(SaTokenConstant.LOGIN_USER_KEY);
            if (rawUser == null) {
                return null;
            }
            LoginUser loginUser = convertToLoginUser(rawUser);
            if (loginUser == null) {
                return null;
            }
            return new LoginUserInfo(
                    loginUser,
                    loginUser.getUserId(),
                    loginUser.getTenantId(),
                    loginUser.getUserName(),
                    loginUser.getUserAccount(),
                    loginUser.getRoles() != null ? loginUser.getRoles() : Collections.emptySet(),
                    loginUser.getPermissions() != null ? loginUser.getPermissions() : Collections.emptySet()
            );
        }

        private static void restoreLoginUserInExtraAttributes(Map<String, Object> extraAttributes) {
            Object raw = extraAttributes.get("loginUser");
            if (raw == null || raw instanceof LoginUser) {
                return;
            }
            LoginUser converted = convertToLoginUser(raw);
            if (converted != null) {
                extraAttributes.put("loginUser", converted);
            }
        }

        private static LoginUser convertToLoginUser(Object rawUser) {
            if (rawUser instanceof LoginUser u) {
                return u;
            }
            try {
                if (rawUser instanceof String jsonStr && !jsonStr.isBlank()) {
                    return JsonUtil.parseObject(jsonStr, LoginUser.class);
                }
                if (rawUser instanceof Map<?, ?>) {
                    return JsonUtil.parseObject(JsonUtil.toJsonString(rawUser), LoginUser.class);
                }
            } catch (Exception ex) {
                log.debug("[Realtime] 还原 LoginUser 强类型对象失败: {}", ex.getMessage());
            }
            return null;
        }

        private static boolean isAccountDisabled(String loginType, Object loginId, Collection<String> services) {
            try {
                String effectiveType = (loginType == null || loginType.isBlank()) ? StpUtil.TYPE : loginType.trim();
                StpLogic logic = StpUtil.TYPE.equals(effectiveType)
                        ? StpUtil.getStpLogic()
                        : findRegisteredStpLogic(effectiveType);
                if (logic == null) {
                    return false;
                }
                if (services == null || services.isEmpty()) {
                    return logic.isDisable(loginId);
                }
                for (String service : services) {
                    if (service == null || service.isBlank()) {
                        continue;
                    }
                    String trimmed = service.trim();
                    if ("login".equalsIgnoreCase(trimmed)) {
                        if (logic.isDisable(loginId)) {
                            return true;
                        }
                    } else if (logic.isDisable(loginId, trimmed)) {
                        return true;
                    }
                }
                return false;
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError err) {
                    throw err;
                }
                log.debug("[Realtime] 复核短票据来源账号封禁态降级忽略: loginType={}, reason={}", loginType, t.getMessage());
                return false;
            }
        }

        private static RealtimeUserIdentity tryResolveFromLoginUser(String rawLoginId, Object loginUser) {
            if (!(loginUser instanceof LoginUser u)) {
                return null;
            }
            boolean explicitUserIdPresent = u.getUserId() != null && !u.getUserId().isBlank();
            String resolvedUserId = explicitUserIdPresent ? u.getUserId().trim() : rawLoginId;
            if (resolvedUserId == null || resolvedUserId.isBlank()) {
                return null;
            }
            Long tenantId = DefaultRealtimeUserIdResolver.parseLongOrNull(u.getTenantId());
            // 仅当 LoginUser 未显式给出 userId 时，才对原始复合 rawLoginId 执行启发式拆解，防止如 "2026_alice" 被误拆
            if (tenantId == null && !explicitUserIdPresent) {
                RealtimeUserIdentity split = DefaultRealtimeUserIdResolver.splitLongPrefix(resolvedUserId);
                if (split != null) {
                    return split;
                }
            }
            return RealtimeUserIdentity.of(resolvedUserId, tenantId);
        }

        private static RealtimeUserIdentity tryResolveFromAccountSession(String loginType, String rawLoginId) {
            try {
                String effectiveType = (loginType == null || loginType.isBlank())
                        ? StpUtil.TYPE
                        : loginType.trim();
                StpLogic logic = StpUtil.TYPE.equals(effectiveType)
                        ? StpUtil.getStpLogic()
                        : findRegisteredStpLogic(effectiveType);
                if (logic == null) {
                    return null;
                }
                SaSession accountSession = logic.getSessionByLoginId(rawLoginId, false);
                if (accountSession == null) {
                    return null;
                }
                LoginUserInfo info = extractLoginUser(accountSession);
                return info != null ? tryResolveFromLoginUser(rawLoginId, info.rawLoginUser()) : null;
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError err) {
                    throw err;
                }
                return null;
            }
        }

        private static StpLogic findRegisteredStpLogic(String loginType) {
            try {
                return SaManager.getStpLogic(loginType, false);
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError err) {
                    throw err;
                }
                return SaManager.stpLogicMap != null ? SaManager.stpLogicMap.get(loginType) : null;
            }
        }

        private static RealtimeHandshakeTicket buildTicketFromCurrentSession(String endpointId, Set<String> scopes) {
            String loginType = LoginHelper.getActiveLoginType();
            if (loginType == null || loginType.isBlank()) {
                loginType = StpUtil.TYPE;
            }
            if (!LoginHelper.isLogin(loginType)) {
                throw new BusinessException(CommonResultCode.UNAUTHORIZED, "当前未登录，无法签发 WebSocket 握手短票据");
            }
            String userId = LoginHelper.getUserId(loginType);
            if (userId == null || userId.isBlank()) {
                throw new BusinessException(CommonResultCode.UNAUTHORIZED, "无法提取当前登录用户标识");
            }
            StpLogic stpLogic = LoginHelper.getStpLogic(loginType);
            Object rawLoginIdObj = stpLogic != null ? stpLogic.getLoginIdDefaultNull() : null;
            String sourceLoginId = rawLoginIdObj != null ? String.valueOf(rawLoginIdObj) : userId;
            String rawToken = stpLogic != null ? stpLogic.getTokenValue() : null;
            String sourceTokenFingerprint = RealtimeTokenFingerprintUtil.fingerprint(rawToken);

            LoginUser loginUser = LoginHelper.getLoginUser(loginType);
            Long originTenantId = DefaultRealtimeUserIdResolver.parseLongOrNull(LoginHelper.getTenantId(loginType));
            Long workingTenantId = TenantContextHolder.getTenantIdAsLong();
            if (workingTenantId == null) {
                workingTenantId = originTenantId;
            }
            String deviceType = LoginHelper.getLoginDeviceType(loginType);
            Map<String, Object> extra = new HashMap<>();
            if (loginUser != null) {
                extra.put("loginUser", loginUser);
                if (loginUser.getUserName() != null) {
                    extra.put("userName", loginUser.getUserName());
                }
                if (loginUser.getUserAccount() != null) {
                    extra.put("userAccount", loginUser.getUserAccount());
                }
            }
            return RealtimeHandshakeTicket.builder()
                    .userId(userId)
                    .tenantId(workingTenantId)
                    .originTenantId(originTenantId)
                    .loginType(loginType)
                    .sourceLoginId(sourceLoginId)
                    .sourceTokenFingerprint(sourceTokenFingerprint)
                    .deviceType(deviceType != null && !deviceType.isBlank() ? deviceType : "default")
                    .authType(RealtimeHandshakeTicket.DEFAULT_AUTH_TYPE)
                    .scopes(scopes != null ? scopes : Collections.emptySet())
                    .roles(loginUser != null ? loginUser.getRoles() : Collections.emptySet())
                    .permissions(loginUser != null ? loginUser.getPermissions() : Collections.emptySet())
                    .endpointId(endpointId != null && !endpointId.isBlank() ? endpointId.trim() : null)
                    .extraAttributes(extra)
                    .build();
        }

        private static Long resolveSwitchedTenantId(RealtimeHandshakeContext context,
                                                    String loginType,
                                                    Object loginId,
                                                    Long originTenantId,
                                                    Object rawLoginUser,
                                                    String configuredHeaderName,
                                                    boolean allowQueryTenantSwitch,
                                                    ApplicationContext applicationContext) {
            if (context == null) {
                return originTenantId;
            }
            SaTokenProperties saTokenProps = applicationContext != null
                    ? applicationContext.getBeanProvider(SaTokenProperties.class).getIfAvailable()
                    : null;
            SaTokenProperties.TenantProperties saTenantProps = saTokenProps != null ? saTokenProps.getTenant() : null;
            String headerName = (configuredHeaderName != null && !configuredHeaderName.isBlank())
                    ? configuredHeaderName.trim()
                    : (saTenantProps != null && saTenantProps.getHeaderName() != null && !saTenantProps.getHeaderName().isBlank()
                            ? saTenantProps.getHeaderName().trim()
                            : DefaultRealtimeTenantResolver.DEFAULT_TENANT_HEADER);
            String rawTarget = context.getHeader(headerName);
            String source = "header(" + headerName + ")";
            if ((rawTarget == null || rawTarget.isBlank()) && allowQueryTenantSwitch) {
                rawTarget = context.getQueryParam("tenantId");
                source = "query(tenantId)";
            }
            if (rawTarget == null || rawTarget.isBlank()) {
                return originTenantId;
            }
            Long targetTenantId = DefaultRealtimeTenantResolver.parseTenantIdStrictly(rawTarget, source);
            if (Objects.equals(targetTenantId, originTenantId)) {
                return originTenantId;
            }
            String effectiveLoginType = (loginType != null && !loginType.isBlank()) ? loginType.trim() : StpUtil.TYPE;
            if (!isSuperAdminForHandshake(effectiveLoginType, rawLoginUser, loginId)) {
                throw new RealtimeAuthRejectedException(HttpStatus.FORBIDDEN,
                        "当前账号非平台超级管理员，无权切换目标租户");
            }
            if (saTenantProps == null || !saTenantProps.isAllowSuperAdminSwitch()) {
                throw new RealtimeAuthRejectedException(HttpStatus.FORBIDDEN,
                        "当前系统未开启平台超级管理员跨租户切换能力");
            }
            if (!isPlatformTenantAllowed(saTenantProps, originTenantId)) {
                throw new RealtimeAuthRejectedException(HttpStatus.FORBIDDEN,
                        "当前登录所属原始租户不在允许切换的平台租户白名单内");
            }
            TenantHeaderSwitchValidator validator = applicationContext != null
                    ? applicationContext.getBeanProvider(TenantHeaderSwitchValidator.class).getIfAvailable()
                    : null;
            String originStr = originTenantId != null ? String.valueOf(originTenantId) : null;
            if (validator != null && !validator.validate(String.valueOf(targetTenantId), originStr, effectiveLoginType, false)) {
                throw new RealtimeAuthRejectedException(HttpStatus.FORBIDDEN,
                        "目标租户未通过自定义 TenantHeaderSwitchValidator 校验");
            }
            return targetTenantId;
        }

        /**
         * 严格基于握手令牌直属主体判断超管权限（仅核验当前令牌关联的 LoginUser 与 StpLogic(loginId) 角色权限，
         * 严禁回落至无参 LoginHelper.isSuperAdmin() 读取 HTTP 线程 Cookie，彻底根治普通 Query Token 借超管 Cookie 越权切租户）
         */
        private static boolean isSuperAdminForHandshake(String effectiveLoginType, Object rawLoginUser, Object loginId) {
            if (rawLoginUser instanceof LoginUser u && matchesSuperAdmin(u.getRoles(), u.getPermissions())) {
                return true;
            }
            if (loginId != null) {
                StpLogic stpLogic = findRegisteredStpLogic(effectiveLoginType);
                if (stpLogic == null && StpUtil.TYPE.equals(effectiveLoginType)) {
                    stpLogic = StpUtil.getStpLogic();
                }
                if (stpLogic != null) {
                    try {
                        List<String> roleList = stpLogic.getRoleList(loginId);
                        List<String> permList = stpLogic.getPermissionList(loginId);
                        if (matchesSuperAdmin(roleList, permList)) {
                            return true;
                        }
                    } catch (Throwable ex) {
                        if (ex instanceof VirtualMachineError err) {
                            throw err;
                        }
                        log.debug("[Realtime] StpLogic 握手角色权限探测降级: loginType={}, reason={}",
                                effectiveLoginType, ex.getMessage());
                    }
                }
            }
            return false;
        }

        private static boolean matchesSuperAdmin(Collection<String> roles, Collection<String> permissions) {
            Set<String> superRoles = LoginHelper.getSuperAdminRoles();
            if (superRoles != null && !superRoles.isEmpty() && roles != null && !roles.isEmpty()) {
                for (String superRole : superRoles) {
                    if (superRole == null || superRole.isBlank()) {
                        continue;
                    }
                    for (String role : roles) {
                        if (role != null && superRole.trim().equalsIgnoreCase(role.trim())) {
                            return true;
                        }
                    }
                }
            }
            Set<String> superPerms = LoginHelper.getSuperAdminPermissions();
            if (superPerms != null && !superPerms.isEmpty() && permissions != null && !permissions.isEmpty()) {
                for (String superPerm : superPerms) {
                    if (superPerm == null || superPerm.isBlank()) {
                        continue;
                    }
                    for (String perm : permissions) {
                        if (perm != null && superPerm.trim().equalsIgnoreCase(perm.trim())) {
                            return true;
                        }
                    }
                }
            }
            return false;
        }

        private static RealtimeHandshakeTicket consumeTempTokenToTicket(String tempToken, String endpointId, Set<String> scopes) {
            if (tempToken == null || tempToken.isBlank()) {
                return null;
            }
            String rawPayload = TempTokenHelper.consumeTempToken(tempToken.trim());
            if (rawPayload == null || rawPayload.isBlank()) {
                return null;
            }
            return buildTicketFromStringPayload(rawPayload, "temp_token", endpointId, scopes);
        }

        private static RealtimeHandshakeTicket consumeChallengeTokenToTicket(Object helperObj,
                                                                             String challengeToken,
                                                                             String endpointId,
                                                                             Set<String> scopes) {
            if (!(helperObj instanceof ChallengeTokenHelper helper) || challengeToken == null || challengeToken.isBlank()) {
                return null;
            }
            ChallengeTokenSnapshot<String> snapshot =
                    helper.consumeSnapshotIfValid(challengeToken.trim(), String.class);
            if (snapshot == null || snapshot.payload() == null || snapshot.payload().isBlank()) {
                return null;
            }
            RealtimeHandshakeTicket ticket = buildTicketFromStringPayload(snapshot.payload(), "challenge_ticket", endpointId, scopes);
            if (ticket != null && snapshot.metadata() != null && !snapshot.metadata().isEmpty()) {
                Map<String, Object> mergedExtra = ticket.getExtraAttributes() != null
                        ? new HashMap<>(ticket.getExtraAttributes())
                        : new HashMap<>();
                mergedExtra.putAll(snapshot.metadata());
                ticket.setExtraAttributes(Collections.unmodifiableMap(mergedExtra));
            }
            return ticket;
        }

        private static RealtimeHandshakeTicket buildTicketFromStringPayload(String rawPayload,
                                                                            String authType,
                                                                            String endpointId,
                                                                            Set<String> scopes) {
            String trimmed = rawPayload.trim();
            if (trimmed.isEmpty()) {
                return null;
            }
            if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
                // Fail-Closed：载荷声明为 JSON 对象/数组时，必须解析出有效 LoginUser.userId，绝不将畸形 JSON 当作裸 userId
                if (!trimmed.startsWith("{")) {
                    log.warn("[Realtime-Security] 临时/挑战令牌 JSON 载荷非法（非对象结构），已 Fail-Closed 拒绝");
                    return null;
                }
                LoginUser loginUser;
                try {
                    loginUser = JsonUtil.parseObject(trimmed, LoginUser.class);
                } catch (Exception ex) {
                    log.warn("[Realtime-Security] 临时/挑战令牌 JSON 载荷反序列化失败，已 Fail-Closed 拒绝: {}", ex.getMessage());
                    return null;
                }
                if (loginUser == null || loginUser.getUserId() == null || loginUser.getUserId().isBlank()) {
                    log.warn("[Realtime-Security] 临时/挑战令牌 JSON 载荷缺少有效 userId，已 Fail-Closed 拒绝");
                    return null;
                }
                Long tenantId = DefaultRealtimeUserIdResolver.parseLongOrNull(loginUser.getTenantId());
                Map<String, Object> extra = new HashMap<>();
                extra.put("loginUser", loginUser);
                if (loginUser.getUserName() != null) {
                    extra.put("userName", loginUser.getUserName());
                }
                if (loginUser.getUserAccount() != null) {
                    extra.put("userAccount", loginUser.getUserAccount());
                }
                return RealtimeHandshakeTicket.builder()
                        .userId(loginUser.getUserId().trim())
                        .tenantId(tenantId)
                        .originTenantId(tenantId)
                        .deviceType("default")
                        .authType(authType)
                        .scopes(scopes != null ? new LinkedHashSet<>(scopes) : Collections.emptySet())
                        .roles(loginUser.getRoles() != null ? loginUser.getRoles() : Collections.emptySet())
                        .permissions(loginUser.getPermissions() != null ? loginUser.getPermissions() : Collections.emptySet())
                        .endpointId(endpointId != null && !endpointId.isBlank() ? endpointId.trim() : null)
                        .extraAttributes(extra)
                        .build();
            }
            return RealtimeHandshakeTicket.builder()
                    .userId(trimmed)
                    .deviceType("default")
                    .authType(authType)
                    .scopes(scopes != null ? new LinkedHashSet<>(scopes) : Collections.emptySet())
                    .endpointId(endpointId != null && !endpointId.isBlank() ? endpointId.trim() : null)
                    .build();
        }

        private static boolean isPlatformTenantAllowed(SaTokenProperties.TenantProperties tenantProps, Long originTenantId) {
            List<String> platformTenantIds = tenantProps.getPlatformTenantIds();
            if (platformTenantIds == null || platformTenantIds.isEmpty()) {
                return true;
            }
            boolean hasConfiguredPlatformTenant = false;
            String normalizedOrigin = originTenantId != null ? String.valueOf(originTenantId) : null;
            for (String candidate : platformTenantIds) {
                if (candidate == null || candidate.isBlank()) {
                    continue;
                }
                hasConfiguredPlatformTenant = true;
                if (normalizedOrigin != null && candidate.trim().equals(normalizedOrigin)) {
                    return true;
                }
            }
            return !hasConfiguredPlatformTenant;
        }
    }
}
