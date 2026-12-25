package io.github.atengk.boot.web.aspect;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.core.audit.OperateLogEvent;
import io.github.atengk.boot.core.audit.OperateLogModel;
import io.github.atengk.boot.core.audit.OperateTypeEnum;
import io.github.atengk.boot.core.context.AsyncContext;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.model.UserAgentInfo;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.core.util.SpelUtil;
import io.github.atengk.boot.core.util.UserAgentUtil;
import io.github.atengk.boot.web.annotation.OperateLog;
import io.github.atengk.boot.web.audit.DefaultOperateLogStorageProvider;
import io.github.atengk.boot.web.audit.OperateLogStorageProvider;
import io.github.atengk.boot.web.audit.OperateLogUrlContext;
import io.github.atengk.boot.web.audit.OperateLogUrlCustomizer;
import io.github.atengk.boot.web.audit.OperateLogUrlStrategy;
import io.github.atengk.boot.web.properties.WebProperties;
import io.github.atengk.boot.web.trace.TraceUtil;
import io.github.atengk.boot.web.util.IpUtil;
import io.github.atengk.boot.web.util.ServletUtil;
import jakarta.servlet.http.HttpServletRequest;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Pointcut;
import org.aspectj.lang.reflect.MethodSignature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.annotation.AnnotationAwareOrderComparator;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.HandlerMapping;

import java.lang.reflect.Method;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 结构化业务操作审计切面
 * 自动拦截标注了 {@link OperateLog} 的 Controller 方法，提取上下文信息、耗时、出入参脱敏并异步持久化
 *
 * @author Ateng
 * @since 2026-10-18
 */
@Aspect
public class OperateLogAspect implements Ordered {

    /**
     * 切面优先级：置于验签之后，Web 访问日志之前
     */
    public static final int ORDER = Ordered.HIGHEST_PRECEDENCE + 500;

    private static final Logger log = LoggerFactory.getLogger(OperateLogAspect.class);
    private static final Pattern INLINE_SPEL_PATTERN = Pattern.compile("#\\{([^}]+)}");

    private final OperateLogStorageProvider storageProvider;
    private final ObjectProvider<Executor> taskExecutorProvider;
    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher eventPublisher;
    private final WebProperties webProperties;
    private final List<OperateLogUrlCustomizer> urlCustomizers;

    public OperateLogAspect(OperateLogStorageProvider storageProvider,
                            ObjectProvider<Executor> taskExecutorProvider,
                            ObjectMapper objectMapper,
                            ApplicationEventPublisher eventPublisher,
                            WebProperties webProperties,
                            List<OperateLogUrlCustomizer> urlCustomizers) {
        this.storageProvider = storageProvider != null ? storageProvider : new DefaultOperateLogStorageProvider(objectMapper);
        this.taskExecutorProvider = taskExecutorProvider;
        this.objectMapper = objectMapper != null ? objectMapper : JsonUtil.getObjectMapper();
        this.eventPublisher = eventPublisher;
        this.webProperties = webProperties != null ? webProperties : new WebProperties();
        if (urlCustomizers != null && !urlCustomizers.isEmpty()) {
            this.urlCustomizers = urlCustomizers.stream()
                    .filter(Objects::nonNull)
                    .sorted(AnnotationAwareOrderComparator.INSTANCE)
                    .toList();
        } else {
            this.urlCustomizers = Collections.emptyList();
        }
    }

    public OperateLogAspect(OperateLogStorageProvider storageProvider,
                            ObjectProvider<Executor> taskExecutorProvider,
                            ObjectMapper objectMapper,
                            ApplicationEventPublisher eventPublisher,
                            WebProperties webProperties) {
        this(storageProvider, taskExecutorProvider, objectMapper, eventPublisher, webProperties, Collections.emptyList());
    }

    public OperateLogAspect(OperateLogStorageProvider storageProvider) {
        this(storageProvider, null, JsonUtil.getObjectMapper(), null, new WebProperties(), Collections.emptyList());
    }

    public OperateLogAspect() {
        this(new DefaultOperateLogStorageProvider(), null, JsonUtil.getObjectMapper(), null, new WebProperties(), Collections.emptyList());
    }

    @Override
    public int getOrder() {
        return ORDER;
    }

