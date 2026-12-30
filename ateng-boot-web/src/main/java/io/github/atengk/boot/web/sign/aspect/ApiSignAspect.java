package io.github.atengk.boot.web.sign.aspect;

import com.fasterxml.jackson.annotation.JsonView;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.DigestUtil;
import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.web.filter.CachedBodyHttpServletRequest;
import io.github.atengk.boot.web.idempotent.store.IdempotentKeyStore;
import io.github.atengk.boot.web.idempotent.store.InMemoryIdempotentKeyStore;
import io.github.atengk.boot.web.properties.WebProperties;
import io.github.atengk.boot.web.sign.annotation.ApiSign;
import io.github.atengk.boot.web.sign.enums.ScopeMode;
import io.github.atengk.boot.web.sign.enums.SignAlgorithm;
import io.github.atengk.boot.web.sign.enums.SignCanonicalVersion;
import io.github.atengk.boot.web.sign.model.SignAppPrincipal;
import io.github.atengk.boot.web.sign.signer.HmacSha256Signer;
import io.github.atengk.boot.web.sign.signer.RsaSigner;
import io.github.atengk.boot.web.sign.signer.Sm2Signer;
import io.github.atengk.boot.web.sign.spi.ApiSigner;
import io.github.atengk.boot.web.sign.spi.SignKeyProvider;
import io.github.atengk.boot.web.sign.util.SignCanonicalUtil;
import io.github.atengk.boot.web.util.IpUtil;
import io.github.atengk.boot.web.util.ServletUtil;
import io.github.atengk.boot.web.xss.XssHttpServletRequestWrapper;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletRequestWrapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.util.WebUtils;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * API 双向数据加签验签与防重放切面
 * 收敛加签验签逻辑，严格遵循 ADR-0002 显式契约，拒绝使用全局 ResponseBodyAdvice
 *
 * @author Ateng
 * @since 2026-10-16
 */
@Slf4j
@Aspect
public class ApiSignAspect implements Ordered, DisposableBean {

    /**
     * 切面优先级：置于 IP 防火墙 (+100) 之后，限流 (+200) 与防重幂等 (+300) 之前，
     * 杜绝未认证恶意请求消耗限流令牌桶与幂等锁槽位
     */
    public static final int ORDER = Ordered.HIGHEST_PRECEDENCE + 150;

    private static final int MAX_APP_ID_LENGTH = 128;
    private static final int MAX_TIMESTAMP_LENGTH = 32;
    private static final int MAX_NONCE_LENGTH = 128;
    private static final int MAX_SIGNATURE_LENGTH = 2048;
    private static final long NONCE_TTL_SAFETY_MARGIN_SECONDS = 5L;
    private static final long DEFAULT_MAX_FUTURE_SKEW_SECONDS = 30L;

    public static final String HEADER_APP_ID = "X-App-Id";
    public static final String HEADER_TIMESTAMP = "X-Timestamp";
    public static final String HEADER_NONCE = "X-Nonce";
    public static final String HEADER_SIGNATURE = "X-Signature";

    /**
     * 请求属性标记：由上游 ApiCryptoFilter 已完成入站密文验签（防止切面重复消费 Nonce）
     */
    public static final String INBOUND_VERIFIED_ATTRIBUTE = ApiSignAspect.class.getName() + ".INBOUND_VERIFIED";

    /**
     * 请求属性标记：当前端点已激活出站响应加密，切面需将响应加签延后至密文生成后执行 (Encrypt-then-Sign)
     */
    public static final String OUTBOUND_ENCRYPT_ACTIVE_ATTRIBUTE = ApiSignAspect.class.getName() + ".OUTBOUND_ENCRYPT_ACTIVE";

    /**
     * 请求属性载体：由切面挂起的出站延迟加签上下文
     */
    public static final String DEFERRED_OUTBOUND_SIGN_ATTRIBUTE = ApiSignAspect.class.getName() + ".DEFERRED_OUTBOUND_SIGN";

    /**
     * 请求属性载体：入站验签并放行后已校验的 {@link SignAppPrincipal} 主体对象
     */
    public static final String VERIFIED_PRINCIPAL_ATTRIBUTE = ApiSignAspect.class.getName() + ".VERIFIED_PRINCIPAL";

    /**
     * 请求属性标记：当前请求已由上游 {@code ApiCryptoFilter} 完成 Verified Principal 的租户/用户上下文绑定，避免切面重复入栈出栈
     */
    public static final String FILTER_CONTEXT_BOUND_ATTRIBUTE = ApiSignAspect.class.getName() + ".FILTER_CONTEXT_BOUND";

    private final ApiSigner apiSigner;
    private final Map<SignAlgorithm, ApiSigner> builtInSigners;
    private final SignKeyProvider signKeyProvider;
    private final ObjectProvider<IdempotentKeyStore> idempotentKeyStoreProvider;
    private final ObjectMapper objectMapper;
    private final WebProperties webProperties;
    private final AtomicReference<IdempotentKeyStore> fallbackStoreRef = new AtomicReference<>();

