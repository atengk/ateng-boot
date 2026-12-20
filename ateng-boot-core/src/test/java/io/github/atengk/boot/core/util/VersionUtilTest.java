package io.github.atengk.boot.core.util;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 框架与构件版本号解析工具 {@link VersionUtil} 单元测试
 *
 * @author Ateng
 * @since 2026-12-04
 */
@DisplayName("VersionUtil 版本号解析单元测试")
class VersionUtilTest {

    /**
     * 独立空锚点类，仅依赖 java.lang.Object，便于隔离 URLClassLoader(parent = null) 加载验证
     */
    public static final class IsolatedAnchor {
    }

    @Test
    @DisplayName("正常 JAR 仅含 MANIFEST Implementation-Version 时解析成功")
    void shouldResolveFromManifestImplementationVersion(@TempDir Path dir) throws Exception {
        Path jarPath = buildTestJar(dir.resolve("manifest-only.jar"), "1.2.1", null, null, null);
        try (URLClassLoader loader = new URLClassLoader(new URL[]{jarPath.toUri().toURL()}, null)) {
            Class<?> loaded = loader.loadClass(IsolatedAnchor.class.getName());
            assertThat(VersionUtil.getVersion(loaded)).isEqualTo("1.2.1");
            assertThat(VersionUtil.getVersionOrDefault(loaded, VersionUtil.UNKNOWN_VERSION)).isEqualTo("1.2.1");
            assertThat(VersionUtil.getVersion(loaded, "io.github.atengk", "ateng-boot-web")).isEqualTo("1.2.1");
        }
    }

    @Test
    @DisplayName("缺失 Implementation-Version 时自动回退读取精确 Maven pom.properties")
    void shouldFallbackToPomPropertiesWhenManifestMissingVersion(@TempDir Path dir) throws Exception {
        Path jarPath = buildTestJar(
                dir.resolve("pom-only.jar"),
                null,
                "io.github.atengk",
                "ateng-boot-web",
                "groupId=io.github.atengk\nartifactId=ateng-boot-web\nversion=1.2.1\n"
        );
        try (URLClassLoader loader = new URLClassLoader(new URL[]{jarPath.toUri().toURL()}, null)) {
            Class<?> loaded = loader.loadClass(IsolatedAnchor.class.getName());
            assertThat(VersionUtil.getVersion(loaded)).isNull();
            assertThat(VersionUtil.getVersion(loaded, "io.github.atengk", "ateng-boot-web")).isEqualTo("1.2.1");
            assertThat(VersionUtil.getVersionOrDefault(loaded, "io.github.atengk", "ateng-boot-web", VersionUtil.UNKNOWN_VERSION))
                    .isEqualTo("1.2.1");
        }
    }

    @Test
    @DisplayName("Shade 重打包覆盖主清单版本号时优先命中坐标专属 pom.properties")
    void shouldPreferCoordinatePomPropertiesOverOverwrittenManifest(@TempDir Path dir) throws Exception {
        Path jarPath = buildTestJar(
                dir.resolve("shaded-app.jar"),
                "9.9.9-APP",
                "io.github.atengk",
                "ateng-boot-web",
                "groupId=io.github.atengk\nartifactId=ateng-boot-web\nversion=1.2.1\n"
        );
        try (URLClassLoader loader = new URLClassLoader(new URL[]{jarPath.toUri().toURL()}, null)) {
            Class<?> loaded = loader.loadClass(IsolatedAnchor.class.getName());
            assertThat(VersionUtil.getVersion(loaded)).isEqualTo("9.9.9-APP");
            assertThat(VersionUtil.getVersion(loaded, "io.github.atengk", "ateng-boot-web")).isEqualTo("1.2.1");
        }
    }

    @Test
    @DisplayName("pom.properties 为空白或畸形转义时优雅回退 Implementation-Version 或默认值")
    void shouldFallbackGracefullyOnBlankOrMalformedPomProperties(@TempDir Path dir) throws Exception {
        Path blankJar = buildTestJar(
                dir.resolve("blank-pom.jar"),
                "1.2.5",
                "io.github.atengk",
                "ateng-boot-excel",
                "version=   \n"
        );
        try (URLClassLoader loader = new URLClassLoader(new URL[]{blankJar.toUri().toURL()}, null)) {
            Class<?> loaded = loader.loadClass(IsolatedAnchor.class.getName());
            assertThat(VersionUtil.getVersion(loaded, "io.github.atengk", "ateng-boot-excel")).isEqualTo("1.2.5");
        }

        Path malformedJar = buildTestJar(
                dir.resolve("malformed-pom.jar"),
                null,
                "io.github.atengk",
                "ateng-boot-ai",
                "version=\\uZZZZ"
        );
        try (URLClassLoader loader = new URLClassLoader(new URL[]{malformedJar.toUri().toURL()}, null)) {
            Class<?> loaded = loader.loadClass(IsolatedAnchor.class.getName());
            assertThat(VersionUtil.getVersion(loaded, "io.github.atengk", "ateng-boot-ai")).isNull();
            assertThat(VersionUtil.getVersionOrDefault(loaded, "io.github.atengk", "ateng-boot-ai", VersionUtil.UNKNOWN_VERSION))
                    .isEqualTo(VersionUtil.UNKNOWN_VERSION);
        }
    }

