package io.github.atengk.boot.oauth2.server.endpoint;

import io.github.atengk.boot.oauth2.server.client.OAuth2ClientAuthenticator;
import io.github.atengk.boot.oauth2.server.exception.OAuth2ProtocolException;
import io.github.atengk.boot.oauth2.server.model.OAuth2ClientAuthentication;
import io.github.atengk.boot.oauth2.server.support.OAuth2ProtocolJsonSupport;
import io.github.atengk.boot.oauth2.server.template.OAuth2ServerTemplate;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * OAuth 2.0 RFC 7009 令牌主动吊销端点控制器（{@code POST /oauth2/revoke}）
 * <p>
 * 强制验证请求客户端身份；客户端认证通过后无论令牌有效、已过期、无效还是归属其他客户端，
 * 均严格按 RFC 7009 幂等返回 HTTP {@code 200 OK} 与 {@code Cache-Control: no-store}，严禁跨客户端越权吊销。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
@RestController
public class OAuth2RevokeEndpoint implements OAuth2ProtocolEndpoint {

    private static final int MAX_FORM_BODY_BYTES = 16_384;

    private final OAuth2ClientAuthenticator clientAuthenticator;
    private final OAuth2ServerTemplate serverTemplate;

    public OAuth2RevokeEndpoint(OAuth2ClientAuthenticator clientAuthenticator,
                                OAuth2ServerTemplate serverTemplate) {
        this.clientAuthenticator = clientAuthenticator;
        this.serverTemplate = serverTemplate;
    }

    /**
     * 处理 RFC 7009 {@code POST /oauth2/revoke} 令牌吊销请求
     *
     * @param request HTTP 表单请求
     * @return HTTP 200 空响应体（附 {@code Cache-Control: no-store}）
     */
    @PostMapping("${ateng.boot.oauth2.server.endpoints.revoke-path:/oauth2/revoke}")
    public ResponseEntity<Void> revoke(HttpServletRequest request) {
        MultiValueMap<String, String> formParams = extractFormParameters(request);
        OAuth2ClientAuthentication authentication = clientAuthenticator.authenticate(request, formParams);
        String token = extractOptionalSingleParam(formParams, "token");
        String tokenTypeHint = extractOptionalSingleParam(formParams, "token_type_hint");

        serverTemplate.revokeToken(authentication, token, tokenTypeHint);

        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.CACHE_CONTROL, OAuth2ProtocolJsonSupport.CACHE_CONTROL_NO_STORE);
        headers.set(HttpHeaders.PRAGMA, OAuth2ProtocolJsonSupport.PRAGMA_NO_CACHE);
        return ResponseEntity.ok().headers(headers).build();
    }

    private static MultiValueMap<String, String> extractFormParameters(HttpServletRequest request) {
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
        String contentType = request.getContentType();
        if (contentType != null && contentType.toLowerCase(Locale.ROOT).contains(MediaType.APPLICATION_FORM_URLENCODED_VALUE)) {
            String rawBody = readBoundedBody(request);
            if (!rawBody.isBlank()) {
                parseUrlEncodedBody(rawBody, params);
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
                    throw OAuth2ProtocolException.invalidRequest("吊销请求表单体大小超出 16KB 限制");
                }
                out.write(buffer, 0, read);
            }
            return out.toString(StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw OAuth2ProtocolException.invalidRequest("读取吊销请求表单体失败");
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
                throw OAuth2ProtocolException.invalidRequest("吊销请求包含非法的 URL 编码字符");
            }
        }
    }

    private static String extractOptionalSingleParam(MultiValueMap<String, String> params, String name) {
        List<String> values = params.get(name);
        if (values == null || values.isEmpty()) {
            return null;
        }
        if (values.size() > 1) {
            throw OAuth2ProtocolException.invalidRequest("协议参数不允许重复传递: " + name);
        }
        String value = values.get(0);
        return (value != null && !value.isBlank()) ? value.trim() : null;
    }
}
