package io.github.atengk.boot.i18n.web;

import io.github.atengk.boot.core.constant.MessageHeaderConstants;
import io.github.atengk.boot.i18n.properties.I18nProperties;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.i18n.LocaleContext;
import org.springframework.context.i18n.SimpleLocaleContext;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.LocaleContextResolver;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 统一多渠道 HTTP 语种协商与 BCP-47 标签归一化解析器
 * <p>
 * 实现 Spring {@link LocaleContextResolver}，默认按
 * {@code Query 参数 (lang) > 自定义请求头 (X-Locale) > Accept-Language > defaultLocale}
 * 优先级提取目标语种，自动执行 BCP-47 标签归一化（如 {@code zh_cn} / {@code zh-Hans-CN} ➔ {@code zh-CN}）、
 * 白名单过滤与同语族区域回退链降级。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-16
 */
@Slf4j
public class AtengLocaleResolver implements LocaleContextResolver {

    private final I18nProperties.LocaleResolverProperties resolverProperties;
    private final Locale defaultLocale;
    private final List<Locale> supportedLocales;

    public AtengLocaleResolver(I18nProperties properties) {
        I18nProperties safeProps = properties != null ? properties : new I18nProperties();
        this.resolverProperties = safeProps.getLocaleResolver() != null
                ? safeProps.getLocaleResolver()
                : new I18nProperties.LocaleResolverProperties();
        this.defaultLocale = safeProps.getDefaultLocale() != null
                ? normalizeLocale(safeProps.getDefaultLocale())
                : Locale.SIMPLIFIED_CHINESE;
        this.supportedLocales = buildSupportedLocales(this.resolverProperties.getSupportedLocales());
    }

    @Override
    public Locale resolveLocale(HttpServletRequest request) {
        if (request == null) {
            return defaultLocale;
        }
        // 1. Query 参数覆盖
        if (resolverProperties.isQueryParamEnabled() && StringUtils.hasText(resolverProperties.getQueryParamName())) {
            String queryTag = request.getParameter(resolverProperties.getQueryParamName().trim());
            Locale matched = matchCandidateTag(queryTag);
            if (matched != null) {
                return matched;
            }
        }
        // 2. 自定义请求头覆盖（如 X-Locale）
        if (resolverProperties.isHeaderEnabled() && StringUtils.hasText(resolverProperties.getHeaderName())) {
            String headerTag = request.getHeader(resolverProperties.getHeaderName().trim());
            Locale matched = matchCandidateTag(headerTag);
            if (matched != null) {
                return matched;
            }
        }
        // 3. 标准 Accept-Language 加权协商
        if (resolverProperties.isAcceptLanguageEnabled()) {
            String acceptLanguage = request.getHeader(MessageHeaderConstants.ACCEPT_LANGUAGE);
            Locale matched = resolveFromAcceptLanguage(acceptLanguage);
            if (matched != null) {
                return matched;
            }
        }
        // 4. 默认兜底语种
        return defaultLocale;
    }

    @Override
    public LocaleContext resolveLocaleContext(HttpServletRequest request) {
        return new SimpleLocaleContext(resolveLocale(request));
    }

    @Override
    public void setLocale(HttpServletRequest request, HttpServletResponse response, Locale locale) {
        throw new UnsupportedOperationException("Cannot change HTTP request locale - use query parameter or header");
    }

    @Override
    public void setLocaleContext(HttpServletRequest request, HttpServletResponse response, LocaleContext localeContext) {
        throw new UnsupportedOperationException("Cannot change HTTP request locale context - use query parameter or header");
    }

