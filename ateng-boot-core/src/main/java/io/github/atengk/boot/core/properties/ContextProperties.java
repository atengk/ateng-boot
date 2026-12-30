package io.github.atengk.boot.core.properties;

import lombok.Getter;
import lombok.Setter;

/**
 * 跨线程与跨消息通道上下文传播安全治理配置属性
 *
 * @author Ateng
 * @since 2026-12-25
 */
@Getter
@Setter
public class ContextProperties {

    /**
     * 是否允许从外部入站消息头 {@code X-Ignore-Tenant: true} 自动激活跳过多租户隔离标志（默认 {@code false}，安全关闭 Fail-Closed）
     * <p>
     * 生产环境建议保持 {@code false}，防止恶意或受污染的外部消息头绕过多租户数据隔离；
     * 仅在完全受信任的内网可信通道下按需显式开启，或通过 {@code MessageContextPropagator.activate(headers, true)} 局部授权。
     */
    private boolean allowInboundIgnoreTenant = false;
}
