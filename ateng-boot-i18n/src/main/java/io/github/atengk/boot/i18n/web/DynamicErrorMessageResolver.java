package io.github.atengk.boot.i18n.web;

import io.github.atengk.boot.i18n.properties.I18nProperties;
import io.github.atengk.boot.web.handler.ErrorMessageResolver;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.MessageSource;
import org.springframework.context.NoSuchMessageException;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.util.StringUtils;

import java.util.Locale;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 动态国际化异常与校验错误消息解析器 SPI 实现
 * <p>
 * 挂载至 {@code ateng-boot-web} {@code GlobalExceptionHandler}，支持 {@code error.{code}} 约定键、
 * 显式 {@code messageKey}/{@code i18n:{key}}、{@code {i18n:code:defaultMsg}} 复合占位符与 Bean Validation 候选消息键解析；
 * 未命中译文或底层异常时安全回退默认文案，保持 100% 向后兼容。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-16
 */
@Slf4j
public class DynamicErrorMessageResolver implements ErrorMessageResolver {

    /**
     * 与 ateng-boot-excel I18nHeadWriteHandler 同构的复合占位符语法：{i18n:code} 或 {i18n:code:defaultMsg}
     */
    private static final Pattern I18N_PLACEHOLDER_PATTERN = Pattern.compile("\\{i18n:([^}]+)\\}");
    private static final String I18N_PLACEHOLDER_PREFIX = "{i18n:";

    private final MessageSource messageSource;
    private final I18nProperties properties;

    public DynamicErrorMessageResolver(MessageSource messageSource, I18nProperties properties) {
        this.messageSource = Objects.requireNonNull(messageSource, "messageSource must not be null");
        this.properties = properties != null ? properties : new I18nProperties();
    }

    @Override
    public String resolve(String messageKey, Object[] args, String defaultMessage, Locale locale) {
        Locale targetLocale = resolveTargetLocale(locale);
        // 1. 优先识别显式 {i18n:code} / {i18n:code:defaultMsg} 复合占位符模板
        if (messageKey != null && messageKey.contains(I18N_PLACEHOLDER_PREFIX)) {
            return resolvePlaceholders(messageKey, args, defaultMessage, targetLocale);
        }
        // 2. 标准消息键（含 {braceKey} 剥离兼容）
        if (StringUtils.hasText(messageKey)) {
            String normalizedKey = unwrapCurlyKey(messageKey.trim());
            String translated = lookupMessageSafely(normalizedKey, args, targetLocale);
            if (StringUtils.hasText(translated)) {
                return translated;
            }
        }
        // 3. 若 defaultMessage 自身携带 {i18n:...} 占位符则执行就地替换后兜底
        if (defaultMessage != null && defaultMessage.contains(I18N_PLACEHOLDER_PREFIX)) {
            return resolvePlaceholders(defaultMessage, args, defaultMessage, targetLocale);
        }
        return defaultMessage;
    }

    private String resolvePlaceholders(String template, Object[] args, String fallback, Locale locale) {
        Matcher matcher = I18N_PLACEHOLDER_PATTERN.matcher(template);
        StringBuilder sb = new StringBuilder();
        boolean matchedAny = false;
        while (matcher.find()) {
            matchedAny = true;
            String expr = matcher.group(1).trim();
            String code = expr;
            String inlineDefault = null;
            int colonIdx = expr.indexOf(':');
            if (colonIdx > 0) {
                code = expr.substring(0, colonIdx).trim();
                inlineDefault = expr.substring(colonIdx + 1).trim();
            }
            String resolved = lookupMessageSafely(code, args, locale);
            String replacement;
            if (StringUtils.hasText(resolved)) {
                replacement = resolved;
            } else if (inlineDefault != null) {
                replacement = inlineDefault;
            } else {
                replacement = matcher.group(0);
            }
            matcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        if (!matchedAny) {
            return fallback != null ? fallback : template;
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    private String lookupMessageSafely(String code, Object[] args, Locale locale) {
        if (!StringUtils.hasText(code)) {
            return null;
        }
        try {
            return messageSource.getMessage(code, args, locale);
        } catch (NoSuchMessageException ignored) {
            return null;
        } catch (Exception ex) {
            log.debug("DynamicErrorMessageResolver 查询词条 [{}] 异常: {}", code, ex.getMessage());
            return null;
        }
    }

    private String unwrapCurlyKey(String key) {
        if (key.length() >= 3 && key.startsWith("{") && key.endsWith("}")) {
            String inner = key.substring(1, key.length() - 1).trim();
            if (StringUtils.hasText(inner) && !inner.contains(" ") && !inner.startsWith("i18n:")) {
                return inner;
            }
        }
        return key;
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
