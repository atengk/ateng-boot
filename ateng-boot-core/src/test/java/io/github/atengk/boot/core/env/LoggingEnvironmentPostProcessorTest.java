package io.github.atengk.boot.core.env;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.mock.env.MockEnvironment;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 零 XML 日志引擎环境后处理器 LoggingEnvironmentPostProcessor 单测
 *
 * @author Ateng
 * @since 2026-10-30
 */
@DisplayName("零 XML 日志引擎环境后处理器单测")
class LoggingEnvironmentPostProcessorTest {

    private final LoggingEnvironmentPostProcessor processor = new LoggingEnvironmentPostProcessor();
    private final SpringApplication application = new SpringApplication();

    @AfterEach
    void tearDown() {
        MDC.clear();
        for (org.springframework.boot.logging.LoggingSystemProperty property :
                org.springframework.boot.logging.LoggingSystemProperty.values()) {
            System.clearProperty(property.getEnvironmentVariableName());
        }
        System.clearProperty("LOG_FILE_CLEAN_HISTORY_ON_START");
        ch.qos.logback.classic.LoggerContext loggerContext =
                (ch.qos.logback.classic.LoggerContext) LoggerFactory.getILoggerFactory();
        LoggingSystem.get(getClass().getClassLoader()).cleanUp();
        loggerContext.stop();
        loggerContext.reset();
    }

    @Test
    @DisplayName("默认情况下仅注入 Spring Boot 原生 logging.pattern.correlation，不覆写官方 console/file/dateformat")
    void shouldInjectCorrelationPatternWithoutOverridingSpringBootDefaults() {
        ConfigurableEnvironment environment = new StandardEnvironment();

        processor.postProcessEnvironment(environment, application);

        assertThat(environment.getPropertySources().contains(LoggingEnvironmentPostProcessor.PROPERTY_SOURCE_NAME)).isTrue();
        assertThat(environment.getProperty("logging.pattern.correlation"))
                .isEqualTo(LoggingEnvironmentPostProcessor.DEFAULT_CORRELATION_PATTERN);
        assertThat(environment.getProperty("logging.pattern.console")).isNull();
        assertThat(environment.getProperty("logging.pattern.file")).isNull();
        assertThat(environment.getProperty("logging.pattern.dateformat")).isNull();
    }

    @Test
    @DisplayName("当日志大总开关 enabled 为 false 时，完全熔断退出")
    void shouldBypassWhenLoggingDisabled() {
        MockEnvironment environment = new MockEnvironment();
        environment.setProperty("ateng.boot.core.logging.enabled", "false");

        processor.postProcessEnvironment(environment, application);

        assertThat(environment.getPropertySources().contains(LoggingEnvironmentPostProcessor.PROPERTY_SOURCE_NAME)).isFalse();
    }

    @Test
    @DisplayName("当用户显式指定了 logging.config 时，框架 100% 平滑退让")
    void shouldBypassWhenCustomLoggingConfigPresent() {
        MockEnvironment environment = new MockEnvironment();
        environment.setProperty("logging.config", "classpath:custom-logback.xml");

        processor.postProcessEnvironment(environment, application);

        assertThat(environment.getPropertySources().contains(LoggingEnvironmentPostProcessor.PROPERTY_SOURCE_NAME)).isFalse();
    }

    @Test
    @DisplayName("正交退让：用户仅配置 logging.pattern.console 时，不阻断 file.enabled 与 traceId 注入，且保留用户控制台格式")
    void shouldNotBypassCoreWhenCustomConsolePatternPresent() {
        MockEnvironment environment = new MockEnvironment();
        environment.setProperty("logging.pattern.console", "%msg%n");
        environment.setProperty("ateng.boot.core.logging.file.enabled", "true");

        processor.postProcessEnvironment(environment, application);

        assertThat(environment.getPropertySources().contains(LoggingEnvironmentPostProcessor.PROPERTY_SOURCE_NAME)).isTrue();
        assertThat(environment.getProperty("logging.pattern.console")).isEqualTo("%msg%n");
        assertThat(environment.getProperty("logging.pattern.correlation"))
                .isEqualTo(LoggingEnvironmentPostProcessor.DEFAULT_CORRELATION_PATTERN);
        assertThat(environment.getProperty("logging.config"))
                .isEqualTo(LoggingEnvironmentPostProcessor.CLASSPATH_LOGBACK_FILE);
    }

