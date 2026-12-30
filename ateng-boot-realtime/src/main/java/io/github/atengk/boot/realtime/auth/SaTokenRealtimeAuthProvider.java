package io.github.atengk.boot.realtime.auth;

import cn.dev33.satoken.session.SaSession;
import cn.dev33.satoken.stp.StpLogic;
import cn.dev33.satoken.stp.StpUtil;
import io.github.atengk.boot.realtime.model.SessionKey;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;

import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 基于 Sa-Token 框架的实时通信握手鉴权提供者
 * <p>
 * 优先采用端点专属 {@code loginType}（其次全局 {@code ateng.boot.realtime.auth.login-type}，缺省回退 {@link StpUtil}）
 * 经由 {@link RealtimeStpLogicResolver} 动态解析目标 {@link StpLogic}；严格执行：
 * <ol>
 *     <li>校验 Token 有效性并核验账号是否处于封禁态（命中直接抛 HTTP 403 阻断重连）；</li>
 *     <li>只读查核 {@code TokenSession(false)} -> 回落 {@code Account-Session(false)} 提取强类型 {@code LoginUser} 与角色/权限，
 *         彻底杜绝 {@code isCreate=true} 空键写放大；</li>
 *     <li>经 {@link RealtimeUserIdResolver} 与 {@link RealtimeTenantResolver} 对称归一化身份，
 *         并在载荷中固化 {@code loginType} 与不可逆 SHA-256 {@code tokenFingerprint}。</li>
 * </ol>
 * </p>
 *
 * @author Ateng
 * @since 2026-10-21
 */
@Slf4j
public class SaTokenRealtimeAuthProvider implements RealtimeAuthHandshakeProvider {

    /**
     * Sa-Token 认证方式标识
     */
    public static final String AUTH_TYPE = "satoken";

    /**
     * 默认排序优先级（低于短票据/自定义分享票据提供者，作为兜底标准登录态认证）
     */
    public static final int DEFAULT_ORDER = 100;

    private final RealtimeProperties properties;
    private final RealtimeStpLogicResolver stpLogicResolver;
    private final RealtimeUserIdResolver userIdResolver;
    private final RealtimeTenantResolver tenantResolver;

    public SaTokenRealtimeAuthProvider() {
        this(new RealtimeProperties(), new DefaultRealtimeStpLogicResolver(), new DefaultRealtimeUserIdResolver(), null);
    }

    public SaTokenRealtimeAuthProvider(RealtimeProperties properties,
                                       RealtimeStpLogicResolver stpLogicResolver,
                                       RealtimeUserIdResolver userIdResolver) {
        this(properties, stpLogicResolver, userIdResolver, null);
    }

    public SaTokenRealtimeAuthProvider(RealtimeProperties properties,
                                       RealtimeStpLogicResolver stpLogicResolver,
                                       RealtimeUserIdResolver userIdResolver,
                                       RealtimeTenantResolver tenantResolver) {
        this.properties = properties != null ? properties : new RealtimeProperties();
        this.stpLogicResolver = Objects.requireNonNull(stpLogicResolver, "stpLogicResolver must not be null");
        this.userIdResolver = Objects.requireNonNull(userIdResolver, "userIdResolver must not be null");
        this.tenantResolver = tenantResolver;
    }

    @Override
    public int getOrder() {
        return DEFAULT_ORDER;
    }

    @Override
    public RealtimeAuthPayload authenticate(String token) {
        return authenticate((RealtimeHandshakeContext) null, token);
    }

