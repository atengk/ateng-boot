package io.github.atengk.boot.excel.autoconfigure;

import io.github.atengk.boot.excel.metrics.ExcelMetricsRecorder;
import io.github.atengk.boot.excel.properties.ExcelProperties;
import io.github.atengk.boot.excel.properties.ExcelSecurityProperties;
import io.github.atengk.boot.excel.spi.DictProvider;
import io.github.atengk.boot.excel.spi.DictProviderHolder;
import io.github.atengk.boot.excel.util.ExcelSecurityUtil;
import io.github.atengk.boot.excel.util.ExcelUtil;
import org.apache.fesod.sheet.converters.url.UrlImageConverter;
import org.apache.fesod.sheet.converters.url.UrlImageFetchPolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Excel 全局静态门面与进程级策略对称生命周期守护器
 * <p>
 * 解决 Spring 容器关闭、热重载或多测试上下文并行缓存场景下静态全局配置残留问题：
 * <ul>
 *     <li>仅在当前挂载仍归属本上下文实例时，对称复位 {@link ExcelUtil} 静态属性、{@link DictProviderHolder} 与 {@link ExcelMetricsRecorder.Holder}；</li>
 *     <li>对称恢复 Apache POI {@code ZipSecureFile} 解包压缩比与大小护栏；</li>
 *     <li>仅在显式桥接了 Fesod {@link UrlImageConverter} 策略且仍为本实例托管态时，对称复位为启动前策略快照。</li>
 * </ul>
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
public class ExcelStaticFacadesLifecycle implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(ExcelStaticFacadesLifecycle.class);

    private volatile ExcelProperties managedProperties;
    private volatile DictProvider managedDictProvider;
    private volatile ExcelMetricsRecorder managedMetricsRecorder;
    private volatile boolean zipBombGuardManaged;
    private volatile UrlImagePolicySnapshot originalUrlImagePolicy;
    private volatile UrlImageFetchPolicy managedUrlImagePolicy;

    /**
     * 绑定当前上下文的受管静态属性配置
     *
     * @param properties 配置属性
     */
    public void registerProperties(ExcelProperties properties) {
        if (properties != null) {
            this.managedProperties = properties;
            ExcelUtil.initProperties(properties);
            ExcelSecurityProperties security = properties.getSecurity();
            if (security != null) {
                ExcelSecurityUtil.applyZipBombGuard(security);
                this.zipBombGuardManaged = true;
                syncFesodUrlImagePolicy(security);
            }
        }
    }

    /**
     * 绑定当前上下文的受管字典提供者
     *
     * @param dictProvider 字典 SPI 实例
     */
    public void registerDictProvider(DictProvider dictProvider) {
        if (dictProvider != null) {
            this.managedDictProvider = dictProvider;
            DictProviderHolder.setProvider(dictProvider);
        }
    }

    /**
     * 绑定当前上下文的受管低基数指标记录器
     *
     * @param recorder 指标记录器
     */
    public void registerMetricsRecorder(ExcelMetricsRecorder recorder) {
        if (recorder != null) {
            this.managedMetricsRecorder = recorder;
            ExcelMetricsRecorder.Holder.set(recorder);
        }
    }

    /**
     * 将模块安全配置同步桥接至 Fesod 2.1.0 内置 {@link UrlImageConverter}（仅在显式配置精确域名白名单时开放对应主机，
     * 未配置域名白名单时绝不放宽 Fesod 原生 Fail-Closed 默认策略）
     */
    private void syncFesodUrlImagePolicy(ExcelSecurityProperties security) {
        try {
            List<String> exactHosts = extractExactAllowedHosts(security.getAllowedImageDomains());
            if (exactHosts.isEmpty()) {
                return;
            }
            this.originalUrlImagePolicy = new UrlImagePolicySnapshot(
                    UrlImageConverter.getFetchPolicy(),
                    UrlImageConverter.urlConnectTimeout,
                    UrlImageConverter.urlReadTimeout
            );
            int maxImageBytes = security.getMaxImageSize() != null
                    ? (int) Math.min(Integer.MAX_VALUE, Math.max(1L, security.getMaxImageSize().toBytes()))
                    : UrlImageFetchPolicy.DEFAULT_MAX_IMAGE_BYTES;
            UrlImageFetchPolicy policy = UrlImageFetchPolicy.builder()
                    .allowedHosts(exactHosts)
                    .allowPrivateNetwork(!security.isBlockInternalImageUrls())
                    .maxImageBytes(maxImageBytes)
                    .build();
            this.managedUrlImagePolicy = policy;
            UrlImageConverter.setFetchPolicy(policy);
            Duration connectTimeout = security.getImageConnectTimeout();
            if (connectTimeout != null && !connectTimeout.isNegative() && !connectTimeout.isZero()) {
                UrlImageConverter.urlConnectTimeout = (int) Math.min(Integer.MAX_VALUE, connectTimeout.toMillis());
            }
            Duration readTimeout = security.getImageReadTimeout();
            if (readTimeout != null && !readTimeout.isNegative() && !readTimeout.isZero()) {
                UrlImageConverter.urlReadTimeout = (int) Math.min(Integer.MAX_VALUE, readTimeout.toMillis());
            }
        } catch (Exception ex) {
            log.warn("ateng-boot-excel: 同步 Fesod UrlImageConverter 策略失败，保持默认 Fail-Closed 策略: {}", ex.getMessage());
        }
    }

    private static List<String> extractExactAllowedHosts(List<String> configuredDomains) {
        List<String> exact = new ArrayList<>();
        if (configuredDomains == null || configuredDomains.isEmpty()) {
            return exact;
        }
        for (String domain : configuredDomains) {
            if (domain == null) {
                continue;
            }
            String trimmed = domain.trim();
            if (!trimmed.isEmpty() && !trimmed.contains("*")) {
                exact.add(trimmed);
            }
        }
        return exact;
    }

    @Override
    public void destroy() {
        // 1. 仅当静态门面仍归属当前上下文配置时对称复位，防止多测试上下文缓存串扰
        if (managedProperties != null) {
            ExcelUtil.resetPropertiesIfOwned(managedProperties);
        }
        if (managedDictProvider != null && DictProviderHolder.getProvider() == managedDictProvider) {
            DictProviderHolder.setProvider(null);
        }
        if (managedMetricsRecorder != null && ExcelMetricsRecorder.Holder.get() == managedMetricsRecorder) {
            ExcelMetricsRecorder.Holder.reset();
        }
        // 2. 复位 POI ZipSecureFile 全局参数
        if (zipBombGuardManaged) {
            ExcelSecurityUtil.restoreZipBombGuardDefaultsIfOwned(managedProperties != null ? managedProperties.getSecurity() : null);
        }
        // 3. 复位 Fesod UrlImageConverter 静态策略快照
        if (originalUrlImagePolicy != null && managedUrlImagePolicy != null
                && UrlImageConverter.getFetchPolicy() == managedUrlImagePolicy) {
            try {
                UrlImageConverter.setFetchPolicy(originalUrlImagePolicy.policy());
                UrlImageConverter.urlConnectTimeout = originalUrlImagePolicy.connectTimeout();
                UrlImageConverter.urlReadTimeout = originalUrlImagePolicy.readTimeout();
            } catch (Exception ex) {
                log.debug("ateng-boot-excel: 复位 Fesod UrlImageConverter 策略异常（已忽略）: {}", ex.getMessage());
            }
        }
    }

    private record UrlImagePolicySnapshot(UrlImageFetchPolicy policy, int connectTimeout, int readTimeout) {
    }
}