    @Test
    @DisplayName("正交退让：用户显式配置 logging.pattern.correlation 时，跳过注入默认关联格式但保留文件归档")
    void shouldSkipCorrelationInjectionWhenCustomCorrelationPatternPresent() {
        MockEnvironment environment = new MockEnvironment();
        environment.setProperty("logging.pattern.correlation", "[%correlationId] ");
        environment.setProperty("ateng.boot.core.logging.file.enabled", "true");

        processor.postProcessEnvironment(environment, application);

        assertThat(environment.getProperty("logging.pattern.correlation")).isEqualTo("[%correlationId] ");
        assertThat(environment.getProperty("logging.config"))
                .isEqualTo(LoggingEnvironmentPostProcessor.CLASSPATH_LOGBACK_FILE);
    }

    @Test
    @DisplayName("当 console.enabled 为 false 时，不注入 logging.pattern.correlation，保持纯原生行为")
    void shouldSkipCorrelationInjectionWhenConsoleDisabled() {
        MockEnvironment environment = new MockEnvironment();
        environment.setProperty("ateng.boot.core.logging.console.enabled", "false");

        processor.postProcessEnvironment(environment, application);

        assertThat(environment.getProperty("logging.pattern.correlation")).isNull();
    }

    @Test
    @DisplayName("当 Classpath 中存在自定义 logback-spring.xml 或 logback.xml 时，框架 100% 平滑退让")
    void shouldBypassWhenCustomLogbackXmlInClasspath() {
        ClassLoader mockClassLoader = new ClassLoader(getClass().getClassLoader()) {
            @Override
            public java.net.URL getResource(String name) {
                if ("logback-spring.xml".equals(name) || "logback.xml".equals(name)) {
                    return getClass().getClassLoader().getResource("io/github/atengk/boot/core/logging/ateng-logback-base.xml");
                }
                return super.getResource(name);
            }
        };

        ConfigurableEnvironment environment = new StandardEnvironment();
        boolean hasCustom = LoggingEnvironmentPostProcessor.hasCustomLoggingConfiguration(environment, mockClassLoader);
        assertThat(hasCustom).isTrue();

        SpringApplication appWithMockCl = new SpringApplication();
        appWithMockCl.setResourceLoader(new org.springframework.core.io.DefaultResourceLoader(mockClassLoader));
        processor.postProcessEnvironment(environment, appWithMockCl);

        assertThat(environment.getPropertySources().contains(LoggingEnvironmentPostProcessor.PROPERTY_SOURCE_NAME)).isFalse();
        assertThat(environment.getProperty("logging.pattern.correlation")).isNull();
    }

    @Test
    @DisplayName("当开启 file.enabled 时，自动挂载内置双文件持久化 Logback 模板")
    void shouldSetFileLoggingConfigWhenFileEnabled() {
        MockEnvironment environment = new MockEnvironment();
        environment.setProperty("ateng.boot.core.logging.file.enabled", "true");

        processor.postProcessEnvironment(environment, application);

        assertThat(environment.getProperty("logging.config"))
                .isEqualTo(LoggingEnvironmentPostProcessor.CLASSPATH_LOGBACK_FILE);
    }

    @Test
    @DisplayName("当开启 file.enabled 且 split-error 为 false 时，挂载单文件持久化 Logback 模板")
    void shouldSetSingleFileLoggingConfigWhenSplitErrorFalse() {
        MockEnvironment environment = new MockEnvironment();
        environment.setProperty("ateng.boot.core.logging.file.enabled", "true");
        environment.setProperty("ateng.boot.core.logging.file.split-error", "false");

        processor.postProcessEnvironment(environment, application);

        assertThat(environment.getProperty("logging.config"))
                .isEqualTo(LoggingEnvironmentPostProcessor.CLASSPATH_LOGBACK_FILE_SINGLE);
    }

