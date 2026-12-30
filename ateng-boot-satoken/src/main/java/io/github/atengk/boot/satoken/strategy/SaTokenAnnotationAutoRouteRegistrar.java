package io.github.atengk.boot.satoken.strategy;

import cn.dev33.satoken.annotation.SaCheckDisable;
import cn.dev33.satoken.annotation.SaCheckLogin;
import cn.dev33.satoken.annotation.SaCheckOr;
import cn.dev33.satoken.annotation.SaCheckPermission;
import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaCheckSafe;
import cn.dev33.satoken.annotation.SaIgnore;
import cn.dev33.satoken.annotation.SaMode;
import cn.dev33.satoken.annotation.handler.SaAnnotationHandlerInterface;
import cn.dev33.satoken.annotation.handler.SaCheckDisableHandler;
import cn.dev33.satoken.annotation.handler.SaCheckLoginHandler;
import cn.dev33.satoken.annotation.handler.SaCheckPermissionHandler;
import cn.dev33.satoken.annotation.handler.SaCheckRoleHandler;
import cn.dev33.satoken.annotation.handler.SaCheckSafeHandler;
import cn.dev33.satoken.exception.NotPermissionException;
import cn.dev33.satoken.fun.strategy.SaGetAnnotationFunction;
import cn.dev33.satoken.fun.strategy.SaIsAnnotationPresentFunction;
import cn.dev33.satoken.stp.StpLogic;
import cn.dev33.satoken.stp.StpUtil;
import cn.dev33.satoken.strategy.SaAnnotationStrategy;
import cn.dev33.satoken.util.SaFoxUtil;
import io.github.atengk.boot.satoken.annotation.Anonymous;
import io.github.atengk.boot.satoken.context.SaTokenRouteContextHolder;
import io.github.atengk.boot.satoken.util.LoginHelper;
import org.springframework.core.annotation.AnnotatedElementUtils;

import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Method;
import java.util.Map;

/**
 * Sa-Token 鉴权注解多账号自动路由与 Spring 元注解增强注册器
 * <p>
 * 1. 替换 {@link SaAnnotationStrategy#instance} 中 5 个核心鉴权注解处理器
 *    （{@link SaCheckPermission}、{@link SaCheckRole}、{@link SaCheckLogin}、{@link SaCheckSafe}、{@link SaCheckDisable}，
 *    天然覆盖 {@code @SaCheckOr}），未显式声明 {@code type()} 时按
 *    {@code 当前请求路由命中 loginType > primaryLoginType > "login"} 顺序路由并通过 {@link LoginHelper#getStpLogic(String)} 懒加载；
 * 2. 增强 {@link SaAnnotationStrategy#getAnnotation} 为 Spring {@link AnnotatedElementUtils#getMergedAnnotation}，
 *    原生支持组合元注解（如 {@code @AdminOnly} + {@code @AliasFor}）；
 * 3. 增强 {@link SaAnnotationStrategy#isAnnotationPresent} 双向打通 {@link Anonymous} 与 {@link SaIgnore}
 *    （支持 {@code @Anonymous(false)} 反向收敛，且显式方法级 {@code @SaCheck*} 优先于类级 {@code @Anonymous}）；
 * 4. 所有策略替换均受管标识，支持容器销毁期 {@link #restoreDefaultsIfManaged()} 与
 *    {@link #restoreAnnotationStrategyDefaultsIfManaged()} 精确对称复位。
 * </p>
 *
 * @author Ateng
 * @since 2026-11-19
 */
public final class SaTokenAnnotationAutoRouteRegistrar {

    private static final AutoRoutePermissionHandler PERMISSION_HANDLER = new AutoRoutePermissionHandler();
    private static final AutoRouteRoleHandler ROLE_HANDLER = new AutoRouteRoleHandler();
    private static final AutoRouteLoginHandler LOGIN_HANDLER = new AutoRouteLoginHandler();
    private static final AutoRouteSafeHandler SAFE_HANDLER = new AutoRouteSafeHandler();
    private static final AutoRouteDisableHandler DISABLE_HANDLER = new AutoRouteDisableHandler();

