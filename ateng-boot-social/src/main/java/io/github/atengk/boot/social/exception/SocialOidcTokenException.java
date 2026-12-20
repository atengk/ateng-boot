package io.github.atengk.boot.social.exception;

import io.github.atengk.boot.social.code.SocialResultCode;

/**
 * OIDC 身份令牌校验失败受控异常
 *
 * @author Ateng
 * @since 2026-12-07
 */
public class SocialOidcTokenException extends SocialException {

    private static final long serialVersionUID = 1L;

    public SocialOidcTokenException(String message) {
        super(SocialResultCode.SOCIAL_OIDC_TOKEN_INVALID, message);
    }

    public SocialOidcTokenException(String message, Throwable cause) {
        super(SocialResultCode.SOCIAL_OIDC_TOKEN_INVALID, message, cause);
    }
}
