package io.github.atengk.boot.web.ratelimit.aspect;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.DigestUtil;
import io.github.atengk.boot.web.ratelimit.annotation.LimitType;
import io.github.atengk.boot.web.ratelimit.annotation.RateLimiter;
import io.github.atengk.boot.web.ratelimit.properties.RateLimiterProperties;
import io.github.atengk.boot.web.ratelimit.store.InMemoryRateLimiterStore;
import io.github.atengk.boot.web.ratelimit.store.RateLimiterStore;
import io.github.atengk.boot.web.util.IpUtil;
import io.github.atengk.boot.web.util.ServletUtil;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.core.DefaultParameterNameDiscoverer;
import org.springframework.core.Ordered;
import org.springframework.core.ParameterNameDiscoverer;
import org.springframework.expression.Expression;
import org.springframework.expression.ExpressionParser;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.expression.spel.support.StandardEvaluationContext;
import org.springframework.util.StringUtils;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Enumeration;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

/**
 * 接口限流防刷 AOP 切面
 * 解析 @RateLimiter 注解，支持 DEFAULT、IP、USER 及 SpEL 业务键复合限流，触发阈值时回写 Retry-After 标头并抛出受控异常
 *
 * @author Ateng
 * @since 2026-10-16
 */
@Aspect
public class RateLimiterAspect implements Ordered, DisposableBean {

    /**
     * 切面优先级：置于 IP 访问控制之后，防重幂等与签名之前
     */
    public static final int ORDER = Ordered.HIGHEST_PRECEDENCE + 200;

    public static final String HEADER_RATE_LIMIT = "X-RateLimit-Limit";
    public static final String HEADER_RATE_LIMIT_REMAINING = "X-RateLimit-Remaining";
    public static final String HEADER_RETRY_AFTER = "Retry-After";

    private static final Logger log = LoggerFactory.getLogger(RateLimiterAspect.class);
    private static final String DEFAULT_ANNOTATION_PREFIX = "rate_limit:";

    private final RateLimiterStore rateLimiterStore;
    private final RateLimiterProperties properties;
    private final AtomicReference<RateLimiterStore> fallbackStoreRef = new AtomicReference<>();
    private final ExpressionParser expressionParser = new SpelExpressionParser();
    private final ParameterNameDiscoverer parameterNameDiscoverer = new DefaultParameterNameDiscoverer();
    private final Map<String, Expression> expressionCache = new ConcurrentHashMap<>();

    public RateLimiterAspect(RateLimiterStore rateLimiterStore) {
        this(rateLimiterStore, new RateLimiterProperties());
    }

    public RateLimiterAspect(RateLimiterStore rateLimiterStore, RateLimiterProperties properties) {
        this.rateLimiterStore = Objects.requireNonNull(rateLimiterStore, "RateLimiterStore must not be null");
        this.properties = properties != null ? properties : new RateLimiterProperties();
    }

    private RateLimiterStore getFallbackStore() {
        RateLimiterStore existing = fallbackStoreRef.get();
        if (existing != null) {
            return existing;
        }
        RateLimiterStore created = new InMemoryRateLimiterStore();
        if (fallbackStoreRef.compareAndSet(null, created)) {
            return created;
        }
        return fallbackStoreRef.get();
    }

    @Override
    public void destroy() throws Exception {
        RateLimiterStore fallbackStore = fallbackStoreRef.getAndSet(null);
        if (fallbackStore instanceof DisposableBean disposable) {
            disposable.destroy();
        }
    }

    @Override
    public int getOrder() {
        return ORDER;
    }

