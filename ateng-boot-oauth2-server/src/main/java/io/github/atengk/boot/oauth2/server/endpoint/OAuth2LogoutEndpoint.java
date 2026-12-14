package io.github.atengk.boot.oauth2.server.endpoint;

import io.github.atengk.boot.oauth2.server.exception.OAuth2ProtocolException;
import io.github.atengk.boot.oauth2.server.model.OAuth2LogoutResult;
import io.github.atengk.boot.oauth2.server.support.OAuth2ProtocolJsonSupport;
import io.github.atengk.boot.oauth2.server.template.OAuth2ServerTemplate;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * OIDC RP-Initiated Logout 1.0 标准登出端点控制器（{@code GET/POST /oauth2/logout}）
 * <p>
 * 支持 {@code id_token_hint} 签名与归属验证（容忍已过期 {@code exp}）、{@code post_logout_redirect_uri} 精确匹配、
 * 可配置令牌家族级联吊销以及主会话同步注销联动。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
@RestController
public class OAuth2LogoutEndpoint implements OAuth2ProtocolEndpoint {

    private static final int MAX_FORM_BODY_BYTES = 32_768;

    private final OAuth2ServerTemplate serverTemplate;

    public OAuth2LogoutEndpoint(OAuth2ServerTemplate serverTemplate) {
        this.serverTemplate = serverTemplate;
    }

    /**
     * 处理 OIDC {@code GET /oauth2/logout} 登出请求
     *
     * @param request 当前 HTTP 请求
     * @return 精确匹配时 302 跳转（含可选 {@code state}）；未指定跳转目标时返回 HTTP 200 标准 JSON
     */
    @GetMapping("${ateng.boot.oauth2.server.endpoints.logout-path:/oauth2/logout}")
    public ResponseEntity<String> logoutGet(HttpServletRequest request) {
        return handleRequest(request, false);
    }

    /**
     * 处理 OIDC {@code POST /oauth2/logout} 登出请求
     *
     * @param request 当前 HTTP 请求
     * @return 精确匹配时 302 跳转（含可选 {@code state}）；未指定跳转目标时返回 HTTP 200 标准 JSON
     */
    @PostMapping("${ateng.boot.oauth2.server.endpoints.logout-path:/oauth2/logout}")
    public ResponseEntity<String> logoutPost(HttpServletRequest request) {
        return handleRequest(request, true);
    }

    private ResponseEntity<String> handleRequest(HttpServletRequest request, boolean readFormBody) {
        MultiValueMap<String, String> params = extractParameters(request, readFormBody);
        String idTokenHint = extractOptionalTrimmedParam(params, "id_token_hint");
        String clientId = extractOptionalTrimmedParam(params, "client_id");
        String postLogoutRedirectUri = extractOptionalRawParam(params, "post_logout_redirect_uri");
        String state = extractOptionalRawParam(params, "state");
        String fallbackBaseUri = ServletUriComponentsBuilder.fromContextPath(request).build().toUriString();

        OAuth2LogoutResult result = serverTemplate.handleLogout(
                request,
                idTokenHint,
                clientId,
                postLogoutRedirectUri,
                state,
                fallbackBaseUri
        );

        if (result.getStatus() == OAuth2LogoutResult.Status.REDIRECT && result.getRedirectUri() != null) {
            HttpHeaders headers = new HttpHeaders();
            headers.set(HttpHeaders.LOCATION, result.getRedirectUri());
            headers.set(HttpHeaders.CACHE_CONTROL, OAuth2ProtocolJsonSupport.CACHE_CONTROL_NO_STORE);
            headers.set(HttpHeaders.PRAGMA, OAuth2ProtocolJsonSupport.PRAGMA_NO_CACHE);
            return ResponseEntity.status(302).headers(headers).build();
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("logged_out", true);
        body.put("revoked_families", result.getRevokedFamilyCount());
        body.put("primary_session_logged_out", result.isPrimarySessionLoggedOut());
        return OAuth2ProtocolJsonSupport.noStoreJson(200, body, null);
    }

    private static MultiValueMap<String, String> extractParameters(HttpServletRequest request, boolean readFormBody) {
        MultiValueMap<String, String> params = new LinkedMultiValueMap<>();
        Map<String, String[]> rawMap = request.getParameterMap();
        if (rawMap != null && !rawMap.isEmpty()) {
            for (Map.Entry<String, String[]> entry : rawMap.entrySet()) {
                String[] values = entry.getValue();
                if (values != null) {
                    for (String value : values) {
                        params.add(entry.getKey(), value);
                    }
                }
            }
            return params;
        }
        if (readFormBody) {
            String contentType = request.getContentType();
            if (contentType != null && contentType.toLowerCase(Locale.ROOT).contains(MediaType.APPLICATION_FORM_URLENCODED_VALUE)) {
                String rawBody = readBoundedBody(request);
                if (!rawBody.isBlank()) {
                    parseUrlEncodedBody(rawBody, params);
                }
            }
        }
        return params;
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
                    throw OAuth2ProtocolException.invalidRequest("登出请求表单体大小超出 32KB 限制");
                }
                out.write(buffer, 0, read);
            }
            return out.toString(StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw OAuth2ProtocolException.invalidRequest("读取登出请求表单体失败");
        }
    }

    private static void parseUrlEncodedBody(String rawBody, MultiValueMap<String, String> target) {
        for (String pair : rawBody.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int eqIdx = pair.indexOf('=');
            try {
                if (eqIdx >= 0) {
                    String key = URLDecoder.decode(pair.substring(0, eqIdx), StandardCharsets.UTF_8);
                    String val = URLDecoder.decode(pair.substring(eqIdx + 1), StandardCharsets.UTF_8);
                    target.add(key, val);
                } else {
                    String key = URLDecoder.decode(pair, StandardCharsets.UTF_8);
                    target.add(key, "");
                }
            } catch (IllegalArgumentException ex) {
                throw OAuth2ProtocolException.invalidRequest("登出请求包含非法的 URL 编码字符");
            }
        }
    }

    private static String extractOptionalTrimmedParam(MultiValueMap<String, String> params, String name) {
        String raw = extractOptionalRawParam(params, name);
        return (raw != null && !raw.isBlank()) ? raw.trim() : null;
    }

    private static String extractOptionalRawParam(MultiValueMap<String, String> params, String name) {
        List<String> values = params.get(name);
        if (values == null || values.isEmpty()) {
            return null;
        }
        if (values.size() > 1) {
            throw OAuth2ProtocolException.invalidRequest("登出请求参数不允许重复传递: " + name);
        }
        return values.get(0);
    }
}
