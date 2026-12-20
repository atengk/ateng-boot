package io.github.atengk.boot.realtime.auth;

import cn.dev33.satoken.session.SaSession;
import cn.dev33.satoken.stp.StpLogic;
import cn.dev33.satoken.stp.StpUtil;
import io.github.atengk.boot.realtime.model.SessionKey;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import lombok.extern.slf4j.Slf4j;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 基于 Sa-Token 框架的实时通信握手鉴权提供者
 * <p>
 * 按单实例可配 {@code ateng.boot.realtime.auth.login-type} 经由 {@link RealtimeStpLogicResolver} 动态解析目标
 * {@link StpLogic}（缺省回退默认 {@link StpUtil}），校验凭据并通过 {@link RealtimeUserIdResolver}
 * 对称归一 {@code userId} 与租户 {@code tenantId}，同时自适应提取 {@code deviceType} 与可选 {@code LoginUser} 上下文。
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
        String effectiveLoginType = resolveEffectiveLoginType();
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

            // 2. 获取设备端类型
            String deviceType = useDefaultStpUtil
                    ? StpUtil.getLoginDeviceByToken(token)
                    : stpLogic.getLoginDeviceByToken(token);
            if (deviceType == null || deviceType.isBlank()) {
                deviceType = SessionKey.DEFAULT_DEVICE_TYPE;
            }

            // 3. 尝试从 TokenSession 提取可选 LoginUser 载荷（强隔离可选依赖）
            Object rawLoginUser = null;
            Map<String, Object> extraAttributes = new HashMap<>();
            Set<String> roles = Collections.emptySet();
            Set<String> permissions = Collections.emptySet();
            try {
                SaSession session = useDefaultStpUtil
                        ? StpUtil.getTokenSessionByToken(token)
                        : stpLogic.getTokenSessionByToken(token, false);
                AtengSaTokenSupport.LoginUserInfo loginUserInfo = AtengSaTokenSupport.extractLoginUser(session);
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
                log.debug("[Realtime] 读取 TokenSession LoginUser 异常: {}", t.getMessage());
            }

            // 4. 统一经由 RealtimeUserIdResolver 对称归一化身份并执行受控租户解析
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
                    .roles(roles)
                    .permissions(permissions)
                    .anonymous(false)
                    .extraAttributes(extraAttributes)
                    .build();

        } catch (RealtimeAuthRejectedException ex) {
            throw ex;
        } catch (Throwable t) {
            log.warn("[Realtime] Sa-Token 握手鉴权解析异常: loginType={}, error={}", effectiveLoginType, t.getMessage());
            return null;
        }
    }

    private String resolveEffectiveLoginType() {
        RealtimeProperties.AuthProperties authProps = properties != null ? properties.getAuth() : null;
        if (authProps == null || authProps.getLoginType() == null || authProps.getLoginType().isBlank()) {
            return StpUtil.TYPE;
        }
        return authProps.getLoginType().trim();
    }
}
