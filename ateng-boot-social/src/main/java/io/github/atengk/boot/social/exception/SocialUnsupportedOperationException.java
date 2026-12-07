package io.github.atengk.boot.social.exception;

import io.github.atengk.boot.social.code.SocialResultCode;

/**
 * 第三方社交平台不支持指定操作受控异常
 *
 * @author Ateng
 * @since 2026-12-07
 */
public class SocialUnsupportedOperationException extends SocialException {

    private static final long serialVersionUID = 1L;

    public SocialUnsupportedOperationException(String message) {
        super(SocialResultCode.SOCIAL_OPERATION_UNSUPPORTED, message);
    }

    public SocialUnsupportedOperationException(String provider, String operation) {
        super(SocialResultCode.SOCIAL_OPERATION_UNSUPPORTED,
                "社交平台 [" + provider + "] 不支持操作: " + operation);
    }

    public SocialUnsupportedOperationException(String message, Throwable cause) {
        super(SocialResultCode.SOCIAL_OPERATION_UNSUPPORTED, message, cause);
    }
}