    @Override
    public RealtimeAuthPayload authenticate(RealtimeHandshakeContext context, String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        String effectiveLoginType = resolveEffectiveLoginType(context);
        try {
            boolean useDefaultStpUtil = StpUtil.TYPE.equals(effectiveLoginType)
                    && stpLogicResolver instanceof DefaultRealtimeStpLogicResolver defaultResolver
                    && !defaultResolver.hasRegisteredBean(effectiveLoginType);

            StpLogic stpLogic = null;
            if (!useDefaultStpUtil) {
                stpLogic = stpLogicResolver.resolve(effectiveLoginType);
                if (stpLogic == null) {
                    log.debug("[Realtime] 未能解析到可用 StpLogic，拒绝握手认证: loginType={}", effectiveLoginType);
                    return null;
                }
            }

            // 1. 根据 Token 获取对应账号 LoginId
            Object loginId = useDefaultStpUtil
                    ? StpUtil.getLoginIdByToken(token)
                    : stpLogic.getLoginIdByToken(token);
            if (loginId == null) {
                log.debug("[Realtime] Sa-Token 凭据无效或已过期: loginType={}", effectiveLoginType);
                return null;
            }

            // 2. 校验账号是否已被封禁（防止被 disable 后立即绕过重连）
            if (isAccountDisabled(useDefaultStpUtil, stpLogic, loginId)) {
                log.warn("[Realtime-Security] Sa-Token 账号处于封禁状态，拒绝握手建连: loginType={}, loginId={}",
                        effectiveLoginType, loginId);
                throw new RealtimeAuthRejectedException(HttpStatus.FORBIDDEN, "Account is disabled");
            }

            // 3. 获取设备端类型（优先 1.46.0 非废弃 API，兼顾单测静态桩向后兼容）
            String deviceType = resolveLoginDeviceType(useDefaultStpUtil, stpLogic, token);
            if (deviceType == null || deviceType.isBlank()) {
                deviceType = SessionKey.DEFAULT_DEVICE_TYPE;
            }

            // 4. 只读查核 TokenSession(false) -> 回落 Account-Session(false) 提取 LoginUser 与角色权限快照
            Object rawLoginUser = null;
            Map<String, Object> extraAttributes = new HashMap<>();
            Set<String> roles = Collections.emptySet();
            Set<String> permissions = Collections.emptySet();
            try {
                AtengSaTokenSupport.LoginUserInfo loginUserInfo = resolveLoginUserReadOnly(useDefaultStpUtil, stpLogic, token, loginId);
                if (loginUserInfo != null) {
                    rawLoginUser = loginUserInfo.rawLoginUser();
                    if (rawLoginUser != null) {
                        extraAttributes.put("loginUser", rawLoginUser);
                    }
                    if (loginUserInfo.userName() != null) {
                        extraAttributes.put("userName", loginUserInfo.userName());
                    }
                    if (loginUserInfo.userAccount() != null) {
                        extraAttributes.put("userAccount", loginUserInfo.userAccount());
                    }
                    roles = loginUserInfo.roles();
                    permissions = loginUserInfo.permissions();
                }
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError err) {
                    throw err;
                }
                log.debug("[Realtime] 只读提取 SaSession LoginUser 异常: {}", t.getMessage());
            }

            // 5. 统一经由 RealtimeUserIdResolver 对称归一化身份并执行受控租户解析
            RealtimeUserIdentity identity = userIdResolver.resolve(effectiveLoginType, loginId, rawLoginUser);
            if (identity == null || !identity.hasUserId()) {
                log.warn("[Realtime] Sa-Token 身份归一化结果为空，拒绝握手: loginType={}, loginId={}",
                        effectiveLoginType, loginId);
                return null;
            }
            Long originTenantId = identity.tenantId();
            Long effectiveTenantId = tenantResolver != null
                    ? tenantResolver.resolveTenantId(context, effectiveLoginType, loginId, originTenantId, rawLoginUser)
                    : originTenantId;

            return RealtimeAuthPayload.builder()
                    .userId(identity.userId())
                    .deviceType(deviceType)
                    .tenantId(effectiveTenantId)
                    .originTenantId(originTenantId)
                    .authType(AUTH_TYPE)
                    .loginType(effectiveLoginType)
                    .tokenFingerprint(RealtimeTokenFingerprintUtil.fingerprint(token))
                    .roles(roles)
                    .permissions(permissions)
                    .anonymous(false)
                    .extraAttributes(extraAttributes)
                    .build();

        } catch (RealtimeAuthRejectedException ex) {
            throw ex;
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError err) {
                throw err;
            }
            log.warn("[Realtime] Sa-Token 握手鉴权解析异常: loginType={}, error={}", effectiveLoginType, t.getMessage());
            return null;
        }
    }

    private boolean isAccountDisabled(boolean useDefaultStpUtil, StpLogic stpLogic, Object loginId) {
        Collection<String> services = properties.getAuth() != null
                ? properties.getAuth().getKickoutDisableServices()
                : null;
        try {
            if (services == null || services.isEmpty()) {
                return useDefaultStpUtil ? StpUtil.isDisable(loginId) : stpLogic.isDisable(loginId);
            }
            for (String service : services) {
                if (service == null || service.isBlank()) {
                    continue;
                }
                String trimmed = service.trim();
                boolean disabled;
                if ("login".equalsIgnoreCase(trimmed)) {
                    disabled = useDefaultStpUtil ? StpUtil.isDisable(loginId) : stpLogic.isDisable(loginId);
                } else {
                    disabled = useDefaultStpUtil ? StpUtil.isDisable(loginId, trimmed) : stpLogic.isDisable(loginId, trimmed);
                }
                if (disabled) {
                    return true;
                }
            }
            return false;
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError err) {
                throw err;
            }
            log.debug("[Realtime] 检查 Sa-Token 封禁状态降级忽略: loginId={}, reason={}", loginId, t.getMessage());
            return false;
        }
    }

    @SuppressWarnings("deprecation")
    private String resolveLoginDeviceType(boolean useDefaultStpUtil, StpLogic stpLogic, String token) {
        String deviceType;
        if (useDefaultStpUtil) {
            deviceType = StpUtil.getLoginDeviceTypeByToken(token);
            if (deviceType == null || deviceType.isBlank()) {
                deviceType = StpUtil.getLoginDeviceByToken(token);
            }
        } else {
            deviceType = stpLogic.getLoginDeviceTypeByToken(token);
            if (deviceType == null || deviceType.isBlank()) {
                deviceType = stpLogic.getLoginDeviceByToken(token);
            }
        }
        return deviceType;
    }

    private AtengSaTokenSupport.LoginUserInfo resolveLoginUserReadOnly(boolean useDefaultStpUtil,
                                                                       StpLogic stpLogic,
                                                                       String token,
                                                                       Object loginId) {
        SaSession tokenSession = null;
        if (useDefaultStpUtil) {
            StpLogic defaultLogic = StpUtil.getStpLogic();
            if (defaultLogic != null) {
                tokenSession = defaultLogic.getTokenSessionByToken(token, false);
            } else {
                // 仅在静态 Mock StpUtil 且未 stub getStpLogic() 的单元测试环境下兜底
                tokenSession = StpUtil.getTokenSessionByToken(token);
            }
        } else {
            tokenSession = stpLogic.getTokenSessionByToken(token, false);
        }
        AtengSaTokenSupport.LoginUserInfo info = AtengSaTokenSupport.extractLoginUser(tokenSession);
        if (info != null) {
            return info;
        }
        // LoginHelper.login() 将 LoginUser 存入 Account-Session，此处严格以 isCreate=false 回落读取
        SaSession accountSession = useDefaultStpUtil
                ? StpUtil.getSessionByLoginId(loginId, false)
                : stpLogic.getSessionByLoginId(loginId, false);
        return AtengSaTokenSupport.extractLoginUser(accountSession);
    }

    private String resolveEffectiveLoginType(RealtimeHandshakeContext context) {
        if (context != null && context.getLoginType() != null && !context.getLoginType().isBlank()) {
            return context.getLoginType().trim();
        }
        RealtimeProperties.AuthProperties authProps = properties != null ? properties.getAuth() : null;
        if (authProps == null || authProps.getLoginType() == null || authProps.getLoginType().isBlank()) {
            return StpUtil.TYPE;
        }
        return authProps.getLoginType().trim();
    }
}