    /**
     * 对原始语种标签执行 BCP-47 归一化及白名单/同语族回退匹配
     *
     * @param rawTag 原始语种标签（允许下划线与空格变体）
     * @return 匹配并归一化后的 {@link Locale}；非法或未通过白名单时返回 null
     */
    public Locale matchCandidateTag(String rawTag) {
        Locale candidate = parseAndNormalize(rawTag);
        if (candidate == null) {
            return null;
        }
        if (supportedLocales.isEmpty()) {
            return candidate;
        }
        // 1. 精确 BCP-47 标签匹配
        String candidateTag = candidate.toLanguageTag();
        for (Locale supported : supportedLocales) {
            if (supported.toLanguageTag().equalsIgnoreCase(candidateTag)) {
                return supported;
            }
        }
        // 2. 语言 + 国家/地区匹配
        if (StringUtils.hasText(candidate.getCountry())) {
            for (Locale supported : supportedLocales) {
                if (supported.getLanguage().equalsIgnoreCase(candidate.getLanguage())
                        && supported.getCountry().equalsIgnoreCase(candidate.getCountry())) {
                    return supported;
                }
            }
        }
        // 3. 同语族语言降级（如 zh-TW / zh -> zh-CN）
        if (resolverProperties.isFallbackToLanguage()) {
            for (Locale supported : supportedLocales) {
                if (supported.getLanguage().equalsIgnoreCase(candidate.getLanguage())) {
                    return supported;
                }
            }
        }
        return null;
    }

    /**
     * 解析并归一化非标准语种标签（如 {@code zh_cn} / {@code zh-Hans-CN} ➔ {@code zh-CN}）
     *
     * @param rawTag 原始语种字符串
     * @return 归一化后的 {@link Locale}；格式非法时返回 null
     */
    public static Locale parseAndNormalize(String rawTag) {
        if (!StringUtils.hasText(rawTag)) {
            return null;
        }
        String cleaned = rawTag.trim().replace('_', '-');
        if ("*".equals(cleaned) || cleaned.length() > 64) {
            return null;
        }
        Locale parsed = Locale.forLanguageTag(cleaned);
        if (!StringUtils.hasText(parsed.getLanguage()) || "und".equalsIgnoreCase(parsed.toLanguageTag())) {
            return null;
        }
        return normalizeLocale(parsed);
    }

    private Locale resolveFromAcceptLanguage(String acceptLanguageHeader) {
        if (!StringUtils.hasText(acceptLanguageHeader)) {
            return null;
        }
        try {
            String normalizedHeader = acceptLanguageHeader.replace('_', '-');
            List<Locale.LanguageRange> ranges = Locale.LanguageRange.parse(normalizedHeader);
            for (Locale.LanguageRange range : ranges) {
                String tag = range.getRange();
                if ("*".equals(tag)) {
                    continue;
                }
                Locale matched = matchCandidateTag(tag);
                if (matched != null) {
                    return matched;
                }
            }
        } catch (IllegalArgumentException ex) {
            log.debug("忽略格式非法的 Accept-Language 请求头 [{}]: {}", acceptLanguageHeader, ex.getMessage());
        }
        return null;
    }

    private List<Locale> buildSupportedLocales(List<String> configured) {
        if (configured == null || configured.isEmpty()) {
            return Collections.emptyList();
        }
        List<Locale> result = new ArrayList<>(configured.size());
        for (String tag : configured) {
            Locale normalized = parseAndNormalize(tag);
            if (normalized != null && !result.contains(normalized)) {
                result.add(normalized);
            }
        }
        return Collections.unmodifiableList(result);
    }

    private static Locale normalizeLocale(Locale locale) {
        if (locale == null || !StringUtils.hasText(locale.getLanguage())) {
            return locale;
        }
        String language = locale.getLanguage().toLowerCase(Locale.ROOT);
        String script = locale.getScript();
        String country = locale.getCountry();

        if ("zh".equals(language)) {
            if ("Hans".equalsIgnoreCase(script) && (!StringUtils.hasText(country) || "CN".equalsIgnoreCase(country))) {
                return Locale.SIMPLIFIED_CHINESE;
            }
            if ("Hant".equalsIgnoreCase(script) && "TW".equalsIgnoreCase(country)) {
                return Locale.TRADITIONAL_CHINESE;
            }
        }
        Locale.Builder builder = new Locale.Builder().setLanguage(language);
        if (StringUtils.hasText(country)) {
            builder.setRegion(country.toUpperCase(Locale.ROOT));
        }
        if (StringUtils.hasText(script) && !"zh".equals(language)) {
            builder.setScript(script);
        }
        return builder.build();
    }
}