    private static final ManagedGetAnnotationFunction SPRING_GET_ANNOTATION = new ManagedGetAnnotationFunction();
    private static final ManagedIsAnnotationPresentFunction SPRING_IS_ANNOTATION_PRESENT = new ManagedIsAnnotationPresentFunction();

    private static volatile SaGetAnnotationFunction originalGetAnnotation;
    private static volatile SaIsAnnotationPresentFunction originalIsAnnotationPresent;

    private SaTokenAnnotationAutoRouteRegistrar() {
    }

    /**
     * 向 {@link SaAnnotationStrategy#instance} 注册 5 个多账号自动路由注解处理器
     */
    public static void register() {
        SaAnnotationStrategy strategy = SaAnnotationStrategy.instance;
        strategy.registerAnnotationHandler(PERMISSION_HANDLER);
        strategy.registerAnnotationHandler(ROLE_HANDLER);
        strategy.registerAnnotationHandler(LOGIN_HANDLER);
        strategy.registerAnnotationHandler(SAFE_HANDLER);
        strategy.registerAnnotationHandler(DISABLE_HANDLER);
    }

    /**
     * 向 {@link SaAnnotationStrategy#instance} 挂载 Spring 组合元注解解析与 {@code @Anonymous}/{@code @SaIgnore} 双向协同增强
     */
    public static void registerAnnotationStrategyEnhancements() {
        SaAnnotationStrategy strategy = SaAnnotationStrategy.instance;
        if (!(strategy.getAnnotation instanceof ManagedGetAnnotationFunction)) {
            originalGetAnnotation = strategy.getAnnotation;
            strategy.getAnnotation = SPRING_GET_ANNOTATION;
        }
        if (!(strategy.isAnnotationPresent instanceof ManagedIsAnnotationPresentFunction)) {
            originalIsAnnotationPresent = strategy.isAnnotationPresent;
            strategy.isAnnotationPresent = SPRING_IS_ANNOTATION_PRESENT;
        }
    }

    /**
     * 仅当当前挂载的是本注册器托管的自动路由处理器时，精确恢复为 Sa-Token 默认注解处理器
     */
    public static void restoreDefaultsIfManaged() {
        Map<Class<?>, SaAnnotationHandlerInterface<?>> map = SaAnnotationStrategy.instance.annotationHandlerMap;
        restoreIfManaged(map, SaCheckPermission.class, new SaCheckPermissionHandler());
        restoreIfManaged(map, SaCheckRole.class, new SaCheckRoleHandler());
        restoreIfManaged(map, SaCheckLogin.class, new SaCheckLoginHandler());
        restoreIfManaged(map, SaCheckSafe.class, new SaCheckSafeHandler());
        restoreIfManaged(map, SaCheckDisable.class, new SaCheckDisableHandler());
    }

    /**
     * 仅当当前挂载的是本注册器托管的元注解/匿名协同策略时，精确恢复为原始默认策略
     */
    public static void restoreAnnotationStrategyDefaultsIfManaged() {
        SaAnnotationStrategy strategy = SaAnnotationStrategy.instance;
        if (strategy.getAnnotation instanceof ManagedGetAnnotationFunction) {
            strategy.getAnnotation = originalGetAnnotation != null
                    ? originalGetAnnotation
                    : AnnotatedElement::getAnnotation;
        }
        if (strategy.isAnnotationPresent instanceof ManagedIsAnnotationPresentFunction) {
            strategy.isAnnotationPresent = originalIsAnnotationPresent != null
                    ? originalIsAnnotationPresent
                    : (method, annotationClass) ->
                    strategy.getAnnotation.apply(method, annotationClass) != null
                            || strategy.getAnnotation.apply(method.getDeclaringClass(), annotationClass) != null;
        }
    }

