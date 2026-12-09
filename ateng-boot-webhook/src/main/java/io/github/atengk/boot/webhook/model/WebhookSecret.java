package io.github.atengk.boot.webhook.model;

import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.webhook.exception.WebhookResultCode;
import lombok.EqualsAndHashCode;
import lombok.Getter;

/**
 * Webhook 不可变双密钥轮换凭据载体
 * <p>
 * 支持主密钥（{@code v1}）与过渡期副密钥（{@code v0}）同时存在，以支撑接收端零停机密钥轮换；
 * {@link #toString()} 强制屏蔽全部密钥明文，防止日志外泄。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Getter
@EqualsAndHashCode
public final class WebhookSecret {

    private static final WebhookSecret EMPTY = new WebhookSecret(null, null);

    /**
     * 当前生效的主签名密钥（对应签名版本号 {@code v1}）
     */
    private final String primarySecret;

    /**
     * 可选过渡期副签名密钥（对应签名版本号 {@code v0}）
     */
    private final String secondarySecret;

    private WebhookSecret(String primarySecret, String secondarySecret) {
        this.primarySecret = primarySecret;
        this.secondarySecret = secondarySecret;
    }

    /**
     * 获取无密钥空凭据单例（仅用于 {@code require-secret=false} 兼容无签名端点）
     *
     * @return 空 {@link WebhookSecret} 实例
     */
    public static WebhookSecret empty() {
        return EMPTY;
    }

    /**
     * 构建单密钥凭据（仅配置当前主密钥）
     *
     * @param primarySecret 主签名密钥（空白串将被归一化为空状态并在要求签名时由签名器拦截）
     * @return {@link WebhookSecret} 实例
     */
    public static WebhookSecret of(String primarySecret) {
        return of(primarySecret, null);
    }

    /**
     * 构建双密钥轮换凭据（同时配置当前主密钥与过渡期副密钥）
     *
     * @param primarySecret   当前主签名密钥
     * @param secondarySecret 过渡期旧副密钥（可为 null 或空白）
     * @return {@link WebhookSecret} 实例
     */
    public static WebhookSecret of(String primarySecret, String secondarySecret) {
        String normalizedPrimary = normalizeSecret(primarySecret);
        String normalizedSecondary = normalizeSecret(secondarySecret);
        if (normalizedPrimary == null && normalizedSecondary != null) {
            throw new BusinessException(WebhookResultCode.SECRET_INVALID, "存在副密钥时主签名密钥不能为空");
        }
        if (normalizedPrimary == null) {
            return EMPTY;
        }
        return new WebhookSecret(normalizedPrimary, normalizedSecondary);
    }

    /**
     * 是否已配置非空主签名密钥
     *
     * @return true 表示存在有效主密钥
     */
    public boolean hasPrimary() {
        return primarySecret != null && !primarySecret.isBlank();
    }

    /**
     * 是否已配置非空过渡副签名密钥
     *
     * @return true 表示存在有效副密钥
     */
    public boolean hasSecondary() {
        return secondarySecret != null && !secondarySecret.isBlank();
    }

    @Override
    public String toString() {
        return "WebhookSecret{"
                + "primary=" + (hasPrimary() ? "***" : "<none>")
                + ", secondary=" + (hasSecondary() ? "***" : "<none>")
                + '}';
    }

    private static String normalizeSecret(String secret) {
        if (secret == null || secret.isBlank()) {
            return null;
        }
        return secret;
    }
}
