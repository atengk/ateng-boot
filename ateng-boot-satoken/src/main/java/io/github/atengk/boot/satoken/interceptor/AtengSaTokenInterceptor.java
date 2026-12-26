package io.github.atengk.boot.satoken.interceptor;

import cn.dev33.satoken.annotation.SaMode;
import cn.dev33.satoken.fun.SaParamFunction;
import cn.dev33.satoken.interceptor.SaInterceptor;
import cn.dev33.satoken.stp.StpLogic;
import cn.dev33.satoken.stp.StpUtil;
import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.satoken.context.SaTokenRouteContextHolder;
import io.github.atengk.boot.satoken.model.AnonymousRule;
import io.github.atengk.boot.satoken.model.PathPermissionRule;
import io.github.atengk.boot.satoken.properties.SaTokenProperties;
import io.github.atengk.boot.satoken.spi.DataPermissionBridge;
import io.github.atengk.boot.satoken.spi.DynamicPathPermissionProvider;
import io.github.atengk.boot.satoken.spi.MyBatisPlusDataPermissionBridge;
import io.github.atengk.boot.satoken.spi.TenantHeaderSwitchValidator;
import io.github.atengk.boot.satoken.util.LoginHelper;
import io.github.atengk.boot.satoken.util.SaTokenPathNormalizer;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.util.AntPathMatcher;
import org.springframework.util.PathMatcher;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;

/**
 * ateng-boot Sa-Token 增强路由拦截器
 * <p>
 * 1. 统一依托 {@link SaTokenPathNormalizer} 归一化请求路径并在入口拦截目录遍历/编码混淆风险段；
 * 2. 支持双轨白名单：静态 YAML / {@code SaTokenWhitelistProvider} 全方法路径白名单 +
 *    {@code @Anonymous}/{@code @SaIgnore} HTTP Method 感知白名单（{@link AnonymousRule}），根治 RESTful 同路径跨方法越权绕过；
 * 3. 支持 {@code check-login=true} 严格模式下的多账号体系路由映射（{@code login-type-routes} 最精确匹配优先）、
 *    多账号共享路径探测（{@code shared-login-type-paths}）与 {@code primary-login-type} 兜底；
 * 4. 在 {@code preHandle} 入口即清空工作线程可能遗留的脏上下文，鉴权放行后精准注入租户、用户与数据权限超管上下文，
 *    并在 {@code afterCompletion} 与异常路径确定性清理，杜绝容器线程池复用污染。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-17
 */
@Slf4j
public class AtengSaTokenInterceptor extends SaInterceptor {

    private static final Pattern TENANT_ID_PATTERN = Pattern.compile("^[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}$");

    private final PathMatcher pathMatcher = new AntPathMatcher();
    private final ReentrantLock whitelistLock = new ReentrantLock();
    private volatile Set<String> whitelist = Collections.emptySet();
    private volatile List<AnonymousRule> anonymousRules = Collections.emptyList();
    private final SaTokenProperties properties;
    private final ObjectProvider<DynamicPathPermissionProvider> dynamicPathPermissionProvider;
    private DynamicPathPermissionProvider customProvider;
    private volatile DataPermissionBridge dataPermissionBridge = MyBatisPlusDataPermissionBridge.getInstance();
    private volatile TenantHeaderSwitchValidator tenantHeaderSwitchValidator;
    private volatile boolean customAuthConfigured;

    public AtengSaTokenInterceptor() {
        this((SaTokenProperties) null);
    }

    public AtengSaTokenInterceptor(SaParamFunction<Object> auth) {
        this(auth, null);
    }

    public AtengSaTokenInterceptor(SaTokenProperties properties) {
        this(null, properties, null);
    }

    public AtengSaTokenInterceptor(SaParamFunction<Object> auth, SaTokenProperties properties) {
        this(auth, properties, null);
    }

