package io.github.atengk.boot.satoken.aspect;

import cn.dev33.satoken.context.SaHolder;
import cn.dev33.satoken.context.model.SaRequest;
import io.github.atengk.boot.satoken.interceptor.SameTokenCheckSupport;
import io.github.atengk.boot.satoken.properties.SaTokenProperties;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Before;
import org.aspectj.lang.annotation.Pointcut;

/**
 * 微服务内部 Same-Token 零信任切面
 *
 * @author Ateng
 * @since 2026-10-17
 */
@Slf4j
@Aspect
public class SaCheckSameTokenAspect {

    private final SaTokenProperties properties;

    public SaCheckSameTokenAspect() {
        this(null);
    }

    public SaCheckSameTokenAspect(SaTokenProperties properties) {
        this.properties = properties;
    }

    @Pointcut("@annotation(io.github.atengk.boot.satoken.annotation.CheckSameToken) || @within(io.github.atengk.boot.satoken.annotation.CheckSameToken)")
    public void checkSameTokenPointcut() {
    }

    @Before("checkSameTokenPointcut()")
    public void beforeCheck() {
        log.debug("执行微服务内部 Same-Token 零信任安全校验");
        SameTokenCheckSupport.validate(properties, headerName -> {
            SaRequest request = SaHolder.getRequest();
            return request != null ? request.getHeader(headerName) : null;
        }, true);
    }
}
