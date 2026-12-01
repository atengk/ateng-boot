package io.github.atengk.boot.satoken.interceptor;

import cn.dev33.satoken.exception.SameTokenInvalidException;
import cn.dev33.satoken.same.SaSameUtil;
import io.github.atengk.boot.satoken.properties.SaTokenProperties;
import lombok.extern.slf4j.Slf4j;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.function.Function;

/**
 * 微服务内部 Same-Token 零信任校验公共支撑工具
 * <p>
 * 统一封装动态 {@link SaSameUtil} 与静态 {@code token-value} 双模核验逻辑，
 * 供 {@link io.github.atengk.boot.satoken.aspect.SaCheckSameTokenAspect} 切面与
 * {@link io.github.atengk.boot.satoken.filter.SameTokenGlobalFilter} 全局 HTTP 过滤器共享复用。
 * </p>
 *
 * @author Ateng
 * @since 2026-11-28
 */
@Slf4j
public final class SameTokenCheckSupport {

    private static final String GATEWAY_SAME_TOKEN_HEADER = "Same-Token";
    private static final String GATEWAY_SAME_TOKEN_UPPER_HEADER = "SAME_TOKEN";

    private SameTokenCheckSupport() {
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
            if (!hasText(actualToken) || !MessageDigest.isEqual(
                    configuredToken.trim().getBytes(StandardCharsets.UTF_8),
                    actualToken.trim().getBytes(StandardCharsets.UTF_8))) {
                throw new SameTokenInvalidException("无效的 Same-Token 凭据");
            }
            return;
        }

        if (hasText(actualToken)) {
            SaSameUtil.checkToken(actualToken.trim());
            return;
        }

        if (allowSaHolderFallback) {
            SaSameUtil.checkCurrentRequestToken();
            return;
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
