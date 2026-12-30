package io.github.atengk.boot.wechat.mp.support;

import io.github.atengk.boot.wechat.mp.exception.WechatMpException;
import io.github.atengk.boot.wechat.mp.exception.WechatMpResultCode;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

import java.net.URI;
import java.util.Locale;

/**
 * 微信开放接口基础地址 {@code apiBaseUrl} 合法性与生产 HTTPS 启动守卫校验器
 *
 * @author Ateng
 * @since 2026-12-24
 */
public final class WechatMpBaseUrlValidator {

    private static final Profiles PROD_PROFILE = Profiles.of("prod");

    private WechatMpBaseUrlValidator() {
    }

    /**
     * 判断当前运行环境是否激活 {@code prod} Profile
     *
     * @param environment Spring 环境对象（可为 null）
     * @return 若激活 prod 返回 true
     */
    public static boolean isProdProfile(Environment environment) {
        return environment != null && environment.acceptsProfiles(PROD_PROFILE);
    }

    /**
     * 校验并归一化微信 API 基础地址
     * 全环境仅允许 {@code http}/{@code https}、必须含有效 host、禁止 {@code userinfo} 与 Query/Fragment；
     * 激活 {@code prod} Profile 时非 {@code https} 地址须显式开启 {@code allowInsecureBaseUrlInProd} 方可放行
     *
     * @param apiBaseUrl                 原始基础地址
     * @param prodProfile                当前是否处于 prod Profile
     * @param allowInsecureBaseUrlInProd prod 下是否允许非 HTTPS 基址
     * @return 去除尾部连续斜杠后的归一化基址
     */
    public static String normalizeAndValidate(String apiBaseUrl,
                                              boolean prodProfile,
                                              boolean allowInsecureBaseUrlInProd) {
        if (apiBaseUrl == null || apiBaseUrl.isBlank()) {
            throw new WechatMpException(WechatMpResultCode.CONFIG_INVALID,
                    "微信小程序配置 apiBaseUrl 不能为空");
        }
        String trimmed = apiBaseUrl.trim();
        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (IllegalArgumentException ex) {
            throw new WechatMpException(WechatMpResultCode.CONFIG_INVALID,
                    "微信小程序配置 apiBaseUrl 格式非法", ex);
        }
        String scheme = uri.getScheme();
        if (scheme == null) {
            throw new WechatMpException(WechatMpResultCode.CONFIG_INVALID,
                    "微信小程序配置 apiBaseUrl 缺少协议头（仅允许 http 或 https）");
        }
        String normalizedScheme = scheme.toLowerCase(Locale.ROOT);
        if (!"http".equals(normalizedScheme) && !"https".equals(normalizedScheme)) {
            throw new WechatMpException(WechatMpResultCode.CONFIG_INVALID,
                    "微信小程序配置 apiBaseUrl 仅允许 http 或 https 协议，当前协议: " + normalizedScheme);
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new WechatMpException(WechatMpResultCode.CONFIG_INVALID,
                    "微信小程序配置 apiBaseUrl 缺少有效主机名");
        }
        if (uri.getRawUserInfo() != null) {
            throw new WechatMpException(WechatMpResultCode.CONFIG_INVALID,
                    "微信小程序配置 apiBaseUrl 禁止包含 userinfo 认证信息");
        }
        if (uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new WechatMpException(WechatMpResultCode.CONFIG_INVALID,
                    "微信小程序配置 apiBaseUrl 禁止包含查询参数或 Fragment");
        }
        if (prodProfile && !"https".equals(normalizedScheme) && !allowInsecureBaseUrlInProd) {
            throw new WechatMpException(WechatMpResultCode.CONFIG_INVALID,
                    "prod 环境下禁止使用非 HTTPS 的 apiBaseUrl，如需放行请显式配置 ateng.boot.wechat.mp.allow-insecure-base-url-in-prod=true");
        }
        String normalized = trimmed;
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }
}