    public AtengSaTokenInterceptor(SaTokenProperties properties, ObjectProvider<DynamicPathPermissionProvider> dynamicPathPermissionProvider) {
        this(null, properties, dynamicPathPermissionProvider);
    }

    public AtengSaTokenInterceptor(SaParamFunction<Object> auth, SaTokenProperties properties, ObjectProvider<DynamicPathPermissionProvider> dynamicPathPermissionProvider) {
        super();
        if (auth != null) {
            super.setAuth(auth);
            this.customAuthConfigured = true;
        }
        this.properties = properties;
        this.dynamicPathPermissionProvider = dynamicPathPermissionProvider;
    }

    @Override
    public SaInterceptor setAuth(SaParamFunction<Object> auth) {
        this.customAuthConfigured = (auth != null);
        return super.setAuth(auth != null ? auth : handler -> {});
    }

    /**
     * 判断当前拦截器是否已显式配置外部自定义 auth 回调
     *
     * @return true 表示已显式配置自定义 auth 回调
     */
    public boolean isCustomAuthConfigured() {
        return this.customAuthConfigured;
    }

    /**
     * 手动编程式设置动态路径权限提供者（便于单测与静态定制）
     *
     * @param customProvider 动态路径权限提供者
     */
    public void setDynamicPathPermissionProvider(DynamicPathPermissionProvider customProvider) {
        this.customProvider = customProvider;
    }

    /**
     * 设置数据权限超管上下文桥接器
     *
     * @param dataPermissionBridge 数据权限桥接器（为 null 时回退默认弱依赖桥接器）
     */
    public void setDataPermissionBridge(DataPermissionBridge dataPermissionBridge) {
        this.dataPermissionBridge = dataPermissionBridge != null
                ? dataPermissionBridge
                : MyBatisPlusDataPermissionBridge.getInstance();
    }

    /**
     * 设置请求头租户切换与匿名解析校验器 SPI
     *
     * @param tenantHeaderSwitchValidator 租户切换校验器
     */
    public void setTenantHeaderSwitchValidator(TenantHeaderSwitchValidator tenantHeaderSwitchValidator) {
        this.tenantHeaderSwitchValidator = tenantHeaderSwitchValidator;
    }

    /**
     * 设置全量静态/SPI 白名单路径集合（覆盖并去重，匹配全 HTTP 方法）
     *
     * @param paths 白名单路径集合
     */
    public void setWhitelist(Collection<String> paths) {
        whitelistLock.lock();
        try {
            if (paths == null || paths.isEmpty()) {
                this.whitelist = Collections.emptySet();
            } else {
                Set<String> normalized = new LinkedHashSet<>();
                for (String path : paths) {
                    String p = SaTokenPathNormalizer.normalizePattern(path);
                    if (p != null) {
                        normalized.add(p);
                    }
                }
                this.whitelist = normalized.isEmpty() ? Collections.emptySet() : Collections.unmodifiableSet(normalized);
            }
        } finally {
            if (whitelistLock.isHeldByCurrentThread()) {
                whitelistLock.unlock();
            }
        }
    }

    /**
     * 追加全方法白名单路径集合
     *
     * @param paths 待追加的路径集合
     */
    public void addWhitelist(Collection<String> paths) {
        if (paths == null || paths.isEmpty()) {
            return;
        }
        whitelistLock.lock();
        try {
            Set<String> merged = new LinkedHashSet<>(this.whitelist);
            for (String path : paths) {
                String p = SaTokenPathNormalizer.normalizePattern(path);
                if (p != null) {
                    merged.add(p);
                }
            }
            this.whitelist = Collections.unmodifiableSet(merged);
        } finally {
            if (whitelistLock.isHeldByCurrentThread()) {
                whitelistLock.unlock();
            }
        }
    }

    /**
     * 获取当前生效的不可变静态/SPI 全方法白名单路径集合
     *
     * @return 白名单路径集合
     */
    public Set<String> getWhitelist() {
        return this.whitelist;
    }

