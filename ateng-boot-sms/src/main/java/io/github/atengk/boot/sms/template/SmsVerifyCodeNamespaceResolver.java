package io.github.atengk.boot.sms.template;

/**
 * 验证码与频控命名空间/租户隔离解析器 SPI
 * <p>
 * 用于在未显式传入 {@code namespace} 时动态解析当前请求的租户或业务隔离前缀，
 * 返回 {@code null} 或空白字符串时退回默认全局 Key 格式，保证向后兼容。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-07
 */
@FunctionalInterface
public interface SmsVerifyCodeNamespaceResolver {

    /**
     * 解析当前请求所属的验证码隔离命名空间（通常为租户 ID）
     *
     * @return 命名空间标识，返回 null 或空白表示不启用额外隔离前缀
     */
    String resolveNamespace();
}
