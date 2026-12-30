package io.github.atengk.boot.core.env;

import io.github.atengk.boot.core.properties.LoggingProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.util.ClassUtils;
import org.springframework.util.unit.DataSize;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 零 XML 工业级日志引擎环境后处理器
 * <p>
 * 在 Spring Boot 容器启动早期以最低优先级接入原生日志基线：
 * 1. 完全保留 Spring Boot 官方默认控制台与文件格式（ISO-8601 时间戳、PID、应用名、线程名、ANSI 配色与 {@code %wEx} 异常格式），
 *    仅通过 Spring Boot 原生 {@code logging.pattern.correlation} 槽位注入 MDC {@code traceId}（无值时彻底留空，有值时输出 {@code [<traceId>] }）；
 * 2. 正交按需退让守卫：若检测到 Classpath 存在 {@code logback-spring.xml} / {@code logback.xml}
 *    或用户在配置中显式指定了 {@code logging.config}，框架立即全量静默退出；
 *    若仅显式配置了 {@code logging.pattern.correlation}，仅跳过注入默认关联格式而不阻断文件归档；
 *    若仅配置了 {@code logging.pattern.console} / {@code logging.pattern.file} / {@code logging.pattern.dateformat}，
 *    框架不阻断并由 Spring Boot {@code defaults.xml} 自动继承用户自定义格式；
 * 3. 支持开箱即用的磁盘文件持久化落盘（{@code ateng.boot.core.logging.file.enabled: true}）：
 *    自动分流 {@code <appName>-info.log} 与 {@code <appName>-error.log}，支持按天切片、Gzip 压缩与历史自动清理；
 * 4. 提供 {@code ateng.boot.core.logging.enabled} 顶层大开关一键熔断退出。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-30
 */
