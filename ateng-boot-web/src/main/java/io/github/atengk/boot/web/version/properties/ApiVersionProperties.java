package io.github.atengk.boot.web.version.properties;

import io.github.atengk.boot.web.version.condition.ApiVersionCondition;
import io.github.atengk.boot.web.version.enums.ApiVersionMatchMode;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.StringUtils;
import org.springframework.validation.Errors;
import org.springframework.validation.Validator;

/**
 * API 多版本控制运行时配置属性
 * 实现 Spring 原生 {@link Validator}，在启动期校验默认版本格式与匹配模式合法性
 *
 * @author Ateng
 * @since 2026-10-27
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "ateng.boot.web.api-version")
public class ApiVersionProperties implements Validator {

    /**
     * 是否启用 API 多版本控制分流功能
     */
    private boolean enabled = true;

    /**
     * 缺省默认版本（当请求既未携带 URL 路径版本也未携带请求头版本时回退的默认版本，如 "1"）
     */
    private String defaultVersion = "1";

    /**
     * 用于提取版本标识的 HTTP 请求头名称（如 "X-API-Version"）
     */
    private String header = "X-API-Version";

    /**
     * 是否启用 URL 路径前缀版本匹配（如 /v1/user 或 /api/v1/user）
     */
    private boolean pathPrefixEnabled = true;

    /**
     * 版本路由匹配策略（默认 {@link ApiVersionMatchMode#EXACT} 精确匹配；设为 {@link ApiVersionMatchMode#COMPATIBLE} 支持向下兼容择优）
     */
    private ApiVersionMatchMode matchMode = ApiVersionMatchMode.EXACT;

    /**
     * 在 URL 路径不包含版本占位符时，是否同时保留未加 {@code /v{version}} 前缀的原始路由（默认 true 兼容 Header 分流；设为 false 仅暴露前缀路由以消除 OpenAPI 双路由）
     */
    private boolean keepUnprefixedPath = true;

    /**
     * URL 路由中的可选版本占位符（默认 {@code "{version}"}，支持将 {@code /api/{version}/users} 或 {@code /api/v{version}/users} 原地展开为 {@code /api/v1/users}）
     */
    private String pathPlaceholder = "{version}";

    @Override
    public boolean supports(Class<?> clazz) {
        return ApiVersionProperties.class.isAssignableFrom(clazz);
    }

    @Override
    public void validate(Object target, Errors errors) {
        ApiVersionProperties props = (ApiVersionProperties) target;
        if (!StringUtils.hasText(props.defaultVersion)
                || ApiVersionCondition.parseCanonicalSegments(props.defaultVersion) == null) {
            errors.rejectValue("defaultVersion", "invalid.defaultVersion",
                    "ateng.boot.web.api-version.default-version 格式非法，须为合法点分数字版本号（如 1、1.0、2.1）: " + props.defaultVersion);
        }
        if (props.matchMode == null) {
            errors.rejectValue("matchMode", "invalid.matchMode",
                    "ateng.boot.web.api-version.match-mode 不能为空");
        }
        if (props.header != null && (props.header.indexOf('\r') >= 0 || props.header.indexOf('\n') >= 0)) {
            errors.rejectValue("header", "invalid.header",
                    "ateng.boot.web.api-version.header 不允许包含换行符");
        }
    }
}
