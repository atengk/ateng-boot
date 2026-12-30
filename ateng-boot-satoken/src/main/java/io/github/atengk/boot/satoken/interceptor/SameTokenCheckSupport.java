package io.github.atengk.boot.satoken.interceptor;

import cn.dev33.satoken.exception.SameTokenInvalidException;
import cn.dev33.satoken.same.SaSameUtil;
import io.github.atengk.boot.core.util.CryptoUtil;
import io.github.atengk.boot.satoken.properties.SaTokenProperties;
import lombok.extern.slf4j.Slf4j;

import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;

/**
 * 微服务内部 Same-Token 零信任校验与并发安全刷新支撑工具
 * <p>
 * 1. 统一封装动态 {@link SaSameUtil} 与静态 {@code token-value}/{@code previous-token-value} 双密钥平滑轮换核验逻辑；
 * 2. 静态密钥比对收敛至 Core {@link CryptoUtil#constantTimeEquals(String, String)} 恒定时间比较，杜绝时序侧信道；
 * 3. 动态模式下提供进程内 {@link ReentrantLock} 双重检查封装（{@link #getDynamicTokenSafely()} / {@link #refreshDynamicTokenSafely()}），
 *    消除 Sa-Token 1.46.0 {@code SaSameTemplate#getToken()} 在过期临界点并发自刷新覆盖导致在途 401 风险；
 * 4. 抛出 {@link SameTokenInvalidException} 时绝不将明文凭据拼入异常消息，杜绝日志外泄。
 * </p>
 *
 * @author Ateng
 * @since 2026-11-28
 */
@Slf4j
public final class SameTokenCheckSupport {

    private static final String GATEWAY_SAME_TOKEN_HEADER = "Same-Token";
    private static final String GATEWAY_SAME_TOKEN_UPPER_HEADER = "SAME_TOKEN";
    private static final ReentrantLock DYNAMIC_TOKEN_LOCK = new ReentrantLock();

    private SameTokenCheckSupport() {
    }

    /**
     * 并发安全获取当前动态 Same-Token（当未生成或即将过期时通过 {@link ReentrantLock} 序列化刷新，防止同节点多线程并发覆写）
     *
     * @return 有效的动态 Same-Token
     */
    public static String getDynamicTokenSafely() {
        String existing = SaSameUtil.getTokenNh();
        if (hasText(existing)) {
            return existing;
        }
        DYNAMIC_TOKEN_LOCK.lock();
        try {
            existing = SaSameUtil.getTokenNh();
            if (hasText(existing)) {
                return existing;
            }
            return SaSameUtil.getToken();
        } finally {
            if (DYNAMIC_TOKEN_LOCK.isHeldByCurrentThread()) {
                DYNAMIC_TOKEN_LOCK.unlock();
            }
        }
    }

    /**
     * 并发安全主动刷新动态 Same-Token（将当前凭据滚动至 past-same-token 并签发新凭据）
     *
     * @return 新签发的动态 Same-Token
     */
    public static String refreshDynamicTokenSafely() {
        DYNAMIC_TOKEN_LOCK.lock();
        try {
            return SaSameUtil.refreshToken();
        } finally {
            if (DYNAMIC_TOKEN_LOCK.isHeldByCurrentThread()) {
                DYNAMIC_TOKEN_LOCK.unlock();
            }
        }
    }

    /**
     * 执行 Same-Token 请求头安全校验
     *
     * @param properties            Sa-Token 配置属性
     * @param headerReader          请求头读取函数
     * @param allowSaHolderFallback 未从请求头读到凭据时，是否允许回退至 {@link SaSameUtil#checkCurrentRequestToken()}
     */
    public static void validate(
            SaTokenProperties properties,
            Function<String, String> headerReader,
            boolean allowSaHolderFallback) {
        SaTokenProperties.SameTokenProperties sameTokenProps = properties != null ? properties.getSameToken() : null;
        if (sameTokenProps != null && !sameTokenProps.isEnabled()) {
            log.debug("微服务内部 Same-Token 校验已显式禁用，放行调用");
            return;
        }
        if (headerReader == null) {
            throw new IllegalArgumentException("headerReader 不能为 null");
        }

        String configuredHeader = sameTokenProps != null ? sameTokenProps.getHeaderName() : null;
        String headerName = hasText(configuredHeader) ? configuredHeader.trim() : SaSameUtil.SAME_TOKEN;
        String actualToken = readCandidateToken(headerReader, headerName);

        String configuredToken = sameTokenProps != null ? sameTokenProps.getTokenValue() : null;
        if (hasText(configuredToken)) {
            String trimmedActual = hasText(actualToken) ? actualToken.trim() : "";
            String trimmedPrimary = configuredToken.trim();
            String configuredPrev = sameTokenProps.getPreviousTokenValue();
            boolean primaryMatched = hasText(trimmedActual)
                    && CryptoUtil.constantTimeEquals(trimmedPrimary, trimmedActual);
            boolean previousMatched = !primaryMatched
                    && hasText(configuredPrev)
                    && hasText(trimmedActual)
                    && CryptoUtil.constantTimeEquals(configuredPrev.trim(), trimmedActual);
            if (!primaryMatched && !previousMatched) {
                throw new SameTokenInvalidException("无效的 Same-Token 凭据");
            }
            return;
        }

        if (hasText(actualToken)) {
            if (!SaSameUtil.isValid(actualToken.trim())) {
                // 不拼接原始 token 防止日志泄露凭据
                throw new SameTokenInvalidException("无效的 Same-Token 凭据");
            }
            return;
        }

        if (allowSaHolderFallback) {
            try {
                SaSameUtil.checkCurrentRequestToken();
                return;
            } catch (SameTokenInvalidException ex) {
                throw new SameTokenInvalidException("无效的 Same-Token 凭据");
            }
        }

        throw new SameTokenInvalidException("未提供有效的 Same-Token 凭据");
    }

    private static String readCandidateToken(Function<String, String> headerReader, String primaryHeader) {
        String token = headerReader.apply(primaryHeader);
        if (hasText(token)) {
            return token;
        }
        // 默认标准头 SA-SAME-TOKEN 模式下兼容网关与旧版链路注入的 Same-Token / SAME_TOKEN 标头
        if (SaSameUtil.SAME_TOKEN.equalsIgnoreCase(primaryHeader)) {
            token = headerReader.apply(GATEWAY_SAME_TOKEN_HEADER);
            if (hasText(token)) {
                return token;
            }
            token = headerReader.apply(GATEWAY_SAME_TOKEN_UPPER_HEADER);
            if (hasText(token)) {
                return token;
            }
        }
        return null;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
