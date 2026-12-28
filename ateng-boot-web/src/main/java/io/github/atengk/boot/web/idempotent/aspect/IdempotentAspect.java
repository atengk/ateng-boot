package io.github.atengk.boot.web.idempotent.aspect;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.introspect.Annotated;
import com.fasterxml.jackson.databind.introspect.AnnotationIntrospectorPair;
import com.fasterxml.jackson.databind.introspect.JacksonAnnotationIntrospector;
import com.fasterxml.jackson.databind.ser.std.StringSerializer;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import io.github.atengk.boot.core.annotation.FieldSensitive;
import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.DigestUtil;
import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.core.util.SpelUtil;
import io.github.atengk.boot.web.idempotent.annotation.Idempotent;
import io.github.atengk.boot.web.idempotent.properties.IdempotentProperties;
import io.github.atengk.boot.web.idempotent.store.IdempotentKeyStore;
import io.github.atengk.boot.web.idempotent.store.InMemoryIdempotentKeyStore;
import io.github.atengk.boot.web.util.IpUtil;
import io.github.atengk.boot.web.util.ServletUtil;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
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
import org.springframework.core.Ordered;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.ui.Model;
import org.springframework.ui.ModelMap;
import org.springframework.util.StringUtils;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.BindingResult;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.HandlerMapping;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.Method;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.Principal;
import java.util.Arrays;
import java.util.Collection;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

/**
 * 接口防重幂等 AOP 切面
 * <p>
 * 核心加固：
 * 1. 全量迁移至 Core 只读安全沙箱 {@link SpelUtil}（杜绝 RCE / ReDoS / 无界表达式缓存）；
 * 2. 依托每次请求唯一 {@code ownerToken} 实现原子比对解锁，杜绝超时后前序请求误删后序请求锁；
 * 3. 支持标准 {@code Idempotency-Key} 请求头模式（含 {@code headerRequired} Fail-Closed）、类级注解与 {@code delKeyOnSuccess}；
 * 4. 自动指纹包含租户、匿名 IP 隔离、原始数组全类型序列化、{@link MultipartFile} 有界流式内容摘要以及剥离 {@link FieldSensitive} 脱敏干扰的明文克隆 {@link ObjectMapper}；
 * 5. 实现 {@link DisposableBean} 确定性释放容灾内存存储，并完整保留 {@link CommonResultCode#REPEAT_SUBMIT} 国际化消息键。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-16
 */
@Aspect
public class IdempotentAspect implements Ordered, DisposableBean {

    /**
     * 切面优先级：置于限流之后，业务审计切面之前
     */
    public static final int ORDER = Ordered.HIGHEST_PRECEDENCE + 300;

    private static final Logger log = LoggerFactory.getLogger(IdempotentAspect.class);
    private static final int MAX_KEY_SEGMENT_LENGTH = 64;
    private static final int MULTIPART_DIGEST_BUFFER_SIZE = 8192;
    private static final Pattern UNSAFE_KEY_CHAR_PATTERN = Pattern.compile("[\\s\\p{Cntrl}:]+");

    private final IdempotentKeyStore keyStore;
    private final IdempotentProperties properties;
    private final ObjectMapper fingerprintMapper;
    private final Executor cleanupExecutor;
    private final AtomicReference<IdempotentKeyStore> fallbackStoreRef = new AtomicReference<>();

    public IdempotentAspect(IdempotentKeyStore keyStore, IdempotentProperties properties) {
        this(keyStore, properties, null, null);
    }

    public IdempotentAspect(IdempotentKeyStore keyStore,
                            IdempotentProperties properties,
                            ObjectProvider<ObjectMapper> objectMapperProvider) {
        this(keyStore, properties, objectMapperProvider, null);
    }

    public IdempotentAspect(IdempotentKeyStore keyStore,
                            IdempotentProperties properties,
                            ObjectProvider<ObjectMapper> objectMapperProvider,
                            ObjectProvider<Executor> taskExecutorProvider) {
        this.keyStore = Objects.requireNonNull(keyStore, "IdempotentKeyStore must not be null");
        this.properties = Objects.requireNonNull(properties, "IdempotentProperties must not be null");
        ObjectMapper baseMapper = objectMapperProvider != null
                ? objectMapperProvider.getIfAvailable(JsonUtil::getObjectMapper)
                : JsonUtil.getObjectMapper();
        this.fingerprintMapper = createNonDesensitizingMapper(baseMapper);
        this.cleanupExecutor = taskExecutorProvider != null ? taskExecutorProvider.getIfAvailable() : null;
    }

