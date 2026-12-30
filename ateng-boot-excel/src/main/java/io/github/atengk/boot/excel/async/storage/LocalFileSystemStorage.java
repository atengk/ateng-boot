package io.github.atengk.boot.excel.async.storage;

import io.github.atengk.boot.excel.exception.ExcelValidationException;
import io.github.atengk.boot.excel.properties.ExcelProperties;
import io.github.atengk.boot.excel.util.ExcelSecurityUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

/**
 * 基于本地文件系统的异步导出存储默认实现
 * <p>
 * 采用日期分桶相对键（{@code yyyy/MM/dd/<taskId>.xlsx}）落盘并返回相对 {@code storageKey}，
 * 严禁向调用方或外部缓存暴露宿主机绝对目录结构；所有读写删操作均经沙箱边界校验，阻断路径穿越与符号链接逃逸。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-20
 */
public class LocalFileSystemStorage implements ExportFileStorage {

    private static final Logger log = LoggerFactory.getLogger(LocalFileSystemStorage.class);
    private static final DateTimeFormatter DATE_BUCKET_FORMATTER = DateTimeFormatter.ofPattern("yyyy/MM/dd");

    private final Path basePath;
    private final String downloadUrlPrefix;

    public LocalFileSystemStorage() {
        this(new ExcelProperties());
    }

    public LocalFileSystemStorage(ExcelProperties properties) {
        String dir = (properties != null && properties.getAsyncExport() != null)
                ? properties.getAsyncExport().getTempDir()
                : null;

        if (dir == null || dir.isBlank()) {
            this.basePath = Paths.get(System.getProperty("java.io.tmpdir"), "ateng-excel-async");
        } else {
            this.basePath = Paths.get(dir);
        }

        String prefix = (properties != null && properties.getAsyncExport() != null)
                ? properties.getAsyncExport().getDownloadUrlPrefix()
                : null;
        this.downloadUrlPrefix = (prefix != null && !prefix.isBlank())
                ? prefix
                : "/api/excel/async-download?taskId=";

        try {
            Files.createDirectories(this.basePath);
        } catch (IOException e) {
            log.warn("创建异步导出存储基础目录失败: {}", e.getMessage());
        }
    }

    public Path getBasePath() {
        return basePath;
    }

    @Override
    public String store(String taskId, File tempFile, String fileName) throws IOException {
        if (taskId == null || taskId.isBlank()) {
            throw new ExcelValidationException("导出任务标识不能为空");
        }
        if (tempFile == null || !tempFile.exists()) {
            throw new ExcelValidationException("待保存的临时导出文件不存在");
        }
        Path normalizedBase = this.basePath.toAbsolutePath().normalize();
        String ext = resolveExtension(fileName);
        String relativeKey = LocalDate.now().format(DATE_BUCKET_FORMATTER) + "/" + sanitizeTaskId(taskId) + ext;
        Path targetPath = ExcelSecurityUtil.resolveContainedPath(normalizedBase, relativeKey);
        Path parent = targetPath.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        verifyRealPathContainment(normalizedBase, targetPath);
        Path sourcePath = tempFile.toPath().toAbsolutePath().normalize();
        if (!sourcePath.equals(targetPath)) {
            Files.move(sourcePath, targetPath, StandardCopyOption.REPLACE_EXISTING);
        }
        return relativeKey;
    }

    @Override
    public InputStream getInputStream(String taskId, String storageKey) throws IOException {
        Path path = resolvePath(taskId, storageKey);
        if (Files.isRegularFile(path)) {
            verifyRealPathContainment(this.basePath.toAbsolutePath().normalize(), path);
            return Files.newInputStream(path);
        }
        return null;
    }

    @Override
    public String getDownloadUrl(String taskId, String storageKey) {
        return downloadUrlPrefix + taskId;
    }

    @Override
    public void delete(String taskId, String storageKey) {
        Path path = resolvePath(taskId, storageKey);
        try {
            if (Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                verifyRealPathContainment(this.basePath.toAbsolutePath().normalize(), path);
                Files.deleteIfExists(path);
            }
        } catch (IOException e) {
            log.warn("删除本地异步导出文件失败 [{}]: {}", taskId, e.getMessage());
        }
    }

    /**
     * 解析存储键对应的受限物理路径（内部及本机运维使用）
     */
    public Path resolvePath(String taskId, String storageKey) {
        Path normalizedBase = this.basePath.toAbsolutePath().normalize();
        Path resolved = (storageKey != null && !storageKey.isBlank())
                ? ExcelSecurityUtil.resolveContainedPath(normalizedBase, storageKey)
                : resolveSafeTaskTarget(normalizedBase, taskId);
        verifyRealPathContainment(normalizedBase, resolved);
        return resolved;
    }

    /**
     * 二次核验物理真实路径（{@link Path#toRealPath}），彻底阻断通过目录或文件符号链接逃逸存储沙箱
     */
    private static void verifyRealPathContainment(Path normalizedBase, Path candidate) {
        try {
            if (!Files.exists(normalizedBase)) {
                return;
            }
            Path realBase = normalizedBase.toRealPath();
            // 定位目标或其最近已存在父目录解析物理真实路径
            Path cursor = candidate;
            while (cursor != null && !Files.exists(cursor)) {
                cursor = cursor.getParent();
            }
            if (cursor != null) {
                Path realAnchor = cursor.toRealPath();
                if (!realAnchor.startsWith(realBase)) {
                    io.github.atengk.boot.excel.metrics.ExcelMetricsRecorder.Holder.get().recordSecurityBlocked("path_traversal");
                    throw new ExcelValidationException("检测到符号链接路径逃逸风险: " + candidate.getFileName());
                }
            }
            if (Files.isSymbolicLink(candidate)) {
                Path realTarget = candidate.toRealPath();
                if (!realTarget.startsWith(realBase)) {
                    io.github.atengk.boot.excel.metrics.ExcelMetricsRecorder.Holder.get().recordSecurityBlocked("path_traversal");
                    throw new ExcelValidationException("检测到符号链接指向存储根目录之外: " + candidate.getFileName());
                }
            }
        } catch (ExcelValidationException ex) {
            throw ex;
        } catch (IOException ex) {
            throw new ExcelValidationException("校验异步导出存储真实路径失败: " + ex.getMessage(), ex);
        }
    }

    private static Path resolveSafeTaskTarget(Path normalizedBase, String taskId) {
        if (taskId == null || taskId.isBlank()) {
            throw new ExcelValidationException("导出任务标识不能为空");
        }
        return ExcelSecurityUtil.resolveContainedPath(normalizedBase, sanitizeTaskId(taskId) + ".xlsx");
    }

    private static String sanitizeTaskId(String taskId) {
        String trimmed = taskId.trim();
        if (trimmed.contains("..") || trimmed.contains("/") || trimmed.contains("\\") || trimmed.contains("\0")) {
            throw new ExcelValidationException("非法导出任务标识（包含路径穿越字符）: " + taskId);
        }
        return trimmed;
    }

    private static String resolveExtension(String fileName) {
        if (fileName != null && fileName.toLowerCase(java.util.Locale.ROOT).endsWith(".csv")) {
            return ".csv";
        }
        return ".xlsx";
    }
}
