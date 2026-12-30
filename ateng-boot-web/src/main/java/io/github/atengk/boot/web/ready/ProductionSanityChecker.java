package io.github.atengk.boot.web.ready;

import io.github.atengk.boot.web.crypto.enums.CryptoAadMode;
import io.github.atengk.boot.web.properties.WebProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.BeanFactoryUtils;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationListener;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;
import org.springframework.util.ClassUtils;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 生产环境高危配置防呆前置自检器
 * <p>
 * 当检测到活跃 Profile 命中生产环境标识（默认 {@code prod}/{@code production}/{@code prod-*}/{@code prod_*}，支持通过
 * {@code ateng.boot.web.sanity-check.production-profiles} 扩展）时，全维扫描 Swagger/OpenAPI 公网暴露、Payload 全量日志、
 * CORS 凭据通配/本地环回放行、PreStop 端点无鉴权暴露、API 签名/加解密安全降级、Actuator 全量暴露、错误栈泄漏、
 * 跨租户放行开关及短信/邮件沙箱等高危隐患；支持通过 {@code fail-on-critical=true} 对致命隐患执行启动阻断。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-30
 */
public class ProductionSanityChecker implements ApplicationListener<ApplicationReadyEvent>, Ordered {

    private static final Logger log = LoggerFactory.getLogger(ProductionSanityChecker.class);

    public static final String CRITICAL_PREFIX = "[SECURITY-CRITICAL]";
    public static final String WARN_PREFIX = "[SECURITY-WARN]";

    private final WebProperties webProperties;

    public ProductionSanityChecker(WebProperties webProperties) {
        this.webProperties = webProperties;
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE - 10;
    }

    @Override
    public void onApplicationEvent(ApplicationReadyEvent event) {
        if (webProperties != null && !webProperties.getSanityCheck().isEnabled()) {
            return;
        }
        Environment environment = event.getApplicationContext().getEnvironment();
        List<String> warnings = checkSanity(environment, event.getApplicationContext());
        List<String> criticals = new ArrayList<>();
        for (String warning : warnings) {
            if (warning.startsWith(CRITICAL_PREFIX)) {
                log.error(warning);
                criticals.add(warning);
            } else {
                log.warn(warning);
            }
        }
        if (webProperties != null && webProperties.getSanityCheck().isFailOnCritical() && !criticals.isEmpty()) {
            throw new IllegalStateException("生产环境安全自检命中 " + criticals.size()
                    + " 项致命高危配置，已按 fail-on-critical=true 策略阻断启动: " + String.join(" | ", criticals));
        }
    }

