package io.github.atengk.boot.openapi.customizer;

import io.github.atengk.boot.openapi.properties.OpenApiProperties;
import io.swagger.v3.oas.models.Operation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springdoc.core.customizers.GlobalOperationCustomizer;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.annotation.AnnotationUtils;
import org.springframework.core.env.Environment;
import org.springframework.util.ClassUtils;
import org.springframework.util.StringUtils;
import org.springframework.web.method.HandlerMethod;

import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedElement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 跨模块接口治理契约零耦合内省定制器
 * <p>
 * 基于零编译期强依赖的注解反射内省机制，在 SpringDoc AST 构建期自动对齐安全与流量治理契约：
 * <ul>
 *     <li><b>{@code @SaIgnore} / {@code @Anonymous} 免锁头</b>：自动清空公开接口的 {@code Operation.security}（支持 {@code @Anonymous(false)} 反向收敛，且方法显式声明 Sa-Token 鉴权注解时按 Fail-Closed 语义覆盖）；</li>
 *     <li><b>{@code @ApiSign} 验签请求头</b>：开启入站验签时防重补齐 {@code X-App-Id}、{@code X-Timestamp}、{@code X-Nonce} 与 {@code X-Signature}；</li>
 *     <li><b>治理契约说明块</b>：受 {@code ateng.boot.openapi.operation-governance-notes} 控制，为安全鉴权（含 {@code @Anonymous} / {@code @CheckDataOwner} / {@code @CheckSameToken}）与流量治理注解幂等生成 Markdown 治理契约说明。</li>
 * </ul>
 * </p>
 *
 * @author Ateng
 * @since 2026-11-16
 */
public class OperationGovernanceCustomizer implements GlobalOperationCustomizer {

    private static final Logger log = LoggerFactory.getLogger(OperationGovernanceCustomizer.class);

    public static final String GOVERNANCE_TITLE = "**接口治理契约**：";

    private static final String SA_IGNORE = "cn.dev33.satoken.annotation.SaIgnore";
    private static final String SA_CHECK_LOGIN = "cn.dev33.satoken.annotation.SaCheckLogin";
    private static final String SA_CHECK_ROLE = "cn.dev33.satoken.annotation.SaCheckRole";
    private static final String SA_CHECK_PERMISSION = "cn.dev33.satoken.annotation.SaCheckPermission";
    private static final String SA_CHECK_SAFE = "cn.dev33.satoken.annotation.SaCheckSafe";
    private static final String SA_CHECK_DISABLE = "cn.dev33.satoken.annotation.SaCheckDisable";
    private static final String SA_CHECK_OR = "cn.dev33.satoken.annotation.SaCheckOr";
    private static final String ATENG_ANONYMOUS = "io.github.atengk.boot.satoken.annotation.Anonymous";
    private static final String ATENG_CHECK_DATA_OWNER = "io.github.atengk.boot.satoken.annotation.CheckDataOwner";
    private static final String ATENG_CHECK_SAME_TOKEN = "io.github.atengk.boot.satoken.annotation.CheckSameToken";

    private static final String WEB_IDEMPOTENT = "io.github.atengk.boot.web.idempotent.annotation.Idempotent";
    private static final String WEB_RATE_LIMITER = "io.github.atengk.boot.web.ratelimit.annotation.RateLimiter";
    private static final String WEB_API_SIGN = "io.github.atengk.boot.web.sign.annotation.ApiSign";
    private static final String WEB_IP_ACCESS_CONTROL = "io.github.atengk.boot.web.ip.annotation.IpAccessControl";
    private static final String WEB_API_VERSION = "io.github.atengk.boot.web.version.annotation.ApiVersion";

    private final OpenApiProperties properties;
    private final Environment environment;
    private final Map<String, Optional<Class<? extends Annotation>>> annotationClassCache = new ConcurrentHashMap<>(16);

    /**
     * 构造跨模块治理契约定制器
     *
     * @param properties OpenAPI 配置属性
     */
    public OperationGovernanceCustomizer(OpenApiProperties properties) {
        this(properties, null);
    }

    /**
     * 构造支持动态环境配置感知的跨模块治理契约定制器
     *
     * @param properties  OpenAPI 配置属性
     * @param environment Spring 环境配置（可选，用于读取自定义签名请求头等运行时属性，零强依赖 web 模块）
     */
    public OperationGovernanceCustomizer(OpenApiProperties properties, Environment environment) {
        this.properties = Objects.requireNonNull(properties, "properties must not be null");
        this.environment = environment;
    }

