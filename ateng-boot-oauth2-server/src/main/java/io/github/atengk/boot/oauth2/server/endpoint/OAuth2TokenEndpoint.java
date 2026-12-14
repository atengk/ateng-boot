package io.github.atengk.boot.oauth2.server.endpoint;

import io.github.atengk.boot.oauth2.server.client.OAuth2ClientAuthenticator;
import io.github.atengk.boot.oauth2.server.enums.OAuth2GrantType;
import io.github.atengk.boot.oauth2.server.exception.OAuth2ProtocolException;
import io.github.atengk.boot.oauth2.server.model.OAuth2ClientAuthentication;
import io.github.atengk.boot.oauth2.server.model.OAuth2TokenResponse;
import io.github.atengk.boot.oauth2.server.support.OAuth2ProtocolJsonSupport;
import io.github.atengk.boot.oauth2.server.template.OAuth2ServerTemplate;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * OAuth 2.0 / OIDC 标准令牌签发与刷新端点控制器（{@code /oauth2/token}）
 * 本切片优先垂直打通客户端认证与 {@code client_credentials} 授权流，严格输出数值保真 JSON 与 {@code Cache-Control: no-store}
 *
 * @author Ateng
 * @since 2026-12-14
 */
@RestController
public class OAuth2TokenEndpoint implements OAuth2ProtocolEndpoint {

    private static final int MAX_FORM_BODY_BYTES = 65_536;

    private final OAuth2ClientAuthenticator clientAuthenticator;
    private final OAuth2ServerTemplate serverTemplate;

    public OAuth2TokenEndpoint(OAuth2ClientAuthenticator clientAuthenticator,
                               OAuth2ServerTemplate serverTemplate) {
        this.clientAuthenticator = clientAuthenticator;
        this.serverTemplate = serverTemplate;
    }

    /**
     * 处理标准 RFC 6749 {@code POST /oauth2/token} 令牌请求
     *
     * @param request 当前 HTTP 请求
     * @return 标准令牌 JSON 响应
     */
    @PostMapping("${ateng.boot.oauth2.server.endpoints.token-path:/oauth2/token}")
    public ResponseEntity<String> token(HttpServletRequest request) {
        MultiValueMap<String, String> formParams = extractFormParameters(request);
        String grantTypeCode = extractRequiredSingleParam(formParams, "grant_type");
        OAuth2GrantType grantType = OAuth2GrantType.fromCode(grantTypeCode);
        if (grantType == null) {
            throw OAuth2ProtocolException.unsupportedGrantType("不支持的 grant_type: " + grantTypeCode);
        }

        OAuth2ClientAuthentication authentication = clientAuthenticator.authenticate(request, formParams);

        return switch (grantType) {
            case CLIENT_CREDENTIALS -> {
                String scope = extractOptionalSingleParam(formParams, "scope");
                OAuth2TokenResponse response = serverTemplate.issueClientCredentialsToken(authentication, scope, null);
                yield OAuth2ProtocolJsonSupport.noStoreJson(200, response, null);
            }
            case AUTHORIZATION_CODE -> {
                String code = extractOptionalSingleParam(formParams, "code");
                String redirectUri = extractOptionalRawSingleParam(formParams, "redirect_uri");
                String codeVerifier = extractOptionalSingleParam(formParams, "code_verifier");
                String fallbackBaseUri = ServletUriComponentsBuilder.fromContextPath(request).build().toUriString();
                OAuth2TokenResponse response = serverTemplate.exchangeAuthorizationCode(
                        authentication, code, redirectUri, codeVerifier, fallbackBaseUri);
                yield OAuth2ProtocolJsonSupport.noStoreJson(200, response, null);
            }
            case REFRESH_TOKEN -> {
                String refreshToken = extractOptionalSingleParam(formParams, "refresh_token");
                String scope = extractOptionalSingleParam(formParams, "scope");
                String fallbackBaseUri = ServletUriComponentsBuilder.fromContextPath(request).build().toUriString();
                OAuth2TokenResponse response = serverTemplate.refreshAccessToken(
                        authentication, refreshToken, scope, fallbackBaseUri);
                yield OAuth2ProtocolJsonSupport.noStoreJson(200, response, null);
            }
        };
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
        if (contentType != null && contentType.toLowerCase().contains(MediaType.APPLICATION_FORM_URLENCODED_VALUE)) {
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
                    throw OAuth2ProtocolException.invalidRequest("请求表单体大小超出 64KB 限制");
                }
                out.write(buffer, 0, read);
            }
            return out.toString(StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw OAuth2ProtocolException.invalidRequest("读取令牌请求表单体失败");
        }
    }

    private static void parseUrlEncodedBody(String rawBody, MultiValueMap<String, String> target) {
        String[] pairs = rawBody.split("&");
        for (String pair : pairs) {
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
                throw OAuth2ProtocolException.invalidRequest("请求表单包含非法的 URL 编码字符");
            }
        }
    }

    private static String extractRequiredSingleParam(MultiValueMap<String, String> params, String name) {
        String value = extractOptionalSingleParam(params, name);
        if (value == null) {
            throw OAuth2ProtocolException.invalidRequest("缺少必填协议参数: " + name);
        }
        return value;
    }

    private static String extractOptionalSingleParam(MultiValueMap<String, String> params, String name) {
        String value = extractOptionalRawSingleParam(params, name);
        return (value != null && !value.isBlank()) ? value.trim() : null;
    }

    private static String extractOptionalRawSingleParam(MultiValueMap<String, String> params, String name) {
        List<String> values = params.get(name);
        if (values == null || values.isEmpty()) {
            return null;
        }
        if (values.size() > 1) {
            throw OAuth2ProtocolException.invalidRequest("协议参数不允许重复传递: " + name);
        }
        return values.get(0);
    }
}
