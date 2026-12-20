package io.github.atengk.boot.job.snail.support;

import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.TenantContextHolder.TenantSnapshot;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.util.SpringUtil;
import io.github.atengk.boot.job.snail.annotation.AtengSnailJob;
import io.github.atengk.boot.job.snail.context.SnailJobContext;
import io.github.atengk.boot.job.snail.context.SnailJobContextHolder;
import io.github.atengk.boot.job.snail.env.SnailJobEnvironmentPostProcessor;
import io.github.atengk.boot.job.snail.properties.SnailJobProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.BeansException;
import org.springframework.boot.context.properties.bind.BindResult;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Environment;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.function.Supplier;

/**
 * {@code ateng-boot-job-snail} 内部共享辅助工具
 *
 * <p>集中收口受管线程池解析、服务端多节点解析、原生属性存在性探测、四维与调度上下文异步透传包装、
 * 注解名称解析及基本类型默认值查表，避免模板类、切面、扫描器与测试助手之间出现重复逻辑或异常静默吞咽。</p>
 *
 * @author Ateng
 * @since 2026-11-19
 */
public final class SnailJobInternalSupport {

    public static final int DEFAULT_SERVER_PORT = 17888;
    private static final String ATTACHED_CONFIG_PROPERTIES_NAME = "configurationProperties";

    private static final Logger log = LoggerFactory.getLogger(SnailJobInternalSupport.class);

    private static final Map<Class<?>, Object> PRIMITIVE_DEFAULTS = Map.of(
            boolean.class, Boolean.FALSE,
            byte.class, (byte) 0,
            short.class, (short) 0,
            int.class, 0,
            long.class, 0L,
            float.class, 0.0f,
            double.class, 0.0d,
            char.class, '\0'
    );

    private SnailJobInternalSupport() {
    }

    /**
     * 解析当前生效的受管线程池执行器
     *
     * <p>当 {@code managedPoolEnabled} 为 {@code false} 时直接返回 {@code null}（禁止从 Spring 回捞），
     * 保障关闭开关可确定退回调用线程或同步执行。</p>
     *
     * @param explicitExecutor   显式注入的执行器
     * @param managedPoolEnabled 是否允许启用 Core 受管线程池
     * @return 受管线程池实例；禁用或容器未注册时返回 {@code null}
     */
    public static Executor resolveManagedExecutor(Executor explicitExecutor, boolean managedPoolEnabled) {
        if (!managedPoolEnabled) {
            return null;
        }
        if (explicitExecutor != null) {
            return explicitExecutor;
        }
        try {
            return SpringUtil.getBean("taskExecutor", Executor.class);
        } catch (BeansException | IllegalStateException ex) {
            log.debug("未检测到 Core 受管线程池 [taskExecutor]，退化为当前线程执行: {}", ex.getMessage());
            return null;
        }
    }

    /**
     * 统一解析 {@link AtengSnailJob} 注解声明的任务名称（{@code name} 与 {@code value} 互为别名）
     *
     * @param annotation   方法或类级注解实例
     * @param fallbackName 未显式指定名称时的回退名
     * @return 解析后的任务名称
     */
    public static String resolveStandaloneJobName(AtengSnailJob annotation, String fallbackName) {
        if (annotation != null) {
            if (StringUtils.hasText(annotation.name())) {
                return annotation.name().trim();
            }
            if (StringUtils.hasText(annotation.value())) {
                return annotation.value().trim();
            }
        }
        return fallbackName != null ? fallbackName.trim() : "";
    }

    /**
     * 查找 Java 基本类型对应的零值包装对象（非基本类型返回 {@code null}）
     *
     * @param primitiveType 参数类型
     * @return 基本类型默认值或 {@code null}
     */
    public static Object defaultPrimitiveValue(Class<?> primitiveType) {
        return primitiveType != null ? PRIMITIVE_DEFAULTS.get(primitiveType) : null;
    }