    @Test
    @DisplayName("未打包或缺失任何版本元数据时安全返回 null 与默认值")
    void shouldReturnNullOrDefaultWhenNoVersionMetadataPresent(@TempDir Path dir) throws Exception {
        Path bareJar = buildTestJar(dir.resolve("bare.jar"), "   ", null, null, null);
        try (URLClassLoader loader = new URLClassLoader(new URL[]{bareJar.toUri().toURL()}, null)) {
            Class<?> loaded = loader.loadClass(IsolatedAnchor.class.getName());
            assertThat(VersionUtil.getVersion(loaded)).isNull();
            assertThat(VersionUtil.getVersionOrDefault(loaded, VersionUtil.UNKNOWN_VERSION))
                    .isEqualTo(VersionUtil.UNKNOWN_VERSION);
            assertThat(VersionUtil.getVersion(loaded, "io.github.atengk", "ateng-boot-core")).isNull();
        }
    }

    @Test
    @DisplayName("外部真实依赖 JAR 与上下文类加载器解析验证")
    void shouldResolveExternalDependencyJarVersion() {
        String springBootVersion = VersionUtil.getVersion(SpringApplication.class);
        assertThat(springBootVersion).isNotBlank();

        String jacksonVersion = VersionUtil.getVersion(ObjectMapper.class);
        assertThat(jacksonVersion).isNotBlank();
        assertThat(VersionUtil.getVersion(null, "com.fasterxml.jackson.core", "jackson-databind"))
                .isEqualTo(jacksonVersion);
    }

    @Test
    @DisplayName("空锚点类与非法 Maven 坐标参数边界校验 (Fail-Fast)")
    void shouldValidateNullAnchorAndInvalidCoordinates() {
        assertThat(VersionUtil.getVersion(null)).isNull();
        assertThat(VersionUtil.getVersionOrDefault(null, "fallback")).isEqualTo("fallback");

        assertThatThrownBy(() -> VersionUtil.getVersion(VersionUtilTest.class, null, "ateng-boot-core"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> VersionUtil.getVersion(VersionUtilTest.class, "  ", "ateng-boot-core"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> VersionUtil.getVersion(VersionUtilTest.class, "io.github.atengk", null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> VersionUtil.getVersion(VersionUtilTest.class, "../evil", "ateng-boot-core"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> VersionUtil.getVersion(VersionUtilTest.class, "io.github.atengk", "bad/artifact"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> VersionUtil.getVersion(VersionUtilTest.class, "io.github.atengk", "bad\\artifact"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> VersionUtil.getVersion(VersionUtilTest.class, "io.github.atengk", "bad artifact"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private Path buildTestJar(Path jarPath,
                              String implementationVersion,
                              String groupId,
                              String artifactId,
                              String pomPropertiesContent) throws IOException {
        Manifest manifest = new Manifest();
        Attributes mainAttributes = manifest.getMainAttributes();
        mainAttributes.put(Attributes.Name.MANIFEST_VERSION, "1.0");
        if (implementationVersion != null) {
            mainAttributes.put(Attributes.Name.IMPLEMENTATION_VERSION, implementationVersion);
        }

        String classEntryName = IsolatedAnchor.class.getName().replace('.', '/') + ".class";
        byte[] classBytes = loadClassBytes(IsolatedAnchor.class);

        try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(jarPath), manifest)) {
            jos.putNextEntry(new JarEntry(classEntryName));
            jos.write(classBytes);
            jos.closeEntry();

            if (groupId != null && artifactId != null && pomPropertiesContent != null) {
                String pomPropsEntry = "META-INF/maven/" + groupId + "/" + artifactId + "/pom.properties";
                jos.putNextEntry(new JarEntry(pomPropsEntry));
                jos.write(pomPropertiesContent.getBytes(StandardCharsets.UTF_8));
                jos.closeEntry();
            }
        }
        return jarPath;
    }

    private byte[] loadClassBytes(Class<?> targetClass) throws IOException {
        String resource = targetClass.getName().replace('.', '/') + ".class";
        try (InputStream is = targetClass.getClassLoader().getResourceAsStream(resource)) {
            assertThat(is).as("应能从测试类路径读取 %s", resource).isNotNull();
            return is.readAllBytes();
        }
    }
}
