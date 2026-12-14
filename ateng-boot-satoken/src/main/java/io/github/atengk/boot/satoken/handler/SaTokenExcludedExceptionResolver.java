package io.github.atengk.boot.satoken.handler;

import cn.dev33.satoken.exception.SaTokenException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.aop.support.AopUtils;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.HttpStatusCode;
import org.springframework.ui.ModelMap;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.method.ControllerAdviceBean;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.method.annotation.ExceptionHandlerMethodResolver;
import org.springframework.web.method.support.ModelAndViewContainer;
import org.springframework.web.servlet.FlashMap;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.View;
import org.springframework.web.servlet.mvc.method.annotation.ExceptionHandlerExceptionResolver;
import org.springframework.web.servlet.mvc.method.annotation.ServletInvocableHandlerMethod;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.web.servlet.support.RequestContextUtils;
import org.springframework.web.util.DisconnectedClientHelper;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 协议路径豁免 Sa-Token 异常二次分派解析器
 * <p>
 * Spring MVC {@link ExceptionHandlerExceptionResolver} 在高优先级 {@code @RestControllerAdvice}
 * （如 {@link SaTokenExceptionHandler}）重抛异常后会直接中止解析器内部继续匹配更低优先级的切面。
 * 本解析器紧跟主 {@code ExceptionHandlerExceptionResolver} 之后挂载：当请求命中协议路径豁免规则且异常为
 * {@link SaTokenException} 时，跳过 {@code SaTokenExceptionHandler} 与无作用域的全局兜底切面，
 * 将异常精准委派给协议专属的 {@code @RestControllerAdvice}（输出标准 HTTP 400/401 JSON）；
 * 若不存在适配的协议切面，则返回 {@code null} 交由下游 {@link HandlerExceptionResolver} 或容器处理。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Slf4j
public class SaTokenExcludedExceptionResolver implements HandlerExceptionResolver {

    private static final int MAX_CAUSE_CHAIN_DEPTH = 32;
    private static final DisconnectedClientHelper DISCONNECTED_CLIENT_HELPER =
            new DisconnectedClientHelper(SaTokenExcludedExceptionResolver.class.getName());

    private final SaTokenExceptionHandler saTokenExceptionHandler;
    private final ExceptionHandlerExceptionResolver primaryResolver;

    public SaTokenExcludedExceptionResolver(
            SaTokenExceptionHandler saTokenExceptionHandler,
            ExceptionHandlerExceptionResolver primaryResolver) {
        this.saTokenExceptionHandler = saTokenExceptionHandler;
        this.primaryResolver = primaryResolver;
    }

    /**
     * 在主 {@link ExceptionHandlerExceptionResolver} 之后幂等注册协议路径异常二次分派解析器
     *
     * @param resolvers               Spring MVC 异常解析器列表
     * @param saTokenExceptionHandler Sa-Token 异常处理器实例
     */
    public static void registerAfterPrimaryResolver(
            List<HandlerExceptionResolver> resolvers,
            SaTokenExceptionHandler saTokenExceptionHandler) {
        if (resolvers == null || resolvers.isEmpty() || saTokenExceptionHandler == null) {
            return;
        }
        for (HandlerExceptionResolver resolver : resolvers) {
            if (resolver instanceof SaTokenExcludedExceptionResolver) {
                return;
            }
        }
        for (int i = 0; i < resolvers.size(); i++) {
            if (resolvers.get(i) instanceof ExceptionHandlerExceptionResolver primary) {
                resolvers.add(i + 1, new SaTokenExcludedExceptionResolver(saTokenExceptionHandler, primary));
                return;
            }
        }
    }

    @Override
    public ModelAndView resolveException(
            HttpServletRequest request,
            HttpServletResponse response,
            Object handler,
            Exception ex) {
        if (!(ex instanceof SaTokenException)
                || saTokenExceptionHandler == null
                || primaryResolver == null
                || !saTokenExceptionHandler.shouldExclude(request, ex)) {
            return null;
        }

        HandlerMethod handlerMethod = handler instanceof HandlerMethod hm ? hm : null;
        Class<?> handlerType = resolveHandlerBeanType(handlerMethod);
        ServletInvocableHandlerMethod exceptionHandlerMethod =
                findExcludedProtocolHandlerMethod(handlerMethod, handlerType, ex);
        if (exceptionHandlerMethod == null) {
            return null;
        }

        if (primaryResolver.getArgumentResolvers() != null) {
            exceptionHandlerMethod.setHandlerMethodArgumentResolvers(primaryResolver.getArgumentResolvers());
        }
        if (primaryResolver.getReturnValueHandlers() != null) {
            exceptionHandlerMethod.setHandlerMethodReturnValueHandlers(primaryResolver.getReturnValueHandlers());
        }

        ServletWebRequest webRequest = new ServletWebRequest(request, response);
        ModelAndViewContainer mavContainer = new ModelAndViewContainer();
        List<Throwable> exceptions = collectCauseChain(ex);
        Object[] providedArgs = buildProvidedArgs(exceptions, handlerMethod);

        try {
            exceptionHandlerMethod.invokeAndHandle(webRequest, mavContainer, providedArgs);
        } catch (Throwable invocationEx) {
            if (DISCONNECTED_CLIENT_HELPER.checkAndLogClientDisconnectedException(invocationEx)) {
                return new ModelAndView();
            }
            if (!exceptions.contains(invocationEx)) {
                log.warn("执行协议豁免异常处理器 [{}] 失败: ", exceptionHandlerMethod, invocationEx);
            }
            return null;
        }

        if (mavContainer.isRequestHandled()) {
            return new ModelAndView();
        }
        return buildModelAndView(request, mavContainer);
    }