    /**
     * 判断当前是否已挂载自动路由注解处理器
     *
     * @return true 表示 5 个托管处理器均处于生效状态
     */
    public static boolean isRegistered() {
        Map<Class<?>, SaAnnotationHandlerInterface<?>> map = SaAnnotationStrategy.instance.annotationHandlerMap;
        return map.get(SaCheckPermission.class) instanceof ManagedAutoRouteHandler
                && map.get(SaCheckRole.class) instanceof ManagedAutoRouteHandler
                && map.get(SaCheckLogin.class) instanceof ManagedAutoRouteHandler
                && map.get(SaCheckSafe.class) instanceof ManagedAutoRouteHandler
                && map.get(SaCheckDisable.class) instanceof ManagedAutoRouteHandler;
    }

    /**
     * 判断当前是否已挂载 Spring 元注解与 {@code @Anonymous}/{@code @SaIgnore} 协同增强策略
     *
     * @return true 表示增强策略处于生效状态
     */
    public static boolean isAnnotationStrategyEnhanced() {
        SaAnnotationStrategy strategy = SaAnnotationStrategy.instance;
        return strategy.getAnnotation instanceof ManagedGetAnnotationFunction
                && strategy.isAnnotationPresent instanceof ManagedIsAnnotationPresentFunction;
    }

    /**
     * 解析注解最终生效的目标 {@code loginType}
     *
     * @param explicitType 注解显式声明的 {@code type()} 值
     * @return 解析后的非空 {@code loginType}
     */
    public static String resolveLoginType(String explicitType) {
        if (explicitType != null && !explicitType.isBlank()) {
            return explicitType.trim();
        }
        String routeType = SaTokenRouteContextHolder.get();
        if (routeType != null && !routeType.isBlank()) {
            return routeType.trim();
        }
        String primaryType = LoginHelper.getPrimaryLoginType();
        if (primaryType != null && !primaryType.isBlank()) {
            return primaryType.trim();
        }
        return StpUtil.TYPE;
    }

    private static void restoreIfManaged(
            Map<Class<?>, SaAnnotationHandlerInterface<?>> map,
            Class<? extends Annotation> annotationClass,
            SaAnnotationHandlerInterface<?> defaultHandler) {
        if (map.get(annotationClass) instanceof ManagedAutoRouteHandler) {
            SaAnnotationStrategy.instance.registerAnnotationHandler(defaultHandler);
        }
    }

    private static boolean hasExplicitSaCheckAnnotation(Method method) {
        return AnnotatedElementUtils.findMergedAnnotation(method, SaCheckLogin.class) != null
                || AnnotatedElementUtils.findMergedAnnotation(method, SaCheckRole.class) != null
                || AnnotatedElementUtils.findMergedAnnotation(method, SaCheckPermission.class) != null
                || AnnotatedElementUtils.findMergedAnnotation(method, SaCheckSafe.class) != null
                || AnnotatedElementUtils.findMergedAnnotation(method, SaCheckDisable.class) != null
                || AnnotatedElementUtils.findMergedAnnotation(method, SaCheckOr.class) != null;
    }

    private static final class ManagedGetAnnotationFunction implements SaGetAnnotationFunction {
        @Override
        public Annotation apply(AnnotatedElement element, Class<? extends Annotation> annotationClass) {
            if (element == null || annotationClass == null) {
                return null;
            }
            // 使用 findMergedAnnotation 同时覆盖 Spring 组合元注解（@AliasFor）、接口方法与父类继承层次（兼容 JDK 动态代理）
            return AnnotatedElementUtils.findMergedAnnotation(element, annotationClass);
        }
    }

