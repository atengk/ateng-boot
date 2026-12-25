package io.github.atengk.boot.core.env;

import io.github.atengk.boot.core.properties.NetProperties;
import io.github.atengk.boot.core.properties.SystemProperties;
import io.github.atengk.boot.core.util.NetUtil;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;

import java.lang.management.ManagementFactory;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TimeZone;
import java.util.function.Supplier;

/**
 * 核心系统基线与运行环境后处理器
 * <p>
 * 在 Spring Boot 容器启动极早阶段按正交职责执行全局系统防卫：
 * 1. 优先独立绑定 {@code ateng.boot.core.net.*} 网络通信与网卡探测配置至 {@link NetUtil}（不受 {@code system.enabled} 开关影响）；
 * 2. 若 {@code ateng.boot.core.system.enabled=true}（默认）：当未显式传入 {@code -Djava.awt.headless} 时开启无头模式，并注入 10 秒 JVM 默认连接与读取超时保底；
 * 3. 若 {@code ateng.boot.core.system.timezone-guard-enabled=true}（默认）：校准全局时区（尊重显式配置或显式 {@code -Duser.timezone}，缺省回退 {@code Asia/Shanghai}），
 *    不再在启动期无效覆写只读的 {@code file.encoding} 系统属性。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-30
 */
