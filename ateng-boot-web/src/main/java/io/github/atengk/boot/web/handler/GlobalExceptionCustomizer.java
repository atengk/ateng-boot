package io.github.atengk.boot.web.handler;

import io.github.atengk.boot.core.model.Result;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;

/**
 * 全局异常转译扩展点 SPI
 * 允许业务微服务在标准 {@link GlobalExceptionHandler} 默认规则执行前，前置自适应转译特定领域异常
 *
 * @author Ateng
 * @since 2026-10-27
 */
@FunctionalInterface
public interface GlobalExceptionCustomizer extends Ordered {

    /**
     * 尝试将异常转译为自定义统一 Result 契约
     * 若返回 null，表示当前转译器不处理该异常，交由责任链下游或默认处理器继续处理
     *
     * @param throwable 待处理的异常对象
     * @return 自定义 Result 响应结构；返回 null 表示跳过当前定制器
     */
    Result<?> customize(Throwable throwable);

    /**
     * 感知 HTTP 请求与响应上下文的异常转译重载（默认委托 {@link #customize(Throwable)} 保持 100% 向后兼容）
     * 允许定制器按请求路径、Header 或自定义响应头实施差异化错误转译
     *
     * @param throwable 待处理的异常对象
     * @param request   当前 HTTP 请求对象（可能为 null）
     * @param response  当前 HTTP 响应对象（可能为 null）
     * @return 自定义 Result 响应结构；返回 null 表示跳过当前定制器
     */
    default Result<?> customize(Throwable throwable, HttpServletRequest request, HttpServletResponse response) {
        return customize(throwable);
    }

    @Override
    default int getOrder() {
        return 0;
    }
}