    @Around("@annotation(rateLimiter)")
    public Object around(ProceedingJoinPoint joinPoint, RateLimiter rateLimiter) throws Throwable {
        String fullKey = resolveFullKey(joinPoint, rateLimiter);

        // 1. 尝试原子获取令牌许可（支持底层驱动故障时的 failOpen 降级）
        RateLimiterStore activeStore = rateLimiterStore;
        boolean acquired;
        try {
            acquired = activeStore.tryAcquire(
                    fullKey,
                    rateLimiter.count(),
                    rateLimiter.time(),
                    rateLimiter.timeUnit()
            );
        } catch (Exception ex) {
            if (properties.isFailOpen()) {
                log.warn("RateLimiter store execution failed, falling back to in-memory store due to failOpen=true, key: {}", fullKey, ex);
                activeStore = getFallbackStore();
                acquired = activeStore.tryAcquire(
                        fullKey,
                        rateLimiter.count(),
                        rateLimiter.time(),
                        rateLimiter.timeUnit()
                );
            } else {
                throw ex;
            }
        }

        // 2. 注入标准限流响应头（X-RateLimit-Limit / X-RateLimit-Remaining，超限时同步回写 Retry-After）
        HttpServletResponse response = ServletUtil.getResponse();
        if (response != null) {
            writeRateLimitHeaders(response, activeStore, fullKey, rateLimiter, acquired);
        }

        if (!acquired) {
            // 3. 记录日志并抛出受控业务异常
            String message = StringUtils.hasText(rateLimiter.message())
                    ? rateLimiter.message()
                    : CommonResultCode.TOO_MANY_REQUESTS.getMsg();
            log.warn("RateLimiter blocked request on key [{}] (limit={}/{}{})",
                    fullKey, rateLimiter.count(), rateLimiter.time(), rateLimiter.timeUnit());
            throw new BusinessException(CommonResultCode.TOO_MANY_REQUESTS.getCode(), message);
        }

        // 4. 放行执行业务方法
        return joinPoint.proceed();
    }

    private void writeRateLimitHeaders(HttpServletResponse response,
                                       RateLimiterStore activeStore,
                                       String fullKey,
                                       RateLimiter rateLimiter,
                                       boolean acquired) {
        if (!acquired) {
            long retryAfterSeconds = Math.max(1, rateLimiter.timeUnit().toSeconds(rateLimiter.time()));
            response.setHeader(HEADER_RETRY_AFTER, String.valueOf(retryAfterSeconds));
        }
        if (!properties.isIncludeHeaders() || rateLimiter.count() <= 0 || rateLimiter.time() <= 0) {
            return;
        }
        response.setHeader(HEADER_RATE_LIMIT, String.valueOf(rateLimiter.count()));
        if (!acquired) {
            response.setHeader(HEADER_RATE_LIMIT_REMAINING, "0");
            return;
        }
        try {
            long remaining = activeStore.getAvailablePermits(
                    fullKey, rateLimiter.count(), rateLimiter.time(), rateLimiter.timeUnit());
            response.setHeader(HEADER_RATE_LIMIT_REMAINING, String.valueOf(remaining));
        } catch (Exception ex) {
            log.warn("RateLimiter failed to query remaining permits for response header, key: {}", fullKey, ex);
        }
    }

    /**
     * 解析生成完整限流键
     */
    private String resolveFullKey(ProceedingJoinPoint joinPoint, RateLimiter rateLimiter) {
        StringBuilder sb = new StringBuilder();
        String prefix = resolvePrefix(rateLimiter);
        if (StringUtils.hasText(prefix)) {
            sb.append(prefix);
        }

        // 1. 维度键解析
        LimitType limitType = rateLimiter.limitType() != null ? rateLimiter.limitType() : LimitType.DEFAULT;
        sb.append(limitType.name().toLowerCase()).append(":");

        switch (limitType) {
            case IP -> {
                String ip = IpUtil.getClientIp();
                sb.append(StringUtils.hasText(ip) ? ip : "unknown_ip");
            }
            case USER -> {
                String userId = UserContextHolder.get();
                sb.append(StringUtils.hasText(userId) ? userId : "anonymous_user");
            }
            case TENANT -> {
                String tenantId = TenantContextHolder.getTenantId();
                sb.append(StringUtils.hasText(tenantId) ? tenantId : "default");
            }
            case HEADER -> sb.append(resolveHeaderLimitKey(rateLimiter));
            case DEFAULT -> {
                var request = ServletUtil.getRequest();
                if (request != null && StringUtils.hasText(request.getRequestURI())) {
                    sb.append(request.getRequestURI());
                } else {
                    MethodSignature signature = (MethodSignature) joinPoint.getSignature();
                    sb.append(signature.getDeclaringTypeName()).append(".").append(signature.getName());
                }
            }
        }

        // 2. SpEL 业务键复合拼接
        if (StringUtils.hasText(rateLimiter.key())) {
            String spelValue = evaluateSpelKey(joinPoint, rateLimiter.key());
            sb.append(":").append(spelValue);
        }

        return sb.toString();
    }

    /**
     * 解析限流键前缀：注解显式覆盖（非默认值）优先，否则采用全局配置前缀
     */
    private String resolvePrefix(RateLimiter rateLimiter) {
        String annotationPrefix = rateLimiter.prefix();
        if (!DEFAULT_ANNOTATION_PREFIX.equals(annotationPrefix)) {
            return annotationPrefix;
        }
        if (properties != null && StringUtils.hasText(properties.getKeyPrefix())) {
            return properties.getKeyPrefix();
        }
        return DEFAULT_ANNOTATION_PREFIX;
    }

