package io.github.atengk.boot.sample.i18n.config;

import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.i18n.core.DynamicMessageSource;
import io.github.atengk.boot.i18n.spi.I18nMessageLoader;
import io.github.atengk.boot.i18n.spi.I18nScopeResolver;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 内存态多租户动态词库与作用域解析桩实现
 * <p>
 * 演示业务应用如何通过 {@link I18nMessageLoader} 与 {@link I18nScopeResolver} 接入多租户局部覆写与平台基线兜底；
 * 生产环境可将此类替换为数据库或配置中心查询实现，底座零侵入。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-16
 */
@Component
public class InMemoryTenantI18nStore implements I18nMessageLoader, I18nScopeResolver {

    private final Map<String, Map<String, String>> store = new ConcurrentHashMap<>();
    private final Map<String, AtomicLong> versions = new ConcurrentHashMap<>();

    public InMemoryTenantI18nStore() {
        resetDefaults();
    }

    public final void resetDefaults() {
        store.clear();
        versions.clear();

        putAll("default", Locale.SIMPLIFIED_CHINESE, Map.ofEntries(
                Map.entry("console.brand", "阿腾云企业控制台"),
                Map.entry("order.stock.conflict", "商品 {0} 库存不足，无法创建订单"),
                Map.entry("order.locked", "当前订单已被风控锁定"),
                Map.entry("order.customer.required", "客户名称不能为空"),
                Map.entry("order.sku.required", "商品 SKU 编码不能为空"),
                Map.entry("error.400", "请求参数校验未通过"),
                Map.entry("enum.OrderPaymentStatusEnum.PENDING", "待付款"),
                Map.entry("enum.OrderPaymentStatusEnum.PAID", "支付成功"),
                Map.entry("excel.order.no", "订单编号"),
                Map.entry("excel.order.customer", "客户姓名"),
                Map.entry("excel.order.amount", "实付金额（元）")
        ));

        putAll("default", Locale.US, Map.ofEntries(
                Map.entry("console.brand", "Ateng Cloud Enterprise Console"),
                Map.entry("order.stock.conflict", "Insufficient stock for SKU {0}"),
                Map.entry("order.locked", "Order is locked by risk control"),
                Map.entry("order.customer.required", "Customer name is required"),
                Map.entry("order.sku.required", "SKU code is required"),
                Map.entry("error.400", "Bad Request"),
                Map.entry("enum.OrderPaymentStatusEnum.PENDING", "Pending Payment"),
                Map.entry("enum.OrderPaymentStatusEnum.PAID", "Paid"),
                Map.entry("excel.order.no", "Order No"),
                Map.entry("excel.order.customer", "Customer Name"),
                Map.entry("excel.order.amount", "Paid Amount")
        ));

        // 租户 tenant-vip 仅覆写品牌名称，其余词条自动回退平台 default 基线
        putAll("tenant:tenant-vip", Locale.SIMPLIFIED_CHINESE, Map.of(
                "console.brand", "星辰集团专属工作台"
        ));
        putAll("tenant:tenant-vip", Locale.US, Map.of(
                "console.brand", "StarCorp Dedicated Workspace"
        ));
    }

    public void putMessage(String scope, Locale locale, String code, String message) {
        String key = buildBucketKey(scope, locale);
        store.computeIfAbsent(key, k -> new ConcurrentHashMap<>()).put(code, message);
        versions.computeIfAbsent(key, k -> new AtomicLong(1L)).incrementAndGet();
    }

    private void putAll(String scope, Locale locale, Map<String, String> entries) {
        String key = buildBucketKey(scope, locale);
        store.computeIfAbsent(key, k -> new ConcurrentHashMap<>()).putAll(entries);
        versions.put(key, new AtomicLong(1L));
    }

    @Override
    public Map<String, String> loadMessages(String scope, Locale locale) {
        Map<String, String> found = store.get(buildBucketKey(scope, locale));
        return found != null ? Map.copyOf(found) : Map.of();
    }

    @Override
    public String getVersion(String scope, Locale locale) {
        AtomicLong version = versions.get(buildBucketKey(scope, locale));
        return version != null ? "v" + version.get() : null;
    }

    @Override
    public List<String> resolveScopes() {
        String tenantId = TenantContextHolder.getTenantId();
        if (StringUtils.hasText(tenantId)) {
            return List.of("tenant:" + tenantId.trim(), I18nScopeResolver.DEFAULT_SCOPE);
        }
        return List.of(I18nScopeResolver.DEFAULT_SCOPE);
    }

    private String buildBucketKey(String scope, Locale locale) {
        return scope.trim() + ":" + DynamicMessageSource.toLocaleTag(locale);
    }
}
