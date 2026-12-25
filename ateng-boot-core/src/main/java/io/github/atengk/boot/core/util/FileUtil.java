package io.github.atengk.boot.core.util;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;

/**
 * 文件名与文件属性安全通用工具
 * 提供针对路径遍历与符号链接逃逸攻击的纯净文件名清洗、安全路径解析、有界读写、原子落盘与人类可读文件容量格式化
 *
 * @author Ateng
 * @since 2026-10-17
 */
public final class FileUtil {

    private static final Logger log = LoggerFactory.getLogger(FileUtil.class);

    private static final String[] SIZE_UNITS = {"B", "KB", "MB", "GB", "TB", "PB"};

    /**
     * Windows 操作系统保留设备文件名（跨宿主中立防卫）
     */
    private static final Set<String> WINDOWS_RESERVED_NAMES = Set.of(
            "CON", "PRN", "AUX", "NUL",
            "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
            "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9"
    );

    private FileUtil() {
    }

    /**
     * 安全清洗文件名（防御路径穿越攻击 Path Traversal 与跨宿主非法字符/保留设备名）
     * 1. 过滤空字符 \0 与 ASCII 控制字符；
     * 2. 剥离所有前置目录路径（/ 或 \）；
     * 3. 清除相对路径符号（..）、Windows 非法字符（<>:"|?*）与尾部点/空白；
     * 4. 中和 Windows 保留设备名（CON/PRN/AUX/NUL/COM1~9/LPT1~9）。
     *
     * @param filename 原始文件名（可能包含恶意相对路径）
     * @return 经过净化后的纯安全文件名；若清洗后为空则返回空字符串
     */
    public static String cleanFilename(String filename) {
        if (filename == null || filename.isBlank()) {
            return "";
        }
        // 1. 移除空字符与控制字符
        String clean = stripControlChars(filename).trim();

        // 2. 提取最后一个路径分隔符之后的文件名
        int lastSlash = Math.max(clean.lastIndexOf('/'), clean.lastIndexOf('\\'));
        if (lastSlash >= 0) {
            clean = clean.substring(lastSlash + 1).trim();
        }

        // 3. 消除 Windows 非法文件名字符（含盘符冒号与通配符）
        clean = clean.replaceAll("[:*?\"<>|]", "");

        // 4. 消除可能残留的相对路径标记与首尾点/空白
        while (clean.contains("..") || clean.startsWith(".") || clean.endsWith(".")
                || clean.contains("/") || clean.contains("\\")) {
            clean = clean.replace("..", "").replace("/", "").replace("\\", "").trim();
            while (clean.startsWith(".")) {
                clean = clean.substring(1).trim();
            }
            while (clean.endsWith(".")) {
                clean = clean.substring(0, clean.length() - 1).trim();
            }
        }

        if (clean.isEmpty()) {
            return "";
        }

        // 5. 防御 Windows 保留设备名（如 CON、NUL、COM1.txt）
        int dotIdx = clean.indexOf('.');
        String stem = (dotIdx > 0 ? clean.substring(0, dotIdx) : clean).toUpperCase(Locale.ROOT);
        if (WINDOWS_RESERVED_NAMES.contains(stem)) {
            clean = "_" + clean;
        }
        return clean;
    }