    /**
     * 切入点：标注了 @OperateLog 的方法或类
     */
    @Pointcut("@annotation(io.github.atengk.boot.web.annotation.OperateLog) || @within(io.github.atengk.boot.web.annotation.OperateLog)")
    public void operateLogPointcut() {
    }

    /**
     * 环绕通知：记录操作审计并向存储 SPI 派发数据
     *
     * @param joinPoint 切入连接点
     * @return 目标方法执行结果
     * @throws Throwable 目标方法可能抛出的所有异常（无损重抛）
     */
    @Around("operateLogPointcut()")
    public Object around(ProceedingJoinPoint joinPoint) throws Throwable {
        MethodSignature signature = (MethodSignature) joinPoint.getSignature();
        Method method = signature.getMethod();
        Class<?> targetClass = joinPoint.getTarget() != null ? joinPoint.getTarget().getClass() : signature.getDeclaringType();
        Method specificMethod = AopUtils.getMostSpecificMethod(method, targetClass);

        // 优先获取实现类/具体方法级注解与类级注解并执行语义合并（方法覆盖类，缺失字段继承类级）
        OperateLog methodOperateLog = AnnotatedElementUtils.findMergedAnnotation(specificMethod, OperateLog.class);
        if (methodOperateLog == null && !Objects.equals(specificMethod, method)) {
            methodOperateLog = AnnotatedElementUtils.findMergedAnnotation(method, OperateLog.class);
        }
        OperateLog classOperateLog = targetClass != null
                ? AnnotatedElementUtils.findMergedAnnotation(targetClass, OperateLog.class)
                : null;
        OperateLog operateLog = methodOperateLog != null ? methodOperateLog : classOperateLog;
        if (operateLog == null) {
            return joinPoint.proceed();
        }

        // 校验开关配置：若全局关闭则直接透传放行
        WebProperties.OperateLogProperties operateLogProps = webProperties.getOperateLog();
        if (operateLogProps != null && !operateLogProps.isEnabled()) {
            return joinPoint.proceed();
        }

        HttpServletRequest request = ServletUtil.getRequest();
        // 在业务方法执行前捕获四维上下文快照（防止登出/切租户等方法清空上下文导致异步审计丢失身份）
        AsyncContext.ContextSnapshot preContextSnapshot = AsyncContext.capture();
        String traceId = TraceUtil.getTraceId();
        String tenantId = TenantContextHolder.getTenantId();
        String userId = UserContextHolder.getUserId();
        String userName = UserContextHolder.get();
        boolean isRunAsPre = UserContextHolder.isRunAs();
        String originalUserIdPre = UserContextHolder.getOriginalUserId();
        String requestMethod = request != null ? request.getMethod() : "";
        Method targetMethod = specificMethod != null ? specificMethod : method;
        String requestUrl = resolveRequestUrl(request, targetMethod, methodOperateLog, classOperateLog);
        String clientIp = IpUtil.getClientIp(request);

        // 异步派发前于请求线程同步采集 User-Agent 并执行防注入净化与限长截断
        boolean collectUa = operateLogProps == null || operateLogProps.isCollectUserAgent();
        boolean parseUa = operateLogProps == null || operateLogProps.isParseUserAgent();
        int uaMaxLength = operateLogProps != null && operateLogProps.getUserAgentMaxLength() > 0
                ? operateLogProps.getUserAgentMaxLength()
                : WebProperties.OperateLogProperties.DEFAULT_USER_AGENT_MAX_LENGTH;
        String userAgent = null;
        String browser = null;
        String os = null;
        if (collectUa && request != null) {
            String rawUa = ServletUtil.getUserAgent(request);
            if (parseUa) {
                UserAgentInfo uaInfo = UserAgentUtil.parse(rawUa, uaMaxLength);
                if (StringUtils.hasText(uaInfo.rawUserAgent())) {
                    userAgent = uaInfo.rawUserAgent();
                    browser = uaInfo.browser();
                    os = uaInfo.os();
                }
            } else {
                String sanitizedUa = UserAgentUtil.sanitize(rawUa, uaMaxLength);
                if (StringUtils.hasText(sanitizedUa)) {
                    userAgent = sanitizedUa;
                }
            }
        }

        // 合并类级与方法级注解字段：module / title / type / description / bizNo / condition / excludeParams
        String resolvedModule = firstHasText(
                methodOperateLog != null ? methodOperateLog.module() : null,
                classOperateLog != null ? classOperateLog.module() : null
        );
        String resolvedTitle = firstHasText(
                methodOperateLog != null ? methodOperateLog.title() : null,
                classOperateLog != null ? classOperateLog.title() : null
        );
        String module = StringUtils.hasText(resolvedModule) ? resolvedModule
                : (StringUtils.hasText(resolvedTitle) ? resolvedTitle : operateLog.value());
        OperateTypeEnum resolvedType = (methodOperateLog != null && methodOperateLog.type() != OperateTypeEnum.OTHER)
                ? methodOperateLog.type()
                : (classOperateLog != null ? classOperateLog.type() : operateLog.type());
        String rawDescription = firstHasText(
                methodOperateLog != null ? methodOperateLog.description() : null,
                classOperateLog != null ? classOperateLog.description() : null
        );
        String bizNoExpr = firstHasText(
                methodOperateLog != null ? methodOperateLog.bizNo() : null,
                classOperateLog != null ? classOperateLog.bizNo() : null
        );
        String conditionExpr = firstHasText(
                methodOperateLog != null ? methodOperateLog.condition() : null,
                classOperateLog != null ? classOperateLog.condition() : null
        );
        String[] mergedExcludeParams = mergeAnnotationExcludes(classOperateLog, methodOperateLog);

        int maxParamLen = operateLogProps != null ? operateLogProps.getMaxParamLength() : 4096;
        int maxResultLen = operateLogProps != null ? operateLogProps.getMaxResultLength() : 4096;
        int maxErrorMsgLen = operateLogProps != null ? operateLogProps.getMaxErrorMsgLength() : 2000;
        boolean filterResultSensitive = operateLogProps == null || operateLogProps.isFilterResultSensitiveParams();

        // 提取、脱敏并限长截断入参
        String paramsJson = "";
        if (operateLog.saveParams()) {
            Map<String, Object> paramMap = extractParams(joinPoint, mergedExcludeParams);
            paramsJson = AuditParamSanitizer.truncateText(toJson(paramMap), maxParamLen);
        }

        long startNanos = System.nanoTime();
        Object result = null;
        Throwable caughtException = null;

        try {
            result = joinPoint.proceed();
            return result;
        } catch (Throwable ex) {
            caughtException = ex;
            throw ex;
        } finally {
            long costTime = TimeUnit.NANOSECONDS.toMillis(Math.max(0L, System.nanoTime() - startNanos));
            // 协调执行后的最终上下文身份（兼顾方法内切换身份或正常模拟请求）
            boolean isRunAsPost = UserContextHolder.isRunAs();
            boolean isRunAs = isRunAsPre || isRunAsPost;
            String originalUserId = isRunAsPre ? originalUserIdPre : UserContextHolder.getOriginalUserId();
            // 若进入方法时即处于模拟态，被模拟人优先锁定为进入时的目标身份，防止方法内执行 endSwitch() 导致被模拟人丢失
            String finalUserId;
            String finalUserName;
            if (!isRunAsPre && isRunAsPost) {
                finalUserId = UserContextHolder.getUserId() != null ? UserContextHolder.getUserId() : userId;
                finalUserName = UserContextHolder.get() != null ? UserContextHolder.get() : userName;
            } else {
                finalUserId = userId;
                finalUserName = userName;
            }

            Map<String, Object> spelVars = null;
            if (StringUtils.hasText(conditionExpr) || StringUtils.hasText(bizNoExpr) || hasInlineSpel(rawDescription)) {
                spelVars = buildSpelExtraVariables(result, caughtException, finalUserId, tenantId);
            }

            // 条件 SpEL 判定：求值为 false 时跳过审计落库与事件发布
            if (shouldRecordByCondition(targetMethod, joinPoint.getArgs(), spelVars, conditionExpr)) {
                String finalDescription = resolveDescription(targetMethod, joinPoint.getArgs(), spelVars, rawDescription);

                OperateLogModel logModel = new OperateLogModel();
                logModel.setTraceId(traceId);
                logModel.setTenantId(tenantId);
                logModel.setUserId(finalUserId);
                logModel.setUserName(finalUserName);
                logModel.setModule(module);
                logModel.setOperateType(resolvedType);
                logModel.setDescription(finalDescription);
                logModel.setRequestMethod(requestMethod);
                logModel.setRequestUrl(requestUrl);
                logModel.setClientIp(clientIp);
                logModel.setUserAgent(userAgent);
                logModel.setBrowser(browser);
                logModel.setOs(os);
                logModel.setRequestParams(paramsJson);
                logModel.setCostTime(costTime);
                logModel.setOperateTime(LocalDateTime.now());

                if (StringUtils.hasText(resolvedTitle)) {
                    logModel.addExtra("title", resolvedTitle);
                }
                if (StringUtils.hasText(bizNoExpr)) {
                    String bizNo = evaluateSafeSpelString(targetMethod, joinPoint.getArgs(), spelVars, bizNoExpr);
                    if (StringUtils.hasText(bizNo)) {
                        logModel.addExtra("bizNo", sanitizeControlChars(bizNo));
                    }
                }

                if (isRunAs) {
                    logModel.setOriginalUserId(originalUserId);
                    logModel.addExtra("isRunAs", true);
                    if (originalUserId != null) {
                        logModel.addExtra("originalUserId", originalUserId);
                    }
                    if (finalUserId != null) {
                        logModel.addExtra("targetUserId", finalUserId);
                    }
                }

                if (caughtException != null) {
                    logModel.setStatus(1); // 1-失败
                    String rawErr = caughtException.getMessage() != null
                            ? caughtException.getMessage() : caughtException.getClass().getSimpleName();
                    logModel.setErrorMsg(AuditParamSanitizer.truncateText(rawErr, maxErrorMsgLen));
                } else {
                    logModel.setStatus(0); // 0-成功
                    if (operateLog.saveResult() && result != null) {
                        logModel.setResponseResult(sanitizeResult(result, mergedExcludeParams, filterResultSensitive, maxResultLen));
                    }
                }

                // 异步派发至存储 SPI 与事件广播（若业务阶段切换了上下文优先用当前最新快照，否则沿用前置快照）
                AsyncContext.ContextSnapshot dispatchSnapshot = (isRunAsPost && !isRunAsPre)
                        ? AsyncContext.capture()
                        : preContextSnapshot;
                dispatchLog(logModel, dispatchSnapshot);
            }
        }
    }

