package io.github.atengk.boot.openapi.satoken;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.util.ClassUtils;
import org.springframework.util.StringUtils;

import java.util.Collections;
import java.util.List;
import java.util.function.Predicate;

/**
 * Sa-Token 可选依赖弱桥接与多账号体系 {@code StpLogic} 五阶内部解析助手
 * <p>
 * 外层类严禁直接引用 {@code cn.dev33.satoken.*} 或 {@code io.github.atengk.boot.satoken.*} 类型，
 * 仅在类存在性校验通过后才触发内部静态延迟类加载，确保未引入可选依赖时零 {@link NoClassDefFoundError}。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-02
 */
public final class OpenApiSaTokenSupport {

    private static final Logger log = LoggerFactory.getLogger(OpenApiSaTokenSupport.class);

    public static final String DEFAULT_LOGIN_TYPE = "login";
    public static final String SA_MANAGER_CLASS = "cn.dev33.satoken.SaManager";
    public static final String SA_TOKEN_STP_UTIL_CLASS = "cn.dev33.satoken.stp.StpUtil";
    private static final String ATENG_LOGIN_HELPER_CLASS = "io.github.atengk.boot.satoken.util.LoginHelper";

    private OpenApiSaTokenSupport() {
    }

    /**
     * Sa-Token 鉴权判定结果
     */
    public enum AuthDecision {
        AUTHORIZED,
        UNAUTHENTICATED,
        FORBIDDEN
    }

    /**
     * 判断 SaManager 是否在当前类加载器中可用
     *
     * @return true 表示可用
     */
    public static boolean isSaManagerPresent() {
        return isPresent(SA_MANAGER_CLASS);
    }

    /**
     * 判断 StpUtil 是否在当前类加载器中可用
     *
     * @return true 表示可用
     */
    public static boolean isStpUtilPresent() {
        return isPresent(SA_TOKEN_STP_UTIL_CLASS);
    }

    /**
     * 判断 ateng-boot-satoken 的 LoginHelper 是否在当前类加载器中可用
     *
     * @return true 表示可用
     */
    public static boolean isAtengSaTokenPresent() {
        return isPresent(ATENG_LOGIN_HELPER_CLASS);
    }

    /**
     * 根据目标 {@code loginType} 按五阶优先级解析对应的请求头 {@code tokenName}
     *
     * @param loginType   目标账号体系标识（为空时回退默认 {@value #DEFAULT_LOGIN_TYPE}）
     * @param beanFactory Spring Bean 工厂（可选）
     * @return 解析到的 tokenName；类缺失或未解析到时返回 {@code null}
     */
    public static String resolveTokenName(String loginType, ListableBeanFactory beanFactory) {
        if (!isSaManagerPresent()) {
            return null;
        }
        return SaTokenBridge.resolveTokenName(loginType, beanFactory);
    }

    /**
     * 按目标 {@code loginType} 对齐唯一 {@code StpLogic} 真源并执行登录态及角色/权限校验
     *
     * @param loginType   目标账号体系标识（为空时回退默认 {@value #DEFAULT_LOGIN_TYPE}）
     * @param roles       允许的角色集合（OR 语义）
     * @param permissions 允许的权限码集合（OR 语义）
     * @param beanFactory Spring Bean 工厂（可选）
     * @param request     HTTP 请求
     * @param response    HTTP 响应
     * @param path        规范化请求路径
     * @return 鉴权判定结果
     */
    public static AuthDecision authenticate(String loginType,
                                          List<String> roles,
                                          List<String> permissions,
                                          ListableBeanFactory beanFactory,
                                          HttpServletRequest request,
                                          HttpServletResponse response,
                                          String path) {
        if (!isStpUtilPresent()) {
            log.warn("OpenAPI document access rejected: Sa-Token is unavailable on classpath for path [{}]", path);
            return AuthDecision.UNAUTHENTICATED;
        }
        return SaTokenBridge.authenticate(loginType, roles, permissions, beanFactory, request, response, path);
    }

    private static boolean isPresent(String className) {
        ClassLoader classLoader = ClassUtils.getDefaultClassLoader();
        if (classLoader == null) {
            classLoader = OpenApiSaTokenSupport.class.getClassLoader();
        }
        return ClassUtils.isPresent(className, classLoader);
    }