    /**
     * 克隆一个跳过 {@link FieldSensitive} 脱敏注解的专用指纹序列化器，
     * 防止不同手机号/身份证号经星号脱敏后产生相同哈希碰撞
     */
    private static ObjectMapper createNonDesensitizingMapper(ObjectMapper base) {
        ObjectMapper source = base != null ? base : new ObjectMapper();
        ObjectMapper clone = source.copy();
        JacksonAnnotationIntrospector bypassSensitive = new JacksonAnnotationIntrospector() {
            @Override
            public Object findSerializer(Annotated a) {
                if (a != null && a.hasAnnotation(FieldSensitive.class)) {
                    // 返回显式无脱敏序列化器以阻断 AnnotationIntrospectorPair 回落至次级 Introspector 的 @JsonSerialize
                    return a.getRawType() == String.class
                            ? new StringSerializer()
                            : ToStringSerializer.instance;
                }
                return super.findSerializer(a);
            }
        };
        clone.setAnnotationIntrospector(AnnotationIntrospectorPair.pair(
                bypassSensitive,
                clone.getSerializationConfig().getAnnotationIntrospector()
        ));
        return clone;
    }

    private IdempotentKeyStore getFallbackStore() {
        IdempotentKeyStore existing = fallbackStoreRef.get();
        if (existing != null) {
            return existing;
        }
        IdempotentProperties.InMemory inMem = properties.getInMemory() != null
                ? properties.getInMemory()
                : new IdempotentProperties.InMemory();
        IdempotentKeyStore created = new InMemoryIdempotentKeyStore(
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
        IdempotentKeyStore fallbackStore = fallbackStoreRef.getAndSet(null);
        if (fallbackStore instanceof DisposableBean disposable) {
            disposable.destroy();
        }
    }

    @Override
    public int getOrder() {
        return ORDER;
    }

    @Pointcut("@annotation(io.github.atengk.boot.web.idempotent.annotation.Idempotent) || @within(io.github.atengk.boot.web.idempotent.annotation.Idempotent)")
    public void idempotentPointcut() {
    }

    @Around("idempotentPointcut()")
    public Object aroundPointcut(ProceedingJoinPoint joinPoint) throws Throwable {
        Idempotent idempotent = resolveAnnotation(joinPoint);
        if (idempotent == null) {
            return joinPoint.proceed();
        }
        return around(joinPoint, idempotent);
    }

    /**
     * 环绕执行幂等防重校验（保留双参公共方法签名为直接单测与显式织入提供完全向后兼容）
     *
     * @param joinPoint  切入连接点
     * @param idempotent 生效的 {@link Idempotent} 注解
     * @return 目标方法返回值
     * @throws Throwable 业务异常或重复提交异常
     */
    public Object around(ProceedingJoinPoint joinPoint, Idempotent idempotent) throws Throwable {
        if (idempotent == null) {
            return joinPoint.proceed();
        }
        if (idempotent.timeout() <= 0) {
            throw new IllegalArgumentException("Idempotent timeout must be positive: " + idempotent.timeout());
        }

        String fullKey = resolveFullKey(joinPoint, idempotent);
        String ownerToken = IdUtil.fastSimpleUUID();

        // 1. 尝试原子加锁抢占（支持底层驱动故障时的 failOpen 降级）
        boolean acquired;
        boolean usedFallback = false;
        try {
            acquired = acquireLock(keyStore, fullKey, ownerToken, idempotent);
        } catch (Exception ex) {
            if (properties.isFailOpen()) {
                log.warn("Idempotent keyStore execution failed, falling back to in-memory store due to failOpen=true, key: {}",
                        sanitizeLogValue(fullKey), ex);
                usedFallback = true;
                acquired = acquireLock(getFallbackStore(), fullKey, ownerToken, idempotent);
            } else {
                throw ex;
            }
        }

        if (!acquired) {
            log.warn("Idempotent check blocked duplicate request on key [{}]", sanitizeLogValue(fullKey));
            if (StringUtils.hasText(idempotent.message())) {
                throw new BusinessException(CommonResultCode.REPEAT_SUBMIT.getCode(), idempotent.message());
            }
            // 保留 CommonResultCode 国际化 messageKey
            throw new BusinessException(CommonResultCode.REPEAT_SUBMIT);
        }

        // 2. 执行业务方法，全生命周期管控（异常按配置释放，成功按 delKeyOnSuccess 可选释放）
        boolean failed = false;
        try {
            return joinPoint.proceed();
        } catch (Throwable ex) {
            failed = true;
            throw ex;
        } finally {
            boolean shouldUnlock = (failed && idempotent.delKeyOnException())
                    || (!failed && idempotent.delKeyOnSuccess());
            if (shouldUnlock) {
                releaseLockSafely(usedFallback, fullKey, ownerToken);
            }
        }
    }

    private static boolean acquireLock(IdempotentKeyStore store, String key, String ownerToken, Idempotent idempotent) {
        if (store.supportsOwnerToken()) {
            return store.tryLock(key, ownerToken, idempotent.timeout(), idempotent.timeUnit());
        }
        return store.tryLock(key, idempotent.timeout(), idempotent.timeUnit());
    }

    private void releaseLockSafely(boolean usedFallback, String fullKey, String ownerToken) {
        try {
            IdempotentKeyStore target = usedFallback ? getFallbackStore() : keyStore;
            if (target.supportsOwnerToken()) {
                target.unlock(fullKey, ownerToken);
            } else {
                target.unlock(fullKey);
            }
            log.debug("Idempotent lock released on key [{}]", sanitizeLogValue(fullKey));
        } catch (Exception unlockEx) {
            if (!usedFallback && properties.isFailOpen()) {
                log.warn("Idempotent keyStore unlock failed, attempting fallback unlock due to failOpen=true, key: {}",
                        sanitizeLogValue(fullKey), unlockEx);
                IdempotentKeyStore fallback = fallbackStoreRef.get();
                if (fallback != null) {
                    if (fallback.supportsOwnerToken()) {
                        fallback.unlock(fullKey, ownerToken);
                    } else {
                        fallback.unlock(fullKey);
                    }
                }
            } else {
                log.error("Failed to release idempotent lock, key: {}", sanitizeLogValue(fullKey), unlockEx);
            }
        }
    }

    private Idempotent resolveAnnotation(ProceedingJoinPoint joinPoint) {
        MethodSignature signature = (MethodSignature) joinPoint.getSignature();
        Method method = signature.getMethod();
        Class<?> targetClass = joinPoint.getTarget() != null ? joinPoint.getTarget().getClass() : signature.getDeclaringType();
        Method specificMethod = AopUtils.getMostSpecificMethod(method, targetClass);
        Idempotent methodAnn = AnnotatedElementUtils.findMergedAnnotation(specificMethod, Idempotent.class);
        if (methodAnn != null) {
            return methodAnn;
        }
        if (!Objects.equals(specificMethod, method)) {
            methodAnn = AnnotatedElementUtils.findMergedAnnotation(method, Idempotent.class);
            if (methodAnn != null) {
                return methodAnn;
            }
        }
        return targetClass != null ? AnnotatedElementUtils.findMergedAnnotation(targetClass, Idempotent.class) : null;
    }

    /**
     * 解析生成完整幂等键（优先级：请求头 header > SpEL key > 自动请求特征指纹）
     */
    private String resolveFullKey(ProceedingJoinPoint joinPoint, Idempotent idempotent) {
        String businessKey = null;

        // 1. 请求头标准幂等键模式（如 Idempotency-Key）
        if (StringUtils.hasText(idempotent.header())) {
            String headerName = idempotent.header().trim();
            String headerVal = ServletUtil.getHeader(headerName);
            if (StringUtils.hasText(headerVal)) {
                businessKey = "hdr:" + headerName.toLowerCase(Locale.ROOT) + ":" + sanitizeKeySegment(headerVal.trim());
            } else if (idempotent.headerRequired()) {
                throw new BusinessException(CommonResultCode.BAD_REQUEST,
                        "缺少必要的幂等请求头: " + headerName);
            }
        }

        // 2. SpEL 业务键模式（走 Core SpelUtil 只读安全沙箱）
        if (businessKey == null) {
            if (StringUtils.hasText(idempotent.key())) {
                businessKey = sanitizeKeySegment(evaluateSpelKey(joinPoint, idempotent.key()));
            } else {
                businessKey = generateAutoFingerprint(joinPoint);
            }
        }

        StringBuilder sb = new StringBuilder();
        if (StringUtils.hasText(properties.getKeyPrefix())) {
            sb.append(properties.getKeyPrefix());
        }
        if (StringUtils.hasText(idempotent.prefix())) {
            sb.append(idempotent.prefix());
        }
        sb.append(businessKey);
        return sb.toString();
    }

    /**
     * 基于 Core 安全只读 {@link SpelUtil} 计算业务幂等键
     */
    private String evaluateSpelKey(ProceedingJoinPoint joinPoint, String spelExpression) {
        MethodSignature signature = (MethodSignature) joinPoint.getSignature();
        Class<?> targetClass = joinPoint.getTarget() != null ? joinPoint.getTarget().getClass() : signature.getDeclaringType();
        Method method = AopUtils.getMostSpecificMethod(signature.getMethod(), targetClass);
        Object[] args = joinPoint.getArgs();

        try {
            Object value = SpelUtil.evaluateMethod(null, method, args, spelExpression, Object.class);
            if (value == null || value.toString().isBlank()) {
                throw new BusinessException(CommonResultCode.BAD_REQUEST.getCode(),
                        "幂等键表达式计算结果为空: " + spelExpression);
            }
            return value.toString().trim();
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST.getCode(),
                    "解析幂等键 SpEL 表达式失败: " + spelExpression, e);
        }
    }

