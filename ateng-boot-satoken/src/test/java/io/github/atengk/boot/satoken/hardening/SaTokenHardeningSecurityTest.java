package io.github.atengk.boot.satoken.hardening;

import cn.dev33.satoken.annotation.SaCheckLogin;
import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaIgnore;
import cn.dev33.satoken.aop.SaAroundAnnotationPointcutAdvisor;
import cn.dev33.satoken.exception.NotLoginException;
import cn.dev33.satoken.exception.NotRoleException;
import cn.dev33.satoken.exception.SameTokenInvalidException;
import cn.dev33.satoken.same.SaSameUtil;
import cn.dev33.satoken.stp.StpUtil;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.satoken.annotation.Anonymous;
import io.github.atengk.boot.satoken.annotation.CheckDataOwner;
import io.github.atengk.boot.satoken.aspect.SaCheckDataOwnerAspect;
import io.github.atengk.boot.satoken.aspect.SaCheckSameTokenAspect;
import io.github.atengk.boot.satoken.autoconfigure.AtengSaTokenAutoConfiguration;
import io.github.atengk.boot.satoken.context.SaTokenRouteContextHolder;
import io.github.atengk.boot.satoken.enums.SameTokenClientInjectMode;
import io.github.atengk.boot.satoken.filter.SameTokenGlobalFilter;
import io.github.atengk.boot.satoken.interceptor.AtengSaTokenInterceptor;
import io.github.atengk.boot.satoken.interceptor.SameTokenCheckSupport;
import io.github.atengk.boot.satoken.interceptor.SameTokenClientHttpRequestInterceptor;
import io.github.atengk.boot.satoken.model.AnonymousRule;
import io.github.atengk.boot.satoken.processor.AnonymousUrlProcessor;
import io.github.atengk.boot.satoken.properties.SaTokenProperties;
import io.github.atengk.boot.satoken.strategy.SaTokenAnnotationAutoRouteRegistrar;
import io.github.atengk.boot.satoken.util.SaTokenPathNormalizer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.context.ApplicationContext;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.net.URI;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/**
 * Sa-Token 安全边界、Method 感知白名单、元注解 AOP、SpEL 沙箱与 Same-Token 边界对抗性单测
 *
 * @author Ateng
 * @since 2026-12-26
 */
