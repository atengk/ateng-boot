package io.github.atengk.boot.storage.factory;

import io.github.atengk.boot.storage.driver.LocalDriver;
import io.github.atengk.boot.storage.driver.StorageDriver;
import io.github.atengk.boot.storage.exception.StorageException;
import io.github.atengk.boot.storage.exception.StorageResultCode;
import io.github.atengk.boot.storage.properties.LocalStorageProperties;
import io.github.atengk.boot.storage.properties.S3StorageProperties;
import io.github.atengk.boot.storage.properties.StorageSourceProperties;
import io.github.atengk.boot.storage.util.StorageSecurityUtil;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.util.unit.DataSize;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 存储驱动单例注册表与生命周期受管工厂
 * <p>
 * 统一纳管全部命名存储驱动（Local / S3 等），提供动态注册、覆盖释放旧资源、对称注销（{@link #unregisterDriver}）
 * 与 {@code primary} 缺省保底，并在 Spring 容器下线销毁时优雅释放全部驱动持有的连接池与系统句柄。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-17
 */
@Slf4j
public class StorageDriverFactory implements DisposableBean, AutoCloseable {

    private final Map<String, StorageDriver> driverMap = new ConcurrentHashMap<>();

    @Getter
    private final String primary;

    public StorageDriverFactory(String primary) {
        this(primary, Collections.emptyMap());
    }

    public StorageDriverFactory(String primary, Map<String, StorageDriver> initialDrivers) {
        this.primary = (primary != null && !primary.isBlank()) ? primary.trim() : "primary";
        if (initialDrivers != null && !initialDrivers.isEmpty()) {
            this.driverMap.putAll(initialDrivers);
        }
    }

    /**
     * 注册命名存储驱动；若同一 {@code sourceKey} 已存在不同实例，自动优雅释放被替换的旧驱动防连接池泄漏
     *
     * @param sourceKey 存储源标识（如 {@code "local"}、{@code "oss-public"}、{@code "minio-secure"}）
     * @param driver    驱动实例
     */
    public void registerDriver(String sourceKey, StorageDriver driver) {
        if (sourceKey == null || sourceKey.isBlank()) {
            throw new StorageException(StorageResultCode.STORAGE_SOURCE_NOT_FOUND, "注册存储源标识 sourceKey 不能为空");
        }
        if (driver == null) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "注册存储驱动 driver 不能为空: " + sourceKey);
        }
        String trimmedKey = sourceKey.trim();
        StorageDriver previous = this.driverMap.put(trimmedKey, driver);
        if (previous != null && previous != driver) {
            closeDriverQuietly(trimmedKey, previous);
        }
    }

    /**
     * 对称注销指定命名存储驱动并优雅释放其持有的连接池与系统资源
     *
     * @param sourceKey 待注销的存储源标识
     * @return {@code true} 成功注销并关闭；{@code false} 标识为空或对应驱动不存在
     */
    public boolean unregisterDriver(String sourceKey) {
        if (sourceKey == null || sourceKey.isBlank()) {
            return false;
        }
        String trimmedKey = sourceKey.trim();
        StorageDriver removed = this.driverMap.remove(trimmedKey);
        if (removed == null) {
            return false;
        }
        closeDriverQuietly(trimmedKey, removed);
        return true;
    }

    /**
     * 根据存储源名称获取目标存储驱动（空或 primary/default 回退主驱动）
     */
    public StorageDriver getDriver(String sourceKey) {
        if (sourceKey == null || sourceKey.isBlank()
                || "primary".equalsIgnoreCase(sourceKey)
                || "default".equalsIgnoreCase(sourceKey)) {
            return getPrimaryDriver();
        }
        StorageDriver driver = this.driverMap.get(sourceKey.trim());
        if (driver == null) {
            throw new StorageException(StorageResultCode.STORAGE_SOURCE_NOT_FOUND, "未找到指定的存储源: " + sourceKey);
        }
        return driver;
    }

    /**
     * 获取默认主存储驱动（primary）
     */
    public StorageDriver getPrimaryDriver() {
        StorageDriver driver = this.driverMap.get(this.primary);
        if (driver != null) {
            return driver;
        }
        if (!this.driverMap.isEmpty()) {
            return this.driverMap.values().iterator().next();
        }
        throw new StorageException(StorageResultCode.STORAGE_SOURCE_NOT_FOUND,
                "存储驱动工厂未注册任何可用驱动，无法获取主驱动: " + this.primary);
    }

    /**
     * 检查是否包含指定的存储驱动
     */
    public boolean containsDriver(String sourceKey) {
        if (sourceKey == null || sourceKey.isBlank()) {
            return !this.driverMap.isEmpty();
        }
        if ("primary".equalsIgnoreCase(sourceKey) || "default".equalsIgnoreCase(sourceKey)) {
            return this.driverMap.containsKey(this.primary) || !this.driverMap.isEmpty();
        }
        return this.driverMap.containsKey(sourceKey.trim());
    }

    /**
     * 获取所有已注册的存储驱动不可变只读视图
     */
    public Map<String, StorageDriver> getAllDrivers() {
        return Collections.unmodifiableMap(this.driverMap);
    }

    // ==========================================
    // 静态构建工厂方法（严格隔离 AWS SDK 类加载）
    // ==========================================

    public static StorageDriver createDriver(StorageSourceProperties properties) {
        return createDriver(null, properties);
    }

    public static StorageDriver createDriver(String sourceKey, StorageSourceProperties properties) {
        return createDriver(sourceKey, properties, null);
    }

    public static StorageDriver createDriver(String sourceKey, StorageSourceProperties properties, DataSize maxChunkSize) {
        return createDriver(sourceKey, properties, maxChunkSize, LocalDriver.DEFAULT_MAX_LIST_KEYS, null, null, null, null);
    }

    /**
     * 全量生产级存储驱动构建方法（支持顶层单源复用 Spring 容器 S3Client/S3Presigner 与 Customizer 扩展）
     *
     * @param sourceKey             存储源标识（如 {@code "backup"}；顶层主源传 {@code null}）
     * @param properties            存储源配置属性
     * @param maxChunkSize          单分片最大允许容量
     * @param maxListKeys           全量 list() 安全上限（<= 0 关闭）
     * @param sharedS3Client        可选外部共享 {@code S3Client}（非空时直接复用且驱动关闭时不越权关闭）
     * @param sharedS3Presigner     可选外部共享 {@code S3Presigner}（非空时直接复用且驱动关闭时不越权关闭）
     * @param s3ClientCustomizers   可选 {@code S3ClientCustomizer} 列表
     * @param s3PresignerCustomizers 可选 {@code S3PresignerCustomizer} 列表
     * @return 构造完成的 {@link StorageDriver} 实例
     */
    public static StorageDriver createDriver(String sourceKey,
                                             StorageSourceProperties properties,
                                             DataSize maxChunkSize,
                                             int maxListKeys,
                                             Object sharedS3Client,
                                             Object sharedS3Presigner,
                                             List<?> s3ClientCustomizers,
                                             List<?> s3PresignerCustomizers) {
        if (properties == null) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "存储源配置属性不能为空");
        }
        String type = properties.getType();
        if ("s3".equalsIgnoreCase(type)) {
            return createS3DriverSafely(properties, maxChunkSize, maxListKeys,
                    sharedS3Client, sharedS3Presigner, s3ClientCustomizers, s3PresignerCustomizers);
        }
        // 默认 local
        LocalStorageProperties local = properties.getLocal() != null ? properties.getLocal() : new LocalStorageProperties();
        String basePath = local.getBasePath();
        if (basePath == null || basePath.isBlank()) {
            basePath = System.getProperty("java.io.tmpdir") + "/ateng-storage";
        }
        String secretKey = local.getSecretKey();
        if (secretKey == null || secretKey.isBlank()) {
            secretKey = StorageSecurityUtil.generateRandomSecretKey();
            local.setSecretKey(secretKey);
        }
        String sourceName = (sourceKey != null && !"primary".equalsIgnoreCase(sourceKey) && !"default".equalsIgnoreCase(sourceKey))
                ? sourceKey.trim()
                : null;
        return new LocalDriver(
                basePath,
                local.getDomain(),
                secretKey,
                local.getDownloadEndpoint(),
                local.getUploadEndpoint(),
                sourceName,
                maxChunkSize,
                local.isMetadataPersistenceEnabled(),
                local.getMetadataCacheMaxSize(),
                local.getListEtagMaxFileSize(),
                maxListKeys
        );
    }

    private static StorageDriver createS3DriverSafely(StorageSourceProperties properties,
                                                      DataSize maxChunkSize,
                                                      int maxListKeys,
                                                      Object sharedS3Client,
                                                      Object sharedS3Presigner,
                                                      List<?> s3ClientCustomizers,
                                                      List<?> s3PresignerCustomizers) {
        try {
            Class.forName("software.amazon.awssdk.services.s3.S3Client");
            return S3DriverHelper.createS3Driver(properties, maxChunkSize, maxListKeys,
                    sharedS3Client, sharedS3Presigner, s3ClientCustomizers, s3PresignerCustomizers);
        } catch (ClassNotFoundException e) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED,
                    "当前类路径中未引入 software.amazon.awssdk:s3 依赖，无法装配 S3 存储源", e);
        }
    }

    /**
     * 内部类加载隔离辅助类，防止在无 AWS SDK 类路径下直接内省引发 NoClassDefFoundError
     */
    private static final class S3DriverHelper {

        @SuppressWarnings("unchecked")
        private static StorageDriver createS3Driver(StorageSourceProperties properties,
                                                    DataSize maxChunkSize,
                                                    int maxListKeys,
                                                    Object sharedS3Client,
                                                    Object sharedS3Presigner,
                                                    List<?> clientCustomizersObj,
                                                    List<?> presignerCustomizersObj) {
            S3StorageProperties s3Props = properties.getS3();
            List<io.github.atengk.boot.storage.driver.S3ClientCustomizer> clientCustomizers =
                    (List<io.github.atengk.boot.storage.driver.S3ClientCustomizer>) clientCustomizersObj;
            List<io.github.atengk.boot.storage.driver.S3PresignerCustomizer> presignerCustomizers =
                    (List<io.github.atengk.boot.storage.driver.S3PresignerCustomizer>) presignerCustomizersObj;

            software.amazon.awssdk.services.s3.S3Client s3Client;
            boolean ownsClient;
            if (sharedS3Client instanceof software.amazon.awssdk.services.s3.S3Client existingClient) {
                s3Client = existingClient;
                ownsClient = false;
            } else {
                s3Client = io.github.atengk.boot.storage.driver.S3Driver.createS3Client(s3Props, clientCustomizers);
                ownsClient = true;
            }

            software.amazon.awssdk.services.s3.presigner.S3Presigner s3Presigner;
            boolean ownsPresigner;
            if (sharedS3Presigner instanceof software.amazon.awssdk.services.s3.presigner.S3Presigner existingPresigner) {
                s3Presigner = existingPresigner;
                ownsPresigner = false;
            } else {
                s3Presigner = io.github.atengk.boot.storage.driver.S3Driver.createS3Presigner(s3Props, presignerCustomizers);
                ownsPresigner = true;
            }

            io.github.atengk.boot.storage.driver.S3Driver s3Driver = new io.github.atengk.boot.storage.driver.S3Driver(
                    s3Client, s3Presigner, ownsClient, ownsPresigner, s3Props, maxChunkSize, maxListKeys);

            if (s3Props != null && s3Props.isAutoCreateBucket()) {
                try {
                    s3Driver.ping();
                } catch (Exception e) {
                    log.warn("S3 驱动初始化存储桶自愈探测跳过: bucket={}, cause={}", s3Props.getBucket(), e.getMessage());
                }
            }
            return s3Driver;
        }
    }

    private void closeDriverQuietly(String sourceKey, StorageDriver driver) {
        if (driver == null) {
            return;
        }
        try {
            driver.close();
        } catch (Exception e) {
            log.warn("释放存储驱动资源异常: sourceKey={}, cause={}", sourceKey, e.getMessage());
        }
    }

    @Override
    public void destroy() {
        close();
    }

    @Override
    public void close() {
        for (Map.Entry<String, StorageDriver> entry : this.driverMap.entrySet()) {
            closeDriverQuietly(entry.getKey(), entry.getValue());
        }
        this.driverMap.clear();
    }
}
