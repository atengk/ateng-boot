package io.github.atengk.boot.satoken.processor;

import cn.dev33.satoken.annotation.SaCheckDisable;
import cn.dev33.satoken.annotation.SaCheckLogin;
import cn.dev33.satoken.annotation.SaCheckOr;
import cn.dev33.satoken.annotation.SaCheckPermission;
import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaCheckSafe;
import cn.dev33.satoken.annotation.SaIgnore;
import io.github.atengk.boot.satoken.annotation.Anonymous;
import io.github.atengk.boot.satoken.interceptor.AtengSaTokenInterceptor;
import io.github.atengk.boot.satoken.model.AnonymousRule;
import io.github.atengk.boot.satoken.properties.SaTokenProperties;
import io.github.atengk.boot.satoken.spi.SaTokenWhitelistProvider;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationListener;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Sa-Token 匿名公开访问与动态白名单自动汇聚处理器
 * <p>
 * 在应用启动就绪阶段自动通过 {@link RequestMappingHandlerMapping} 扫描标注 {@link Anonymous} 与原生 {@link SaIgnore}
 * 的 Controller 类与方法，采用括号深度状态机将复杂路径变量（含嵌套花括号正则如 {@code {id:[0-9]{1,10}}} 及 {@code {*path}}）
 * 标准化转译为 AntPath 通配符，提取 HTTP Method 约束生成 {@link AnonymousRule} 注入 {@link AtengSaTokenInterceptor}，
 * 根治同路径跨 HTTP Method 越权绕过；同时保留静态 YAML 与 {@link SaTokenWhitelistProvider} SPI 全方法白名单向后兼容。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-20
 */
@Slf4j
@RequiredArgsConstructor
public class AnonymousUrlProcessor implements SmartInitializingSingleton, ApplicationListener<ApplicationReadyEvent> {

    private final ApplicationContext applicationContext;
    private final SaTokenProperties properties;
    private final AtengSaTokenInterceptor saTokenInterceptor;
    private final ObjectProvider<SaTokenWhitelistProvider> whitelistProviders;
    private final ReentrantLock processLock = new ReentrantLock();
    private volatile int lastScannedMappingSignature = -1;

    @Override
    public void afterSingletonsInstantiated() {
        processIfChanged();
    }

    @Override
    public void onApplicationEvent(ApplicationReadyEvent event) {
        processIfChanged();
    }

    private void processIfChanged() {
        int signature = computeHandlerMappingSignature();
        if (signature >= 0 && signature == lastScannedMappingSignature) {
            return;
        }
        process();
    }

    /**
     * 执行白名单汇聚与注入逻辑（允许外部手动刷新调用）
     */
    public void process() {
        if (saTokenInterceptor == null) {
            log.debug("AtengSaTokenInterceptor 未初始化，跳过动态白名单汇聚");
            return;
        }
        processLock.lock();
        try {
            Set<String> mergedStaticAndSpiWhitelist = new LinkedHashSet<>();

            // 1. 汇聚 YAML 静态白名单（保持全方法向后兼容）
            if (properties != null) {
                if (properties.getWhiteList() != null) {
                    mergedStaticAndSpiWhitelist.addAll(properties.getWhiteList());
                }
                if (properties.getInterceptor() != null && properties.getInterceptor().getExcludes() != null) {
                    mergedStaticAndSpiWhitelist.addAll(properties.getInterceptor().getExcludes());
                }
            }

            // 2. 汇聚 SaTokenWhitelistProvider SPI 动态白名单（保持全方法向后兼容）
            if (whitelistProviders != null) {
                for (SaTokenWhitelistProvider provider : whitelistProviders) {
                    if (provider != null) {
                        try {
                            Set<String> customList = provider.getWhitelist();
                            if (customList != null && !customList.isEmpty()) {
                                mergedStaticAndSpiWhitelist.addAll(customList);
                                log.info("Sa-Token 汇聚 SPI 扩展白名单 [{}]: {}", provider.getClass().getSimpleName(), customList);
                            }
                        } catch (Exception e) {
                            log.error("Sa-Token 执行动态白名单 Provider [{}] 异常: ", provider.getClass().getName(), e);
                        }
                    }
                }
            }

            // 3. 扫描 @Anonymous 与 @SaIgnore 声明式注解接口（精确保留 HTTP Method 约束）
            List<AnonymousRule> anonymousRules = scanAnonymousRules();
            if (!anonymousRules.isEmpty()) {
                log.info("Sa-Token 扫描到 @Anonymous/@SaIgnore 声明式免鉴权规则 ({} 条): {}", anonymousRules.size(), anonymousRules);
            }

            // 4. 分轨注入拦截器：静态/SPI 走全方法 whitelist，注解走 Method 感知 anonymousRules
            saTokenInterceptor.setWhitelist(mergedStaticAndSpiWhitelist);
            saTokenInterceptor.setAnonymousRules(anonymousRules);
            lastScannedMappingSignature = computeHandlerMappingSignature();
            log.info("Sa-Token 全域路由白名单汇聚完成，静态/SPI 规则数: {}，注解 Method 感知规则数: {}",
                    mergedStaticAndSpiWhitelist.size(), anonymousRules.size());
        } finally {
            if (processLock.isHeldByCurrentThread()) {
                processLock.unlock();
            }
        }
    }