@DisplayName("Sa-Token 安全边界与零信任防线对抗性测试")
class SaTokenHardeningSecurityTest {

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
        TenantContextHolder.clear();
        SaTokenRouteContextHolder.clear();
        SaTokenAnnotationAutoRouteRegistrar.restoreDefaultsIfManaged();
        SaTokenAnnotationAutoRouteRegistrar.restoreAnnotationStrategyDefaultsIfManaged();
    }

    @Test
    @DisplayName("1. SaTokenPathNormalizer: contextPath 精确边界剥离与全量路径穿越变体识别")
    void testPathNormalizerContextBoundaryAndTraversalVariants() {
        // /app 不得误裁 /application/info
        assertThat(SaTokenPathNormalizer.stripContextPath("/application/info", "/app"))
                .isEqualTo("/application/info");
        assertThat(SaTokenPathNormalizer.stripContextPath("/app/users", "/app"))
                .isEqualTo("/users");
        assertThat(SaTokenPathNormalizer.stripContextPath("/app", "/app"))
                .isEqualTo("/");

        // 各类路径穿越、空字节、反斜杠、矩阵参数与双斜杠变体均须阻断
        assertThat(SaTokenPathNormalizer.containsTraversalRisk("/api/../admin")).isTrue();
        assertThat(SaTokenPathNormalizer.containsTraversalRisk("/api/%2e%2e/admin")).isTrue();
        assertThat(SaTokenPathNormalizer.containsTraversalRisk("/api/%252e%252e/admin")).isTrue();
        assertThat(SaTokenPathNormalizer.containsTraversalRisk("/api\\admin")).isTrue();
        assertThat(SaTokenPathNormalizer.containsTraversalRisk("/api/public;jsessionid=1/admin")).isTrue();
        assertThat(SaTokenPathNormalizer.containsTraversalRisk("/api/public%00.png")).isTrue();
        assertThat(SaTokenPathNormalizer.containsTraversalRisk("/api/public%253badmin")).isTrue();
        assertThat(SaTokenPathNormalizer.containsTraversalRisk("/api/public%2500.png")).isTrue();
        assertThat(SaTokenPathNormalizer.containsTraversalRisk("/api//admin")).isTrue();
        assertThat(SaTokenPathNormalizer.containsTraversalRisk("/api/v1/articles/1001")).isFalse();
    }

    @Test
    @DisplayName("2. Method 感知白名单: RESTful 同路径 GET @Anonymous 放行而 DELETE 严格拦截 + @SaIgnore 生效 + 嵌套正则花括号转译")
    void testMethodAwareAnonymousRuleAndNestedRegexTranslation() throws Exception {
        // 嵌套花括号正则路径转译
        assertThat(AnonymousUrlProcessor.convertToAntPath("/users/{id:[0-9]{1,10}}/profile"))
                .isEqualTo("/users/*/profile");
        assertThat(AnonymousUrlProcessor.convertToAntPath("/files/{a:\\d{2,4}}-{b:[a-z]{3}}"))
                .isEqualTo("/files/*-*");

        // RESTful 同路径规则校验
        AnonymousRule getOnlyRule = AnonymousRule.of("/api/articles/*", Set.of("GET"));
        var matcher = new org.springframework.util.AntPathMatcher();
        assertThat(getOnlyRule.matches(matcher, "/api/articles/42", "GET")).isTrue();
        assertThat(getOnlyRule.matches(matcher, "/api/articles/42", "DELETE")).isFalse();
        assertThat(getOnlyRule.matches(matcher, "/api/articles/42", "PUT")).isFalse();
        assertThat(getOnlyRule.matches(matcher, "/api/articles/42", null)).isFalse();

        // 拦截器端到端：脏上下文清理 + Method 隔离 + 路径穿越阻断
        SaTokenProperties props = new SaTokenProperties();
        props.getInterceptor().setCheckLogin(true);
        AtengSaTokenInterceptor interceptor = new AtengSaTokenInterceptor(props);
        interceptor.setAnonymousRules(List.of(
                AnonymousRule.of("/api/articles/*", Set.of("GET")),
                AnonymousRule.of("/api/sa-ignore-open", Set.of("GET"))
        ));

        try (MockedStatic<StpUtil> stpMock = mockStatic(StpUtil.class)) {
            stpMock.when(StpUtil::isLogin).thenReturn(false);
            stpMock.when(StpUtil::checkLogin).thenThrow(NotLoginException.newInstance("login", NotLoginException.NOT_TOKEN, "未登录", null));

            // 预埋脏 ThreadLocal，验证 preHandle 入口立即清空防复用污染
            UserContextHolder.set("stale-user-999");
            TenantContextHolder.setTenantId("stale-tenant-999");

            MockHttpServletRequest getReq = new MockHttpServletRequest("GET", "/api/articles/42");
            assertThat(interceptor.preHandle(getReq, new MockHttpServletResponse(), new Object())).isTrue();
            assertThat(UserContextHolder.getExplicit()).isNull();
            assertThat(TenantContextHolder.getExplicit()).isNull();

            // 同路径 DELETE 必须拦截抛出 NotLoginException
            MockHttpServletRequest deleteReq = new MockHttpServletRequest("DELETE", "/api/articles/42");
            assertThatThrownBy(() -> interceptor.preHandle(deleteReq, new MockHttpServletResponse(), new Object()))
                    .isInstanceOf(NotLoginException.class);

            // 路径穿越尝试伪造命中白名单必须拒绝
            MockHttpServletRequest traversalReq = new MockHttpServletRequest("GET", "/api/articles/42/../secret");
            assertThatThrownBy(() -> interceptor.preHandle(traversalReq, new MockHttpServletResponse(), new Object()))
                    .isInstanceOf(NotLoginException.class);
        }
    }

    @Target({ElementType.METHOD, ElementType.TYPE})
    @Retention(RetentionPolicy.RUNTIME)
    @SaCheckRole("admin")
    @interface AdminOnly {
    }

    @SaCheckLogin
    interface SecuredMetaService {
        String publicViaAnonymous();
        String adminViaMetaAnnotation();
        @SaCheckRole("admin")
        String interfaceOnlyRoleAnnotation();
    }

    @SaCheckLogin
    static class SecuredMetaServiceImpl implements SecuredMetaService {
        @Override
        @Anonymous
        public String publicViaAnonymous() {
            return "OPEN_OK";
        }

        @Override
        @AdminOnly
        public String adminViaMetaAnnotation() {
            return "ADMIN_OK";
        }

        @Override
        public String interfaceOnlyRoleAnnotation() {
            return "IFACE_ROLE_OK";
        }
    }

    @Anonymous
    interface AnonymousClassService {
        String openMethod();
        String convergedMethod();
    }

    @Anonymous
    static class AnonymousClassServiceImpl implements AnonymousClassService {
        @Override
        public String openMethod() {
            return "OPEN";
        }

        @Override
        @Anonymous(false)
        @SaCheckLogin
        public String convergedMethod() {
            return "SECURED";
        }
    }

    @Test
    @DisplayName("3. 元注解组合 (@AdminOnly) 与 @Anonymous/@SaCheck* 双向协同 + JDK 动态代理实现方法适配")
    void testComposedMetaAnnotationAndAnonymousBidirectionalWithJdkProxy() throws Exception {
        SaTokenAnnotationAutoRouteRegistrar.registerAnnotationStrategyEnhancements();
        SaTokenAnnotationAutoRouteRegistrar.register();

        // 通过基础设施 BPP 加固 SaAroundAnnotationPointcutAdvisor
        SaAroundAnnotationPointcutAdvisor advisor = new SaAroundAnnotationPointcutAdvisor();
        var bpp = AtengSaTokenAutoConfiguration.SaAroundAnnotationAdvisorHardeningConfiguration
                .saAroundAnnotationAdvisorHardeningPostProcessor();
        bpp.postProcessAfterInitialization(advisor, "saAroundAnnotationHandlePointcutAdvisor");

        assertThat(advisor.getOrder()).isEqualTo(AtengSaTokenAutoConfiguration.SA_ANNOTATION_ADVISOR_ORDER);

        // 强制使用 JDK 动态代理（测试 AopUtils.getMostSpecificMethod 从接口解析到实现类方法注解）
        ProxyFactory pf1 = new ProxyFactory(new SecuredMetaServiceImpl());
        pf1.setProxyTargetClass(false);
        pf1.addAdvisor(advisor);
        SecuredMetaService proxy1 = (SecuredMetaService) pf1.getProxy();

        ProxyFactory pf2 = new ProxyFactory(new AnonymousClassServiceImpl());
        pf2.setProxyTargetClass(false);
        pf2.addAdvisor(advisor);
        AnonymousClassService proxy2 = (AnonymousClassService) pf2.getProxy();

        // 替换 StpUtil.stpLogic 验证切面端到端调用路径
        cn.dev33.satoken.stp.StpLogic mockLogic = mock(cn.dev33.satoken.stp.StpLogic.class);
        when(mockLogic.getLoginType()).thenReturn(StpUtil.TYPE);
        cn.dev33.satoken.stp.StpLogic originalLogic = StpUtil.stpLogic;
        try {
            StpUtil.setStpLogic(mockLogic);
            org.mockito.Mockito.doThrow(NotLoginException.newInstance("login", NotLoginException.NOT_TOKEN, "未登录", null))
                    .when(mockLogic).checkLogin();
            org.mockito.Mockito.doThrow(new NotRoleException("admin", "login"))
                    .when(mockLogic).checkRoleAnd(any(String[].class));

            // 类级 @SaCheckLogin + 方法级 @Anonymous -> 未登录亦跳过 AOP 拦截放行
            assertThat(proxy1.publicViaAnonymous()).isEqualTo("OPEN_OK");

            // 模拟已登录但无 admin 角色 -> 实现类组合元注解 @AdminOnly 与仅标注在接口上的 @SaCheckRole 均触发拦截
            org.mockito.Mockito.doNothing().when(mockLogic).checkLogin();
            assertThatThrownBy(proxy1::adminViaMetaAnnotation)
                    .isInstanceOf(NotRoleException.class);
            assertThatThrownBy(proxy1::interfaceOnlyRoleAnnotation)
                    .isInstanceOf(NotRoleException.class);

            // 恢复未登录 -> 类级 @Anonymous + 方法级 @Anonymous(false) + @SaCheckLogin 反向收敛拦截
            org.mockito.Mockito.doThrow(NotLoginException.newInstance("login", NotLoginException.NOT_TOKEN, "未登录", null))
                    .when(mockLogic).checkLogin();
            assertThat(proxy2.openMethod()).isEqualTo("OPEN");
            assertThatThrownBy(proxy2::convergedMethod)
                    .isInstanceOf(NotLoginException.class);
        } finally {
            StpUtil.setStpLogic(originalLogic);
        }
    }

    static class MaliciousSpelService {
        @CheckDataOwner(expr = "T(java.lang.Runtime).getRuntime().availableProcessors()")
        public String dangerous(String id) {
            return id;
        }
    }

    @Test
    @DisplayName("4. @CheckDataOwner SpEL 沙箱阻断 T(...) 恶意表达式执行 + 切面确定性排序验证")
    void testDataOwnerSpelSandboxAndAspectOrdering() {
        // 切面确定性执行链：SameToken(+120) < SaAnnotation(+160) < DataOwner(+180)
        int sameTokenOrder = SaCheckSameTokenAspect.class.getAnnotation(Order.class).value();
        int dataOwnerOrder = SaCheckDataOwnerAspect.class.getAnnotation(Order.class).value();
        assertThat(sameTokenOrder).isEqualTo(Ordered.HIGHEST_PRECEDENCE + 120);
        assertThat(AtengSaTokenAutoConfiguration.SA_ANNOTATION_ADVISOR_ORDER).isEqualTo(Ordered.HIGHEST_PRECEDENCE + 160);
        assertThat(dataOwnerOrder).isEqualTo(Ordered.HIGHEST_PRECEDENCE + 180);
        assertThat(sameTokenOrder).isLessThan(AtengSaTokenAutoConfiguration.SA_ANNOTATION_ADVISOR_ORDER);
        assertThat(AtengSaTokenAutoConfiguration.SA_ANNOTATION_ADVISOR_ORDER).isLessThan(dataOwnerOrder);

        // SpEL 沙箱拒绝 T(java.lang.Runtime) 任意类调用
        AspectJProxyFactory factory = new AspectJProxyFactory(new MaliciousSpelService());
        factory.addAspect(new SaCheckDataOwnerAspect(mock(ApplicationContext.class)));
        MaliciousSpelService proxy = factory.getProxy();

        try (MockedStatic<StpUtil> stpMock = mockStatic(StpUtil.class)) {
            stpMock.when(StpUtil::isLogin).thenReturn(true);
            stpMock.when(StpUtil::getRoleList).thenReturn(List.of("user"));
            stpMock.when(StpUtil::getPermissionList).thenReturn(List.of());
            stpMock.when(StpUtil::getLoginIdDefaultNull).thenReturn("user-1");

            assertThatThrownBy(() -> proxy.dangerous("user-1"))
                    .isInstanceOf(BusinessException.class);
        }
    }

    @Test
    @DisplayName("5. Same-Token 出站防公网密钥外泄 + 双密钥轮换 + GlobalFilter 排序与 contextPath 边界 + 异常脱敏")
    void testSameTokenEgressBoundaryRotationAndGlobalFilter() throws Exception {
        SaTokenProperties props = new SaTokenProperties();
        props.getSameToken().setTokenValue("PRIMARY_SECRET_2026");
        props.getSameToken().setPreviousTokenValue("PREVIOUS_SECRET_2025");
        props.getSameToken().setClientAllowedHosts(List.of("*.internal.local", "10.88.0.0/16"));

        SameTokenClientHttpRequestInterceptor interceptor = new SameTokenClientHttpRequestInterceptor(props);

        // 默认 ALLOWLIST_OR_LOCAL：严禁向第三方公网泄露
        assertThat(interceptor.shouldInjectForUri(URI.create("https://api.openai.com/v1/chat"))).isFalse();
        assertThat(interceptor.shouldInjectForUri(URI.create("https://evil-internal.local/hook"))).isFalse();
        assertThat(interceptor.shouldInjectForUri(URI.create("http://169.254.169.254/latest/meta-data"))).isFalse();
        // 放行内网服务名、环回、私网与白名单子域
        assertThat(interceptor.shouldInjectForUri(URI.create("http://order-service/api/pay"))).isTrue();
        assertThat(interceptor.shouldInjectForUri(URI.create("http://localhost:8080/internal"))).isTrue();
        assertThat(interceptor.shouldInjectForUri(URI.create("http://10.88.1.5:8080/rpc"))).isTrue();
        assertThat(interceptor.shouldInjectForUri(URI.create("https://pay.internal.local/v1"))).isTrue();

        // 实际拦截器执行：公网请求不写入 SA-SAME-TOKEN，内网请求自动写入主密钥
        HttpHeaders publicHeaders = new HttpHeaders();
        HttpRequest publicReq = mock(HttpRequest.class);
        when(publicReq.getURI()).thenReturn(URI.create("https://api.example.com/webhook"));
        when(publicReq.getHeaders()).thenReturn(publicHeaders);
        ClientHttpRequestExecution exec = mock(ClientHttpRequestExecution.class);
        when(exec.execute(any(), any())).thenReturn(mock(ClientHttpResponse.class));
        interceptor.intercept(publicReq, new byte[0], exec);
        assertThat(publicHeaders.containsKey("SA-SAME-TOKEN")).isFalse();

        HttpHeaders internalHeaders = new HttpHeaders();
        HttpRequest internalReq = mock(HttpRequest.class);
        when(internalReq.getURI()).thenReturn(URI.create("http://order-service/internal/sync"));
        when(internalReq.getHeaders()).thenReturn(internalHeaders);
        interceptor.intercept(internalReq, new byte[0], exec);
        assertThat(internalHeaders.getFirst("SA-SAME-TOKEN")).isEqualTo("PRIMARY_SECRET_2026");

        // ALLOWLIST_ONLY 拒绝未入白名单的 localhost；ALL 全量放行
        props.getSameToken().setClientInjectMode(SameTokenClientInjectMode.ALLOWLIST_ONLY);
        assertThat(interceptor.shouldInjectForUri(URI.create("http://localhost:8080/internal"))).isFalse();
        assertThat(interceptor.shouldInjectForUri(URI.create("https://pay.internal.local/v1"))).isTrue();
        props.getSameToken().setClientInjectMode(SameTokenClientInjectMode.ALL);
        assertThat(interceptor.shouldInjectForUri(URI.create("https://api.example.com/v1"))).isTrue();

        // 双密钥平滑轮换入站校验：主密钥与上一代副密钥均通过，错误凭据抛异常且消息绝不回显明文
        SameTokenCheckSupport.validate(props, h -> "PRIMARY_SECRET_2026", false);
        SameTokenCheckSupport.validate(props, h -> "PREVIOUS_SECRET_2025", false);
        assertThatThrownBy(() -> SameTokenCheckSupport.validate(props, h -> "WRONG_SECRET_99999", false))
                .isInstanceOf(SameTokenInvalidException.class)
                .hasMessageNotContaining("WRONG_SECRET_99999");

        // SameTokenGlobalFilter 排序（+25 晚于 TraceFilter）与 contextPath 精确边界
        assertThat(SameTokenGlobalFilter.ORDER).isEqualTo(Ordered.HIGHEST_PRECEDENCE + 25);
        props.getSameToken().setGlobalCheck(true);
        SameTokenGlobalFilter filter = new SameTokenGlobalFilter(props);

        MockHttpServletRequest appReq = new MockHttpServletRequest("GET", "/application/secret");
        appReq.setContextPath("/app");
        MockHttpServletResponse appRes = new MockHttpServletResponse();
        filter.doFilter(appReq, appRes, new MockFilterChain());
        assertThat(appRes.getContentAsString()).contains("\"code\":403");

        // 动态 Same-Token 并发安全刷新
        try (MockedStatic<SaSameUtil> sameMock = mockStatic(SaSameUtil.class)) {
            sameMock.when(SaSameUtil::getTokenNh).thenReturn(null, "DYN-TOK-1");
            sameMock.when(SaSameUtil::getToken).thenReturn("DYN-TOK-1");
            assertThat(SameTokenCheckSupport.getDynamicTokenSafely()).isEqualTo("DYN-TOK-1");
        }
    }
}