    private void dispatchLog(OperateLogModel logModel, AsyncContext.ContextSnapshot contextSnapshot) {
        if (storageProvider == null && eventPublisher == null) {
            return;
        }
        Executor executor = taskExecutorProvider != null ? taskExecutorProvider.getIfAvailable() : null;
        if (executor != null) {
            Runnable task = contextSnapshot != null
                    ? (AsyncContext.WrappedRunnable) () -> {
                        try (AsyncContext.ContextScope ignored = contextSnapshot.openScope()) {
                            safeStore(logModel);
                        }
                    }
                    : AsyncContext.wrap(() -> safeStore(logModel));
            try {
                executor.execute(task);
            } catch (Exception e) {
                boolean syncFallback = webProperties.getOperateLog() != null
                        && webProperties.getOperateLog().isSyncFallbackOnReject();
                if (syncFallback) {
                    log.warn("[OperateLog] 异步派发审计记录失败，按配置降级同步执行: traceId={}, error={}",
                            sanitizeControlChars(logModel.getTraceId()), e.getMessage());
                    safeStore(logModel);
                } else {
                    log.warn("[OperateLog] 异步审计线程池队列已满或被拒绝，已按保护策略丢弃防拖垮请求线程: traceId={}, module={}, error={}",
                            sanitizeControlChars(logModel.getTraceId()), sanitizeControlChars(logModel.getModule()), e.getMessage());
                }
            }
        } else {
            safeStore(logModel);
        }
    }

