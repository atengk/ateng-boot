package io.github.atengk.boot.oauth2.server.endpoint;

import io.github.atengk.boot.oauth2.server.exception.OAuth2ProtocolException;
import io.github.atengk.boot.oauth2.server.exception.OAuth2ServerResultCode;
import io.github.atengk.boot.oauth2.server.model.OAuth2AuthorizeResult;
import io.github.atengk.boot.oauth2.server.support.OAuth2ProtocolJsonSupport;
import io.github.atengk.boot.oauth2.server.template.OAuth2ServerTemplate;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * OAuth 2.0 / OIDC 授权码入口端点控制器（{@code GET /oauth2/authorize}）
 * <p>
 * 负责解析授权请求参数、委托核心门面完成字节级 {@code redirect_uri} 校验与 PKCE {@code S256} 校验，
 * 并依据登录态与同意记忆执行 302 重定向（至登录页、SPA 同意页或带授权码回跳客户端）；
 * 严禁内置同意页面 UI 或 {@code /oauth2/consent} 接口，前后端分离交互全部交由宿主应用通过
 * {@link OAuth2ServerTemplate} 编程式 API 承接。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
@RestController
public class OAuth2AuthorizeEndpoint implements OAuth2ProtocolEndpoint {

    private final OAuth2ServerTemplate serverTemplate;

    public OAuth2AuthorizeEndpoint(OAuth2ServerTemplate serverTemplate) {
        this.serverTemplate = serverTemplate;
    }

    /**
     * 处理 OAuth 2.0 / OIDC {@code Authorization Code} 授权请求
     *
     * @param request 当前 HTTP 请求
     * @return HTTP 302 标准重定向响应（携带 {@code Cache-Control: no-store}）
     */
    @GetMapping("${ateng.boot.oauth2.server.endpoints.authorize-path:/oauth2/authorize}")
    public ResponseEntity<Void> authorize(HttpServletRequest request) {
        String clientId = extractSingleParam(request, "client_id");
        String redirectUri = extractRawSingleParam(request, "redirect_uri");
        String responseType = extractSingleParam(request, "response_type");
        String scope = extractSingleParam(request, "scope");
        String state = extractRawSingleParam(request, "state");
        String nonce = extractSingleParam(request, "nonce");
        String codeChallenge = extractSingleParam(request, "code_challenge");
        String codeChallengeMethod = extractSingleParam(request, "code_challenge_method");
        String prompt = extractSingleParam(request, "prompt");
        String maxAge = extractSingleParam(request, "max_age");

        OAuth2AuthorizeResult result = serverTemplate.handleAuthorizeRequest(
                request,
                clientId,
                redirectUri,
                responseType,
                scope,
                state,
                nonce,
                codeChallenge,
                codeChallengeMethod,
                prompt,
                maxAge
        );

        String targetLocation = result.getRedirectUri();
        if (targetLocation == null || targetLocation.isBlank()) {
            throw OAuth2ProtocolException.serverError(
                    OAuth2ServerResultCode.INTERACTION_REQUIRED,
                    "未配置交互页面地址（ateng.boot.oauth2.server.login-page-url 或 consent-page-url），无法执行 302 跳转",
                    null
            );
        }

        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.LOCATION, targetLocation);
        headers.set(HttpHeaders.CACHE_CONTROL, OAuth2ProtocolJsonSupport.CACHE_CONTROL_NO_STORE);
        headers.set(HttpHeaders.PRAGMA, OAuth2ProtocolJsonSupport.PRAGMA_NO_CACHE);
        return ResponseEntity.status(302).headers(headers).build();
    }

    private static String extractSingleParam(HttpServletRequest request, String name) {
        String raw = extractRawSingleParam(request, name);
        return (raw != null && !raw.isBlank()) ? raw.trim() : null;
    }

    private static String extractRawSingleParam(HttpServletRequest request, String name) {
        String[] values = request.getParameterValues(name);
        if (values == null || values.length == 0) {
            return null;
        }
        if (values.length > 1) {
            throw OAuth2ProtocolException.invalidRequest("授权请求参数不允许重复传递: " + name);
        }
        return values[0];
    }
}
