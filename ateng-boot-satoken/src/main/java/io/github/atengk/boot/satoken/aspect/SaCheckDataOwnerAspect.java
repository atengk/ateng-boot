package io.github.atengk.boot.satoken.aspect;

import cn.dev33.satoken.stp.StpUtil;
import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.SpelUtil;
import io.github.atengk.boot.satoken.annotation.CheckDataOwner;
import io.github.atengk.boot.satoken.context.SaTokenRouteContextHolder;
import io.github.atengk.boot.satoken.metrics.SaTokenMetricsRecorder;
import io.github.atengk.boot.satoken.spi.DataOwnerProvider;
import io.github.atengk.boot.satoken.spi.DefaultDataOwnerProvider;
import io.github.atengk.boot.satoken.util.LoginHelper;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.JoinPoint;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Before;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.aop.support.AopUtils;
import org.springframework.context.ApplicationContext;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 水平越权防御（IDOR）数据所有权切面
 * <p>
 * 1. 显式定序 {@link #ORDER}（{@code +180}），紧随 {@code @CheckSameToken (+120)} 与 {@code SaAroundAnnotation (+160)} 之后、
 *    早于 {@code @RateLimiter (+200)} / {@code @Idempotent (+300)} / {@code @DistributedLock (+400)} / {@code @OperateLog (+500)}；
 * 2. SpEL 求值全面收敛至 Core {@link SpelUtil}（只读安全沙箱 + 有界 {@code ConcurrentLruCache} + AST 深度与防 ReDoS 护栏）；
 * 3. 通过 {@link AopUtils#getMostSpecificMethod} 解析目标实现方法，完整兼容 JDK 动态代理与 CGLIB 代理。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-20
 */
@Slf4j
@Aspect
@Order(SaCheckDataOwnerAspect.ORDER)
public class SaCheckDataOwnerAspect implements Ordered {

    /**
     * 切面优先级：高于限流 (+200) / 幂等 (+300) / 分布式锁 (+400) / 审计日志 (+500)
     */
    public static final int ORDER = Ordered.HIGHEST_PRECEDENCE + 180;

    private final ApplicationContext applicationContext;
    private final SaTokenMetricsRecorder metricsRecorder;
    private final Map<Class<?>, DataOwnerProvider<?>> providerCache = new ConcurrentHashMap<>();

    public SaCheckDataOwnerAspect(ApplicationContext applicationContext) {
        this(applicationContext, null);
    }

    public SaCheckDataOwnerAspect(ApplicationContext applicationContext, SaTokenMetricsRecorder metricsRecorder) {
        this.applicationContext = applicationContext;
        this.metricsRecorder = metricsRecorder;
    }

    @Override
    public int getOrder() {
        return ORDER;
    }

    @Before("@annotation(checkDataOwner)")
    public void beforeCheck(JoinPoint joinPoint, CheckDataOwner checkDataOwner) {
        // 1. 解析目标账号体系（显式指定优先，其次当前请求路由上下文，再次当前活跃账号体系）
        String loginType = resolveLoginType(checkDataOwner);

        // 2. 超级管理员特权快速放行
        if (checkDataOwner.allowAdmin() && LoginHelper.isSuperAdmin(loginType)) {
            log.debug("当前操作人具备超级管理员特权，数据所有权校验豁免通过: loginType={}", loginType);
            return;
        }

        // 3. 安全沙箱提取入参目标资源或所有者标识
        Object targetResourceOrOwner = resolveTargetResource(joinPoint, checkDataOwner.expr());

        // 4. 解析实际归属的所有者用户唯一标识
        String ownerId = resolveOwnerId(targetResourceOrOwner, checkDataOwner.provider(), loginType);

        // 5. 比对当前登录用户唯一标识
        if (!LoginHelper.isSelf(loginType, ownerId)) {
            recordRejection();
            log.warn("检测到水平越权访问拦截: loginType={}, currentUserId={}, targetOwnerId={}, expr={}",
                    loginType, LoginHelper.getUserId(loginType), ownerId, checkDataOwner.expr());
            throw new BusinessException(CommonResultCode.FORBIDDEN, checkDataOwner.message());
        }
    }

    private String resolveLoginType(CheckDataOwner checkDataOwner) {
        String explicitType = checkDataOwner.type();
        if (explicitType != null && !explicitType.isBlank()) {
            return explicitType.trim();
        }
        String routeType = SaTokenRouteContextHolder.get();
        if (routeType != null && !routeType.isBlank()) {
            return routeType.trim();
        }
        String activeType = LoginHelper.getActiveLoginType();
        return (activeType != null && !activeType.isBlank()) ? activeType : StpUtil.TYPE;
    }

    /**
     * 基于 Core {@link SpelUtil} 安全只读沙箱解析目标资源或直接所有者标识
     */
    private Object resolveTargetResource(JoinPoint joinPoint, String expr) {
        Object[] args = joinPoint.getArgs();
        if (expr == null || expr.isBlank()) {
            return (args != null && args.length > 0) ? args[0] : null;
        }
        MethodSignature signature = (MethodSignature) joinPoint.getSignature();
        Class<?> targetClass = joinPoint.getTarget() != null ? joinPoint.getTarget().getClass() : null;
        Method specificMethod = AopUtils.getMostSpecificMethod(signature.getMethod(), targetClass);
        Map<String, Object> extraVariables = args != null
                ? Collections.singletonMap("args", args)
                : Collections.emptyMap();
        return SpelUtil.evaluateMethod(null, specificMethod, args, extraVariables, expr, Object.class);
    }

    /**
     * 解析资源实际所有者的用户标识
     */
    private String resolveOwnerId(Object rawResourceOrOwner, Class<? extends DataOwnerProvider<?>> providerClass, String loginType) {
        if (providerClass == null || DefaultDataOwnerProvider.class.equals(providerClass)) {
            return rawResourceOrOwner != null ? String.valueOf(rawResourceOrOwner) : null;
        }
        DataOwnerProvider<?> provider = providerCache.computeIfAbsent(providerClass, this::getOrCreateProvider);
        @SuppressWarnings("unchecked")
        DataOwnerProvider<Object> typedProvider = (DataOwnerProvider<Object>) provider;
        return typedProvider.getOwnerId(rawResourceOrOwner, loginType);
    }

    /**
     * 获取或创建 DataOwnerProvider 实例（优先从 Spring 容器获取）
     */
    private DataOwnerProvider<?> getOrCreateProvider(Class<?> providerClass) {
        if (applicationContext != null) {
            try {
                return (DataOwnerProvider<?>) applicationContext.getBean(providerClass);
            } catch (Exception ignored) {
                // 容器中未注册该 Bean，尝试通过无参构造器实例化
            }
        }
        try {
            return (DataOwnerProvider<?>) providerClass.getDeclaredConstructor().newInstance();
        } catch (Exception e) {
            throw new IllegalStateException("无法实例化 DataOwnerProvider: " + providerClass.getName(), e);
        }
    }

    private void recordRejection() {
        SaTokenMetricsRecorder recorder = metricsRecorder != null ? metricsRecorder : SaTokenMetricsRecorder.Holder.get();
        try {
            recorder.recordRejection("data_owner");
        } catch (Exception ignored) {
        }
    }
}
