package io.github.atengk.boot.i18n.cache;

import java.util.Collections;
import java.util.Map;

/**
 * 动态国际化二级共享缓存存储抽象（L2）
 * 隔离可选 Redis 等外部缓存驱动，确保核心消息源在缺失 Redis 依赖时零类加载风险
 *
 * @author Ateng
 * @since 2026-12-16
 */
public interface I18nL2CacheStore {

    /**
     * 读取指定作用域与语种标签的二级缓存词条
     *
     * @param scope     作用域
     * @param localeTag 规范化语种标签
     * @return 查找结果（命中空集合哨兵时 {@code hit() == true} 且 {@code messages()} 为空 Map）
     */
    L2LookupResult get(String scope, String localeTag);

    /**
     * 写入指定作用域与语种标签的二级缓存词条（含空集合哨兵占位）
     *
     * @param scope     作用域
     * @param localeTag 规范化语种标签
     * @param messages  词条 Map（null 或空 Map 时写入空集合哨兵）
     */
    void put(String scope, String localeTag, Map<String, String> messages);

    /**
     * 驱逐指定作用域与语种标签的二级缓存
     *
     * @param scope     作用域
     * @param localeTag 规范化语种标签
     */
    void evict(String scope, String localeTag);

    /**
     * 驱逐指定作用域下所有语种的二级缓存
     *
     * @param scope 作用域
     */
    void evictScope(String scope);

    /**
     * 驱逐指定语种标签下所有作用域的二级缓存
     *
     * @param localeTag 规范化语种标签
     */
    void evictLocale(String localeTag);

    /**
     * 驱逐全部二级缓存
     */
    void evictAll();

    /**
     * 二级缓存查找结果载体
     *
     * @param hit      是否命中（包含空哨兵命中）
     * @param messages 不可变词条映射
     */
    record L2LookupResult(boolean hit, Map<String, String> messages) {

        private static final L2LookupResult MISS = new L2LookupResult(false, Collections.emptyMap());

        public static L2LookupResult miss() {
            return MISS;
        }

        public static L2LookupResult hit(Map<String, String> messages) {
            return new L2LookupResult(true, messages != null ? messages : Collections.emptyMap());
        }
    }
}