    private void safeStore(OperateLogModel logModel) {
        // 隔离持久化 SPI 与 Spring 事件广播异常，确保存储故障不阻断事件消费者
        if (storageProvider != null) {
            try {
                storageProvider.store(logModel);
            } catch (Exception ex) {
                log.error("[OperateLog] 审计日志持久化异常: traceId={}, module={}, error={}",
                        sanitizeControlChars(logModel.getTraceId()), sanitizeControlChars(logModel.getModule()), ex.getMessage(), ex);
            }
        }
        if (eventPublisher != null) {
            try {
                eventPublisher.publishEvent(new OperateLogEvent(this, logModel));
            } catch (Exception ex) {
                log.error("[OperateLog] 审计日志事件发布异常: traceId={}, module={}, error={}",
                        sanitizeControlChars(logModel.getTraceId()), sanitizeControlChars(logModel.getModule()), ex.getMessage(), ex);
            }
        }
    }

    private static Map<String, Object> buildSpelExtraVariables(Object result,
                                                               Throwable caughtException,
                                                               String userId,
                                                               String tenantId) {
        Map<String, Object> vars = new LinkedHashMap<>(4);
        vars.put("result", result);
        vars.put("error", caughtException);
        vars.put("userId", userId);
        vars.put("tenantId", tenantId);
        return vars;
    }

