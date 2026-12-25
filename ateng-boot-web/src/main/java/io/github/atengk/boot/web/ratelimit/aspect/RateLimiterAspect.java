package io.github.atengk.boot.web.ratelimit.aspect;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.DigestUtil;
import io.github.atengk.boot.core.util.SpelUtil;
import io.github.atengk.boot.web.ratelimit.annotation.LimitType;
import io.github.atengk.boot.web.ratelimit.annotation.RateLimiter;
import io.github.atengk.boot.web.ratelimit.annotation.RateLimiters;
import io.github.atengk.boot.web.ratelimit.properties.RateLimiterProperties;
import io.github.atengk.boot.web.ratelimit.store.InMemoryRateLimiterStore;
import io.github.atengk.boot.web.ratelimit.store.RateLimitResult;
import io.github.atengk.boot.web.ratelimit.store.RateLimiterStore;
import io.github.atengk.boot.web.util.IpUtil;
import io.github.atengk.boot.web.util.ServletUtil;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Pointcut;
import org.aspectj.lang.reflect.MethodSignature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.DefaultParameterNameDiscoverer;
import org.springframework.core.Ordered;
import org.springframework.core.ParameterNameDiscoverer;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.HandlerMapping;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

/**
 * 接口限流防刷 AOP 切面
 * <p>
 * 核心加固：
 * 1. 全量迁移至 Core 安全只读沙箱 {@link SpelUtil}，并屏蔽 {@code Authorization}/{@code Cookie} 等敏感凭据头；
 * 2. 所有维度默认纳入 {@code HTTP Method + 路由模板}（{@code BEST_MATCHING_PATTERN}）彻底阻断路径参数绕过与全站串桶，
 *    支持 {@code globalScope=true} 显式切换全站共享桶，匿名用户/租户按客户端真实 IP 隔离防互杀；
 * 3. 原生支持 {@link RateLimiters}（{@code @Repeatable}）多维组合限流与类级标注，按最紧剩余配额回写响应头；
 * 4. 依托 1-RTT {@link RateLimitResult} 同步回写精确 {@code X-RateLimit-Remaining} 与 {@code Retry-After}，
 *    可选物理 HTTP 429 状态码并完整保留 {@link CommonResultCode#TOO_MANY_REQUESTS} i18n 消息键。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-16
 */
@Aspect
public class RateLimiterAspect implements Ordered, DisposableBean {

    /**
     * 切面优先级：置于 IP 访问控制(+100) 与 API 签名(+150) 之后，防重幂等(+300) 之前
     */
    public static final int ORDER = Ordered.HIGHEST_PRECEDENCE + 200;

    public static final String HEADER_RATE_LIMIT = "X-RateLimit-Limit";
    public static final String HEADER_RATE_LIMIT_REMAINING = "X-RateLimit-Remaining";
    public static final String HEADER_RETRY_AFTER = "Retry-After";

    private static final Logger log = LoggerFactory.getLogger(RateLimiterAspect.class);
    private static final String DEFAULT_ANNOTATION_PREFIX = "rate_limit:";
    private static final int HEADER_VALUE_MAX_LENGTH = 64;
    private static final Pattern HEADER_UNSAFE_CHAR_PATTERN = Pattern.compile("[\\s\\p{Cntrl}:]+");
    private static final Set<String> SENSITIVE_SPEL_HEADERS = Set.of(
            "authorization", "proxy-authorization", "cookie", "set-cookie"
    );
    private static final ParameterNameDiscoverer PARAMETER_NAME_DISCOVERER = new DefaultParameterNameDiscoverer();
    private static final Method RESOLVE_SPEL_HEADER_METHOD = lookupResolveSpelHeaderMethod();

    private final RateLimiterStore rateLimiterStore;
    private final RateLimiterProperties properties;
    private final Executor cleanupExecutor;
    private final AtomicReference<RateLimiterStore> fallbackStoreRef = new AtomicReference<>();

    public RateLimiterAspect(RateLimiterStore rateLimiterStore) {
        this(rateLimiterStore, new RateLimiterProperties(), null);
    }

    public RateLimiterAspect(RateLimiterStore rateLimiterStore, RateLimiterProperties properties) {
        this(rateLimiterStore, properties, null);
    }

