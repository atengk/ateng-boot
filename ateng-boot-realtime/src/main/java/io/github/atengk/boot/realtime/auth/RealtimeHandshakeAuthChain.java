package io.github.atengk.boot.realtime.auth;

import io.github.atengk.boot.realtime.websocket.AtengWebSocketHandler;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.OrderUtils;
import org.springframework.http.HttpStatus;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * 实时通信有序复合握手鉴权链执行器
 * <p>
 * 统一服务于 WebSocket 握手拦截器与 SSE 建连控制器：按 {@link RealtimeAuthHandshakeProvider#getOrder()}
 * （兼容 {@link Ordered} 与 {@code @Order}）升序遍历支持当前请求的提供者；返回 {@code null} 时自动回落至下一提供者，
 * 抛出 {@link RealtimeAuthRejectedException} 时立即熔断阻断，认证成功后校验端点 {@code allowedAuthTypes} 白名单。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Slf4j
public final class RealtimeHandshakeAuthChain {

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
            log.warn("[Realtime] 鉴权提供者执行异常: provider={}, error={}",
                    provider.getClass().getSimpleName(), t.getMessage());
            return null;
        }
    }

    static List<RealtimeAuthHandshakeProvider> resolveOrderedProviders(
            ObjectProvider<RealtimeAuthHandshakeProvider> providerObjectProvider) {
        List<RealtimeAuthHandshakeProvider> list = new ArrayList<>();
        providerObjectProvider.orderedStream().forEach(p -> {
            if (p != null) {
                list.add(p);
            }
        });
        if (list.size() <= 1) {
            return list;
        }
        list.sort(Comparator.comparingInt(RealtimeHandshakeAuthChain::resolveOrder));
        return list;
    }

    private static int resolveOrder(RealtimeAuthHandshakeProvider provider) {
        int customOrder = provider.getOrder();
        if (customOrder != 0) {
            return customOrder;
        }
        if (provider instanceof Ordered ordered) {
            return ordered.getOrder();
        }
        Integer annoOrder = OrderUtils.getOrder(provider.getClass());
        return annoOrder != null ? annoOrder : 0;
    }

    /**
     * 将鉴权载荷中的租户、只读、作用域与扩展属性统一映射到会谈属性容器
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
        if (payload.getExtraAttributes() != null && !payload.getExtraAttributes().isEmpty()) {
            attributes.putAll(payload.getExtraAttributes());
        }
    }
}
