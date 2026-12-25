package io.github.atengk.boot.sample.web.controller;

import io.github.atengk.boot.core.model.Result;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 等保三级安全响应头、ETag 协商缓存与动态 CORS 跨域场景控制器
 * 覆盖安全响应头防覆盖保护、ShallowEtagHeaderFilter 304 协商缓存及动态 CORS 来源反射
 *
 * @author Ateng
 * @since 2026-12-25
 */
@RestController
@RequestMapping("/sample/web/security")
public class WebSecurityHeadersAndCorsController {

    /**
     * 业务自定义响应头演示端点，验证 SecurityHeadersFilter 的 containsHeader 防覆盖保护机制
     *
     * @param response HTTP 响应
     * @return 业务响应载荷
     */
    @GetMapping("/headers/custom")
    public Result<String> getCustomSecurityHeaders(HttpServletResponse response) {
        response.setHeader("X-Frame-Options", "DENY");
        return Result.success("自定义安全响应头已设置");
    }

    /**
     * 静态字典与配置演示端点，用于配合 ShallowEtagHeaderFilter 验证 ETag 协商缓存与 304 Not Modified
     *
     * @return 静态配置载荷
     */
    @GetMapping("/etag/dict")
    public Result<Map<String, String>> getCachedDict() {
        Result<Map<String, String>> result = Result.success(
                Map.of("status", "ACTIVE", "locale", "zh_CN", "app", "ateng-boot-sample-web")
        );
        result.setTimestamp(1700000000000L);
        return result;
    }

    /**
     * 动态跨域调用体验端点，配合 CorsFilter 与 DynamicCorsConfigurationSource 验证跨域凭证反射
     *
     * @return 跨域响应载荷
     */
    @GetMapping("/cors/ping")
    public Result<String> testCorsPing() {
        return Result.success("CORS 动态跨域凭证校验成功");
    }
}