    private static String stripControlChars(String value) {
        StringBuilder sb = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c >= 0x20 && c != 0x7F) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /**
     * 安全规范化并清洗文件路径（防御路径穿越攻击 Path Traversal、UNC 逃逸与盘符相对路径歧义）
     * 支持 POSIX 绝对路径（{@code /var/app/...}）与标准 Windows 绝对盘符路径（{@code C:/...}）的规范化，
     * 同时严禁 UNC 路径（{@code \\server\share}、{@code //server/share}）、盘符相对路径（{@code C:foo}）及越界 {@code ..} 穿越。
     *
     * @param path 原始路径
     * @return 经过净化后的标准路径
     * @throws IllegalArgumentException 若路径为 null、空白或检测到 UNC/盘符相对路径/恶意路径穿越
     */
    public static String cleanPath(String path) {
        if (path == null || path.isBlank()) {
            throw new IllegalArgumentException("Path must not be null or blank");
        }
        String rawTrimmed = path.trim();
        if (isUncPath(rawTrimmed)) {
            throw new IllegalArgumentException("检测到非法 UNC 路径尝试: " + path);
        }
        String clean = stripControlChars(rawTrimmed).replace('\\', '/').trim();
        if (clean.isEmpty()) {
            throw new IllegalArgumentException("Path must not be null or blank");
        }
        if (isUncPath(clean)) {
            throw new IllegalArgumentException("检测到非法 UNC 路径尝试: " + path);
        }
        String drivePrefix = null;
        String pathBody = clean;
        if (hasWindowsDrivePrefix(clean)) {
            if (clean.length() < 3 || clean.charAt(2) != '/') {
                throw new IllegalArgumentException("检测到非法盘符相对路径尝试: " + path);
            }
            drivePrefix = clean.substring(0, 2);
            pathBody = clean.substring(2);
        }
        boolean startsWithSlash = pathBody.startsWith("/");
        String[] rawSegments = pathBody.split("/+");
        java.util.List<String> segments = new java.util.ArrayList<>();
        for (String segment : rawSegments) {
            if (segment.isEmpty() || ".".equals(segment)) {
                continue;
            }
            if ("..".equals(segment)) {
                if (!segments.isEmpty() && !"..".equals(segments.get(segments.size() - 1))) {
                    segments.remove(segments.size() - 1);
                } else {
                    if (startsWithSlash) {
                        throw new IllegalArgumentException("检测到高危路径穿越 (Path Traversal) 尝试: " + path);
                    }
                    segments.add("..");
                }
            } else {
                segments.add(segment);
            }
        }
        if (segments.contains("..")) {
            throw new IllegalArgumentException("检测到高危路径穿越 (Path Traversal) 尝试: " + path);
        }
        StringBuilder result = new StringBuilder();
        if (drivePrefix != null) {
            result.append(drivePrefix);
        }
        if (startsWithSlash) {
            result.append("/");
        }
        result.append(String.join("/", segments));
        int prefixLength = (drivePrefix != null ? drivePrefix.length() : 0) + (startsWithSlash ? 1 : 0);
        if (pathBody.endsWith("/") && result.length() > prefixLength) {
            result.append("/");
        }
        return result.length() == 0 ? (startsWithSlash ? "/" : "") : result.toString();
    }

