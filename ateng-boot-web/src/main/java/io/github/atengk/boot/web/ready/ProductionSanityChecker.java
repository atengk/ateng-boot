package io.github.atengk.boot.web.ready;

import io.github.atengk.boot.web.properties.WebProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.BeanFactoryUtils;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationListener;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.Environment;
import org.springframework.core.env.PropertySource;
import org.springframework.util.ClassUtils;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 生产环境高危配置防呆前置自检器
 * 当检测到活跃 Profile 包含 prod/production 时，扫描 Swagger/OpenAPI 公网暴露、全量 Payload 日志等安全隐患
 *
 * @author Ateng
 * @since 2026-10-30
 */
public class ProductionSanityChecker implements ApplicationListener<ApplicationReadyEvent>, Ordered {

    private static final Logger log = LoggerFactory.getLogger(ProductionSanityChecker.class);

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
        for (String warning : warnings) {
            log.warn(warning);
        }
    }

    /**
     * 判断当前环境是否处于生产环境 Profile
     *
     * @param environment Spring 运行时环境
     * @return true 若包含 prod/production 相关 Profile
     */
    public boolean isProductionProfile(Environment environment) {
        if (environment == null) {
            return false;
        }
        String[] activeProfiles = environment.getActiveProfiles();
        if (activeProfiles == null || activeProfiles.length == 0) {
            return false;
        }
        for (String profile : activeProfiles) {
            if (profile != null) {
                String lower = profile.trim().toLowerCase();
                if ("prod".equals(lower) || "production".equals(lower)
                        || lower.startsWith("prod-") || lower.startsWith("prod_")) {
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
            warnings.add("[SECURITY-WARN] Swagger/OpenAPI 在生产环境中处于启用状态！建议显式配置 'springdoc.api-docs.enabled=false' 与 'springdoc.swagger-ui.enabled=false' 防止敏感接口契约对外泄漏。");
        }

        if (DocDetectionHelper.isKnife4jEnabled(classLoader, environment)) {
            warnings.add("[SECURITY-WARN] Knife4j 增强文档在生产环境中处于启用状态！建议在生产环境显式配置 'knife4j.enable=false'。");
        }

        // 2. HTTP Payload 全量请求/响应体采样日志自检
        if (webProperties != null && webProperties.getPayloadLog() != null && webProperties.getPayloadLog().isEnabled()) {
            warnings.add("[SECURITY-WARN] HTTP Payload 双向采样日志 ('ateng.boot.web.payload-log.enabled') 在生产环境中处于开启状态！请求/响应全量载荷可能导致高并发性能损耗或敏感凭据落盘。");
        }

        // 3. H2 内存数据库 Web 控制台暴露自检
        boolean h2ConsoleEnabled = environment.getProperty("spring.h2.console.enabled", Boolean.class, false);
        if (h2ConsoleEnabled) {
            warnings.add("[SECURITY-WARN] H2 Web 控制台 ('spring.h2.console.enabled') 在生产环境中处于开启状态！存在严重未经授权的数据库管理控制台公网暴露风险。");
        }

        // 4. 短信基础设施生产环境 Mock 通道与测试沙箱防呆自检
        checkSmsMockAndSandboxSanity(environment, context, classLoader, warnings);

        // 5. 邮件基础设施生产环境测试沙箱防呆自检
        checkMailSandboxSanity(environment, classLoader, warnings);

        return warnings;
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
                || environment.containsProperty("ateng.boot.sms.allow-mock-in-prod");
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
            String channelSupplier = environment.getProperty("ateng.boot.sms.channels." + defaultChannel + ".supplier", "");
            String channelProviderCode = environment.getProperty("ateng.boot.sms.channels." + defaultChannel + ".provider-code", "");
            defaultIsMock = "mock".equalsIgnoreCase(channelSupplier.trim())
                    || "mock".equalsIgnoreCase(channelProviderCode.trim());
        }

        if (defaultIsMock) {
            warnings.add("[SECURITY-WARN] 短信默认通道 ('ateng.boot.sms.default-channel=" + defaultChannel
                    + "') 在生产环境中指向 Mock 模拟驱动 (allow-mock-in-prod=" + allowMockInProd
                    + ")！请配置真实云厂商短信渠道以防验证码与业务通知静默空跑。");
        }
        if (allowMockInProd) {
            warnings.add("[SECURITY-WARN] 短信生产环境 Mock/沙箱放行开关 ('ateng.boot.sms.allow-mock-in-prod=true') 在生产环境中处于开启状态！请确认仅用于受控演练并及时关闭。");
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
            warnings.add("[SECURITY-WARN] " + channelLabel + "测试安全沙箱 ('" + propertyPrefix + ".sandbox.enabled=true') 在生产环境中处于开启状态 ("
                    + sandboxContextKey + "=" + sandboxContextVal + ")！可能导致真实客户" + channelLabel + "被静默拦截或重定向。");
        }
        if (logOnly) {
            warnings.add("[SECURITY-WARN] " + channelLabel + "沙箱纯日志模拟开关 ('" + propertyPrefix + ".sandbox.log-only=true') 在生产环境中处于开启状态 (sandbox.enabled="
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
        } catch (Throwable ex) {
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

    private static Set<String> collectSmsChannelNames(Environment environment) {
        Set<String> channelNames = new LinkedHashSet<>();
        if (!(environment instanceof ConfigurableEnvironment configurableEnv)) {
            return channelNames;
        }
        String prefix = "ateng.boot.sms.channels.";
        for (PropertySource<?> ps : configurableEnv.getPropertySources()) {
            if (ps instanceof EnumerablePropertySource<?> eps) {
                for (String key : eps.getPropertyNames()) {
                    if (key.startsWith(prefix)) {
                        String rest = key.substring(prefix.length());
                        int dotIdx = rest.indexOf('.');
                        if (dotIdx > 0) {
                            channelNames.add(rest.substring(0, dotIdx));
                        }
                    }
                }
            }
        }
        return channelNames;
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
        String prefix = "ateng.boot.sms.channels.";
        String supplier = environment.getProperty(prefix + name + ".supplier", "");
        String providerCode = environment.getProperty(prefix + name + ".provider-code", "");
        return "mock".equalsIgnoreCase(providerCode.trim())
                || (providerCode.isBlank() && (supplier.isBlank() || "mock".equalsIgnoreCase(supplier.trim())));
    }
}