    public ApiSignAspect(ApiSigner apiSigner,
                         SignKeyProvider signKeyProvider,
                         ObjectProvider<IdempotentKeyStore> idempotentKeyStoreProvider,
                         ObjectMapper objectMapper,
                         WebProperties webProperties) {
        this.apiSigner = Objects.requireNonNull(apiSigner, "ApiSigner must not be null");
        this.signKeyProvider = Objects.requireNonNull(signKeyProvider, "SignKeyProvider must not be null");
        this.idempotentKeyStoreProvider = Objects.requireNonNull(idempotentKeyStoreProvider, "IdempotentKeyStoreProvider must not be null");
        this.objectMapper = Objects.requireNonNull(objectMapper, "ObjectMapper must not be null");
        this.webProperties = Objects.requireNonNull(webProperties, "WebProperties must not be null");
        this.builtInSigners = createBuiltInSigners(apiSigner);
    }

    private IdempotentKeyStore getFallbackStore() {
        IdempotentKeyStore existing = fallbackStoreRef.get();
        if (existing != null) {
            return existing;
        }
        IdempotentKeyStore created = new InMemoryIdempotentKeyStore();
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

    private static Map<SignAlgorithm, ApiSigner> createBuiltInSigners(ApiSigner primarySigner) {
        Map<SignAlgorithm, ApiSigner> signers = new EnumMap<>(SignAlgorithm.class);
        signers.put(SignAlgorithm.HMAC_SHA256, primarySigner instanceof HmacSha256Signer ? primarySigner : new HmacSha256Signer());
        signers.put(SignAlgorithm.RSA, primarySigner instanceof RsaSigner ? primarySigner : new RsaSigner());
        signers.put(SignAlgorithm.SM2, primarySigner instanceof Sm2Signer ? primarySigner : new Sm2Signer());
        return signers;
    }

    @Override
    public int getOrder() {
        return ORDER;
    }

    @Around("@annotation(apiSign) || @within(apiSign)")
    public Object around(ProceedingJoinPoint joinPoint, ApiSign apiSign) throws Throwable {
        ApiSign effectiveSign = resolveAnnotation(joinPoint, apiSign);
        if (effectiveSign == null) {
            return joinPoint.proceed();
        }

        SignAlgorithm effectiveAlgorithm = resolveEffectiveAlgorithm(effectiveSign);
        ApiSigner effectiveSigner = resolveEffectiveSigner(effectiveSign, effectiveAlgorithm);
        HttpServletRequest request = ServletUtil.getRequest();
        String appId = resolveAppId(request, effectiveSign);

        // 1. 入站请求防篡改验签与防重放校验（若上游 ApiCryptoFilter 已完成对原始密文的验签则跳过重复消耗 Nonce，
        //    但始终强制复核当前端点的 Scope 授权以防止 Servlet forward 越权绕过）
        boolean inboundAlreadyVerified = request != null && Boolean.TRUE.equals(request.getAttribute(INBOUND_VERIFIED_ATTRIBUTE));
        if (effectiveSign.verifyRequest() && request != null) {
            if (!inboundAlreadyVerified) {
                verifyInboundRequest(joinPoint, request, effectiveSign, effectiveAlgorithm, effectiveSigner, appId);
            } else {
                SignAppPrincipal verifiedPrincipal = resolveVerifiedOrLoadedPrincipal(request, appId);
                validateScopes(effectiveSign, verifiedPrincipal, appId);
            }
        }

        // 2. 执行目标 Controller 业务逻辑（强类型显式返回），并在未由过滤器提前绑定时透传已验签 Principal 的租户/用户上下文
        Object proceedResult;
        try (PrincipalContextBinding ignored = bindPrincipalContextIfAbsent(request)) {
            proceedResult = joinPoint.proceed();
        }

        // 3. 出站响应数据加签回写（若激活了 @ApiEncrypt 则延后至响应体加密完成后对最终密文计算签名）
        if (effectiveSign.signResponse()) {
            if (request != null && Boolean.TRUE.equals(request.getAttribute(OUTBOUND_ENCRYPT_ACTIVE_ATTRIBUTE))) {
                request.setAttribute(DEFERRED_OUTBOUND_SIGN_ATTRIBUTE,
                        new DeferredOutboundSignContext(effectiveAlgorithm, effectiveSigner, appId));
            } else {
                signOutboundResponse(joinPoint, request, proceedResult, effectiveAlgorithm, effectiveSigner, appId);
            }
        }

        return proceedResult;
    }

    /**
     * 供传输层加解密过滤器在解密前对原始密文请求执行前置验签与 Nonce 防重放校验
     *
     * @param request HTTP 请求（应为可重读请求体或外层包装）
     * @param apiSign 生效的 {@link ApiSign} 注解契约
     */
    public void verifyInboundFromFilter(HttpServletRequest request, ApiSign apiSign) {
        if (request == null || apiSign == null || !apiSign.verifyRequest()) {
            return;
        }
        SignAlgorithm effectiveAlgorithm = resolveEffectiveAlgorithm(apiSign);
        ApiSigner effectiveSigner = resolveEffectiveSigner(apiSign, effectiveAlgorithm);
        String appId = resolveAppId(request, apiSign);
        verifyInboundRequest(null, request, apiSign, effectiveAlgorithm, effectiveSigner, appId);
        request.setAttribute(INBOUND_VERIFIED_ATTRIBUTE, Boolean.TRUE);
    }

    /**
     * 供传输层加解密过滤器在完成出站响应体加密后对最终密文载荷字节流计算并回写签名响应头
     *
     * @param request            HTTP 请求
     * @param response           HTTP 响应
     * @param encryptedBodyBytes 最终加密信封 JSON 字节流
     * @param deferredContext    切面挂起的签名上下文
     */
    public void signDeferredResponse(HttpServletRequest request,
                                     HttpServletResponse response,
                                     byte[] encryptedBodyBytes,
                                     Object deferredContext) {
        if (response == null || !(deferredContext instanceof DeferredOutboundSignContext ctx)) {
            return;
        }
        try {
            byte[] safeBytes = encryptedBodyBytes != null ? encryptedBodyBytes : new byte[0];
            String responseBodySha256 = DigestUtil.sha256Hex(safeBytes);
            writeOutboundSignatureHeaders(request, response, ctx.algorithm(), ctx.signer(), ctx.appId(), responseBodySha256);
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "加密响应报文加签失败: appId=" + sanitizeLog(ctx.appId()), e);
        }
    }

