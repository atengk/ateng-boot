package io.github.atengk.boot.web.aspect;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.core.audit.OperateLogEvent;
import io.github.atengk.boot.core.audit.OperateLogModel;
import io.github.atengk.boot.core.context.AsyncContext;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.model.UserAgentInfo;
import io.github.atengk.boot.core.util.JsonUtil;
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
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.AnnotationAwareOrderComparator;
import org.springframework.core.annotation.AnnotationUtils;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.HandlerMapping;

import java.lang.reflect.Method;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Executor;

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
        Method specificMethod = org.springframework.aop.support.AopUtils.getMostSpecificMethod(method, targetClass);

        // 优先获取实现类/具体方法级注解，若无则回退至声明方法或类级注解
        OperateLog methodOperateLog = AnnotationUtils.findAnnotation(specificMethod, OperateLog.class);
        if (methodOperateLog == null) {
            methodOperateLog = AnnotationUtils.findAnnotation(method, OperateLog.class);
        }
        OperateLog classOperateLog = targetClass != null ? AnnotationUtils.findAnnotation(targetClass, OperateLog.class) : null;
        OperateLog operateLog = methodOperateLog != null ? methodOperateLog : classOperateLog;
        if (operateLog == null) {
            return joinPoint.proceed();
        }

        // 校验开关配置：若全局关闭则直接透传放行
        if (webProperties.getOperateLog() != null && !webProperties.getOperateLog().isEnabled()) {
            return joinPoint.proceed();
        }

        HttpServletRequest request = ServletUtil.getRequest();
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
        WebProperties.OperateLogProperties operateLogProps = webProperties.getOperateLog();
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

        String module = StringUtils.hasText(operateLog.module()) ? operateLog.module()
                : (StringUtils.hasText(operateLog.title()) ? operateLog.title() : operateLog.value());

        // 提取并过滤入参
        String paramsJson = "";
        if (operateLog.saveParams()) {
            Map<String, Object> paramMap = extractParams(joinPoint, operateLog.excludeParams());
            paramsJson = toJson(paramMap);
        }

        long startTime = System.currentTimeMillis();
        Object result = null;
        Throwable caughtException = null;

        try {
            result = joinPoint.proceed();
            return result;
        } catch (Throwable ex) {
            caughtException = ex;
            throw ex;
        } finally {
            long costTime = System.currentTimeMillis() - startTime;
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

            OperateLogModel logModel = new OperateLogModel();
            logModel.setTraceId(traceId);
            logModel.setTenantId(tenantId);
            logModel.setUserId(finalUserId);
            logModel.setUserName(finalUserName);
            logModel.setModule(module);
            logModel.setOperateType(operateLog.type());
            logModel.setDescription(operateLog.description());
            logModel.setRequestMethod(requestMethod);
            logModel.setRequestUrl(requestUrl);
            logModel.setClientIp(clientIp);
            logModel.setUserAgent(userAgent);
            logModel.setBrowser(browser);
            logModel.setOs(os);
            logModel.setRequestParams(paramsJson);
            logModel.setCostTime(costTime);
            logModel.setOperateTime(LocalDateTime.now());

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
                logModel.setErrorMsg(caughtException.getMessage() != null
                        ? caughtException.getMessage() : caughtException.getClass().getSimpleName());
            } else {
                logModel.setStatus(0); // 0-成功
                if (operateLog.saveResult() && result != null) {
                    logModel.setResponseResult(sanitizeResult(result));
                }
            }

            // 异步派发至存储 SPI 与事件广播
            dispatchLog(logModel);
        }
    }

    private void dispatchLog(OperateLogModel logModel) {
        if (storageProvider == null) {
            return;
        }
        Executor executor = taskExecutorProvider != null ? taskExecutorProvider.getIfAvailable() : null;
        if (executor != null) {
            try {
                executor.execute(AsyncContext.wrap(() -> safeStore(logModel)));
            } catch (Exception e) {
                log.warn("[OperateLog] 异步派发审计记录失败，降级同步执行: traceId={}, error={}", logModel.getTraceId(), e.getMessage());
                safeStore(logModel);
            }
        } else {
            safeStore(logModel);
        }
    }

    private void safeStore(OperateLogModel logModel) {
        try {
            storageProvider.store(logModel);
            if (eventPublisher != null) {
                eventPublisher.publishEvent(new OperateLogEvent(this, logModel));
            }
        } catch (Throwable t) {
            log.error("[OperateLog] 审计日志持久化异常: traceId={}, module={}, error={}",
                    logModel.getTraceId(), logModel.getModule(), t.getMessage(), t);
        }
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

    private String sanitizeResult(Object result) {
        return AuditParamSanitizer.sanitizeResult(result, objectMapper);
    }

    private String toJson(Object obj) {
        return AuditParamSanitizer.toJson(obj, objectMapper);
    }
}