    /**
     * 设置声明式注解（{@code @Anonymous}/{@code @SaIgnore}）HTTP Method 感知白名单规则列表
     *
     * @param rules 规则集合
     */
    public void setAnonymousRules(Collection<AnonymousRule> rules) {
        whitelistLock.lock();
        try {
            if (rules == null || rules.isEmpty()) {
                this.anonymousRules = Collections.emptyList();
            } else {
                List<AnonymousRule> cleaned = new ArrayList<>();
                for (AnonymousRule rule : rules) {
                    if (rule != null && !rule.pattern().isEmpty()) {
                        cleaned.add(rule);
                    }
                }
                this.anonymousRules = cleaned.isEmpty() ? Collections.emptyList() : List.copyOf(cleaned);
            }
        } finally {
            if (whitelistLock.isHeldByCurrentThread()) {
                whitelistLock.unlock();
            }
        }
    }

    /**
     * 获取当前生效的 HTTP Method 感知注解白名单规则列表
     *
     * @return 不可变规则列表
     */
    public List<AnonymousRule> getAnonymousRules() {
        return this.anonymousRules;
    }

    /**
     * 判断指定请求路径是否命中全方法白名单（不区分 HTTP 方法的向后兼容入口）
     *
     * @param lookupPath 请求路径
     * @return true 表示命中白名单直接放行
     */
    public boolean isWhitelisted(String lookupPath) {
        return isWhitelisted(lookupPath, null);
    }

