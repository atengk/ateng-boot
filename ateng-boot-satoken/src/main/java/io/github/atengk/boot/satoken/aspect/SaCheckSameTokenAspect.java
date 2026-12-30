package io.github.atengk.boot.satoken.aspect;

import cn.dev33.satoken.context.SaHolder;
import cn.dev33.satoken.context.model.SaRequest;
import cn.dev33.satoken.exception.SameTokenInvalidException;
import io.github.atengk.boot.satoken.interceptor.SameTokenCheckSupport;
import io.github.atengk.boot.satoken.metrics.SaTokenMetricsRecorder;
import io.github.atengk.boot.satoken.properties.SaTokenProperties;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Before;
import org.aspectj.lang.annotation.Pointcut;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;

/**
 * 微服务内部 Same-Token 零信任切面
 * <p>
 * 显式定序 {@link #ORDER}（{@code +120}），早于 Sa-Token 鉴权注解 ({@code +160})、
 * {@code @CheckDataOwner (+180)}、限流 ({@code +200}) 与幂等 ({@code +300}) 切面，
 * 在入口最前沿阻断绕过网关直连的非法探测。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-17
 */
@Slf4j
@Aspect
@Order(SaCheckSameTokenAspect.ORDER)
public class SaCheckSameTokenAspect implements Ordered {

    /**
     * 切面优先级：高于 Sa-Token 鉴权注解 (+160) / @CheckDataOwner (+180) / 限流 (+200) / 幂等 (+300)
     */
    public static final int ORDER = Ordered.HIGHEST_PRECEDENCE + 120;

    private final SaTokenProperties properties;
    private final SaTokenMetricsRecorder metricsRecorder;

    public SaCheckSameTokenAspect() {
        this(null, null);
    }

    public SaCheckSameTokenAspect(SaTokenProperties properties) {
        this(properties, null);
    }

    public SaCheckSameTokenAspect(SaTokenProperties properties, SaTokenMetricsRecorder metricsRecorder) {
        this.properties = properties;
        this.metricsRecorder = metricsRecorder;
    }

    @Override
    public int getOrder() {
        return ORDER;
    }

    @Pointcut("@annotation(io.github.atengk.boot.satoken.annotation.CheckSameToken) || @within(io.github.atengk.boot.satoken.annotation.CheckSameToken)")
    public void checkSameTokenPointcut() {
    }

    @Before("checkSameTokenPointcut()")
    public void beforeCheck() {
        log.debug("执行微服务内部 Same-Token 零信任安全校验");
        try {
            SameTokenCheckSupport.validate(properties, headerName -> {
                SaRequest request = SaHolder.getRequest();
                return request != null ? request.getHeader(headerName) : null;
            }, true);
        } catch (SameTokenInvalidException ex) {
            SaTokenMetricsRecorder recorder = metricsRecorder != null ? metricsRecorder : SaTokenMetricsRecorder.Holder.get();
            try {
                recorder.recordRejection("same_token");
            } catch (Exception ignored) {
            }
            throw ex;
        }
    }
}
