package io.github.atengk.boot.storage.aspect;

import io.github.atengk.boot.storage.annotation.Storage;
import io.github.atengk.boot.storage.context.StorageContextHolder;
import org.aopalliance.intercept.MethodInterceptor;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.aop.PointcutAdvisor;
import org.springframework.aop.support.AopUtils;
import org.springframework.aop.support.StaticMethodMatcherPointcutAdvisor;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.annotation.MergedAnnotations;
import org.springframework.core.annotation.Order;

import java.lang.reflect.Method;

/**
 * 声明式多存储源切换切面
 * <p>
 * 拦截标注了 {@link Storage} 及其组合元注解的类与方法（涵盖实现类方法、接口方法与桥接方法），
 * 自动切换当前线程存储源现场并在执行完毕后严格恢复，优先级处于切面链最外层以确保事务与日志可见。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-17
 */
@Aspect
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class StorageAspect {

    @Around("@annotation(io.github.atengk.boot.storage.annotation.Storage) "
            + "|| @within(io.github.atengk.boot.storage.annotation.Storage) "
            + "|| execution(@io.github.atengk.boot.storage.annotation.Storage * *(..)) "
            + "|| execution(@(@io.github.atengk.boot.storage.annotation.Storage *) * *(..)) "
            + "|| within(@(@io.github.atengk.boot.storage.annotation.Storage *) *)")
    public Object around(ProceedingJoinPoint joinPoint) throws Throwable {
        String sourceKey = resolveSourceKey(joinPoint);
        String previous = StorageContextHolder.capture();
        try {
            if (sourceKey != null && !sourceKey.isBlank()) {
                StorageContextHolder.set(sourceKey);
            }
            return joinPoint.proceed();
        } finally {
            StorageContextHolder.restore(previous);
        }
    }

    /**
     * 解析目标切点对应的存储源标识（解析优先级：具体实现方法 > 接口声明方法 > 目标实现类 > 声明接口/父类）
     * 支持组合元注解与 {@code @AliasFor} 属性合并
     */
    private String resolveSourceKey(ProceedingJoinPoint joinPoint) {
        MethodSignature signature = (MethodSignature) joinPoint.getSignature();
        Class<?> targetClass = joinPoint.getTarget() != null
                ? joinPoint.getTarget().getClass()
                : signature.getDeclaringType();
        return resolveSourceKey(signature.getMethod(), targetClass);
    }

    /**
     * 创建面向接口声明级 {@link Storage}（含组合元注解）的 Spring 原生补位切点通知器
     * <p>
     * 补齐 AspectJ 切点表达式无法匹配“仅在接口契约上标注注解而实现类未重复标注”的规范盲区（兼容 JDK 动态代理与 CGLIB 代理），
     * 且严格排斥已由实现类/方法直接标注的目标，避免与 {@link StorageAspect} 发生双重拦截。
     * </p>
     *
     * @return 与 {@link StorageAspect} 同优先级的接口级切点通知器
     */
    public static PointcutAdvisor createInterfacePointcutAdvisor() {
        StaticMethodMatcherPointcutAdvisor advisor = new StaticMethodMatcherPointcutAdvisor((MethodInterceptor) invocation -> {
            Method method = invocation.getMethod();
            Class<?> targetClass = invocation.getThis() != null
                    ? invocation.getThis().getClass()
                    : method.getDeclaringClass();
            String sourceKey = resolveSourceKey(method, targetClass);
            String previous = StorageContextHolder.capture();
            try {
                if (sourceKey != null && !sourceKey.isBlank()) {
                    StorageContextHolder.set(sourceKey);
                }
                return invocation.proceed();
            } finally {
                StorageContextHolder.restore(previous);
            }
        }) {
            @Override
            public boolean matches(Method method, Class<?> targetClass) {
                if (Object.class.equals(method.getDeclaringClass())) {
                    return false;
                }
                // 若实现类方法或实现类本身直接标注了 @Storage（含元注解，不沿接口上溯），交由主 @Aspect 切面处理避免双重拦截
                Method specificMethod = AopUtils.getMostSpecificMethod(method, targetClass);
                if (MergedAnnotations.from(specificMethod, MergedAnnotations.SearchStrategy.DIRECT).isPresent(Storage.class)) {
                    return false;
                }
                if (targetClass != null
                        && MergedAnnotations.from(targetClass, MergedAnnotations.SearchStrategy.SUPERCLASS).isPresent(Storage.class)) {
                    return false;
                }
                // 兼容 JDK 动态代理（method 为接口方法）与 CGLIB 代理（method 为实现方法，由 TYPE_HIERARCHY 上溯接口契约）
                return AnnotatedElementUtils.hasAnnotation(method, Storage.class)
                        || AnnotatedElementUtils.hasAnnotation(method.getDeclaringClass(), Storage.class)
                        || (targetClass != null && AnnotatedElementUtils.hasAnnotation(targetClass, Storage.class));
            }
        };
        advisor.setOrder(Ordered.HIGHEST_PRECEDENCE + 1);
        return advisor;
    }

    private static String resolveSourceKey(Method declaredMethod, Class<?> targetClass) {
        Method specificMethod = AopUtils.getMostSpecificMethod(declaredMethod, targetClass);
        Storage methodAnnotation = AnnotatedElementUtils.findMergedAnnotation(specificMethod, Storage.class);
        if (methodAnnotation != null && !methodAnnotation.value().isBlank()) {
            return methodAnnotation.value().trim();
        }
        if (specificMethod != declaredMethod) {
            Storage declaredAnn = AnnotatedElementUtils.findMergedAnnotation(declaredMethod, Storage.class);
            if (declaredAnn != null && !declaredAnn.value().isBlank()) {
                return declaredAnn.value().trim();
            }
        }
        if (targetClass != null) {
            Storage classAnn = AnnotatedElementUtils.findMergedAnnotation(targetClass, Storage.class);
            if (classAnn != null && !classAnn.value().isBlank()) {
                return classAnn.value().trim();
            }
        }
        Class<?> declaringType = declaredMethod.getDeclaringClass();
        if (declaringType != null && declaringType != targetClass) {
            Storage declaringAnn = AnnotatedElementUtils.findMergedAnnotation(declaringType, Storage.class);
            if (declaringAnn != null && !declaringAnn.value().isBlank()) {
                return declaringAnn.value().trim();
            }
        }
        return null;
    }
}
