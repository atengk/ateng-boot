package io.github.atengk.boot.satoken.openapi;

import io.github.atengk.boot.satoken.properties.SaTokenProperties;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springdoc.core.customizers.GlobalOpenApiCustomizer;

/**
 * Sa-Token OpenAPI / Knife4j 鉴权组件自动挂载定制器
 * <p>
 * 在检测到 Springdoc / Knife4j 且未引入 {@code ateng-boot-openapi} 时自动在 API 文档右上角注入鉴权锁弹窗与全局 SecurityRequirement；
 * 自动感知 {@code tokenName} 与 {@code tokenPrefix}：当配置为标准 {@code Authorization + Bearer} 时生成 HTTP Bearer Scheme，
 * 其余场景生成 Header APIKey Scheme 并在说明中明示前缀格式。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-17
 */
@Slf4j
@RequiredArgsConstructor
public class SaTokenOpenApiCustomizer implements GlobalOpenApiCustomizer {

    private static final String AUTHORIZATION_HEADER = "Authorization";
    private static final String BEARER_PREFIX = "Bearer";

    private final SaTokenProperties properties;

    @Override
    public void customise(OpenAPI openApi) {
        if (openApi == null) {
            return;
        }
        String tokenName = resolveTokenName();
        String tokenPrefix = resolveTokenPrefix();

        // 1. 注册 SecurityScheme 组件（防重幂等）
        final String schemeKey = tokenName;
        Components components = openApi.getComponents();
        if (components == null) {
            components = new Components();
            openApi.setComponents(components);
        }
        boolean added = false;
        if (components.getSecuritySchemes() == null || !components.getSecuritySchemes().containsKey(schemeKey)) {
            SecurityScheme securityScheme = buildSecurityScheme(tokenName, tokenPrefix);
            components.addSecuritySchemes(schemeKey, securityScheme);
            added = true;
        }

        // 2. 全局添加 SecurityRequirement（防重幂等）
        if (openApi.getSecurity() == null || openApi.getSecurity().stream().noneMatch(sr -> sr.containsKey(schemeKey))) {
            openApi.addSecurityItem(new SecurityRequirement().addList(schemeKey));
            added = true;
        }

        if (added) {
            log.info("Sa-Token OpenAPI 鉴权组件已自动挂载: tokenName={}, tokenPrefix={}",
                    schemeKey, tokenPrefix != null ? tokenPrefix : "<none>");
        }
    }

    private SecurityScheme buildSecurityScheme(String tokenName, String tokenPrefix) {
        if (AUTHORIZATION_HEADER.equalsIgnoreCase(tokenName) && BEARER_PREFIX.equalsIgnoreCase(tokenPrefix)) {
            return new SecurityScheme()
                    .type(SecurityScheme.Type.HTTP)
                    .scheme("bearer")
                    .bearerFormat("Token")
                    .description("Sa-Token Bearer 访问凭据，填入登录后获取的有效 Token（自动附加 Bearer 前缀）");
        }
        String description = (tokenPrefix != null && !tokenPrefix.isBlank())
                ? "Sa-Token 访问凭据 (Token)，请按格式 '" + tokenPrefix + " <token>' 填入"
                : "Sa-Token 访问凭据 (Token)，请在此填入登录后获取的有效 Token";
        return new SecurityScheme()
                .type(SecurityScheme.Type.APIKEY)
                .name(tokenName)
                .in(SecurityScheme.In.HEADER)
                .description(description);
    }

    private String resolveTokenName() {
        String tokenName = properties != null && properties.getOpenapi() != null
                ? properties.getOpenapi().getTokenName() : null;
        if (tokenName == null || tokenName.isBlank()) {
            tokenName = properties != null && properties.getToken() != null
                    ? properties.getToken().getTokenName() : null;
        }
        if (tokenName == null || tokenName.isBlank()) {
            try {
                cn.dev33.satoken.config.SaTokenConfig cfg = cn.dev33.satoken.SaManager.getConfig();
                if (cfg != null) {
                    tokenName = cfg.getTokenName();
                }
            } catch (Exception e) {
                log.debug("获取 Sa-Token 运行时全局 tokenName 失败，采用默认值: {}", e.getMessage());
            }
        }
        return (tokenName == null || tokenName.isBlank()) ? "satoken" : tokenName.trim();
    }

    private String resolveTokenPrefix() {
        String tokenPrefix = properties != null && properties.getToken() != null
                ? properties.getToken().getTokenPrefix() : null;
        if (tokenPrefix == null || tokenPrefix.isBlank()) {
            try {
                cn.dev33.satoken.config.SaTokenConfig cfg = cn.dev33.satoken.SaManager.getConfig();
                if (cfg != null) {
                    tokenPrefix = cfg.getTokenPrefix();
                }
            } catch (Exception e) {
                log.debug("获取 Sa-Token 运行时全局 tokenPrefix 失败: {}", e.getMessage());
            }
        }
        return (tokenPrefix != null && !tokenPrefix.isBlank()) ? tokenPrefix.trim() : null;
    }
}