    @Override
    public Operation customize(Operation operation, HandlerMethod handlerMethod) {
        if (operation == null || handlerMethod == null) {
            return operation;
        }

        List<String> notes = new ArrayList<>();

        // 1. 解析 Sa-Token / @Anonymous 免鉴权锁头豁免语义与扩展安全治理注解
        String anonymousMarker = resolveAnonymousMarker(handlerMethod);
        if (anonymousMarker != null) {
            operation.setSecurity(Collections.emptyList());
            notes.add("- **访问安全**: 免鉴权公开访问 (`" + anonymousMarker + "`)");
        } else {
            collectSaTokenNotes(handlerMethod, notes);
        }
        collectAtengSecurityNotes(handlerMethod, notes);

        // 2. 解析 Web 运行时治理注解（并按需补全 @ApiSign 验签头）
        collectWebGovernanceNotes(operation, handlerMethod, notes);

        // 3. 开关开启时幂等追加标准化 Markdown 治理契约说明块
        if (properties.isOperationGovernanceNotes() && !notes.isEmpty()) {
            appendGovernanceNotes(operation, notes);
        }

        return operation;
    }

    private String resolveAnonymousMarker(HandlerMethod handlerMethod) {
        // 1. 方法级显式标注 @Anonymous 拥有最高优先级（支持 @Anonymous(false) 反向收敛关闭类级匿名）
        Annotation methodAnon = findAnnotationOnElement(handlerMethod.getMethod(), ATENG_ANONYMOUS);
        if (methodAnon != null) {
            Map<String, Object> attrs = AnnotationUtils.getAnnotationAttributes(methodAnon);
            return Boolean.TRUE.equals(attrs.get("value")) ? "@Anonymous" : null;
        }
        // 2. 方法级显式标注 @SaIgnore 直接公开（除非同方法又标注了 @SaCheck* 按 Fail-Closed 覆盖）
        if (findAnnotationOnElement(handlerMethod.getMethod(), SA_IGNORE) != null) {
            return hasExplicitMethodSaCheck(handlerMethod) ? null : "@SaIgnore";
        }
        // 3. 方法显式声明 Sa-Token 鉴权注解时，按 Fail-Closed 语义覆盖类级免鉴权豁免
        if (hasExplicitMethodSaCheck(handlerMethod)) {
            return null;
        }
        // 4. 类级 @Anonymous / @SaIgnore 回退
        Annotation classAnon = findAnnotationOnElement(handlerMethod.getBeanType(), ATENG_ANONYMOUS);
        if (classAnon != null) {
            Map<String, Object> attrs = AnnotationUtils.getAnnotationAttributes(classAnon);
            if (Boolean.TRUE.equals(attrs.get("value"))) {
                return "@Anonymous";
            }
        }
        if (findAnnotationOnElement(handlerMethod.getBeanType(), SA_IGNORE) != null) {
            return "@SaIgnore";
        }
        return null;
    }

    private boolean hasExplicitMethodSaCheck(HandlerMethod handlerMethod) {
        return findAnnotationOnElement(handlerMethod.getMethod(), SA_CHECK_LOGIN) != null
                || findAnnotationOnElement(handlerMethod.getMethod(), SA_CHECK_ROLE) != null
                || findAnnotationOnElement(handlerMethod.getMethod(), SA_CHECK_PERMISSION) != null
                || findAnnotationOnElement(handlerMethod.getMethod(), SA_CHECK_SAFE) != null
                || findAnnotationOnElement(handlerMethod.getMethod(), SA_CHECK_DISABLE) != null
                || findAnnotationOnElement(handlerMethod.getMethod(), SA_CHECK_OR) != null;
    }

