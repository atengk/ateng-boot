package io.github.atengk.boot.realtime.auth;

import lombok.Getter;
import org.springframework.http.HttpStatus;

import java.io.Serial;

/**
 * 实时通信握手复合鉴权链显式拒绝异常
 * <p>
 * 在复合 {@link RealtimeAuthHandshakeProvider} 鉴权链中，返回 {@code null} 表示凭据格式不匹配、
 * 允许回落至后续提供者继续尝试；抛出本异常则表示已明确命中违规凭据或端点策略越权，
 * 握手拦截器将立即中止后续回落并返回对应 HTTP 状态码（默认 {@code 401} 或 {@code 403}）。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Getter
public class RealtimeAuthRejectedException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 建议返回的 HTTP 拒绝状态码（默认 401 Unauthorized）
     */
    private final HttpStatus status;

    public RealtimeAuthRejectedException(String message) {
        this(HttpStatus.UNAUTHORIZED, message, null);
    }

    public RealtimeAuthRejectedException(HttpStatus status, String message) {
        this(status, message, null);
    }

    public RealtimeAuthRejectedException(HttpStatus status, String message, Throwable cause) {
        super(message, cause);
        this.status = status != null ? status : HttpStatus.UNAUTHORIZED;
    }
}
