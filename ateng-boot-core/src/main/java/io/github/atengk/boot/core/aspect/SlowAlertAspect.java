package io.github.atengk.boot.core.aspect;

import io.github.atengk.boot.core.annotation.FieldSensitive;
import io.github.atengk.boot.core.annotation.SlowAlert;
import io.github.atengk.boot.core.event.SlowAlertEvent;
import io.github.atengk.boot.core.properties.SlowAlertProperties;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.BeanUtils;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.AnnotatedElementUtils;

import java.beans.PropertyDescriptor;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.TemporalAccessor;
import java.util.Collection;
import java.util.Date;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 方法级慢调用告警切面
 * 拦截标注有 @SlowAlert 注解的方法或类，精准度量执行耗时并在超过阈值时输出结构化 WARN 告警日志与领域事件；
 * 内置有界流式入参摘要与深度敏感键脱敏机制，严格防大对象 OOM 与凭据泄漏
 *
 * @author Ateng
 * @since 2026-10-30
 */
@Aspect
public class SlowAlertAspect implements Ordered {

    private static final Logger log = LoggerFactory.getLogger(SlowAlertAspect.class);

    private static final String TRUNCATED_SUFFIX = " ... [TRUNCATED]";
    private static final String MASKED_VALUE = "\"******\"";
    private static final int MAX_TRAVERSE_DEPTH = 4;
    private static final int MAX_COLLECTION_ELEMENTS = 20;

    private static final String[] SENSITIVE_KEY_TOKENS = {
            "password", "passwd", "pwd", "secret", "token", "credential",
            "authorization", "cookie", "jwt", "apikey", "accesskey", "privatekey",
            "secretkey", "encryptkey", "signkey", "idcard", "mobile", "phone",
            "bankcard", "email", "cvv", "pin", "ssn"
    };

    private final SlowAlertProperties properties;
    private final ApplicationEventPublisher eventPublisher;

    public SlowAlertAspect() {
        this(new SlowAlertProperties(), null);
    }

    public SlowAlertAspect(SlowAlertProperties properties) {
        this(properties, null);
    }

    /**
     * 构造支持领域事件解耦发布的慢调用告警切面
     *
     * @param properties     慢调用配置属性
     * @param eventPublisher Spring 应用事件发布器（可空；为空时仅输出结构化 WARN 日志）
     */
    public SlowAlertAspect(SlowAlertProperties properties, ApplicationEventPublisher eventPublisher) {
        this.properties = properties != null ? properties : new SlowAlertProperties();
        this.eventPublisher = eventPublisher;
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 50;
    }

    @Around("@annotation(io.github.atengk.boot.core.annotation.SlowAlert) || @within(io.github.atengk.boot.core.annotation.SlowAlert)")
    public Object around(ProceedingJoinPoint joinPoint) throws Throwable {
        if (!properties.isEnabled()) {
            return joinPoint.proceed();
        }

        MethodSignature signature = (MethodSignature) joinPoint.getSignature();
        Class<?> targetClass = joinPoint.getTarget() != null ? joinPoint.getTarget().getClass() : signature.getDeclaringType();
        Method method = AopUtils.getMostSpecificMethod(signature.getMethod(), targetClass);

        SlowAlert slowAlert = AnnotatedElementUtils.findMergedAnnotation(method, SlowAlert.class);
        if (slowAlert == null) {
            slowAlert = AnnotatedElementUtils.findMergedAnnotation(signature.getMethod(), SlowAlert.class);
        }
        if (slowAlert == null && targetClass != null) {
            slowAlert = AnnotatedElementUtils.findMergedAnnotation(targetClass, SlowAlert.class);
        }

        long threshold = resolveThreshold(slowAlert);
        long startNano = System.nanoTime();
        Throwable thrown = null;

        try {
            return joinPoint.proceed();
        } catch (Throwable ex) {
            thrown = ex;
            throw ex;
        } finally {
            long cost = (System.nanoTime() - startNano) / 1_000_000L;
            if (cost >= threshold) {
                try {
                    handleSlowCall(joinPoint, targetClass, method, slowAlert, cost, threshold, thrown);
                } catch (Throwable alertEx) {
                    log.warn("[SLOW-ALERT] 慢调用告警记录过程发生异常，已隔离不影响业务主流程", alertEx);
                }
            }
        }
    }

    /**
     * 计算当前方法调用的有效慢调用耗时阈值
     */
    private long resolveThreshold(SlowAlert slowAlert) {
        if (slowAlert != null && slowAlert.threshold() > 0) {
            return slowAlert.threshold();
        }
        Duration defaultDuration = properties.getDefaultThreshold();
        return defaultDuration != null ? Math.max(0, defaultDuration.toMillis()) : 500L;
    }