    /**
     * 判断指定请求路径与 HTTP 方法是否命中双轨白名单（含路径穿越 Fail-Closed 拦截）
     *
     * @param lookupPath 请求路径
     * @param httpMethod 请求 HTTP 方法（可为 null；为 null 时仅匹配全方法规则）
     * @return true 表示命中白名单直接放行
     */
    public boolean isWhitelisted(String lookupPath, String httpMethod) {
        if (lookupPath == null || lookupPath.isBlank()) {
            return false;
        }
        if (SaTokenPathNormalizer.containsTraversalRisk(lookupPath)) {
            return false;
        }
        Set<String> staticList = this.whitelist;
        if (!staticList.isEmpty()) {
            // 1. 精确匹配快速通道 (O(1) 短路)
            if (staticList.contains(lookupPath)) {
                return true;
            }
            // 2. 通配符模式匹配
            for (String pattern : staticList) {
                if (pathMatcher.match(pattern, lookupPath)) {
                    return true;
                }
            }
        }
        List<AnonymousRule> rules = this.anonymousRules;
        if (!rules.isEmpty()) {
            for (AnonymousRule rule : rules) {
                if (rule.matches(pathMatcher, lookupPath, httpMethod)) {
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        // 前置确定性清空工作线程可能残留的脏用户/租户/路由/超管数据权限上下文，杜绝容器线程池复用串染
        clearAllRequestContexts();
        resetDataPermissionSuperAdmin();
        try {
            String rawUri = request != null ? request.getRequestURI() : null;
            String lookupPath = getRequestPath(request);
            String httpMethod = request != null ? request.getMethod() : null;
            boolean hasTraversalRisk = SaTokenPathNormalizer.containsTraversalRisk(rawUri)
                    || SaTokenPathNormalizer.containsTraversalRisk(lookupPath);

            // 存在路径穿越风险段时，强制 Fail-Closed 跳过白名单放行
            if (!hasTraversalRisk && isWhitelisted(lookupPath, httpMethod)) {
                String routeLoginType = resolveRouteLoginType(lookupPath);
                if (routeLoginType != null) {
                    SaTokenRouteContextHolder.set(routeLoginType);
                }
                boolean loggedIn = syncContextIfLoggedIn(request, routeLoginType, routeLoginType != null);
                if (!loggedIn) {
                    applyAnonymousTenantHeaderIfAllowed(request, lookupPath, routeLoginType);
                }
                return true;
            }

            // 1. 先解析路径权限规则（DynamicPathPermissionProvider SPI 优先，未命中回退 YAML path-permissions）与路由 loginType
            PathPermissionRule matchedRule = hasTraversalRisk ? null : resolveDynamicPathRule(request, lookupPath);
            String explicitTargetLoginType = hasTraversalRisk ? null : resolveExplicitTargetLoginType(matchedRule, lookupPath);
            String routedOrDetectedLoginType = explicitTargetLoginType;
            if (routedOrDetectedLoginType == null && !hasTraversalRisk && (isSharedLoginTypePath(lookupPath) || matchedRule != null)) {
                routedOrDetectedLoginType = resolveActiveLoginTypeCandidate(resolvePrimaryLoginType());
            }
            if (routedOrDetectedLoginType != null) {
                SaTokenRouteContextHolder.set(routedOrDetectedLoginType);
            }
            String checkLoginTargetType = (routedOrDetectedLoginType != null)
                    ? routedOrDetectedLoginType
                    : resolvePrimaryLoginType();

            // 2. 执行父类注解/自定义 auth 回调
            boolean pass = super.preHandle(request, response, handler);
            if (!pass) {
                clearAllRequestContexts();
                return false;
            }

            // 3. 若未设置自定义 auth 且开启全域严格登录校验，则按解析出的目标账号体系执行 checkLogin
            String checkedLoginType = null;
            if (!this.customAuthConfigured && isCheckLoginEnabled()) {
                LoginHelper.checkLogin(checkLoginTargetType);
                checkedLoginType = checkLoginTargetType;
            }

            // 4. 校验路径权限规则（动态 SPI 或 YAML path-permissions）
            if (matchedRule != null) {
                checkMatchedRulePermission(matchedRule, routedOrDetectedLoginType, checkedLoginType);
            }

            // 5. 将当前命中账号体系的租户、用户与数据权限超管上下文同步至底座
            String syncPreferredType = routedOrDetectedLoginType != null ? routedOrDetectedLoginType : checkedLoginType;
            boolean loggedIn = syncContextIfLoggedIn(request, syncPreferredType, explicitTargetLoginType != null);
            if (!loggedIn) {
                applyAnonymousTenantHeaderIfAllowed(request, lookupPath, explicitTargetLoginType);
            }
            return true;
        } catch (Throwable ex) {
            clearAllRequestContexts();
            throw ex;
        }
    }

    /**
     * 按 {@code interceptor.login-type-routes} 解析当前请求路径对应的账号体系标识
     *
     * @param lookupPath 请求路径
     * @return 命中的 loginType；未命中时返回 null
     */
    public String resolveRouteLoginType(String lookupPath) {
        if (!hasText(lookupPath) || SaTokenPathNormalizer.containsTraversalRisk(lookupPath)
                || properties == null || properties.getInterceptor() == null) {
            return null;
        }
        Map<String, List<String>> routes = properties.getInterceptor().getLoginTypeRoutes();
        if (routes == null || routes.isEmpty()) {
            return null;
        }

        Comparator<String> comparator = pathMatcher.getPatternComparator(lookupPath);
        String bestPattern = null;
        String bestLoginType = null;

        for (Map.Entry<String, List<String>> entry : routes.entrySet()) {
            String loginType = entry.getKey();
            List<String> patterns = entry.getValue();
            if (!hasText(loginType) || patterns == null || patterns.isEmpty()) {
                continue;
            }
            String normalizedLoginType = loginType.trim();
            for (String rawPattern : patterns) {
                String pattern = SaTokenPathNormalizer.normalizePattern(rawPattern);
                if (pattern == null || !pathMatcher.match(pattern, lookupPath)) {
                    continue;
                }
                if (bestPattern == null || comparator.compare(pattern, bestPattern) < 0) {
                    bestPattern = pattern;
                    bestLoginType = normalizedLoginType;
                }
            }
        }
        return bestLoginType;
    }

    /**
     * 校验动态路径权限（基于 DynamicPathPermissionProvider SPI）
     *
     * @param request    HTTP 请求
     * @param lookupPath 请求路径
     */
    protected void checkDynamicPathPermission(HttpServletRequest request, String lookupPath) {
        PathPermissionRule matchedRule = resolveDynamicPathRule(request, lookupPath);
        if (matchedRule != null) {
            checkMatchedRulePermission(matchedRule, resolveExplicitTargetLoginType(matchedRule, lookupPath), null);
        }
    }

    private String resolveExplicitTargetLoginType(PathPermissionRule matchedRule, String lookupPath) {
        if (matchedRule != null && hasText(matchedRule.getLoginType())) {
            return matchedRule.getLoginType().trim();
        }
        return resolveRouteLoginType(lookupPath);
    }

    private PathPermissionRule resolveDynamicPathRule(HttpServletRequest request, String lookupPath) {
        String httpMethod = request != null ? request.getMethod() : null;
        if (this.customProvider != null) {
            PathPermissionRule matched = this.customProvider.matchRule(this.pathMatcher, lookupPath, httpMethod);
            if (matched != null) {
                return matched;
            }
        }
        if (this.dynamicPathPermissionProvider != null) {
            DynamicPathPermissionProvider single = null;
            try {
                single = this.dynamicPathPermissionProvider.getIfAvailable();
            } catch (Exception ignored) {
            }
            if (single != null) {
                PathPermissionRule matched = single.matchRule(this.pathMatcher, lookupPath, httpMethod);
                if (matched != null) {
                    return matched;
                }
            } else {
                for (DynamicPathPermissionProvider provider : this.dynamicPathPermissionProvider.orderedStream().toList()) {
                    if (provider == null) {
                        continue;
                    }
                    PathPermissionRule matched = provider.matchRule(this.pathMatcher, lookupPath, httpMethod);
                    if (matched != null) {
                        return matched;
                    }
                }
            }
        }
        return resolveStaticPathPermissionRule(lookupPath, httpMethod);
    }

    private PathPermissionRule resolveStaticPathPermissionRule(String lookupPath, String httpMethod) {
        if (properties == null || properties.getInterceptor() == null) {
            return null;
        }
        List<PathPermissionRule> staticRules = properties.getInterceptor().getPathPermissions();
        if (staticRules == null || staticRules.isEmpty()) {
            return null;
        }
        for (PathPermissionRule rule : staticRules) {
            if (rule != null && rule.matches(this.pathMatcher, lookupPath, httpMethod)) {
                return rule;
            }
        }
        return null;
    }

    /**
     * 判断指定路径是否命中多账号共享路径模式列表 (interceptor.shared-login-type-paths)
     *
     * @param lookupPath 请求路径
     * @return true 表示属于多账号共享路径
     */
    public boolean isSharedLoginTypePath(String lookupPath) {
        if (!hasText(lookupPath) || SaTokenPathNormalizer.containsTraversalRisk(lookupPath)
                || properties == null || properties.getInterceptor() == null) {
            return false;
        }
        List<String> sharedPaths = properties.getInterceptor().getSharedLoginTypePaths();
        if (sharedPaths == null || sharedPaths.isEmpty()) {
            return false;
        }
        for (String rawPattern : sharedPaths) {
            String pattern = SaTokenPathNormalizer.normalizePattern(rawPattern);
            if (pattern != null && pathMatcher.match(pattern, lookupPath)) {
                return true;
            }
        }
        return false;
    }

    private String resolveActiveLoginTypeCandidate(String preferredType) {
        String activeType = LoginHelper.getActiveLoginType(preferredType);
        if (hasText(activeType)) {
            return activeType.trim();
        }
        if (hasText(preferredType) && LoginHelper.isLogin(preferredType.trim())) {
            return preferredType.trim();
        }
        if (properties == null || properties.getInterceptor() == null) {
            return null;
        }
        Set<String> candidates = new LinkedHashSet<>();
        Map<String, List<String>> routes = properties.getInterceptor().getLoginTypeRoutes();
        if (routes != null) {
            for (String routeType : routes.keySet()) {
                if (hasText(routeType)) {
                    candidates.add(routeType.trim());
                }
            }
        }
        List<PathPermissionRule> staticRules = properties.getInterceptor().getPathPermissions();
        if (staticRules != null) {
            for (PathPermissionRule rule : staticRules) {
                if (rule != null && hasText(rule.getLoginType())) {
                    candidates.add(rule.getLoginType().trim());
                }
            }
        }
        for (String candidate : candidates) {
            if (LoginHelper.isLogin(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    private void checkMatchedRulePermission(
            PathPermissionRule matchedRule,
            String explicitTargetLoginType,
            String alreadyCheckedLoginType) {
        String ruleLoginType = hasText(matchedRule.getLoginType()) ? matchedRule.getLoginType().trim() : null;
        Set<String> requiredPermissions = matchedRule.getPermissions();
        boolean hasPermissions = requiredPermissions != null && !requiredPermissions.isEmpty();
        if (ruleLoginType == null && !hasPermissions) {
            return;
        }

        String targetType = explicitTargetLoginType;
        if (targetType == null) {
            String preferredType = properties != null ? properties.getPrimaryLoginType() : null;
            String activeType = resolveActiveLoginTypeCandidate(preferredType);
            targetType = hasText(activeType) ? activeType : StpUtil.TYPE;
        }
        StpLogic logic = LoginHelper.getStpLogic(targetType);

        if (!targetType.equals(alreadyCheckedLoginType)) {
            logic.checkLogin();
        }
        if (!hasPermissions) {
            return;
        }

        if (LoginHelper.isSuperAdmin(targetType)) {
            return;
        }

        String[] perms = requiredPermissions.toArray(new String[0]);
        if (matchedRule.getMode() == SaMode.AND) {
            logic.checkPermissionAnd(perms);
        } else {
            logic.checkPermissionOr(perms);
        }
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) throws Exception {
        try {
            super.afterCompletion(request, response, handler, ex);
        } finally {
            clearAllRequestContexts();
        }
    }

    private void resetDataPermissionSuperAdmin() {
        DataPermissionBridge bridge = this.dataPermissionBridge;
        if (bridge != null) {
            bridge.setSuperAdmin(false);
        }
    }

    private void clearAllRequestContexts() {
        try {
            SaTokenRouteContextHolder.clear();
        } finally {
            try {
                UserContextHolder.clear();
            } finally {
                try {
                    TenantContextHolder.clear();
                } finally {
                    DataPermissionBridge bridge = this.dataPermissionBridge;
                    if (bridge != null) {
                        bridge.clear();
                    }
                }
            }
        }
    }

    private boolean syncContextIfLoggedIn(HttpServletRequest request, String preferredLoginType, boolean strictExplicitType) {
        if (strictExplicitType && hasText(preferredLoginType)) {
            if (LoginHelper.isLogin(preferredLoginType)) {
                applyContextForLoginType(request, preferredLoginType);
                return true;
            }
            return false;
        }

        String preferredType = hasText(preferredLoginType)
                ? preferredLoginType
                : (properties != null ? properties.getPrimaryLoginType() : null);
        String activeType = resolveActiveLoginTypeCandidate(preferredType);
        if (activeType != null) {
            applyContextForLoginType(request, activeType);
            return true;
        }
        if (LoginHelper.isLogin()) {
            applyResolvedContext(request, StpUtil.TYPE, LoginHelper.getUserId(), LoginHelper.getTenantId(), LoginHelper.isSuperAdmin());
            return true;
        }
        return false;
    }

    private void applyContextForLoginType(HttpServletRequest request, String loginType) {
        applyResolvedContext(
                request,
                loginType,
                LoginHelper.getUserId(loginType),
                LoginHelper.getTenantId(loginType),
                LoginHelper.isSuperAdmin(loginType)
        );
    }

    private void applyResolvedContext(
            HttpServletRequest request,
            String loginType,
            String userId,
            String sessionTenantId,
            boolean superAdmin) {
        String effectiveTenantId = resolveEffectiveTenantIdForLoggedInUser(request, sessionTenantId, loginType, superAdmin);
        if (hasText(effectiveTenantId)) {
            TenantContextHolder.setTenantId(effectiveTenantId);
        }
        if (hasText(userId)) {
            UserContextHolder.set(userId);
        }
        syncDataPermissionSuperAdmin(superAdmin);
    }

    /**
     * 判断指定请求路径是否命中路径级匿名租户头白名单 ({@code tenant.allow-anonymous-header-paths})
     *
     * @param lookupPath 请求路径
     * @return true 表示命中白名单且不含路径遍历风险段
     */
    public boolean isAllowAnonymousHeaderPath(String lookupPath) {
        return matchesAllowAnonymousHeaderPath(null, lookupPath, resolveTenantProperties());
    }

    private void applyAnonymousTenantHeaderIfAllowed(HttpServletRequest request, String lookupPath, String routeLoginType) {
        SaTokenProperties.TenantProperties tenantProps = resolveTenantProperties();
        if (tenantProps == null) {
            return;
        }
        boolean allowed = tenantProps.isAllowAnonymousHeader()
                || matchesAllowAnonymousHeaderPath(request, lookupPath, tenantProps);
        if (!allowed) {
            return;
        }
        String headerTenantId = extractTenantHeader(request, tenantProps);
        if (headerTenantId == null) {
            return;
        }
        if (hasAnyActiveLoginSession()) {
            log.debug("检测到请求已携带有效登录会话，拒绝按匿名规则解析租户请求头: routeLoginType={}", routeLoginType);
            return;
        }
        validateTenantHeaderFormatAndSwitch(headerTenantId, null, routeLoginType, true);
        TenantContextHolder.setTenantId(headerTenantId);
    }

    private boolean matchesAllowAnonymousHeaderPath(
            HttpServletRequest request,
            String lookupPath,
            SaTokenProperties.TenantProperties tenantProps) {
        if (!hasText(lookupPath) || tenantProps == null) {
            return false;
        }
        List<String> allowedPaths = tenantProps.getAllowAnonymousHeaderPaths();
        if (allowedPaths == null || allowedPaths.isEmpty()) {
            return false;
        }
        String rawUri = request != null ? request.getRequestURI() : null;
        if (SaTokenPathNormalizer.containsTraversalRisk(rawUri)
                || SaTokenPathNormalizer.containsTraversalRisk(lookupPath)) {
            log.warn("拦截含路径遍历风险段的匿名租户头路径匹配: rawUri={}, lookupPath={}", rawUri, lookupPath);
            return false;
        }
        for (String rawPattern : allowedPaths) {
            String pattern = SaTokenPathNormalizer.normalizePattern(rawPattern);
            if (pattern != null && (pattern.equals(lookupPath) || pathMatcher.match(pattern, lookupPath))) {
                return true;
            }
        }
        return false;
    }

    private boolean hasAnyActiveLoginSession() {
        return resolveActiveLoginTypeCandidate(resolvePrimaryLoginType()) != null || LoginHelper.isLogin();
    }

    private String resolveEffectiveTenantIdForLoggedInUser(
            HttpServletRequest request,
            String sessionTenantId,
            String loginType,
            boolean superAdmin) {
        if (!superAdmin) {
            return sessionTenantId;
        }
        SaTokenProperties.TenantProperties tenantProps = resolveTenantProperties();
        if (tenantProps == null || !tenantProps.isAllowSuperAdminSwitch()) {
            return sessionTenantId;
        }
        if (!isPlatformTenantAllowed(tenantProps, sessionTenantId)) {
            return sessionTenantId;
        }
        String headerTenantId = extractTenantHeader(request, tenantProps);
        if (headerTenantId == null) {
            return sessionTenantId;
        }
        validateTenantHeaderFormatAndSwitch(headerTenantId, sessionTenantId, loginType, false);
        return headerTenantId;
    }

    private SaTokenProperties.TenantProperties resolveTenantProperties() {
        return properties != null ? properties.getTenant() : null;
    }

    private String extractTenantHeader(HttpServletRequest request, SaTokenProperties.TenantProperties tenantProps) {
        if (request == null || tenantProps == null || !hasText(tenantProps.getHeaderName())) {
            return null;
        }
        String raw = request.getHeader(tenantProps.getHeaderName().trim());
        if (!hasText(raw)) {
            return null;
        }
        return raw.trim();
    }

    private boolean isPlatformTenantAllowed(SaTokenProperties.TenantProperties tenantProps, String sessionTenantId) {
        List<String> platformTenantIds = tenantProps.getPlatformTenantIds();
        if (platformTenantIds == null || platformTenantIds.isEmpty()) {
            return true;
        }
        boolean hasConfiguredPlatformTenant = false;
        String normalizedSessionTenant = hasText(sessionTenantId) ? sessionTenantId.trim() : null;
        for (String candidate : platformTenantIds) {
            if (!hasText(candidate)) {
                continue;
            }
            hasConfiguredPlatformTenant = true;
            if (normalizedSessionTenant != null && candidate.trim().equals(normalizedSessionTenant)) {
                return true;
            }
        }
        return !hasConfiguredPlatformTenant;
    }

    private void validateTenantHeaderFormatAndSwitch(
            String targetTenantId,
            String currentTenantId,
            String loginType,
            boolean anonymous) {
        if (!isValidTenantIdFormat(targetTenantId)) {
            log.warn("拦截非法格式的租户请求头: targetTenantId={}, loginType={}, anonymous={}",
                    targetTenantId, loginType, anonymous);
            throw new BusinessException(CommonResultCode.BAD_REQUEST, "非法租户标识格式");
        }
        TenantHeaderSwitchValidator validator = this.tenantHeaderSwitchValidator;
        if (validator != null && !validator.validate(targetTenantId, currentTenantId, loginType, anonymous)) {
            log.warn("租户请求头未通过切换校验 SPI: targetTenantId={}, currentTenantId={}, loginType={}, anonymous={}",
                    targetTenantId, currentTenantId, loginType, anonymous);
            throw new BusinessException(CommonResultCode.FORBIDDEN, "无权切换或访问目标租户");
        }
    }

    private static boolean isValidTenantIdFormat(String tenantId) {
        if (!hasText(tenantId)) {
            return false;
        }
        if (tenantId.contains("..") || tenantId.endsWith(".")) {
            return false;
        }
        return TENANT_ID_PATTERN.matcher(tenantId).matches();
    }

    private void syncDataPermissionSuperAdmin(boolean superAdmin) {
        DataPermissionBridge bridge = this.dataPermissionBridge;
        if (bridge != null) {
            bridge.setSuperAdmin(superAdmin);
        }
    }

    private boolean isCheckLoginEnabled() {
        return properties != null
                && properties.getInterceptor() != null
                && properties.getInterceptor().isCheckLogin();
    }

    private String resolvePrimaryLoginType() {
        if (properties != null && hasText(properties.getPrimaryLoginType())) {
            return properties.getPrimaryLoginType().trim();
        }
        return StpUtil.TYPE;
    }

    private static boolean hasText(String text) {
        return text != null && !text.isBlank();
    }

    /**
     * 安全提取请求路径，防御 mock 或特殊容器环境下的 NPE 异常
     *
     * @param request HTTP 请求
     * @return 路径字符串
     */
    protected String getRequestPath(HttpServletRequest request) {
        return SaTokenPathNormalizer.resolveLookupPath(request);
    }
}