public class LoggingEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    /**
     * 日志默认属性源名称
     */
    public static final String PROPERTY_SOURCE_NAME = "atengLoggingDefaults";

    /**
     * 默认链路关联格式（复用 Spring Boot 原生 {@code logging.pattern.correlation} 槽位：有 {@code traceId} 时输出 {@code [<traceId>] }，无值时彻底留空）
     */
    public static final String DEFAULT_CORRELATION_PATTERN = "%replace([%X{traceId}] ){'^\\[\\] $', ''}";

    /**
     * 旧版默认控制台彩色日志输出格式（已废弃：现全面复用 Spring Boot 原生格式并仅注入 {@link #DEFAULT_CORRELATION_PATTERN}）
     */
    @Deprecated
    public static final String DEFAULT_CONSOLE_PATTERN =
            "%d{yyyy-MM-dd HH:mm:ss.SSS} %highlight(%-5level) %magenta([%15.15thread]) %green([%replace(%X{traceId}){'^$', 'NO-TRACE'}]) %cyan(%-40.40logger{39}) : %msg%n";

    /**
     * 旧版默认文件纯文本日志输出格式（已废弃：现全面复用 Spring Boot 原生格式并仅注入 {@link #DEFAULT_CORRELATION_PATTERN}）
     */
    @Deprecated
    public static final String DEFAULT_FILE_PATTERN =
            "%d{yyyy-MM-dd HH:mm:ss.SSS} %-5level [%15.15thread] [%replace(%X{traceId}){'^$', 'NO-TRACE'}] %-40.40logger{39} : %msg%n";

    /**
     * 旧版默认日期时间格式（已废弃：现默认跟随 Spring Boot 3.x ISO-8601 带时区格式）
     */
    @Deprecated
    public static final String DEFAULT_DATE_FORMAT = "yyyy-MM-dd HH:mm:ss.SSS";

    /**
     * 内置双文件持久化 Logback 配置文件类路径（支持 INFO 与 ERROR 独立分流）
     */
    public static final String CLASSPATH_LOGBACK_FILE = "classpath:io/github/atengk/boot/core/logging/ateng-logback-file.xml";

    /**
     * 内置单文件持久化 Logback 配置文件类路径
     */
    public static final String CLASSPATH_LOGBACK_FILE_SINGLE = "classpath:io/github/atengk/boot/core/logging/ateng-logback-file-single.xml";

    /**
     * 标准 Logback 自定义配置文件名称候选列表
     */
    private static final String[] STANDARD_LOGBACK_FILES = {
            "logback-test.xml",
            "logback.xml",
            "logback-spring.xml",
            "logback-test.groovy",
            "logback.groovy",
            "logback-spring.groovy"
    };

    /**
     * 执行优先级：低于大部分配置加载器，以便用户配置优先
     */
    public static final int ORDER = Ordered.LOWEST_PRECEDENCE - 5;

    @Override
    public int getOrder() {
        return ORDER;
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        if (environment == null) {
            return;
        }

        // 1. 统一通过 Spring Binder 绑定宽松配置（支持驼峰、短横线、环境变量大写下划线与 DataSize）
        Binder binder = Binder.get(environment);
        LoggingProperties loggingProperties = binder
                .bind("ateng.boot.core.logging", LoggingProperties.class)
                .orElseGet(LoggingProperties::new);

        if (!loggingProperties.isEnabled()) {
            return;
        }

        // 2. 检测是否存在自定义日志配置或用户显式覆写（若存在则 100% 静默退让）
        ClassLoader classLoader = application != null ? application.getClassLoader() : null;
        if (hasCustomLoggingConfiguration(environment, classLoader)) {
            return;
        }

        // 3. 构建默认日志属性源与规范化 Logback 参数
        Map<String, Object> defaults = new LinkedHashMap<>();
        LoggingProperties.FileProperties fileProps = loggingProperties.getFile() != null
                ? loggingProperties.getFile()
                : new LoggingProperties.FileProperties();

        String rawAppName = environment.getProperty("spring.application.name", "application");
        defaults.put("ATENG_LOG_APP_NAME", sanitizeLogAppName(rawAppName));
        String logPath = (fileProps.getPath() != null && !fileProps.getPath().isBlank()) ? fileProps.getPath().trim() : "logs";
        defaults.put("ATENG_LOG_FILE_PATH", logPath);
        defaults.put("ATENG_LOG_MAX_HISTORY", String.valueOf(Math.max(0, fileProps.getMaxHistory())));

        DataSize maxFileSize = (fileProps.getMaxFileSize() != null && fileProps.getMaxFileSize().toBytes() > 0)
                ? fileProps.getMaxFileSize()
                : DataSize.ofMegabytes(100);
        defaults.put("ATENG_LOG_MAX_FILE_SIZE", toLogbackFileSize(maxFileSize));

        DataSize totalSizeCap = fileProps.getTotalSizeCap() != null
                ? fileProps.getTotalSizeCap()
                : DataSize.ofGigabytes(10);
        defaults.put("ATENG_LOG_TOTAL_SIZE_CAP", toLogbackFileSize(totalSizeCap));
        long totalCapBytes = Math.max(0L, totalSizeCap.toBytes());
        if (totalCapBytes == 0L) {
            defaults.put("ATENG_LOG_INFO_TOTAL_SIZE_CAP", "0");
            defaults.put("ATENG_LOG_ERROR_TOTAL_SIZE_CAP", "0");
        } else {
            // 双文件模式下按 80% INFO / 20% ERROR 精确拆分总容量上限，确保双 Appender 合并磁盘占用绝不突破 totalSizeCap
            long infoCapBytes = Math.max(1L, (totalCapBytes * 8L) / 10L);
            long errorCapBytes = Math.max(1L, totalCapBytes - infoCapBytes);
            defaults.put("ATENG_LOG_INFO_TOTAL_SIZE_CAP", toLogbackFileSize(DataSize.ofBytes(infoCapBytes)));
            defaults.put("ATENG_LOG_ERROR_TOTAL_SIZE_CAP", toLogbackFileSize(DataSize.ofBytes(errorCapBytes)));
        }

        // 3.1 检查是否开启磁盘文件持久化落盘
        if (fileProps.isEnabled()) {
            String configLocation = fileProps.isSplitError() ? CLASSPATH_LOGBACK_FILE : CLASSPATH_LOGBACK_FILE_SINGLE;
            defaults.put("logging.config", configLocation);
        }
        defaults.put("LOG_FILE_CLEAN_HISTORY_ON_START", String.valueOf(fileProps.isCleanHistoryOnStart()));

        // 3.2 仅通过 Spring Boot 原生关联槽位注入 traceId（不覆写 console/file/dateformat 官方默认格式）
        boolean consoleEnabled = loggingProperties.getConsole() == null || loggingProperties.getConsole().isEnabled();
        if (consoleEnabled && !hasCustomCorrelationPattern(environment)) {
            defaults.put("logging.pattern.correlation", DEFAULT_CORRELATION_PATTERN);
        }

        // 4. 以最低优先级注入或刷新属性源（兼容 Spring Cloud 等多次环境刷新场景）
        MapPropertySource propertySource = new MapPropertySource(PROPERTY_SOURCE_NAME, defaults);
        if (environment.getPropertySources().contains(PROPERTY_SOURCE_NAME)) {
            environment.getPropertySources().replace(PROPERTY_SOURCE_NAME, propertySource);
        } else {
            environment.getPropertySources().addLast(propertySource);
        }
    }

    /**
     * 将 Spring {@link DataSize} 规范转换为 Logback {@code FileSize} 100% 兼容字符串
     * （Logback 1.5 仅接受纯字节整数、KB、MB、GB，拒绝带 {@code B} 或 {@code TB} 后缀）
     *
     * @param dataSize 容量大小对象
     * @return Logback 兼容容量表达式
     */
    static String toLogbackFileSize(DataSize dataSize) {
        if (dataSize == null) {
            return "0";
        }
        long bytes = Math.max(0L, dataSize.toBytes());
        if (bytes == 0L) {
            return "0";
        }
        long gb = 1024L * 1024L * 1024L;
        long mb = 1024L * 1024L;
        long kb = 1024L;
        if (bytes % gb == 0) {
            return (bytes / gb) + "GB";
        }
        if (bytes % mb == 0) {
            return (bytes / mb) + "MB";
        }
        if (bytes % kb == 0) {
            return (bytes / kb) + "KB";
        }
        return String.valueOf(bytes);
    }

    /**
     * 清洗用于日志文件名的应用名，剔除路径分隔符、目录穿越片段与非法文件名字符
     *
     * @param rawAppName 原始应用名
     * @return 安全文件名片段
     */
    static String sanitizeLogAppName(String rawAppName) {
        if (rawAppName == null || rawAppName.isBlank()) {
            return "application";
        }
        String sanitized = rawAppName.trim()
                .replaceAll("[\\\\/:*?\"<>|\\s\\p{Cntrl}]+", "-")
                .replace("..", "-")
                .replaceAll("^-+|-+$", "");
        return sanitized.isEmpty() ? "application" : sanitized;
    }

    /**
     * 探测是否存在用户自定义的 Logback 配置文件或显式 {@code logging.config} 配置
     * <p>
     * 注：仅配置 {@code logging.pattern.console} / {@code logging.pattern.file} / {@code logging.pattern.dateformat}
     * 不触发全量退让，由 Spring Boot {@code defaults.xml} 原生继承用户定制格式。
     * </p>
     *
     * @param environment 当前运行时配置环境
     * @param classLoader 类加载器
     * @return true 表示检测到用户接管 Logback 配置，框架应全量静默退让
     */
    public static boolean hasCustomLoggingConfiguration(ConfigurableEnvironment environment, ClassLoader classLoader) {
        if (environment == null) {
            return false;
        }

        // 1. 用户显式指定了非内置的 logging.config
        if (environment.containsProperty("logging.config")) {
            String config = environment.getProperty("logging.config");
            if (config != null && !config.isBlank() && !config.startsWith("classpath:io/github/atengk/boot/core/logging/")) {
                return true;
            }
        }

        // 2. Classpath 根目录下存在标准的自定义 Logback 文件
        ClassLoader cl = classLoader != null ? classLoader : ClassUtils.getDefaultClassLoader();
        if (cl != null) {
            for (String file : STANDARD_LOGBACK_FILES) {
                if (cl.getResource(file) != null) {
                    return true;
                }
            }
        }

        return false;
    }

    /**
     * 探测用户是否已显式配置 {@code logging.pattern.correlation}
     *
     * @param environment 当前运行时配置环境
     * @return true 表示已存在自定义关联日志格式，框架应跳过注入默认 {@code traceId} 格式
     */
    public static boolean hasCustomCorrelationPattern(ConfigurableEnvironment environment) {
        if (environment == null) {
            return false;
        }
        for (PropertySource<?> ps : environment.getPropertySources()) {
            if (!PROPERTY_SOURCE_NAME.equals(ps.getName()) && ps.containsProperty("logging.pattern.correlation")) {
                return true;
            }
        }
        return false;
    }
}