    private ServletInvocableHandlerMethod findExcludedProtocolHandlerMethod(
            HandlerMethod handlerMethod,
            Class<?> handlerType,
            Exception ex) {
        Map<ControllerAdviceBean, ExceptionHandlerMethodResolver> adviceCache =
                primaryResolver.getExceptionHandlerAdviceCache();
        if (adviceCache == null || adviceCache.isEmpty()) {
            return null;
        }
        for (Map.Entry<ControllerAdviceBean, ExceptionHandlerMethodResolver> entry : adviceCache.entrySet()) {
            ControllerAdviceBean advice = entry.getKey();
            if (advice == null) {
                continue;
            }
            Class<?> adviceBeanType = advice.getBeanType();
            if (adviceBeanType != null && SaTokenExceptionHandler.class.isAssignableFrom(adviceBeanType)) {
                continue;
            }
            if (!advice.isApplicableToBeanType(handlerType)) {
                continue;
            }
            ExceptionHandlerMethodResolver resolver = entry.getValue();
            if (resolver == null) {
                continue;
            }
            Method method = resolver.resolveMethod(ex);
            if (method == null) {
                continue;
            }
            Object adviceBean = advice.resolveBean();
            if (adviceBean instanceof SaTokenExceptionHandler) {
                continue;
            }
            if (!isProtocolOrSaTokenSpecificHandler(advice, method)) {
                continue;
            }
            return new ServletInvocableHandlerMethod(adviceBean, method, primaryResolver.getApplicationContext());
        }
        return null;
    }

    private static boolean isProtocolOrSaTokenSpecificHandler(ControllerAdviceBean advice, Method method) {
        ExceptionHandler annotation = AnnotatedElementUtils.findMergedAnnotation(method, ExceptionHandler.class);
        if (annotation != null && annotation.value().length > 0) {
            for (Class<? extends Throwable> handledType : annotation.value()) {
                if (SaTokenException.class.isAssignableFrom(handledType)) {
                    return true;
                }
            }
            return !advice.isApplicableToBeanType(Object.class);
        }
        for (Class<?> paramType : method.getParameterTypes()) {
            if (SaTokenException.class.isAssignableFrom(paramType)) {
                return true;
            }
        }
        return !advice.isApplicableToBeanType(Object.class);
    }

    private static Class<?> resolveHandlerBeanType(HandlerMethod handlerMethod) {
        if (handlerMethod == null) {
            return null;
        }
        Class<?> handlerType = handlerMethod.getBeanType();
        if (handlerType != null && Proxy.isProxyClass(handlerType)) {
            return AopUtils.getTargetClass(handlerMethod.getBean());
        }
        return handlerType;
    }

    private static List<Throwable> collectCauseChain(Throwable ex) {
        List<Throwable> exceptions = new ArrayList<>();
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Throwable current = ex;
        int depth = 0;
        while (current != null && visited.add(current) && depth < MAX_CAUSE_CHAIN_DEPTH) {
            exceptions.add(current);
            Throwable cause = current.getCause();
            current = (cause != current) ? cause : null;
            depth++;
        }
        return exceptions;
    }

    private static Object[] buildProvidedArgs(List<Throwable> exceptions, HandlerMethod handlerMethod) {
        Object[] providedArgs = new Object[exceptions.size() + 1];
        for (int i = 0; i < exceptions.size(); i++) {
            providedArgs[i] = exceptions.get(i);
        }
        providedArgs[exceptions.size()] = handlerMethod;
        return providedArgs;
    }

    private static ModelAndView buildModelAndView(HttpServletRequest request, ModelAndViewContainer mavContainer) {
        ModelMap model = mavContainer.getModel();
        HttpStatusCode status = mavContainer.getStatus();
        ModelAndView mav = new ModelAndView(mavContainer.getViewName(), model, status);
        mav.setViewName(mavContainer.getViewName());
        if (!mavContainer.isViewReference()) {
            mav.setView((View) mavContainer.getView());
        }
        if (model instanceof RedirectAttributes redirectAttributes) {
            FlashMap outputFlashMap = RequestContextUtils.getOutputFlashMap(request);
            if (outputFlashMap != null) {
                outputFlashMap.putAll(redirectAttributes.getFlashAttributes());
            }
        }
        return mav;
    }
}