    private void verifyInboundRequest(ProceedingJoinPoint joinPoint,
                                      HttpServletRequest request,
                                      ApiSign apiSign,
                                      SignAlgorithm effectiveAlgorithm,
                                      ApiSigner effectiveSigner,
                                      String appId) {
        // (1) 应用标识长度与控制字符防卫
        validateHeaderToken(appId, MAX_APP_ID_LENGTH, getHeaderAppId());

        // (2) 解析开放平台应用主体并前置校验启停状态、过期时间与来源 IP/CIDR 白名单
        SignAppPrincipal principal = signKeyProvider.getPrincipal(appId);
        if (principal != null) {
            validatePrincipalAccess(principal, appId, request);
        }

        String headerTimestamp = getHeaderTimestamp();
        String headerNonce = getHeaderNonce();
        String headerSignature = getHeaderSignature();

        String timestampStr = request.getHeader(headerTimestamp);
        String nonce = request.getHeader(headerNonce);
        String signature = request.getHeader(headerSignature);

        // (3) 必备安全请求头存在性、长度上限与控制字符防卫（抵御超大 Nonce/Signature DoS 与日志 CRLF 注入）
        if (!StringUtils.hasText(timestampStr) || !StringUtils.hasText(nonce) || !StringUtils.hasText(signature)) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST,
                    String.format("缺少签名必要请求头 (%s, %s, %s)", headerTimestamp, headerNonce, headerSignature));
        }
        timestampStr = timestampStr.trim();
        nonce = nonce.trim();
        signature = signature.trim();
        validateHeaderToken(timestampStr, MAX_TIMESTAMP_LENGTH, headerTimestamp);
        validateHeaderToken(nonce, MAX_NONCE_LENGTH, headerNonce);
        validateHeaderToken(signature, MAX_SIGNATURE_LENGTH, headerSignature);

        // (4) 请求时间戳无溢出双边界时效校验（彻底消除 Math.abs(Long.MIN_VALUE) 溢出与 2T 重放空窗）
        long clientTime = parseClientTimestampMillis(timestampStr);
        long now = System.currentTimeMillis();
        long expireSeconds = resolveExpireSeconds(apiSign);
        long futureSkewSeconds = resolveFutureSkewSeconds(expireSeconds);
        long expireMillis = saturatingSecondsToMillis(expireSeconds);
        long futureSkewMillis = saturatingSecondsToMillis(futureSkewSeconds);
        if (clientTime < now) {
            if ((now - clientTime) > expireMillis) {
                throw new BusinessException(CommonResultCode.BAD_REQUEST, "请求签名已过期");
            }
        } else if (clientTime > now) {
            if ((clientTime - now) > futureSkewMillis) {
                throw new BusinessException(CommonResultCode.BAD_REQUEST, "请求签名已过期");
            }
        }

        // (5) 前置加载候选验签密钥（未知应用或缺失密钥直接 401，绝不消耗 Nonce 存储）
        List<String> verifyKeys = resolveCandidateVerifyKeys(principal, appId, effectiveAlgorithm);
        if (verifyKeys.isEmpty()) {
            throw new BusinessException(CommonResultCode.UNAUTHORIZED, "未配置对应应用的验签密钥");
        }

        // (6) 提取并计算请求体摘要（含带 Body 的 DELETE 请求）与原始未 XSS 清洗 Query 参数
        String bodySha256 = resolveRequestBodySha256(joinPoint, request);
        Map<String, String[]> rawParameterMap = resolveRawParameterMap(request);

        // (7) 按配置协议版本拼装标准化待签串（V1 兼容 / V2 绑定 appId + RFC 3986 Query 编码）
        SignCanonicalVersion canonicalVersion = resolveCanonicalVersion();
        String canonicalString = SignCanonicalUtil.buildRequestCanonicalString(
                canonicalVersion,
                appId,
                request.getMethod(),
                request.getRequestURI(),
                timestampStr,
                nonce,
                rawParameterMap,
                bodySha256
        );

        // (8) 先验证密码学签名（主密钥优先，未命中且存在平滑轮换次密钥时降级校验次密钥）
        //     严格在验签通过后再消费 Nonce，彻底关闭未认证请求的 Nonce 内存/Redis 填充 DoS 攻击面
        boolean valid = false;
        for (String verifyKey : verifyKeys) {
            if (effectiveSigner.verify(canonicalString, signature, verifyKey)) {
                valid = true;
                break;
            }
        }
        if (!valid) {
            log.warn("ApiSign verification failed for appId [{}], uri [{}]",
                    sanitizeLog(appId), sanitizeLog(request.getRequestURI()));
            throw new BusinessException(CommonResultCode.BAD_REQUEST, apiSign.message());
        }

        // (9) Nonce 防重放原子排重校验：TTL = expire + futureSkew + 5s 完整覆盖双边时间窗，消除重放空窗
        long nonceTtlSeconds = saturatingAdd(saturatingAdd(expireSeconds, futureSkewSeconds), NONCE_TTL_SAFETY_MARGIN_SECONDS);
        consumeNonce(appId, nonce, nonceTtlSeconds);

        // (10) 校验接口所需 Scope 授权并向请求作用域写入已认证主体
        validateScopes(apiSign, principal, appId);
        if (principal != null) {
            request.setAttribute(VERIFIED_PRINCIPAL_ATTRIBUTE, principal);
        }
    }

    private void consumeNonce(String appId, String nonce, long nonceTtlSeconds) {
        IdempotentKeyStore keyStore = idempotentKeyStoreProvider.getIfAvailable();
        if (keyStore != null) {
            String nonceKey = resolveNonceKey(appId, nonce);
            boolean acquired;
            try {
                acquired = keyStore.tryLock(nonceKey, nonceTtlSeconds, TimeUnit.SECONDS);
            } catch (Exception ex) {
                if (webProperties.getSign().isFailOpen()) {
                    log.warn("ApiSign nonce keyStore execution failed, falling back to in-memory store due to failOpen=true, key: {}",
                            sanitizeLog(nonceKey), ex);
                    acquired = getFallbackStore().tryLock(nonceKey, nonceTtlSeconds, TimeUnit.SECONDS);
                } else if (ex instanceof BusinessException be) {
                    throw be;
                } else {
                    throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR, "API 防重放存储校验失败", ex);
                }
            }
            if (!acquired) {
                log.warn("ApiSign detected repeated nonce [{}] for appId [{}]",
                        sanitizeLog(nonce), sanitizeLog(appId));
                throw new BusinessException(CommonResultCode.REPEAT_SUBMIT, "请求已被处理或存在重放风险");
            }
        } else if (webProperties.getSign().isRequireNonceStore()) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "已强制启用 Nonce 防重放校验 (requireNonceStore=true)，但未注入 IdempotentKeyStore 实例");
        } else {
            log.warn("ApiSign 未配置 IdempotentKeyStore 实例，已跳过 Nonce 防重放校验: appId=[{}], nonce=[{}]",
                    sanitizeLog(appId), sanitizeLog(nonce));
        }
    }

    private void signOutboundResponse(ProceedingJoinPoint joinPoint,
                                      HttpServletRequest request,
                                      Object proceedResult,
                                      SignAlgorithm effectiveAlgorithm,
                                      ApiSigner effectiveSigner,
                                      String appId) {
        HttpServletResponse response = ServletUtil.getResponse();
        if (response == null) {
            return;
        }

        try {
            byte[] payloadBytes = serializeOutboundPayload(joinPoint, proceedResult);
            String responseBodySha256 = DigestUtil.sha256Hex(payloadBytes);
            writeOutboundSignatureHeaders(request, response, effectiveAlgorithm, effectiveSigner, appId, responseBodySha256);
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "响应报文加签失败: appId=" + sanitizeLog(appId), e);
        }
    }

    private byte[] serializeOutboundPayload(ProceedingJoinPoint joinPoint, Object proceedResult) throws Exception {
        Object body = proceedResult;
        if (body instanceof ResponseEntity<?> responseEntity) {
            body = responseEntity.getBody();
        }
        if (body == null) {
            return new byte[0];
        }
        if (body instanceof byte[] rawBytes) {
            return rawBytes;
        }
        if (body instanceof String text) {
            return text.getBytes(StandardCharsets.UTF_8);
        }
        Class<?> jsonView = resolveJsonView(joinPoint);
        if (jsonView != null) {
            return objectMapper.writerWithView(jsonView).writeValueAsBytes(body);
        }
        return objectMapper.writeValueAsBytes(body);
    }

    private Class<?> resolveJsonView(ProceedingJoinPoint joinPoint) {
        if (joinPoint == null || !(joinPoint.getSignature() instanceof MethodSignature signature)) {
            return null;
        }
        Class<?> targetClass = joinPoint.getTarget() != null ? joinPoint.getTarget().getClass() : null;
        Method method = targetClass != null
                ? AopUtils.getMostSpecificMethod(signature.getMethod(), targetClass)
                : signature.getMethod();
        JsonView jsonView = AnnotatedElementUtils.findMergedAnnotation(method, JsonView.class);
        if (jsonView != null && jsonView.value().length == 1) {
            return jsonView.value()[0];
        }
        return null;
    }

    private void writeOutboundSignatureHeaders(HttpServletRequest request,
                                               HttpServletResponse response,
                                               SignAlgorithm effectiveAlgorithm,
                                               ApiSigner effectiveSigner,
                                               String appId,
                                               String responseBodySha256) {
        String headerTimestamp = getHeaderTimestamp();
        String headerNonce = getHeaderNonce();
        String headerSignature = getHeaderSignature();

        String reqTimestamp = request != null ? request.getHeader(headerTimestamp) : null;
        String reqNonce = request != null ? request.getHeader(headerNonce) : null;

        String respTimestamp = StringUtils.hasText(reqTimestamp) ? reqTimestamp.trim() : String.valueOf(System.currentTimeMillis());
        String respNonce = StringUtils.hasText(reqNonce) ? reqNonce.trim() : IdUtil.simpleUUID();

        String responseCanonical = SignCanonicalUtil.buildResponseCanonicalString(respTimestamp, respNonce, responseBodySha256);
        SignAppPrincipal principal = resolveVerifiedOrLoadedPrincipal(request, appId);
        String signKey = principal != null ? principal.resolveSignKey(effectiveAlgorithm) : null;
        if (!StringUtils.hasText(signKey)) {
            signKey = signKeyProvider.getSignKey(appId, effectiveAlgorithm);
        }
        if (!StringUtils.hasText(signKey)) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR, "未配置对应应用的加签密钥");
        }

        String responseSignature = effectiveSigner.sign(responseCanonical, signKey);
        response.setHeader(headerSignature, responseSignature);
        response.setHeader(headerTimestamp, respTimestamp);
        response.setHeader(headerNonce, respNonce);
    }

    private long resolveExpireSeconds(ApiSign apiSign) {
        if (apiSign != null && apiSign.expireSeconds() > 0) {
            return apiSign.expireSeconds();
        }
        Duration globalExpire = webProperties.getSign().getExpire();
        long globalExpireSeconds = globalExpire != null ? globalExpire.toSeconds() : 60L;
        return globalExpireSeconds > 0 ? globalExpireSeconds : 60L;
    }

    private long resolveFutureSkewSeconds(long expireSeconds) {
        Duration configured = webProperties.getSign().getFutureSkew();
        if (configured != null && !configured.isNegative()) {
            return configured.toSeconds();
        }
        return Math.min(expireSeconds, DEFAULT_MAX_FUTURE_SKEW_SECONDS);
    }

    private SignCanonicalVersion resolveCanonicalVersion() {
        SignCanonicalVersion version = webProperties.getSign().getCanonicalVersion();
        return version != null ? version : SignCanonicalVersion.V1;
    }

    private static long parseClientTimestampMillis(String timestampStr) {
        if (!StringUtils.hasText(timestampStr)) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST, "非法的时间戳格式");
        }
        for (int i = 0; i < timestampStr.length(); i++) {
            char c = timestampStr.charAt(i);
            if (c < '0' || c > '9') {
                throw new BusinessException(CommonResultCode.BAD_REQUEST, "非法的时间戳格式");
            }
        }
        long clientTime;
        try {
            clientTime = Long.parseLong(timestampStr);
        } catch (NumberFormatException e) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST, "非法的时间戳格式", e);
        }
        if (clientTime <= 0L) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST, "非法的时间戳格式");
        }
        if (timestampStr.length() <= 10) {
            if (clientTime > Long.MAX_VALUE / 1000L) {
                throw new BusinessException(CommonResultCode.BAD_REQUEST, "非法的时间戳格式");
            }
            clientTime *= 1000L;
        }
        return clientTime;
    }

    private static void validateHeaderToken(String value, int maxLength, String headerName) {
        if (value == null) {
            return;
        }
        if (value.length() > maxLength) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST, "签名请求头长度超出允许上限: " + headerName);
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                throw new BusinessException(CommonResultCode.BAD_REQUEST, "签名请求头包含非法控制字符: " + headerName);
            }
        }
    }

    private static long saturatingSecondsToMillis(long seconds) {
        if (seconds <= 0L) {
            return 0L;
        }
        return seconds > Long.MAX_VALUE / 1000L ? Long.MAX_VALUE : seconds * 1000L;
    }

    private static long saturatingAdd(long a, long b) {
        long sum = a + b;
        if (((a ^ sum) & (b ^ sum)) < 0L) {
            return Long.MAX_VALUE;
        }
        return sum;
    }

    private static Map<String, String[]> resolveRawParameterMap(HttpServletRequest request) {
        ServletRequest current = request;
        while (current instanceof ServletRequestWrapper wrapper) {
            if (current instanceof XssHttpServletRequestWrapper) {
                return wrapper.getRequest().getParameterMap();
            }
            current = wrapper.getRequest();
        }
        return request.getParameterMap();
    }

    private static String sanitizeLog(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        return value.replace('\r', '_').replace('\n', '_');
    }

    private String getHeaderAppId() {
        String h = webProperties.getSign().getHeaderAppId();
        return StringUtils.hasText(h) ? h : HEADER_APP_ID;
    }

    private String getHeaderTimestamp() {
        String h = webProperties.getSign().getHeaderTimestamp();
        return StringUtils.hasText(h) ? h : HEADER_TIMESTAMP;
    }

    private String getHeaderNonce() {
        String h = webProperties.getSign().getHeaderNonce();
        return StringUtils.hasText(h) ? h : HEADER_NONCE;
    }

    private String getHeaderSignature() {
        String h = webProperties.getSign().getHeaderSignature();
        return StringUtils.hasText(h) ? h : HEADER_SIGNATURE;
    }

    private String resolveRequestBodySha256(ProceedingJoinPoint joinPoint, HttpServletRequest request) {
        String httpMethod = request.getMethod();
        if ("GET".equalsIgnoreCase(httpMethod) || "HEAD".equalsIgnoreCase(httpMethod)
                || "OPTIONS".equalsIgnoreCase(httpMethod) || "TRACE".equalsIgnoreCase(httpMethod)) {
            return DigestUtil.sha256Hex("");
        }

        CachedBodyHttpServletRequest cached = WebUtils.getNativeRequest(request, CachedBodyHttpServletRequest.class);
        if (cached != null) {
            byte[] cachedBody = cached.getCachedBody();
            if (cachedBody != null && cachedBody.length > 0) {
                return DigestUtil.sha256Hex(cachedBody);
            }
            return DigestUtil.sha256Hex("");
        }

        if (joinPoint == null) {
            return DigestUtil.sha256Hex("");
        }

        // 备用兜底：若未经过 Filter 包装且为写请求（含带 Body 的 DELETE），查找带有 @RequestBody 的实参
        MethodSignature signature = (MethodSignature) joinPoint.getSignature();
        Class<?> targetClass = joinPoint.getTarget() != null ? joinPoint.getTarget().getClass() : null;
        Method method = targetClass != null
                ? AopUtils.getMostSpecificMethod(signature.getMethod(), targetClass)
                : signature.getMethod();
        java.lang.annotation.Annotation[][] parameterAnnotations = method.getParameterAnnotations();
        Object[] args = joinPoint.getArgs();
        if (args != null && parameterAnnotations != null) {
            for (int i = 0; i < args.length; i++) {
                if (i < parameterAnnotations.length) {
                    for (java.lang.annotation.Annotation ann : parameterAnnotations[i]) {
                        if (ann instanceof org.springframework.web.bind.annotation.RequestBody) {
                            if (args[i] == null) {
                                return DigestUtil.sha256Hex("");
                            }
                            try {
                                return DigestUtil.sha256Hex(objectMapper.writeValueAsBytes(args[i]));
                            } catch (Exception ex) {
                                throw new BusinessException(CommonResultCode.BAD_REQUEST, "请求体摘要计算失败", ex);
                            }
                        }
                    }
                }
            }
        }

        return DigestUtil.sha256Hex("");
    }

    private String resolveNonceKey(String appId, String nonce) {
        String prefix = webProperties.getSign().getNoncePrefix();
        if (!StringUtils.hasText(prefix)) {
            prefix = WebProperties.SignProperties.DEFAULT_NONCE_PREFIX;
        }
        return prefix + appId + ":" + nonce;
    }

    private SignAlgorithm resolveEffectiveAlgorithm(ApiSign apiSign) {
        if (hasExplicitAlgorithm(apiSign)) {
            return apiSign.algorithm();
        }
        SignAlgorithm globalAlgorithm = webProperties.getSign().getAlgorithm();
        return (globalAlgorithm != null && globalAlgorithm != SignAlgorithm.DEFAULT)
                ? globalAlgorithm
                : SignAlgorithm.HMAC_SHA256;
    }

    private ApiSigner resolveEffectiveSigner(ApiSign apiSign, SignAlgorithm effectiveAlgorithm) {
        // 注解显式覆盖特定内置算法时，按算法路由内置签名器；未覆盖时优先尊重容器注入的 ApiSigner Bean（含自定义 SPI 实现）
        if (hasExplicitAlgorithm(apiSign)) {
            return builtInSigners.getOrDefault(effectiveAlgorithm, apiSigner);
        }
        return apiSigner;
    }

    private static boolean hasExplicitAlgorithm(ApiSign apiSign) {
        return apiSign != null && apiSign.algorithm() != null && apiSign.algorithm() != SignAlgorithm.DEFAULT;
    }

    /**
     * 供传输层加解密过滤器在完成前置密文验签后绑定已验证 {@link SignAppPrincipal} 的租户/用户上下文，
     * 返回的作用域必须在 {@code finally}（或 try-with-resources）中关闭以确保上下文精准恢复。
     *
     * @param request 当前 HTTP 请求
     * @return 上下文绑定作用域句柄
     */
    public static PrincipalContextBinding bindPrincipalContextFromFilter(HttpServletRequest request) {
        return bindPrincipalContext(request, true);
    }

    private static PrincipalContextBinding bindPrincipalContextIfAbsent(HttpServletRequest request) {
        if (request != null && Boolean.TRUE.equals(request.getAttribute(FILTER_CONTEXT_BOUND_ATTRIBUTE))) {
            return PrincipalContextBinding.NOOP;
        }
        return bindPrincipalContext(request, false);
    }

    private static PrincipalContextBinding bindPrincipalContext(HttpServletRequest request, boolean fromFilter) {
        if (request == null) {
            return PrincipalContextBinding.NOOP;
        }
        Object attr = request.getAttribute(VERIFIED_PRINCIPAL_ATTRIBUTE);
        if (!(attr instanceof SignAppPrincipal principal)) {
            return PrincipalContextBinding.NOOP;
        }
        if (fromFilter) {
            request.setAttribute(FILTER_CONTEXT_BOUND_ATTRIBUTE, Boolean.TRUE);
        }
        boolean boundTenant = false;
        TenantContextHolder.TenantSnapshot previousTenant = null;
        if (StringUtils.hasText(principal.getTenantId())) {
            previousTenant = TenantContextHolder.capturePrevious();
            TenantContextHolder.setTenantId(principal.getTenantId().trim());
            boundTenant = true;
        }
        boolean boundUser = false;
        UserContextHolder.UserSnapshot previousUser = null;
        String effectiveUser = StringUtils.hasText(principal.getUserId())
                ? principal.getUserId().trim()
                : (StringUtils.hasText(principal.getUserName()) ? principal.getUserName().trim() : null);
        if (effectiveUser != null && !StringUtils.hasText(UserContextHolder.get())) {
            previousUser = UserContextHolder.capturePrevious();
            UserContextHolder.setUserId(effectiveUser);
            boundUser = true;
        }
        if (!fromFilter && !boundTenant && !boundUser) {
            return PrincipalContextBinding.NOOP;
        }
        return new PrincipalContextBinding(request, fromFilter, boundTenant, previousTenant, boundUser, previousUser);
    }

    private SignAppPrincipal resolveVerifiedOrLoadedPrincipal(HttpServletRequest request, String appId) {
        if (request != null) {
            Object cached = request.getAttribute(VERIFIED_PRINCIPAL_ATTRIBUTE);
            if (cached instanceof SignAppPrincipal principal && Objects.equals(appId, principal.getAppId())) {
                return principal;
            }
        }
        return signKeyProvider.getPrincipal(appId);
    }

    private void validatePrincipalAccess(SignAppPrincipal principal, String appId, HttpServletRequest request) {
        if (!principal.isEnabled()) {
            throw new BusinessException(CommonResultCode.FORBIDDEN, "签名应用已被禁用: " + appId);
        }
        if (principal.isExpired(Instant.now())) {
            throw new BusinessException(CommonResultCode.FORBIDDEN, "签名应用凭证已过期: " + appId);
        }
        Set<String> allowedIps = principal.getAllowedIps();
        if (!allowedIps.isEmpty()) {
            String clientIp = IpUtil.getClientIp(request);
            if (!StringUtils.hasText(clientIp) || !IpUtil.isInRange(clientIp, allowedIps)) {
                throw new BusinessException(CommonResultCode.FORBIDDEN, "请求来源 IP 未在签名应用白名单内: " + appId);
            }
        }
    }

    private List<String> resolveCandidateVerifyKeys(SignAppPrincipal principal, String appId, SignAlgorithm algorithm) {
        LinkedHashSet<String> candidates = new LinkedHashSet<>();
        String primary = principal != null ? principal.resolvePrimaryVerifyKey(algorithm) : null;
        if (!StringUtils.hasText(primary)) {
            primary = signKeyProvider.getVerifyKey(appId, algorithm);
        }
        if (StringUtils.hasText(primary)) {
            candidates.add(primary);
        }
        String secondary = principal != null ? principal.resolveSecondaryVerifyKey(algorithm) : null;
        if (StringUtils.hasText(secondary)) {
            candidates.add(secondary);
        }
        return new ArrayList<>(candidates);
    }

    private void validateScopes(ApiSign apiSign, SignAppPrincipal principal, String appId) {
        String[] declaredScopes = apiSign.scopes();
        if (declaredScopes == null || declaredScopes.length == 0) {
            return;
        }
        List<String> requiredScopes = new ArrayList<>();
        for (String scope : declaredScopes) {
            if (StringUtils.hasText(scope)) {
                requiredScopes.add(scope.trim());
            }
        }
        if (requiredScopes.isEmpty()) {
            return;
        }
        if (principal == null) {
            throw new BusinessException(CommonResultCode.FORBIDDEN, "签名应用缺少必需的接口 Scope 权限: " + appId);
        }
        Set<String> grantedScopes = principal.getScopes();
        ScopeMode mode = apiSign.scopeMode() != null ? apiSign.scopeMode() : ScopeMode.ALL;
        boolean matched;
        if (mode == ScopeMode.ANY) {
            matched = requiredScopes.stream().anyMatch(req -> hasMatchingScope(grantedScopes, req));
        } else {
            matched = requiredScopes.stream().allMatch(req -> hasMatchingScope(grantedScopes, req));
        }
        if (!matched) {
            throw new BusinessException(CommonResultCode.FORBIDDEN, "签名应用 Scope 权限不足: " + appId);
        }
    }

    private static boolean hasMatchingScope(Set<String> grantedScopes, String requiredScope) {
        if (grantedScopes == null || grantedScopes.isEmpty()) {
            return false;
        }
        for (String granted : grantedScopes) {
            if (!StringUtils.hasText(granted)) {
                continue;
            }
            String g = granted.trim();
            if ("*".equals(g) || g.equals(requiredScope)) {
                return true;
            }
            if (g.endsWith(":*") && g.length() > 2) {
                String prefix = g.substring(0, g.length() - 1);
                if (requiredScope.startsWith(prefix)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 已验签应用主体上下文透传与确定性归还作用域句柄
     */
    public static final class PrincipalContextBinding implements AutoCloseable {

        private static final PrincipalContextBinding NOOP =
                new PrincipalContextBinding(null, false, false, null, false, null);

        private final HttpServletRequest request;
        private final boolean fromFilter;
        private final boolean boundTenant;
        private final TenantContextHolder.TenantSnapshot previousTenant;
        private final boolean boundUser;
        private final UserContextHolder.UserSnapshot previousUser;

        private PrincipalContextBinding(HttpServletRequest request,
                                        boolean fromFilter,
                                        boolean boundTenant,
                                        TenantContextHolder.TenantSnapshot previousTenant,
                                        boolean boundUser,
                                        UserContextHolder.UserSnapshot previousUser) {
            this.request = request;
            this.fromFilter = fromFilter;
            this.boundTenant = boundTenant;
            this.previousTenant = previousTenant;
            this.boundUser = boundUser;
            this.previousUser = previousUser;
        }

        @Override
        public void close() {
            if (boundUser) {
                UserContextHolder.restore(previousUser);
            }
            if (boundTenant) {
                TenantContextHolder.restore(previousTenant);
            }
            if (fromFilter && request != null) {
                request.removeAttribute(FILTER_CONTEXT_BOUND_ATTRIBUTE);
            }
        }
    }

    private String resolveAppId(HttpServletRequest request, ApiSign apiSign) {
        if (request != null) {
            String appId = request.getHeader(getHeaderAppId());
            if (StringUtils.hasText(appId)) {
                return appId.trim();
            }
            if (apiSign != null && apiSign.verifyRequest() && !webProperties.getSign().isAllowDefaultFallback()) {
                throw new BusinessException(CommonResultCode.UNAUTHORIZED,
                        "缺少请求头应用标识且已禁止默认应用回退: " + getHeaderAppId());
            }
        }
        return webProperties.getSign().getAppId();
    }

    private ApiSign resolveAnnotation(ProceedingJoinPoint joinPoint, ApiSign apiSign) {
        MethodSignature signature = (MethodSignature) joinPoint.getSignature();
        Class<?> targetClass = joinPoint.getTarget() != null ? joinPoint.getTarget().getClass() : null;
        Method method = targetClass != null
                ? AopUtils.getMostSpecificMethod(signature.getMethod(), targetClass)
                : signature.getMethod();
        // 方法级 @ApiSign 优先级高于类级 @within(ApiSign)，且完整支持组合元注解
        ApiSign methodAnnotation = AnnotatedElementUtils.findMergedAnnotation(method, ApiSign.class);
        if (methodAnnotation != null) {
            return methodAnnotation;
        }
        if (targetClass != null) {
            ApiSign classAnnotation = AnnotatedElementUtils.findMergedAnnotation(targetClass, ApiSign.class);
            if (classAnnotation != null) {
                return classAnnotation;
            }
        }
        return apiSign;
    }

    private record DeferredOutboundSignContext(SignAlgorithm algorithm, ApiSigner signer, String appId) {
    }
}
