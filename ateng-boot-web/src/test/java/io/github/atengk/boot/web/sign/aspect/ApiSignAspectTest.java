package io.github.atengk.boot.web.sign.aspect;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.core.util.DigestUtil;
import io.github.atengk.boot.web.idempotent.store.IdempotentKeyStore;
import io.github.atengk.boot.web.idempotent.store.InMemoryIdempotentKeyStore;
import io.github.atengk.boot.web.properties.WebProperties;
import io.github.atengk.boot.web.sign.annotation.ApiSign;
import io.github.atengk.boot.web.sign.enums.ScopeMode;
import io.github.atengk.boot.web.sign.enums.SignAlgorithm;
import io.github.atengk.boot.web.sign.model.SignAppPrincipal;
import io.github.atengk.boot.web.sign.provider.DefaultSignKeyProvider;
import io.github.atengk.boot.web.sign.signer.HmacSha256Signer;
import io.github.atengk.boot.web.sign.signer.RsaSigner;
import io.github.atengk.boot.web.sign.signer.Sm2Signer;
import io.github.atengk.boot.web.sign.spi.ApiSigner;
import io.github.atengk.boot.web.sign.spi.SignKeyProvider;
import io.github.atengk.boot.web.sign.util.SignCanonicalUtil;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.reflect.MethodSignature;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * API 双向加签验签切面核心单元测试
 *
 * @author Ateng
 * @since 2026-11-14
 */
@DisplayName("API 双向加签验签切面核心单元测试")
class ApiSignAspectTest {

    private static final String HMAC_SECRET = "TestSecretKey123";
    private static final Sm2Signer.Sm2KeyPair SM2_KEY_PAIR = Sm2Signer.generateKeyPair();
    private static final String RSA_PRIVATE_KEY_PEM;
    private static final String RSA_PUBLIC_KEY_PEM;