    /**
     * 为异步动作捕获并在工作线程绑定与还原 MDC、User、Tenant 与 {@link SnailJobContext}
     *
     * @param supplier 异步执行的业务动作
     * @param <T>      返回值类型
     * @return 携带上下文快照透传能力的新 {@link Supplier}
     */
    public static <T> Supplier<T> wrapWithContext(Supplier<T> supplier) {
        Map<String, String> capturedMdc = MDC.getCopyOfContextMap();
        String capturedUser = UserContextHolder.getExplicit();
        TenantSnapshot capturedTenant = TenantContextHolder.capture();
        SnailJobContext capturedJobContext = SnailJobContextHolder.get();

        return () -> {
            Map<String, String> prevMdc = MDC.getCopyOfContextMap();
            String prevUser = UserContextHolder.getExplicit();
            TenantSnapshot prevTenant = TenantContextHolder.capturePrevious();
            SnailJobContext prevJobContext = SnailJobContextHolder.get();
            try {
                restoreMdc(capturedMdc);
                restoreUser(capturedUser);
                TenantContextHolder.restore(capturedTenant);
                SnailJobContextHolder.set(capturedJobContext);
                return supplier.get();
            } finally {
                SnailJobContextHolder.set(prevJobContext);
                TenantContextHolder.restore(prevTenant);
                restoreUser(prevUser);
                restoreMdc(prevMdc);
            }
        };
    }

    private static void restoreMdc(Map<String, String> contextMap) {
        if (contextMap != null) {
            MDC.setContextMap(contextMap);
        } else {
            MDC.clear();
        }
    }

    private static void restoreUser(String user) {
        if (user != null) {
            UserContextHolder.set(user);
        } else {
            UserContextHolder.clear();
        }
    }