    private void collectAtengSecurityNotes(HandlerMethod handlerMethod, List<String> notes) {
        Map<String, Object> dataOwnerAttrs = readAnnotationAttributes(handlerMethod, ATENG_CHECK_DATA_OWNER);
        if (dataOwnerAttrs != null) {
            String expr = strAttr(dataOwnerAttrs, "expr");
            String type = strAttr(dataOwnerAttrs, "type");
            Object providerObj = dataOwnerAttrs.get("provider");
            String providerName = (providerObj instanceof Class<?> cls
                    && !"DefaultDataOwnerProvider".equals(cls.getSimpleName()))
                    ? cls.getSimpleName() : null;
            Boolean allowAdmin = dataOwnerAttrs.get("allowAdmin") instanceof Boolean b ? b : null;

            StringBuilder line = new StringBuilder("- **数据归属防越权**: ");
            if (StringUtils.hasText(expr)) {
                line.append("表达式=`").append(expr).append("`");
            } else {
                line.append("校验当前操作人资源归属");
            }
            if (StringUtils.hasText(providerName)) {
                line.append(", 反查提供者=`").append(providerName).append("`");
            }
            if (StringUtils.hasText(type)) {
                line.append(", 体系=`").append(type).append("`");
            }
            if (Boolean.FALSE.equals(allowAdmin)) {
                line.append(", 超管豁免=`false`");
            }
            line.append(" (`@CheckDataOwner`)");
            notes.add(line.toString());
        }

        Map<String, Object> sameTokenAttrs = readAnnotationAttributes(handlerMethod, ATENG_CHECK_SAME_TOKEN);
        if (sameTokenAttrs != null) {
            notes.add("- **内部零信任**: 校验微服务内部 Same-Token (`@CheckSameToken`)");
        }
    }

    private void collectSaTokenNotes(HandlerMethod handlerMethod, List<String> notes) {
        Map<String, Object> loginAttrs = readAnnotationAttributes(handlerMethod, SA_CHECK_LOGIN);
        if (loginAttrs != null) {
            String type = strAttr(loginAttrs, "type");
            notes.add(StringUtils.hasText(type)
                    ? "- **访问安全**: 需要登录认证 (`@SaCheckLogin`, type=`" + type + "`)"
                    : "- **访问安全**: 需要登录认证 (`@SaCheckLogin`)");
        }

        Map<String, Object> roleAttrs = readAnnotationAttributes(handlerMethod, SA_CHECK_ROLE);
        if (roleAttrs != null) {
            notes.add("- **角色要求**: `" + arrayAttr(roleAttrs, "value") + "` (模式: `" + strAttr(roleAttrs, "mode") + "`)");
        }

        Map<String, Object> permAttrs = readAnnotationAttributes(handlerMethod, SA_CHECK_PERMISSION);
        if (permAttrs != null) {
            String orRole = arrayAttr(permAttrs, "orRole");
            StringBuilder line = new StringBuilder("- **权限要求**: `").append(arrayAttr(permAttrs, "value"))
                    .append("` (模式: `").append(strAttr(permAttrs, "mode")).append("`");
            if (StringUtils.hasText(orRole)) {
                line.append(", 或角色: `").append(orRole).append("`");
            }
            line.append(")");
            notes.add(line.toString());
        }

        Map<String, Object> safeAttrs = readAnnotationAttributes(handlerMethod, SA_CHECK_SAFE);
        if (safeAttrs != null) {
            String service = strAttr(safeAttrs, "value");
            notes.add(StringUtils.hasText(service)
                    ? "- **二级安全认证**: 业务=`" + service + "` (`@SaCheckSafe`)"
                    : "- **二级安全认证**: 需要通过二级安全认证 (`@SaCheckSafe`)");
        }

        Map<String, Object> disableAttrs = readAnnotationAttributes(handlerMethod, SA_CHECK_DISABLE);
        if (disableAttrs != null) {
            String services = arrayAttr(disableAttrs, "value");
            Object level = disableAttrs.get("level");
            notes.add("- **封禁状态校验**: 服务=`" + (StringUtils.hasText(services) ? services : "login")
                    + "`, 级别>=`" + (level != null ? level : 1) + "` (`@SaCheckDisable`)");
        }

        Map<String, Object> orAttrs = readAnnotationAttributes(handlerMethod, SA_CHECK_OR);
        if (orAttrs != null) {
            notes.add("- **复合鉴权**: 满足 `@SaCheckOr` 中任意一项鉴权条件即可通过");
        }
    }

