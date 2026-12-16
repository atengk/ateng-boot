package io.github.atengk.boot.i18n.spi;

import java.util.Locale;
import java.util.Map;

/**
 * 动态国际化词条外部数据源加载 SPI
 * 由宿主应用自主实现数据库、配置中心或远程词库拉取逻辑，保证底座完全独立于任何 ORM 与表结构
 *
 * @author Ateng
 * @since 2026-12-16
 */
@FunctionalInterface
public interface I18nMessageLoader {

    /**
     * 按作用域与目标语种加载全量动态词条映射
     *
     * @param scope  目标作用域（非空）
     * @param locale 目标语种（非空）
     * @return 词条键值对映射；无数据时返回空 Map（禁止返回 null，内核亦会对 null 做防御兜底）
     */
    Map<String, String> loadMessages(String scope, Locale locale);

    /**
     * 获取指定作用域与语种的外部词库版本标识（可选实现）
     * 仅在冷回源或显式差量刷新探测时调用，绝不在每次查词热路径上触发
     *
     * @param scope  目标作用域
     * @param locale 目标语种
     * @return 版本摘要字符串；不支持版本探针时返回 null
     */
    default String getVersion(String scope, Locale locale) {
        return null;
    }
}