    @Test
    @DisplayName("原生控制台格式实测：完全遵循 Spring Boot 默认格式，仅在存在 traceId 时显示 [traceId]，无值时彻底留空")
    void shouldRenderSpringBootDefaultConsoleFormatWithOptionalTraceId() {
        MockEnvironment environment = new MockEnvironment();
        environment.setProperty("spring.application.name", "demo-service");
        processor.postProcessEnvironment(environment, application);

        PrintStream originalOut = System.out;
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        ch.qos.logback.classic.LoggerContext loggerContext =
                (ch.qos.logback.classic.LoggerContext) LoggerFactory.getILoggerFactory();
        try {
            System.setOut(new PrintStream(buffer, true, StandardCharsets.UTF_8));
            LoggingSystem loggingSystem = LoggingSystem.get(getClass().getClassLoader());
            loggingSystem.cleanUp();
            loggerContext.reset();
            loggingSystem.beforeInitialize();
            loggingSystem.initialize(new org.springframework.boot.logging.LoggingInitializationContext(environment),
                    null, null);

            Logger logger = LoggerFactory.getLogger("io.github.atengk.boot.test.ConsoleDemo");
            MDC.clear();
            logger.info("No trace log line");

            MDC.put("traceId", "trace-console-888");
            logger.info("With trace log line");
        } finally {
            MDC.clear();
            LoggingSystem.get(getClass().getClassLoader()).cleanUp();
            loggerContext.stop();
            loggerContext.reset();
            System.setOut(originalOut);
        }

        String consoleOutput = buffer.toString(StandardCharsets.UTF_8);
        String[] lines = consoleOutput.split("\\R");
        assertThat(lines).anySatisfy(line -> {
            assertThat(line).contains("No trace log line");
            assertThat(line).contains("--- [demo-service]");
            assertThat(line).doesNotContain("NO-TRACE");
            assertThat(line).doesNotContain("[]");
        });
        assertThat(lines).anySatisfy(line -> {
            assertThat(line).contains("With trace log line");
            assertThat(line).contains("--- [demo-service]");
            assertThat(line).contains("[trace-console-888]");
        });
    }

    @Test
    @DisplayName("双文件持久化模板落盘实测：INFO 与 ERROR 正常分流，采用 Spring Boot 原生格式且 traceId 有值才展示")
    void shouldGenerateSplitLogFilesAndRollUnderTempDir(@TempDir Path tempDir) throws Exception {
        MockEnvironment environment = new MockEnvironment();
        environment.setProperty("spring.application.name", "test-demo");
        environment.setProperty("ateng.boot.core.logging.file.enabled", "true");
        environment.setProperty("ateng.boot.core.logging.file.path", tempDir.toAbsolutePath().toString().replace('\\', '/'));

        processor.postProcessEnvironment(environment, application);

        LoggingSystem loggingSystem = LoggingSystem.get(getClass().getClassLoader());
        org.springframework.boot.logging.LoggingInitializationContext context =
                new org.springframework.boot.logging.LoggingInitializationContext(environment);
        ch.qos.logback.classic.LoggerContext loggerContext =
                (ch.qos.logback.classic.LoggerContext) LoggerFactory.getILoggerFactory();
        try {
            loggingSystem.cleanUp();
            loggerContext.reset();
            loggingSystem.beforeInitialize();
            loggingSystem.initialize(context, environment.getProperty("logging.config"), null);

            Logger logger = LoggerFactory.getLogger("io.github.atengk.boot.test.LogDemo");
            MDC.clear();
            logger.info("Demo info message without trace");
            MDC.put("traceId", "trace-file-001");
            logger.info("Demo info message for test");
            logger.error("Demo error message for test", new RuntimeException("Demo simulated error"));
        } finally {
            MDC.clear();
            // 关闭 LoggerContext 释放 Windows 文件句柄，确保 @TempDir 正常销毁
            loggingSystem.cleanUp();
            loggerContext.stop();
            loggerContext.reset();
        }

        Path infoLogPath = tempDir.resolve("test-demo-info.log");
        Path errorLogPath = tempDir.resolve("test-demo-error.log");

        assertThat(Files.exists(infoLogPath)).isTrue();
        assertThat(Files.exists(errorLogPath)).isTrue();

        String infoContent = Files.readString(infoLogPath);
        String errorContent = Files.readString(errorLogPath);

        // info 日志应包含 info 与 error，遵循 Spring Boot 原生 --- [test-demo] 格式，且无 NO-TRACE / [] 噪声
        assertThat(infoContent).contains("--- [test-demo]");
        assertThat(infoContent).contains("Demo info message without trace");
        assertThat(infoContent).contains("Demo info message for test");
        assertThat(infoContent).contains("Demo error message for test");
        assertThat(infoContent).contains("[trace-file-001]");
        assertThat(infoContent).doesNotContain("NO-TRACE");
        assertThat(infoContent).doesNotContain("[]");

        // error 日志仅包含 error，绝对不包含普通的 info
        assertThat(errorContent).contains("--- [test-demo]");
        assertThat(errorContent).contains("Demo error message for test");
        assertThat(errorContent).contains("Demo simulated error");
        assertThat(errorContent).contains("[trace-file-001]");
        assertThat(errorContent).doesNotContain("Demo info message for test");
    }