    /**
     * 输出慢调用警告日志、记录脱敏入参快照并发布 {@link SlowAlertEvent} 领域事件
     */
    private void handleSlowCall(ProceedingJoinPoint joinPoint,
                                Class<?> targetClass,
                                Method method,
                                SlowAlert slowAlert,
                                long cost,
                                long threshold,
                                Throwable thrown) {
        String targetClassName = targetClass != null ? targetClass.getName() : method.getDeclaringClass().getName();
        String logMethodName = (targetClass != null ? targetClass.getSimpleName() : method.getDeclaringClass().getSimpleName())
                + "#" + method.getName();
        String description = (slowAlert != null && !slowAlert.value().isBlank()) ? " (" + slowAlert.value() + ")" : "";
        String outcomeTag = thrown != null ? " [异常中止: " + thrown.getClass().getSimpleName() + "]" : "";

        // 全局 includeArgs=false 作为硬总闸，一票否决单方法注解开关
        boolean includeArgs = properties.isIncludeArgs() && (slowAlert == null || slowAlert.includeArgs());
        int maxArgsLength = (slowAlert != null && slowAlert.maxArgsLength() > 0)
                ? slowAlert.maxArgsLength()
                : Math.max(1, properties.getMaxArgsLength());
        String argsSnapshot = includeArgs ? formatArgsSnapshot(joinPoint, maxArgsLength) : "";

        if (includeArgs) {
            log.warn("[SLOW-ALERT] 方法调用超时告警{}{}：[{}] 执行耗时 {} ms (阈值: {} ms), 入参: {}",
                    description, outcomeTag, logMethodName, cost, threshold, argsSnapshot);
        } else {
            log.warn("[SLOW-ALERT] 方法调用超时告警{}{}：[{}] 执行耗时 {} ms (阈值: {} ms)",
                    description, outcomeTag, logMethodName, cost, threshold);
        }

        publishSlowAlertEvent(targetClassName, method.getName(), cost, threshold, argsSnapshot, logMethodName);
    }

    /**
     * 安全发布慢调用领域事件；监听器与事件总线异常仅记录 WARN 日志，绝不污染业务主流程返回值或异常链
     */
    private void publishSlowAlertEvent(String className,
                                       String methodName,
                                       long cost,
                                       long threshold,
                                       String argsSummary,
                                       String logMethodName) {
        if (eventPublisher == null) {
            return;
        }
        try {
            SlowAlertEvent event = new SlowAlertEvent(
                    this,
                    className,
                    methodName,
                    cost,
                    threshold,
                    argsSummary,
                    MDC.get("traceId"),
                    LocalDateTime.now()
            );
            eventPublisher.publishEvent(event);
        } catch (Throwable ex) {
            log.warn("[SLOW-ALERT] 慢调用领域事件发布或监听器执行异常，已隔离不影响业务主流程: [{}]", logMethodName, ex);
        }
    }

    /**
     * 有界格式化入参快照并执行深度敏感字段脱敏与超长截断（单次写入超过上限即刻熔断，杜绝大对象 OOM）
     */
    private String formatArgsSnapshot(ProceedingJoinPoint joinPoint, int maxArgsLength) {
        Object[] args = joinPoint.getArgs();
        if (args == null || args.length == 0) {
            return "{}";
        }
        int limit = Math.max(1, maxArgsLength);
        try {
            String[] paramNames = null;
            if (joinPoint.getSignature() instanceof MethodSignature methodSignature) {
                paramNames = methodSignature.getParameterNames();
            }
            BoundedJsonWriter writer = new BoundedJsonWriter(limit);
            IdentityHashMap<Object, Boolean> visited = new IdentityHashMap<>();
            if (paramNames != null && paramNames.length == args.length) {
                writer.append('{');
                for (int i = 0; i < args.length && !writer.isTruncated(); i++) {
                    if (i > 0) {
                        writer.append(',');
                    }
                    String paramName = paramNames[i] != null ? paramNames[i] : ("arg" + i);
                    writer.appendJsonString(paramName);
                    writer.append(':');
                    if (isSensitiveKey(paramName)) {
                        writer.appendRaw(MASKED_VALUE);
                    } else {
                        writeValue(writer, args[i], 0, visited);
                    }
                }
                writer.append('}');
            } else {
                writer.append('[');
                for (int i = 0; i < args.length && !writer.isTruncated(); i++) {
                    if (i > 0) {
                        writer.append(',');
                    }
                    writeValue(writer, args[i], 0, visited);
                }
                writer.append(']');
            }
            return writer.finish();
        } catch (Throwable ex) {
            return "[UNSERIALIZABLE_ARGS]";
        }
    }