    private void collectWebGovernanceNotes(Operation operation, HandlerMethod handlerMethod, List<String> notes) {
        Map<String, Object> idempotentAttrs = readAnnotationAttributes(handlerMethod, WEB_IDEMPOTENT);
        if (idempotentAttrs != null) {
            notes.add("- **防重幂等**: 锁定窗口 `" + idempotentAttrs.get("timeout") + " " + strAttr(idempotentAttrs, "timeUnit") + "` (`@Idempotent`)");
        }

        Map<String, Object> rateLimiterAttrs = readAnnotationAttributes(handlerMethod, WEB_RATE_LIMITER);
        if (rateLimiterAttrs != null) {
            String limitType = strAttr(rateLimiterAttrs, "limitType");
            String headerName = strAttr(rateLimiterAttrs, "headerName");
            StringBuilder rateLine = new StringBuilder("- **限流策略**: `")
                    .append(rateLimiterAttrs.get("time")).append(" ").append(strAttr(rateLimiterAttrs, "timeUnit"))
                    .append("` 内最多允许 `").append(rateLimiterAttrs.get("count"))
                    .append("` 次 (维度: `").append(limitType).append("`");
            if ("HEADER".equalsIgnoreCase(limitType) && StringUtils.hasText(headerName)) {
                rateLine.append(", 请求头: `").append(headerName.trim()).append("`");
            }
            rateLine.append(")");
            notes.add(rateLine.toString());
        }

        Map<String, Object> apiSignAttrs = readAnnotationAttributes(handlerMethod, WEB_API_SIGN);
        if (apiSignAttrs != null) {
            boolean verifyReq = Boolean.TRUE.equals(apiSignAttrs.get("verifyRequest"));
            boolean signResp = Boolean.TRUE.equals(apiSignAttrs.get("signResponse"));
            StringBuilder line = new StringBuilder("- **接口加签**: 入站验签=`").append(verifyReq)
                    .append("`, 出站加签=`").append(signResp)
                    .append("`, 算法=`").append(strAttr(apiSignAttrs, "algorithm")).append("`");
            Object expireSeconds = apiSignAttrs.get("expireSeconds");
            if (expireSeconds instanceof Number num && num.longValue() > 0) {
                line.append(", 防重放窗口=`").append(num.longValue()).append("s`");
            }
            String scopes = arrayAttr(apiSignAttrs, "scopes");
            if (StringUtils.hasText(scopes)) {
                String scopeMode = strAttr(apiSignAttrs, "scopeMode");
                line.append(", Scope");
                if (StringUtils.hasText(scopeMode)) {
                    line.append("(").append(scopeMode).append(")");
                }
                line.append("=`").append(scopes).append("`");
            }
            notes.add(line.toString());

            if (verifyReq) {
                injectApiSignHeaders(operation);
            }
        }

        Map<String, Object> ipAttrs = readAnnotationAttributes(handlerMethod, WEB_IP_ACCESS_CONTROL);
        if (ipAttrs != null) {
            String rules = arrayAttr(ipAttrs, "rules");
            notes.add(StringUtils.hasText(rules)
                    ? "- **IP 访问控制**: `" + strAttr(ipAttrs, "mode") + "` (`" + rules + "`)"
                    : "- **IP 访问控制**: `" + strAttr(ipAttrs, "mode") + "`");
        }

        Map<String, Object> versionAttrs = readAnnotationAttributes(handlerMethod, WEB_API_VERSION);
        if (versionAttrs != null) {
            String value = strAttr(versionAttrs, "value");
            int number = versionAttrs.get("number") instanceof Number n ? n.intValue() : 0;
            String effectiveVersion = (number > 0 && "1".equals(value)) ? String.valueOf(number) : value;
            notes.add("- **API 版本**: `v" + effectiveVersion + "`");
        }
    }

