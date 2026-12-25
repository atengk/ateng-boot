package io.github.atengk.boot.web.xss;

import io.github.atengk.boot.web.properties.WebProperties;
import io.github.atengk.boot.web.util.ServletUtil;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.WebUtils;

import java.io.IOException;
import java.util.Collection;
import java.util.Collections;
import java.util.Set;
import java.util.TreeSet;

/**
 * XSS 跨站脚本安全清洗过滤器
 * 拦截入站 HTTP 请求，匹配白名单后使用 {@link XssHttpServletRequestWrapper} 包装请求以无害化清洗 Query 与 Form 表单参数
 *
 * @author Ateng
 * @since 2026-10-27
 */
public class XssFilter extends OncePerRequestFilter implements Ordered {

    /**
     * 请求上下文属性标记：指示当前请求命中了 XSS 排除白名单，后续反序列化器应跳过清洗
     */
    public static final String XSS_SKIP_ATTRIBUTE = XssFilter.class.getName() + ".SKIP";

    /**
     * 过滤器执行优先级：置于 ETag(+70) 之后，保证进入业务逻辑前完成请求包装
     */
    public static final int ORDER = Ordered.HIGHEST_PRECEDENCE + 80;

    private final WebProperties.XssProperties properties;
    private final XssCleaner cleaner;
    private final Set<String> extraExcludeHeaders;

    public XssFilter(WebProperties.XssProperties properties, XssCleaner cleaner) {
        this(properties, cleaner, Collections.emptyList());
    }

    /**
     * 构造 XSS 清洗过滤器并附加框架自动推导的额外豁免请求头（如启用签名校验的动态签名请求头），不修改原 {@link WebProperties.XssProperties}
     *
     * @param properties          XSS 配置属性
     * @param cleaner             XSS 清洗器
     * @param extraExcludeHeaders 额外需要跳过清洗的请求头名称集合
     */
    public XssFilter(WebProperties.XssProperties properties,
                     XssCleaner cleaner,
                     Collection<String> extraExcludeHeaders) {
        this.properties = properties != null ? properties : new WebProperties.XssProperties();
        this.cleaner = cleaner != null ? cleaner : new XssCleaner(this.properties.getMode());
        if (extraExcludeHeaders == null || extraExcludeHeaders.isEmpty()) {
            this.extraExcludeHeaders = Collections.emptySet();
        } else {
            Set<String> extra = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            for (String header : extraExcludeHeaders) {
                if (StringUtils.hasText(header)) {
                    extra.add(header.trim());
                }
            }
            this.extraExcludeHeaders = Collections.unmodifiableSet(extra);
        }
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        if (isExcluded(request)) {
            // 标记当前请求为豁免状态，通知下游 Jackson 反序列化器跳过清洗
            request.setAttribute(XSS_SKIP_ATTRIBUTE, Boolean.TRUE);
            filterChain.doFilter(request, response);
            return;
        }

        // 防御嵌套/转发场景下被二次包装导致双重转义
        if (WebUtils.getNativeRequest(request, XssHttpServletRequestWrapper.class) != null) {
            filterChain.doFilter(request, response);
            return;
        }

        XssHttpServletRequestWrapper wrappedRequest =
                new XssHttpServletRequestWrapper(request, cleaner, properties, extraExcludeHeaders);
        filterChain.doFilter(wrappedRequest, response);
    }

    private boolean isExcluded(HttpServletRequest request) {
        return ServletUtil.matchesAnyPath(request, properties.getExcludeUrls());
    }

    @Override
    public int getOrder() {
        return ORDER;
    }

    public WebProperties.XssProperties getProperties() {
        return properties;
    }

    public XssCleaner getCleaner() {
        return cleaner;
    }
}