    private static boolean hasNonBlankElement(List<String> values) {
        if (values == null || values.isEmpty()) {
            return false;
        }
        for (String value : values) {
            if (StringUtils.hasText(value)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesAny(List<String> candidates, Predicate<String> checker) {
        if (candidates == null || candidates.isEmpty()) {
            return false;
        }
        for (String candidate : candidates) {
            if (StringUtils.hasText(candidate) && checker.test(candidate.trim())) {
                return true;
            }
        }
        return false;
    }

    private static final class SaTokenBridge {

        private SaTokenBridge() {
        }

        private static String resolveTokenName(String loginType, ListableBeanFactory beanFactory) {
            try {
                String targetType = StringUtils.hasText(loginType) ? loginType.trim() : cn.dev33.satoken.stp.StpUtil.TYPE;
                cn.dev33.satoken.stp.StpLogic logic = resolveStpLogic(targetType, beanFactory, false);
                if (logic != null) {
                    String tokenName = logic.getTokenName();
                    if (StringUtils.hasText(tokenName)) {
                        return tokenName.trim();
                    }
                }
                cn.dev33.satoken.config.SaTokenConfig globalConfig = cn.dev33.satoken.SaManager.getConfig();
                if (globalConfig != null && StringUtils.hasText(globalConfig.getTokenName())) {
                    return globalConfig.getTokenName().trim();
                }
            } catch (Exception | LinkageError ex) {
                log.debug("Failed to resolve Sa-Token tokenName for loginType [{}]: {}", loginType, ex.getMessage());
            }
            return null;
        }

        private static AuthDecision authenticate(String loginType,
                                                 List<String> roles,
                                                 List<String> permissions,
                                                 ListableBeanFactory beanFactory,
                                                 HttpServletRequest request,
                                                 HttpServletResponse response,
                                                 String path) {
            boolean boundContextHere = bindContextIfAbsent(request, response);
            try {
                String targetType = StringUtils.hasText(loginType) ? loginType.trim() : cn.dev33.satoken.stp.StpUtil.TYPE;
                boolean useDefaultStpUtil = cn.dev33.satoken.stp.StpUtil.TYPE.equals(targetType)
                        && findBeanStpLogic(targetType, beanFactory) == null;

                if (useDefaultStpUtil) {
                    return authenticateWithDefaultStpUtil(roles, permissions, path);
                }

                cn.dev33.satoken.stp.StpLogic logic = resolveStpLogic(targetType, beanFactory, true);
                if (logic == null) {
                    log.warn("OpenAPI document access rejected: no StpLogic registered for loginType [{}] on path [{}]",
                            targetType, path);
                    return AuthDecision.UNAUTHENTICATED;
                }
                return authenticateWithStpLogic(logic, targetType, roles, permissions, path);
            } finally {
                if (boundContextHere) {
                    clearContext();
                }
            }
        }

        private static AuthDecision authenticateWithDefaultStpUtil(List<String> roles,
                                                                   List<String> permissions,
                                                                   String path) {
            boolean loggedIn = false;
            try {
                loggedIn = cn.dev33.satoken.stp.StpUtil.isLogin();
            } catch (Exception | LinkageError ex) {
                log.warn("Sa-Token authentication check failed: {}", ex.getMessage());
            }
            if (!loggedIn) {
                log.warn("OpenAPI document access rejected: Sa-Token session not logged in for path [{}]", path);
                return AuthDecision.UNAUTHENTICATED;
            }
            if (!hasNonBlankElement(roles) && !hasNonBlankElement(permissions)) {
                return AuthDecision.AUTHORIZED;
            }
            boolean authorized = false;
            try {
                authorized = matchesAny(roles, cn.dev33.satoken.stp.StpUtil::hasRole)
                        || matchesAny(permissions, cn.dev33.satoken.stp.StpUtil::hasPermission);
            } catch (Exception | LinkageError ex) {
                log.warn("Sa-Token authorization check failed for path [{}]: {}", path, ex.getMessage());
            }
            if (!authorized) {
                log.warn("OpenAPI document access forbidden: Sa-Token session lacks required roles/permissions for path [{}]", path);
                return AuthDecision.FORBIDDEN;
            }
            return AuthDecision.AUTHORIZED;
        }

        private static AuthDecision authenticateWithStpLogic(cn.dev33.satoken.stp.StpLogic logic,
                                                                 String targetType,
                                                                 List<String> roles,
                                                                 List<String> permissions,
                                                                 String path) {
            boolean loggedIn = false;
            try {
                loggedIn = logic.isLogin();
            } catch (Exception | LinkageError ex) {
                log.warn("Sa-Token authentication check failed for loginType [{}]: {}", targetType, ex.getMessage());
            }
            if (!loggedIn) {
                log.warn("OpenAPI document access rejected: Sa-Token session not logged in for loginType [{}] on path [{}]",
                        targetType, path);
                return AuthDecision.UNAUTHENTICATED;
            }
            List<String> safeRoles = roles != null ? roles : Collections.emptyList();
            List<String> safePermissions = permissions != null ? permissions : Collections.emptyList();
            if (!hasNonBlankElement(safeRoles) && !hasNonBlankElement(safePermissions)) {
                return AuthDecision.AUTHORIZED;
            }
            boolean authorized = false;
            try {
                authorized = matchesAny(safeRoles, logic::hasRole)
                        || matchesAny(safePermissions, logic::hasPermission);
            } catch (Exception | LinkageError ex) {
                log.warn("Sa-Token authorization check failed for loginType [{}] on path [{}]: {}",
                        targetType, path, ex.getMessage());
            }
            if (!authorized) {
                log.warn("OpenAPI document access forbidden: Sa-Token session [{}] lacks required roles/permissions for path [{}]",
                        targetType, path);
                return AuthDecision.FORBIDDEN;
            }
            return AuthDecision.AUTHORIZED;
        }

        /**
         * 五阶解析目标 loginType 对应的 StpLogic：
         * 1. Spring 容器自定义 StpLogic Bean；
         * 2. 默认体系 ("login") 回退 StpUtil.getStpLogic()；
         * 3. SaManager 已注册实例；
         * 4. 若存在 ateng-boot-satoken 则委托 LoginHelper.getStpLogic(targetType) 懒加载；
         * 5. 纯 sa-token 下未注册时返回 null（绝不私自实例化污染 SaManager）。
         */
        private static cn.dev33.satoken.stp.StpLogic resolveStpLogic(String targetType,
                                                                     ListableBeanFactory beanFactory,
                                                                     boolean warnIfMissing) {
            cn.dev33.satoken.stp.StpLogic beanLogic = findBeanStpLogic(targetType, beanFactory);
            if (beanLogic != null) {
                return beanLogic;
            }
            if (cn.dev33.satoken.stp.StpUtil.TYPE.equals(targetType)) {
                return cn.dev33.satoken.stp.StpUtil.getStpLogic();
            }
            cn.dev33.satoken.stp.StpLogic registeredLogic = findInSaManager(targetType);
            if (registeredLogic != null) {
                return registeredLogic;
            }
            if (isAtengSaTokenPresent()) {
                return AtengSaTokenBridge.getStpLogic(targetType);
            }
            if (warnIfMissing) {
                log.warn("Sa-Token loginType [{}] is not registered in Spring context or SaManager", targetType);
            } else {
                log.debug("Sa-Token loginType [{}] is not registered in Spring context or SaManager", targetType);
            }
            return null;
        }

        private static cn.dev33.satoken.stp.StpLogic findBeanStpLogic(String targetType, ListableBeanFactory beanFactory) {
            if (beanFactory == null) {
                return null;
            }
            try {
                for (cn.dev33.satoken.stp.StpLogic logic :
                        beanFactory.getBeanProvider(cn.dev33.satoken.stp.StpLogic.class).orderedStream().toList()) {
                    if (logic != null && targetType.equals(logic.getLoginType())) {
                        return logic;
                    }
                }
            } catch (Exception | LinkageError ex) {
                log.debug("Failed to inspect StpLogic beans from BeanFactory: {}", ex.getMessage());
            }
            return null;
        }

        private static cn.dev33.satoken.stp.StpLogic findInSaManager(String targetType) {
            try {
                return cn.dev33.satoken.SaManager.getStpLogic(targetType, false);
            } catch (Exception | LinkageError ex) {
                log.debug("Fallback to SaManager.stpLogicMap for loginType [{}]: {}", targetType, ex.getMessage());
                return cn.dev33.satoken.SaManager.stpLogicMap != null
                        ? cn.dev33.satoken.SaManager.stpLogicMap.get(targetType)
                        : null;
            }
        }

        private static boolean bindContextIfAbsent(HttpServletRequest request, HttpServletResponse response) {
            try {
                cn.dev33.satoken.context.SaTokenContext context = cn.dev33.satoken.SaManager.getSaTokenContext();
                if (context == null || context == cn.dev33.satoken.context.SaTokenContextDefaultImpl.defaultContext) {
                    return false;
                }
                if (context.isValid() || cn.dev33.satoken.strategy.SaStrategy.instance.createSaRequest == null) {
                    return false;
                }
                cn.dev33.satoken.servlet.util.SaTokenContextJakartaServletUtil.setContext(request, response);
                return true;
            } catch (Exception | LinkageError ex) {
                log.debug("Unable to bind transient Sa-Token Servlet context: {}", ex.getMessage());
                return false;
            }
        }

        private static void clearContext() {
            try {
                cn.dev33.satoken.servlet.util.SaTokenContextJakartaServletUtil.clearContext();
            } catch (Exception | LinkageError ex) {
                log.debug("Failed to clear transient Sa-Token Servlet context: {}", ex.getMessage());
            }
        }
    }

    private static final class AtengSaTokenBridge {

        private AtengSaTokenBridge() {
        }

        private static cn.dev33.satoken.stp.StpLogic getStpLogic(String loginType) {
            return io.github.atengk.boot.satoken.util.LoginHelper.getStpLogic(loginType);
        }
    }
}