    public RateLimiterAspect(RateLimiterStore rateLimiterStore,
                             RateLimiterProperties properties,
                             ObjectProvider<Executor> taskExecutorProvider) {
        this.rateLimiterStore = Objects.requireNonNull(rateLimiterStore, "RateLimiterStore must not be null");
        this.properties = properties != null ? properties : new RateLimiterProperties();
        this.cleanupExecutor = taskExecutorProvider != null ? taskExecutorProvider.getIfAvailable() : null;
    }

    private RateLimiterStore getFallbackStore() {
        RateLimiterStore existing = fallbackStoreRef.get();
        if (existing != null) {
            return existing;
        }
        RateLimiterProperties.InMemory inMem = properties.getInMemory() != null
                ? properties.getInMemory()
                : new RateLimiterProperties.InMemory();
        RateLimiterStore created = new InMemoryRateLimiterStore(
                inMem.getMaxCapacity(),
                inMem.getCleanInterval(),
                cleanupExecutor
        );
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

    @Pointcut("@annotation(io.github.atengk.boot.web.ratelimit.annotation.RateLimiter) "
            + "|| @annotation(io.github.atengk.boot.web.ratelimit.annotation.RateLimiters) "
            + "|| @within(io.github.atengk.boot.web.ratelimit.annotation.RateLimiter) "
            + "|| @within(io.github.atengk.boot.web.ratelimit.annotation.RateLimiters)")
    public void rateLimiterPointcut() {
    }

    @Around("rateLimiterPointcut()")
    public Object aroundPointcut(ProceedingJoinPoint joinPoint) throws Throwable {
        List<RateLimiter> limiters = resolveAnnotations(joinPoint);
        if (limiters.isEmpty()) {
            return joinPoint.proceed();
        }
        return executeLimiters(joinPoint, limiters);
    }

    /**
     * 环绕执行单条限流规则（保留双参公共方法签名为直接单测与显式织入提供完全向后兼容）
     *
     * @param joinPoint   切入连接点
     * @param rateLimiter 生效的限流注解
     * @return 目标方法返回值
     * @throws Throwable 业务异常或限流拦截异常
     */
    public Object around(ProceedingJoinPoint joinPoint, RateLimiter rateLimiter) throws Throwable {
        if (rateLimiter == null) {
            return joinPoint.proceed();
        }
        return executeLimiters(joinPoint, Collections.singletonList(rateLimiter));
    }

    private Object executeLimiters(ProceedingJoinPoint joinPoint, List<RateLimiter> limiters) throws Throwable {
        HttpServletResponse response = ServletUtil.getResponse();

        // 1. 预解析全部规则键；多规则 @RateLimiters 若产生同维度重复基础键（如短窗口+长窗口叠加），自动追加规则窗口指纹避免共用同一令牌桶相互覆盖
        List<String> resolvedKeys = new ArrayList<>(limiters.size());
        Map<String, Integer> keyFrequency = new LinkedHashMap<>(limiters.size());
        for (RateLimiter rateLimiter : limiters) {
            String baseKey = resolveFullKey(joinPoint, rateLimiter);
            resolvedKeys.add(baseKey);
            keyFrequency.merge(baseKey, 1, Integer::sum);
        }

        // 2. 依次按声明顺序 Fail-Fast 校验全部限流规则，记录最紧（remaining 最小）的规则作为标准配额响应头
        long tightestLimit = -1L;
        long tightestRemaining = Long.MAX_VALUE;
        boolean hasKnownRemaining = false;

        for (int i = 0; i < limiters.size(); i++) {
            RateLimiter rateLimiter = limiters.get(i);
            String baseKey = resolvedKeys.get(i);
            String fullKey = keyFrequency.getOrDefault(baseKey, 0) > 1
                    ? baseKey + ":rule" + i + "_" + rateLimiter.count() + "_" + rateLimiter.time() + rateLimiter.timeUnit().name()
                    : baseKey;
            AcquireOutcome outcome = acquireWithFailover(fullKey, rateLimiter);
            RateLimitResult result = outcome.result();

            if (!result.acquired()) {
                if (response != null && !response.isCommitted()) {
                    response.setHeader(HEADER_RETRY_AFTER, String.valueOf(result.retryAfterSeconds()));
                    if (properties.isIncludeHeaders() && rateLimiter.count() > 0 && rateLimiter.time() > 0) {
                        response.setHeader(HEADER_RATE_LIMIT, String.valueOf(rateLimiter.count()));
                        response.setHeader(HEADER_RATE_LIMIT_REMAINING, "0");
                    }
                    if (properties.isUseHttpStatus()) {
                        response.setStatus(CommonResultCode.TOO_MANY_REQUESTS.getCode());
                    }
                }
                log.warn("RateLimiter blocked request on key [{}] (limit={}/{}{})",
                        sanitizeLogValue(fullKey), rateLimiter.count(), rateLimiter.time(), rateLimiter.timeUnit());
                if (StringUtils.hasText(rateLimiter.message())) {
                    throw new BusinessException(CommonResultCode.TOO_MANY_REQUESTS.getCode(), rateLimiter.message());
                }
                // 保留 CommonResultCode 国际化 messageKey
                throw new BusinessException(CommonResultCode.TOO_MANY_REQUESTS);
            }

            if (properties.isIncludeHeaders() && rateLimiter.count() > 0 && rateLimiter.time() > 0) {
                long remaining = result.remaining();
                if (remaining < 0L) {
                    // 兼容仅实现旧 tryAcquire 的自定义/Mock RateLimiterStore
                    remaining = queryRemainingSafely(outcome.activeStore(), fullKey, rateLimiter);
                }
                if (remaining >= 0L) {
                    if (!hasKnownRemaining || remaining < tightestRemaining) {
                        tightestLimit = rateLimiter.count();
                        tightestRemaining = remaining;
                        hasKnownRemaining = true;
                    }
                } else if (tightestLimit < 0L) {
                    tightestLimit = rateLimiter.count();
                }
            }
        }

        if (response != null && !response.isCommitted() && properties.isIncludeHeaders() && tightestLimit > 0L) {
            response.setHeader(HEADER_RATE_LIMIT, String.valueOf(tightestLimit));
            if (hasKnownRemaining) {
                response.setHeader(HEADER_RATE_LIMIT_REMAINING, String.valueOf(tightestRemaining));
            }
        }

        return joinPoint.proceed();
    }

    private AcquireOutcome acquireWithFailover(String fullKey, RateLimiter rateLimiter) {
        RateLimiterStore activeStore = rateLimiterStore;
        try {
            RateLimitResult result = invokeStore(activeStore, fullKey, rateLimiter);
            return new AcquireOutcome(activeStore, result);
        } catch (Exception ex) {
            if (properties.isFailOpen()) {
                log.warn("RateLimiter store execution failed, falling back to in-memory store due to failOpen=true, key: {}",
                        sanitizeLogValue(fullKey), ex);
                activeStore = getFallbackStore();
                RateLimitResult result = invokeStore(activeStore, fullKey, rateLimiter);
                return new AcquireOutcome(activeStore, result);
            }
            throw ex;
        }
    }

    private static RateLimitResult invokeStore(RateLimiterStore store, String fullKey, RateLimiter rateLimiter) {
        if (store.supportsAtomicResult()) {
            RateLimitResult result = store.tryAcquireWithResult(
                    fullKey, rateLimiter.count(), rateLimiter.time(), rateLimiter.timeUnit());
            if (result != null) {
                return result;
            }
        }
        boolean acquired = store.tryAcquire(
                fullKey, rateLimiter.count(), rateLimiter.time(), rateLimiter.timeUnit());
        long fallbackRetryMs = acquired
                ? 0L
                : Math.max(1000L, rateLimiter.timeUnit().toMillis(rateLimiter.time()));
        return new RateLimitResult(acquired, acquired ? -1L : 0L, fallbackRetryMs);
    }

    private static long queryRemainingSafely(RateLimiterStore activeStore, String fullKey, RateLimiter rateLimiter) {
        try {
            return activeStore.getAvailablePermits(
                    fullKey, rateLimiter.count(), rateLimiter.time(), rateLimiter.timeUnit());
        } catch (Exception ex) {
            log.warn("RateLimiter failed to query remaining permits for response header, key: {}",
                    sanitizeLogValue(fullKey), ex);
            return -1L;
        }
    }

    private List<RateLimiter> resolveAnnotations(ProceedingJoinPoint joinPoint) {
        MethodSignature signature = (MethodSignature) joinPoint.getSignature();
        Method method = signature.getMethod();
        Class<?> targetClass = joinPoint.getTarget() != null ? joinPoint.getTarget().getClass() : signature.getDeclaringType();
        Method specificMethod = AopUtils.getMostSpecificMethod(method, targetClass);

        Set<RateLimiter> methodLimiters = AnnotatedElementUtils.getMergedRepeatableAnnotations(
                specificMethod, RateLimiter.class, RateLimiters.class);
        if (!methodLimiters.isEmpty()) {
            return new ArrayList<>(methodLimiters);
        }
        if (!Objects.equals(specificMethod, method)) {
            Set<RateLimiter> declaredLimiters = AnnotatedElementUtils.getMergedRepeatableAnnotations(
                    method, RateLimiter.class, RateLimiters.class);
            if (!declaredLimiters.isEmpty()) {
                return new ArrayList<>(declaredLimiters);
            }
        }
        if (targetClass != null) {
            Set<RateLimiter> classLimiters = AnnotatedElementUtils.getMergedRepeatableAnnotations(
                    targetClass, RateLimiter.class, RateLimiters.class);
            if (!classLimiters.isEmpty()) {
                return new ArrayList<>(classLimiters);
            }
        }
        return Collections.emptyList();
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

        // 1. 维度键与路由隔离作用域解析
        LimitType limitType = rateLimiter.limitType() != null ? rateLimiter.limitType() : LimitType.DEFAULT;
        sb.append(limitType.name().toLowerCase(Locale.ROOT)).append(':');

        String routeScope = resolveRouteScope(joinPoint);
        boolean hasSpelKey = StringUtils.hasText(rateLimiter.key());
        if (limitType == LimitType.DEFAULT) {
            // 当显式声明 globalScope=true 且提供业务 SpEL key 时省略路由作用域，支持多接口共享全局配额桶
            if (!rateLimiter.globalScope() || !hasSpelKey) {
                sb.append(routeScope);
            }
        } else {
            if (!rateLimiter.globalScope()) {
                sb.append(routeScope).append(':');
            }
            switch (limitType) {
                case IP -> {
                    String ip = IpUtil.getClientIp();
                    sb.append(StringUtils.hasText(ip) ? ip : "unknown_ip");
                }
                case USER -> {
                    String userId = UserContextHolder.get();
                    if (StringUtils.hasText(userId)) {
                        sb.append(sanitizeKeySegment(userId.trim()));
                    } else {
                        String ip = IpUtil.getClientIp();
                        sb.append(StringUtils.hasText(ip) ? ("anonymous_ip:" + ip) : "anonymous_user");
                    }
                }
                case TENANT -> {
                    String tenantId = TenantContextHolder.getTenantId();
                    if (StringUtils.hasText(tenantId)) {
                        sb.append(sanitizeKeySegment(tenantId.trim()));
                    } else {
                        String ip = IpUtil.getClientIp();
                        sb.append(StringUtils.hasText(ip) ? ("anonymous_ip:" + ip) : "default");
                    }
                }
                case HEADER -> sb.append(resolveHeaderLimitKey(rateLimiter));
                default -> sb.append(routeScope);
            }
        }

        // 2. SpEL 业务键复合拼接（严格清洗键值段防冒号/控制符键注入）
        if (hasSpelKey) {
            String spelValue = evaluateSpelKey(joinPoint, rateLimiter.key());
            if (sb.length() > 0 && sb.charAt(sb.length() - 1) != ':') {
                sb.append(':');
            }
            sb.append(sanitizeKeySegment(spelValue));
        }

        return sb.toString();
    }

    /**
     * 解析稳定的接口路由作用域：优先 {@code HTTP Method + BEST_MATCHING_PATTERN}（彻底免疫路径参数绕过），
     * 非 MVC 直调场景回退规范化路径或方法签名
     */
    private static String resolveRouteScope(ProceedingJoinPoint joinPoint) {
        HttpServletRequest request = ServletUtil.getRequest();
        if (request != null) {
            String httpMethod = StringUtils.hasText(request.getMethod())
                    ? request.getMethod().toUpperCase(Locale.ROOT)
                    : "REQ";
            Object bestPattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
            if (bestPattern != null && StringUtils.hasText(bestPattern.toString())) {
                return httpMethod + ":" + bestPattern.toString().trim();
            }
            String normalizedPath = ServletUtil.resolveNormalizedPath(request);
            if (StringUtils.hasText(normalizedPath)) {
                return httpMethod + ":" + normalizedPath;
            }
        }
        MethodSignature signature = (MethodSignature) joinPoint.getSignature();
        return signature.getDeclaringTypeName() + "." + signature.getName();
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
     * 基于 Core 安全只读沙箱 {@link SpelUtil} 计算业务限流键，兼容 {@code #header('...')} 与脱敏只读 {@code #headers}
     */
    private String evaluateSpelKey(ProceedingJoinPoint joinPoint, String spelExpression) {
        MethodSignature signature = (MethodSignature) joinPoint.getSignature();
        Class<?> targetClass = joinPoint.getTarget() != null ? joinPoint.getTarget().getClass() : signature.getDeclaringType();
        Method method = AopUtils.getMostSpecificMethod(signature.getMethod(), targetClass);
        Object[] args = joinPoint.getArgs();

        Map<String, Object> extraVars = new LinkedHashMap<>(2);
        extraVars.put("header", RESOLVE_SPEL_HEADER_METHOD);

        // 仅当表达式显式引用 #headers 且方法本身未声明同名 headers 形参时懒构建过滤凭据后的只读请求头映射
        if (spelExpression.contains("#headers") && !hasParameterNamed(method, "headers")) {
            extraVars.put("headers", buildReadOnlyHeadersMap());
        }

        try {
            Object value = SpelUtil.evaluateMethod(null, method, args, extraVars, spelExpression, Object.class);
            if (value == null || value.toString().isBlank()) {
                throw new BusinessException(CommonResultCode.BAD_REQUEST.getCode(),
                        "限流键表达式计算结果为空: " + spelExpression);
            }
            return value.toString().trim();
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST.getCode(),
                    "解析限流键 SpEL 表达式失败: " + spelExpression, e);
        }
    }

    private static boolean hasParameterNamed(Method method, String name) {
        String[] paramNames = PARAMETER_NAME_DISCOVERER.getParameterNames(method);
        if (paramNames == null) {
            return false;
        }
        for (String paramName : paramNames) {
            if (name.equals(paramName)) {
                return true;
            }
        }
        return false;
    }

    private static Method lookupResolveSpelHeaderMethod() {
        try {
            return RateLimiterAspect.class.getDeclaredMethod("resolveSpelHeader", String.class);
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException("RateLimiterAspect#resolveSpelHeader(String) method not found", e);
        }
    }

    /**
     * SpEL 上下文内置 {@code #header(name)} 函数实现，读取当前请求中指定名称的非凭据请求头值
     *
     * @param headerName 请求头名称
     * @return 请求头值，不存在、属于禁止暴露的凭据头或无请求上下文时返回 null
     */
    public static String resolveSpelHeader(String headerName) {
        if (!StringUtils.hasText(headerName)) {
            return null;
        }
        String trimmed = headerName.trim();
        if (SENSITIVE_SPEL_HEADERS.contains(trimmed.toLowerCase(Locale.ROOT))) {
            return null;
        }
        return ServletUtil.getHeader(trimmed);
    }

    /**
     * 构造大小写不敏感且屏蔽敏感凭据头（Authorization/Cookie）的只读请求头视图，用于 SpEL {@code #headers['...']}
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
            if (StringUtils.hasText(name) && !SENSITIVE_SPEL_HEADERS.contains(name.trim().toLowerCase(Locale.ROOT))) {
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
        return lowerHeaderName + ":" + sanitizeKeySegment(rawValue.trim());
    }

    private static String sanitizeKeySegment(String raw) {
        if (raw.length() > HEADER_VALUE_MAX_LENGTH) {
            return "sha256:" + DigestUtil.sha256Hex(raw);
        }
        return HEADER_UNSAFE_CHAR_PATTERN.matcher(raw).replaceAll("_");
    }

    private static String sanitizeLogValue(String value) {
        return value == null ? "" : value.replace('\r', '_').replace('\n', '_');
    }

    private record AcquireOutcome(RateLimiterStore activeStore, RateLimitResult result) {
    }
}
