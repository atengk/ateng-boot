package io.github.atengk.boot.social.model;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 直传登录与直绑请求通用回调转换辅助工具
 *
 * @author Ateng
 * @since 2026-11-21
 */
final class SocialDirectCallbackSupport {

    private SocialDirectCallbackSupport() {
    }

    static boolean isCredentialPresent(String code, String authCode) {
        return hasText(code) || hasText(authCode);
    }

    static boolean hasExtendedCallbackFields(String authCode, Map<String, String> extraParams) {
        return hasText(authCode) || (extraParams != null && !extraParams.isEmpty());
    }

    static SocialCallback toSocialCallback(String code,
                                           String state,
                                           String authCode,
                                           Map<String, String> extraParams) {
        return SocialCallback.builder()
                .code(code)
                .state(state)
                .authCode(authCode)
                .extraParams(extraParams != null ? new LinkedHashMap<>(extraParams) : new LinkedHashMap<>())
                .build();
    }

    private static boolean hasText(String str) {
        return str != null && !str.isBlank();
    }
}