    /**
     * 生成通用防抖自动指纹（TenantId + 规范化路由 + Method + UserId/匿名IP + 请求明文参数 SHA-256）
     */
    private String generateAutoFingerprint(ProceedingJoinPoint joinPoint) {
        HttpServletRequest request = ServletUtil.getRequest();
        String route = resolveRouteIdentifier(request, joinPoint);
        String method = request != null && StringUtils.hasText(request.getMethod()) ? request.getMethod() : "POST";
        String tenantId = TenantContextHolder.getTenantId();
        String safeTenant = StringUtils.hasText(tenantId) ? tenantId.trim() : "default";
        String actor = resolveActorIdentity(request);

        StringBuilder paramContent = new StringBuilder();
        Object[] args = joinPoint.getArgs();
        if (args != null) {
            for (Object arg : args) {
                if (shouldSkipFingerprintArg(arg)) {
                    continue;
                }
                paramContent.append(stringifyArg(arg)).append(';');
            }
        }

        String raw = safeTenant + "#" + method + "#" + route + "#" + actor + "#" + paramContent;
        return DigestUtil.sha256Hex(raw);
    }

    private static String resolveRouteIdentifier(HttpServletRequest request, ProceedingJoinPoint joinPoint) {
        if (request != null) {
            Object bestPattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
            if (bestPattern != null && StringUtils.hasText(bestPattern.toString())) {
                return bestPattern.toString();
            }
            String normalized = ServletUtil.resolveNormalizedPath(request);
            if (StringUtils.hasText(normalized)) {
                return normalized;
            }
        }
        return joinPoint.getSignature().toShortString();
    }