    /**
     * 基于 SpEL 表达式计算业务键
     */
    private String evaluateSpelKey(ProceedingJoinPoint joinPoint, String spelExpression) {
        MethodSignature signature = (MethodSignature) joinPoint.getSignature();
        Method method = signature.getMethod();
        Object[] args = joinPoint.getArgs();
        String[] paramNames = parameterNameDiscoverer.getParameterNames(method);

        StandardEvaluationContext context = new StandardEvaluationContext();
        boolean hasHeadersParam = false;
        if (paramNames != null && paramNames.length > 0) {
            for (int i = 0; i < paramNames.length; i++) {
                if ("headers".equals(paramNames[i])) {
                    hasHeadersParam = true;
                }
                context.setVariable(paramNames[i], args[i]);
            }
        }
        context.registerFunction("header", RESOLVE_SPEL_HEADER_METHOD);
        if (!hasHeadersParam) {
            context.setVariable("headers", buildReadOnlyHeadersMap());
        }

        try {
            Expression expression = expressionCache.computeIfAbsent(spelExpression, expressionParser::parseExpression);
            Object value = expression.getValue(context);
            if (value == null) {
                throw new BusinessException(CommonResultCode.BAD_REQUEST.getCode(), "限流键表达式计算结果为空: " + spelExpression);
            }
            return value.toString();
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST.getCode(), "解析限流键 SpEL 表达式失败: " + spelExpression, e);
        }
    }

    private static final int HEADER_VALUE_MAX_LENGTH = 64;
    private static final Pattern HEADER_UNSAFE_CHAR_PATTERN = Pattern.compile("[\\s\\p{Cntrl}:]+");
    private static final Method RESOLVE_SPEL_HEADER_METHOD = lookupResolveSpelHeaderMethod();

    private static Method lookupResolveSpelHeaderMethod() {
        try {
            return RateLimiterAspect.class.getDeclaredMethod("resolveSpelHeader", String.class);
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException("RateLimiterAspect#resolveSpelHeader(String) method not found", e);
        }
    }

    /**
     * SpEL 上下文内置 {@code #header(name)} 函数实现，读取当前请求中指定名称的请求头值
     *
     * @param headerName 请求头名称
     * @return 请求头值，不存在或无请求上下文时返回 null
     */
    public static String resolveSpelHeader(String headerName) {
        if (!StringUtils.hasText(headerName)) {
            return null;
        }
        return ServletUtil.getHeader(headerName.trim());
    }

    /**
     * 构造大小写不敏感的只读请求头视图，用于 SpEL {@code #headers['...']} 变量访问
     */
    private static Map<String, String> buildReadOnlyHeadersMap() {
        HttpServletRequest request = ServletUtil.getRequest();
        if (request == null) {
            return Collections.emptyMap();
        }
        Enumeration<String> names = request.getHeaderNames();
        if (names == null) {
            return Collections.emptyMap();
        }
        Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        while (names.hasMoreElements()) {
            String name = names.nextElement();
            if (StringUtils.hasText(name)) {
                headers.putIfAbsent(name, request.getHeader(name));
            }
        }
        return Collections.unmodifiableMap(headers);
    }

    /**
     * 解析 HEADER 维度限流键，包含头名称小写归一化、缺失按 IP 兜底、特殊字符清洗与超长头值 SHA-256 折叠
     */
    private String resolveHeaderLimitKey(RateLimiter rateLimiter) {
        String headerName = rateLimiter.headerName();
        if (!StringUtils.hasText(headerName)) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "LimitType.HEADER 限流必须指定非空的 headerName 属性");
        }
        String normalizedName = headerName.trim();
        String lowerHeaderName = normalizedName.toLowerCase(Locale.ROOT);
        String rawValue = ServletUtil.getHeader(normalizedName);
        if (!StringUtils.hasText(rawValue)) {
            String ip = IpUtil.getClientIp();
            return lowerHeaderName + ":" + (StringUtils.hasText(ip) ? "anonymous_ip:" + ip : "anonymous_header");
        }
        String trimmedValue = rawValue.trim();
        if (trimmedValue.length() > HEADER_VALUE_MAX_LENGTH) {
            return lowerHeaderName + ":sha256:" + DigestUtil.sha256Hex(trimmedValue);
        }
        String sanitized = HEADER_UNSAFE_CHAR_PATTERN.matcher(trimmedValue).replaceAll("_");
        return lowerHeaderName + ":" + sanitized;
    }
}
