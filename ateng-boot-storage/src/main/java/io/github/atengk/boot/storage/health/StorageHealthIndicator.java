package io.github.atengk.boot.storage.health;

import io.github.atengk.boot.storage.driver.StorageDriver;
import io.github.atengk.boot.storage.factory.StorageDriverFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;

/**
 * Spring Boot Actuator 存储健康探针组件
 * <p>
 * 周期性探查本地目录物理可读写性与 S3 存储桶网络连通性，异常时全面脱敏凭据/URL/SigV4 敏感参数并放行致命 JVM {@link VirtualMachineError}；
 * 支持通过 {@code ateng.boot.storage.health.cache-ttl} 开启独立模式轻量结果缓存，防止高频探活打爆远端对象存储。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-20
 */
public class StorageHealthIndicator implements HealthIndicator {

    /**
     * 脱敏异常信息中的键值对敏感凭据与 SigV4 / Authorization 参数（含裸 Signature / Credential）
     */
    private static final Pattern SENSITIVE_KV_PATTERN = Pattern.compile(
            "(?i)(accessKey|secretKey|sessionToken|password|token|secret|X-Amz-Signature|X-Amz-Credential|X-Amz-Security-Token|Signature|Credential)\\s*[=:]\\s*[^,&\\s\"']+"
    );

    /**
     * 脱敏 Authorization 请求头整段内容（如 AWS4-HMAC-SHA256 Credential=..., SignedHeaders=..., Signature=... / Bearer / Basic）
     */
    private static final Pattern AUTHORIZATION_PATTERN = Pattern.compile(
            "(?i)(Authorization)\\s*[=:]\\s*[^\\r\\n;]+"
    );

    /**
     * 脱敏 URL 内嵌明文凭据（如 http://user:pass@host）
     */
    private static final Pattern URL_CREDENTIAL_PATTERN = Pattern.compile(
            "(?i)(https?://)[^/\\s@:]+:[^/\\s@]+@"
    );

    private final ObjectProvider<StorageDriverFactory> driverFactoryProvider;
    private final ObjectProvider<StorageDriver> defaultDriverProvider;
    private final long cacheTtlNanos;
    private final ReentrantLock cacheLock = new ReentrantLock();

    private volatile Health cachedHealth;
    private volatile long cachedAtNanos;

    public StorageHealthIndicator(
            ObjectProvider<StorageDriverFactory> driverFactoryProvider,
            ObjectProvider<StorageDriver> defaultDriverProvider) {
        this(driverFactoryProvider, defaultDriverProvider, Duration.ZERO);
    }

    /**
     * 构造支持可选防刷缓存的存储健康探针
     *
     * @param driverFactoryProvider 存储驱动工厂提供者
     * @param defaultDriverProvider 默认存储驱动提供者
     * @param cacheTtl              健康探测结果缓存时长（{@code null} 或 {@code <= 0} 表示实时探测）
     */
    public StorageHealthIndicator(
            ObjectProvider<StorageDriverFactory> driverFactoryProvider,
            ObjectProvider<StorageDriver> defaultDriverProvider,
            Duration cacheTtl) {
        this.driverFactoryProvider = driverFactoryProvider;
        this.defaultDriverProvider = defaultDriverProvider;
        this.cacheTtlNanos = (cacheTtl != null && !cacheTtl.isNegative() && !cacheTtl.isZero())
                ? cacheTtl.toNanos()
                : 0L;
    }

    @Override
    public Health health() {
        if (this.cacheTtlNanos <= 0L) {
            return computeHealth();
        }
        Health snapshot = this.cachedHealth;
        long nowNanos = System.nanoTime();
        if (snapshot != null && (nowNanos - this.cachedAtNanos) < this.cacheTtlNanos) {
            return snapshot;
        }
        cacheLock.lock();
        try {
            nowNanos = System.nanoTime();
            snapshot = this.cachedHealth;
            if (snapshot != null && (nowNanos - this.cachedAtNanos) < this.cacheTtlNanos) {
                return snapshot;
            }
            Health fresh = computeHealth();
            // 先写时间戳再发布 cachedHealth，确保无锁快路径读取到非空快照时时间戳已可见
            this.cachedAtNanos = System.nanoTime();
            this.cachedHealth = fresh;
            return fresh;
        } finally {
            if (cacheLock.isHeldByCurrentThread()) {
                cacheLock.unlock();
            }
        }
    }

    private Health computeHealth() {
        StorageDriverFactory factory = driverFactoryProvider != null ? driverFactoryProvider.getIfAvailable() : null;
        if (factory != null && !factory.getAllDrivers().isEmpty()) {
            boolean allHealthy = true;
            Map<String, Object> sourcesDetail = new LinkedHashMap<>();

            for (Map.Entry<String, StorageDriver> entry : factory.getAllDrivers().entrySet()) {
                String sourceName = entry.getKey();
                StorageDriver driver = entry.getValue();
                Map<String, Object> info = probeDriver(driver);
                sourcesDetail.put(sourceName, info);
                if (!"UP".equals(info.get("status"))) {
                    allHealthy = false;
                }
            }

            Health.Builder builder = allHealthy ? Health.up() : Health.down();
            return builder.withDetails(sourcesDetail).build();
        }

        StorageDriver defaultDriver = defaultDriverProvider != null ? defaultDriverProvider.getIfAvailable() : null;
        if (defaultDriver != null) {
            Map<String, Object> info = probeDriver(defaultDriver);
            boolean isUp = "UP".equals(info.get("status"));
            Health.Builder builder = isUp ? Health.up() : Health.down();
            return builder.withDetails(info).build();
        }

        return Health.unknown().withDetail("message", "未检测到已装配的存储驱动").build();
    }

    private Map<String, Object> probeDriver(StorageDriver driver) {
        Map<String, Object> details = new LinkedHashMap<>();
        if (driver == null) {
            details.put("status", "DOWN");
            details.put("error", "驱动实例为 null");
            return details;
        }

        details.put("driver", driver.getClass().getSimpleName());
        Map<String, Object> diag = driver.getDiagnostics();
        if (diag != null && !diag.isEmpty()) {
            details.putAll(diag);
        }

        try {
            driver.ping();
            details.put("status", "UP");
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError err) {
                throw err;
            }
            details.put("status", "DOWN");
            details.put("error", sanitizeMessage(t.getMessage()));
        }
        return details;
    }

    /**
     * 脱敏异常信息中的明文凭据、URL 内嵌账密、Authorization 头与 SigV4 签名参数
     */
    static String sanitizeMessage(String message) {
        if (message == null || message.isBlank()) {
            return "存储驱动探测异常";
        }
        String masked = URL_CREDENTIAL_PATTERN.matcher(message).replaceAll("$1****:****@");
        masked = AUTHORIZATION_PATTERN.matcher(masked).replaceAll("$1=******");
        masked = SENSITIVE_KV_PATTERN.matcher(masked).replaceAll("$1=******");
        return masked;
    }
}
