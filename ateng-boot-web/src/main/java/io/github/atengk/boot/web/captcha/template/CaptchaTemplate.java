package io.github.atengk.boot.web.captcha.template;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.web.captcha.enums.CaptchaCharType;
import io.github.atengk.boot.web.captcha.enums.CaptchaType;
import io.github.atengk.boot.web.captcha.model.CaptchaResult;
import io.github.atengk.boot.web.captcha.properties.CaptchaProperties;
import io.github.atengk.boot.web.captcha.renderer.CaptchaRenderer;
import io.github.atengk.boot.web.captcha.store.CaptchaStore;
import io.github.atengk.boot.web.captcha.store.InMemoryCaptchaStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * 图形验证码全生命周期编程式门面
 * <p>
 * 核心加固：
 * 1. 使用密码学安全随机数 CSPRNG（{@link IdUtil#simpleUUID()}）生成不可预测 {@code captchaKey}；
 * 2. 对外部传入的 {@code captchaKey}、{@code scene} 与 {@code code} 执行严格字符集与长度校验，杜绝 Redis 键注入与跨业务串用；
 * 3. 核验采用恒定时间比对（{@link MessageDigest#isEqual}）+ {@link String#strip()} + {@link Locale#ROOT}；
 * 4. 新增业务场景（{@code scene}）隔离重载、可选多租户隔离（{@code tenant-isolated}）与可配最大尝试次数（{@code max-attempts}）。
 * </p>
 *
 * @author Ateng
 * @since 2026-11-17
 */
public class CaptchaTemplate implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(CaptchaTemplate.class);
    private static final String DEFAULT_KEY_PREFIX = "captcha:";
    private static final int MAX_CHAR_LENGTH = 20;
    private static final int MAX_CODE_LENGTH = 64;
    private static final String MULTI_ATTEMPT_PREFIX = "v2|";
    private static final Pattern SAFE_KEY_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{1,64}$");
    private static final Pattern SAFE_SCENE_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{1,32}$");

    private final CaptchaStore captchaStore;
    private final CaptchaRenderer captchaRenderer;
    private final CaptchaProperties properties;
    private final Executor cleanupExecutor;
    private final SecureRandom random = new SecureRandom();
    private final AtomicReference<InMemoryCaptchaStore> fallbackStoreRef = new AtomicReference<>();

    public CaptchaTemplate(CaptchaStore captchaStore,
                           CaptchaRenderer captchaRenderer,
                           CaptchaProperties properties) {
        this(captchaStore, captchaRenderer, properties, null);
    }

    public CaptchaTemplate(CaptchaStore captchaStore,
                           CaptchaRenderer captchaRenderer,
                           CaptchaProperties properties,
                           Executor cleanupExecutor) {
        this.captchaStore = Objects.requireNonNull(captchaStore, "CaptchaStore must not be null");
        this.captchaRenderer = Objects.requireNonNull(captchaRenderer, "CaptchaRenderer must not be null");
        this.properties = Objects.requireNonNull(properties, "CaptchaProperties must not be null");
        this.cleanupExecutor = cleanupExecutor;
    }

    /**
     * 按全局默认配置生成图形验证码
     *
     * @return 图形验证码结果（包含随机 key、Base64 Data URL 与有效秒数）
     */
    public CaptchaResult generate() {
        return generate(properties.getType(), null);
    }

    /**
     * 按指定业务场景生成图形验证码（如 {@code "login"}、{@code "sms-send"}，不同场景键空间严格隔离）
     *
     * @param scene 业务场景标识（仅允许字母、数字、下划线与短横线，最长 32 字符；可为 null）
     * @return 图形验证码结果
     */
    public CaptchaResult generate(String scene) {
        return generate(properties.getType(), scene);
    }

    /**
     * 按指定内容模式生成图形验证码
     *
     * @param type 验证码内容模式（{@code CHAR} 随机字符或 {@code MATH} 简单算术）
     * @return 图形验证码结果
     */
    public CaptchaResult generate(CaptchaType type) {
        return generate(type, null);
    }

    /**
     * 按指定内容模式与业务场景生成图形验证码
     *
     * @param type  验证码内容模式
     * @param scene 业务场景标识（可为 null）
     * @return 图形验证码结果
     */
    public CaptchaResult generate(CaptchaType type, String scene) {
        Duration expire = properties.getExpire();
        if (expire == null || expire.isZero() || expire.isNegative()) {
            throw new IllegalArgumentException("Captcha expire must be positive");
        }
        String normalizedScene;
        try {
            normalizedScene = validateOptionalScene(scene);
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST, "图形验证码场景标识非法", ex);
        }

        CaptchaType effectiveType = type != null ? type : CaptchaType.CHAR;
        CaptchaPayload payload = switch (effectiveType) {
            case CHAR -> buildCharPayload();
            case MATH -> buildMathPayload();
        };

        String imageBase64 = captchaRenderer.render(payload.displayText(), properties);
        // 使用 CSPRNG 强随机 UUID 作为 captchaKey，彻底杜绝可预测弱随机枚举
        String captchaKey = IdUtil.simpleUUID();
        String fullKey = buildFullKey(normalizedScene, captchaKey);
        String storedValue = encodeStoredAnswer(payload.answer(), expire);

        executeStore("save", fullKey, store -> {
            store.save(fullKey, storedValue, expire);
            return null;
        });
        long expireSeconds = Math.max(1L, expire.toSeconds());
        return new CaptchaResult(captchaKey, imageBase64, expireSeconds);
    }

    /**
     * 校验图形验证码并返回布尔结果（默认一次一密，或在 {@code max-attempts > 1} 时允许受限重试）
     *
     * @param captchaKey 验证码唯一键
     * @param code       用户提交的验证码文本或算术结果
     * @return 校验通过返回 {@code true}，入参非法、已失效或错误返回 {@code false}
     */
    public boolean verify(String captchaKey, String code) {
        return verify(null, captchaKey, code);
    }

    /**
     * 按业务场景隔离校验图形验证码并返回布尔结果
     *
     * @param scene      业务场景标识（须与生成时一致）
     * @param captchaKey 验证码唯一键
     * @param code       用户提交的验证码文本或算术结果
     * @return 校验通过返回 {@code true}，否则返回 {@code false}
     */
    public boolean verify(String scene, String captchaKey, String code) {
        if (captchaKey == null || code == null) {
            return false;
        }
        String trimmedKey = captchaKey.strip();
        String trimmedCode = code.strip();
        if (trimmedKey.isEmpty() || trimmedCode.isEmpty() || trimmedCode.length() > MAX_CODE_LENGTH
                || !SAFE_KEY_PATTERN.matcher(trimmedKey).matches()) {
            return false;
        }
        String normalizedScene;
        try {
            normalizedScene = validateOptionalScene(scene);
        } catch (IllegalArgumentException ex) {
            return false;
        }
        String fullKey = buildFullKey(normalizedScene, trimmedKey);
        String stored = getAndDeleteWithFallback(fullKey);
        if (stored == null) {
            return false;
        }
        return verifyAndHandleAttempts(fullKey, stored, trimmedCode);
    }

    /**
     * 校验图形验证码，不通过时直接抛出语义化 {@link BusinessException}
     *
     * @param captchaKey 验证码唯一键
     * @param code       用户提交的验证码文本或算术结果
     */
    public void verifyOrThrow(String captchaKey, String code) {
        verifyOrThrow(null, captchaKey, code);
    }

    /**
     * 按业务场景隔离校验图形验证码，不通过时抛出语义化 {@link BusinessException}
     *
     * @param scene      业务场景标识（须与生成时一致）
     * @param captchaKey 验证码唯一键
     * @param code       用户提交的验证码文本或算术结果
     */
    public void verifyOrThrow(String scene, String captchaKey, String code) {
        if (captchaKey == null || captchaKey.isBlank() || code == null || code.isBlank()) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST, "图形验证码不能为空");
        }
        String trimmedKey = captchaKey.strip();
        String trimmedCode = code.strip();
        if (trimmedCode.length() > MAX_CODE_LENGTH || !SAFE_KEY_PATTERN.matcher(trimmedKey).matches()) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST, "图形验证码格式非法，请刷新重试");
        }
        String normalizedScene;
        try {
            normalizedScene = validateOptionalScene(scene);
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST, "图形验证码场景标识非法", ex);
        }
        String fullKey = buildFullKey(normalizedScene, trimmedKey);
        String stored = getAndDeleteWithFallback(fullKey);
        if (stored == null) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST, "图形验证码已失效，请刷新重试");
        }
        if (!verifyAndHandleAttempts(fullKey, stored, trimmedCode)) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST, "图形验证码错误，请刷新重试");
        }
    }

    /**
     * 主动失效并删除指定验证码键（对称生命周期清理契约）
     *
     * @param captchaKey 验证码唯一键
     */
    public void invalidate(String captchaKey) {
        invalidate(null, captchaKey);
    }

    /**
     * 按业务场景主动失效并删除指定验证码键
     *
     * @param scene      业务场景标识（可为 null）
     * @param captchaKey 验证码唯一键
     */
    public void invalidate(String scene, String captchaKey) {
        if (captchaKey == null || captchaKey.isBlank()) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST, "图形验证码键不能为空");
        }
        String trimmedKey = captchaKey.strip();
        if (!SAFE_KEY_PATTERN.matcher(trimmedKey).matches()) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST, "图形验证码键格式非法");
        }
        String normalizedScene;
        try {
            normalizedScene = validateOptionalScene(scene);
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST, "图形验证码场景标识非法", ex);
        }
        String fullKey = buildFullKey(normalizedScene, trimmedKey);
        executeStore("delete", fullKey, store -> {
            store.delete(fullKey);
            return null;
        });
        // 主存储已恢复时同步清理历史降级残留
        InMemoryCaptchaStore fallback = fallbackStoreRef.get();
        if (properties.isFailOpen() && fallback != null) {
            fallback.delete(fullKey);
        }
    }

    private String encodeStoredAnswer(String answer, Duration expire) {
        int maxAttempts = Math.max(1, properties.getMaxAttempts());
        if (maxAttempts <= 1) {
            return answer;
        }
        long expireAtMillis = System.currentTimeMillis() + Math.max(1L, expire.toMillis());
        return MULTI_ATTEMPT_PREFIX + maxAttempts + "|" + expireAtMillis + "|" + answer;
    }

    private boolean verifyAndHandleAttempts(String fullKey, String rawStored, String userCode) {
        if (!rawStored.startsWith(MULTI_ATTEMPT_PREFIX)) {
            return constantTimeMatches(userCode, rawStored);
        }
        // 格式：v2|<remainingAttempts>|<expireAtMillis>|<answer>
        String rest = rawStored.substring(MULTI_ATTEMPT_PREFIX.length());
        int p1 = rest.indexOf('|');
        int p2 = p1 > 0 ? rest.indexOf('|', p1 + 1) : -1;
        if (p1 <= 0 || p2 <= p1 + 1) {
            return constantTimeMatches(userCode, rawStored);
        }
        int remaining;
        long expireAtMillis;
        try {
            remaining = Integer.parseInt(rest.substring(0, p1));
            expireAtMillis = Long.parseLong(rest.substring(p1 + 1, p2));
        } catch (NumberFormatException ex) {
            return false;
        }
        String expectedAnswer = rest.substring(p2 + 1);
        if (System.currentTimeMillis() >= expireAtMillis) {
            return false;
        }
        if (constantTimeMatches(userCode, expectedAnswer)) {
            return true;
        }
        // 允许剩余重试次数时回写递减计数（已原子删后再写，无并发重放风险）
        int nextRemaining = remaining - 1;
        long remainingTtlMillis = expireAtMillis - System.currentTimeMillis();
        if (nextRemaining > 0 && remainingTtlMillis > 0L) {
            String nextStored = MULTI_ATTEMPT_PREFIX + nextRemaining + "|" + expireAtMillis + "|" + expectedAnswer;
            try {
                executeStore("save", fullKey, store -> {
                    store.save(fullKey, nextStored, Duration.ofMillis(remainingTtlMillis));
                    return null;
                });
            } catch (Exception ex) {
                log.warn("Captcha remaining-attempt writeback failed for key [{}]: {}", fullKey, ex.getMessage());
            }
        }
        return false;
    }

    private CaptchaPayload buildCharPayload() {
        int length = properties.getLength();
        if (length <= 0 || length > MAX_CHAR_LENGTH) {
            throw new IllegalArgumentException("Captcha length must be between 1 and " + MAX_CHAR_LENGTH);
        }
        CaptchaCharType charType = properties.getCharType() != null
                ? properties.getCharType()
                : CaptchaCharType.ALPHANUMERIC_SAFE;
        String alphabet = charType.getAlphabet();
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append(alphabet.charAt(random.nextInt(alphabet.length())));
        }
        String code = sb.toString();
        return new CaptchaPayload(code, code);
    }

    private CaptchaPayload buildMathPayload() {
        String configuredOps = properties.getMathOperators();
        StringBuilder validOps = new StringBuilder();
        if (configuredOps != null) {
            for (int i = 0; i < configuredOps.length(); i++) {
                char op = configuredOps.charAt(i);
                if (op == '+' || op == '-' || op == '*') {
                    validOps.append(op);
                }
            }
        }
        if (validOps.isEmpty()) {
            throw new IllegalArgumentException("Captcha mathOperators must contain at least one of '+', '-', '*'");
        }

        int left = 1 + random.nextInt(9);
        int right = 1 + random.nextInt(9);
        char op = validOps.charAt(random.nextInt(validOps.length()));
        if (op == '-' && left < right) {
            int tmp = left;
            left = right;
            right = tmp;
        }
        int answer = switch (op) {
            case '+' -> left + right;
            case '-' -> left - right;
            case '*' -> left * right;
            default -> throw new IllegalStateException("Unexpected math operator: " + op);
        };
        return new CaptchaPayload(left + String.valueOf(op) + right + "=?", String.valueOf(answer));
    }

    /**
     * 恒定时间字符比对（杜绝时序侧信道与土耳其语 Locale 大小写陷阱）
     */
    private boolean constantTimeMatches(String input, String expected) {
        if (input == null || expected == null) {
            return false;
        }
        String left = properties.isIgnoreCase() ? input.toLowerCase(Locale.ROOT) : input;
        String right = properties.isIgnoreCase() ? expected.toLowerCase(Locale.ROOT) : expected;
        return MessageDigest.isEqual(
                left.getBytes(StandardCharsets.UTF_8),
                right.getBytes(StandardCharsets.UTF_8)
        );
    }

    private static String validateOptionalScene(String scene) {
        if (scene == null || scene.isBlank()) {
            return null;
        }
        String trimmed = scene.strip();
        if (!SAFE_SCENE_PATTERN.matcher(trimmed).matches()) {
            throw new IllegalArgumentException("Captcha scene must match [A-Za-z0-9_-]{1,32}: " + trimmed);
        }
        return trimmed.toLowerCase(Locale.ROOT);
    }

    private String buildFullKey(String normalizedScene, String captchaKey) {
        String configuredPrefix = properties.getKeyPrefix();
        String prefix = (configuredPrefix != null && !configuredPrefix.isBlank())
                ? configuredPrefix.trim()
                : DEFAULT_KEY_PREFIX;
        StringBuilder sb = new StringBuilder(prefix.length() + captchaKey.length() + 32);
        sb.append(prefix);
        if (properties.isTenantIsolated()) {
            String tenantId = TenantContextHolder.getTenantId();
            String safeTenant = (tenantId != null && !tenantId.isBlank()) ? tenantId.trim() : "default";
            sb.append("t:").append(safeTenant).append(':');
        }
        if (normalizedScene != null) {
            sb.append("s:").append(normalizedScene).append(':');
        }
        sb.append(captchaKey);
        return sb.toString();
    }

    private String getAndDeleteWithFallback(String fullKey) {
        String stored = executeStore("getAndDelete", fullKey, store -> store.getAndDelete(fullKey));
        if (stored != null) {
            return stored;
        }
        // 若生成阶段因主存储短暂故障写入了内存兜底、核验前主存储已恢复，需回查兜底容器避免合法验证码误判失效
        InMemoryCaptchaStore fallback = fallbackStoreRef.get();
        if (properties.isFailOpen() && fallback != null) {
            return fallback.getAndDelete(fullKey);
        }
        return null;
    }

    private <T> T executeStore(String action, String fullKey, Function<CaptchaStore, T> operation) {
        try {
            return operation.apply(captchaStore);
        } catch (Exception ex) {
            if (properties.isFailOpen()) {
                log.warn("Captcha store {} failed, falling back to in-memory store due to failOpen=true, key: {}",
                        action, fullKey, ex);
                return operation.apply(getFallbackStore());
            }
            if (ex instanceof BusinessException businessException) {
                throw businessException;
            }
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "图形验证码存储服务暂不可用", ex);
        }
    }

    private InMemoryCaptchaStore getFallbackStore() {
        InMemoryCaptchaStore existing = fallbackStoreRef.get();
        if (existing != null) {
            return existing;
        }
        CaptchaProperties.InMemory inMem = properties.getInMemory() != null
                ? properties.getInMemory()
                : new CaptchaProperties.InMemory();
        InMemoryCaptchaStore created = new InMemoryCaptchaStore(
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
    public void destroy() {
        InMemoryCaptchaStore fallback = fallbackStoreRef.getAndSet(null);
        if (fallback != null) {
            fallback.destroy();
        }
    }

    private record CaptchaPayload(String displayText, String answer) {
    }
}
