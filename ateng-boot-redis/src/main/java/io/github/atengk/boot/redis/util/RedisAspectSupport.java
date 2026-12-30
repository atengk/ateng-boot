package io.github.atengk.boot.redis.util;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.concurrent.ConcurrentLruCache;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.SpelUtil;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.aop.support.AopUtils;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.util.ReflectionUtils;
import org.springframework.util.StringUtils;

import java.lang.annotation.Annotation;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.StringJoiner;

/**
 * Redis 声明式 AOP 切面公共支撑工具
 * <p>
 * 统一收敛四大治理切面（限流、幂等、信号量、分布式锁）的共性底座能力：
 * <ul>
 *     <li>通过 {@link AopUtils#getMostSpecificMethod} 精准定位代理背后的实现类方法，兼容 JDK 动态代理与接口注解；</li>
 *     <li>统一委托 Core 底座 {@link SpelUtil} 执行只读安全 SpEL 求值（内置 AST 防 DoS 与有界 LRU 缓存，自动注入 {@code #p0}/{@code #a0}/{@code #tenantId}/{@code #userId}）；</li>
 *     <li>全限定类名 + 方法名 + 参数类型签名兜底键，杜绝跨包同名类与方法重载键冲突；</li>
 *     <li>同类 {@code fallbackMethod} 降级方法有界缓存解析与异常透传调用。</li>
 * </ul>
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
public final class RedisAspectSupport {

    private static final int FALLBACK_CACHE_CAPACITY = 512;
    private static final ConcurrentLruCache<FallbackLookupKey, ResolvedFallback> FALLBACK_CACHE =
            new ConcurrentLruCache<>(FALLBACK_CACHE_CAPACITY);

    private RedisAspectSupport() {
    }

    /**
     * 解析连接点背后的真实实现类方法（兼容代理对象为空的离线单测场景）
     *
     * @param joinPoint AOP 连接点
     * @return 具体实现方法
     */
    public static Method resolveTargetMethod(ProceedingJoinPoint joinPoint) {
        MethodSignature signature = (MethodSignature) joinPoint.getSignature();
        Method method = signature.getMethod();
        Object target = joinPoint.getTarget();
        if (target == null) {
            return method;
        }
        Class<?> targetClass = AopUtils.getTargetClass(target);
        return AopUtils.getMostSpecificMethod(method, targetClass);
    }

    /**
     * 查找合并后的目标注解（支持元注解、接口注解与类级兜底）
     *
     * @param targetMethod     目标方法
     * @param annotationType   注解类型
     * @param directAnnotation 切点直接绑定的注解（可为 null）
     * @param <A>              注解泛型
     * @return 解析到的注解实例
     */
    public static <A extends Annotation> A resolveAnnotation(Method targetMethod,
                                                             Class<A> annotationType,
                                                             A directAnnotation) {
        A merged = AnnotatedElementUtils.findMergedAnnotation(targetMethod, annotationType);
        if (merged != null) {
            return merged;
        }
        if (directAnnotation != null) {
            return directAnnotation;
        }
        return AnnotatedElementUtils.findMergedAnnotation(targetMethod.getDeclaringClass(), annotationType);
    }

    /**
     * 构造切面 SpEL 附加上下文变量（绑定当前线程 {@code #tenantId} 与 {@code #userId}）
     *
     * @return 上下文变量映射
     */
    public static Map<String, Object> buildContextVariables() {
        Map<String, Object> vars = new HashMap<>(4);
        vars.put("tenantId", TenantContextHolder.getTenantId());
        vars.put("userId", UserContextHolder.get());
        return vars;
    }

    /**
     * 解析静态键或安全 SpEL 动态键表达式
     *
     * @param joinPoint      AOP 连接点
     * @param targetMethod   真实目标方法
     * @param rawExpression  原始键字面量或 SpEL 表达式
     * @param sceneName      场景名称（用于报错诊断）
     * @return 解析并修剪空白后的非空键字符串
     */
    public static String evaluateKey(ProceedingJoinPoint joinPoint,
                                     Method targetMethod,
                                     String rawExpression,
                                     String sceneName) {
        if (!StringUtils.hasText(rawExpression)) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST, sceneName + " 业务键表达式不能为空");
        }
        String trimmed = rawExpression.trim();
        if (!trimmed.contains("#")) {
            return trimmed;
        }
        Object value;
        try {
            value = SpelUtil.evaluateMethod(
                    joinPoint.getTarget(),
                    targetMethod,
                    joinPoint.getArgs(),
                    buildContextVariables(),
                    trimmed,
                    Object.class
            );
        } catch (BusinessException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST,
                    "解析" + sceneName + " SpEL 表达式失败: " + trimmed, ex);
        }
        if (value == null) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST,
                    sceneName + " SpEL 表达式解析结果为空: " + trimmed);
        }
        String strVal = value.toString().trim();
        if (strVal.isEmpty()) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST,
                    sceneName + " SpEL 表达式解析结果为空白字符: " + trimmed);
        }
        return strVal;
    }

    /**
     * 求值切面生效条件表达式（留空默认返回 {@code true}）
     *
     * @param joinPoint     AOP 连接点
     * @param targetMethod  真实目标方法
     * @param conditionExpr 条件 SpEL 表达式
     * @param sceneName     场景名称
     * @return true 表示命中治理逻辑；false 表示跳过切面直接放行
     */
    public static boolean evaluateCondition(ProceedingJoinPoint joinPoint,
                                            Method targetMethod,
                                            String conditionExpr,
                                            String sceneName) {
        if (!StringUtils.hasText(conditionExpr)) {
            return true;
        }
        String trimmed = conditionExpr.trim();
        try {
            Boolean matched = SpelUtil.evaluateMethod(
                    joinPoint.getTarget(),
                    targetMethod,
                    joinPoint.getArgs(),
                    buildContextVariables(),
                    trimmed,
                    Boolean.class
            );
            return Boolean.TRUE.equals(matched);
        } catch (BusinessException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST,
                    "解析" + sceneName + " condition 条件表达式失败: " + trimmed, ex);
        }
    }

    /**
     * 生成无碰撞的兜底方法键：{@code 全限定类名#方法名(参数类型列表)}
     *
     * @param targetMethod 目标方法
     * @return 方法唯一签名键
     */
    public static String defaultMethodKey(Method targetMethod) {
        StringJoiner joiner = new StringJoiner(",");
        for (Class<?> paramType : targetMethod.getParameterTypes()) {
            joiner.add(paramType.getSimpleName());
        }
        return targetMethod.getDeclaringClass().getName() + "#" + targetMethod.getName() + "(" + joiner + ")";
    }

    /**
     * 调用同一目标 Bean 中声明的降级方法（按精确参数+异常 -> 精确参数 -> 仅异常 -> 无参顺序匹配）
     *
     * @param joinPoint          AOP 连接点
     * @param targetMethod       原目标方法
     * @param fallbackMethodName 降级方法名称
     * @param cause              触发降级的异常原因（可为 null）
     * @return 降级方法返回值
     * @throws Throwable 降级方法本身抛出的业务异常
     */
    public static Object invokeFallback(ProceedingJoinPoint joinPoint,
                                        Method targetMethod,
                                        String fallbackMethodName,
                                        Throwable cause) throws Throwable {
        Object target = joinPoint.getTarget();
        if (target == null) {
            throw new IllegalStateException("无法调用降级方法 [" + fallbackMethodName + "]：AOP 连接点目标实例为 null");
        }
        Class<?> targetClass = AopUtils.getTargetClass(target);
        Class<?>[] paramTypes = targetMethod.getParameterTypes();
        Class<?> causeClass = cause != null ? cause.getClass() : Throwable.class;

        FallbackLookupKey cacheKey = new FallbackLookupKey(
                targetClass, fallbackMethodName.trim(), Arrays.asList(paramTypes), causeClass);
        ResolvedFallback resolved = FALLBACK_CACHE.computeIfAbsent(cacheKey,
                k -> resolveFallbackMethod(targetClass, fallbackMethodName.trim(), paramTypes, causeClass));

        Object[] originalArgs = joinPoint.getArgs() != null ? joinPoint.getArgs() : new Object[0];
        Object[] invokeArgs = switch (resolved.mode()) {
            case ARGS_WITH_CAUSE -> {
                Object[] combined = Arrays.copyOf(originalArgs, originalArgs.length + 1);
                combined[originalArgs.length] = cause;
                yield combined;
            }
            case ARGS_ONLY -> originalArgs;
            case CAUSE_ONLY -> new Object[]{cause};
            case NO_ARGS -> new Object[0];
        };

        try {
            return resolved.method().invoke(target, invokeArgs);
        } catch (InvocationTargetException ite) {
            throw ite.getTargetException();
        }
    }

    private static ResolvedFallback resolveFallbackMethod(Class<?> targetClass,
                                                          String fallbackName,
                                                          Class<?>[] paramTypes,
                                                          Class<?> causeClass) {
        // 1. 优先匹配 (原方法参数..., 具体异常或父类 Throwable)
        Class<?>[] withCause = Arrays.copyOf(paramTypes, paramTypes.length + 1);
        for (Class<?> exType = causeClass; exType != null && Throwable.class.isAssignableFrom(exType); exType = exType.getSuperclass()) {
            withCause[paramTypes.length] = exType;
            Method found = ReflectionUtils.findMethod(targetClass, fallbackName, withCause);
            if (found != null) {
                ReflectionUtils.makeAccessible(found);
                return new ResolvedFallback(found, FallbackInvokeMode.ARGS_WITH_CAUSE);
            }
        }
        // 2. 匹配与原方法同签名 (原方法参数...)
        Method exactArgs = ReflectionUtils.findMethod(targetClass, fallbackName, paramTypes);
        if (exactArgs != null) {
            ReflectionUtils.makeAccessible(exactArgs);
            return new ResolvedFallback(exactArgs, FallbackInvokeMode.ARGS_ONLY);
        }
        // 3. 匹配单异常参数 (Throwable / 子类)
        for (Class<?> exType = causeClass; exType != null && Throwable.class.isAssignableFrom(exType); exType = exType.getSuperclass()) {
            Method causeOnly = ReflectionUtils.findMethod(targetClass, fallbackName, exType);
            if (causeOnly != null) {
                ReflectionUtils.makeAccessible(causeOnly);
                return new ResolvedFallback(causeOnly, FallbackInvokeMode.CAUSE_ONLY);
            }
        }
        // 4. 兜底匹配无参降级方法 ()
        Method noArgs = ReflectionUtils.findMethod(targetClass, fallbackName);
        if (noArgs != null) {
            ReflectionUtils.makeAccessible(noArgs);
            return new ResolvedFallback(noArgs, FallbackInvokeMode.NO_ARGS);
        }
        throw new IllegalStateException("在目标类 [" + targetClass.getName()
                + "] 中未找到兼容签名的降级方法: " + fallbackName);
    }

    private enum FallbackInvokeMode {
        ARGS_WITH_CAUSE,
        ARGS_ONLY,
        CAUSE_ONLY,
        NO_ARGS
    }

    private record FallbackLookupKey(Class<?> targetClass, String methodName,
                                     java.util.List<Class<?>> paramTypes, Class<?> causeClass) {
    }

    private record ResolvedFallback(Method method, FallbackInvokeMode mode) {
    }
}