public class SystemEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    /**
     * 系统默认属性源名称
     */
    public static final String PROPERTY_SOURCE_NAME = "atengSystemDefaults";

    /**
     * 默认连接与读取超时时间（毫秒）：10 秒
     */
    public static final String DEFAULT_NETWORK_TIMEOUT_MS = "10000";

    /**
     * 默认时区标识
     */
    public static final String DEFAULT_TIMEZONE = "Asia/Shanghai";

    /**
     * 执行优先级：低于大部分配置加载器，以便用户配置优先
     */
    public static final int ORDER = Ordered.LOWEST_PRECEDENCE - 5;

    private static final String JVM_TIMEZONE_ARG_PREFIX = "-Duser.timezone=";

    private final Supplier<List<String>> jvmInputArgsSupplier;

    /**
     * 默认无参构造器（供 Spring Boot {@code EnvironmentPostProcessor} 机制反射装配）
     */
    public SystemEnvironmentPostProcessor() {
        this(() -> ManagementFactory.getRuntimeMXBean().getInputArguments());
    }

    /**
     * 可注入 JVM 启动参数源的包内构造器（便于单测精准模拟 {@code -Duser.timezone=...}）
     *
     * @param jvmInputArgsSupplier JVM 启动参数列表提供者
     */
    SystemEnvironmentPostProcessor(Supplier<List<String>> jvmInputArgsSupplier) {
        this.jvmInputArgsSupplier = Objects.requireNonNull(jvmInputArgsSupplier, "jvmInputArgsSupplier 不能为 null");
    }

    @Override
    public int getOrder() {
        return ORDER;
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        if (environment == null) {
            return;
        }

        Binder binder = Binder.get(environment);

        // 1. 优先独立绑定网络通信与网卡探测配置并同步至 NetUtil，不受 system.enabled 或 timezone-guard-enabled 开关制约
        applyNetworkConfiguration(binder);

        // 2. 通过 Spring Binder 绑定系统防卫配置（完整支持宽松命名与环境变量）
        SystemProperties systemProps = binder
                .bind("ateng.boot.core.system", SystemProperties.class)
                .orElseGet(SystemProperties::new);
        if (!systemProps.isEnabled()) {
            return;
        }

        // 3. 激活 Headless 模式与底层网络默认超时保底（10s），尊重用户显式 JVM 参数
        applyHeadlessAndNetworkTimeoutBaseline();

        // 4. 时区校准防卫子开关校验（默认 true，为 false 时跳过默认时区校准）
        if (!systemProps.isTimezoneGuardEnabled()) {
            return;
        }

        // 5. 校准目标时区（优先使用显式配置项，其次尊重显式 -Duser.timezone，缺省回退 Asia/Shanghai）
        String targetTimezone = resolveEffectiveTimezone(environment, systemProps);
        applyTimezoneBaseline(targetTimezone);

        Map<String, Object> defaults = new LinkedHashMap<>();
        defaults.put("ateng.boot.core.system.timezone", targetTimezone);
        defaults.put("user.timezone", targetTimezone);
        MapPropertySource propertySource = new MapPropertySource(PROPERTY_SOURCE_NAME, defaults);
        if (environment.getPropertySources().contains(PROPERTY_SOURCE_NAME)) {
            environment.getPropertySources().replace(PROPERTY_SOURCE_NAME, propertySource);
        } else {
            environment.getPropertySources().addLast(propertySource);
        }
    }

    /**
     * 绑定网络通信配置并同步至 NetUtil
     *
     * @param binder Spring 属性绑定器
     */
    private void applyNetworkConfiguration(Binder binder) {
        try {
            NetProperties netProperties = binder
                    .bind("ateng.boot.core.net", NetProperties.class)
                    .orElseGet(NetProperties::new);
            NetUtil.configure(
                    netProperties.getPreferredIp(),
                    netProperties.getPreferredNetworks(),
                    netProperties.getIgnoredInterfaces()
            );
        } catch (Exception ex) {
            System.err.println("[ATENG] Failed to bind ateng.boot.core.net properties: " + ex.getMessage());
        }
    }

    /**
     * 应用 Headless 与底层网络超时保底基线（仅在未显式指定对应 JVM 参数时设置默认值）
     */
    private void applyHeadlessAndNetworkTimeoutBaseline() {
        if (System.getProperty("java.awt.headless") == null) {
            System.setProperty("java.awt.headless", "true");
        }

        // 注入 JVM 底层网络连接与读取保底超时（防第三方无超时客户端无限挂起）
        if (System.getProperty("sun.net.client.defaultConnectTimeout") == null) {
            System.setProperty("sun.net.client.defaultConnectTimeout", DEFAULT_NETWORK_TIMEOUT_MS);
        }
        if (System.getProperty("sun.net.client.defaultReadTimeout") == null) {
            System.setProperty("sun.net.client.defaultReadTimeout", DEFAULT_NETWORK_TIMEOUT_MS);
        }
    }

    private String resolveEffectiveTimezone(ConfigurableEnvironment environment, SystemProperties systemProps) {
        boolean explicitConfig = hasUserProperty(environment, "ateng.boot.core.system.timezone");
        if (explicitConfig && systemProps.getTimezone() != null && !systemProps.getTimezone().isBlank()) {
            return systemProps.getTimezone().trim();
        }
        // 仅尊重显式传入的 JVM 启动参数 -Duser.timezone=...；
        // 不读取 System.getProperty("user.timezone")，避免 HotSpot 在早期调用 TimeZone.getDefault() 后将容器默认 Etc/UTC 回填进系统属性导致误跳过校准
        String explicitJvmTimezone = resolveExplicitJvmTimezoneArg();
        if (explicitJvmTimezone != null) {
            return explicitJvmTimezone;
        }
        return (systemProps.getTimezone() != null && !systemProps.getTimezone().isBlank())
                ? systemProps.getTimezone().trim()
                : DEFAULT_TIMEZONE;
    }

    private String resolveExplicitJvmTimezoneArg() {
        List<String> inputArgs = jvmInputArgsSupplier.get();
        if (inputArgs == null || inputArgs.isEmpty()) {
            return null;
        }
        String resolved = null;
        for (String arg : inputArgs) {
            if (arg != null && arg.startsWith(JVM_TIMEZONE_ARG_PREFIX)) {
                String value = arg.substring(JVM_TIMEZONE_ARG_PREFIX.length()).trim();
                if (!value.isEmpty()) {
                    resolved = value;
                }
            }
        }
        return resolved;
    }

    private static boolean hasUserProperty(ConfigurableEnvironment environment, String key) {
        for (PropertySource<?> ps : environment.getPropertySources()) {
            if (!PROPERTY_SOURCE_NAME.equals(ps.getName()) && ps.containsProperty(key)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 应用系统时区校准防卫
     *
     * @param timezone 目标时区标识
     */
    private void applyTimezoneBaseline(String timezone) {
        try {
            ZoneId zoneId = ZoneId.of(timezone);
            TimeZone.setDefault(TimeZone.getTimeZone(zoneId));
            System.setProperty("user.timezone", zoneId.getId());
        } catch (Exception ex) {
            System.err.println("[ATENG] Failed to configure system timezone [" + timezone + "]: " + ex.getMessage());
        }
    }
}
