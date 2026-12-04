package io.github.atengk.boot.core.util;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

/**
 * 框架与构件版本号运行时解析工具
 * <p>
 * 按“Maven 精确坐标元数据（{@code META-INF/maven/<groupId>/<artifactId>/pom.properties}）优先、
 * JAR 清单 {@code Package.getImplementationVersion()} 回退”双级策略安全解析构件真实版本，
 * 避免硬编码版本号在发版升级后产生漂移。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-04
 */
public final class VersionUtil {

    private static final Logger log = LoggerFactory.getLogger(VersionUtil.class);

    /**
     * 无法识别版本号时的标准占位符
     */
    public static final String UNKNOWN_VERSION = "unknown";

    private static final String MAVEN_POM_PROPERTIES_TEMPLATE = "META-INF/maven/%s/%s/pom.properties";
    private static final String POM_VERSION_KEY = "version";

    private VersionUtil() {
    }

    /**
     * 基于锚点类的 JAR 清单 {@code Implementation-Version} 解析版本号
     *
     * @param anchorClass 归属目标 JAR 的锚点类（允许为 null）
     * @return 解析得到的版本号；若类为 null 或未打包导致无法识别时返回 null
     */
    public static String getVersion(Class<?> anchorClass) {
        return getImplementationVersion(anchorClass);
    }

    /**
     * 基于锚点类的 JAR 清单 {@code Implementation-Version} 解析版本号，未识别时返回指定默认值
     *
     * @param anchorClass    归属目标 JAR 的锚点类（允许为 null）
     * @param defaultVersion 无法识别时的默认兜底版本号
     * @return 解析得到的版本号或默认值
     */
    public static String getVersionOrDefault(Class<?> anchorClass, String defaultVersion) {
        String version = getVersion(anchorClass);
        return version != null ? version : defaultVersion;
    }

    /**
     * 结合 Maven 坐标元数据与 JAR 清单 {@code Implementation-Version} 解析构件真实版本号
     * <p>
     * 优先读取 {@code META-INF/maven/<groupId>/<artifactId>/pom.properties} 中的 {@code version} 属性
     * （可抵御 Fat JAR / Shade 重打包覆盖根 {@code MANIFEST.MF} 导致版本失真），
     * 缺失时回退读取 {@code anchorClass.getPackage().getImplementationVersion()}。
     * </p>
     *
     * @param anchorClass 归属目标构件的锚点类（允许为 null；为 null 时通过当前上下文类加载器查找 {@code pom.properties}）
     * @param groupId     Maven 构件 GroupId（不可为空或包含路径穿越字符）
     * @param artifactId  Maven 构件 ArtifactId（不可为空或包含路径穿越字符）
     * @return 解析得到的版本号；若两者均不存在则返回 null
     * @throws IllegalArgumentException 当 {@code groupId} 或 {@code artifactId} 为空或包含非法字符时抛出
     */
    public static String getVersion(Class<?> anchorClass, String groupId, String artifactId) {
        String validGroupId = validateCoordinate(groupId, "groupId");
        String validArtifactId = validateCoordinate(artifactId, "artifactId");

        String pomVersion = readPomPropertiesVersion(anchorClass, validGroupId, validArtifactId);
        if (pomVersion != null) {
            return pomVersion;
        }
        return getImplementationVersion(anchorClass);
    }

    /**
     * 结合 Maven 坐标元数据与 JAR 清单解析构件真实版本号，未识别时返回指定默认值
     *
     * @param anchorClass    归属目标构件的锚点类（允许为 null）
     * @param groupId        Maven 构件 GroupId（不可为空或包含路径穿越字符）
     * @param artifactId     Maven 构件 ArtifactId（不可为空或包含路径穿越字符）
     * @param defaultVersion 无法识别时的默认兜底版本号
     * @return 解析得到的版本号或默认值
     * @throws IllegalArgumentException 当 {@code groupId} 或 {@code artifactId} 为空或包含非法字符时抛出
     */
    public static String getVersionOrDefault(Class<?> anchorClass,
                                             String groupId,
                                             String artifactId,
                                             String defaultVersion) {
        String version = getVersion(anchorClass, groupId, artifactId);
        return version != null ? version : defaultVersion;
    }

    private static String getImplementationVersion(Class<?> anchorClass) {
        if (anchorClass == null) {
            return null;
        }
        Package pkg = anchorClass.getPackage();
        return pkg != null ? trimToNull(pkg.getImplementationVersion()) : null;
    }

    private static String readPomPropertiesVersion(Class<?> anchorClass, String groupId, String artifactId) {
        String resourcePath = String.format(MAVEN_POM_PROPERTIES_TEMPLATE, groupId, artifactId);
        ClassLoader primaryLoader = (anchorClass != null) ? anchorClass.getClassLoader() : null;
        try (InputStream inputStream = openResourceStream(resourcePath, primaryLoader, anchorClass == null)) {
            if (inputStream == null) {
                return null;
            }
            Properties properties = new Properties();
            try (InputStreamReader reader = new InputStreamReader(inputStream, StandardCharsets.UTF_8)) {
                properties.load(reader);
            }
            return trimToNull(properties.getProperty(POM_VERSION_KEY));
        } catch (IOException | IllegalArgumentException ex) {
            log.debug("读取构件版本元数据失败 [{}]: {}", resourcePath, ex.getMessage());
            return null;
        }
    }

    private static InputStream openResourceStream(String resourcePath,
                                                  ClassLoader primaryLoader,
                                                  boolean allowContextFallback) {
        if (primaryLoader != null) {
            return primaryLoader.getResourceAsStream(resourcePath);
        }
        if (!allowContextFallback) {
            return null;
        }
        ClassLoader contextLoader = Thread.currentThread().getContextClassLoader();
        if (contextLoader != null) {
            InputStream stream = contextLoader.getResourceAsStream(resourcePath);
            if (stream != null) {
                return stream;
            }
        }
        ClassLoader selfLoader = VersionUtil.class.getClassLoader();
        if (selfLoader != null && selfLoader != contextLoader) {
            InputStream stream = selfLoader.getResourceAsStream(resourcePath);
            if (stream != null) {
                return stream;
            }
        }
        return ClassLoader.getSystemResourceAsStream(resourcePath);
    }

    private static String validateCoordinate(String coordinate, String fieldName) {
        String trimmed = trimToNull(coordinate);
        if (trimmed == null) {
            throw new IllegalArgumentException(fieldName + " 不能为空");
        }
        if (trimmed.contains("..") || trimmed.contains("/") || trimmed.contains("\\")
                || trimmed.indexOf('\0') >= 0 || containsWhitespace(trimmed)) {
            throw new IllegalArgumentException(fieldName + " 包含非法字符: " + trimmed);
        }
        return trimmed;
    }

    private static boolean containsWhitespace(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (Character.isWhitespace(value.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
