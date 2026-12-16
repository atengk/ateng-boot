package io.github.atengk.boot.i18n.exception;

import io.github.atengk.boot.core.code.IResultCode;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 动态国际化底座专属技术错误码枚举
 * 独占 {@code 68001 ~ 68999} 号段，仅用于显式严格校验 API 失败抛错；常规查词与渲染路径严守 Fail-Safe 降级不阻塞请求
 *
 * @author Ateng
 * @since 2026-12-16
 */
@Getter
@AllArgsConstructor
public enum I18nResultCode implements IResultCode {

    /**
     * 非法的国际化语种标签
     */
    INVALID_LOCALE_TAG(68001, "非法的国际化语种标签"),

    /**
     * 不支持的国际化语种
     */
    UNSUPPORTED_LOCALE(68002, "不支持的国际化语种"),

    /**
     * 非法的国际化作用域标识
     */
    INVALID_SCOPE(68003, "非法的国际化作用域标识"),

    /**
     * 动态国际化词条加载失败
     */
    MESSAGE_LOAD_FAILED(68004, "动态国际化词条加载失败"),

    /**
     * 国际化缓存失效或集群广播失败
     */
    CACHE_INVALIDATION_FAILED(68005, "国际化缓存失效或集群广播失败");

    private final Integer code;
    private final String msg;
}