    @Test
    @DisplayName("默认与显式开启 clean-history-on-start 时，正确映射 LOG_FILE_CLEAN_HISTORY_ON_START 并驱动 Logback 滚动策略")
    void shouldPropagateCleanHistoryOnStartToEnvironmentAndLogback(@TempDir Path tempDir) {
        // 1. 默认情况下 LOG_FILE_CLEAN_HISTORY_ON_START 为 false
        MockEnvironment defaultEnv = new MockEnvironment();
        processor.postProcessEnvironment(defaultEnv, application);
        assertThat(defaultEnv.getProperty("LOG_FILE_CLEAN_HISTORY_ON_START", Boolean.class)).isFalse();

        // 2. 开启 clean-history-on-start=true 且 split-error=true（双文件模板 INFO_FILE & ERROR_FILE）
        MockEnvironment splitEnv = new MockEnvironment();
        splitEnv.setProperty("spring.application.name", "clean-history-split");
        splitEnv.setProperty("ateng.boot.core.logging.file.enabled", "true");
        splitEnv.setProperty("ateng.boot.core.logging.file.clean-history-on-start", "true");
        splitEnv.setProperty("ateng.boot.core.logging.file.path", tempDir.resolve("split").toAbsolutePath().toString().replace('\\', '/'));

        processor.postProcessEnvironment(splitEnv, application);
        assertThat(splitEnv.getProperty("LOG_FILE_CLEAN_HISTORY_ON_START", Boolean.class)).isTrue();

        LoggingSystem loggingSystem = LoggingSystem.get(getClass().getClassLoader());
        loggingSystem.cleanUp();
        ch.qos.logback.classic.LoggerContext loggerContext =
                (ch.qos.logback.classic.LoggerContext) LoggerFactory.getILoggerFactory();
        loggerContext.reset();
        loggingSystem.beforeInitialize();
        loggingSystem.initialize(new org.springframework.boot.logging.LoggingInitializationContext(splitEnv),
                splitEnv.getProperty("logging.config"), null);
        try {
            ch.qos.logback.classic.Logger rootLogger = loggerContext.getLogger(Logger.ROOT_LOGGER_NAME);
            ch.qos.logback.core.rolling.RollingFileAppender<?> infoAppender =
                    (ch.qos.logback.core.rolling.RollingFileAppender<?>) rootLogger.getAppender("INFO_FILE");
            ch.qos.logback.core.rolling.RollingFileAppender<?> errorAppender =
                    (ch.qos.logback.core.rolling.RollingFileAppender<?>) rootLogger.getAppender("ERROR_FILE");
            assertThat(((ch.qos.logback.core.rolling.TimeBasedRollingPolicy<?>) infoAppender.getRollingPolicy()).isCleanHistoryOnStart()).isTrue();
            assertThat(((ch.qos.logback.core.rolling.TimeBasedRollingPolicy<?>) errorAppender.getRollingPolicy()).isCleanHistoryOnStart()).isTrue();
        } finally {
            loggingSystem.cleanUp();
            loggerContext.stop();
            loggerContext.reset();
        }

        // 3. 开启 clean-history-on-start=true 且 split-error=false（单文件模板 FILE）
        MockEnvironment singleEnv = new MockEnvironment();
        singleEnv.setProperty("spring.application.name", "clean-history-single");
        singleEnv.setProperty("ateng.boot.core.logging.file.enabled", "true");
        singleEnv.setProperty("ateng.boot.core.logging.file.split-error", "false");
        singleEnv.setProperty("ateng.boot.core.logging.file.clean-history-on-start", "true");
        singleEnv.setProperty("ateng.boot.core.logging.file.path", tempDir.resolve("single").toAbsolutePath().toString().replace('\\', '/'));

        processor.postProcessEnvironment(singleEnv, application);
        loggingSystem.beforeInitialize();
        loggingSystem.initialize(new org.springframework.boot.logging.LoggingInitializationContext(singleEnv),
                singleEnv.getProperty("logging.config"), null);
        try {
            ch.qos.logback.classic.Logger rootLogger = loggerContext.getLogger(Logger.ROOT_LOGGER_NAME);
            ch.qos.logback.core.rolling.RollingFileAppender<?> fileAppender =
                    (ch.qos.logback.core.rolling.RollingFileAppender<?>) rootLogger.getAppender("FILE");
            assertThat(((ch.qos.logback.core.rolling.TimeBasedRollingPolicy<?>) fileAppender.getRollingPolicy()).isCleanHistoryOnStart()).isTrue();
        } finally {
            loggingSystem.cleanUp();
            loggerContext.stop();
            loggerContext.reset();
        }
    }
}
