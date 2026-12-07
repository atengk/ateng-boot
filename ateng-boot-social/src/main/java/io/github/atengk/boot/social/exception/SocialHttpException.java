package io.github.atengk.boot.social.exception;

import io.github.atengk.boot.social.code.SocialResultCode;

/**
 * 第三方社交平台 HTTP 通信异常
 *
 * @author Ateng
 * @since 2026-12-07
 */
public class SocialHttpException extends SocialException {

    private static final long serialVersionUID = 1L;

    public SocialHttpException(String message) {
        super(SocialResultCode.SOCIAL_HTTP_ERROR, message);
    }

    public SocialHttpException(String message, Throwable cause) {
        super(SocialResultCode.SOCIAL_HTTP_ERROR, message, cause);
    }
}