    private static boolean shouldRecordByCondition(Method method,
                                                   Object[] args,
                                                   Map<String, Object> extraVars,
                                                   String conditionExpr) {
        if (!StringUtils.hasText(conditionExpr)) {
            return true;
        }
        try {
            Boolean matched = SpelUtil.evaluateMethod(null, method, args, extraVars, conditionExpr, Boolean.class);
            return !Boolean.FALSE.equals(matched);
        } catch (Exception ex) {
            log.warn("[OperateLog] 审计 condition 表达式求值失败，默认放行记录: expr={}, error={}",
                    sanitizeControlChars(conditionExpr), ex.getMessage());
            return true;
        }
    }

    private static String resolveDescription(Method method,
                                             Object[] args,
                                             Map<String, Object> extraVars,
                                             String rawDescription) {
        if (!hasInlineSpel(rawDescription)) {
            return rawDescription != null ? rawDescription : "";
        }
        Matcher matcher = INLINE_SPEL_PATTERN.matcher(rawDescription);
        StringBuilder sb = new StringBuilder(rawDescription.length() + 32);
        while (matcher.find()) {
            String expr = matcher.group(1);
            String evaluated = evaluateSafeSpelString(method, args, extraVars, expr);
            matcher.appendReplacement(sb, Matcher.quoteReplacement(evaluated != null ? evaluated : ""));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    private static String evaluateSafeSpelString(Method method,
                                                 Object[] args,
                                                 Map<String, Object> extraVars,
                                                 String expr) {
        if (!StringUtils.hasText(expr)) {
            return null;
        }
        try {
            Object val = SpelUtil.evaluateMethod(null, method, args, extraVars, expr.trim(), Object.class);
            return val != null ? String.valueOf(val) : null;
        } catch (Exception ex) {
            log.warn("[OperateLog] 审计 SpEL 表达式求值失败，已安全忽略: expr={}, error={}",
                    sanitizeControlChars(expr), ex.getMessage());
            return null;
        }
    }

    private static boolean hasInlineSpel(String text) {
        return text != null && text.contains("#{") && text.indexOf('}', text.indexOf("#{")) > 0;
    }

    private static String firstHasText(String primary, String fallback) {
        if (StringUtils.hasText(primary)) {
            return primary.trim();
        }
        return StringUtils.hasText(fallback) ? fallback.trim() : "";
    }

    private static String[] mergeAnnotationExcludes(OperateLog classAnn, OperateLog methodAnn) {
        Set<String> merged = new LinkedHashSet<>();
        if (classAnn != null && classAnn.excludeParams() != null) {
            Collections.addAll(merged, classAnn.excludeParams());
        }
        if (methodAnn != null && methodAnn.excludeParams() != null) {
            Collections.addAll(merged, methodAnn.excludeParams());
        }
        return merged.toArray(String[]::new);
    }

    private String resolveRequestUrl(HttpServletRequest request,
                                     Method targetMethod,
                                     OperateLog methodOperateLog,
                                     OperateLog classOperateLog) {
        if (request == null) {
            return "";
        }
        String rawUri = request.getRequestURI() != null ? request.getRequestURI() : "";
        OperateLog effectiveOperateLog = methodOperateLog != null ? methodOperateLog : classOperateLog;
        OperateLogUrlStrategy strategy = resolveEffectiveUrlStrategy(request, methodOperateLog, classOperateLog);
        String bestPattern = resolveBestMatchingPattern(request);
        String resolvedUrl = (strategy == OperateLogUrlStrategy.BEST_MATCHING_PATTERN && StringUtils.hasText(bestPattern))
                ? bestPattern
                : rawUri;
        if (!urlCustomizers.isEmpty()) {
            OperateLogUrlContext initialContext = new OperateLogUrlContext(
                    request, targetMethod, effectiveOperateLog, strategy, rawUri, bestPattern, resolvedUrl);
            resolvedUrl = applyUrlCustomizers(initialContext);
        }
        return sanitizeControlChars(resolvedUrl);
    }

    private String applyUrlCustomizers(OperateLogUrlContext initialContext) {
        String current = initialContext.resolvedUrl();
        for (OperateLogUrlCustomizer customizer : urlCustomizers) {
            OperateLogUrlContext context = current.equals(initialContext.resolvedUrl())
                    ? initialContext
                    : new OperateLogUrlContext(
                            initialContext.request(),
                            initialContext.method(),
                            initialContext.operateLog(),
                            initialContext.effectiveStrategy(),
                            initialContext.rawUri(),
                            initialContext.bestMatchingPattern(),
                            current);
            try {
                String customized = customizer.customize(context);
                if (customized != null) {
                    current = customized;
                } else {
                    log.warn("[OperateLog] URL 定制器返回 null，回退既定解析结果: customizer={}, fallbackUrl={}",
                            customizer.getClass().getName(), sanitizeControlChars(current));
                }
            } catch (Exception ex) {
                log.warn("[OperateLog] URL 定制器执行异常，回退既定解析结果: customizer={}, error={}",
                        customizer.getClass().getName(), ex.getMessage());
            }
        }
        return current;
    }

    private OperateLogUrlStrategy resolveEffectiveUrlStrategy(HttpServletRequest request,
                                                              OperateLog methodOperateLog,
                                                              OperateLog classOperateLog) {
        if (methodOperateLog != null && methodOperateLog.urlStrategy() != OperateLogUrlStrategy.DEFAULT) {
            return methodOperateLog.urlStrategy();
        }
        if (classOperateLog != null && classOperateLog.urlStrategy() != OperateLogUrlStrategy.DEFAULT) {
            return classOperateLog.urlStrategy();
        }
        WebProperties.OperateLogProperties operateLogProps = webProperties.getOperateLog();
        if (operateLogProps != null
                && request.getRequestURI() != null
                && ServletUtil.matchesAnyPath(request, operateLogProps.getTemplateUrls())) {
            return OperateLogUrlStrategy.BEST_MATCHING_PATTERN;
        }
        OperateLogUrlStrategy globalStrategy = operateLogProps != null ? operateLogProps.getUrlStrategy() : null;
        return (globalStrategy != null && globalStrategy != OperateLogUrlStrategy.DEFAULT)
                ? globalStrategy
                : OperateLogUrlStrategy.RAW_URI;
    }

    private static String resolveBestMatchingPattern(HttpServletRequest request) {
        Object attr = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        if (attr == null) {
            return null;
        }
        String pattern = String.valueOf(attr);
        return StringUtils.hasText(pattern) ? pattern : null;
    }

    private static String sanitizeControlChars(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        StringBuilder sb = null;
        int len = value.length();
        for (int i = 0; i < len; i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                if (sb == null) {
                    sb = new StringBuilder(len);
                    sb.append(value, 0, i);
                }
            } else if (sb != null) {
                sb.append(c);
            }
        }
        return sb != null ? sb.toString() : value;
    }

    private Map<String, Object> extractParams(ProceedingJoinPoint joinPoint, String[] excludeParams) {
        List<String> defaults = webProperties.getOperateLog() != null
                ? webProperties.getOperateLog().getDefaultExcludeParams()
                : null;
        return AuditParamSanitizer.extractParams(joinPoint, defaults, excludeParams, objectMapper);
    }

    private String sanitizeResult(Object result, String[] excludeParams, boolean filterSensitive, int maxResultLen) {
        List<String> defaults = webProperties.getOperateLog() != null
                ? webProperties.getOperateLog().getDefaultExcludeParams()
                : null;
        return AuditParamSanitizer.sanitizeResult(result, defaults, excludeParams, filterSensitive, objectMapper, maxResultLen);
    }

    private String toJson(Object obj) {
        return AuditParamSanitizer.toJson(obj, objectMapper);
    }
}
