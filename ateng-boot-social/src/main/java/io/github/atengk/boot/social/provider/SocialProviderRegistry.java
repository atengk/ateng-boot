package io.github.atengk.boot.social.provider;

import io.github.atengk.boot.social.exception.SocialProviderNotFoundException;
import io.github.atengk.boot.social.model.SocialProviderType;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 第三方平台适配器注册中心
 * <p>
 * 自动发现 Spring 容器中的 {@link SocialOAuthProvider} Bean，并支持运行期动态对称注册与注销。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-07
 */
@Slf4j
public class SocialProviderRegistry {

    private final Map<String, SocialOAuthProvider> providers = new ConcurrentHashMap<>();

    public SocialProviderRegistry() {
    }

    public SocialProviderRegistry(ObjectProvider<SocialOAuthProvider> providerObjectProvider) {
        if (providerObjectProvider != null) {
            providerObjectProvider.orderedStream().forEach(this::registerProvider);
        }
    }

    public SocialProviderRegistry(Collection<SocialOAuthProvider> initialProviders) {
        if (initialProviders != null) {
            initialProviders.forEach(this::registerProvider);
        }
    }

    /**
     * 动态注册（或覆盖）第三方平台适配器
     *
     * @param providerArray 适配器数组
     */
    public void registerProvider(SocialOAuthProvider... providerArray) {
        if (providerArray == null || providerArray.length == 0) {
            return;
        }
        for (SocialOAuthProvider provider : providerArray) {
            if (provider == null) {
                continue;
            }
            String key = SocialProviderType.normalize(provider.providerType());
            if (key == null) {
                throw new IllegalArgumentException("自定义 SocialOAuthProvider#providerType() 不能为空");
            }
            providers.put(key, provider);
            log.info("Registered SocialOAuthProvider: [{}] -> {}", key, provider.getClass().getSimpleName());
        }
    }

    /**
     * 对称注销指定平台适配器
     *
     * @param providerType 平台类型标识（忽略大小写）
     * @return true 表示存在并已移除；false 表示未注册
     */
    public boolean unregisterProvider(String providerType) {
        String key = SocialProviderType.normalize(providerType);
        if (key == null) {
            return false;
        }
        SocialOAuthProvider removed = providers.remove(key);
        if (removed != null) {
            log.info("Unregistered SocialOAuthProvider: [{}]", key);
            return true;
        }
        return false;
    }

    /**
     * 根据平台类型获取已注册的适配器
     *
     * @param providerType 平台类型标识
     * @return 匹配的适配器实例
     * @throws SocialProviderNotFoundException 当入参为空或平台未注册时抛出
     */
    public SocialOAuthProvider getProvider(String providerType) {
        String key = SocialProviderType.normalize(providerType);
        if (key == null) {
            throw new SocialProviderNotFoundException(providerType);
        }
        SocialOAuthProvider provider = providers.get(key);
        if (provider == null) {
            throw new SocialProviderNotFoundException(key);
        }
        return provider;
    }

    /**
     * 判定指定平台类型是否已注册
     *
     * @param providerType 平台类型标识
     * @return true 已注册
     */
    public boolean contains(String providerType) {
        String key = SocialProviderType.normalize(providerType);
        return key != null && providers.containsKey(key);
    }

    /**
     * 获取当前所有已注册的平台类型集合（只读视图）
     *
     * @return 已注册平台类型不可变集合
     */
    public Set<String> getRegisteredProviderTypes() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(providers.keySet()));
    }
}
