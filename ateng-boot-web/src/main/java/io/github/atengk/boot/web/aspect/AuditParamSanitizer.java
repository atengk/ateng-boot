package io.github.atengk.boot.web.aspect;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.core.util.JsonUtil;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpSession;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.ui.Model;
import org.springframework.ui.ModelMap;
import org.springframework.util.StringUtils;
import org.springframework.validation.BindingResult;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Reader;
import java.io.Writer;
import java.net.URI;
import java.net.URL;
import java.nio.file.Path;
import java.security.Principal;
import java.time.temporal.TemporalAccessor;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 审计日志切面出入参提取与敏感字段脱敏共享原语
 * <p>
 * 统一合并全局默认排除基线与注解级排除清单，对方法入参及响应出参实施：
 * 1. 忽略大小写且归一化驼峰/下划线/短横线（如 {@code accessToken}/{@code access_token}/{@code access-token}）的敏感字段掩码；
 * 2. 递归深度（{@value #MAX_RECURSION_DEPTH}）、集合/Map 条数（{@value #MAX_COLLECTION_ITEMS}）、单字符串长度（{@value #MAX_STRING_VALUE_LENGTH}）
 *    与 {@code byte[]} 占位硬上限保护，彻底杜绝深嵌套 StackOverflow 与大对象 OOM；
 * 3. 全量不可序列化/流式/敏感 Web 载体占位替换及环引用防御。
 * </p>
 *
 * @author Ateng
 * @since 2026-11-14
 */
final class AuditParamSanitizer {

    private static final String EXCLUDED_MASK = "[EXCLUDED]";
    private static final String CIRCULAR_REF_MASK = "[CIRCULAR_REF]";
    private static final String MAX_DEPTH_MASK = "[MAX_DEPTH_EXCEEDED]";
    private static final String TRUNCATED_SUFFIX = "...[truncated]";

    static final int MAX_RECURSION_DEPTH = 10;
    static final int MAX_COLLECTION_ITEMS = 100;
    static final int MAX_STRING_VALUE_LENGTH = 2048;

    private AuditParamSanitizer() {
    }

    /**
     * 提取连接点入参并结合全局默认基线与注解级 excludeParams 执行有界递归脱敏
     *
     * @param joinPoint          切入连接点
     * @param defaultExcludes    全局默认敏感参数名清单
     * @param annotationExcludes 注解显式指定的敏感参数名数组
     * @param objectMapper       Jackson 序列化器
     * @return 脱敏后的参数名值映射
     */
    static Map<String, Object> extractParams(ProceedingJoinPoint joinPoint,
                                             Collection<String> defaultExcludes,
                                             String[] annotationExcludes,
                                             ObjectMapper objectMapper) {
        if (joinPoint == null || !(joinPoint.getSignature() instanceof MethodSignature signature)) {
            return Collections.emptyMap();
        }
        String[] paramNames = signature.getParameterNames();
        Object[] args = joinPoint.getArgs();
        if (args == null || args.length == 0) {
            return Collections.emptyMap();
        }

        ObjectMapper mapper = objectMapper != null ? objectMapper : JsonUtil.getObjectMapper();
        Set<String> excludedSet = mergeExcludeParams(defaultExcludes, annotationExcludes);
        Set<Object> visited = Collections.newSetFromMap(new IdentityHashMap<>());

        Map<String, Object> paramMap = new LinkedHashMap<>(args.length);
        for (int i = 0; i < args.length; i++) {
            String rawName = (paramNames != null && i < paramNames.length && StringUtils.hasText(paramNames[i]))
                    ? paramNames[i].trim()
                    : "arg" + i;
            if (isExcludedKey(rawName, excludedSet)) {
                paramMap.put(rawName, EXCLUDED_MASK);
                continue;
            }
            paramMap.put(rawName, sanitizeArg(args[i], excludedSet, mapper, visited, 0));
        }
        return paramMap;
    }

    /**
     * 合并全局默认排除基线与注解显式排除参数列表（统一去除首尾空白、转小写并收录去分隔符紧凑形式，兼容 camelCase 与 snake_case）
     *
     * @param defaultExcludes    全局默认排除列表
     * @param annotationExcludes 注解级排除数组
     * @return 归一化后的排除键集合
     */
    static Set<String> mergeExcludeParams(Collection<String> defaultExcludes, String[] annotationExcludes) {
        Set<String> excludedSet = new HashSet<>();
        addNormalizedNames(excludedSet, defaultExcludes);
        if (annotationExcludes != null) {
            for (String item : annotationExcludes) {
                addNormalizedName(excludedSet, item);
            }
        }
        return excludedSet;
    }

    /**
     * 兼容双参数签名：对方法返回值执行大对象/流占位替换并安全序列化为 JSON 文本
     *
     * @param result       目标方法返回值
     * @param objectMapper Jackson 序列化器
     * @return 安全脱敏或占位后的展示文本
     */
    static String sanitizeResult(Object result, ObjectMapper objectMapper) {
        return sanitizeResult(result, null, null, false, objectMapper, 0);
    }

    /**
     * 对方法返回值执行大对象/流占位替换、可选敏感字段脱敏过滤、JSON 序列化及长度截断
     *
     * @param result             目标方法返回值
     * @param defaultExcludes    全局默认敏感参数名清单
     * @param annotationExcludes 注解级排除参数名数组
     * @param filterSensitive    是否对出参字段同步执行敏感键名掩码
     * @param objectMapper       Jackson 序列化器
     * @param maxLength          最大保留字符数（<= 0 表示不截断）
     * @return 安全脱敏并限长后的展示文本
     */
    static String sanitizeResult(Object result,
                                 Collection<String> defaultExcludes,
                                 String[] annotationExcludes,
                                 boolean filterSensitive,
                                 ObjectMapper objectMapper,
                                 int maxLength) {
        if (result == null) {
            return "null";
        }
        Object target = result;
        if (result instanceof ResponseEntity<?> entity) {
            Object body = entity.getBody();
            if (body == null) {
                return "[ResponseEntity: status=" + entity.getStatusCode().value() + ", body=null]";
            }
            target = body;
        }
        String placeholder = getSkipPlaceholder(target);
        if (placeholder != null) {
            return truncateText(placeholder, maxLength);
        }

        ObjectMapper mapper = objectMapper != null ? objectMapper : JsonUtil.getObjectMapper();
        Set<String> excludedSet = filterSensitive
                ? mergeExcludeParams(defaultExcludes, annotationExcludes)
                : Collections.emptySet();
        Set<Object> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Object sanitized = sanitizeArg(target, excludedSet, mapper, visited, 0);
        return truncateText(toJson(sanitized, mapper), maxLength);
    }

    /**
     * 将对象安全序列化为 JSON，失败时不透传原始对象 toString 以防敏感字段明文泄漏
     *
     * @param obj          待序列化对象
     * @param objectMapper Jackson 序列化器
     * @return JSON 文本或安全错误摘要占位符
     */
    static String toJson(Object obj, ObjectMapper objectMapper) {
        if (obj == null) {
            return "null";
        }
        ObjectMapper mapper = objectMapper != null ? objectMapper : JsonUtil.getObjectMapper();
        try {
            return mapper.writeValueAsString(obj);
        } catch (Exception e) {
            return "[JSON_SERIALIZE_ERROR:" + obj.getClass().getSimpleName() + "]";
        }
    }

    /**
     * 按最大长度安全截断文本（maxLength <= 0 时原样返回）
     */
    static String truncateText(String text, int maxLength) {
        if (text == null || maxLength <= 0 || text.length() <= maxLength) {
            return text;
        }
        if (maxLength <= TRUNCATED_SUFFIX.length()) {
            return text.substring(0, maxLength);
        }
        return text.substring(0, maxLength - TRUNCATED_SUFFIX.length()) + TRUNCATED_SUFFIX;
    }

    /**
     * 清洗日志单行输出中的控制字符（CR/LF/TAB），防止伪造日志行注入
     */
    static String sanitizeLogSingleLine(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        StringBuilder sb = null;
        int len = text.length();
        for (int i = 0; i < len; i++) {
            char c = text.charAt(i);
            if (c == '\r' || c == '\n' || c == '\u0000') {
                if (sb == null) {
                    sb = new StringBuilder(len);
                    sb.append(text, 0, i);
                }
                sb.append(' ');
            } else if (sb != null) {
                sb.append(c);
            }
        }
        return sb != null ? sb.toString() : text;
    }

    private static void addNormalizedNames(Set<String> target, Collection<String> source) {
        if (source == null || source.isEmpty()) {
            return;
        }
        for (String item : source) {
            addNormalizedName(target, item);
        }
    }

    private static void addNormalizedName(Set<String> target, String candidate) {
        if (candidate != null && !candidate.isBlank()) {
            String lower = candidate.trim().toLowerCase(Locale.ROOT);
            target.add(lower);
            String compact = compactKey(lower);
            if (!compact.isEmpty()) {
                target.add(compact);
            }
        }
    }

    private static boolean isExcludedKey(String rawKey, Set<String> excludedSet) {
        if (rawKey == null || excludedSet == null || excludedSet.isEmpty()) {
            return false;
        }
        String lower = rawKey.trim().toLowerCase(Locale.ROOT);
        if (excludedSet.contains(lower)) {
            return true;
        }
        return excludedSet.contains(compactKey(lower));
    }

    private static String compactKey(String lowerKey) {
        StringBuilder sb = new StringBuilder(lowerKey.length());
        for (int i = 0; i < lowerKey.length(); i++) {
            char c = lowerKey.charAt(i);
            if (c != '_' && c != '-') {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static Object sanitizeArg(Object arg,
                                      Set<String> excludedSet,
                                      ObjectMapper objectMapper,
                                      Set<Object> visited,
                                      int depth) {
        if (arg == null) {
            return null;
        }
        if (arg instanceof ResponseEntity<?> entity) {
            Object body = entity.getBody();
            if (body == null) {
                return "[ResponseEntity: status=" + entity.getStatusCode().value() + ", body=null]";
            }
            return sanitizeArg(body, excludedSet, objectMapper, visited, depth + 1);
        }
        String placeholder = getSkipPlaceholder(arg);
        if (placeholder != null) {
            return placeholder;
        }
        if (arg instanceof String str) {
            return truncateText(str, MAX_STRING_VALUE_LENGTH);
        }
        if (isPrimitiveOrBasic(arg)) {
            return arg;
        }
        if (depth >= MAX_RECURSION_DEPTH) {
            return MAX_DEPTH_MASK;
        }
        if (!visited.add(arg)) {
            return CIRCULAR_REF_MASK;
        }
        try {
            if (arg instanceof Map<?, ?> map) {
                return filterMap(map, excludedSet, objectMapper, visited, depth + 1);
            }
            if (arg instanceof Collection<?> col) {
                return sanitizeElements(col, col.size(), excludedSet, objectMapper, visited, depth + 1);
            }
            if (arg instanceof Object[] array) {
                return sanitizeElements(Arrays.asList(array), array.length, excludedSet, objectMapper, visited, depth + 1);
            }
            if (excludedSet.isEmpty()) {
                return arg;
            }
            try {
                @SuppressWarnings("unchecked")
                Map<String, Object> map = objectMapper.convertValue(arg, Map.class);
                if (map == null) {
                    return null;
                }
                return filterMap(map, excludedSet, objectMapper, visited, depth + 1);
            } catch (Exception e) {
                // 转换失败时严禁原样吐出原始 DTO，避免序列化或 toString() 泄露明文凭据
                return "[UNSERIALIZABLE:" + arg.getClass().getSimpleName() + "]";
            }
        } finally {
            visited.remove(arg);
        }
    }

    private static List<Object> sanitizeElements(Iterable<?> elements,
                                                 int totalSize,
                                                 Set<String> excludedSet,
                                                 ObjectMapper objectMapper,
                                                 Set<Object> visited,
                                                 int nextDepth) {
        int cap = Math.min(Math.max(0, totalSize), MAX_COLLECTION_ITEMS);
        List<Object> list = new ArrayList<>(cap + 1);
        int count = 0;
        for (Object item : elements) {
            if (count >= MAX_COLLECTION_ITEMS) {
                list.add("[...truncated, total=" + totalSize + "]");
                break;
            }
            list.add(sanitizeArg(item, excludedSet, objectMapper, visited, nextDepth));
            count++;
        }
        return list;
    }

    private static Map<Object, Object> filterMap(Map<?, ?> map,
                                                 Set<String> excludedSet,
                                                 ObjectMapper objectMapper,
                                                 Set<Object> visited,
                                                 int nextDepth) {
        if (map == null) {
            return Collections.emptyMap();
        }
        int cap = Math.min(map.size(), MAX_COLLECTION_ITEMS);
        Map<Object, Object> filtered = new LinkedHashMap<>(cap + 1);
        int count = 0;
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (count >= MAX_COLLECTION_ITEMS) {
                filtered.put("__truncated__", "total=" + map.size());
                break;
            }
            Object key = entry.getKey();
            if (key != null && isExcludedKey(key.toString(), excludedSet)) {
                filtered.put(key, EXCLUDED_MASK);
            } else {
                filtered.put(key, sanitizeArg(entry.getValue(), excludedSet, objectMapper, visited, nextDepth));
            }
            count++;
        }
        return filtered;
    }

    private static String getSkipPlaceholder(Object arg) {
        if (arg == null) {
            return null;
        }
        if (arg instanceof byte[] bytes) {
            return "[byte[], length=" + bytes.length + "]";
        }
        if (arg instanceof MultipartFile file) {
            return "[MultipartFile: name=" + file.getOriginalFilename() + ", size=" + file.getSize() + "]";
        }
        if (arg instanceof MultipartFile[] files) {
            return "[MultipartFile[], length=" + files.length + "]";
        }
        if (arg instanceof ServletRequest) {
            return "[HttpServletRequest]";
        }
        if (arg instanceof ServletResponse) {
            return "[HttpServletResponse]";
        }
        if (arg instanceof HttpSession) {
            return "[HttpSession]";
        }
        if (arg instanceof Cookie) {
            return "[Cookie]";
        }
        if (arg instanceof HttpHeaders) {
            return "[HttpHeaders]";
        }
        if (arg instanceof Principal) {
            return "[Principal]";
        }
        if (arg instanceof WebRequest) {
            return "[WebRequest]";
        }
        if (arg instanceof Model || arg instanceof ModelMap) {
            return "[Model]";
        }
        if (arg instanceof Resource resource) {
            return "[Resource: " + resource.getDescription() + "]";
        }
        if (arg instanceof ResponseBodyEmitter) {
            return "[" + arg.getClass().getSimpleName() + "]";
        }
        if (arg instanceof StreamingResponseBody) {
            return "[StreamingResponseBody]";
        }
        if (arg instanceof File || arg instanceof Path) {
            return "[File/Path]";
        }
        if (arg instanceof InputStream || arg instanceof OutputStream) {
            return "[Stream]";
        }
        if (arg instanceof Reader || arg instanceof Writer) {
            return "[Reader/Writer]";
        }
        if (arg instanceof BindingResult) {
            return "[BindingResult]";
        }
        return null;
    }

    private static boolean isPrimitiveOrBasic(Object arg) {
        Class<?> clazz = arg.getClass();
        return arg instanceof Number
                || arg instanceof Boolean
                || arg instanceof Character
                || arg instanceof TemporalAccessor
                || arg instanceof Date
                || arg instanceof UUID
                || arg instanceof URI
                || arg instanceof URL
                || arg instanceof Locale
                || clazz.isPrimitive()
                || clazz.isEnum()
                || (clazz.isArray() && clazz.getComponentType().isPrimitive());
    }
}
