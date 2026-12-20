package io.github.atengk.boot.i18n.template;

import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.DigestUtil;
import io.github.atengk.boot.i18n.broadcaster.I18nInvalidationBroadcaster;
import io.github.atengk.boot.i18n.core.DynamicMessageSource;
import io.github.atengk.boot.i18n.exception.I18nResultCode;
import io.github.atengk.boot.i18n.properties.I18nProperties;
import org.springframework.context.NoSuchMessageException;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * 动态国际化对外编程式对称操作门面
 * <p>
 * 围绕 {@link DynamicMessageSource} 提供 Fail-Safe 文本解析、多作用域合并词条快照导出、
 * 基于规范化排序词条的确定性 SHA-256 ETag 版本摘要计算，以及缓存失效与严格校验辅助能力。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-16
 */
public class I18nTemplate {

    private final DynamicMessageSource messageSource;
    private final I18nProperties properties;
    private final I18nInvalidationBroadcaster invalidationBroadcaster;

    public I18nTemplate(DynamicMessageSource messageSource, I18nProperties properties) {
        this(messageSource, properties, null);
    }

    public I18nTemplate(DynamicMessageSource messageSource,
                        I18nProperties properties,
                        I18nInvalidationBroadcaster invalidationBroadcaster) {
        this.messageSource = Objects.requireNonNull(messageSource, "messageSource must not be null");
        this.properties = properties != null ? properties : new I18nProperties();
        this.invalidationBroadcaster = invalidationBroadcaster;
    }

    /**
     * 按当前上下文语种解析消息（未命中时 Fail-Safe 返回 code 本身）
     *
     * @param code 消息编码
     * @return 解析后的消息文本
     */
    public String getMessage(String code) {
        return getMessage(code, null, code, null);
    }

    /**
     * 按当前上下文语种解析带参消息（未命中时 Fail-Safe 返回 code 本身）
     *
     * @param code 消息编码
     * @param args 格式化参数
     * @return 解析后的消息文本
     */
    public String getMessage(String code, Object[] args) {
        return getMessage(code, args, code, null);
    }

    /**
     * 按指定语种解析带参消息（未命中时 Fail-Safe 返回 code 本身）
     *
     * @param code   消息编码
     * @param args   格式化参数
     * @param locale 目标语种
     * @return 解析后的消息文本
     */
    public String getMessage(String code, Object[] args, Locale locale) {
        return getMessage(code, args, code, locale);
    }

    /**
     * 按当前上下文语种解析带参消息，未命中时返回指定默认文案
     *
     * @param code           消息编码
     * @param args           格式化参数
     * @param defaultMessage 默认兜底文案
     * @return 解析后的消息文本
     */
    public String getMessage(String code, Object[] args, String defaultMessage) {
        return getMessage(code, args, defaultMessage, null);
    }

    /**
     * 按指定语种解析带参消息，未命中时返回指定默认文案（严守 Fail-Safe 绝不抛未捕获异常）
     *
     * @param code           消息编码
     * @param args           格式化参数
     * @param defaultMessage 默认兜底文案
     * @param locale         目标语种（为 null 时自动感知 {@link LocaleContextHolder}）
     * @return 解析后的消息文本
     */
    public String getMessage(String code, Object[] args, String defaultMessage, Locale locale) {
        if (!StringUtils.hasText(code)) {
            return defaultMessage;
        }
        Locale targetLocale = resolveTargetLocale(locale);
        try {
            return messageSource.getMessage(code, args, defaultMessage, targetLocale);
        } catch (NoSuchMessageException ex) {
            return defaultMessage;
        }
    }

    /**
     * 导出当前上下文作用域链与当前语种下合并生效的全量词条字典
     *
     * @return 不可变有效词条 Map
     */
    public Map<String, String> getEffectiveMessages() {
        return getEffectiveMessages((List<String>) null, null);
    }

    /**
     * 导出当前上下文作用域链在指定语种下合并生效的全量词条字典
     *
     * @param locale 目标语种
     * @return 不可变有效词条 Map
     */
    public Map<String, String> getEffectiveMessages(Locale locale) {
        return getEffectiveMessages(null, locale);
    }

    /**
     * 导出指定作用域回退链与目标语种合并生效的全量词条字典
     *
     * @param scopes 优先级由高到低的作用域链（null 时使用当前 {@code I18nScopeResolver}）
     * @param locale 目标语种（null 时回退当前上下文语种）
     * @return 不可变有效词条 Map
     */
    public Map<String, String> getEffectiveMessages(List<String> scopes, Locale locale) {
        return messageSource.getEffectiveMessages(scopes, resolveTargetLocale(locale));
    }

    /**
     * 计算当前生效作用域链与当前语种的确定性 SHA-256 版本摘要
     *
     * @return 64 位小写十六进制 SHA-256 摘要
     */
    public String getVersionDigest() {
        return getVersionDigest((List<String>) null, null);
    }

    /**
     * 计算当前生效作用域链在指定语种下的确定性 SHA-256 版本摘要
     *
     * @param locale 目标语种
     * @return 64 位小写十六进制 SHA-256 摘要
     */
    public String getVersionDigest(Locale locale) {
        return getVersionDigest(null, locale);
    }

