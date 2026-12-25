package io.github.atengk.boot.web.autoconfigure;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.module.SimpleModule;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.web.aspect.OperateLogAspect;
import io.github.atengk.boot.web.aspect.WebLogAspect;
import io.github.atengk.boot.web.audit.DefaultOperateLogStorageProvider;
import io.github.atengk.boot.web.audit.OperateLogStorageProvider;
import io.github.atengk.boot.web.audit.OperateLogUrlCustomizer;
import io.github.atengk.boot.web.cors.CorsOriginProvider;
import io.github.atengk.boot.web.cors.DefaultCorsOriginProvider;
import io.github.atengk.boot.web.cors.DynamicCorsConfigurationSource;
import io.github.atengk.boot.web.filter.ContentCachingFilter;
import io.github.atengk.boot.web.filter.PayloadLoggingFilter;
import io.github.atengk.boot.web.filter.SecurityHeadersFilter;
import io.github.atengk.boot.web.filter.SlowRequestFilter;
import io.github.atengk.boot.web.handler.ErrorMessageResolver;
import io.github.atengk.boot.web.handler.GlobalExceptionCustomizer;
import io.github.atengk.boot.web.handler.GlobalExceptionHandler;
import io.github.atengk.boot.web.ip.properties.IpAccessControlProperties;
import io.github.atengk.boot.web.jackson.JacksonCustomizer;
import io.github.atengk.boot.web.properties.WebProperties;
import io.github.atengk.boot.web.ready.ApplicationReadyCardListener;
import io.github.atengk.boot.web.ready.ProductionSanityChecker;
import io.github.atengk.boot.web.sign.aspect.ApiSignAspect;
import io.github.atengk.boot.web.trace.TraceFilter;
import io.github.atengk.boot.web.util.IpUtil;
import io.github.atengk.boot.web.version.properties.ApiVersionProperties;
import io.github.atengk.boot.web.xss.XssCleaner;
import io.github.atengk.boot.web.xss.XssFilter;
import io.github.atengk.boot.web.xss.XssStringDeserializer;
import io.github.atengk.boot.web.xss.annotation.XssIgnore;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Primary;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.env.Environment;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.util.StringUtils;
import org.springframework.util.unit.DataSize;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.filter.CorsFilter;
import org.springframework.web.filter.ShallowEtagHeaderFilter;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;

/**
 * Web 运行时增强自动配置类
 * 负责装配全链路追踪 TraceFilter、全局异常防御处理器、Jackson 日期与长整型定制、动态安全 CORS、
 * 请求体可重读与直通有界采样日志、慢请求监控、OWASP 安全响应头、MVC 隔离式 XSS 防护、审计切面与生产自检
 *
 * @author Ateng
 * @since 2026-10-15
 */