    private static String resolveActorIdentity(HttpServletRequest request) {
        String user = UserContextHolder.get();
        if (StringUtils.hasText(user)) {
            return "user:" + user.trim();
        }
        String ip = IpUtil.getClientIp(request);
        return StringUtils.hasText(ip) ? ("anon_ip:" + ip) : "anonymous";
    }

    private static boolean shouldSkipFingerprintArg(Object arg) {
        return arg == null
                || arg instanceof ServletRequest
                || arg instanceof ServletResponse
                || arg instanceof BindingResult
                || arg instanceof InputStream
                || arg instanceof OutputStream
                || arg instanceof Reader
                || arg instanceof Writer
                || arg instanceof HttpSession
                || arg instanceof Cookie
                || arg instanceof HttpHeaders
                || arg instanceof Principal
                || arg instanceof WebRequest
                || arg instanceof Model
                || arg instanceof ModelMap;
    }

    /**
     * 将入参稳健序列化为明文特征字符串（支持全部原始数组、{@link MultipartFile} 有界流式摘要，并基于剥离 {@link FieldSensitive} 的克隆 Mapper 避免脱敏碰撞）
     */
    private String stringifyArg(Object arg) {
        if (arg == null) {
            return "null";
        }
        if (arg instanceof MultipartFile file) {
            return stringifyMultipartFile(file);
        }
        if (arg instanceof MultipartFile[] files) {
            return stringifyMultipartArray(files);
        }
        if (arg instanceof Collection<?> collection && containsMultipartFile(collection)) {
            return stringifyMultipartCollection(collection);
        }
        if (arg instanceof byte[] arr) {
            return "bytes:" + DigestUtil.sha256Hex(arr);
        }
        if (arg instanceof int[] arr) {
            return Arrays.toString(arr);
        }
        if (arg instanceof long[] arr) {
            return Arrays.toString(arr);
        }
        if (arg instanceof short[] arr) {
            return Arrays.toString(arr);
        }
        if (arg instanceof double[] arr) {
            return Arrays.toString(arr);
        }
        if (arg instanceof float[] arr) {
            return Arrays.toString(arr);
        }
        if (arg instanceof boolean[] arr) {
            return Arrays.toString(arr);
        }
        if (arg instanceof char[] arr) {
            return new String(arr);
        }
        if (arg instanceof Object[] objArray) {
            if (containsMultipartFile(objArray)) {
                StringBuilder sb = new StringBuilder("array:[");
                for (int i = 0; i < objArray.length; i++) {
                    if (i > 0) {
                        sb.append(',');
                    }
                    sb.append(stringifyArg(objArray[i]));
                }
                return sb.append(']').toString();
            }
            try {
                return fingerprintMapper.writeValueAsString(objArray);
            } catch (Exception ignored) {
                return Arrays.deepToString(objArray);
            }
        }
        if (arg instanceof CharSequence || arg instanceof Number || arg instanceof Boolean) {
            return arg.toString();
        }
        try {
            return fingerprintMapper.writeValueAsString(arg);
        } catch (Exception ignored) {
            return arg.toString();
        }
    }

