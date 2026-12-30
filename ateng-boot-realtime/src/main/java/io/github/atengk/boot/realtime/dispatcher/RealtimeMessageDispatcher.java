package io.github.atengk.boot.realtime.dispatcher;

import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.core.util.ValidatorUtil;
import io.github.atengk.boot.realtime.annotation.RealtimeAction;
import io.github.atengk.boot.realtime.group.RealtimeGroupAuthProvider;
import io.github.atengk.boot.realtime.group.RealtimeGroupManager;
import io.github.atengk.boot.realtime.metrics.RealtimeMetricsRecorder;
import io.github.atengk.boot.realtime.model.RealtimeMessage;
import io.github.atengk.boot.realtime.model.SessionKey;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import io.github.atengk.boot.realtime.session.RealtimeSession;
import io.github.atengk.boot.realtime.session.RealtimeSessionContextHolder;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.MethodIntrospector;
import org.springframework.core.annotation.AnnotatedElementUtils;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;

/**
 * 客户端上行消息统一分发路由调度引擎
 * <p>
 * 1. 容器启动期使用 {@link AopUtils} + {@link MethodIntrospector} + {@link AnnotatedElementUtils} 代理安全扫描全部非懒加载单例 Bean，
 *    完整支持 JDK/CGLIB AOP 代理、父类继承与元注解组合，并对空白、保留事件名（{@code $subscribe}/{@code $unsubscribe}/{@code ping}）
 *    与重复绑定执行启动期 Fail-Fast；<br/>
 * 2. 预编译参数元数据与 Jackson {@link JavaType} 完整保留 {@code List<DTO>} / {@code Map<K, V>} 泛型并支持集合元素级联 {@code @Valid}；<br/>
 * 3. 严格零信任上行租户（绝不采信客户端 JSON {@code message.tenantId}），清洗 {@code traceId} 防 MDC 日志注入，
 *    并在 {@code @RealtimeAction(async = true)} 时卸载至受管线程池执行且完整透传上下文。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-21
 */
@Slf4j
public class RealtimeMessageDispatcher implements SmartInitializingSingleton, ApplicationContextAware {

    private static final int MAX_TRACE_ID_LENGTH = 64;

    private ApplicationContext applicationContext;
    private final ObjectProvider<RealtimeMessageListener> messageListeners;
    private final ObjectProvider<RealtimeActionInterceptor> actionInterceptors;
    private final RealtimeProperties properties;
    private final ObjectProvider<RealtimeGroupManager> groupManagerProvider;
    private final ObjectProvider<RealtimeGroupAuthProvider> groupAuthProvider;
    private final Executor asyncExecutor;
    private final RealtimeMetricsRecorder metricsRecorder;

    /**
     * 事件动作路由表: event -> ActionMethod
     */
    private final Map<String, ActionMethod> actionMap = new ConcurrentHashMap<>();

    /**
     * 启动后缓存的有序拦截器快照（避免每条消息热路径重复 stream 排序）
     */
    private volatile List<RealtimeActionInterceptor> cachedInterceptors;

    public RealtimeMessageDispatcher(ObjectProvider<RealtimeMessageListener> messageListeners) {
        this(messageListeners, null, new RealtimeProperties(), null, null, null, RealtimeMetricsRecorder.NOOP);
    }

    public RealtimeMessageDispatcher(ObjectProvider<RealtimeMessageListener> messageListeners,
                                     ObjectProvider<RealtimeActionInterceptor> actionInterceptors) {
        this(messageListeners, actionInterceptors, new RealtimeProperties(), null, null, null, RealtimeMetricsRecorder.NOOP);
    }

    public RealtimeMessageDispatcher(ObjectProvider<RealtimeMessageListener> messageListeners,
                                     ObjectProvider<RealtimeActionInterceptor> actionInterceptors,
                                     RealtimeProperties properties,
                                     ObjectProvider<RealtimeGroupManager> groupManagerProvider,
                                     ObjectProvider<RealtimeGroupAuthProvider> groupAuthProvider) {
        this(messageListeners, actionInterceptors, properties, groupManagerProvider, groupAuthProvider, null, RealtimeMetricsRecorder.NOOP);
    }

    public RealtimeMessageDispatcher(ObjectProvider<RealtimeMessageListener> messageListeners,
                                     ObjectProvider<RealtimeActionInterceptor> actionInterceptors,
                                     RealtimeProperties properties,
                                     ObjectProvider<RealtimeGroupManager> groupManagerProvider,
                                     ObjectProvider<RealtimeGroupAuthProvider> groupAuthProvider,
                                     Executor asyncExecutor,
                                     RealtimeMetricsRecorder metricsRecorder) {
        this.messageListeners = messageListeners;
        this.actionInterceptors = actionInterceptors;
        this.properties = properties != null ? properties : new RealtimeProperties();
        this.groupManagerProvider = groupManagerProvider;
        this.groupAuthProvider = groupAuthProvider;
        this.asyncExecutor = asyncExecutor;
        this.metricsRecorder = metricsRecorder != null ? metricsRecorder : RealtimeMetricsRecorder.NOOP;
    }

