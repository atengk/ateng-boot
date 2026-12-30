package io.github.atengk.boot.social.model;

import io.github.atengk.boot.core.enums.IBaseEnum;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.Locale;

/**
 * 社交底座首批内置第三方平台类型强类型枚举
 *
 * @author Ateng
 * @since 2026-12-07
 */
@Getter
@AllArgsConstructor
public enum SocialProviderType implements IBaseEnum<String> {

    /**
     * 企业微信扫码（企业内部自建应用）
     */
    WECOM("WECOM", "企业微信"),

    /**
     * 钉钉新版 OAuth2
     */
    DINGTALK("DINGTALK", "钉钉"),

    /**
     * 飞书网页应用
     */
    FEISHU("FEISHU", "飞书"),

    /**
     * 微信开放平台网站扫码与 App 原生直传换码
     */
    WECHAT_OPEN("WECHAT_OPEN", "微信开放平台"),

    /**
     * Sign in with Apple 原生登录与令牌吊销
     */
    APPLE("APPLE", "Apple"),

    /**
     * GitHub OAuth Apps
     */
    GITHUB("GITHUB", "GitHub"),

    /**
     * Gitee OAuth2 (v5)
     */
    GITEE("GITEE", "Gitee"),

    /**
     * 标准通用 OIDC
     */
    OIDC("OIDC", "OpenID Connect");

    private final String code;
    private final String label;

    /**
     * 归一化平台类型标识字符串（去除首尾空白并转大写）
     *
     * @param rawProvider 原始平台类型标识
     * @return 归一化标识；入参为空白时返回 null
     */
    public static String normalize(String rawProvider) {
        if (rawProvider == null || rawProvider.isBlank()) {
            return null;
        }
        return rawProvider.trim().toUpperCase(Locale.ROOT);
    }
}