    private void writeValue(BoundedJsonWriter writer,
                            Object value,
                            int depth,
                            IdentityHashMap<Object, Boolean> visited) {
        if (writer.isTruncated()) {
            return;
        }
        if (value == null) {
            writer.appendRaw("null");
            return;
        }
        if (value instanceof CharSequence cs) {
            writer.appendJsonString(cs);
            return;
        }
        if (value instanceof Number || value instanceof Boolean) {
            writer.appendRaw(value.toString());
            return;
        }
        if (value instanceof Character || value instanceof Enum<?> || value instanceof UUID
                || value instanceof TemporalAccessor || value instanceof Date || value instanceof Duration) {
            writer.appendJsonString(value.toString());
            return;
        }
        if (value instanceof byte[] bytes) {
            writer.appendJsonString("<byte[" + bytes.length + "]>");
            return;
        }
        if (value instanceof char[] chars) {
            writer.appendJsonString("<char[" + chars.length + "]>");
            return;
        }
        if (value instanceof InputStream || value instanceof OutputStream
                || value instanceof Reader || value instanceof Writer) {
            writer.appendJsonString("<" + value.getClass().getSimpleName() + ">");
            return;
        }
        if (isNonSerializableFrameworkType(value.getClass())) {
            writer.appendJsonString("<" + value.getClass().getSimpleName() + ">");
            return;
        }
        if (depth >= MAX_TRAVERSE_DEPTH) {
            writer.appendJsonString("<" + value.getClass().getSimpleName() + ">");
            return;
        }
        if (visited.containsKey(value)) {
            writer.appendJsonString("<CIRCULAR_REF>");
            return;
        }
        visited.put(value, Boolean.TRUE);
        try {
            if (value instanceof Map<?, ?> map) {
                writeMap(writer, map, depth + 1, visited);
            } else if (value instanceof Collection<?> col) {
                writeCollection(writer, col, depth + 1, visited);
            } else if (value.getClass().isArray()) {
                writeArray(writer, value, depth + 1, visited);
            } else {
                writePojo(writer, value, depth + 1, visited);
            }
        } finally {
            visited.remove(value);
        }
    }

