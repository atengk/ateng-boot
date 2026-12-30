package io.github.atengk.boot.realtime.auth;

import org.springframework.core.Ordered;
import org.springframework.http.server.ServerHttpRequest;

import java.util.Map;

/**
 * 实时通信握手身份认证与凭据解析 SPI 扩展点
 * <p>
 * 继承 Spring {@link Ordered}，接收自适应提取出的凭据 Token，支持通过 {@link #getOrder()}、{@code @Order}
 * 与 {@link #supports(RealtimeHandshakeContext, String)} 组成有序复合握手鉴权链；返回 {@code null} 允许链式回落至下一提供者，
 * 抛出 {@link RealtimeAuthRejectedException} 则立即阻断连接并返回对应错误状态码。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-21
 */
@FunctionalInterface
public interface RealtimeAuthHandshakeProvider extends Ordered {

    /**
     * 获取当前鉴权提供者在复合鉴权链中的执行顺序（数值越小优先级越高，默认 0）
     *
     * @return 排序优先级
     */
    @Override
    default int getOrder() {
        return 0;
    }

    /**
     * 判定当前提供者是否适用本次传输请求与凭据
     *
     * @param request 握手 HTTP 请求（可能为 null）
     * @param token   提取到的凭据令牌（可能为 null 或空）
     * @return {@code true} 表示参与本次认证尝试
     */
    default boolean supports(ServerHttpRequest request, String token) {
        return true;
    }

    /**
     * 判定当前提供者是否适用本次传输中立握手上下文与凭据
     *
     * @param context 传输中立握手上下文
     * @param token   提取到的凭据令牌（可能为 null 或空）
     * @return {@code true} 表示参与本次认证尝试
     */
    default boolean supports(RealtimeHandshakeContext context, String token) {
        return supports(context != null ? context.getRequest() : null, token);
    }

    /**
     * 执行凭据认证与身份解析
     *
     * @param token 提取到的凭据令牌（可能为 null 或空）
     * @return 身份解析载荷（为 null 表示认证未命中或不通过）
     */
    RealtimeAuthPayload authenticate(String token);

    /**
     * 执行凭据认证与身份解析（带上下文扩展）
     *
     * @param token      提取到的凭据令牌
     * @param attributes 握手扩展属性上下文
     * @return 身份解析载荷（为 null 表示认证未命中或不通过）
     */
    default RealtimeAuthPayload authenticate(String token, Map<String, Object> attributes) {
        return authenticate(token);
    }

    /**
     * 执行凭据认证与身份解析（带传输中立握手上下文）
     *
     * @param context 传输中立握手上下文
     * @param token   提取到的凭据令牌
     * @return 身份解析载荷（为 null 表示认证未命中或不通过）
     */
    default RealtimeAuthPayload authenticate(RealtimeHandshakeContext context, String token) {
        return authenticate(token, context != null ? context.getAttributes() : null);
    }
}