    private void injectApiSignHeaders(Operation operation) {
        String appIdHeader = resolveSignHeader("X-App-Id",
                "ateng.boot.web.sign.header-app-id", "ateng.boot.web.sign.app-id-header",
                "ateng.boot.web.sign.headerAppId", "ateng.boot.web.sign.appIdHeader");
        String timestampHeader = resolveSignHeader("X-Timestamp",
                "ateng.boot.web.sign.header-timestamp", "ateng.boot.web.sign.timestamp-header",
                "ateng.boot.web.sign.headerTimestamp", "ateng.boot.web.sign.timestampHeader");
        String nonceHeader = resolveSignHeader("X-Nonce",
                "ateng.boot.web.sign.header-nonce", "ateng.boot.web.sign.nonce-header",
                "ateng.boot.web.sign.headerNonce", "ateng.boot.web.sign.nonceHeader");
        String signatureHeader = resolveSignHeader("X-Signature",
                "ateng.boot.web.sign.header-signature", "ateng.boot.web.sign.signature-header",
                "ateng.boot.web.sign.headerSignature", "ateng.boot.web.sign.signatureHeader");
        Boolean allowDefaultFallback = resolveBooleanProperty(
                "ateng.boot.web.sign.allow-default-fallback", "ateng.boot.web.sign.allowDefaultFallback");
        boolean appIdRequired = Boolean.FALSE.equals(allowDefaultFallback);

        GlobalHeaderCustomizer.addHeaderIfNotPresent(
                operation, appIdHeader, "API 签名应用标识 App ID", appIdRequired, null, null);
        GlobalHeaderCustomizer.addHeaderIfNotPresent(
                operation, timestampHeader, "请求毫秒/秒级时间戳（防重放）", true, null, null);
        GlobalHeaderCustomizer.addHeaderIfNotPresent(
                operation, nonceHeader, "单次请求唯一随机串（防重放）", true, null, null);
        GlobalHeaderCustomizer.addHeaderIfNotPresent(
                operation, signatureHeader, "请求体与规范化参数数字签名", true, null, null);
    }

    private String resolveSignHeader(String defaultValue, String... propertyKeys) {
        if (environment == null || propertyKeys == null) {
            return defaultValue;
        }
        for (String key : propertyKeys) {
            String value = environment.getProperty(key);
            if (StringUtils.hasText(value)) {
                return value.trim();
            }
        }
        return defaultValue;
    }

    private Boolean resolveBooleanProperty(String... propertyKeys) {
        if (environment == null || propertyKeys == null) {
            return null;
        }
        for (String key : propertyKeys) {
            Boolean value = environment.getProperty(key, Boolean.class);
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private void appendGovernanceNotes(Operation operation, List<String> notes) {
        String existingDesc = operation.getDescription();
        if (existingDesc != null && existingDesc.contains(GOVERNANCE_TITLE)) {
            return;
        }
        String block = GOVERNANCE_TITLE + "\n" + String.join("\n", notes);
        if (StringUtils.hasText(existingDesc)) {
            operation.setDescription(existingDesc.trim() + "\n\n" + block);
        } else {
            operation.setDescription(block);
        }
    }

    private Map<String, Object> readAnnotationAttributes(HandlerMethod handlerMethod, String className) {
        Annotation ann = findAnnotationOnElement(handlerMethod.getMethod(), className);
        if (ann == null) {
            ann = findAnnotationOnElement(handlerMethod.getBeanType(), className);
        }
        return ann != null ? AnnotationUtils.getAnnotationAttributes(ann) : null;
    }

    private Annotation findAnnotationOnElement(AnnotatedElement element, String className) {
        if (element == null) {
            return null;
        }
        Class<? extends Annotation> annClass = resolveAnnotationClass(className);
        return annClass != null ? AnnotatedElementUtils.findMergedAnnotation(element, annClass) : null;
    }

    @SuppressWarnings("unchecked")
    private Class<? extends Annotation> resolveAnnotationClass(String className) {
        Optional<Class<? extends Annotation>> cached = annotationClassCache.computeIfAbsent(className, key -> {
            ClassLoader classLoader = ClassUtils.getDefaultClassLoader();
            if (classLoader == null) {
                classLoader = getClass().getClassLoader();
            }
            if (!ClassUtils.isPresent(key, classLoader)) {
                return Optional.empty();
            }
            try {
                Class<?> resolved = ClassUtils.forName(key, classLoader);
                if (resolved.isAnnotation()) {
                    return Optional.of((Class<? extends Annotation>) resolved);
                }
            } catch (ClassNotFoundException | LinkageError ex) {
                log.debug("Optional governance annotation [{}] could not be loaded: {}", key, ex.getMessage());
            }
            return Optional.empty();
        });
        return cached.orElse(null);
    }

    private static String strAttr(Map<String, Object> attrs, String key) {
        Object val = attrs.get(key);
        return val != null ? String.valueOf(val) : "";
    }

    private static String arrayAttr(Map<String, Object> attrs, String key) {
        Object val = attrs.get(key);
        if (val instanceof String[] arr && arr.length > 0) {
            return Arrays.toString(arr);
        }
        return "";
    }
}