    @Override
    public void setApplicationContext(ApplicationContext applicationContext) throws BeansException {
        this.applicationContext = applicationContext;
    }

    @Override
    public void afterSingletonsInstantiated() {
        if (applicationContext == null) {
            return;
        }
        ConfigurableListableBeanFactory beanFactory = (applicationContext instanceof ConfigurableApplicationContext cac)
                ? cac.getBeanFactory()
                : null;
        String[] beanNames = applicationContext.getBeanDefinitionNames();
        for (String beanName : beanNames) {
            if (shouldSkipBeanDefinition(beanFactory, beanName)) {
                continue;
            }
            Object bean;
            try {
                bean = applicationContext.getBean(beanName);
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError err) {
                    throw err;
                }
                log.debug("[Realtime] 获取 Bean [{}] 跳过扫描: {}", beanName, t.getMessage());
                continue;
            }
            Class<?> targetClass = AopUtils.getTargetClass(bean);
            Map<Method, RealtimeAction> annotatedMethods;
            try {
                annotatedMethods = MethodIntrospector.selectMethods(
                        targetClass,
                        (MethodIntrospector.MetadataLookup<RealtimeAction>) method ->
                                AnnotatedElementUtils.findMergedAnnotation(method, RealtimeAction.class)
                );
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError err) {
                    throw err;
                }
                log.debug("[Realtime] 探测 Bean [{}] @RealtimeAction 方法失败: {}", beanName, t.getMessage());
                continue;
            }
            if (annotatedMethods.isEmpty()) {
                continue;
            }
            for (Map.Entry<Method, RealtimeAction> entry : annotatedMethods.entrySet()) {
                Method targetMethod = entry.getKey();
                RealtimeAction action = entry.getValue();
                String event = action.value() != null ? action.value().trim() : "";
                validateScannedEventName(event, targetClass, targetMethod);
                if (actionMap.containsKey(event)) {
                    ActionMethod existing = actionMap.get(event);
                    throw new IllegalStateException(
                            "Duplicate @RealtimeAction event [" + event + "] bound by ["
                                    + existing.targetClass.getName() + "#" + existing.targetMethod.getName()
                                    + "] and [" + targetClass.getName() + "#" + targetMethod.getName() + "]");
                }
                Method invocable = AopUtils.selectInvocableMethod(targetMethod, bean.getClass());
                invocable.setAccessible(true);
                actionMap.put(event, ActionMethod.compile(bean, targetClass, targetMethod, invocable, action.async()));
                log.debug("[Realtime] 注册上行 Action 路由: event={}, async={} -> {}.{}()",
                        event, action.async(), targetClass.getSimpleName(), targetMethod.getName());
            }
        }
        // 缓存拦截器快照，消除热路径重复流式排序开销
        this.cachedInterceptors = actionInterceptors != null
                ? List.copyOf(actionInterceptors.orderedStream().toList())
                : Collections.emptyList();
        log.info("[Realtime] 上行 Action 路由引擎初始化完成，共纳管 [{}] 个事件动作处理方法", actionMap.size());
    }

    private static boolean shouldSkipBeanDefinition(ConfigurableListableBeanFactory beanFactory, String beanName) {
        if (beanFactory == null || !beanFactory.containsBeanDefinition(beanName)) {
            return false;
        }
        try {
            BeanDefinition bd = beanFactory.getBeanDefinition(beanName);
            return bd.isAbstract() || bd.isLazyInit() || !bd.isSingleton();
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError err) {
                throw err;
            }
            return false;
        }
    }

    private static void validateScannedEventName(String event, Class<?> targetClass, Method method) {
        if (event.isEmpty()) {
            throw new IllegalStateException(
                    "@RealtimeAction event name must not be blank on ["
                            + targetClass.getName() + "#" + method.getName() + "]");
        }
        if (event.startsWith("$")
                || RealtimeMessage.EVENT_SUBSCRIBE.equalsIgnoreCase(event)
                || RealtimeMessage.EVENT_UNSUBSCRIBE.equalsIgnoreCase(event)
                || RealtimeMessage.EVENT_PING.equalsIgnoreCase(event)) {
            throw new IllegalStateException(
                    "@RealtimeAction cannot bind reserved system event [" + event + "] on ["
                            + targetClass.getName() + "#" + method.getName() + "]");
        }
    }

    /**
     * 编程式显式注册 Action 处理方法（允许覆盖，主要用于测试与动态插件扩展）
     */
    public void registerAction(String event, Object bean, Method method) {
        if (event != null && !event.isBlank() && bean != null && method != null) {
            RealtimeAction anno = AnnotatedElementUtils.findMergedAnnotation(method, RealtimeAction.class);
            boolean async = anno != null && anno.async();
            Class<?> targetClass = AopUtils.getTargetClass(bean);
            Method invocable = AopUtils.selectInvocableMethod(method, bean.getClass());
            invocable.setAccessible(true);
            actionMap.put(event.trim(), ActionMethod.compile(bean, targetClass, method, invocable, async));
        }
    }

    /**
     * 调度分发上行消息
     *
     * @param session 发起端会话
     * @param message 实时消息
     * @return 是否成功被消费处理
     */
    public boolean dispatch(RealtimeSession session, RealtimeMessage<?> message) {
        if (session == null || message == null || message.getEvent() == null) {
            return false;
        }
        String event = message.getEvent().trim();
        boolean builtinGroupEvent = RealtimeMessage.EVENT_SUBSCRIBE.equalsIgnoreCase(event)
                || RealtimeMessage.EVENT_UNSUBSCRIBE.equalsIgnoreCase(event);

        // 0. 只读端点/会话安全防御（Heartbeat 已在 Handler 层放行；此处拦截所有非订阅写入与禁止只读订阅的指令）
        if (session.isReadOnly() && !isAllowedOnReadOnly(event, properties)) {
            log.warn("[Realtime] 只读连接端点拒绝上行指令: event={}, sessionKey={}, endpointId={}",
                    event, session.getSessionKey(), session.getEndpointId());
            handleActionReply(session, message, event,
                    Result.failure(CommonResultCode.FORBIDDEN.getCode(), "当前只读连接端点禁止发送上行业务指令"));
            return true;
        }

        // 0.5 内置群组自订阅/退订控制面指令 ($subscribe / $unsubscribe)
        if (builtinGroupEvent) {
            return handleBuiltinGroupCommand(session, message, event);
        }

        // 1. 优先匹配 @RealtimeAction 注解处理方法
        ActionMethod actionMethod = actionMap.get(event);
        if (actionMethod != null) {
            if (actionMethod.async && asyncExecutor != null) {
                try {
                    asyncExecutor.execute(() -> executeAction(actionMethod, session, message, event));
                    return true;
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError err) {
                        throw err;
                    }
                    log.warn("[Realtime] 异步卸载 @RealtimeAction [{}] 受拒，降级同步执行: error={}",
                            event, t.getMessage());
                }
            }
            return executeAction(actionMethod, session, message, event);
        }

        // 2. 未匹配到注解时，委托 RealtimeMessageListener SPI 兜底处理
        if (messageListeners != null) {
            boolean[] handled = {false};
            DispatchContextSnapshot previous = bindDispatchContext(session, message);
            try {
                messageListeners.orderedStream().forEach(listener -> {
                    try {
                        listener.onMessage(session, message);
                        handled[0] = true;
                    } catch (Throwable t) {
                        if (t instanceof VirtualMachineError err) {
                            throw err;
                        }
                        log.warn("[Realtime] RealtimeMessageListener 执行异常: listener={}, error={}",
                                listener.getClass().getName(), t.getMessage(), t);
                    }
                });
            } finally {
                restoreDispatchContext(previous);
            }
            if (handled[0]) {
                return true;
            }
        }

        // 3. 既无注解也无监听器匹配
        log.debug("[Realtime] 未匹配到 Action 处理方法或监听器: event={}, sessionKey={}",
                event, session.getSessionKey());
        return false;
    }

    private boolean executeAction(ActionMethod actionMethod,
                                  RealtimeSession session,
                                  RealtimeMessage<?> message,
                                  String event) {
        long startNanos = System.nanoTime();
        List<RealtimeActionInterceptor> interceptors = resolveInterceptors();
        int interceptorIndex = -1;
        Object actionResult = null;
        Throwable dispatchedException = null;
        String metricOutcome = "success";
        DispatchContextSnapshot previous = bindDispatchContext(session, message);
        try {
            // 1. 解析强类型参数（保留泛型）并执行 JSR-303 前置 Fail-Fast 校验
            Object[] args = resolveArguments(actionMethod, session, message);

            // 2. 按序执行 RealtimeActionInterceptor.preHandle 责任链
            for (int i = 0; i < interceptors.size(); i++) {
                RealtimeActionInterceptor interceptor = interceptors.get(i);
                if (!interceptor.preHandle(session, message, actionMethod.bean, actionMethod.targetMethod, args)) {
                    log.debug("[Realtime] @RealtimeAction [{}] 被前置拦截器中止: interceptor={}, sessionKey={}",
                            event, interceptor.getClass().getSimpleName(), session.getSessionKey());
                    return true;
                }
                interceptorIndex = i;
            }

            // 3. 反射执行目标动作方法并处理双向 Request-Response 应答
            actionResult = actionMethod.invocableMethod.invoke(actionMethod.bean, args);
            handleActionReply(session, message, event, actionResult);
            return true;
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError err) {
                throw err;
            }
            Throwable cause = (t instanceof InvocationTargetException ite && ite.getCause() != null)
                    ? ite.getCause()
                    : t;
            if (cause instanceof VirtualMachineError err) {
                throw err;
            }
            dispatchedException = cause;
            Result<Void> failResult = translateFailureResult(cause);
            if (failResult != null) {
                metricOutcome = (cause instanceof ConstraintViolationException || cause instanceof IllegalArgumentException)
                        ? "validation_error"
                        : "business_error";
                log.warn("[Realtime] 执行 @RealtimeAction [{}] 校验或业务拦截: sessionKey={}, code={}, msg={}",
                        event, session.getSessionKey(), failResult.getCode(), failResult.getMsg());
                handleActionReply(session, message, event, failResult);
                return true;
            }
            metricOutcome = "system_error";
            log.error("[Realtime] 执行 @RealtimeAction [{}] 发生未预期系统异常: sessionKey={}, error={}",
                    event, session.getSessionKey(), cause.getMessage(), cause);
            // 当配置开启 reply-on-system-error 且客户端携带 requestId 等待 RPC 应答时，回发脱敏 500 避免客户端永久挂死
            if (shouldReplyOnSystemError(message)) {
                handleActionReply(session, message, event,
                        Result.failure(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(), "系统繁忙，请稍后重试"));
            }
            return false;
        } finally {
            metricsRecorder.recordActionDuration(metricOutcome, Duration.ofNanos(Math.max(0L, System.nanoTime() - startNanos)));
            try {
                triggerAfterCompletion(interceptors, interceptorIndex, session, message, actionMethod, actionResult, dispatchedException);
            } finally {
                restoreDispatchContext(previous);
            }
        }
    }

    private boolean shouldReplyOnSystemError(RealtimeMessage<?> message) {
        return properties != null
                && properties.getWebsocket() != null
                && properties.getWebsocket().isReplyOnSystemError()
                && message != null
                && message.getId() != null
                && !message.getId().isBlank();
    }

    private Object[] resolveArguments(ActionMethod actionMethod, RealtimeSession session, RealtimeMessage<?> message) {
        ParamMeta[] paramMetas = actionMethod.params;
        Object[] args = new Object[paramMetas.length];
        for (int i = 0; i < paramMetas.length; i++) {
            ParamMeta meta = paramMetas[i];
            if (meta.kind == ParamKind.SESSION) {
                args[i] = session;
            } else if (meta.kind == ParamKind.SESSION_KEY) {
                args[i] = session.getSessionKey();
            } else if (meta.kind == ParamKind.MESSAGE) {
                args[i] = message;
            } else {
                Object data = message.getData();
                Object resolvedArg = convertPayload(data, meta);
                validateResolvedArg(resolvedArg, meta);
                args[i] = resolvedArg;
            }
        }
        return args;
    }

    private Object convertPayload(Object data, ParamMeta meta) {
        if (data == null) {
            return null;
        }
        Class<?> rawType = meta.rawType;
        if (meta.hasGenericParameters) {
            // 保留 List<DTO> / Map<K, V> 泛型类型参数，避免退化为 LinkedHashMap
            try {
                ObjectMapper mapper = JsonUtil.getObjectMapper();
                if (data instanceof String jsonStr) {
                    return mapper.readValue(jsonStr, meta.javaType);
                }
                return mapper.convertValue(data, meta.javaType);
            } catch (Exception e) {
                log.debug("[Realtime] 反序列化泛型上行载荷失败: targetType={}, error={}", meta.javaType, e.getMessage());
                throw new BusinessException(CommonResultCode.BAD_REQUEST.getCode(),
                        "请求载荷格式非法，无法解析为目标类型", e);
            }
        }
        if (rawType.isInstance(data)) {
            return data;
        }
        if (data instanceof String str && rawType == String.class) {
            return str;
        }
        try {
            ObjectMapper mapper = JsonUtil.getObjectMapper();
            if (data instanceof String jsonStr) {
                return mapper.readValue(jsonStr, meta.javaType);
            }
            return mapper.convertValue(data, meta.javaType);
        } catch (Exception e) {
            log.debug("[Realtime] 反序列化上行载荷失败: targetType={}, error={}", rawType.getSimpleName(), e.getMessage());
            throw new BusinessException(CommonResultCode.BAD_REQUEST.getCode(),
                    "请求载荷格式非法，无法解析为目标类型", e);
        }
    }

    private void validateResolvedArg(Object resolvedArg, ParamMeta meta) {
        if (resolvedArg != null) {
            if (meta.customDto || meta.hasValidAnnotation) {
                if (resolvedArg instanceof Iterable<?> iterable) {
                    for (Object elem : iterable) {
                        if (elem != null && isCustomDtoType(elem.getClass())) {
                            ValidatorUtil.validate(elem);
                        }
                    }
                } else if (resolvedArg instanceof Map<?, ?> map) {
                    for (Object val : map.values()) {
                        if (val != null && isCustomDtoType(val.getClass())) {
                            ValidatorUtil.validate(val);
                        }
                    }
                } else {
                    ValidatorUtil.validate(resolvedArg);
                }
            }
            return;
        }
        if (meta.notNullAnnotation != null) {
            String customMsg = meta.notNullAnnotation.message();
            if (customMsg != null && !customMsg.isBlank() && !customMsg.startsWith("{")) {
                throw new BusinessException(CommonResultCode.BAD_REQUEST.getCode(), customMsg);
            }
            ValidatorUtil.validate(null);
        } else if (meta.hasValidAnnotation) {
            ValidatorUtil.validate(null);
        }
    }

    private static boolean isCustomDtoType(Class<?> type) {
        if (BeanUtils.isSimpleValueType(type) || type.isArray()
                || Map.class.isAssignableFrom(type)
                || Collection.class.isAssignableFrom(type)) {
            return false;
        }
        String className = type.getName();
        return !className.startsWith("java.")
                && !className.startsWith("jakarta.")
                && !className.startsWith("org.springframework.");
    }

    private Result<Void> translateFailureResult(Throwable cause) {
        if (cause instanceof BusinessException be) {
            Integer code = be.getCode() != null ? be.getCode()
                    : (be.getResultCode() != null ? be.getResultCode().getCode() : CommonResultCode.INTERNAL_SERVER_ERROR.getCode());
            String msg = be.getMsg() != null ? be.getMsg()
                    : (be.getMessage() != null ? be.getMessage() : "Business error");
            return Result.failure(code, msg);
        }
        if (cause instanceof ConstraintViolationException cve) {
            Set<ConstraintViolation<?>> violations = cve.getConstraintViolations();
            String msg = (violations != null && !violations.isEmpty())
                    ? violations.iterator().next().getMessage()
                    : cve.getMessage();
            return Result.failure(CommonResultCode.BAD_REQUEST.getCode(),
                    msg != null && !msg.isBlank() ? msg : CommonResultCode.BAD_REQUEST.getMsg());
        }
        if (cause instanceof IllegalArgumentException iae) {
            String msg = sanitizeClientFacingMessage(iae.getMessage(), CommonResultCode.BAD_REQUEST.getMsg());
            return Result.failure(CommonResultCode.BAD_REQUEST.getCode(), msg);
        }
        return null;
    }

    private static String sanitizeClientFacingMessage(String raw, String fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        // 拦截包含内部类全限定名或异常堆栈特征的底层错误，避免泄露服务端实现细节
        if (raw.contains("com.fasterxml.") || raw.contains("java.lang.") || raw.contains("io.github.atengk.")) {
            return fallback;
        }
        return raw;
    }

    private void handleActionReply(RealtimeSession session, RealtimeMessage<?> requestMessage, String event, Object result) {
        if (result == null) {
            return;
        }
        try {
            if (result instanceof RealtimeMessage<?> replyMsg) {
                if (requestMessage.getId() != null) {
                    replyMsg.setId(requestMessage.getId());
                } else if (replyMsg.getId() == null) {
                    replyMsg.setId(IdUtil.nextIdStr());
                }
                if (replyMsg.getEvent() == null) {
                    replyMsg.setEvent(event + ":reply");
                }
                if (replyMsg.getTraceId() == null) {
                    replyMsg.setTraceId(MDC.get("traceId"));
                }
                if (replyMsg.getTenantId() == null) {
                    replyMsg.setTenantId(TenantContextHolder.getTenantId());
                }
                if (replyMsg.getTimestamp() == null) {
                    replyMsg.setTimestamp(System.currentTimeMillis());
                }
                session.sendMessage(replyMsg);
            } else {
                String replyEvent = event + ":reply";
                String requestId = requestMessage.getId();
                RealtimeMessage<Object> replyMsg = RealtimeMessage.of(requestId, replyEvent, result);
                session.sendMessage(replyMsg);
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError err) {
                throw err;
            }
            log.error("[Realtime] 回发 @RealtimeAction 应答消息失败: event={}, sessionKey={}, error={}",
                    event, session.getSessionKey(), t.getMessage(), t);
        }
    }

    private List<RealtimeActionInterceptor> resolveInterceptors() {
        List<RealtimeActionInterceptor> cached = this.cachedInterceptors;
        if (cached != null) {
            return cached;
        }
        if (actionInterceptors == null) {
            return Collections.emptyList();
        }
        return actionInterceptors.orderedStream().toList();
    }

    /**
     * 绑定四维调度上下文与会话上下文，并返回调用线程既有现场以便精准还原。
     * 安全铁律：严禁从客户端上行 JSON {@code message.tenantId} 注入租户，唯一信任服务端握手固化的 {@code session.getTenantId()}。
     */
    private DispatchContextSnapshot bindDispatchContext(RealtimeSession session, RealtimeMessage<?> message) {
        DispatchContextSnapshot previous = new DispatchContextSnapshot(
                MDC.get("traceId"),
                UserContextHolder.get(),
                TenantContextHolder.getTenantId(),
                RealtimeSessionContextHolder.getSession()
        );

        String traceId = sanitizeTraceId(message.getTraceId());
        if (traceId == null && session.getAttributes() != null) {
            Object attrTrace = session.getAttributes().get("traceId");
            if (attrTrace instanceof String str) {
                traceId = sanitizeTraceId(str);
            }
        }
        if (traceId == null) {
            traceId = IdUtil.fastSimpleUUID();
        }
        MDC.put("traceId", traceId);

        if (session.getSessionKey() != null && session.getSessionKey().getUserId() != null) {
            UserContextHolder.set(session.getSessionKey().getUserId());
        } else {
            UserContextHolder.clear();
        }

        // 唯一采信服务端握手固化的 session.getTenantId()；当无租户时显式清理防止继承脏线程租户
        if (session.getTenantId() != null) {
            TenantContextHolder.setTenantId(session.getTenantId());
        } else {
            TenantContextHolder.clear();
        }
        RealtimeSessionContextHolder.setSession(session);
        return previous;
    }

    private void restoreDispatchContext(DispatchContextSnapshot previous) {
        if (previous == null) {
            RealtimeSessionContextHolder.clear();
            MDC.remove("traceId");
            UserContextHolder.clear();
            TenantContextHolder.clear();
            return;
        }
        if (previous.session != null) {
            RealtimeSessionContextHolder.setSession(previous.session);
        } else {
            RealtimeSessionContextHolder.clear();
        }
        if (previous.traceId != null) {
            MDC.put("traceId", previous.traceId);
        } else {
            MDC.remove("traceId");
        }
        if (previous.userId != null) {
            UserContextHolder.set(previous.userId);
        } else {
            UserContextHolder.clear();
        }
        if (previous.tenantId != null) {
            TenantContextHolder.setTenantId(previous.tenantId);
        } else {
            TenantContextHolder.clear();
        }
    }

    static String sanitizeTraceId(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.length() > MAX_TRACE_ID_LENGTH) {
            return null;
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            boolean valid = (c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')
                    || c == '-' || c == '_' || c == '.';
            if (!valid) {
                return null;
            }
        }
        return trimmed;
    }

    /**
     * 判断指定上行事件在只读会话端点下是否允许放行
     */
    public static boolean isAllowedOnReadOnly(String eventName, RealtimeProperties properties) {
        if (eventName == null || eventName.isBlank()) {
            return false;
        }
        String trimmed = eventName.trim();
        boolean builtinGroupEvent = RealtimeMessage.EVENT_SUBSCRIBE.equalsIgnoreCase(trimmed)
                || RealtimeMessage.EVENT_UNSUBSCRIBE.equalsIgnoreCase(trimmed);
        return builtinGroupEvent
                && properties != null
                && properties.getGroup() != null
                && properties.getGroup().isAllowSubscribeOnReadOnly();
    }

    private boolean handleBuiltinGroupCommand(RealtimeSession session, RealtimeMessage<?> message, String event) {
        DispatchContextSnapshot previous = bindDispatchContext(session, message);
        try {
            boolean subscribe = RealtimeMessage.EVENT_SUBSCRIBE.equalsIgnoreCase(event);
            RealtimeProperties.GroupProperties groupProps = properties.getGroup();
            if (groupProps == null || !groupProps.isClientSubscribeEnabled()) {
                handleActionReply(session, message, event,
                        Result.failure(CommonResultCode.FORBIDDEN.getCode(), "系统未开启客户端主动订阅群组开关"));
                return true;
            }
            GroupCommandTarget target = extractGroupTargets(message.getData());
            List<String> groupIds = target.groupIds();
            if (groupIds.isEmpty()) {
                handleActionReply(session, message, event,
                        Result.failure(CommonResultCode.BAD_REQUEST.getCode(), "目标群组标识 groupId 不能为空"));
                return true;
            }
            int maxBatch = Math.max(1, groupProps.getMaxBatchSubscribeSize());
            if (groupIds.size() > maxBatch) {
                handleActionReply(session, message, event,
                        Result.failure(CommonResultCode.BAD_REQUEST.getCode(), "单次订阅/退订群组数量超出上限: " + maxBatch));
                return true;
            }
            int maxIdLen = Math.max(1, groupProps.getMaxGroupIdLength());
            for (String groupId : groupIds) {
                if (groupId.length() > maxIdLen || containsControlChars(groupId)) {
                    handleActionReply(session, message, event,
                            Result.failure(CommonResultCode.BAD_REQUEST.getCode(), "目标群组标识格式非法或长度超限"));
                    return true;
                }
            }

            RealtimeGroupManager groupManager = groupManagerProvider != null ? groupManagerProvider.getIfAvailable() : null;
            if (groupManager == null) {
                handleActionReply(session, message, event,
                        Result.failure(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(), "群组管理器尚未初始化"));
                return true;
            }
            RealtimeGroupAuthProvider authProvider = groupAuthProvider != null ? groupAuthProvider.getIfAvailable() : null;
            if (subscribe) {
                if (authProvider == null) {
                    log.warn("[Realtime] 未装配 RealtimeGroupAuthProvider，按 Fail-Closed 策略拒绝客户端入群: groupIds={}, sessionKey={}",
                            groupIds, session.getSessionKey());
                    handleActionReply(session, message, event,
                            Result.failure(CommonResultCode.FORBIDDEN.getCode(), "未装配群组鉴权 SPI，拒绝主动订阅群组"));
                    return true;
                }
                int maxPerSession = groupProps.getMaxGroupsPerSession();
                if (maxPerSession > 0) {
                    Set<String> currentGroups = groupManager.getGroupsBySession(session.getSessionKey());
                    int newCount = 0;
                    for (String groupId : groupIds) {
                        if (!currentGroups.contains(groupId)) {
                            newCount++;
                        }
                    }
                    if (currentGroups.size() + newCount > maxPerSession) {
                        handleActionReply(session, message, event,
                                Result.failure(CommonResultCode.FORBIDDEN.getCode(),
                                        "单会话订阅群组数量超出上限: " + maxPerSession));
                        return true;
                    }
                }
                for (String groupId : groupIds) {
                    if (!authProvider.canJoin(session, groupId)) {
                        log.warn("[Realtime] 客户端订阅群组鉴权被拒绝: groupId={}, sessionKey={}", groupId, session.getSessionKey());
                        handleActionReply(session, message, event,
                                Result.failure(CommonResultCode.FORBIDDEN.getCode(), "无权订阅目标群组: " + groupId));
                        return true;
                    }
                }
                for (String groupId : groupIds) {
                    groupManager.joinGroup(groupId, session.getSessionKey());
                }
                Object ackData = target.batch() ? groupIds : groupIds.get(0);
                handleActionReply(session, message, event, Result.success(ackData));
                return true;
            } else {
                if (authProvider != null) {
                    for (String groupId : groupIds) {
                        if (!authProvider.canLeave(session, groupId)) {
                            log.warn("[Realtime] 客户端退订群组被拒绝: groupId={}, sessionKey={}", groupId, session.getSessionKey());
                            handleActionReply(session, message, event,
                                    Result.failure(CommonResultCode.FORBIDDEN.getCode(), "无权退出目标群组: " + groupId));
                            return true;
                        }
                    }
                }
                for (String groupId : groupIds) {
                    groupManager.leaveGroup(groupId, session.getSessionKey());
                }
                Object ackData = target.batch() ? groupIds : groupIds.get(0);
                handleActionReply(session, message, event, Result.success(ackData));
                return true;
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError err) {
                throw err;
            }
            log.warn("[Realtime] 执行群组自订阅/退订指令异常: event={}, sessionKey={}, error={}",
                    event, session.getSessionKey(), t.getMessage(), t);
            handleActionReply(session, message, event,
                    Result.failure(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(), "群组订阅处理失败，请稍后重试"));
            return true;
        } finally {
            restoreDispatchContext(previous);
        }
    }

    private static boolean containsControlChars(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                return true;
            }
        }
        return false;
    }

    private static GroupCommandTarget extractGroupTargets(Object data) {
        if (data == null) {
            return new GroupCommandTarget(Collections.emptyList(), false);
        }
        if (data instanceof String s) {
            String trimmed = s.trim();
            return trimmed.isEmpty()
                    ? new GroupCommandTarget(Collections.emptyList(), false)
                    : new GroupCommandTarget(Collections.singletonList(trimmed), false);
        }
        if (data instanceof Collection<?> collection) {
            return new GroupCommandTarget(collectDistinctNonBlank(collection), true);
        }
        if (data instanceof Map<?, ?> map) {
            Object batchCandidate = firstNonNull(map, "groupIds", "groups", "topics");
            if (batchCandidate instanceof Collection<?> collection) {
                return new GroupCommandTarget(collectDistinctNonBlank(collection), true);
            }
            if (batchCandidate != null) {
                String trimmed = String.valueOf(batchCandidate).trim();
                List<String> list = trimmed.isEmpty() ? Collections.emptyList() : Collections.singletonList(trimmed);
                return new GroupCommandTarget(list, true);
            }
            Object singleCandidate = firstNonNull(map, "groupId", "group", "topic");
            if (singleCandidate instanceof Collection<?> collection) {
                return new GroupCommandTarget(collectDistinctNonBlank(collection), true);
            }
            if (singleCandidate != null) {
                String trimmed = String.valueOf(singleCandidate).trim();
                List<String> list = trimmed.isEmpty() ? Collections.emptyList() : Collections.singletonList(trimmed);
                return new GroupCommandTarget(list, false);
            }
            return new GroupCommandTarget(Collections.emptyList(), false);
        }
        String trimmed = String.valueOf(data).trim();
        return trimmed.isEmpty()
                ? new GroupCommandTarget(Collections.emptyList(), false)
                : new GroupCommandTarget(Collections.singletonList(trimmed), false);
    }

    private static Object firstNonNull(Map<?, ?> map, String... keys) {
        for (String key : keys) {
            Object val = map.get(key);
            if (val != null) {
                return val;
            }
        }
        return null;
    }

    private static List<String> collectDistinctNonBlank(Collection<?> raw) {
        if (raw == null || raw.isEmpty()) {
            return Collections.emptyList();
        }
        Set<String> seen = new LinkedHashSet<>(raw.size());
        for (Object item : raw) {
            if (item == null) {
                continue;
            }
            String trimmed = String.valueOf(item).trim();
            if (!trimmed.isEmpty()) {
                seen.add(trimmed);
            }
        }
        return seen.isEmpty() ? Collections.emptyList() : new ArrayList<>(seen);
    }

    private void triggerAfterCompletion(List<RealtimeActionInterceptor> interceptors,
                                        int interceptorIndex,
                                        RealtimeSession session,
                                        RealtimeMessage<?> message,
                                        ActionMethod actionMethod,
                                        Object actionResult,
                                        Throwable dispatchedException) {
        for (int i = interceptorIndex; i >= 0; i--) {
            RealtimeActionInterceptor interceptor = interceptors.get(i);
            try {
                interceptor.afterCompletion(
                        session, message, actionMethod.bean, actionMethod.targetMethod, actionResult, dispatchedException);
            } catch (Throwable ex) {
                if (ex instanceof VirtualMachineError err) {
                    throw err;
                }
                log.warn("[Realtime] RealtimeActionInterceptor.afterCompletion 执行异常: interceptor={}, error={}",
                        interceptor.getClass().getSimpleName(), ex.getMessage(), ex);
            }
        }
    }

    private record GroupCommandTarget(List<String> groupIds, boolean batch) {
    }

    private record DispatchContextSnapshot(String traceId, String userId, String tenantId, RealtimeSession session) {
    }

    private enum ParamKind {
        SESSION,
        SESSION_KEY,
        MESSAGE,
        PAYLOAD
    }

    private record ParamMeta(ParamKind kind,
                             Class<?> rawType,
                             JavaType javaType,
                             boolean hasGenericParameters,
                             boolean customDto,
                             boolean hasValidAnnotation,
                             NotNull notNullAnnotation) {
    }

    private static final class ActionMethod {
        private final Object bean;
        private final Class<?> targetClass;
        private final Method targetMethod;
        private final Method invocableMethod;
        private final boolean async;
        private final ParamMeta[] params;

        private ActionMethod(Object bean,
                             Class<?> targetClass,
                             Method targetMethod,
                             Method invocableMethod,
                             boolean async,
                             ParamMeta[] params) {
            this.bean = bean;
            this.targetClass = targetClass;
            this.targetMethod = targetMethod;
            this.invocableMethod = invocableMethod;
            this.async = async;
            this.params = params;
        }

        private static ActionMethod compile(Object bean,
                                            Class<?> targetClass,
                                            Method targetMethod,
                                            Method invocableMethod,
                                            boolean async) {
            Parameter[] parameters = targetMethod.getParameters();
            ParamMeta[] metas = new ParamMeta[parameters.length];
            ObjectMapper mapper = JsonUtil.getObjectMapper();
            for (int i = 0; i < parameters.length; i++) {
                Parameter p = parameters[i];
                Class<?> rawType = p.getType();
                ParamKind kind;
                if (RealtimeSession.class.isAssignableFrom(rawType)) {
                    kind = ParamKind.SESSION;
                } else if (SessionKey.class.isAssignableFrom(rawType)) {
                    kind = ParamKind.SESSION_KEY;
                } else if (RealtimeMessage.class.isAssignableFrom(rawType)) {
                    kind = ParamKind.MESSAGE;
                } else {
                    kind = ParamKind.PAYLOAD;
                }
                JavaType javaType = (kind == ParamKind.PAYLOAD)
                        ? mapper.getTypeFactory().constructType(p.getParameterizedType())
                        : null;
                boolean hasGenerics = javaType != null && javaType.containedTypeCount() > 0;
                metas[i] = new ParamMeta(
                        kind,
                        rawType,
                        javaType,
                        hasGenerics,
                        isCustomDtoType(rawType),
                        p.isAnnotationPresent(Valid.class),
                        p.getAnnotation(NotNull.class)
                );
            }
            return new ActionMethod(bean, targetClass, targetMethod, invocableMethod, async, metas);
        }
    }
}