    /**
     * 扫描 Spring MVC 中所有标有 {@link Anonymous} 或 {@link SaIgnore} 的 Controller 与方法映射路径（向后兼容纯路径视图）
     *
     * @return 转译为 AntPath 格式的路径集合
     */
    public Set<String> scanAnonymousUrls() {
        Set<String> urls = new LinkedHashSet<>();
        for (AnonymousRule rule : scanAnonymousRules()) {
            if (rule != null && !rule.pattern().isEmpty()) {
                urls.add(rule.pattern());
            }
        }
        return urls;
    }

    /**
     * 扫描 Spring MVC 中所有标有 {@link Anonymous} 或 {@link SaIgnore} 的映射并生成 HTTP Method 感知规则
     * <p>
     * 注解生效优先级：方法级 {@code @Anonymous}（含 {@code @Anonymous(false)} 显式反向收敛）
     * > 方法级 {@code @SaIgnore} > 类级 {@code @Anonymous} > 类级 {@code @SaIgnore}。
     * 同一路径存在多个注解端点时自动按路径聚合允许的 HTTP Method 集合；任一端点未限定方法则合并为全方法放行。
     * </p>
     *
     * @return 去重合并后的 HTTP Method 感知匿名白名单规则列表
     */
    public List<AnonymousRule> scanAnonymousRules() {
        if (applicationContext == null) {
            return List.of();
        }
        Map<String, RequestMappingHandlerMapping> handlerMappings =
                applicationContext.getBeansOfType(RequestMappingHandlerMapping.class);
        if (handlerMappings.isEmpty()) {
            return List.of();
        }

        // key=antPath, value=null 表示任意方法，非空 Set 表示限定方法集合
        Map<String, Set<String>> pathMethodMap = new LinkedHashMap<>();
        for (RequestMappingHandlerMapping handlerMapping : handlerMappings.values()) {
            if (handlerMapping == null) {
                continue;
            }
            Map<RequestMappingInfo, HandlerMethod> handlerMethods = handlerMapping.getHandlerMethods();
            if (handlerMethods == null || handlerMethods.isEmpty()) {
                continue;
            }
            for (Map.Entry<RequestMappingInfo, HandlerMethod> entry : handlerMethods.entrySet()) {
                RequestMappingInfo mappingInfo = entry.getKey();
                HandlerMethod handlerMethod = entry.getValue();
                if (mappingInfo == null || handlerMethod == null) {
                    continue;
                }
                if (!isEndpointAnonymous(handlerMethod)) {
                    continue;
                }
                Set<String> patterns = mappingInfo.getPatternValues();
                if (patterns == null || patterns.isEmpty()) {
                    continue;
                }
                Set<String> declaredMethods = extractHttpMethods(mappingInfo);
                for (String pattern : patterns) {
                    String antPath = convertToAntPath(pattern);
                    if (antPath.isBlank()) {
                        continue;
                    }
                    mergePathMethods(pathMethodMap, antPath, declaredMethods);
                }
            }
        }

        if (pathMethodMap.isEmpty()) {
            return List.of();
        }
        List<AnonymousRule> rules = new ArrayList<>(pathMethodMap.size());
        for (Map.Entry<String, Set<String>> entry : pathMethodMap.entrySet()) {
            Set<String> methods = entry.getValue();
            rules.add(methods == null
                    ? AnonymousRule.anyMethod(entry.getKey())
                    : AnonymousRule.of(entry.getKey(), methods));
        }
        return List.copyOf(rules);
    }

