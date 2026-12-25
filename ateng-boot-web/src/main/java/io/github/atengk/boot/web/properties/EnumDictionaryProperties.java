package io.github.atengk.boot.web.properties;

import io.github.atengk.boot.web.enums.EnumNamingStrategy;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.StringUtils;
import org.springframework.validation.Errors;
import org.springframework.validation.Validator;

import java.util.ArrayList;
import java.util.List;

/**
 * 枚举字典 HTTP 运行时与自动扫描配置属性
 * 实现 Spring 原生 {@link Validator}，在启动期对路径前缀、批量上限与响应头合法性执行 Fail-Fast 校验
 *
 * @author Ateng
 * @since 2026-10-28
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "ateng.boot.web.enum")
public class EnumDictionaryProperties implements Validator {

    /**
     * 是否启用枚举字典扫描注册表与自动装配（默认 false，防未配置盲目扫描）
     */
    private boolean enabled = false;

    /**
     * 是否自动暴露内置只读枚举字典 HTTP 控制器（默认 true；设为 false 时仅装配 EnumDictionaryRegistry 供上游自行接管路由与鉴权）
     */
    private boolean endpointEnabled = true;

    /**
     * 枚举字典 HTTP 接口访问统一路径前缀
     */
    private String pathPrefix = "/api/system/enums";

    /**
     * 待扫描的枚举类所在基础包路径列表（支持 Ant 路径通配）
     */
    private List<String> scanPackages = new ArrayList<>();

    /**
     * 短类名转别名策略（默认 LOWER_CAMEL_CASE）
     */
    private EnumNamingStrategy namingStrategy = EnumNamingStrategy.LOWER_CAMEL_CASE;

    /**
     * 批量查询接口（GET/POST {@code /batch}）单次允许传入的最大别名数量上限（默认 50，防超大批量参数放大攻击）
     */
    private int maxBatchSize = 50;

    /**
     * 可选的 HTTP {@code Cache-Control} 响应头值（例如 {@code "public, max-age=300"}；默认 null 不下发）
     */
    private String cacheControl;

    @Override
    public boolean supports(Class<?> clazz) {
        return EnumDictionaryProperties.class.isAssignableFrom(clazz);
    }

    @Override
    public void validate(Object target, Errors errors) {
        EnumDictionaryProperties props = (EnumDictionaryProperties) target;
        if (!StringUtils.hasText(props.pathPrefix) || !props.pathPrefix.trim().startsWith("/")
                || containsCrLf(props.pathPrefix)) {
            errors.rejectValue("pathPrefix", "invalid.pathPrefix",
                    "ateng.boot.web.enum.path-prefix 必须以 '/' 开头且不得包含换行符: " + props.pathPrefix);
        }
        if (props.maxBatchSize < 1) {
            errors.rejectValue("maxBatchSize", "invalid.maxBatchSize",
                    "ateng.boot.web.enum.max-batch-size 必须 >= 1，当前值: " + props.maxBatchSize);
        }
        if (props.namingStrategy == null) {
            errors.rejectValue("namingStrategy", "invalid.namingStrategy",
                    "ateng.boot.web.enum.naming-strategy 不能为空");
        }
        if (containsCrLf(props.cacheControl)) {
            errors.rejectValue("cacheControl", "invalid.cacheControl",
                    "ateng.boot.web.enum.cache-control 不允许包含 CR/LF 换行符");
        }
    }

    private static boolean containsCrLf(String value) {
        return value != null && (value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0);
    }
}