    static {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            KeyPair keyPair = generator.generateKeyPair();
            RSA_PRIVATE_KEY_PEM = Base64.getEncoder().encodeToString(keyPair.getPrivate().getEncoded());
            RSA_PUBLIC_KEY_PEM = Base64.getEncoder().encodeToString(keyPair.getPublic().getEncoded());
        } catch (Exception e) {
            throw new IllegalStateException("初始化测试 RSA 密钥失败", e);
        }
    }

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final HmacSha256Signer hmacSigner = new HmacSha256Signer();
    private final RsaSigner rsaSigner = new RsaSigner();
    private final Sm2Signer sm2Signer = new Sm2Signer();

    private WebProperties webProperties;
    private InMemoryIdempotentKeyStore idempotentKeyStore;
    private StaticListableBeanFactory beanFactory;
    private ApiSignAspect aspect;

    @BeforeEach
    void setUp() {
        webProperties = new WebProperties();
        webProperties.getSign().setEnabled(true);
        webProperties.getSign().setAlgorithm(SignAlgorithm.HMAC_SHA256);
        webProperties.getSign().setSecretKey(HMAC_SECRET);
        webProperties.getSign().setRsaPublicKey(RSA_PUBLIC_KEY_PEM);
        webProperties.getSign().setRsaPrivateKey(RSA_PRIVATE_KEY_PEM);
        webProperties.getSign().setSm2PublicKey(SM2_KEY_PAIR.publicKeyHex());
        webProperties.getSign().setSm2PrivateKey(SM2_KEY_PAIR.privateKeyHex());

        idempotentKeyStore = new InMemoryIdempotentKeyStore();
        beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("idempotentKeyStore", idempotentKeyStore);

        aspect = new ApiSignAspect(
                hmacSigner,
                new DefaultSignKeyProvider(webProperties.getSign()),
                beanFactory.getBeanProvider(IdempotentKeyStore.class),
                objectMapper,
                webProperties
        );
    }

    @AfterEach
    void tearDown() {
        RequestContextHolder.resetRequestAttributes();
        TenantContextHolder.clear();
        UserContextHolder.clear();
        idempotentKeyStore.destroy();
    }

    @Test
    @DisplayName("同一切面实例支持 @ApiSign 注解按端点动态路由 HMAC_SHA256、RSA 与 SM2 算法")
    void shouldRouteMultipleAlgorithmsWithinSingleAspectInstance() throws Throwable {
        // 1. 默认注解走全局 HMAC_SHA256
        assertSignedInvocation("hmacEndpoint", "/api/orders/hmac", hmacSigner, HMAC_SECRET, HMAC_SECRET);

        // 2. 注解显式覆盖为 RSA
        assertSignedInvocation("rsaEndpoint", "/api/orders/rsa", rsaSigner, RSA_PRIVATE_KEY_PEM, RSA_PUBLIC_KEY_PEM);

        // 3. 注解显式覆盖为 SM2
        assertSignedInvocation("sm2Endpoint", "/api/orders/sm2", sm2Signer, SM2_KEY_PAIR.privateKeyHex(), SM2_KEY_PAIR.publicKeyHex());
    }

    private void assertSignedInvocation(String methodName,
                                        String uri,
                                        ApiSigner clientSigner,
                                        String clientSignKey,
                                        String clientVerifyKey) throws Throwable {
        String timestamp = String.valueOf(System.currentTimeMillis());
        String nonce = UUID.randomUUID().toString().replace("-", "");
        String canonical = SignCanonicalUtil.buildRequestCanonicalString(
                "GET", uri, timestamp, nonce, Map.of(), DigestUtil.sha256Hex("")
        );
        String clientSignature = clientSigner.sign(canonical, clientSignKey);

        MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
        request.addHeader(ApiSignAspect.HEADER_TIMESTAMP, timestamp);
        request.addHeader(ApiSignAspect.HEADER_NONCE, nonce);
        request.addHeader(ApiSignAspect.HEADER_SIGNATURE, clientSignature);
        MockHttpServletResponse response = new MockHttpServletResponse();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request, response));

        Method method = SampleSignEndpoints.class.getMethod(methodName);
        ApiSign apiSign = method.getAnnotation(ApiSign.class);
        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        MethodSignature signature = mock(MethodSignature.class);
        Result<String> expectedBody = Result.success("ok-" + methodName);

        when(joinPoint.getSignature()).thenReturn(signature);
        when(signature.getMethod()).thenReturn(method);
        when(joinPoint.getTarget()).thenReturn(new SampleSignEndpoints());
        when(joinPoint.proceed()).thenReturn(expectedBody);

        Object result = aspect.around(joinPoint, apiSign);
        assertThat(result).isEqualTo(expectedBody);

        String respSignature = response.getHeader(ApiSignAspect.HEADER_SIGNATURE);
        assertThat(respSignature).isNotBlank();
        String respCanonical = SignCanonicalUtil.buildResponseCanonicalString(
                response.getHeader(ApiSignAspect.HEADER_TIMESTAMP),
                response.getHeader(ApiSignAspect.HEADER_NONCE),
                DigestUtil.sha256Hex(objectMapper.writeValueAsString(expectedBody).getBytes(StandardCharsets.UTF_8))
        );
        assertThat(clientSigner.verify(respCanonical, respSignature, clientVerifyKey)).isTrue();
    }

    @Test
    @DisplayName("未指定注解算法时优先尊重自定义 ApiSigner，显式指定 SM2 时路由内置 SM2 签名器")
    void shouldPrioritizeCustomApiSignerWhenAnnotationUsesDefault() throws Throwable {
        ApiSigner customSigner = new ApiSigner() {
            @Override
            public String sign(String data, String privateOrSecretKey) {
                return "custom-sig:" + privateOrSecretKey;
            }

            @Override
            public boolean verify(String data, String signature, String publicOrSecretKey) {
                return ("custom-sig:" + publicOrSecretKey).equals(signature);
            }
        };
        ApiSignAspect customAspect = new ApiSignAspect(
                customSigner,
                new DefaultSignKeyProvider(webProperties.getSign()),
                beanFactory.getBeanProvider(IdempotentKeyStore.class),
                objectMapper,
                webProperties
        );

        String timestamp = String.valueOf(System.currentTimeMillis());
        String nonce = UUID.randomUUID().toString().replace("-", "");
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/orders/hmac");
        request.addHeader(ApiSignAspect.HEADER_TIMESTAMP, timestamp);
        request.addHeader(ApiSignAspect.HEADER_NONCE, nonce);
        request.addHeader(ApiSignAspect.HEADER_SIGNATURE, "custom-sig:" + HMAC_SECRET);
        MockHttpServletResponse response = new MockHttpServletResponse();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request, response));

        Method hmacMethod = SampleSignEndpoints.class.getMethod("hmacEndpoint");
        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        MethodSignature signature = mock(MethodSignature.class);
        when(joinPoint.getSignature()).thenReturn(signature);
        when(signature.getMethod()).thenReturn(hmacMethod);
        when(joinPoint.getTarget()).thenReturn(new SampleSignEndpoints());
        when(joinPoint.proceed()).thenReturn(Result.success("ok"));

        customAspect.around(joinPoint, hmacMethod.getAnnotation(ApiSign.class));
        assertThat(response.getHeader(ApiSignAspect.HEADER_SIGNATURE)).isEqualTo("custom-sig:" + HMAC_SECRET);

        // 同一实例下，显式指定 @ApiSign(algorithm = SM2) 应旁路自定义 ApiSigner 并路由至内置 Sm2Signer
        String sm2Ts = String.valueOf(System.currentTimeMillis());
        String sm2Nonce = UUID.randomUUID().toString().replace("-", "");
        Method sm2Method = SampleSignEndpoints.class.getMethod("sm2Endpoint");
        ApiSign sm2Ann = sm2Method.getAnnotation(ApiSign.class);
        String sm2BodySha256 = DigestUtil.sha256Hex("");
        String sm2ReqCanonical = SignCanonicalUtil.buildRequestCanonicalString(
                "GET", "/api/orders/sm2", sm2Ts, sm2Nonce, Map.of(), sm2BodySha256);
        String sm2ReqSig = new Sm2Signer().sign(sm2ReqCanonical, SM2_KEY_PAIR.privateKeyHex());

        MockHttpServletRequest sm2Req = new MockHttpServletRequest("GET", "/api/orders/sm2");
        sm2Req.addHeader(ApiSignAspect.HEADER_TIMESTAMP, sm2Ts);
        sm2Req.addHeader(ApiSignAspect.HEADER_NONCE, sm2Nonce);
        sm2Req.addHeader(ApiSignAspect.HEADER_SIGNATURE, sm2ReqSig);
        MockHttpServletResponse sm2Resp = new MockHttpServletResponse();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(sm2Req, sm2Resp));

        ProceedingJoinPoint sm2JoinPoint = mock(ProceedingJoinPoint.class);
        MethodSignature sm2SigMeta = mock(MethodSignature.class);
        Result<String> sm2Body = Result.success("ok-sm2");
        when(sm2JoinPoint.getSignature()).thenReturn(sm2SigMeta);
        when(sm2SigMeta.getMethod()).thenReturn(sm2Method);
        when(sm2JoinPoint.getTarget()).thenReturn(new SampleSignEndpoints());
        when(sm2JoinPoint.proceed()).thenReturn(sm2Body);

        customAspect.around(sm2JoinPoint, sm2Ann);
        String sm2RespSign = sm2Resp.getHeader(ApiSignAspect.HEADER_SIGNATURE);
        assertThat(sm2RespSign).isNotBlank().doesNotStartWith("custom-sig:");
        String sm2RespCanonical = SignCanonicalUtil.buildResponseCanonicalString(
                sm2Resp.getHeader(ApiSignAspect.HEADER_TIMESTAMP),
                sm2Resp.getHeader(ApiSignAspect.HEADER_NONCE),
                DigestUtil.sha256Hex(objectMapper.writeValueAsString(sm2Body).getBytes(StandardCharsets.UTF_8))
        );
        assertThat(new Sm2Signer().verify(sm2RespCanonical, sm2RespSign, SM2_KEY_PAIR.publicKeyHex())).isTrue();
    }

    @Test
    @DisplayName("出站加签失败或缺少加签密钥时 Fail-Closed 抛出保留因果链的 BusinessException")
    void shouldThrowBusinessExceptionWithCauseWhenOutboundSigningFails() throws Throwable {
        // 1. 私钥格式非法导致 RSA 加签异常：必须抛出 BusinessException 且保留原始 cause
        webProperties.getSign().setRsaPrivateKey("INVALID_BASE64_PRIVATE_KEY");
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/orders/rsa-outbound");
        MockHttpServletResponse response = new MockHttpServletResponse();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request, response));

        Method outboundMethod = SampleSignEndpoints.class.getMethod("rsaOutboundOnlyEndpoint");
        ApiSign apiSign = outboundMethod.getAnnotation(ApiSign.class);
        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        MethodSignature signature = mock(MethodSignature.class);
        when(joinPoint.getSignature()).thenReturn(signature);
        when(signature.getMethod()).thenReturn(outboundMethod);
        when(joinPoint.getTarget()).thenReturn(new SampleSignEndpoints());
        when(joinPoint.proceed()).thenReturn(Result.success("sensitive-data"));

        assertThatThrownBy(() -> aspect.around(joinPoint, apiSign))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> {
                    BusinessException be = (BusinessException) ex;
                    assertThat(be.getCode()).isEqualTo(CommonResultCode.INTERNAL_SERVER_ERROR.getCode());
                    assertThat(be.getCause()).isNotNull();
                });

        // 2. 未配置加签私钥：Fail-Closed 阻断，严禁返回未加签响应
        webProperties.getSign().setRsaPrivateKey(null);
        webProperties.getSign().setPrivateKey(null);
        assertThatThrownBy(() -> aspect.around(joinPoint, apiSign))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode())
                        .isEqualTo(CommonResultCode.INTERNAL_SERVER_ERROR.getCode()));
    }

    @Test
    @DisplayName("支持自定义 noncePrefix 隔离防重放键空间，默认使用 ateng:sign:nonce:")
    void shouldUseConfiguredNoncePrefix() throws Throwable {
        IdempotentKeyStore mockKeyStore = mock(IdempotentKeyStore.class);
        when(mockKeyStore.tryLock(anyString(), anyLong(), any())).thenReturn(true);

        StaticListableBeanFactory customFactory = new StaticListableBeanFactory();
        customFactory.addBean("idempotentKeyStore", mockKeyStore);

        webProperties.getSign().setNoncePrefix("custom:sign:nonce:");
        ApiSignAspect customAspect = new ApiSignAspect(
                hmacSigner,
                new DefaultSignKeyProvider(webProperties.getSign()),
                customFactory.getBeanProvider(IdempotentKeyStore.class),
                objectMapper,
                webProperties
        );

        String timestamp = String.valueOf(System.currentTimeMillis());
        String nonce = "nonce-prefix-001";
        String canonical = SignCanonicalUtil.buildRequestCanonicalString(
                "GET", "/api/orders/hmac", timestamp, nonce, Map.of(), DigestUtil.sha256Hex("")
        );
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/orders/hmac");
        request.addHeader(ApiSignAspect.HEADER_TIMESTAMP, timestamp);
        request.addHeader(ApiSignAspect.HEADER_NONCE, nonce);
        request.addHeader(ApiSignAspect.HEADER_SIGNATURE, hmacSigner.sign(canonical, HMAC_SECRET));
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request, new MockHttpServletResponse()));

        Method hmacMethod = SampleSignEndpoints.class.getMethod("hmacEndpoint");
        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        MethodSignature signature = mock(MethodSignature.class);
        when(joinPoint.getSignature()).thenReturn(signature);
        when(signature.getMethod()).thenReturn(hmacMethod);
        when(joinPoint.getTarget()).thenReturn(new SampleSignEndpoints());
        when(joinPoint.proceed()).thenReturn(Result.success("ok"));

        customAspect.around(joinPoint, hmacMethod.getAnnotation(ApiSign.class));
        verify(mockKeyStore).tryLock(eq("custom:sign:nonce:default:nonce-prefix-001"), anyLong(), any());
    }

    @Test
    @DisplayName("分布式 Nonce 存储异常时：failOpen=false 阻断并保留因果链，failOpen=true 降级内存防重放")
    void shouldHandleNonceKeyStoreFailureWithFailOpenPolicy() throws Throwable {
        IdempotentKeyStore brokenKeyStore = mock(IdempotentKeyStore.class);
        RuntimeException rootCause = new RuntimeException("Redis connection refused");
        when(brokenKeyStore.tryLock(anyString(), anyLong(), any())).thenThrow(rootCause);

        StaticListableBeanFactory brokenFactory = new StaticListableBeanFactory();
        brokenFactory.addBean("idempotentKeyStore", brokenKeyStore);

        String timestamp = String.valueOf(System.currentTimeMillis());
        String nonce = "nonce-failover-" + UUID.randomUUID().toString().replace("-", "");
        String canonical = SignCanonicalUtil.buildRequestCanonicalString(
                "GET", "/api/orders/hmac", timestamp, nonce, Map.of(), DigestUtil.sha256Hex("")
        );
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/orders/hmac");
        request.addHeader(ApiSignAspect.HEADER_TIMESTAMP, timestamp);
        request.addHeader(ApiSignAspect.HEADER_NONCE, nonce);
        request.addHeader(ApiSignAspect.HEADER_SIGNATURE, hmacSigner.sign(canonical, HMAC_SECRET));
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request, new MockHttpServletResponse()));

        Method hmacMethod = SampleSignEndpoints.class.getMethod("hmacEndpoint");
        ApiSign apiSign = hmacMethod.getAnnotation(ApiSign.class);
        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        MethodSignature signature = mock(MethodSignature.class);
        Result<String> expectedBody = Result.success("ok");
        when(joinPoint.getSignature()).thenReturn(signature);
        when(signature.getMethod()).thenReturn(hmacMethod);
        when(joinPoint.getTarget()).thenReturn(new SampleSignEndpoints());
        when(joinPoint.proceed()).thenReturn(expectedBody);

        // 1. failOpen=false (默认) 必须阻断并保留原始 cause
        webProperties.getSign().setFailOpen(false);
        ApiSignAspect failClosedAspect = new ApiSignAspect(
                hmacSigner,
                new DefaultSignKeyProvider(webProperties.getSign()),
                brokenFactory.getBeanProvider(IdempotentKeyStore.class),
                objectMapper,
                webProperties
        );
        assertThatThrownBy(() -> failClosedAspect.around(joinPoint, apiSign))
                .isInstanceOf(BusinessException.class)
                .hasCause(rootCause);

        // 2. failOpen=true 自动降级至本地内存防重放：首次放行，重放拦截
        webProperties.getSign().setFailOpen(true);
        ApiSignAspect failOpenAspect = new ApiSignAspect(
                hmacSigner,
                new DefaultSignKeyProvider(webProperties.getSign()),
                brokenFactory.getBeanProvider(IdempotentKeyStore.class),
                objectMapper,
                webProperties
        );
        assertThat(failOpenAspect.around(joinPoint, apiSign)).isEqualTo(expectedBody);
        assertThatThrownBy(() -> failOpenAspect.around(joinPoint, apiSign))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(CommonResultCode.REPEAT_SUBMIT.getCode());
    }

    @Test
    @DisplayName("allowDefaultFallback=false 时入站缺失 X-App-Id 拒绝 401，仅出站加签接口仍允许回退")
    void shouldEnforceAllowDefaultFallbackForInboundAndAllowOutboundOnlyFallback() throws Throwable {
        webProperties.getSign().setAllowDefaultFallback(false);

        Method hmacMethod = SampleSignEndpoints.class.getMethod("hmacEndpoint");
        ApiSign hmacAnn = hmacMethod.getAnnotation(ApiSign.class);
        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        MethodSignature signature = mock(MethodSignature.class);
        when(joinPoint.getSignature()).thenReturn(signature);
        when(joinPoint.getTarget()).thenReturn(new SampleSignEndpoints());

        // 1. 入站验签未传 X-App-Id -> 401 UNAUTHORIZED
        MockHttpServletRequest missingAppReq = new MockHttpServletRequest("GET", "/api/open/order");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(missingAppReq, new MockHttpServletResponse()));
        when(signature.getMethod()).thenReturn(hmacMethod);
        assertThatThrownBy(() -> aspect.around(joinPoint, hmacAnn))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(CommonResultCode.UNAUTHORIZED.getCode());

        // 2. 入站携带有效 X-App-Id=default 放行
        String timestamp = String.valueOf(System.currentTimeMillis());
        String nonce = UUID.randomUUID().toString().replace("-", "");
        String canonical = SignCanonicalUtil.buildRequestCanonicalString(
                "GET", "/api/open/order", timestamp, nonce, Map.of(), DigestUtil.sha256Hex("")
        );
        String sig = hmacSigner.sign(canonical, HMAC_SECRET);
        MockHttpServletRequest validAppReq = new MockHttpServletRequest("GET", "/api/open/order");
        validAppReq.addHeader(ApiSignAspect.HEADER_APP_ID, "default");
        validAppReq.addHeader(ApiSignAspect.HEADER_TIMESTAMP, timestamp);
        validAppReq.addHeader(ApiSignAspect.HEADER_NONCE, nonce);
        validAppReq.addHeader(ApiSignAspect.HEADER_SIGNATURE, sig);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(validAppReq, new MockHttpServletResponse()));
        Result<String> expectedInbound = Result.success("ok-hmac");
        when(joinPoint.proceed()).thenReturn(expectedInbound);
        assertThat(aspect.around(joinPoint, hmacAnn)).isEqualTo(expectedInbound);

        // 3. 仅出站加签（verifyRequest=false, signResponse=true）未传 X-App-Id 仍允许回退默认 appId
        Method outboundMethod = SampleSignEndpoints.class.getMethod("rsaOutboundOnlyEndpoint");
        ApiSign outboundAnn = outboundMethod.getAnnotation(ApiSign.class);
        when(signature.getMethod()).thenReturn(outboundMethod);
        Result<String> expectedOutbound = Result.success("ok-rsa-outbound");
        when(joinPoint.proceed()).thenReturn(expectedOutbound);
        MockHttpServletRequest outboundReq = new MockHttpServletRequest("GET", "/api/open/outbound");
        MockHttpServletResponse outboundResp = new MockHttpServletResponse();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(outboundReq, outboundResp));
        assertThat(aspect.around(joinPoint, outboundAnn)).isEqualTo(expectedOutbound);
        assertThat(outboundResp.getHeader(ApiSignAspect.HEADER_SIGNATURE)).isNotBlank();
    }

    @Test
    @DisplayName("requireNonceStore=true 且无 IdempotentKeyStore 时失败抛 500，未知应用缺少入站验签密钥返回 401")
    void shouldFailOnMissingRequiredNonceStoreAndReturn401OnMissingVerifyKey() throws Throwable {
        // 1. requireNonceStore=true 且未注入 IdempotentKeyStore -> 500
        webProperties.getSign().setRequireNonceStore(true);
        StaticListableBeanFactory emptyFactory = new StaticListableBeanFactory();
        ApiSignAspect strictAspect = new ApiSignAspect(
                hmacSigner,
                new DefaultSignKeyProvider(webProperties.getSign()),
                emptyFactory.getBeanProvider(IdempotentKeyStore.class),
                objectMapper,
                webProperties
        );

        String timestamp = String.valueOf(System.currentTimeMillis());
        String nonce = UUID.randomUUID().toString().replace("-", "");
        String canonical = SignCanonicalUtil.buildRequestCanonicalString(
                "GET", "/api/orders/strict", timestamp, nonce, Map.of(), DigestUtil.sha256Hex("")
        );
        MockHttpServletRequest req1 = new MockHttpServletRequest("GET", "/api/orders/strict");
        req1.addHeader(ApiSignAspect.HEADER_TIMESTAMP, timestamp);
        req1.addHeader(ApiSignAspect.HEADER_NONCE, nonce);
        req1.addHeader(ApiSignAspect.HEADER_SIGNATURE, hmacSigner.sign(canonical, HMAC_SECRET));
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req1, new MockHttpServletResponse()));

        Method hmacMethod = SampleSignEndpoints.class.getMethod("hmacEndpoint");
        ApiSign apiSign = hmacMethod.getAnnotation(ApiSign.class);
        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        MethodSignature signature = mock(MethodSignature.class);
        when(joinPoint.getSignature()).thenReturn(signature);
        when(signature.getMethod()).thenReturn(hmacMethod);
        when(joinPoint.getTarget()).thenReturn(new SampleSignEndpoints());

        assertThatThrownBy(() -> strictAspect.around(joinPoint, apiSign))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(CommonResultCode.INTERNAL_SERVER_ERROR.getCode());

        // 2. 未知应用 / 无可用验签密钥 -> 401 UNAUTHORIZED（非 500）
        SignKeyProvider emptyKeyProvider = mock(SignKeyProvider.class);
        ApiSignAspect unknownKeyAspect = new ApiSignAspect(
                hmacSigner,
                emptyKeyProvider,
                beanFactory.getBeanProvider(IdempotentKeyStore.class),
                objectMapper,
                webProperties
        );
        MockHttpServletRequest req2 = new MockHttpServletRequest("GET", "/api/orders/strict");
        req2.addHeader(ApiSignAspect.HEADER_APP_ID, "unknown-app");
        req2.addHeader(ApiSignAspect.HEADER_TIMESTAMP, timestamp);
        req2.addHeader(ApiSignAspect.HEADER_NONCE, UUID.randomUUID().toString().replace("-", ""));
        req2.addHeader(ApiSignAspect.HEADER_SIGNATURE, "dummy-sig");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req2, new MockHttpServletResponse()));

        assertThatThrownBy(() -> unknownKeyAspect.around(joinPoint, apiSign))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(CommonResultCode.UNAUTHORIZED.getCode());
    }

    @Test
    @DisplayName("SignAppPrincipal 集合字段对外部可变入参实施构造期深拷贝隔离，防止构造后外部篡改穿透")
    void shouldDefensivelyCopyPrincipalSetsOnBuild() {
        Set<String> mutableIps = new java.util.HashSet<>(Set.of("10.0.0.1"));
        Set<String> mutableScopes = new java.util.HashSet<>(Set.of("order:read"));

        SignAppPrincipal principal = SignAppPrincipal.builder()
                .appId("app-immutable")
                .allowedIps(mutableIps)
                .scopes(mutableScopes)
                .build();

        mutableIps.add("192.168.1.1");
        mutableScopes.add("*");

        assertThat(principal.getAllowedIps()).containsExactly("10.0.0.1");
        assertThat(principal.getScopes()).containsExactly("order:read");
        assertThatThrownBy(() -> principal.getScopes().add("admin:*"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("SignAppPrincipal 校验启停/过期/IP白名单/双密钥平滑轮换、Scope通配/ALL-ANY及仅出站豁免")
    void shouldEnforcePrincipalLifecycleIpDualKeysAndScopes() throws Throwable {
        String primarySecret = "primary-hmac-secret-123456";
        String secondarySecret = "secondary-hmac-secret-654321";

        Map<String, SignAppPrincipal> principals = new java.util.concurrent.ConcurrentHashMap<>();
        principals.put("app-active", SignAppPrincipal.builder()
                .appId("app-active")
                .enabled(true)
                .expiresAt(Instant.now().plusSeconds(300))
                .secretKey(primarySecret)
                .secondarySecretKey(secondarySecret)
                .allowedIps(Set.of("10.20.0.0/16"))
                .scopes(Set.of("order:*", "audit:read"))
                .tenantId("tenant-open-1")
                .userId("bot-open-1")
                .build());
        principals.put("app-disabled", SignAppPrincipal.builder()
                .appId("app-disabled")
                .enabled(false)
                .secretKey(primarySecret)
                .scopes(Set.of("*"))
                .build());
        principals.put("app-expired", SignAppPrincipal.builder()
                .appId("app-expired")
                .enabled(true)
                .expiresAt(Instant.now().minusSeconds(10))
                .secretKey(primarySecret)
                .scopes(Set.of("*"))
                .build());
        principals.put("app-partial-scope", SignAppPrincipal.builder()
                .appId("app-partial-scope")
                .enabled(true)
                .secretKey(primarySecret)
                .scopes(Set.of("orders:*", "order:read"))
                .build());

        SignKeyProvider spiProvider = new SignKeyProvider() {
            @Override
            public String getSecretKey(String appId) {
                return "legacy-fallback-secret";
            }

            @Override
            public String getPublicKey(String appId) {
                return null;
            }

            @Override
            public String getPrivateKey(String appId) {
                return null;
            }

            @Override
            public SignAppPrincipal getPrincipal(String appId) {
                return principals.get(appId);
            }
        };

        ApiSignAspect spiAspect = new ApiSignAspect(
                hmacSigner,
                spiProvider,
                beanFactory.getBeanProvider(IdempotentKeyStore.class),
                objectMapper,
                webProperties
        );

        Method scopedAllMethod = ScopedClassController.class.getMethod("allScopesEndpoint");
        ApiSign scopedAllAnn = scopedAllMethod.getAnnotation(ApiSign.class);
        Method scopedAnyMethod = ScopedClassController.class.getMethod("anyScopeEndpoint");
        ApiSign scopedAnyAnn = scopedAnyMethod.getAnnotation(ApiSign.class);
        Method classLevelMethod = ScopedClassController.class.getMethod("inheritClassScope");
        ApiSign classLevelAnn = ScopedClassController.class.getAnnotation(ApiSign.class);

        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        MethodSignature signature = mock(MethodSignature.class);
        when(joinPoint.getSignature()).thenReturn(signature);
        when(joinPoint.getTarget()).thenReturn(new ScopedClassController());
        Result<String> okRes = Result.success("scoped-ok");
        when(joinPoint.proceed()).thenReturn(okRes);

        // 1. 禁用应用在 Step2 即拦截返回 403（早于头部/签名校验）
        when(signature.getMethod()).thenReturn(scopedAllMethod);
        MockHttpServletRequest disabledReq = new MockHttpServletRequest("GET", "/api/open/orders");
        disabledReq.addHeader(ApiSignAspect.HEADER_APP_ID, "app-disabled");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(disabledReq, new MockHttpServletResponse()));
        assertThatThrownBy(() -> spiAspect.around(joinPoint, scopedAllAnn))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(CommonResultCode.FORBIDDEN.getCode());

        // 2. 过期应用拦截返回 403
        MockHttpServletRequest expiredReq = new MockHttpServletRequest("GET", "/api/open/orders");
        expiredReq.addHeader(ApiSignAspect.HEADER_APP_ID, "app-expired");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(expiredReq, new MockHttpServletResponse()));
        assertThatThrownBy(() -> spiAspect.around(joinPoint, scopedAllAnn))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(CommonResultCode.FORBIDDEN.getCode());

        // 3. IP 白名单越界返回 403
        MockHttpServletRequest badIpReq = new MockHttpServletRequest("GET", "/api/open/orders");
        badIpReq.addHeader(ApiSignAspect.HEADER_APP_ID, "app-active");
        badIpReq.setRemoteAddr("192.168.1.10");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(badIpReq, new MockHttpServletResponse()));
        assertThatThrownBy(() -> spiAspect.around(joinPoint, scopedAllAnn))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(CommonResultCode.FORBIDDEN.getCode());

        // 4. 次密钥入站平滑轮换通过，且出站始终使用主密钥加签，order:* 匹配 order:read 与 order:write
        MockHttpServletResponse secResp = new MockHttpServletResponse();
        MockHttpServletRequest secReq = buildSignedHttpRequest(
                "GET", "/api/open/orders", "app-active", "10.20.8.8", secondarySecret);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(secReq, secResp));
        assertThat(spiAspect.around(joinPoint, scopedAllAnn)).isEqualTo(okRes);

        String respCanonical = SignCanonicalUtil.buildResponseCanonicalString(
                secResp.getHeader(ApiSignAspect.HEADER_TIMESTAMP),
                secResp.getHeader(ApiSignAspect.HEADER_NONCE),
                DigestUtil.sha256Hex(objectMapper.writeValueAsString(okRes).getBytes(StandardCharsets.UTF_8))
        );
        String respSig = secResp.getHeader(ApiSignAspect.HEADER_SIGNATURE);
        assertThat(hmacSigner.verify(respCanonical, respSig, primarySecret)).isTrue();
        assertThat(hmacSigner.verify(respCanonical, respSig, secondarySecret)).isFalse();

        // 5. ScopeMode.ALL 不满足（仅拥有 orders:* 与 order:read，orders:* 不应匹配 order:write）-> 403；ScopeMode.ANY -> 放行
        MockHttpServletRequest partialAllReq = buildSignedHttpRequest(
                "GET", "/api/open/orders", "app-partial-scope", "10.20.8.8", primarySecret);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(partialAllReq, new MockHttpServletResponse()));
        assertThatThrownBy(() -> spiAspect.around(joinPoint, scopedAllAnn))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(CommonResultCode.FORBIDDEN.getCode());

        when(signature.getMethod()).thenReturn(scopedAnyMethod);
        MockHttpServletRequest partialAnyReq = buildSignedHttpRequest(
                "GET", "/api/open/orders-any", "app-partial-scope", "10.20.8.8", primarySecret);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(partialAnyReq, new MockHttpServletResponse()));
        assertThat(spiAspect.around(joinPoint, scopedAnyAnn)).isEqualTo(okRes);

        // 6. 方法级无 @ApiSign 继承类级 @ApiSign(scopes = {"class:admin"})，无 principal 返回 403
        when(signature.getMethod()).thenReturn(classLevelMethod);
        MockHttpServletRequest noPrincipalReq = buildSignedHttpRequest(
                "GET", "/api/open/class-scope", "legacy-no-principal", "10.20.8.8", "legacy-fallback-secret");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(noPrincipalReq, new MockHttpServletResponse()));
        assertThatThrownBy(() -> spiAspect.around(joinPoint, classLevelAnn))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(CommonResultCode.FORBIDDEN.getCode());

        // 7. 仅出站加签（verifyRequest=false）豁免状态/IP/Scope 校验
        Method outboundOnlyMethod = ScopedClassController.class.getMethod("outboundOnlyBypassStatus");
        when(signature.getMethod()).thenReturn(outboundOnlyMethod);
        MockHttpServletRequest outboundReq = new MockHttpServletRequest("GET", "/api/open/outbound-only");
        outboundReq.addHeader(ApiSignAspect.HEADER_APP_ID, "app-disabled");
        MockHttpServletResponse outboundResp = new MockHttpServletResponse();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(outboundReq, outboundResp));
        assertThat(spiAspect.around(joinPoint, outboundOnlyMethod.getAnnotation(ApiSign.class))).isEqualTo(okRes);
        assertThat(outboundResp.getHeader(ApiSignAspect.HEADER_SIGNATURE)).isNotBlank();
    }

    @Test
    @DisplayName("验签通过后强制注入 Principal 租户上下文、仅在空白时补全用户上下文，并在 finally 精确恢复现场")
    void shouldBindTenantForcefullyAndFillBlankUserAndRestoreInFinally() throws Throwable {
        SignAppPrincipal principal = SignAppPrincipal.builder()
                .appId("app-ctx")
                .enabled(true)
                .secretKey(HMAC_SECRET)
                .tenantId("partner-tenant")
                .userId("partner-bot")
                .build();

        SignKeyProvider ctxProvider = new SignKeyProvider() {
            @Override
            public String getSecretKey(String appId) {
                return HMAC_SECRET;
            }

            @Override
            public String getPublicKey(String appId) {
                return null;
            }

            @Override
            public String getPrivateKey(String appId) {
                return null;
            }

            @Override
            public SignAppPrincipal getPrincipal(String appId) {
                return "app-ctx".equals(appId) ? principal : null;
            }
        };

        ApiSignAspect ctxAspect = new ApiSignAspect(
                hmacSigner,
                ctxProvider,
                beanFactory.getBeanProvider(IdempotentKeyStore.class),
                objectMapper,
                webProperties
        );

        Method method = SampleSignEndpoints.class.getMethod("hmacEndpoint");
        ApiSign apiSign = method.getAnnotation(ApiSign.class);
        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        MethodSignature signature = mock(MethodSignature.class);
        when(joinPoint.getSignature()).thenReturn(signature);
        when(signature.getMethod()).thenReturn(method);
        when(joinPoint.getTarget()).thenReturn(new SampleSignEndpoints());

        AtomicReference<String> seenTenant = new AtomicReference<>();
        AtomicReference<String> seenUser = new AtomicReference<>();
        when(joinPoint.proceed()).thenAnswer(inv -> {
            seenTenant.set(TenantContextHolder.getTenantId());
            seenUser.set(UserContextHolder.get());
            return Result.success("ok");
        });

        // 1. 已有用户会话不覆盖 userId，但强制覆盖 tenantId；退出后恢复旧值
        TenantContextHolder.setTenantId("old-tenant");
        UserContextHolder.setUserId("existing-login-user");
        MockHttpServletRequest req1 = buildSignedHttpRequest("GET", "/api/ctx", "app-ctx", "127.0.0.1", HMAC_SECRET);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req1, new MockHttpServletResponse()));
        ctxAspect.around(joinPoint, apiSign);

        assertThat(seenTenant.get()).isEqualTo("partner-tenant");
        assertThat(seenUser.get()).isEqualTo("existing-login-user");
        assertThat(req1.getAttribute(ApiSignAspect.VERIFIED_PRINCIPAL_ATTRIBUTE)).isSameAs(principal);
        assertThat(TenantContextHolder.getTenantId()).isEqualTo("old-tenant");
        assertThat(UserContextHolder.get()).isEqualTo("existing-login-user");

        // 2. 用户上下文为空白时自动补全 principal.userId；业务抛异常时 finally 仍必须清理恢复
        UserContextHolder.clear();
        TenantContextHolder.clear();
        when(joinPoint.proceed()).thenAnswer(inv -> {
            seenTenant.set(TenantContextHolder.getTenantId());
            seenUser.set(UserContextHolder.get());
            throw new IllegalStateException("downstream error");
        });
        MockHttpServletRequest req2 = buildSignedHttpRequest("GET", "/api/ctx", "app-ctx", "127.0.0.1", HMAC_SECRET);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req2, new MockHttpServletResponse()));
        assertThatThrownBy(() -> ctxAspect.around(joinPoint, apiSign))
                .isInstanceOf(IllegalStateException.class);

        assertThat(seenTenant.get()).isEqualTo("partner-tenant");
        assertThat(seenUser.get()).isEqualTo("partner-bot");
        assertThat(TenantContextHolder.getTenantId()).isNull();
        assertThat(UserContextHolder.get()).isNull();
    }

    private MockHttpServletRequest buildSignedHttpRequest(String method,
                                                        String uri,
                                                        String appId,
                                                        String remoteAddr,
                                                        String hmacKey) {
        String timestamp = String.valueOf(System.currentTimeMillis());
        String nonce = UUID.randomUUID().toString().replace("-", "");
        String canonical = SignCanonicalUtil.buildRequestCanonicalString(
                method, uri, timestamp, nonce, Map.of(), DigestUtil.sha256Hex("")
        );
        String sig = hmacSigner.sign(canonical, hmacKey);
        MockHttpServletRequest req = new MockHttpServletRequest(method, uri);
        req.setRemoteAddr(remoteAddr);
        req.addHeader(ApiSignAspect.HEADER_APP_ID, appId);
        req.addHeader(ApiSignAspect.HEADER_TIMESTAMP, timestamp);
        req.addHeader(ApiSignAspect.HEADER_NONCE, nonce);
        req.addHeader(ApiSignAspect.HEADER_SIGNATURE, sig);
        return req;
    }

    @ApiSign(scopes = {"class:admin"})
    static class ScopedClassController {

        public Result<String> inheritClassScope() {
            return Result.success("class");
        }

        @ApiSign(scopes = {"order:read", "order:write"}, scopeMode = ScopeMode.ALL)
        public Result<String> allScopesEndpoint() {
            return Result.success("all");
        }

        @ApiSign(scopes = {"order:read", "order:delete"}, scopeMode = ScopeMode.ANY)
        public Result<String> anyScopeEndpoint() {
            return Result.success("any");
        }

        @ApiSign(verifyRequest = false, signResponse = true, scopes = {"order:read"})
        public Result<String> outboundOnlyBypassStatus() {
            return Result.success("outbound");
        }
    }

    static class SampleSignEndpoints {

        @ApiSign
        public Result<String> hmacEndpoint() {
            return Result.success("ok-hmac");
        }

        @ApiSign(algorithm = SignAlgorithm.RSA)
        public Result<String> rsaEndpoint() {
            return Result.success("ok-rsa");
        }

        @ApiSign(algorithm = SignAlgorithm.SM2)
        public Result<String> sm2Endpoint() {
            return Result.success("ok-sm2");
        }

        @ApiSign(verifyRequest = false, signResponse = true, algorithm = SignAlgorithm.RSA)
        public Result<String> rsaOutboundOnlyEndpoint() {
            return Result.success("ok-rsa-outbound");
        }
    }
}