    private void writeMap(BoundedJsonWriter writer,
                          Map<?, ?> map,
                          int depth,
                          IdentityHashMap<Object, Boolean> visited) {
        writer.append('{');
        int count = 0;
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (writer.isTruncated()) {
                break;
            }
            if (count > 0) {
                writer.append(',');
            }
            if (count >= MAX_COLLECTION_ELEMENTS) {
                writer.appendJsonString("...");
                writer.append(':');
                writer.appendJsonString("<" + (map.size() - count) + " more>");
                break;
            }
            String keyStr = entry.getKey() != null ? String.valueOf(entry.getKey()) : "null";
            writer.appendJsonString(keyStr);
            writer.append(':');
            if (isSensitiveKey(keyStr)) {
                writer.appendRaw(MASKED_VALUE);
            } else {
                writeValue(writer, entry.getValue(), depth, visited);
            }
            count++;
        }
        writer.append('}');
    }

    private void writeCollection(BoundedJsonWriter writer,
                                 Collection<?> col,
                                 int depth,
                                 IdentityHashMap<Object, Boolean> visited) {
        writer.append('[');
        int count = 0;
        for (Object item : col) {
            if (writer.isTruncated()) {
                break;
            }
            if (count > 0) {
                writer.append(',');
            }
            if (count >= MAX_COLLECTION_ELEMENTS) {
                writer.appendJsonString("<" + (col.size() - count) + " more>");
                break;
            }
            writeValue(writer, item, depth, visited);
            count++;
        }
        writer.append(']');
    }

    private void writeArray(BoundedJsonWriter writer,
                            Object array,
                            int depth,
                            IdentityHashMap<Object, Boolean> visited) {
        int len = Array.getLength(array);
        writer.append('[');
        for (int i = 0; i < len && !writer.isTruncated(); i++) {
            if (i > 0) {
                writer.append(',');
            }
            if (i >= MAX_COLLECTION_ELEMENTS) {
                writer.appendJsonString("<" + (len - i) + " more>");
                break;
            }
            writeValue(writer, Array.get(array, i), depth, visited);
        }
        writer.append(']');
    }

    private void writePojo(BoundedJsonWriter writer,
                           Object pojo,
                           int depth,
                           IdentityHashMap<Object, Boolean> visited) {
        Class<?> clazz = pojo.getClass();
        if (clazz.getName().startsWith("java.") || clazz.getName().startsWith("javax.") || clazz.getName().startsWith("jakarta.")) {
            writer.appendJsonString(String.valueOf(pojo));
            return;
        }
        PropertyDescriptor[] descriptors = BeanUtils.getPropertyDescriptors(clazz);
        if (descriptors.length == 0) {
            writer.appendJsonString(String.valueOf(pojo));
            return;
        }
        writer.append('{');
        int written = 0;
        for (PropertyDescriptor pd : descriptors) {
            if (writer.isTruncated()) {
                break;
            }
            String propName = pd.getName();
            Method readMethod = pd.getReadMethod();
            if ("class".equals(propName) || readMethod == null) {
                continue;
            }
            if (written > 0) {
                writer.append(',');
            }
            writer.appendJsonString(propName);
            writer.append(':');
            if (isSensitiveKey(propName) || hasFieldSensitiveAnnotation(clazz, propName, readMethod)) {
                writer.appendRaw(MASKED_VALUE);
            } else {
                try {
                    Object propVal = readMethod.invoke(pojo);
                    writeValue(writer, propVal, depth, visited);
                } catch (Throwable ex) {
                    writer.appendJsonString("<UNREADABLE>");
                }
            }
            written++;
        }
        if (written == 0 && !writer.isTruncated()) {
            // 如 Java record 或无 getter 的自定义对象，安全降级输出类型摘要
            writer.appendJsonString("_type");
            writer.append(':');
            writer.appendJsonString(clazz.getSimpleName());
        }
        writer.append('}');
    }

    private static boolean hasFieldSensitiveAnnotation(Class<?> clazz, String propName, Method readMethod) {
        if (readMethod.isAnnotationPresent(FieldSensitive.class)) {
            return true;
        }
        Class<?> current = clazz;
        while (current != null && current != Object.class) {
            try {
                Field field = current.getDeclaredField(propName);
                return field.isAnnotationPresent(FieldSensitive.class);
            } catch (NoSuchFieldException ignored) {
                current = current.getSuperclass();
            }
        }
        return false;
    }

    private static boolean isSensitiveKey(String key) {
        if (key == null || key.isEmpty()) {
            return false;
        }
        StringBuilder normalized = new StringBuilder(key.length());
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            if (c != '_' && c != '-' && c != ' ') {
                normalized.append(Character.toLowerCase(c));
            }
        }
        String norm = normalized.toString();
        if ("key".equals(norm)) {
            return true;
        }
        for (String token : SENSITIVE_KEY_TOKENS) {
            if (norm.contains(token)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isNonSerializableFrameworkType(Class<?> clazz) {
        String name = clazz.getName();
        return name.startsWith("jakarta.servlet.")
                || name.startsWith("javax.servlet.")
                || name.startsWith("org.springframework.web.multipart.")
                || name.startsWith("org.springframework.http.server.")
                || name.startsWith("org.springframework.core.io.");
    }

    /**
     * 有界 JSON 摘要写入器：达到上限字符数后立即停止追加，杜绝大入参内存分配
     */
    private static final class BoundedJsonWriter {

        private final int maxLength;
        private final StringBuilder sb;
        private boolean truncated;

        private BoundedJsonWriter(int maxLength) {
            this.maxLength = maxLength;
            this.sb = new StringBuilder(Math.min(maxLength + 32, 2048));
        }

        private boolean isTruncated() {
            return truncated;
        }

        private void append(char c) {
            if (truncated) {
                return;
            }
            if (sb.length() >= maxLength) {
                truncated = true;
                return;
            }
            sb.append(c);
        }

        private void appendRaw(String s) {
            if (truncated || s == null) {
                return;
            }
            int remaining = maxLength - sb.length();
            if (remaining <= 0) {
                truncated = true;
                return;
            }
            if (s.length() <= remaining) {
                sb.append(s);
            } else {
                sb.append(s, 0, remaining);
                truncated = true;
            }
        }

        private void appendJsonString(CharSequence cs) {
            append('"');
            for (int i = 0; i < cs.length() && !truncated; i++) {
                char c = cs.charAt(i);
                switch (c) {
                    case '"' -> appendRaw("\\\"");
                    case '\\' -> appendRaw("\\\\");
                    case '\b' -> appendRaw("\\b");
                    case '\f' -> appendRaw("\\f");
                    case '\n' -> appendRaw("\\n");
                    case '\r' -> appendRaw("\\r");
                    case '\t' -> appendRaw("\\t");
                    default -> {
                        if (c < 0x20) {
                            appendRaw(String.format(Locale.ROOT, "\\u%04x", (int) c));
                        } else {
                            append(c);
                        }
                    }
                }
            }
            append('"');
        }

        private String finish() {
            return truncated ? sb + TRUNCATED_SUFFIX : sb.toString();
        }
    }
}
