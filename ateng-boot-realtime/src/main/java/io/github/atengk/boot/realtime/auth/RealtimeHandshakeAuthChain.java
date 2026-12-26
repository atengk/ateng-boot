package io.github.atengk.boot.realtime.auth;

import io.github.atengk.boot.realtime.websocket.AtengWebSocketHandler;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 实时通信有序复合握手鉴权链执行器
 * <p>
 * 统一服务于 WebSocket 握手拦截器与 SSE 建连控制器：依托 Spring {@link ObjectProvider#orderedStream()}
 * （完整兼容 {@code @Bean @Order}、类级 {@code @Order} 与 {@link org.springframework.core.Ordered}）
 * 升序遍历支持当前请求的提供者；返回 {@code null} 时自动回落至下一提供者，
 * 抛出 {@link RealtimeAuthRejectedException} 时立即熔断阻断，认证成功后校验端点 {@code allowedAuthTypes} 白名单。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Slf4j
public final class RealtimeHandshakeAuthChain {

    /**
     * 受保护的系统保留会话属性前缀，禁止外部 {@code extraAttributes} 越权覆写
     */
    public static final String RESERVED_ATTR_PREFIX = "ateng.boot.realtime.";

    private RealtimeHandshakeAuthChain() {
    }

    /**
     * 判断容器中是否至少注册了一个可用的握手鉴权提供者
     */
    public static boolean hasAnyProvider(ObjectProvider<RealtimeAuthHandshakeProvider> providerObjectProvider) {
        if (providerObjectProvider == null) {
            return false;
        }
        try {
            return providerObjectProvider.orderedStream().findAny().isPresent();
        } catch (Throwable ex) {
            if (ex instanceof VirtualMachineError err) {
                throw err;
            }
            log.debug("[Realtime] 探测握手鉴权提供者可用性失败，按未装配处理: reason={}", ex.getMessage());
            return false;
        }
    }

    /**
     * 执行有序复合握手鉴权链
     *
     * @param providerObjectProvider 鉴权提供者延迟提供者
     * @param context                传输中立握手上下文
     * @param token                  提取出的凭据令牌（可能为 null）
     * @return 认证通过且命中端点策略的身份载荷；所有提供者均不匹配或返回 null 时返回 {@code null}
     * @throws RealtimeAuthRejectedException 当提供者显式安全拒绝或 {@code authType} 违反端点白名单策略时抛出
     */
    public static RealtimeAuthPayload authenticate(ObjectProvider<RealtimeAuthHandshakeProvider> providerObjectProvider,
                                                   RealtimeHandshakeContext context,
                                                   String token) {
        if (providerObjectProvider == null) {
            return null;
        }
        List<RealtimeAuthHandshakeProvider> providers = resolveOrderedProviders(providerObjectProvider);
        if (providers.isEmpty()) {
            return null;
        }

        for (RealtimeAuthHandshakeProvider provider : providers) {
            if (provider == null) {
                continue;
            }
            boolean supported;
            try {
                supported = provider.supports(context, token);
            } catch (RealtimeAuthRejectedException ex) {
                throw ex;
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError err) {
                    throw err;
                }
                log.warn("[Realtime] 鉴权提供者 supports() 探测异常，跳过该提供者: provider={}, error={}",
                        provider.getClass().getSimpleName(), t.getMessage());
                continue;
            }
            if (!supported) {
                continue;
            }

            RealtimeAuthPayload payload = invokeAuthenticate(provider, context, token);
            if (payload != null) {
                if (context != null && !context.isAuthTypeAllowed(payload.getAuthType())) {
                    log.warn("[Realtime] 认证方式未命中端点策略白名单，拒绝接入: endpointId={}, authType={}, allowed={}",
                            context.getEndpointId(), payload.getAuthType(), context.getAllowedAuthTypes());
                    throw new RealtimeAuthRejectedException(
                            HttpStatus.FORBIDDEN,
                            "Authentication type [" + payload.getAuthType()
                                    + "] is not allowed for endpoint [" + context.getEndpointId() + "]"
                    );
                }
                return payload;
            }
        }
        return null;
    }

    private static RealtimeAuthPayload invokeAuthenticate(RealtimeAuthHandshakeProvider provider,
                                                          RealtimeHandshakeContext context,
                                                          String token) {
        try {
            return provider.authenticate(context, token);
        } catch (RealtimeAuthRejectedException ex) {
            throw ex;
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError err) {
                throw err;
            }
            log.warn("[Realtime] 鉴权提供者执行异常: provider={}, error={}",
                    provider.getClass().getSimpleName(), t.getMessage());
            return null;
        }
    }

    /**
     * 严格信任 Spring {@link ObjectProvider#orderedStream()} 的顺序（已综合 {@code @Bean @Order}、类注解与 {@code Ordered}），
     * 不再对实例二次重排覆盖工厂方法级 {@code @Order}。
     */
    static List<RealtimeAuthHandshakeProvider> resolveOrderedProviders(
            ObjectProvider<RealtimeAuthHandshakeProvider> providerObjectProvider) {
        List<RealtimeAuthHandshakeProvider> list = new ArrayList<>();
        providerObjectProvider.orderedStream().forEach(p -> {
            if (p != null) {
                list.add(p);
            }
        });
        return list;
    }

    /**
     * 将鉴权载荷中的扩展属性与受信任系统安全属性写入会话属性容器
     * <p>
     * 安全防线：先过滤并写入非保留键的 {@code extraAttributes}（严禁任何 {@code ateng.boot.realtime.*} 前缀键），
     * 最后写入服务端受信任系统安全属性（租户、只读、角色、权限、账号体系、令牌指纹），杜绝外部扩展属性提权覆写。
     * </p>
     *
     * @param payload         握手鉴权载荷
     * @param forceReadOnly   端点或上下文是否强制只读
     * @param includeTenantId 是否将 {@code tenantId} 写入属性表（WebSocket 握手开启，SSE 由会话字段承载）
     * @param attributes      目标属性映射表
     */
    public static void applyPayloadAttributes(RealtimeAuthPayload payload,
                                              boolean forceReadOnly,
                                              boolean includeTenantId,
                                              Map<String, Object> attributes) {
        if (payload == null || attributes == null) {
            return;
        }
        // 1. 先写入经过前缀过滤的业务扩展属性，拦截企图覆盖系统保留键的提权攻击
        Map<String, Object> extra = payload.getExtraAttributes();
        if (extra != null && !extra.isEmpty()) {
            for (Map.Entry<String, Object> entry : extra.entrySet()) {
                String key = entry.getKey();
                if (key == null || key.isBlank()) {
                    continue;
                }
                if (key.startsWith(RESERVED_ATTR_PREFIX)) {
                    log.warn("[Realtime-Security] 拦截并丢弃 extraAttributes 中非法系统保留键: key={}", key);
                    continue;
                }
                attributes.put(key, entry.getValue());
            }
        }
        // 2. 最后写入受信任的系统级安全属性，确保绝对权威
        if (includeTenantId && payload.getTenantId() != null) {
            attributes.put(AtengWebSocketHandler.TENANT_ID_ATTR, payload.getTenantId());
        }
        if (payload.getOriginTenantId() != null) {
            attributes.put(AtengWebSocketHandler.ORIGIN_TENANT_ID_ATTR, payload.getOriginTenantId());
        }
        if (payload.getAuthType() != null && !payload.getAuthType().isBlank()) {
            attributes.put(AtengWebSocketHandler.AUTH_TYPE_ATTR, payload.getAuthType().trim());
        }
        if (payload.isReadOnly() || forceReadOnly) {
            attributes.put(AtengWebSocketHandler.READ_ONLY_ATTR, Boolean.TRUE);
        }
        if (!payload.getScopes().isEmpty()) {
            attributes.put(AtengWebSocketHandler.SCOPES_ATTR, payload.getScopes());
        }
        if (!payload.getRoles().isEmpty()) {
            attributes.put(AtengWebSocketHandler.ROLES_ATTR, payload.getRoles());
        }
        if (!payload.getPermissions().isEmpty()) {
            attributes.put(AtengWebSocketHandler.PERMISSIONS_ATTR, payload.getPermissions());
        }
        if (payload.getLoginType() != null && !payload.getLoginType().isBlank()) {
            attributes.put(AtengWebSocketHandler.LOGIN_TYPE_ATTR, payload.getLoginType().trim());
        }
        if (payload.getTokenFingerprint() != null && !payload.getTokenFingerprint().isBlank()) {
            attributes.put(AtengWebSocketHandler.TOKEN_FINGERPRINT_ATTR, payload.getTokenFingerprint().trim());
        }
    }
}