    /**
     * 规范解析逗号分隔的服务端节点地址列表（自动去重、裁剪空白，支持 IPv4/域名与 IPv6 {@code [host]:port}，非法端口回退默认端口 17888）
     *
     * @param serverConfig 逗号分隔的服务端地址字符串
     * @return 去重后的只读服务端节点列表
     */
    public static List<ServerNode> parseServerNodes(String serverConfig) {
        if (!StringUtils.hasText(serverConfig)) {
            return Collections.emptyList();
        }
        String[] rawNodes = serverConfig.split(",");
        Set<ServerNode> nodes = new LinkedHashSet<>();
        for (String rawNode : rawNodes) {
            String clean = rawNode != null ? rawNode.trim() : "";
            if (clean.isEmpty()) {
                continue;
            }
            ServerNode parsed = parseSingleNode(clean);
            if (parsed != null) {
                nodes.add(parsed);
            }
        }
        return nodes.isEmpty() ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(nodes));
    }

    private static ServerNode parseSingleNode(String clean) {
        String host = clean;
        int port = DEFAULT_SERVER_PORT;
        if (clean.startsWith("[")) {
            int closeBracket = clean.indexOf(']');
            if (closeBracket <= 1) {
                log.warn("[SnailJob] 服务端地址 [{}] 格式不合法，已跳过该节点", clean);
                return null;
            }
            host = clean.substring(1, closeBracket).trim();
            if (closeBracket + 1 < clean.length()) {
                if (clean.charAt(closeBracket + 1) != ':') {
                    log.warn("[SnailJob] 服务端地址 [{}] 括号后包含非法字符，已跳过该节点", clean);
                    return null;
                }
                port = parsePortSafely(clean.substring(closeBracket + 2).trim(), clean);
            }
        } else {
            int firstColon = clean.indexOf(':');
            int lastColon = clean.lastIndexOf(':');
            if (firstColon > 0 && firstColon == lastColon) {
                host = clean.substring(0, lastColon).trim();
                port = parsePortSafely(clean.substring(lastColon + 1).trim(), clean);
            } else if (firstColon == 0) {
                log.warn("[SnailJob] 服务端地址 [{}] 缺少有效主机名，已跳过该节点", clean);
                return null;
            }
        }
        if (!StringUtils.hasText(host)) {
            return null;
        }
        String label = (host.contains(":") && !host.startsWith("["))
                ? "[" + host + "]:" + port
                : host + ":" + port;
        return new ServerNode(host, port, label);
    }

    private static int parsePortSafely(String portText, String rawNode) {
        if (!StringUtils.hasText(portText)) {
            return DEFAULT_SERVER_PORT;
        }
        try {
            int parsed = Integer.parseInt(portText);
            if (parsed < 1 || parsed > 65535) {
                log.warn("[SnailJob] 服务端节点 [{}] 端口超出有效范围 [1..65535]，已回退默认端口 {}", rawNode, DEFAULT_SERVER_PORT);
                return DEFAULT_SERVER_PORT;
            }
            return parsed;
        } catch (NumberFormatException ex) {
            log.warn("[SnailJob] 服务端节点 [{}] 端口解析失败，已回退默认端口 {}", rawNode, DEFAULT_SERVER_PORT);
            return DEFAULT_SERVER_PORT;
        }
    }

    /**
     * 判断业务工程是否显式配置了原生 {@code snail-job.*} 属性（排除 {@link SnailJobEnvironmentPostProcessor} 自动注入源，支持宽松绑定）
     *
     * @param environment Spring 运行期环境变量
     * @param propertyKey 原生属性键（kebab-case 规范形式）
     * @return true 表示存在外部显式原生配置，桥接逻辑不得覆写
     */
    public static boolean hasExplicitNativeProperty(Environment environment, String propertyKey) {
        if (environment == null || !StringUtils.hasText(propertyKey)) {
            return false;
        }
        if (environment instanceof ConfigurableEnvironment configurable) {
            MutablePropertySources filtered = new MutablePropertySources();
            for (PropertySource<?> ps : configurable.getPropertySources()) {
                String name = ps.getName();
                if (!SnailJobEnvironmentPostProcessor.PROPERTY_SOURCE_NAME.equals(name)
                        && !ATTACHED_CONFIG_PROPERTIES_NAME.equals(name)) {
                    filtered.addLast(ps);
                }
            }
            Binder binder = new Binder(ConfigurationPropertySources.from(filtered));
            BindResult<Object> bound = binder.bind(propertyKey, Object.class);
            if (!bound.isBound() || bound.get() == null) {
                return false;
            }
            Object val = bound.get();
            return !(val instanceof String str) || StringUtils.hasText(str);
        }
        return StringUtils.hasText(environment.getProperty(propertyKey));
    }

    /**
     * 解析当前生效的 SnailJob 服务端地址字符串（优先 {@code ateng.boot.job.snail.server}，缺失时回退探测原生 {@code snail-job.enabled + snail-job.server.host}）
     *
     * @param properties  统一配置属性（可为 null）
     * @param environment Spring 运行环境（可为 null）
     * @return 生效的服务端节点文本；未配置有效地址时返回空字符串
     */
    public static String resolveEffectiveServer(SnailJobProperties properties, Environment environment) {
        if (properties != null && !parseServerNodes(properties.getServer()).isEmpty()) {
            return properties.getServer().trim();
        }
        if (environment != null) {
            Binder binder = Binder.get(environment);
            boolean nativeEnabled = Boolean.TRUE.equals(
                    binder.bind("snail-job.enabled", Boolean.class).orElse(Boolean.FALSE));
            String nativeHost = binder.bind("snail-job.server.host", String.class).orElse(null);
            if (nativeEnabled && StringUtils.hasText(nativeHost)) {
                Integer nativePort = binder.bind("snail-job.server.port", Integer.class).orElse(null);
                int port = (nativePort != null && nativePort >= 1 && nativePort <= 65535)
                        ? nativePort
                        : DEFAULT_SERVER_PORT;
                return formatHostForUri(nativeHost) + ":" + port;
            }
        }
        return "";
    }

    /**
     * 为 HTTP/URI 上下文规范化主机名格式（裸 IPv6 地址自动包裹方括号）
     *
     * @param host 主机名或 IP
     * @return 规范化后的 URI 主机文本
     */
    public static String formatHostForUri(String host) {
        if (!StringUtils.hasText(host)) {
            return "";
        }
        String trimmed = host.trim();
        return (trimmed.contains(":") && !trimmed.startsWith("["))
                ? "[" + trimmed + "]"
                : trimmed;
    }

    /**
     * 规范化服务端节点描述符
     *
     * @param host 主机名或 IP
     * @param port 通信端口
     * @param raw  规范化 {@code host:port} 标签
     */
    public record ServerNode(String host, int port, String raw) {
    }
}