    private static boolean isEndpointAnonymous(HandlerMethod handlerMethod) {
        Class<?> beanType = handlerMethod.getBeanType();
        Method method = handlerMethod.getMethod();

        Anonymous methodAnno = AnnotatedElementUtils.findMergedAnnotation(method, Anonymous.class);
        if (methodAnno != null) {
            return methodAnno.value();
        }
        if (AnnotatedElementUtils.findMergedAnnotation(method, SaIgnore.class) != null) {
            return true;
        }
        // 与 SaTokenAnnotationAutoRouteRegistrar 严格对齐：方法显式标注 @SaCheck* 时按 Fail-Closed 覆盖类级 @Anonymous/@SaIgnore
        if (hasExplicitSaCheckAnnotation(method)) {
            return false;
        }
        Anonymous classAnno = AnnotatedElementUtils.findMergedAnnotation(beanType, Anonymous.class);
        if (classAnno != null) {
            return classAnno.value();
        }
        return AnnotatedElementUtils.findMergedAnnotation(beanType, SaIgnore.class) != null;
    }

    private static boolean hasExplicitSaCheckAnnotation(Method method) {
        return AnnotatedElementUtils.findMergedAnnotation(method, SaCheckLogin.class) != null
                || AnnotatedElementUtils.findMergedAnnotation(method, SaCheckRole.class) != null
                || AnnotatedElementUtils.findMergedAnnotation(method, SaCheckPermission.class) != null
                || AnnotatedElementUtils.findMergedAnnotation(method, SaCheckSafe.class) != null
                || AnnotatedElementUtils.findMergedAnnotation(method, SaCheckDisable.class) != null
                || AnnotatedElementUtils.findMergedAnnotation(method, SaCheckOr.class) != null;
    }

    private static Set<String> extractHttpMethods(RequestMappingInfo mappingInfo) {
        Set<RequestMethod> requestMethods = mappingInfo.getMethodsCondition().getMethods();
        if (requestMethods == null || requestMethods.isEmpty()) {
            return Set.of();
        }
        Set<String> methods = new LinkedHashSet<>(requestMethods.size());
        for (RequestMethod rm : requestMethods) {
            if (rm != null) {
                methods.add(rm.name());
            }
        }
        return methods;
    }

    private static void mergePathMethods(Map<String, Set<String>> map, String antPath, Set<String> methods) {
        if (!map.containsKey(antPath)) {
            map.put(antPath, methods.isEmpty() ? null : new LinkedHashSet<>(methods));
            return;
        }
        Set<String> existing = map.get(antPath);
        if (existing == null) {
            // 已存在全方法放行规则
            return;
        }
        if (methods.isEmpty()) {
            map.put(antPath, null);
        } else {
            existing.addAll(methods);
        }
    }

    private int computeHandlerMappingSignature() {
        if (applicationContext == null) {
            return -1;
        }
        try {
            Map<String, RequestMappingHandlerMapping> mappings =
                    applicationContext.getBeansOfType(RequestMappingHandlerMapping.class);
            int count = 0;
            for (RequestMappingHandlerMapping mapping : mappings.values()) {
                if (mapping != null && mapping.getHandlerMethods() != null) {
                    count = count * 31 + mapping.getHandlerMethods().size();
                }
            }
            return count;
        } catch (Exception ex) {
            return -1;
        }
    }

    /**
     * 将 Spring MVC 路径模式转译为 AntPath 通配符（括号深度状态机，完整支持嵌套正则量词如 {@code {id:[0-9]{1,10}}}）
     * 例如：
     * <ul>
     *     <li>{@code /users/{userId}} -&gt; {@code /users/*}</li>
     *     <li>{@code /users/{id:[0-9]{1,10}}} -&gt; {@code /users/*}</li>
     *     <li>{@code /files/{*path}} -&gt; {@code /files/**}</li>
     * </ul>
     *
     * @param pattern 原始模式
     * @return AntPath 模式
     */
    public static String convertToAntPath(String pattern) {
        if (pattern == null || pattern.isBlank()) {
            return "";
        }
        String trimmed = pattern.trim();
        String source = trimmed.startsWith("/") ? trimmed : "/" + trimmed;
        StringBuilder sb = new StringBuilder(source.length());
        int len = source.length();
        int i = 0;
        while (i < len) {
            char c = source.charAt(i);
            if (c == '{') {
                int depth = 1;
                boolean greedy = (i + 1 < len && source.charAt(i + 1) == '*');
                int j = i + 1;
                while (j < len && depth > 0) {
                    char inner = source.charAt(j);
                    if (inner == '{') {
                        depth++;
                    } else if (inner == '}') {
                        depth--;
                    }
                    j++;
                }
                if (depth == 0) {
                    sb.append(greedy ? "**" : "*");
                    i = j;
                    continue;
                }
            }
            sb.append(c);
            i++;
        }
        return sb.toString();
    }
}
