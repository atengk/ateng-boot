package io.github.atengk.boot.web.handler;

import org.springframework.context.MessageSourceResolvable;

import java.util.Locale;

/**
 * 全局异常与校验错误消息解析器 SPI
 * 允许外部多语言模块或业务系统按目标 {@link Locale} 对错误消息键及占位符参数执行动态译文解析；
 * 容器中未装配任何实现时，{@link GlobalExceptionHandler} 自动回退保留默认错误文案，保持 100% 向后兼容
 *
 * @author Ateng
 * @since 2026-12-16
 */
@FunctionalInterface
public interface ErrorMessageResolver {

    /**
     * 解析并翻译指定错误消息键
     *
     * @param messageKey     国际化消息键（可能为 null）
     * @param args           消息格式化参数（可能为 null）
     * @param defaultMessage 未命中译文时的默认兜底文案（在候选键探测场景下可能为 null）
     * @param locale         当前目标语种（可能为 null）
     * @return 解析后的错误文案；未命中译文时应安全返回 {@code defaultMessage}
     */
    String resolve(String messageKey, Object[] args, String defaultMessage, Locale locale);

    /**
     * 解析 Bean Validation {@link MessageSourceResolvable} 候选错误消息键序列
     * 按 {@link MessageSourceResolvable#getCodes()} 顺序依次探测首个有效译文，全部未命中时回退 {@code defaultMessage}
     *
     * @param resolvable     校验错误消息描述对象
     * @param defaultMessage 默认兜底文案
     * @param locale         当前目标语种
     * @return 解析后的错误文案
     */
    default String resolve(MessageSourceResolvable resolvable, String defaultMessage, Locale locale) {
        if (resolvable == null) {
            return defaultMessage;
        }
        String[] codes = resolvable.getCodes();
        Object[] arguments = resolvable.getArguments();
        if (codes != null) {
            for (String code : codes) {
                if (code != null && !code.isBlank()) {
                    String resolved = resolve(code, arguments, null, locale);
                    if (resolved != null && !resolved.isBlank()) {
                        return resolved;
                    }
                }
            }
        }
        return defaultMessage;
    }
}
