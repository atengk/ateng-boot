package io.github.atengk.boot.social.exception;

import io.github.atengk.boot.social.code.SocialResultCode;

/**
 * 未知或未注册第三方社交平台类型受控异常
 *
 * @author Ateng
 * @since 2026-12-07
 */
public class SocialProviderNotFoundException extends SocialException {

    private static final long serialVersionUID = 1L;

    public SocialProviderNotFoundException(String provider) {
        super(SocialResultCode.SOCIAL_PROVIDER_NOT_FOUND, "未注册的第三方社交平台类型: [" + provider + "]");
    }

    public SocialProviderNotFoundException(String message, Throwable cause) {
        super(SocialResultCode.SOCIAL_PROVIDER_NOT_FOUND, message, cause);
    }
}