    private static boolean isUncPath(String path) {
        if (path.startsWith("\\\\")) {
            return true;
        }
        if (path.startsWith("//")) {
            for (int i = 2; i < path.length(); i++) {
                if (path.charAt(i) != '/') {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean hasWindowsDrivePrefix(String value) {
        return value.length() >= 2
                && value.charAt(1) == ':'
                && ((value.charAt(0) >= 'a' && value.charAt(0) <= 'z')
                || (value.charAt(0) >= 'A' && value.charAt(0) <= 'Z'));
    }

    /**
     * 提取文件扩展名（不带点，基于 {@link Locale#ROOT} 全小写）
     * 例如："report.PDF" -> "pdf", "archive.tar.gz" -> "gz", "README" -> ""
     *
     * @param filename 文件名或文件路径
     * @return 扩展名字符串（统一转为小写）；无扩展名时返回空字符串 ""
     */
    public static String getExtName(String filename) {
        if (filename == null || filename.isBlank()) {
            return "";
        }
        String pureName = cleanFilename(filename);
        int lastDotIndex = pureName.lastIndexOf('.');
        if (lastDotIndex <= 0 || lastDotIndex == pureName.length() - 1) {
            return "";
        }
        return pureName.substring(lastDotIndex + 1).toLowerCase(Locale.ROOT);
    }

    /**
     * 提取不包含扩展名的基础主文件名
     * 例如："user_avatar.png" -> "user_avatar", "/path/to/archive.tar.gz" -> "archive.tar"
     *
     * @param filename 文件名或文件路径
     * @return 基础主文件名
     */
    public static String getBaseName(String filename) {
        if (filename == null || filename.isBlank()) {
            return "";
        }
        String pureName = cleanFilename(filename);
        int lastDotIndex = pureName.lastIndexOf('.');
        if (lastDotIndex <= 0) {
            return pureName;
        }
        return pureName.substring(0, lastDotIndex);
    }

    /**
     * 将字节容量数值格式化为人类易读的单位格式（B, KB, MB, GB, TB, PB）
     * 保留两位小数
     *
     * @param bytes 字节数
     * @return 格式化后的容量字符串（如 "1.50 KB", "10.00 MB"）
     */
    public static String formatSize(long bytes) {
        if (bytes <= 0) {
            return "0 B";
        }
        if (bytes < 1024) {
            return bytes + " B";
        }
        int unitIndex = (int) (Math.log10(bytes) / Math.log10(1024));
        if (unitIndex >= SIZE_UNITS.length) {
            unitIndex = SIZE_UNITS.length - 1;
        }
        double sizeInUnit = bytes / Math.pow(1024, unitIndex);
        return String.format(java.util.Locale.ROOT, "%,.2f %s", sizeInUnit, SIZE_UNITS[unitIndex]);
    }

    /**
     * 安全读取输入流指定上限字节数（防 OOM 内存耗尽安全有界读取）
     * 自动探测流大小，若流实际字节数超出 maxBytes，立即抛出 IllegalArgumentException 快速阻断
     *
     * @param inputStream 输入流，为 null 时安全返回空字节数组
     * @param maxBytes    允许读取的最大字节数（必须大于或等于 0）
     * @return 读取得到的字节数组
     * @throws java.io.IOException      IO 异常
     * @throws IllegalArgumentException 当 maxBytes 小于 0 或输入流实际大小超出 maxBytes 限制时抛出
     */
    public static byte[] readNBytesSafe(java.io.InputStream inputStream, int maxBytes) throws java.io.IOException {
        if (inputStream == null) {
            return new byte[0];
        }
        if (maxBytes < 0) {
            throw new IllegalArgumentException("maxBytes 不能为负数: " + maxBytes);
        }
        // 当 maxBytes 达到 Integer.MAX_VALUE 时，避免 maxBytes + 1 发生整型溢出
        if (maxBytes == Integer.MAX_VALUE) {
            byte[] bytes = inputStream.readNBytes(maxBytes);
            if (inputStream.read() != -1) {
                throw new IllegalArgumentException("输入流实际字节数超出允许的最大安全限制: " + maxBytes + " bytes (" + formatSize(maxBytes) + ")");
            }
            return bytes;
        }
        // 读取 maxBytes + 1 字节探测是否溢出
        byte[] bytes = inputStream.readNBytes(maxBytes + 1);
        if (bytes.length > maxBytes) {
            throw new IllegalArgumentException("输入流实际字节数超出允许的最大安全限制: " + maxBytes + " bytes (" + formatSize(maxBytes) + ")");
        }
        return bytes;
    }

    /**
     * 在默认临时目录创建并在 JVM 退出时自动删除的安全受管临时文件
     * 自动对前缀进行路径穿越清洗以确保安全
     *
     * @param prefix 临时文件名前缀，为空或 null 时默认使用 "ateng-temp-"
     * @param suffix 临时文件名后缀（扩展名，如 ".tmp"），为 null 时默认使用 ".tmp"
     * @return 创建成功的受管临时文件实例
     * @throws java.io.IOException 创建临时文件失败时抛出
     */
    public static java.io.File createTempFile(String prefix, String suffix) throws java.io.IOException {
        return createTempFile(null, prefix, suffix);
    }

    /**
     * 在指定目录基于 NIO {@link Files#createTempFile} 创建安全权限受管临时文件（POSIX 默认仅当前用户可读写 0600）
     * 自动对前缀与后缀执行路径穿越清洗；不再调用 {@code File.deleteOnExit()} 以杜绝常驻服务端 JVM 钩子集合内存泄漏，
     * 调用方应在 {@code try/finally} 中确定性删除或创建于 {@link #getAppTempDirectory(String)} 下由关机钩子兜底清理
     *
     * @param directory 目标存储目录，为 null 时使用系统默认临时目录
     * @param prefix    临时文件名前缀，为空或 null 时默认使用 "ateng-temp-"
     * @param suffix    临时文件名后缀（扩展名，如 ".tmp"），为 null 时默认使用 ".tmp"
     * @return 创建成功的受管临时文件实例
     * @throws java.io.IOException 创建临时文件失败时抛出
     */
    public static java.io.File createTempFile(java.io.File directory, String prefix, String suffix) throws java.io.IOException {
        String safePrefix = (prefix != null && !prefix.isBlank()) ? cleanFilename(prefix) : "ateng-temp-";
        if (safePrefix.isEmpty()) {
            safePrefix = "ateng-temp-";
        }
        if (safePrefix.length() < 3) {
            safePrefix = safePrefix + "tmp";
        }
        String safeSuffix = sanitizeTempSuffix(suffix);
        Path created = directory != null
                ? Files.createTempFile(directory.toPath(), safePrefix, safeSuffix)
                : Files.createTempFile(safePrefix, safeSuffix);
        return created.toFile();
    }

    private static String sanitizeTempSuffix(String suffix) {
        if (suffix == null) {
            return ".tmp";
        }
        if (suffix.isEmpty()) {
            return "";
        }
        boolean startsWithDot = suffix.trim().startsWith(".");
        String cleaned = cleanFilename(suffix);
        if (cleaned.isEmpty()) {
            return ".tmp";
        }
        return startsWithDot ? "." + cleaned : cleaned;
    }

    /**
     * 仅解析应用专属受管临时目录路径（绝不反向创建目录，适用于关闭清理前探测）
     *
     * @param appName      应用名称（为空时回退至 "application"）
     * @param isolateByPid 是否按当前 JVM 进程 PID 隔离目录名
     * @return 规范化后的应用受管临时目录 Path
     */
    public static Path resolveAppTempDirectoryPath(String appName, boolean isolateByPid) {
        String safeAppName = (appName != null && !appName.isBlank()) ? cleanFilename(appName) : "application";
        if (safeAppName.isBlank()) {
            safeAppName = "application";
        }
        String folderName = isolateByPid
                ? safeAppName + "-pid-" + ProcessHandle.current().pid()
                : safeAppName;
        String systemTmpDir = System.getProperty("java.io.tmpdir");
        return Paths.get(systemTmpDir, "ateng-boot", folderName);
    }

    /**
     * 获取当前应用专属的受管临时根目录
     * 路径规范：${java.io.tmpdir}/ateng-boot/${appName}/
     * 若目录不存在则自动创建，并对应用名称执行路径遍历安全清洗
     *
     * @param appName 应用名称（为空时回退至 "application"）
     * @return 应用隔离的受管临时工作目录 Path
     */
    public static java.nio.file.Path getAppTempDirectory(String appName) {
        return getAppTempDirectory(appName, false);
    }

    /**
     * 获取当前应用专属的受管临时根目录（可选按 JVM PID 隔离多实例目录）
     *
     * @param appName      应用名称（为空时回退至 "application"）
     * @param isolateByPid 是否按进程 PID 隔离（true 时路径为 {@code ${java.io.tmpdir}/ateng-boot/${appName}-pid-${pid}}）
     * @return 应用隔离的受管临时工作目录 Path
     */
    public static Path getAppTempDirectory(String appName, boolean isolateByPid) {
        Path appTempDir = resolveAppTempDirectoryPath(appName, isolateByPid);
        try {
            Files.createDirectories(appTempDir);
        } catch (IOException ex) {
            log.error("创建应用受管临时目录失败: {}", appTempDir, ex);
            throw new IllegalStateException("创建应用受管临时目录失败: " + appTempDir, ex);
        }
        return appTempDir;
    }

    /**
     * 获取默认应用专属的受管临时根目录（应用名默认回退至 "application"）
     *
     * @return 应用隔离的受管临时工作目录 Path
     */
    public static java.nio.file.Path getAppTempDirectory() {
        return getAppTempDirectory("application");
    }

    /**
     * 安全扫描并清理指定目录下的所有临时文件与子目录（防根目录/系统临时根目录/符号链接逃逸，尽力清理）
     *
     * @param directory 目标待清理目录
     * @return 成功清理的文件与子目录总数
     */
    public static int cleanDirectorySafely(java.nio.file.Path directory) {
        if (directory == null || !Files.exists(directory)) {
            return 0;
        }
        if (Files.isSymbolicLink(directory)) {
            log.warn("拒绝清理符号链接目录: {}", directory);
            return 0;
        }
        // 防御性前置卫语句：严禁清理文件系统根目录或系统临时根目录（结合真实路径解析防符号链接别名绕过）
        Path normalizedTarget = directory.toAbsolutePath().normalize();
        if (normalizedTarget.getParent() == null) {
            log.warn("拒绝清理文件系统根路径: {}", normalizedTarget);
            return 0;
        }
        Path realTarget;
        try {
            realTarget = normalizedTarget.toRealPath();
        } catch (IOException ex) {
            log.warn("解析待清理目录真实路径失败: {}", normalizedTarget, ex);
            return 0;
        }
        if (realTarget.getParent() == null) {
            log.warn("拒绝清理文件系统真实根路径: {}", realTarget);
            return 0;
        }
        String systemTmp = System.getProperty("java.io.tmpdir");
        if (systemTmp != null && !systemTmp.isBlank()) {
            Path normalizedSystemTmp = Paths.get(systemTmp).toAbsolutePath().normalize();
            if (normalizedTarget.equals(normalizedSystemTmp) || realTarget.equals(normalizedSystemTmp)) {
                log.warn("拒绝清理系统根临时目录: {}", realTarget);
                return 0;
            }
            try {
                Path realSystemTmp = normalizedSystemTmp.toRealPath();
                if (realTarget.equals(realSystemTmp)) {
                    log.warn("拒绝清理系统真实根临时目录: {}", realTarget);
                    return 0;
                }
            } catch (IOException ignored) {
                // 忽略系统临时目录真实路径解析失败
            }
        }
        int cleanedCount = 0;
        try (Stream<Path> stream = Files.walk(realTarget)) {
            List<Path> paths = stream
                    .filter(path -> !path.equals(realTarget))
                    .sorted(Comparator.reverseOrder())
                    .toList();
            for (Path path : paths) {
                try {
                    Files.deleteIfExists(path);
                    cleanedCount++;
                } catch (Exception ex) {
                    log.debug("跳过清理被占用或无权限文件: {}", path, ex);
                }
            }
        } catch (Exception ex) {
            log.warn("遍历清理目录失败: {}", realTarget, ex);
        }
        return cleanedCount;
    }

    /**
     * 安全有界读取 UTF-8 文本文件（防大文件引发 OOM）
     *
     * @param path     目标文件路径
     * @param maxBytes 允许读取的最大字节数（必须 >= 0）
     * @return UTF-8 文本内容
     * @throws IOException              读取失败时抛出
     * @throws IllegalArgumentException 路径为空、maxBytes < 0 或文件字节数超过 maxBytes 时抛出
     */
    public static String readStringSafe(Path path, int maxBytes) throws IOException {
        if (path == null) {
            throw new IllegalArgumentException("文件路径 path 不能为 null");
        }
        if (maxBytes < 0) {
            throw new IllegalArgumentException("maxBytes 不能为负数: " + maxBytes);
        }
        try (InputStream in = Files.newInputStream(path)) {
            byte[] bytes = readNBytesSafe(in, maxBytes);
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    /**
     * 原子写入 UTF-8 文本文件（先落盘同目录临时文件再执行原子替换，避免半写损坏，异常中止自动清理临时文件）
     *
     * @param targetPath 目标文件路径（父目录不存在时自动创建）
     * @param content    待写入 UTF-8 内容（不能为 null）
     * @throws IOException 写入或替换失败时抛出
     */
    public static void writeStringAtomically(Path targetPath, String content) throws IOException {
        if (targetPath == null) {
            throw new IllegalArgumentException("目标路径 targetPath 不能为 null");
        }
        if (content == null) {
            throw new IllegalArgumentException("写入内容 content 不能为 null");
        }
        Path absoluteTarget = targetPath.toAbsolutePath().normalize();
        Path parent = absoluteTarget.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path tempFile = parent != null
                ? Files.createTempFile(parent, ".ateng-atomic-", ".tmp")
                : Files.createTempFile(".ateng-atomic-", ".tmp");
        boolean moved = false;
        try {
            Files.writeString(tempFile, content, StandardCharsets.UTF_8);
            try {
                Files.move(tempFile, absoluteTarget, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(tempFile, absoluteTarget, StandardCopyOption.REPLACE_EXISTING);
            }
            moved = true;
        } finally {
            if (!moved) {
                try {
                    Files.deleteIfExists(tempFile);
                } catch (IOException ignored) {
                    // 尽力清理失败遗留的临时文件
                }
            }
        }
    }

    /**
     * 判断给定文件名是否为操作系统宿主生成的隐性垃圾/元数据文件
     * 大小写不敏感识别：
     * - macOS 元数据文件：.DS_Store
     * - macOS AppleDouble 资源分叉隐藏文件：._ 开头的文件名（如 ._photo.jpg）
     * - macOS 归档解压垃圾目录：__MACOSX
     * - Windows 桌面配置与缩略图数据库：desktop.ini, thumbs.db
     *
     * @param filename 待检测的文件名（可为裸文件名或相对路径）
     * @return 若命中隐性垃圾文件特征返回 true，入参为空时安全返回 false
     */
    public static boolean isSystemJunkFile(String filename) {
        if (filename == null || filename.isBlank()) {
            return false;
        }
        // 统一标准化斜杠并清洗首尾空白
        String name = filename.replace('\\', '/').trim();

        // 优先检查各路径段是否包含 __MACOSX 元数据目录
        String[] segments = name.split("/+");
        for (String segment : segments) {
            if ("__MACOSX".equalsIgnoreCase(segment)) {
                return true;
            }
        }

        int slashIndex = name.lastIndexOf('/');
        String leafName = (slashIndex >= 0) ? name.substring(slashIndex + 1) : name;
        if (leafName.isBlank()) {
            return false;
        }

        // 大小写不敏感全名比对
        if (".DS_Store".equalsIgnoreCase(leafName)
                || "desktop.ini".equalsIgnoreCase(leafName)
                || "thumbs.db".equalsIgnoreCase(leafName)) {
            return true;
        }

        // macOS AppleDouble 资源分叉文件（._*）
        return leafName.startsWith("._");
    }

    /**
     * 判断给定 Path 路径是否为操作系统宿主生成的隐性垃圾/元数据文件
     *
     * @param path 待检测的文件 Path 实例
     * @return 若命中隐性垃圾文件特征返回 true，path 为 null 时安全返回 false
     */
    public static boolean isSystemJunkFile(Path path) {
        if (path == null) {
            return false;
        }
        Path fileName = path.getFileName();
        if (fileName != null && isSystemJunkFile(fileName.toString())) {
            return true;
        }
        for (Path segment : path) {
            if ("__MACOSX".equalsIgnoreCase(segment.toString())) {
                return true;
            }
        }
        return false;
    }

    /**
     * 批量过滤路径列表中的无效项与系统宿主隐性垃圾文件
     * 剔除 null 元素及命中 isSystemJunkFile 的路径，返回不可变列表
     *
     * @param paths 路径集合
     * @return 过滤后的纯净 Path 不可变列表（空入参保底返回 Collections.emptyList()）
     */
    public static List<Path> filterValidPaths(Collection<Path> paths) {
        if (paths == null || paths.isEmpty()) {
            return Collections.emptyList();
        }
        List<Path> validPaths = new ArrayList<>(paths.size());
        for (Path p : paths) {
            if (p != null && !isSystemJunkFile(p)) {
                validPaths.add(p);
            }
        }
        return Collections.unmodifiableList(validPaths);
    }

    /**
     * 安全解析基准目录下的子路径，杜绝路径穿越（Path Traversal）逃逸
     * 自动归一化基准目录与子路径，确保解析结果严格位于 baseDir 及其子目录下
     *
     * @param baseDir 基准根目录 Path
     * @param subPath 相对子路径字符串
     * @return 归一化后的绝对安全路径
     * @throws IllegalArgumentException 当 baseDir 为 null，subPath 为空/空白，或解析结果逃逸出 baseDir 时抛出
     */
    public static Path resolveSafePath(Path baseDir, String subPath) {
        if (baseDir == null) {
            throw new IllegalArgumentException("baseDir 不能为 null");
        }
        if (subPath == null || subPath.isBlank()) {
            throw new IllegalArgumentException("subPath 不能为空或空白");
        }
        if (subPath.contains("\0")) {
            throw new IllegalArgumentException("subPath 包含非法空字符");
        }
        String rawTrimmed = subPath.trim();
        if (rawTrimmed.startsWith("\\\\") || rawTrimmed.startsWith("//") || hasWindowsDrivePrefix(rawTrimmed)) {
            throw new IllegalArgumentException("检测到非法盘符或 UNC 路径尝试: " + subPath);
        }

        Path normalizedBase = baseDir.toAbsolutePath().normalize();
        // 跨宿主中立：统一清洗 Windows 反斜杠，杜绝在 POSIX 宿主下因 '\' 被视为普通文件名而绕过目录逃逸拦截
        String relativeSubPath = rawTrimmed.replace('\\', '/').trim();
        while (relativeSubPath.startsWith("/")) {
            relativeSubPath = relativeSubPath.substring(1).trim();
        }
        if (relativeSubPath.isEmpty()) {
            return normalizedBase;
        }
        if (hasWindowsDrivePrefix(relativeSubPath)) {
            throw new IllegalArgumentException("检测到非法盘符路径尝试: " + subPath);
        }

        Path resolved = normalizedBase.resolve(relativeSubPath).normalize();
        if (!resolved.startsWith(normalizedBase)) {
            throw new IllegalArgumentException("检测到路径穿越逃逸风险，解析路径超出基准目录: " + subPath);
        }

        // 符号链接逃逸防卫：若基准目录与目标路径（或其最近已存在祖先）存在于磁盘，通过真实路径校验杜绝 symlink 越狱
        verifyNoSymlinkEscape(normalizedBase, resolved, subPath);
        return resolved;
    }

    private static void verifyNoSymlinkEscape(Path normalizedBase, Path resolved, String rawSubPath) {
        if (!Files.exists(normalizedBase)) {
            return;
        }
        Path realBase;
        try {
            realBase = normalizedBase.toRealPath();
        } catch (IOException ex) {
            return;
        }
        Path probe = resolved;
        while (probe != null && !Files.exists(probe) && !Files.isSymbolicLink(probe)) {
            if (probe.equals(normalizedBase)) {
                return;
            }
            probe = probe.getParent();
        }
        if (probe == null || probe.equals(normalizedBase)) {
            return;
        }
        try {
            Path realProbe = probe.toRealPath();
            if (!realProbe.startsWith(realBase)) {
                throw new IllegalArgumentException("检测到符号链接逃逸风险，真实路径超出基准目录: " + rawSubPath);
            }
        } catch (IOException ex) {
            // 悬空符号链接可能指向不存在的外部敏感路径，按 Fail-Closed 拒绝
            if (Files.isSymbolicLink(probe)) {
                throw new IllegalArgumentException("检测到悬空符号链接逃逸风险: " + rawSubPath, ex);
            }
        }
    }
}
