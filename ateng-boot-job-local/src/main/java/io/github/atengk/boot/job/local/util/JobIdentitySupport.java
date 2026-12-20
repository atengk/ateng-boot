package io.github.atengk.boot.job.local.util;

import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.job.local.properties.JobLocalProperties;
import org.springframework.core.env.Environment;
import org.springframework.util.StringUtils;

import java.net.InetAddress;
import java.time.ZoneId;

/**
 * 定时调度双层身份（应用命名空间、实例节点标识）、键空间隔离与时区解析支持工具
 *
 * @author Ateng
 * @since 2026-12-16
 */
public final class JobIdentitySupport {

    public static final String DEFAULT_LOCK_KEY_PREFIX = "ateng:job:lock:";
    public static final String DEFAULT_SYNC_TOPIC = "ateng:job:local:sync";
    public static final String DEFAULT_ALERT_KEY_PREFIX = "ateng:job:alert:";

    private JobIdentitySupport() {
    }

    /**
     * 解析应用级命名空间（用于共享 Redis / JDBC 锁表下跨服务隔离、同应用多实例共享）
     * <p>
     * 优先级：显式 {@code ateng.boot.job.local.namespace} &gt; 当 {@code isolate-by-application-name=true}
     * 时的 {@code spring.application.name} &gt; 空字符串。
     * </p>
     *
     * @param properties 模块配置属性
     * @param environment Spring 运行时环境
     * @return 清洗后的命名空间（无有效命名空间时返回空字符串）
     */
    public static String resolveNamespace(JobLocalProperties properties, Environment environment) {
        if (properties != null && StringUtils.hasText(properties.getNamespace())) {
            return normalizeSegment(properties.getNamespace());
        }
        boolean isolateByApp = properties == null || properties.isIsolateByApplicationName();
        if (isolateByApp && environment != null) {
            String appName = environment.getProperty("spring.application.name");
            if (StringUtils.hasText(appName)) {
                return normalizeSegment(appName);
            }
        }
        return "";
    }

    /**
     * 解析当前实例全模块统一节点标识（顶层 {@code node-id} 优先，向后兼容回退 {@code cluster-sync.node-id}）
     *
     * @param properties 模块配置属性
     * @return 实例节点唯一标识
     */
    public static String resolveNodeId(JobLocalProperties properties) {
        if (properties != null) {
            if (StringUtils.hasText(properties.getNodeId())) {
                return properties.getNodeId().trim();
            }
            if (properties.getClusterSync() != null && StringUtils.hasText(properties.getClusterSync().getNodeId())) {
                return properties.getClusterSync().getNodeId().trim();
            }
        }
        return generateDefaultNodeId();
    }

    /**
     * 生成默认防碰撞实例节点标识：{@code <hostname>:<8位随机UUID>}
     *
     * @return 节点标识
     */
    public static String generateDefaultNodeId() {
        return resolveHostName() + ":" + IdUtil.fastSimpleUUID().substring(0, 8);
    }

    /**
     * 按应用命名空间隔离键前缀（若用户已显式配置非默认前缀，绝不重复拼接）
     *
     * @param configuredPrefix 用户配置前缀
     * @param defaultPrefix    框架默认前缀
     * @param namespace        生效命名空间
     * @return 最终生效前缀（始终以 {@code :} 结尾）
     */
    public static String resolveNamespacedKeyPrefix(String configuredPrefix, String defaultPrefix, String namespace) {
        String effectiveDefault = StringUtils.hasText(defaultPrefix) ? defaultPrefix.trim() : "";
        String normalizedConfigured = StringUtils.hasText(configuredPrefix) ? configuredPrefix.trim() : effectiveDefault;
        if (!StringUtils.hasText(namespace)) {
            return normalizedConfigured;
        }
        if (normalizedConfigured.equals(effectiveDefault)) {
            return effectiveDefault + namespace.trim() + ":";
        }
        return normalizedConfigured;
    }

    /**
     * 按应用命名空间隔离同步广播频道主题（若用户已显式配置非默认主题，绝不重复拼接）
     *
     * @param configuredTopic 用户配置主题
     * @param defaultTopic    框架默认主题
     * @param namespace       生效命名空间
     * @return 最终生效主题名称
     */
    public static String resolveNamespacedTopic(String configuredTopic, String defaultTopic, String namespace) {
        String effectiveDefault = StringUtils.hasText(defaultTopic) ? defaultTopic.trim() : DEFAULT_SYNC_TOPIC;
        String normalizedConfigured = StringUtils.hasText(configuredTopic) ? configuredTopic.trim() : effectiveDefault;
        if (!StringUtils.hasText(namespace)) {
            return normalizedConfigured;
        }
        if (normalizedConfigured.equals(effectiveDefault)) {
            return effectiveDefault + ":" + namespace.trim();
        }
        return normalizedConfigured;
    }

    /**
     * 解析任务级与全局级生效时区（均为空时沿用 JVM 系统默认时区）
     *
     * @param jobZone    任务级时区文本
     * @param globalZone 全局默认时区文本
     * @return 解析并校验合法的 ZoneId
     */
    public static ZoneId resolveZoneId(String jobZone, String globalZone) {
        String effective = StringUtils.hasText(jobZone) ? jobZone.trim()
                : (StringUtils.hasText(globalZone) ? globalZone.trim() : null);
        if (effective == null) {
            return ZoneId.systemDefault();
        }
        try {
            return ZoneId.of(effective);
        } catch (Exception ex) {
            throw new IllegalArgumentException("Invalid job time zone ID: [" + effective + "]", ex);
        }
    }

    /**
     * 解析并校验时区文本为标准 ID（若为空返回 null）
     *
     * @param zoneText 时区文本
     * @return 规范化时区 ID 或 null
     */
    public static String normalizeAndValidateZone(String zoneText) {
        if (!StringUtils.hasText(zoneText)) {
            return null;
        }
        String trimmed = zoneText.trim();
        try {
            return ZoneId.of(trimmed).getId();
        } catch (Exception ex) {
            throw new IllegalArgumentException("Invalid job time zone ID: [" + trimmed + "]", ex);
        }
    }

    private static String normalizeSegment(String raw) {
        return raw.trim().replaceAll("\\s+", "-");
    }

    private static String resolveHostName() {
        try {
            String hostName = InetAddress.getLocalHost().getHostName();
            if (StringUtils.hasText(hostName)) {
                return hostName.trim();
            }
        } catch (Exception ignored) {
            // 忽略主机名解析异常并回退默认前缀
        }
        return "node";
    }
}