@AutoConfiguration(
        before = JacksonAutoConfiguration.class,
        afterName = "io.github.atengk.boot.core.autoconfigure.AtengAsyncAutoConfiguration"
)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(prefix = "ateng.boot.web", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(WebProperties.class)
public class AtengWebAutoConfiguration {

    /**
     * 注册全链路追踪过滤器，显式指定最高优先级确保最先执行与最后清理
     *
     * @param webProperties 配置属性
     * @param environment   Spring 运行环境（用于动态解析 Actuator base-path / path-mapping）
     * @return FilterRegistrationBean 实例
     */
    @Bean
    @ConditionalOnProperty(prefix = "ateng.boot.web.trace", name = "enabled", havingValue = "true", matchIfMissing = true)
    @ConditionalOnMissingBean(name = "traceFilterRegistration")
    public FilterRegistrationBean<TraceFilter> traceFilterRegistration(WebProperties webProperties,
                                                                       Environment environment) {
        TraceFilter filter = new TraceFilter(webProperties, environment);
        FilterRegistrationBean<TraceFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setOrder(TraceFilter.ORDER);
        return registration;
    }

    /**
     * 条件装配通用的请求体可重读与防爆过滤器
     * 在独立开启 body-cache 或开启 API 加签验签、传输层加解密、Payload 采样日志时激活，关闭时零包装开销
     *
     * @param webProperties 配置属性
     * @return FilterRegistrationBean 实例
     */
    @Bean
    @Conditional(ContentCachingCondition.class)
    @ConditionalOnMissingBean(name = "contentCachingFilterRegistration")
    public FilterRegistrationBean<ContentCachingFilter> contentCachingFilterRegistration(WebProperties webProperties) {
        // 在 body-cache / sign / crypto 三者配置中取最大安全载荷上限，杜绝配置互相覆盖缩小
        DataSize maxBodySize = webProperties.getBodyCache().getMaxBodySize();
        long maxBytes = maxBodySize != null ? maxBodySize.toBytes() : 2L * 1024 * 1024;
        if (webProperties.getSign().isEnabled() && webProperties.getSign().getMaxBodySize() != null) {
            long signBytes = webProperties.getSign().getMaxBodySize().toBytes();
            if (signBytes > maxBytes) {
                maxBodySize = webProperties.getSign().getMaxBodySize();
                maxBytes = signBytes;
            }
        }
        if (webProperties.getCrypto().isEnabled() && webProperties.getCrypto().getMaxBodySize() != null) {
            long cryptoBytes = webProperties.getCrypto().getMaxBodySize().toBytes();
            if (cryptoBytes > maxBytes) {
                maxBodySize = webProperties.getCrypto().getMaxBodySize();
            }
        }
        boolean useHttpStatus = webProperties.getBodyCache().isUseHttpStatus()
                || (webProperties.getCrypto().isEnabled() && webProperties.getCrypto().isUseHttpStatus());
        ContentCachingFilter filter = new ContentCachingFilter(
                maxBodySize,
                webProperties.getBodyCache().getExcludeUrls(),
                useHttpStatus
        );
        FilterRegistrationBean<ContentCachingFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setOrder(ContentCachingFilter.ORDER);
        return registration;
    }

    /**
     * 条件注册 HTTP Payload 双向安全采样日志过滤器
     *
     * @param webProperties              Web 配置属性
     * @param payloadLoggingFilterProvider 自定义 PayloadLoggingFilter 提供者
     * @return FilterRegistrationBean 实例
     */
    @Bean
    @ConditionalOnProperty(prefix = "ateng.boot.web.payload-log", name = "enabled", havingValue = "true")
    @ConditionalOnMissingBean(name = "payloadLoggingFilterRegistration")
    public FilterRegistrationBean<PayloadLoggingFilter> payloadLoggingFilterRegistration(
            WebProperties webProperties,
            ObjectProvider<PayloadLoggingFilter> payloadLoggingFilterProvider) {
        PayloadLoggingFilter filter = payloadLoggingFilterProvider.getIfAvailable(() ->
                new PayloadLoggingFilter(webProperties.getPayloadLog()));
        FilterRegistrationBean<PayloadLoggingFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setOrder(PayloadLoggingFilter.ORDER);
        return registration;
    }

    /**
     * 注册慢请求性能主动告警过滤器
     *
     * @param webProperties             Web 配置属性
     * @param slowRequestFilterProvider 自定义 SlowRequestFilter 提供者
     * @param eventPublisherProvider    Spring 事件发布器提供者
     * @return FilterRegistrationBean 实例
     */
    @Bean
    @ConditionalOnProperty(prefix = "ateng.boot.web.slow-request", name = "enabled", havingValue = "true", matchIfMissing = true)
    @ConditionalOnMissingBean(name = "slowRequestFilterRegistration")
    public FilterRegistrationBean<SlowRequestFilter> slowRequestFilterRegistration(
            WebProperties webProperties,
            ObjectProvider<SlowRequestFilter> slowRequestFilterProvider,
            ObjectProvider<ApplicationEventPublisher> eventPublisherProvider) {
        SlowRequestFilter filter = slowRequestFilterProvider.getIfAvailable(() ->
                new SlowRequestFilter(webProperties.getSlowRequest(), eventPublisherProvider.getIfAvailable()));
        FilterRegistrationBean<SlowRequestFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setOrder(SlowRequestFilter.ORDER);
        return registration;
    }

    /**
     * 注册 HTTP 安全响应头防御与容器指纹清洗过滤器
     * 位于 TraceFilter(+0) 之后（+5），覆盖 IP/CORS/413 前置短路响应与 /error 分发
     *
     * @param webProperties                 Web 配置属性
     * @param securityHeadersFilterProvider 自定义 SecurityHeadersFilter 提供者
     * @return FilterRegistrationBean 实例
     */
    @Bean
    @ConditionalOnProperty(prefix = "ateng.boot.web.security-headers", name = "enabled", havingValue = "true", matchIfMissing = true)
    @ConditionalOnMissingBean(name = "securityHeadersFilterRegistration")
    public FilterRegistrationBean<SecurityHeadersFilter> securityHeadersFilterRegistration(
            WebProperties webProperties,
            ObjectProvider<SecurityHeadersFilter> securityHeadersFilterProvider) {
        SecurityHeadersFilter filter = securityHeadersFilterProvider.getIfAvailable(() ->
                new SecurityHeadersFilter(webProperties.getSecurityHeaders()));
        FilterRegistrationBean<SecurityHeadersFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setOrder(SecurityHeadersFilter.ORDER);
        return registration;
    }

    /**
     * 条件装配 Spring 官方 ShallowEtagHeaderFilter 协商缓存过滤器
     *
     * @param webProperties Web 配置属性
     * @return FilterRegistrationBean 实例
     */
    @Bean
    @ConditionalOnProperty(prefix = "ateng.boot.web.etag", name = "enabled", havingValue = "true")
    @ConditionalOnMissingBean(name = "shallowEtagHeaderFilterRegistration")
    public FilterRegistrationBean<ShallowEtagHeaderFilter> shallowEtagHeaderFilterRegistration(WebProperties webProperties) {
        ShallowEtagHeaderFilter filter = new ShallowEtagHeaderFilter();
        filter.setWriteWeakETag(webProperties.getEtag().isWriteWeakETag());
        FilterRegistrationBean<ShallowEtagHeaderFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setOrder(TraceFilter.ORDER + 70);
        return registration;
    }

    /**
     * 注册 XSS 安全清洗器
     *
     * @param webProperties Web 配置属性
     * @return XssCleaner 实例
     */
    @Bean
    @ConditionalOnProperty(prefix = "ateng.boot.web.xss", name = "enabled", havingValue = "true")
    @ConditionalOnMissingBean(XssCleaner.class)
    public XssCleaner xssCleaner(WebProperties webProperties) {
        return new XssCleaner(webProperties.getXss().getMode());
    }

    /**
     * 注册 XSS 跨站脚本安全清洗过滤器（自动豁免生效的签名、加密、追踪与版本请求头）
     *
     * @param webProperties               Web 配置属性
     * @param xssCleaner                  XSS 清洗器
     * @param xssFilterProvider           自定义 XssFilter 提供者
     * @param apiVersionPropertiesProvider 可选 API 版本属性提供者
     * @return FilterRegistrationBean 实例
     */
    @Bean
    @ConditionalOnProperty(prefix = "ateng.boot.web.xss", name = "enabled", havingValue = "true")
    @ConditionalOnMissingBean(name = "xssFilterRegistration")
    public FilterRegistrationBean<XssFilter> xssFilterRegistration(
            WebProperties webProperties,
            XssCleaner xssCleaner,
            ObjectProvider<XssFilter> xssFilterProvider,
            ObjectProvider<ApiVersionProperties> apiVersionPropertiesProvider) {
        List<String> extraExcludeHeaders = resolveEffectiveFrameworkHeaders(
                webProperties, apiVersionPropertiesProvider.getIfAvailable());
        XssFilter filter = xssFilterProvider.getIfAvailable(() ->
                new XssFilter(webProperties.getXss(), xssCleaner, extraExcludeHeaders));
        FilterRegistrationBean<XssFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setOrder(XssFilter.ORDER);
        return registration;
    }

    private List<String> resolveEffectiveFrameworkHeaders(WebProperties webProperties,
                                                          ApiVersionProperties apiVersionProps) {
        List<String> headers = new ArrayList<>();
        if (webProperties != null && webProperties.getTrace() != null
                && StringUtils.hasText(webProperties.getTrace().getHeader())) {
            headers.add(webProperties.getTrace().getHeader().trim());
        }
        if (apiVersionProps != null && StringUtils.hasText(apiVersionProps.getHeader())) {
            headers.add(apiVersionProps.getHeader().trim());
        }
        WebProperties.SignProperties signProps = webProperties != null ? webProperties.getSign() : null;
        if (signProps != null && signProps.isEnabled()) {
            headers.add(StringUtils.hasText(signProps.getHeaderAppId()) ? signProps.getHeaderAppId().trim() : ApiSignAspect.HEADER_APP_ID);
            headers.add(StringUtils.hasText(signProps.getHeaderTimestamp()) ? signProps.getHeaderTimestamp().trim() : ApiSignAspect.HEADER_TIMESTAMP);
            headers.add(StringUtils.hasText(signProps.getHeaderNonce()) ? signProps.getHeaderNonce().trim() : ApiSignAspect.HEADER_NONCE);
            headers.add(StringUtils.hasText(signProps.getHeaderSignature()) ? signProps.getHeaderSignature().trim() : ApiSignAspect.HEADER_SIGNATURE);
        }
        WebProperties.CryptoProperties cryptoProps = webProperties != null ? webProperties.getCrypto() : null;
        if (cryptoProps != null && cryptoProps.isEnabled()) {
            if (StringUtils.hasText(cryptoProps.getHeaderAppId())) {
                headers.add(cryptoProps.getHeaderAppId().trim());
            }
            if (StringUtils.hasText(cryptoProps.getHeaderEncryptKey())) {
                headers.add(cryptoProps.getHeaderEncryptKey().trim());
            }
            if (StringUtils.hasText(cryptoProps.getHeaderEncryptIv())) {
                headers.add(cryptoProps.getHeaderEncryptIv().trim());
            }
            if (StringUtils.hasText(cryptoProps.getHeaderKeyId())) {
                headers.add(cryptoProps.getHeaderKeyId().trim());
            }
            if (StringUtils.hasText(cryptoProps.getHeaderEncryptAlg())) {
                headers.add(cryptoProps.getHeaderEncryptAlg().trim());
            }
        }
        return headers;
    }

    /**
     * 注册 MVC 入口隔离式 JSON XSS 清洗与 Controller 级 {@link XssIgnore} 拦截器配置
     * <p>
     * 严守 ADR-0012“内存真明文”不变量：仅在 Spring MVC {@link MappingJackson2HttpMessageConverter} 的专属拷贝
     * {@link ObjectMapper} 上挂载 {@link XssStringDeserializer}，绝不污染容器全局单例 {@link ObjectMapper} 与
     * {@link JsonUtil}（确保 MQ、定时任务、缓存及内部 {@code JsonUtil.deepClone} 全程保持原始明文）。
     * </p>
     *
     * @param xssCleaner XSS 清洗器
     * @return WebMvcConfigurer 实例
     */
    @Bean
    @ConditionalOnClass({WebMvcConfigurer.class, MappingJackson2HttpMessageConverter.class})
    @ConditionalOnProperty(prefix = "ateng.boot.web.xss", name = "enabled", havingValue = "true")
    @ConditionalOnMissingBean(name = "xssWebMvcConfigurer")
    public WebMvcConfigurer xssWebMvcConfigurer(XssCleaner xssCleaner) {
        return new WebMvcConfigurer() {
            @Override
            public void extendMessageConverters(List<HttpMessageConverter<?>> converters) {
                if (converters == null || converters.isEmpty()) {
                    return;
                }
                for (HttpMessageConverter<?> converter : converters) {
                    if (converter instanceof MappingJackson2HttpMessageConverter jacksonConverter) {
                        ObjectMapper isolatedMapper = jacksonConverter.getObjectMapper().copy();
                        SimpleModule xssModule = new SimpleModule("AtengXssStringModule");
                        xssModule.addDeserializer(String.class, new XssStringDeserializer(xssCleaner));
                        isolatedMapper.registerModule(xssModule);
                        jacksonConverter.setObjectMapper(isolatedMapper);
                    }
                }
            }

            @Override
            public void addInterceptors(InterceptorRegistry registry) {
                registry.addInterceptor(new HandlerInterceptor() {
                    @Override
                    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
                        if (handler instanceof HandlerMethod hm) {
                            boolean ignored = AnnotatedElementUtils.hasAnnotation(hm.getMethod(), XssIgnore.class)
                                    || AnnotatedElementUtils.hasAnnotation(hm.getBeanType(), XssIgnore.class);
                            if (ignored) {
                                request.setAttribute(XssFilter.XSS_SKIP_ATTRIBUTE, Boolean.TRUE);
                            }
                        }
                        return true;
                    }
                });
            }
        };
    }

    /**
     * 注册全局统一异常安全拦截处理器
     *
     * @param customizerProvider           全局异常定制器提供者
     * @param errorMessageResolverProvider 可选错误消息国际化解析器提供者
     * @param webProperties                Web 配置属性
     * @return GlobalExceptionHandler 实例
     */
    @Bean
    @ConditionalOnMissingBean(GlobalExceptionHandler.class)
    public GlobalExceptionHandler globalExceptionHandler(
            ObjectProvider<GlobalExceptionCustomizer> customizerProvider,
            ObjectProvider<ErrorMessageResolver> errorMessageResolverProvider,
            WebProperties webProperties) {
        return new GlobalExceptionHandler(
                customizerProvider.orderedStream().toList(),
                errorMessageResolverProvider.getIfAvailable(),
                webProperties.getException()
        );
    }

    /**
     * 注册 Jackson 格式化定制器
     *
     * @param webProperties 配置属性
     * @return JacksonCustomizer 实例
     */
    @Bean
    @ConditionalOnClass(Jackson2ObjectMapperBuilderCustomizer.class)
    @ConditionalOnMissingBean(JacksonCustomizer.class)
    public JacksonCustomizer jacksonCustomizer(WebProperties webProperties) {
        return new JacksonCustomizer(webProperties);
    }

    /**
     * 注册默认动态 CORS 来源提供者
     *
     * @param webProperties 配置属性
     * @return CorsOriginProvider 实例
     */
    @Bean
    @ConditionalOnProperty(prefix = "ateng.boot.web.cors", name = "enabled", havingValue = "true")
    @ConditionalOnMissingBean(CorsOriginProvider.class)
    public CorsOriginProvider corsOriginProvider(WebProperties webProperties) {
        return new DefaultCorsOriginProvider(webProperties.getCors());
    }

    /**
     * 注册动态 CORS 配置源
     *
     * @param originProvider 跨域来源提供者 SPI
     * @param webProperties  配置属性
     * @return CorsConfigurationSource 实例
     */
    @Bean
    @Primary
    @ConditionalOnProperty(prefix = "ateng.boot.web.cors", name = "enabled", havingValue = "true")
    @ConditionalOnMissingBean(name = "corsConfigurationSource")
    public CorsConfigurationSource corsConfigurationSource(CorsOriginProvider originProvider,
                                                           WebProperties webProperties) {
        return new DynamicCorsConfigurationSource(originProvider, webProperties.getCors());
    }

    /**
     * 注册 CORS 跨域过滤器 FilterRegistrationBean，显式指定高优先级保证在业务过滤器前执行
     * 避免注册独立裸 CorsFilter Bean 引发用户覆写 Registration 后二次自动注册冲突
     *
     * @param corsConfigurationSource 跨域配置源
     * @param corsFilterProvider      用户自定义 CorsFilter 提供者
     * @return FilterRegistrationBean 实例
     */
    @Bean
    @ConditionalOnProperty(prefix = "ateng.boot.web.cors", name = "enabled", havingValue = "true")
    @ConditionalOnMissingBean(name = "corsFilterRegistration")
    public FilterRegistrationBean<CorsFilter> corsFilterRegistration(
            @Qualifier("corsConfigurationSource") CorsConfigurationSource corsConfigurationSource,
            ObjectProvider<CorsFilter> corsFilterProvider) {
        CorsFilter filter = corsFilterProvider.getIfAvailable(() -> new CorsFilter(corsConfigurationSource));
        FilterRegistrationBean<CorsFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setOrder(TraceFilter.ORDER + 20);
        return registration;
    }

    /**
     * 注册 Web 接口审计日志切面
     *
     * @param objectMapperProvider Jackson ObjectMapper 提供者
     * @param webProperties        Web 配置属性
     * @return WebLogAspect 切面实例
     */
    @Bean
    @ConditionalOnClass({ProceedingJoinPoint.class, Aspect.class})
    @ConditionalOnProperty(prefix = "ateng.boot.web.log", name = "enabled", havingValue = "true")
    @ConditionalOnMissingBean(WebLogAspect.class)
    public WebLogAspect webLogAspect(ObjectProvider<ObjectMapper> objectMapperProvider,
                                     WebProperties webProperties) {
        return new WebLogAspect(objectMapperProvider.getIfAvailable(JsonUtil::getObjectMapper), webProperties);
    }

    /**
     * 注册默认操作审计存储提供者（基于 SLF4J 输出格式化 JSON，默认回退受管 JsonUtil ObjectMapper）
     *
     * @param objectMapperProvider Jackson ObjectMapper 提供者
     * @return OperateLogStorageProvider 实例
     */
    @Bean
    @ConditionalOnProperty(prefix = "ateng.boot.web.operate-log", name = "enabled", havingValue = "true", matchIfMissing = true)
    @ConditionalOnMissingBean(OperateLogStorageProvider.class)
    public OperateLogStorageProvider defaultOperateLogStorageProvider(ObjectProvider<ObjectMapper> objectMapperProvider) {
        return new DefaultOperateLogStorageProvider(objectMapperProvider.getIfAvailable(JsonUtil::getObjectMapper));
    }

    /**
     * 注册结构化操作审计切面
     *
     * @param storageProvider        审计存储 SPI 提供者
     * @param taskExecutorProvider   异步任务执行器提供者
     * @param objectMapperProvider   Jackson ObjectMapper 提供者
     * @param eventPublisherProvider 事件发布者提供者
     * @param webProperties          Web 配置属性
     * @param urlCustomizerProvider  可选的操作审计 URL 定制器 SPI 提供者
     * @return OperateLogAspect 实例
     */
    @Bean
    @ConditionalOnClass({ProceedingJoinPoint.class, Aspect.class})
    @ConditionalOnProperty(prefix = "ateng.boot.web.operate-log", name = "enabled", havingValue = "true", matchIfMissing = true)
    @ConditionalOnMissingBean(OperateLogAspect.class)
    public OperateLogAspect operateLogAspect(OperateLogStorageProvider storageProvider,
                                             @Qualifier("taskExecutor") ObjectProvider<Executor> taskExecutorProvider,
                                             ObjectProvider<ObjectMapper> objectMapperProvider,
                                             ObjectProvider<ApplicationEventPublisher> eventPublisherProvider,
                                             WebProperties webProperties,
                                             ObjectProvider<OperateLogUrlCustomizer> urlCustomizerProvider) {
        return new OperateLogAspect(
                storageProvider,
                taskExecutorProvider,
                objectMapperProvider.getIfAvailable(JsonUtil::getObjectMapper),
                eventPublisherProvider.getIfAvailable(),
                webProperties,
                urlCustomizerProvider.orderedStream().toList()
        );
    }

    /**
     * 构建同步全局与 IP 访问控制授信反向代理清单至 {@link IpUtil} 基线的容器初始化与销毁复位器
     *
     * @param webPropertiesProvider             可选的 Web 配置属性提供者
     * @param ipAccessControlPropertiesProvider 可选的 IP 访问控制配置属性提供者
     * @return 实现 SmartInitializingSingleton 与 DisposableBean 的生命周期协调器
     */
    public static SmartInitializingSingleton createTrustedProxiesInitializer(
            ObjectProvider<WebProperties> webPropertiesProvider,
            ObjectProvider<IpAccessControlProperties> ipAccessControlPropertiesProvider) {
        return new TrustedProxiesLifecycleCoordinator(webPropertiesProvider, ipAccessControlPropertiesProvider);
    }

    /**
     * 容器初始化完成后将全局与 IP 访问控制配置中的授信反向代理清单及转发头白名单注入 IpUtil 防伪造基线，
     * 并在容器销毁时对称复位避免多上下文交叉污染
     */
    @Bean
    @ConditionalOnMissingBean(name = {"webTrustedProxiesInitializer", "ipAccessControlTrustedProxiesInitializer"})
    public SmartInitializingSingleton webTrustedProxiesInitializer(
            ObjectProvider<WebProperties> webPropertiesProvider,
            ObjectProvider<IpAccessControlProperties> ipAccessControlPropertiesProvider) {
        return createTrustedProxiesInitializer(webPropertiesProvider, ipAccessControlPropertiesProvider);
    }

    /**
     * 容器初始化完成后自动将受管的定制 ObjectMapper 绑定至 JsonUtil 静态门面
     *
     * @param objectMapperProvider ObjectMapper 提供者
     * @return SmartInitializingSingleton 实例
     */
    @Bean
    @ConditionalOnClass(JsonUtil.class)
    @ConditionalOnMissingBean(name = "jsonUtilInitializer")
    public SmartInitializingSingleton jsonUtilInitializer(
            ObjectProvider<ObjectMapper> objectMapperProvider) {
        return () -> {
            ObjectMapper objectMapper = objectMapperProvider.getIfAvailable();
            if (objectMapper != null) {
                JsonUtil.init(objectMapper);
            }
        };
    }

    /**
     * 自动装配生产环境高危配置防呆前置自检器
     *
     * @param webProperties Web 配置属性
     * @return ProductionSanityChecker 实例
     */
    @Bean
    @ConditionalOnMissingBean(ProductionSanityChecker.class)
    @ConditionalOnProperty(prefix = "ateng.boot.web.sanity-check", name = "enabled", havingValue = "true", matchIfMissing = true)
    public ProductionSanityChecker productionSanityChecker(WebProperties webProperties) {
        return new ProductionSanityChecker(webProperties);
    }

    /**
     * 自动装配服务启动就绪总览卡片监听器
     *
     * @param webProperties Web 配置属性
     * @return ApplicationReadyCardListener 实例
     */
    @Bean
    @ConditionalOnMissingBean(ApplicationReadyCardListener.class)
    @ConditionalOnProperty(prefix = "ateng.boot.web.ready-card", name = "enabled", havingValue = "true", matchIfMissing = true)
    public ApplicationReadyCardListener applicationReadyCardListener(WebProperties webProperties) {
        return new ApplicationReadyCardListener(webProperties);
    }

    /**
     * 授信反向代理与转发头白名单生命周期同步协调器（启动期同步，容器关闭期对称复位）
     */
    private static final class TrustedProxiesLifecycleCoordinator implements SmartInitializingSingleton, DisposableBean {

        private final ObjectProvider<WebProperties> webPropertiesProvider;
        private final ObjectProvider<IpAccessControlProperties> ipAccessControlPropertiesProvider;

        private TrustedProxiesLifecycleCoordinator(
                ObjectProvider<WebProperties> webPropertiesProvider,
                ObjectProvider<IpAccessControlProperties> ipAccessControlPropertiesProvider) {
            this.webPropertiesProvider = webPropertiesProvider;
            this.ipAccessControlPropertiesProvider = ipAccessControlPropertiesProvider;
        }

        @Override
        public void afterSingletonsInstantiated() {
            WebProperties webProps = webPropertiesProvider.getIfAvailable();
            IpAccessControlProperties ipProps = ipAccessControlPropertiesProvider.getIfAvailable();
            IpUtil.configureDefaultTrustedProxies(
                    webProps != null ? webProps.getTrustedProxies() : null,
                    ipProps != null ? ipProps.getTrustedProxies() : null
            );
            if (webProps != null) {
                IpUtil.configureDefaultForwardHeaders(
                        webProps.getTrustedForwardHeaders(),
                        webProps.isTrustRfcForwardedHeader()
                );
            }
        }

        @Override
        public void destroy() {
            IpUtil.resetDefaultTrustedProxies();
        }
    }
}
