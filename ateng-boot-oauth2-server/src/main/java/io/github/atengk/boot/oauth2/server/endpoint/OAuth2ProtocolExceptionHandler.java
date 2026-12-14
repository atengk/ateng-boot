package io.github.atengk.boot.oauth2.server.endpoint;

import io.github.atengk.boot.oauth2.server.exception.OAuth2ProtocolException;
import io.github.atengk.boot.oauth2.server.model.OAuth2ErrorResponse;
import io.github.atengk.boot.oauth2.server.support.OAuth2ProtocolJsonSupport;
import io.github.atengk.boot.oauth2.server.support.OAuth2RedirectUriValidator;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * OAuth 2.0 / OIDC 协议端点专属高优先级异常处理器
 * 仅作用于实现 {@link OAuth2ProtocolEndpoint} 的协议端点，优先级高于全局 {@code SaTokenExceptionHandler} 与 {@code GlobalExceptionHandler}，
 * 严格按照 RFC 6749 / 6750 输出 HTTP {@code 400/401/403/500} 标准 JSON 与 {@code Cache-Control: no-store}
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Slf4j
@RestControllerAdvice(assignableTypes = OAuth2ProtocolEndpoint.class)
@Order(Ordered.HIGHEST_PRECEDENCE + 50)
public class OAuth2ProtocolExceptionHandler {

    @ExceptionHandler(OAuth2ProtocolException.class)
    public ResponseEntity<String> handleOAuth2ProtocolException(OAuth2ProtocolException ex) {
        if (ex.hasRedirectUri()) {
            log.warn("OAuth2 授权端点重定向错误回跳: error={}, code={}, description={}",
                    ex.getError(), ex.getCode(), ex.getErrorDescription());
            Map<String, String> params = new LinkedHashMap<>();
            params.put("error", ex.getError());
            if (ex.getErrorDescription() != null && !ex.getErrorDescription().isBlank()) {
                params.put("error_description", ex.getErrorDescription());
            }
            if (ex.getState() != null && !ex.getState().isEmpty()) {
                params.put("state", ex.getState());
            }
            String location = OAuth2RedirectUriValidator.appendQueryParams(ex.getRedirectUri(), params);
            HttpHeaders headers = new HttpHeaders();
            headers.set(HttpHeaders.LOCATION, location);
            headers.set(HttpHeaders.CACHE_CONTROL, OAuth2ProtocolJsonSupport.CACHE_CONTROL_NO_STORE);
            headers.set(HttpHeaders.PRAGMA, OAuth2ProtocolJsonSupport.PRAGMA_NO_CACHE);
            return ResponseEntity.status(302).headers(headers).build();
        }
        if (ex.getHttpStatus() >= 500 || ex.getCause() != null) {
            log.error("[TraceId: {}] OAuth2 协议服务端异常: error={}, code={}, msg={}",
                    MDC.get("traceId"), ex.getError(), ex.getCode(), ex.getErrorDescription(), ex);
        } else {
            log.warn("OAuth2 协议请求拒绝: status={}, error={}, code={}, description={}",
                    ex.getHttpStatus(), ex.getError(), ex.getCode(), ex.getErrorDescription());
        }
        return OAuth2ProtocolJsonSupport.noStoreJson(
                ex.getHttpStatus(),
                new OAuth2ErrorResponse(ex.getError(), ex.getErrorDescription()),
                ex.getWwwAuthenticate()
        );
    }

    @ExceptionHandler({
            MissingServletRequestParameterException.class,
            MethodArgumentTypeMismatchException.class,
            ServletRequestBindingException.class,
            HttpMessageNotReadableException.class
    })
    public ResponseEntity<String> handleBadRequestException(Exception ex) {
        log.warn("OAuth2 协议端点参数解析异常: {}", ex.getMessage());
        return OAuth2ProtocolJsonSupport.noStoreJson(
                400,
                new OAuth2ErrorResponse("invalid_request", "协议请求参数缺失或格式非法"),
                null
        );
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<String> handleMethodNotSupported(HttpRequestMethodNotSupportedException ex) {
        log.warn("OAuth2 协议端点 HTTP 方法不支持: method={}", ex.getMethod());
        return OAuth2ProtocolJsonSupport.noStoreJson(
                405,
                new OAuth2ErrorResponse("invalid_request", "不支持的 HTTP 请求方法: " + ex.getMethod()),
                null
        );
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<String> handleMediaTypeNotSupported(HttpMediaTypeNotSupportedException ex) {
        log.warn("OAuth2 协议端点媒体类型不支持: contentType={}", ex.getContentType());
        return OAuth2ProtocolJsonSupport.noStoreJson(
                415,
                new OAuth2ErrorResponse("invalid_request", "不支持的请求 Content-Type"),
                null
        );
    }

    @ExceptionHandler(Throwable.class)
    public ResponseEntity<String> handleUnexpectedException(Throwable ex) {
        log.error("[TraceId: {}] OAuth2 协议端点发生未处理异常: ", MDC.get("traceId"), ex);
        return OAuth2ProtocolJsonSupport.noStoreJson(
                500,
                new OAuth2ErrorResponse("server_error", "授权服务器内部错误"),
                null
        );
    }
}