    private static final class ManagedIsAnnotationPresentFunction implements SaIsAnnotationPresentFunction {
        @Override
        public Boolean apply(Method method, Class<? extends Annotation> annotationClass) {
            if (method == null || annotationClass == null) {
                return false;
            }
            if (SaIgnore.class.equals(annotationClass)) {
                Anonymous methodAnon = AnnotatedElementUtils.findMergedAnnotation(method, Anonymous.class);
                if (methodAnon != null) {
                    return methodAnon.value();
                }
                if (AnnotatedElementUtils.hasAnnotation(method, SaIgnore.class)) {
                    return true;
                }
                // 方法上显式标注了 @SaCheck* 鉴权注解时，按 Fail-Closed 语义优先于类级 @Anonymous
                if (hasExplicitSaCheckAnnotation(method)) {
                    return false;
                }
                Anonymous classAnon = AnnotatedElementUtils.findMergedAnnotation(method.getDeclaringClass(), Anonymous.class);
                if (classAnon != null) {
                    return classAnon.value();
                }
                return AnnotatedElementUtils.hasAnnotation(method.getDeclaringClass(), SaIgnore.class);
            }
            SaAnnotationStrategy strategy = SaAnnotationStrategy.instance;
            return strategy.getAnnotation.apply(method, annotationClass) != null
                    || strategy.getAnnotation.apply(method.getDeclaringClass(), annotationClass) != null;
        }
    }

    private interface ManagedAutoRouteHandler {
    }

    private static final class AutoRoutePermissionHandler
            implements SaAnnotationHandlerInterface<SaCheckPermission>, ManagedAutoRouteHandler {

        @Override
        public Class<SaCheckPermission> getHandlerAnnotationClass() {
            return SaCheckPermission.class;
        }

        @Override
        public void checkMethod(SaCheckPermission at, AnnotatedElement element) {
            StpLogic logic = LoginHelper.getStpLogic(resolveLoginType(at.type()));
            try {
                if (at.mode() == SaMode.AND) {
                    logic.checkPermissionAnd(at.value());
                } else {
                    logic.checkPermissionOr(at.value());
                }
            } catch (NotPermissionException e) {
                for (String role : at.orRole()) {
                    String[] roleArray = SaFoxUtil.convertStringToArray(role);
                    if (logic.hasRoleAnd(roleArray)) {
                        return;
                    }
                }
                throw e;
            }
        }
    }

    private static final class AutoRouteRoleHandler
            implements SaAnnotationHandlerInterface<SaCheckRole>, ManagedAutoRouteHandler {

        @Override
        public Class<SaCheckRole> getHandlerAnnotationClass() {
            return SaCheckRole.class;
        }

        @Override
        public void checkMethod(SaCheckRole at, AnnotatedElement element) {
            StpLogic logic = LoginHelper.getStpLogic(resolveLoginType(at.type()));
            if (at.mode() == SaMode.AND) {
                logic.checkRoleAnd(at.value());
            } else {
                logic.checkRoleOr(at.value());
            }
        }
    }

    private static final class AutoRouteLoginHandler
            implements SaAnnotationHandlerInterface<SaCheckLogin>, ManagedAutoRouteHandler {

        @Override
        public Class<SaCheckLogin> getHandlerAnnotationClass() {
            return SaCheckLogin.class;
        }

        @Override
        public void checkMethod(SaCheckLogin at, AnnotatedElement element) {
            LoginHelper.getStpLogic(resolveLoginType(at.type())).checkLogin();
        }
    }

    private static final class AutoRouteSafeHandler
            implements SaAnnotationHandlerInterface<SaCheckSafe>, ManagedAutoRouteHandler {

        @Override
        public Class<SaCheckSafe> getHandlerAnnotationClass() {
            return SaCheckSafe.class;
        }

        @Override
        public void checkMethod(SaCheckSafe at, AnnotatedElement element) {
            LoginHelper.getStpLogic(resolveLoginType(at.type())).checkSafe(at.value());
        }
    }

    private static final class AutoRouteDisableHandler
            implements SaAnnotationHandlerInterface<SaCheckDisable>, ManagedAutoRouteHandler {

        @Override
        public Class<SaCheckDisable> getHandlerAnnotationClass() {
            return SaCheckDisable.class;
        }

        @Override
        public void checkMethod(SaCheckDisable at, AnnotatedElement element) {
            StpLogic logic = LoginHelper.getStpLogic(resolveLoginType(at.type()));
            Object loginId = logic.getLoginId();
            for (String service : at.value()) {
                logic.checkDisableLevel(loginId, service, at.level());
            }
        }
    }
}
