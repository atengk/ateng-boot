package io.github.atengk.boot.openapi.customizer;

import io.github.atengk.boot.openapi.properties.OpenApiProperties;
import io.github.atengk.boot.openapi.satoken.OpenApiSaTokenSupport;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springdoc.core.customizers.GlobalOpenApiCustomizer;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.Environment;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * Sa-Token 锁头鉴权集成定制器
 * <p>
 * 弱依赖探测 Sa-Token 环境，自动向全局 {@link OpenAPI} 注入：
 * <ul>
 *     <li>{@code Components.securitySchemes}：按显式配置或目标 {@code loginType} 对应 {@code StpLogic} 解析请求头并注册 APIKey 认证方案；</li>
 *     <li>{@code OpenAPI.security}：幂等挂载全局安全要求，激活 Swagger UI 右上角“Authorize / 锁头”弹窗。</li>
 * </ul>
 * </p>
 *
 * @author Ateng
 * @since 2026-10-22
 */
public class SaTokenSecurityCustomizer implements GlobalOpenApiCustomizer {

    private static final Logger log = LoggerFactory.getLogger(SaTokenSecurityCustomizer.class);

    public static final String DEFAULT_TOKEN_NAME = "satoken";
    private static final String LEGACY_OPENAPI_ENABLED_KEY = "ateng.boot.satoken.openapi.enabled";
    private static final String LEGACY_OPENAPI_TOKEN_NAME_KEY = "ateng.boot.satoken.openapi.token-name";
    private static final String OPENAPI_SATOKEN_ENABLED_KEY = "ateng.boot.openapi.satoken.enabled";

    private final OpenApiProperties properties;
    private final Environment environment;
    private final ListableBeanFactory beanFactory;

    public SaTokenSecurityCustomizer() {
        this(null, null, null);
    }

    public SaTokenSecurityCustomizer(OpenApiProperties properties) {
        this(properties, null, null);
    }

    public SaTokenSecurityCustomizer(OpenApiProperties properties,
                                     Environment environment,
                                     ListableBeanFactory beanFactory) {
        this.properties = properties;
        this.environment = environment;
        this.beanFactory = beanFactory;
    }

    @Override
    public void customise(OpenAPI openApi) {
        if (openApi == null || !isEnabled()) {
            return;
        }

        String loginType = resolveLoginType();
        String tokenName = resolveTokenName();

        // 1. 初始化并获取 Components
        Components components = openApi.getComponents();
        if (components == null) {
            components = new Components();
            openApi.setComponents(components);
        }

        // 2. 注册 SecurityScheme（防重幂等）
        if (components.getSecuritySchemes() == null || !components.getSecuritySchemes().containsKey(tokenName)) {
            String description = OpenApiSaTokenSupport.DEFAULT_LOGIN_TYPE.equals(loginType)
                    ? "Sa-Token 鉴权令牌 (请求头: " + tokenName + "，格式: 直接输入登录返回的 token 字符串)"
                    : "Sa-Token 鉴权令牌 (体系: " + loginType + "，请求头: " + tokenName + "，格式: 直接输入登录返回的 token 字符串)";
            SecurityScheme securityScheme = new SecurityScheme()
                    .type(SecurityScheme.Type.APIKEY)
                    .in(SecurityScheme.In.HEADER)
                    .name(tokenName)
                    .description(description);

            components.addSecuritySchemes(tokenName, securityScheme);
        }

        // 3. 全局挂载 SecurityRequirement（防重幂等）
        List<SecurityRequirement> securityList = openApi.getSecurity();
        if (securityList == null) {
            securityList = new ArrayList<>();
            openApi.setSecurity(securityList);
        }

        boolean alreadyPresent = securityList.stream().anyMatch(sr -> sr.containsKey(tokenName));
        if (!alreadyPresent) {
            openApi.addSecurityItem(new SecurityRequirement().addList(tokenName));
        }
    }

    /**
     * 兼容美式拼写别名方法
     *
     * @param openApi 全局 OpenAPI 对象
     */
    public void customize(OpenAPI openApi) {
        customise(openApi);
    }

    /**
     * 判断 Sa-Token OpenAPI 锁头是否启用
     * <p>
     * 优先级：显式 {@code ateng.boot.openapi.satoken.enabled} &gt;
     * 编程式 {@code properties.getSatoken().isEnabled() == false} &gt;
     * 显式 {@code ateng.boot.satoken.openapi.enabled} &gt; 默认 {@code true}。
     * </p>
     *
     * @return true 表示启用锁头注入
     */
    public boolean isEnabled() {
        Boolean explicit = bindProperty(environment, OPENAPI_SATOKEN_ENABLED_KEY, Boolean.class);
        if (explicit != null) {
            return explicit;
        }
        if (properties != null && properties.getSatoken() != null && !properties.getSatoken().isEnabled()) {
            return false;
        }
        Boolean legacy = bindProperty(environment, LEGACY_OPENAPI_ENABLED_KEY, Boolean.class);
        if (legacy != null) {
            return legacy;
        }
        return true;
    }

    /**
     * 解析目标 Sa-Token 账号体系标识（未配置时严格回退默认 {@code "login"}）
     *
     * @return 目标账号体系标识
     */
    public String resolveLoginType() {
        String configured = resolveConfiguredLoginType();
        return configured != null ? configured : OpenApiSaTokenSupport.DEFAULT_LOGIN_TYPE;
    }

    /**
     * 动态解析 Sa-Token 鉴权 Token 名称
     * <p>
     * 优先级：显式 {@code ateng.boot.openapi.satoken.token-name} &gt;
     * （仅当未显式配置 {@code login-type} 时兼容回退 {@code ateng.boot.satoken.openapi.token-name}）&gt;
     * 目标 {@code StpLogic.getTokenName()} &gt; {@code SaManager.getConfig().getTokenName()} &gt; {@value #DEFAULT_TOKEN_NAME}。
     * </p>
     *
     * @return 解析到的 Token 请求头名称
     */
    public String resolveTokenName() {
        OpenApiProperties.SaToken saTokenProps = properties != null ? properties.getSatoken() : null;
        if (saTokenProps != null && StringUtils.hasText(saTokenProps.getTokenName())) {
            return saTokenProps.getTokenName().trim();
        }
        String configuredLoginType = resolveConfiguredLoginType();
        if (configuredLoginType == null) {
            String legacyTokenName = bindProperty(environment, LEGACY_OPENAPI_TOKEN_NAME_KEY, String.class);
            if (StringUtils.hasText(legacyTokenName)) {
                return legacyTokenName.trim();
            }
        }
        String resolved = OpenApiSaTokenSupport.resolveTokenName(
                configuredLoginType != null ? configuredLoginType : OpenApiSaTokenSupport.DEFAULT_LOGIN_TYPE,
                beanFactory);
        return StringUtils.hasText(resolved) ? resolved : DEFAULT_TOKEN_NAME;
    }

    private static <T> T bindProperty(Environment environment, String key, Class<T> targetType) {
        if (environment == null || !StringUtils.hasText(key)) {
            return null;
        }
        try {
            return Binder.get(environment).bind(key, targetType).orElse(null);
        } catch (Exception ignored) {
            try {
                return environment.getProperty(key, targetType);
            } catch (Exception ex) {
                log.debug("Failed to read property [{}]: {}", key, ex.getMessage());
                return null;
            }
        }
    }

    private String resolveConfiguredLoginType() {
        if (properties == null || properties.getSatoken() == null) {
            return null;
        }
        String loginType = properties.getSatoken().getLoginType();
        return StringUtils.hasText(loginType) ? loginType.trim() : null;
    }
}
