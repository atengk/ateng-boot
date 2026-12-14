package io.github.atengk.boot.sample.auditdiff.config;

import io.github.atengk.boot.auditdiff.spi.DiffDictResolver;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 样例动态字典解析扩展实现（内置部门、角色与订单标签字典并统计批量调用次数以验证防 N+1）
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Component
public class SampleDictResolver implements DiffDictResolver {

    private static final Map<String, Map<String, String>> DICTIONARY = Map.of(
            "DEPT", Map.of(
                    "D001", "研发中心",
                    "D002", "产品设计部",
                    "D003", "华东履约仓",
                    "D004", "华南履约仓"
            ),
            "ROLE", Map.of(
                    "ADMIN", "系统管理员",
                    "AUDITOR", "合规审计员",
                    "OPERATOR", "业务运营",
                    "VIEWER", "只读访客"
            ),
            "ORDER_TAG", Map.of(
                    "VIP", "大客户",
                    "URGENT", "加急履约",
                    "INVOICE", "需开发票"
            )
    );

    private final AtomicInteger batchCallCount = new AtomicInteger(0);

    @Override
    public String resolve(String dictType, String rawValue) {
        if (dictType == null || rawValue == null) {
            return null;
        }
        Map<String, String> entries = DICTIONARY.get(dictType);
        return entries != null ? entries.get(rawValue) : null;
    }

    @Override
    public Map<String, String> resolveBatch(String dictType, Collection<String> rawValues) {
        batchCallCount.incrementAndGet();
        if (dictType == null || rawValues == null || rawValues.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, String> entries = DICTIONARY.get(dictType);
        if (entries == null || entries.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, String> resolved = new LinkedHashMap<>();
        for (String raw : rawValues) {
            String label = entries.get(raw);
            if (label != null) {
                resolved.put(raw, label);
            }
        }
        return resolved;
    }

    /**
     * 获取累计触发 {@link #resolveBatch(String, Collection)} 的批量调用次数
     *
     * @return 批量解析次数
     */
    public int getBatchCallCount() {
        return batchCallCount.get();
    }

    /**
     * 重置批量字典调用统计计数器
     */
    public void resetStats() {
        batchCallCount.set(0);
    }
}
