package io.github.atengk.boot.oauth2.server.endpoint;

import io.github.atengk.boot.oauth2.server.exception.OAuth2ProtocolException;
import io.github.atengk.boot.oauth2.server.support.OAuth2ProtocolJsonSupport;
import io.github.atengk.boot.oauth2.server.template.OAuth2ServerTemplate;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;

/**
 * OIDC 1.0 Core UserInfo 用户声明查询端点控制器（{@code GET/POST /oauth2/userinfo}）
 * <p>
 * 严格遵循 RFC 6750 Bearer 鉴权（禁止请求头与表单体混用双传）与 OIDC Core §5.3 Scope 白名单裁剪，
 * 拒绝 {@code client_credentials} 机密令牌访问（403 {@code insufficient_scope}），输出数值保真 JSON。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
@RestController
public class OAuth2UserInfoEndpoint implements OAuth2ProtocolEndpoint {

    private static final String BEARER_PREFIX = "bearer ";
    private static final int MAX_FORM_BODY_BYTES = 16_384;

    private final OAuth2ServerTemplate serverTemplate;

    public OAuth2UserInfoEndpoint(OAuth2ServerTemplate serverTemplate) {
        this.serverTemplate = serverTemplate;
    }

    /**
     * 通过 HTTP {@code GET}（{@code Authorization: Bearer <token>}）获取当前主体经过 Scope 裁剪后的 UserInfo 声明
     *
     * @param request 当前 HTTP 请求
     * @return 标准 OIDC UserInfo JSON 响应
     */
    @GetMapping("${ateng.boot.oauth2.server.endpoints.user-info-path:/oauth2/userinfo}")
    public ResponseEntity<String> userInfoGet(HttpServletRequest request) {
        String bearerToken = extractBearerFromHeaderOnly(request);
        Map<String, Object> claims = serverTemplate.getUserInfo(bearerToken);
        return OAuth2ProtocolJsonSupport.noStoreJson(200, claims, null);
    }

    /**
     * 通过 HTTP {@code POST}（支持 Header 或表单参数 {@code access_token}）获取 UserInfo 声明
     *
     * @param request 当前 HTTP 请求
     * @return 标准 OIDC UserInfo JSON 响应
     */
    @PostMapping("${ateng.boot.oauth2.server.endpoints.user-info-path:/oauth2/userinfo}")
    public ResponseEntity<String> userInfoPost(HttpServletRequest request) {
        String headerToken = extractOptionalHeaderToken(request);
        String formToken = extractOptionalFormToken(request);
        if (headerToken != null && formToken != null) {
            throw OAuth2ProtocolException.invalidRequest(
                    "严禁同时在 Authorization 请求头与表单 access_token 中重复传递访问令牌");
        }
        String effectiveToken = headerToken != null ? headerToken : formToken;
        if (effectiveToken == null) {
            throw OAuth2ProtocolException.invalidAccessToken("缺少有效的 Bearer 访问令牌");
        }
        Map<String, Object> claims = serverTemplate.getUserInfo(effectiveToken);
        return OAuth2ProtocolJsonSupport.noStoreJson(200, claims, null);
    }

    private static String extractBearerFromHeaderOnly(HttpServletRequest request) {
        String token = extractOptionalHeaderToken(request);
        if (token == null) {
            throw OAuth2ProtocolException.invalidAccessToken("缺少有效的 Authorization: Bearer 访问令牌");
        }
        return token;
    }

    private static String extractOptionalHeaderToken(HttpServletRequest request) {
        String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (authHeader == null || authHeader.isBlank()) {
            return null;
        }
        String trimmed = authHeader.trim();
        if (trimmed.length() <= BEARER_PREFIX.length()
                || !trimmed.substring(0, BEARER_PREFIX.length()).toLowerCase(Locale.ROOT).equals(BEARER_PREFIX)) {
            throw OAuth2ProtocolException.invalidAccessToken("Authorization 请求头必须是 Bearer 认证方案");
        }
        String token = trimmed.substring(BEARER_PREFIX.length()).trim();
        if (token.isEmpty()) {
            throw OAuth2ProtocolException.invalidAccessToken("Bearer 访问令牌内容不能为空");
        }
        return token;
    }

    private static String extractOptionalFormToken(HttpServletRequest request) {
        String[] values = request.getParameterValues("access_token");
        if (values != null && values.length > 0) {
            if (values.length > 1) {
                throw OAuth2ProtocolException.invalidRequest("access_token 表单参数不允许重复传递");
            }
            String token = values[0];
            return (token != null && !token.isBlank()) ? token.trim() : null;
        }
        String contentType = request.getContentType();
        if (contentType == null || !contentType.toLowerCase(Locale.ROOT).contains(MediaType.APPLICATION_FORM_URLENCODED_VALUE)) {
            return null;
        }
        String body = readBoundedBody(request);
        if (body.isBlank()) {
            return null;
        }
        String found = null;
        for (String pair : body.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int eqIdx = pair.indexOf('=');
            String key = URLDecoder.decode(eqIdx >= 0 ? pair.substring(0, eqIdx) : pair, StandardCharsets.UTF_8);
            if ("access_token".equals(key)) {
                if (found != null) {
                    throw OAuth2ProtocolException.invalidRequest("access_token 表单参数不允许重复传递");
                }
                String value = eqIdx >= 0 ? URLDecoder.decode(pair.substring(eqIdx + 1), StandardCharsets.UTF_8) : "";
                found = value.isBlank() ? null : value.trim();
            }
        }
        return found;
    }

    private static String readBoundedBody(HttpServletRequest request) {
        try {
            InputStream in = request.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream(256);
            byte[] buffer = new byte[1024];
            int total = 0;
            int read;
            while ((read = in.read(buffer)) != -1) {
                total += read;
                if (total > MAX_FORM_BODY_BYTES) {
                    throw OAuth2ProtocolException.invalidRequest("UserInfo 表单体大小超出 16KB 限制");
                }
                out.write(buffer, 0, read);
            }
            return out.toString(StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw OAuth2ProtocolException.invalidRequest("读取 UserInfo 表单请求体失败");
        }
    }
}