    /**
     * 生成单个 {@link MultipartFile} 的稳定特征指纹（元数据 + 有界 8KB 分块流式 SHA-256 摘要）。
     * <p>
     * 超过 {@link IdempotentProperties#getMaxMultipartFingerprintSize()} 或配置为 {@code 0B}，或底层流不可读时，
     * 安全降级为仅基于文件名、大小与 Content-Type 的元数据指纹，避免 OOM 并不阻断正常文件上传。
     * </p>
     */
    private String stringifyMultipartFile(MultipartFile file) {
        if (file == null) {
            return "multipart:null";
        }
        String filename = StringUtils.hasText(file.getOriginalFilename()) ? file.getOriginalFilename().trim() : "unknown";
        long size = file.getSize();
        String contentType = StringUtils.hasText(file.getContentType()) ? file.getContentType().trim() : "";
        String metadata = "multipart:" + filename + ":" + size + ":" + contentType;

        if (file.isEmpty()) {
            return metadata + ":empty";
        }

        DataSize limit = properties.getMaxMultipartFingerprintSize();
        long maxBytes = limit != null ? limit.toBytes() : 0L;
        if (maxBytes <= 0L) {
            return metadata + ":digest_disabled";
        }
        if (size > maxBytes) {
            return metadata + ":size_exceeded";
        }

        try (InputStream inputStream = file.getInputStream()) {
            if (inputStream == null) {
                return metadata + ":stream_unavailable";
            }
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[MULTIPART_DIGEST_BUFFER_SIZE];
            long totalRead = 0L;
            int read;
            while ((read = inputStream.read(buffer)) != -1) {
                totalRead += read;
                if (totalRead > maxBytes) {
                    return metadata + ":size_exceeded";
                }
                digest.update(buffer, 0, read);
            }
            return metadata + ":" + HexFormat.of().formatHex(digest.digest());
        } catch (IOException ex) {
            log.warn("读取上传文件流计算幂等指纹失败，已降级使用文件元数据指纹: filename={}",
                    sanitizeLogValue(filename), ex);
            return metadata + ":stream_unavailable";
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("JDK SHA-256 摘要算法不可用", ex);
        }
    }

    private String stringifyMultipartArray(MultipartFile[] files) {
        StringBuilder sb = new StringBuilder("multipart_array:[");
        for (int i = 0; i < files.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(stringifyMultipartFile(files[i]));
        }
        return sb.append(']').toString();
    }

    private String stringifyMultipartCollection(Collection<?> collection) {
        StringBuilder sb = new StringBuilder("multipart_collection:[");
        boolean first = true;
        for (Object item : collection) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append(stringifyArg(item));
        }
        return sb.append(']').toString();
    }

    private static boolean containsMultipartFile(Collection<?> collection) {
        for (Object item : collection) {
            if (item instanceof MultipartFile || item instanceof MultipartFile[]) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsMultipartFile(Object[] array) {
        for (Object item : array) {
            if (item instanceof MultipartFile || item instanceof MultipartFile[]) {
                return true;
            }
        }
        return false;
    }

    private static String sanitizeKeySegment(String raw) {
        if (raw.length() > MAX_KEY_SEGMENT_LENGTH) {
            return "sha256:" + DigestUtil.sha256Hex(raw);
        }
        return UNSAFE_KEY_CHAR_PATTERN.matcher(raw).replaceAll("_");
    }

    private static String sanitizeLogValue(String value) {
        return value == null ? "" : value.replace('\r', '_').replace('\n', '_');
    }
}