    /**
     * 计算指定作用域回退链与目标语种合并视图的确定性 SHA-256 版本摘要
     *
     * @param scopes 作用域链（null 时使用当前解析链）
     * @param locale 目标语种（null 时回退当前上下文语种）
     * @return 64 位小写十六进制 SHA-256 摘要
     */
    public String getVersionDigest(List<String> scopes, Locale locale) {
        Map<String, String> effective = getEffectiveMessages(scopes, locale);
        return computeVersionDigest(effective);
    }

    /**
     * 生成带双引号包裹的标准 HTTP ETag 字符串
     *
     * @param locale 目标语种
     * @return HTTP ETag 值
     */
    public String getEtag(Locale locale) {
        return "\"" + getVersionDigest(locale) + "\"";
    }

    /**
     * 基于有效词条映射计算确定性 SHA-256 摘要（按 Key 字典序规范化）
     *
     * @param messages 词条映射
     * @return 64 位小写十六进制 SHA-256 摘要
     */
    public static String computeVersionDigest(Map<String, String> messages) {
        if (messages == null || messages.isEmpty()) {
            return DigestUtil.sha256Hex("");
        }
        TreeMap<String, String> sorted = new TreeMap<>(messages);
        StringBuilder canonical = new StringBuilder(sorted.size() * 32);
        for (Map.Entry<String, String> entry : sorted.entrySet()) {
            canonical.append(entry.getKey())
                    .append('\u0000')
                    .append(entry.getValue())
                    .append('\n');
        }
        return DigestUtil.sha256Hex(canonical.toString());
    }

    /**
     * 失效指定作用域与语种缓存并触发本地及可选集群广播
     *
     * @param scope  作用域（null 表示全部作用域）
     * @param locale 语种（null 表示全部语种）
     */
    public void invalidate(String scope, Locale locale) {
        messageSource.invalidate(scope, locale);
        broadcastInvalidation(scope, locale);
    }

    /**
     * 失效指定作用域全部语种缓存并广播
     *
     * @param scope 目标作用域
     */
    public void invalidateScope(String scope) {
        messageSource.invalidateScope(scope);
        broadcastInvalidation(scope, null);
    }

    /**
     * 失效指定语种全部作用域缓存并广播
     *
     * @param locale 目标语种
     */
    public void invalidateLocale(Locale locale) {
        messageSource.invalidateLocale(locale);
        broadcastInvalidation(null, locale);
    }

    /**
     * 清空全量缓存并广播
     */
    public void invalidateAll() {
        messageSource.invalidateAll();
        broadcastInvalidation(null, null);
    }

    /**
     * 显式探测外部加载器版本变化；若发生变化则清理对应 L1/L2 缓存并触发刷新广播
     *
     * @param scope  目标作用域（null 时使用默认作用域）
     * @param locale 目标语种（null 时使用当前或默认语种）
     * @return 若检测到变更并触发刷新返回 true，否则返回 false
     */
    public boolean refreshIfChanged(String scope, Locale locale) {
        boolean changed = messageSource.refreshIfChanged(scope, locale);
        if (changed) {
            String broadcastScope = StringUtils.hasText(scope) ? scope.trim() : properties.getDefaultScope();
            broadcastInvalidation(broadcastScope, resolveTargetLocale(locale));
        }
        return changed;
    }

    private void broadcastInvalidation(String scope, Locale locale) {
        if (invalidationBroadcaster != null) {
            invalidationBroadcaster.broadcast(scope, locale);
        }
    }

    /**
     * 严格校验作用域标识合法性（非法时抛出 {@link I18nResultCode#INVALID_SCOPE}）
     *
     * @param scope 待校验作用域
     * @return 规范化后的作用域字符串
     */
    public String validateScope(String scope) {
        return messageSource.validateScope(scope);
    }

    /**
     * 严格解析并校验 BCP-47 语种标签（非法时抛出 {@link I18nResultCode#INVALID_LOCALE_TAG}）
     *
     * @param languageTag 语种标签字符串
     * @return 解析后的标准 {@link Locale}
     */
    public Locale validateLocaleTag(String languageTag) {
        if (!StringUtils.hasText(languageTag)) {
            throw new BusinessException(I18nResultCode.INVALID_LOCALE_TAG, "国际化语种标签不能为空");
        }
        String normalized = languageTag.trim().replace('_', '-');
        Locale parsed = Locale.forLanguageTag(normalized);
        if (!StringUtils.hasText(parsed.getLanguage()) || "und".equalsIgnoreCase(parsed.toLanguageTag())) {
            throw new BusinessException(I18nResultCode.INVALID_LOCALE_TAG, "非法的国际化语种标签: " + languageTag);
        }
        return parsed;
    }

    private Locale resolveTargetLocale(Locale locale) {
        if (locale != null) {
            return locale;
        }
        try {
            Locale contextLocale = LocaleContextHolder.getLocale();
            if (contextLocale != null) {
                return contextLocale;
            }
        } catch (Throwable ignored) {
        }
        return properties.getDefaultLocale() != null ? properties.getDefaultLocale() : Locale.SIMPLIFIED_CHINESE;
    }
}
