package io.github.atengk.boot.sample.wechat.mp.config;

import io.github.atengk.boot.wechat.mp.model.WechatMpAppConfig;
import io.github.atengk.boot.wechat.mp.spi.WechatMpConfigProvider;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 模拟 SaaS 多租户数据库动态小程序配置的内存 {@link WechatMpConfigProvider} 实现
 * 预置 {@code tenant-retail} 与 {@code tenant-clinic} 两个动态租户应用，演示运行期动态加载、反向解析与热驱逐
 *
 * @author Ateng
 * @since 2026-12-24
 */
@Component
public class InMemoryTenantWechatMpConfigProvider implements WechatMpConfigProvider {

    private final ConcurrentHashMap<String, WechatMpAppConfig> store = new ConcurrentHashMap<>();

    public InMemoryTenantWechatMpConfigProvider() {
        resetDefaults();
    }

    @Override
    public Optional<WechatMpAppConfig> findByKey(String appKey) {
        if (appKey == null || appKey.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(store.get(appKey));
    }

    @Override
    public Optional<WechatMpAppConfig> findByAppId(String appId) {
        if (appId == null || appId.isBlank()) {
            return Optional.empty();
        }
        for (Map.Entry<String, WechatMpAppConfig> entry : store.entrySet()) {
            WechatMpAppConfig config = entry.getValue();
            if (config != null && appId.equals(config.getAppId())) {
                return Optional.of(config);
            }
        }
        return Optional.empty();
    }

    /**
     * 新增或覆盖动态租户小程序配置
     *
     * @param config 应用配置
     */
    public void upsert(WechatMpAppConfig config) {
        store.put(config.getAppKey(), config);
    }

    /**
     * 移除指定动态租户小程序配置
     *
     * @param appKey 逻辑应用键
     */
    public void remove(String appKey) {
        if (appKey != null && !appKey.isBlank()) {
            store.remove(appKey);
        }
    }

    /**
     * 重置为默认预置的演示租户应用列表
     */
    public void resetDefaults() {
        store.clear();
        store.put("tenant-retail", WechatMpAppConfig.of(
                "tenant-retail",
                "wx_tenant_retail_001",
                "DEMO_RETAIL_SECRET_VALUE",
                true
        ));
        store.put("tenant-clinic", WechatMpAppConfig.of(
                "tenant-clinic",
                "wx_tenant_clinic_001",
                "DEMO_CLINIC_SECRET_VALUE",
                true
        ));
    }
}
