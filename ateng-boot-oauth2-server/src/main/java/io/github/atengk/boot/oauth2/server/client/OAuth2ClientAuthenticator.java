package io.github.atengk.boot.oauth2.server.client;

import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.oauth2.server.enums.OAuth2ClientAuthMethod;
import io.github.atengk.boot.oauth2.server.exception.OAuth2ProtocolException;
import io.github.atengk.boot.oauth2.server.model.OAuth2Client;
import io.github.atengk.boot.oauth2.server.model.OAuth2ClientAuthentication;
import io.github.atengk.boot.oauth2.server.spi.OAuth2ClientLoader;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.util.MultiValueMap;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Enumeration;
import java.util.List;

/**
 * OAuth 2.0 协议端点客户端身份认证解析器
 * 严格遵循 RFC 6749 §2.3 / §2.3.1 规范支持 {@code client_secret_basic}（含 UTF-8 URL 解码）、
 * {@code client_secret_post} 与 {@code none}；禁止同请求混用 Basic 与表单秘钥，失败严格输出 RFC 401/400
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class OAuth2ClientAuthenticator {

    private static final String BASIC_PREFIX = "Basic ";

    private final OAuth2ClientLoader clientLoader;

    public OAuth2ClientAuthenticator(OAuth2ClientLoader clientLoader) {
        if (clientLoader == null) {
            throw new IllegalArgumentException("OAuth2ClientLoader 不能为 null");
        }
        this.clientLoader = clientLoader;
    }

    /**
     * 对当前 HTTP 请求执行客户端身份认证并加载零秘钥 {@link OAuth2Client}
     *
     * @param request    HTTP 请求
     * @param formParams 表单参数集合
     * @return 已通过认证的客户端上下文
     */
    public OAuth2ClientAuthentication authenticate(HttpServletRequest request, MultiValueMap<String, String> formParams) {
        BasicCredentials basic = extractBasicCredentials(request);
        boolean hasFormSecretParam = formParams != null && formParams.containsKey("client_secret");
        String formClientId = extractSingleParam(formParams, "client_id");
        String formClientSecret = extractSingleParam(formParams, "client_secret");

        if (basic != null && hasFormSecretParam) {
            throw OAuth2ProtocolException.invalidRequest("请求不得同时使用 HTTP Basic 认证头与表单 client_secret 参数");
        }
        if (basic != null && formClientId != null && !basic.clientId().equals(formClientId)) {
            throw OAuth2ProtocolException.invalidRequest("HTTP Basic 与表单参数中的 client_id 不一致");
        }

        final OAuth2ClientAuthMethod attemptedMethod;
        final String clientId;
        final String rawSecret;

        if (basic != null) {
            attemptedMethod = OAuth2ClientAuthMethod.CLIENT_SECRET_BASIC;
            clientId = basic.clientId();
            rawSecret = basic.clientSecret();
        } else if (hasFormSecretParam) {
            if (formClientId == null) {
                throw OAuth2ProtocolException.invalidClient("表单客户端认证缺少必填参数 client_id");
            }
            if (formClientSecret == null) {
                throw OAuth2ProtocolException.invalidClient("表单客户端认证 client_secret 不能为空");
            }
            attemptedMethod = OAuth2ClientAuthMethod.CLIENT_SECRET_POST;
            clientId = formClientId;
            rawSecret = formClientSecret;
        } else if (formClientId != null) {
            attemptedMethod = OAuth2ClientAuthMethod.NONE;
            clientId = formClientId;
            rawSecret = null;
        } else {
            throw OAuth2ProtocolException.invalidClient("请求缺少客户端认证凭据");
        }

        String tenantId = TenantContextHolder.getTenantId();
        OAuth2Client client = clientLoader.loadByClientId(clientId, tenantId);
        if (client == null) {
            throw buildInvalidClientException(attemptedMethod, "客户端不存在或凭据无效");
        }

        if (!client.supportsAuthMethod(attemptedMethod)) {
            throw buildInvalidClientException(attemptedMethod, "客户端未授权使用当前认证方式: " + attemptedMethod.getCode());
        }

        if (attemptedMethod != OAuth2ClientAuthMethod.NONE) {
            if (!clientLoader.verifyClientSecret(clientId, rawSecret, tenantId)) {
                throw buildInvalidClientException(attemptedMethod, "客户端身份认证失败");
            }
        }

        return new OAuth2ClientAuthentication(client, attemptedMethod);
    }

    private static BasicCredentials extractBasicCredentials(HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        Enumeration<String> headers = request.getHeaders(HttpHeaders.AUTHORIZATION);
        if (headers == null) {
            return null;
        }
        String basicHeader = null;
        while (headers.hasMoreElements()) {
            String header = headers.nextElement();
            if (header == null || header.isBlank()) {
                continue;
            }
            if (header.regionMatches(true, 0, BASIC_PREFIX, 0, BASIC_PREFIX.length())) {
                if (basicHeader != null) {
                    throw OAuth2ProtocolException.invalidRequest("检测到多个重复的 Basic Authorization 请求头");
                }
                basicHeader = header;
            }
        }
        if (basicHeader == null) {
            return null;
        }
        String encoded = basicHeader.substring(BASIC_PREFIX.length()).trim();
        if (encoded.isEmpty()) {
            throw OAuth2ProtocolException.invalidClientBasic("Authorization Basic 凭据为空");
        }
        final byte[] decodedBytes;
        try {
            decodedBytes = Base64.getDecoder().decode(encoded);
        } catch (IllegalArgumentException ex) {
            throw OAuth2ProtocolException.invalidClientBasic("Authorization Basic Base64 编码格式非法");
        }
        String decoded = new String(decodedBytes, StandardCharsets.UTF_8);
        int colonIdx = decoded.indexOf(':');
        if (colonIdx <= 0) {
            throw OAuth2ProtocolException.invalidClientBasic("Authorization Basic 凭据格式须为 client_id:client_secret");
        }
        String rawId = decoded.substring(0, colonIdx);
        String rawSecret = decoded.substring(colonIdx + 1);
        final String clientId;
        final String clientSecret;
        try {
            clientId = URLDecoder.decode(rawId, StandardCharsets.UTF_8);
            clientSecret = URLDecoder.decode(rawSecret, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException ex) {
            throw OAuth2ProtocolException.invalidRequest("Authorization Basic 凭据包含非法的 URL 转义序列");
        }
        if (clientId.isBlank() || clientSecret.isEmpty()) {
            throw OAuth2ProtocolException.invalidClientBasic("Authorization Basic 中的 client_id 或 client_secret 为空");
        }
        return new BasicCredentials(clientId, clientSecret);
    }

    private static String extractSingleParam(MultiValueMap<String, String> params, String name) {
        if (params == null) {
            return null;
        }
        List<String> values = params.get(name);
        if (values == null || values.isEmpty()) {
            return null;
        }
        if (values.size() > 1) {
            throw OAuth2ProtocolException.invalidRequest("检测到重复的请求参数: " + name);
        }
        String value = values.get(0);
        return (value != null && !value.isBlank()) ? value.trim() : null;
    }

    private static OAuth2ProtocolException buildInvalidClientException(OAuth2ClientAuthMethod method, String message) {
        if (method == OAuth2ClientAuthMethod.CLIENT_SECRET_BASIC) {
            return OAuth2ProtocolException.invalidClientBasic(message);
        }
        return OAuth2ProtocolException.invalidClient(message);
    }

    private record BasicCredentials(String clientId, String clientSecret) {
    }
}