    /**
     * 判断当前环境是否处于生产环境 Profile
     *
     * @param environment Spring 运行时环境
     * @return true 若命中内置或自定义生产 Profile
     */
    public boolean isProductionProfile(Environment environment) {
        if (environment == null) {
            return false;
        }
        String[] activeProfiles = environment.getActiveProfiles();
        if (activeProfiles == null || activeProfiles.length == 0) {
            return false;
        }
        Set<String> customProdProfiles = new LinkedHashSet<>();
        if (webProperties != null && webProperties.getSanityCheck() != null
                && webProperties.getSanityCheck().getProductionProfiles() != null) {
            for (String p : webProperties.getSanityCheck().getProductionProfiles()) {
                if (StringUtils.hasText(p)) {
                    customProdProfiles.add(p.trim().toLowerCase(Locale.ROOT));
                }
            }
        }
        for (String profile : activeProfiles) {
            if (profile != null) {
                String lower = profile.trim().toLowerCase(Locale.ROOT);
                if ("prod".equals(lower) || "production".equals(lower)
                        || lower.startsWith("prod-") || lower.startsWith("prod_")
                        || customProdProfiles.contains(lower)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 执行生产环境安全隐患自检扫描
     *
     * @param environment Spring 运行时环境
     * @param context     Spring 应用上下文（允许为 null）
     * @return 触发的安全警示信息清单
     */
    public List<String> checkSanity(Environment environment, ApplicationContext context) {
        List<String> warnings = new ArrayList<>();
        if (!isProductionProfile(environment)) {
            return warnings;
        }
        ClassLoader classLoader = (context != null) ? context.getClassLoader() : ClassUtils.getDefaultClassLoader();

        // 1. Swagger / OpenAPI / Knife4j 接口文档公网暴露自检
        if (DocDetectionHelper.isSpringDocEnabled(classLoader, environment)) {
            warnings.add(WARN_PREFIX + " Swagger/OpenAPI 在生产环境中处于启用状态！建议显式配置 'springdoc.api-docs.enabled=false' 与 'springdoc.swagger-ui.enabled=false' 防止敏感接口契约对外泄漏。");
        }

        if (DocDetectionHelper.isKnife4jEnabled(classLoader, environment)) {
            warnings.add(WARN_PREFIX + " Knife4j 增强文档在生产环境中处于启用状态！建议在生产环境显式配置 'knife4j.enable=false' 或 'knife4j.production=true'。");
        }

        // 2. HTTP Payload 全量请求/响应体采样日志自检
        if (webProperties != null && webProperties.getPayloadLog() != null && webProperties.getPayloadLog().isEnabled()) {
            warnings.add(WARN_PREFIX + " HTTP Payload 双向采样日志 ('ateng.boot.web.payload-log.enabled') 在生产环境中处于开启状态！请求/响应全量载荷可能导致高并发性能损耗或敏感凭据落盘。");
        }

        // 3. H2 内存数据库 Web 控制台暴露自检
        boolean h2ConsoleEnabled = environment.getProperty("spring.h2.console.enabled", Boolean.class, false);
        if (h2ConsoleEnabled) {
            warnings.add(WARN_PREFIX + " H2 Web 控制台 ('spring.h2.console.enabled') 在生产环境中处于开启状态！存在严重未经授权的数据库管理控制台公网暴露风险。");
        }

        // 4. Web 自身高危安全配置全维自检（CORS / Shutdown / Sign / Crypto / Actuator / Error / Tenant）
        checkWebSecuritySanity(environment, warnings);

        // 5. 短信基础设施生产环境 Mock 通道与测试沙箱防呆自检
        checkSmsMockAndSandboxSanity(environment, context, classLoader, warnings);

        // 6. 邮件基础设施生产环境测试沙箱防呆自检
        checkMailSandboxSanity(environment, classLoader, warnings);

        return warnings;
    }

    private void checkWebSecuritySanity(Environment environment, List<String> warnings) {
        if (webProperties != null) {
            // 4.1 CORS 安全基线
            WebProperties.CorsProperties cors = webProperties.getCors();
            if (cors != null && cors.isEnabled()) {
                if (cors.isAllowLocalhost()) {
                    warnings.add(WARN_PREFIX + " 动态 CORS 本地环回放行 ('ateng.boot.web.cors.allow-localhost=true') 在生产环境中处于开启状态！建议生产环境显式设为 false。");
                }
                if (Boolean.TRUE.equals(cors.getAllowCredentials()) && cors.getAllowedOrigins() != null) {
                    for (String origin : cors.getAllowedOrigins()) {
                        if (origin != null && ("*".equals(origin.trim()) || "null".equalsIgnoreCase(origin.trim()))) {
                            warnings.add(CRITICAL_PREFIX + " 动态 CORS 同时配置了 'allow-credentials=true' 与不安全来源 '" + origin.trim()
                                    + "'！存在跨域凭据窃取风险，运行期已强制 Fail-Closed 拦截，请立即修正配置。");
                            break;
                        }
                    }
                }
            }

            // 4.2 Graceful Shutdown PreStop 暴露面自检
            WebProperties.GracefulShutdownProperties shutdown = webProperties.getShutdown();
            if (shutdown != null && shutdown.isEnabled()) {
                if (shutdown.isAllowGetTrigger()) {
                    warnings.add(WARN_PREFIX + " 优雅停机兼容 GET 触发开关 ('ateng.boot.web.shutdown.allow-get-trigger=true') 在生产环境中处于开启状态！建议改用 HTTP POST 触发并关闭该开关以防预取/扫描误摘流。");
                }
                if (Boolean.TRUE.equals(shutdown.getMvcEndpointEnabled())
                        && (shutdown.getAllowedIps() == null || shutdown.getAllowedIps().isEmpty())
                        && !StringUtils.hasText(shutdown.getToken())) {
                    warnings.add(CRITICAL_PREFIX + " MVC 优雅停机端点 ('ateng.boot.web.shutdown.mvc-endpoint-enabled=true') 已清空 allowed-ips 且未配置 token，存在公网未认证触发永久摘流 DoS 风险！");
                }
            }

            // 4.3 API 双向签名降级项自检
            WebProperties.SignProperties sign = webProperties.getSign();
            if (sign != null && sign.isEnabled()) {
                if (!sign.isRequireNonceStore()) {
                    warnings.add(WARN_PREFIX + " API 签名防重放开关 ('ateng.boot.web.sign.require-nonce-store=false') 在生产环境中已关闭！请求在时间窗内可被无限重放。");
                }
                if (sign.isAllowDefaultFallback()) {
                    warnings.add(WARN_PREFIX + " API 签名全局默认密钥回退 ('ateng.boot.web.sign.allow-default-fallback=true') 在生产环境中已开启！多应用接入场景下建议显式配置 apps 或自定义 SignKeyProvider。");
                }
                if (sign.isFailOpen()) {
                    warnings.add(CRITICAL_PREFIX + " API 签名降级放行 ('ateng.boot.web.sign.fail-open=true') 在生产环境中处于开启状态！Nonce 存储故障时将绕过重放防护。");
                }
            }

            // 4.4 API 报文混合加解密 AAD 自检
            WebProperties.CryptoProperties crypto = webProperties.getCrypto();
            if (crypto != null && crypto.isEnabled()) {
                if (crypto.resolveEffectiveAadMode() == CryptoAadMode.NONE) {
                    warnings.add(WARN_PREFIX + " API 报文加解密 AAD 认证绑定 ('ateng.boot.web.crypto.aad-mode=NONE') 在生产环境中处于关闭状态！建议切换为 STANDARD 或 STRICT 防止跨接口/跨方向密文移植。");
                }
                if (crypto.isAllowClientAlgorithmOverride()) {
                    warnings.add(WARN_PREFIX + " API 报文加解密允许客户端请求头覆盖算法 ('ateng.boot.web.crypto.allow-client-algorithm-override=true') 在生产环境中已开启！建议关闭防止算法降级。");
                }
            }
        }

        // 4.5 Actuator 端点通配暴露自检
        String actuatorInclude = environment.getProperty("management.endpoints.web.exposure.include", "");
        if (StringUtils.hasText(actuatorInclude)) {
            for (String item : actuatorInclude.split(",")) {
                if ("*".equals(item.trim())) {
                    warnings.add(WARN_PREFIX + " Spring Boot Actuator 配置了通配全量暴露 ('management.endpoints.web.exposure.include=*')！建议生产环境按最小权限显式枚举 health,info,prometheus 等端点。");
                    break;
                }
            }
        }

        // 4.6 错误堆栈对外暴露自检
        String includeStacktrace = environment.getProperty("server.error.include-stacktrace", "");
        if ("always".equalsIgnoreCase(includeStacktrace.trim())) {
            warnings.add(WARN_PREFIX + " Spring Boot 异常堆栈对外输出 ('server.error.include-stacktrace=always') 在生产环境中处于开启状态！可能导致内部代码路径与依赖信息泄漏。");
        }

        // 4.7 多租户入站头绕过开关自检
        boolean allowInboundIgnoreTenant = environment.getProperty("ateng.boot.core.tenant.allow-inbound-ignore-tenant", Boolean.class, false);
        if (allowInboundIgnoreTenant) {
            warnings.add(CRITICAL_PREFIX + " 跨租户入站头放行开关 ('ateng.boot.core.tenant.allow-inbound-ignore-tenant=true') 在生产环境中处于开启状态！存在客户端伪造请求头绕过多租户数据隔离的致命风险。");
        }
    }

    private void checkSmsMockAndSandboxSanity(Environment environment,
                                              ApplicationContext context,
                                              ClassLoader classLoader,
                                              List<String> warnings) {
        boolean smsModulePresent = ClassUtils.isPresent("io.github.atengk.boot.sms.template.SmsTemplate", classLoader)
                || ClassUtils.isPresent("io.github.atengk.boot.sms.registry.SmsChannelProvider", classLoader)
                || environment.containsProperty("ateng.boot.sms.enabled")
                || environment.containsProperty("ateng.boot.sms.default-channel")
                || environment.containsProperty("ateng.boot.sms.sandbox.enabled")
                || environment.containsProperty("ateng.boot.sms.sandbox.log-only")
                || environment.containsProperty("ateng.boot.sms.allow-mock-in-prod")
                || !collectSmsChannelNames(environment).isEmpty();
        if (!smsModulePresent) {
            return;
        }
        boolean smsEnabled = environment.getProperty("ateng.boot.sms.enabled", Boolean.class, true);
        if (!smsEnabled) {
            return;
        }
        boolean allowMockInProd = environment.getProperty("ateng.boot.sms.allow-mock-in-prod", Boolean.class, false);
        boolean sandboxEnabled = environment.getProperty("ateng.boot.sms.sandbox.enabled", Boolean.class, false);
        boolean sandboxLogOnly = environment.getProperty("ateng.boot.sms.sandbox.log-only", Boolean.class, false);
        boolean hasDynamicProvider = hasBeanOfType(context, classLoader, "io.github.atengk.boot.sms.registry.SmsChannelProvider");
        boolean canExemptDynamicMode = hasDynamicProvider && !sandboxEnabled && !sandboxLogOnly && !allowMockInProd;

        String rawDefaultChannel = environment.getProperty("ateng.boot.sms.default-channel", "mock");
        String defaultChannel = (rawDefaultChannel != null && !rawDefaultChannel.isBlank()) ? rawDefaultChannel.trim() : "mock";

        boolean defaultIsMock;
        if ("mock".equalsIgnoreCase(defaultChannel)) {
            boolean explicitStaticMockChannel = hasExplicitMockChannel(environment, defaultChannel);
            defaultIsMock = !canExemptDynamicMode || explicitStaticMockChannel;
        } else if ("load-balance".equalsIgnoreCase(defaultChannel)) {
            Set<String> channelNames = collectSmsChannelNames(environment);
            if (channelNames.isEmpty()) {
                defaultIsMock = !canExemptDynamicMode;
            } else {
                defaultIsMock = areAllChannelsMock(environment, channelNames);
            }
        } else {
            defaultIsMock = isMockChannel(environment, defaultChannel);
        }

        if (defaultIsMock) {
            warnings.add(WARN_PREFIX + " 短信默认通道 ('ateng.boot.sms.default-channel=" + defaultChannel
                    + "') 在生产环境中指向 Mock 模拟驱动 (allow-mock-in-prod=" + allowMockInProd
                    + ")！请配置真实云厂商短信渠道以防验证码与业务通知静默空跑。");
        }
        if (allowMockInProd) {
            warnings.add(WARN_PREFIX + " 短信生产环境 Mock/沙箱放行开关 ('ateng.boot.sms.allow-mock-in-prod=true') 在生产环境中处于开启状态！请确认仅用于受控演练并及时关闭。");
        }
        appendSandboxAndLogOnlyWarnings("短信", "ateng.boot.sms", sandboxEnabled, sandboxLogOnly,
                "allow-mock-in-prod", String.valueOf(allowMockInProd), "一旦开启沙箱将禁止真实短信外发。", warnings);
    }

    private void checkMailSandboxSanity(Environment environment, ClassLoader classLoader, List<String> warnings) {
        boolean mailModulePresent = ClassUtils.isPresent("io.github.atengk.boot.mail.template.MailTemplate", classLoader)
                || environment.containsProperty("ateng.boot.mail.enabled")
                || environment.containsProperty("ateng.boot.mail.sandbox.enabled")
                || environment.containsProperty("ateng.boot.mail.sandbox.log-only");
        if (!mailModulePresent) {
            return;
        }
        boolean mailEnabled = environment.getProperty("ateng.boot.mail.enabled", Boolean.class, true);
        if (!mailEnabled) {
            return;
        }
        boolean sandboxEnabled = environment.getProperty("ateng.boot.mail.sandbox.enabled", Boolean.class, false);
        boolean logOnly = environment.getProperty("ateng.boot.mail.sandbox.log-only", Boolean.class, false);
        appendSandboxAndLogOnlyWarnings("邮件", "ateng.boot.mail", sandboxEnabled, logOnly,
                "log-only", String.valueOf(logOnly), "一旦开启沙箱将禁止真实 SMTP 外发。", warnings);
    }

    private static void appendSandboxAndLogOnlyWarnings(String channelLabel,
                                                        String propertyPrefix,
                                                        boolean sandboxEnabled,
                                                        boolean logOnly,
                                                        String sandboxContextKey,
                                                        String sandboxContextVal,
                                                        String logOnlyImpactHint,
                                                        List<String> warnings) {
        if (sandboxEnabled) {
            warnings.add(WARN_PREFIX + " " + channelLabel + "测试安全沙箱 ('" + propertyPrefix + ".sandbox.enabled=true') 在生产环境中处于开启状态 ("
                    + sandboxContextKey + "=" + sandboxContextVal + ")！可能导致真实客户" + channelLabel + "被静默拦截或重定向。");
        }
        if (logOnly) {
            warnings.add(WARN_PREFIX + " " + channelLabel + "沙箱纯日志模拟开关 ('" + propertyPrefix + ".sandbox.log-only=true') 在生产环境中处于开启状态 (sandbox.enabled="
                    + sandboxEnabled + ")！" + logOnlyImpactHint);
        }
    }

    private static boolean hasBeanOfType(ApplicationContext context, ClassLoader classLoader, String typeName) {
        if (context == null || !ClassUtils.isPresent(typeName, classLoader)) {
            return false;
        }
        try {
            Class<?> targetClass = ClassUtils.forName(typeName, classLoader);
            String[] beanNames = BeanFactoryUtils.beanNamesForTypeIncludingAncestors(context, targetClass, true, false);
            return beanNames.length > 0;
        } catch (Exception | LinkageError ex) {
            log.debug("探测容器 Bean 类型 [{}] 失败: {}", typeName, ex.getMessage());
            return false;
        }
    }

    private static boolean hasExplicitMockChannel(Environment environment, String defaultChannel) {
        Set<String> channelNames = collectSmsChannelNames(environment);
        for (String name : channelNames) {
            if (defaultChannel.equalsIgnoreCase(name.trim()) && isMockChannel(environment, name)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 使用 Spring Boot {@link Binder} 宽松绑定收集所有短信通道名（原生兼容 YAML、Properties 与环境变量）
     */
    private static Set<String> collectSmsChannelNames(Environment environment) {
        if (environment == null) {
            return Collections.emptySet();
        }
        try {
            Map<String, Object> bound = Binder.get(environment)
                    .bind("ateng.boot.sms.channels", Bindable.mapOf(String.class, Object.class))
                    .orElse(Collections.emptyMap());
            if (bound.isEmpty()) {
                return Collections.emptySet();
            }
            return new LinkedHashSet<>(bound.keySet());
        } catch (Exception ex) {
            log.debug("宽松绑定探测 ateng.boot.sms.channels 失败: {}", ex.getMessage());
            return Collections.emptySet();
        }
    }

    private static boolean areAllChannelsMock(Environment environment, Set<String> channelNames) {
        if (channelNames.isEmpty()) {
            return true;
        }
        for (String name : channelNames) {
            if (!isMockChannel(environment, name)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isMockChannel(Environment environment, String name) {
        String prefix = "ateng.boot.sms.channels." + name;
        String supplier = Binder.get(environment).bind(prefix + ".supplier", String.class).orElse("");
        String providerCode = Binder.get(environment).bind(prefix + ".provider-code", String.class).orElse("");
        return "mock".equalsIgnoreCase(providerCode.trim())
                || (providerCode.isBlank() && "mock".equalsIgnoreCase(supplier.trim()));
    }
}
