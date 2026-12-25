package io.github.atengk.boot.web.util;

import io.github.atengk.boot.core.util.FileUtil;
import io.github.atengk.boot.core.util.JsonUtil;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.util.AntPathMatcher;
import org.springframework.util.PathMatcher;
import org.springframework.util.StringUtils;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.servlet.HandlerMapping;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.List;
import java.util.Locale;

/**
 * Servlet 上下文与请求响应静态操作工具门面
 * 基于 Spring {@link RequestContextHolder} 安全获取当前请求与响应，提供防绕过路径规范化匹配、
 * 媒体协商直写 JSON 以及复用 Core {@link FileUtil} 清洗的 RFC 6266/5987 流式下载与在线预览能力
 *
 * @author Ateng
 * @since 2026-10-16
 */
public final class ServletUtil {

    public static final String HEADER_ACCEPT = "Accept";
    public static final String HEADER_CONTENT_TYPE = "Content-Type";
    public static final String HEADER_CONTENT_DISPOSITION = "Content-Disposition";
    public static final String HEADER_USER_AGENT = "User-Agent";
    public static final String HEADER_X_REQUESTED_WITH = "X-Requested-With";
    public static final String XML_HTTP_REQUEST = "XMLHttpRequest";

    private static final PathMatcher PATH_MATCHER = new AntPathMatcher();

    private ServletUtil() {
    }

    /**
     * 获取当前线程绑定的 HttpServletRequest 对象
     *
     * @return 当前请求对象；若非 Web 请求上下文则返回 null
     */
    public static HttpServletRequest getRequest() {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (attributes instanceof ServletRequestAttributes servletAttributes) {
            return servletAttributes.getRequest();
        }
        return null;
    }

    /**
     * 获取当前线程绑定的 HttpServletResponse 对象
     *
     * @return 当前响应对象；若非 Web 请求上下文则返回 null
     */
    public static HttpServletResponse getResponse() {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (attributes instanceof ServletRequestAttributes servletAttributes) {
            return servletAttributes.getResponse();
        }
        return null;
    }

    /**
     * 获取指定请求头参数值（当前请求上下文）
     *
     * @param name 请求头名称
     * @return 请求头值；无对应值或无请求上下文时返回 null
     */
    public static String getHeader(String name) {
        return getHeader(getRequest(), name);
    }

    /**
     * 获取指定请求头参数值
     *
     * @param request HTTP 请求对象
     * @param name    请求头名称
     * @return 请求头值；无对应值或请求为 null 时返回 null
     */
    public static String getHeader(HttpServletRequest request, String name) {
        if (request == null || name == null) {
            return null;
        }
        return request.getHeader(name);
    }

    /**
     * 获取当前 HTTP 请求上下文中的 User-Agent 请求头
     *
     * @return User-Agent 请求头值；无对应值或无请求上下文时返回 null
     */
    public static String getUserAgent() {
        return getUserAgent(getRequest());
    }

    /**
     * 获取指定 HTTP 请求中的 User-Agent 请求头
     *
     * @param request HTTP 请求对象
     * @return User-Agent 请求头值；无对应值或请求为 null 时返回 null
     */
    public static String getUserAgent(HttpServletRequest request) {
        return getHeader(request, HEADER_USER_AGENT);
    }

    /**
     * 获取指定名称的 Cookie 值（当前请求上下文，遵循 RFC 6265 精确区分大小写）
     *
     * @param name Cookie 名称
     * @return Cookie 值；若不存在或无请求上下文返回 null
     */
    public static String getCookieValue(String name) {
        return getCookieValue(getRequest(), name);
    }

    /**
     * 获取指定名称的 Cookie 值（遵循 RFC 6265 精确区分大小写）
     *
     * @param request HTTP 请求对象
     * @param name    Cookie 名称
     * @return Cookie 值；若不存在或请求为 null 返回 null
     */
    public static String getCookieValue(HttpServletRequest request, String name) {
        Cookie cookie = getCookie(request, name);
        return cookie != null ? cookie.getValue() : null;
    }

    /**
     * 获取指定名称的 Cookie 对象（遵循 RFC 6265 名称精确区分大小写）
     *
     * @param request HTTP 请求对象
     * @param name    Cookie 名称
     * @return Cookie 对象；若不存在或请求为 null 返回 null
     */
    public static Cookie getCookie(HttpServletRequest request, String name) {
        if (request == null || name == null) {
            return null;
        }
        Cookie[] cookies = request.getCookies();
        if (cookies == null || cookies.length == 0) {
            return null;
        }
        for (Cookie cookie : cookies) {
            if (name.equals(cookie.getName())) {
                return cookie;
            }
        }
        return null;
    }

    /**
     * 按大小写不敏感方式获取指定名称的 Cookie 对象（用于兼容非标准遗留客户端）
     *
     * @param request HTTP 请求对象
     * @param name    Cookie 名称
     * @return Cookie 对象；若不存在或请求为 null 返回 null
     */
    public static Cookie getCookieIgnoreCase(HttpServletRequest request, String name) {
        if (request == null || name == null) {
            return null;
        }
        Cookie[] cookies = request.getCookies();
        if (cookies == null || cookies.length == 0) {
            return null;
        }
        for (Cookie cookie : cookies) {
            if (name.equalsIgnoreCase(cookie.getName())) {
                return cookie;
            }
        }
        return null;
    }

    /**
     * 判断指定请求是否为 JSON 请求（依据 Content-Type 或 Accept 头包含 application/json）
     *
     * @param request HTTP 请求对象
     * @return true 表示为 JSON 请求
     */
    public static boolean isJsonRequest(HttpServletRequest request) {
        if (request == null) {
            return false;
        }
        String contentType = request.getContentType();
        if (contentType != null && contentType.toLowerCase(Locale.ROOT).contains(MediaType.APPLICATION_JSON_VALUE)) {
            return true;
        }
        String accept = request.getHeader(HEADER_ACCEPT);
        return accept != null && accept.toLowerCase(Locale.ROOT).contains(MediaType.APPLICATION_JSON_VALUE);
    }

    /**
     * 判断指定请求是否为 AJAX 异步请求（Header 中含 X-Requested-With: XMLHttpRequest 或为 JSON 请求）
     *
     * @param request HTTP 请求对象
     * @return true 表示为 AJAX 请求
     */
    public static boolean isAjaxRequest(HttpServletRequest request) {
        if (request == null) {
            return false;
        }
        String xRequestedWith = request.getHeader(HEADER_X_REQUESTED_WITH);
        if (XML_HTTP_REQUEST.equalsIgnoreCase(xRequestedWith)) {
            return true;
        }
        return isJsonRequest(request);
    }

    /**
     * 向响应直接写入 UTF-8 JSON 文本（已提交响应时安全跳过）
     *
     * @param response HTTP 响应对象
     * @param json     JSON 字符串
     * @throws IOException 写入异常
     */
    public static void writeJson(HttpServletResponse response, String json) throws IOException {
        if (response == null || json == null || response.isCommitted()) {
            return;
        }
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(json);
        response.getWriter().flush();
    }

    /**
     * 向响应直接写入状态码与序列化为 JSON 的对象（已提交响应时安全跳过）
     *
     * @param response HTTP 响应对象
     * @param status   HTTP 状态码（如 HttpServletResponse.SC_OK）
     * @param object   待序列化输出的对象（若为 String 则直接输出，否则通过 JsonUtil 序列化）
     * @throws IOException 写入异常
     */
    public static void writeJson(HttpServletResponse response, int status, Object object) throws IOException {
        if (response == null || response.isCommitted()) {
            return;
        }
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        String json;
        if (object == null) {
            json = "{}";
        } else if (object instanceof String str) {
            json = str;
        } else {
            json = JsonUtil.toJsonString(object);
        }
        response.getWriter().write(json);
        response.getWriter().flush();
    }

    /**
     * 设置安全防乱码的文件下载响应头（默认 application/octet-stream）
     * 复用 {@link FileUtil#cleanFilename(String)} 清洗路径穿越与非法字符，
     * 遵循 RFC 6266 与 RFC 5987 规范生成双重文件名声明
     *
     * @param response HTTP 响应对象
     * @param filename 待下载的文件名称（如 "用户数据导出_2026.xlsx"）
     */
    public static void setDownloadHeader(HttpServletResponse response, String filename) {
        setDownloadHeader(response, filename, MediaType.APPLICATION_OCTET_STREAM_VALUE);
    }

    /**
     * 设置指定媒体类型的安全防乱码文件下载响应头（{@code Content-Disposition: attachment}）
     *
     * @param response    HTTP 响应对象
     * @param filename    待下载的文件名称
     * @param contentType 响应内容类型（为 null 或含控制字符时默认 application/octet-stream）
     */
    public static void setDownloadHeader(HttpServletResponse response, String filename, String contentType) {
        setContentDispositionHeader(response, "attachment", filename, contentType);
    }

    /**
     * 设置在线预览安全响应头（{@code Content-Disposition: inline}，适用于 PDF/图片浏览器直接展示）
     *
     * @param response    HTTP 响应对象
     * @param filename    展示文件名
     * @param contentType 响应内容类型（如 {@code application/pdf}、{@code image/png}）
     */
    public static void setInlineHeader(HttpServletResponse response, String filename, String contentType) {
        setContentDispositionHeader(response, "inline", filename, contentType);
    }

    private static void setContentDispositionHeader(HttpServletResponse response,
                                                    String dispositionType,
                                                    String filename,
                                                    String contentType) {
        if (response == null || filename == null || filename.isBlank()) {
            return;
        }
        String safeFilename = sanitizeDownloadFilename(filename);
        if (safeFilename.isEmpty()) {
            return;
        }
        String mimeType = sanitizeContentType(contentType);
        response.setContentType(mimeType);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());

        String encodedFilename = URLEncoder.encode(safeFilename, StandardCharsets.UTF_8).replace("+", "%20");
        String asciiFallback = safeFilename.replaceAll("[^a-zA-Z0-9._-]", "_");

        String contentDisposition = dispositionType + "; filename=\"" + asciiFallback + "\"; filename*=UTF-8''" + encodedFilename;
        response.setHeader(HEADER_CONTENT_DISPOSITION, contentDisposition);
    }

    /**
     * 向响应直接写入文件二进制字节数组完成流式下载
     * 内部自动清洗文件名配置安全防乱码响应头并写入 Content-Length
     *
     * @param response HTTP 响应对象
     * @param filename 下载文件名
     * @param data     文件字节数组
     * @throws IOException 写入异常
     */
    public static void writeDownload(HttpServletResponse response, String filename, byte[] data) throws IOException {
        if (response == null || filename == null || filename.isBlank() || data == null) {
            return;
        }
        String safeFilename = sanitizeDownloadFilename(filename);
        if (safeFilename.isEmpty()) {
            return;
        }
        setDownloadHeader(response, safeFilename);
        response.setContentLength(data.length);
        OutputStream out = response.getOutputStream();
        out.write(data);
        out.flush();
    }

    /**
     * 向响应直接输出文件输入流完成流式下载（自动在 finally 关闭传入的 {@code inputStream}，不强行关闭容器响应流）
     *
     * @param response    HTTP 响应对象
     * @param filename    下载文件名
     * @param inputStream 文件输入流（无论是否提前返回或异常均自动关闭）
     * @throws IOException 传输异常
     */
    public static void writeDownload(HttpServletResponse response, String filename, InputStream inputStream) throws IOException {
        writeDownload(response, filename, MediaType.APPLICATION_OCTET_STREAM_VALUE, inputStream, -1L);
    }

    /**
     * 向响应直接输出文件输入流完成带媒体类型与内容长度的流式下载
     *
     * @param response      HTTP 响应对象
     * @param filename      下载文件名
     * @param contentType   响应内容类型（为空时默认 application/octet-stream）
     * @param inputStream   文件输入流（方法退出时确定性关闭）
     * @param contentLength 可选精确字节长度（>= 0 时设置 Content-Length 响应头以支持浏览器进度条）
     * @throws IOException 传输异常
     */
    public static void writeDownload(HttpServletResponse response,
                                     String filename,
                                     String contentType,
                                     InputStream inputStream,
                                     long contentLength) throws IOException {
        if (inputStream == null) {
            return;
        }
        try (InputStream in = inputStream) {
            if (response == null || filename == null || filename.isBlank()) {
                return;
            }
            String safeFilename = sanitizeDownloadFilename(filename);
            if (safeFilename.isEmpty()) {
                return;
            }
            setDownloadHeader(response, safeFilename, contentType);
            if (contentLength >= 0L) {
                response.setContentLengthLong(contentLength);
            }
            OutputStream out = response.getOutputStream();
            in.transferTo(out);
            out.flush();
        }
    }

    /**
     * 向响应直接输出字节数组用于浏览器在线预览（{@code Content-Disposition: inline}）
     *
     * @param response    HTTP 响应对象
     * @param filename    预览文件名
     * @param contentType 响应内容类型（如 {@code application/pdf}、{@code image/png}）
     * @param data        内容字节数组
     * @throws IOException 写入异常
     */
    public static void writeInline(HttpServletResponse response,
                                   String filename,
                                   String contentType,
                                   byte[] data) throws IOException {
        if (response == null || filename == null || filename.isBlank() || data == null) {
            return;
        }
        String safeFilename = sanitizeDownloadFilename(filename);
        if (safeFilename.isEmpty()) {
            return;
        }
        setInlineHeader(response, safeFilename, contentType);
        response.setContentLength(data.length);
        OutputStream out = response.getOutputStream();
        out.write(data);
        out.flush();
    }

    /**
     * 向响应直接流式输出内容用于浏览器在线预览（{@code Content-Disposition: inline}）
     *
     * @param response      HTTP 响应对象
     * @param filename      预览文件名
     * @param contentType   响应内容类型
     * @param inputStream   内容输入流（方法退出时确定性关闭）
     * @param contentLength 可选精确字节长度（>= 0 时写入 Content-Length）
     * @throws IOException 传输异常
     */
    public static void writeInline(HttpServletResponse response,
                                   String filename,
                                   String contentType,
                                   InputStream inputStream,
                                   long contentLength) throws IOException {
        if (inputStream == null) {
            return;
        }
        try (InputStream in = inputStream) {
            if (response == null || filename == null || filename.isBlank()) {
                return;
            }
            String safeFilename = sanitizeDownloadFilename(filename);
            if (safeFilename.isEmpty()) {
                return;
            }
            setInlineHeader(response, safeFilename, contentType);
            if (contentLength >= 0L) {
                response.setContentLengthLong(contentLength);
            }
            OutputStream out = response.getOutputStream();
            in.transferTo(out);
            out.flush();
        }
    }

    /**
     * 规范化 HTTP 请求路径（剥离矩阵参数 {@code ;...}、折叠重复斜杠 {@code //}、归约 {@code .} 与 {@code ..} 段防越权绕过）
     *
     * @param rawPath 原始请求路径
     * @return 规范化后的标准路径（至少为 {@code "/"}）
     */
    public static String normalizePath(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            return "/";
        }
        String trimmed = rawPath.trim().replace('\\', '/');
        Deque<String> segments = new ArrayDeque<>();
        int start = 0;
        int len = trimmed.length();
        while (start < len) {
            int slash = trimmed.indexOf('/', start);
            int end = slash >= 0 ? slash : len;
            int semicolon = trimmed.indexOf(';', start);
            if (semicolon >= start && semicolon < end) {
                end = semicolon;
            }
            if (end > start) {
                String segment = trimmed.substring(start, end);
                if ("..".equals(segment)) {
                    if (!segments.isEmpty()) {
                        segments.removeLast();
                    }
                } else if (!".".equals(segment)) {
                    segments.addLast(segment);
                }
            }
            if (slash < 0) {
                break;
            }
            start = slash + 1;
        }
        if (segments.isEmpty()) {
            return "/";
        }
        StringBuilder normalized = new StringBuilder(trimmed.length());
        for (String seg : segments) {
            normalized.append('/').append(seg);
        }
        return normalized.toString();
    }

    /**
     * 提取并规范化 HTTP 请求剥离 {@code contextPath} 后的应用相对路径（严格校验段边界防前缀误截断）
     *
     * @param request HTTP 请求对象
     * @return 规范化后的相对路径；请求为空返回 {@code "/"}
     */
    public static String resolveNormalizedPath(HttpServletRequest request) {
        if (request == null) {
            return "/";
        }
        String uri = request.getRequestURI();
        if (uri == null || uri.isEmpty()) {
            return "/";
        }
        String normalizedUri = normalizePath(uri);
        String contextPath = request.getContextPath();
        if (StringUtils.hasText(contextPath) && !"/".equals(contextPath)) {
            String normalizedCtx = normalizePath(contextPath);
            if (normalizedUri.equals(normalizedCtx)) {
                return "/";
            }
            if (normalizedUri.startsWith(normalizedCtx + "/")) {
                return normalizedUri.substring(normalizedCtx.length());
            }
        }
        return normalizedUri;
    }

    /**
     * 判断当前 HTTP 请求的规范化 URI 或 contextPath 相对路径是否匹配给定的 AntPath 规则集合中的任一规则
     * 内部自动清洗矩阵参数、连续斜杠与点段（{@code ..} / {@code .}），彻底根除路径变体绕过安全过滤器漏洞
     *
     * @param request  HTTP 请求对象
     * @param patterns AntPath 规则集合（如 /api/**）
     * @return true 表示至少匹配其中一条规则；若请求或规则集为空则返回 false
     */
    public static boolean matchesAnyPath(HttpServletRequest request, Collection<String> patterns) {
        if (request == null || patterns == null || patterns.isEmpty()) {
            return false;
        }
        String rawUri = request.getRequestURI();
        String normalizedUri = normalizePath(rawUri);
        String normalizedPath = resolveNormalizedPath(request);
        String servletPath = request.getServletPath();
        String normalizedServletPath = StringUtils.hasText(servletPath) ? normalizePath(servletPath) : null;

        for (String pattern : patterns) {
            if (StringUtils.hasText(pattern)) {
                String trimmed = pattern.trim();
                if (PATH_MATCHER.match(trimmed, normalizedPath)
                        || PATH_MATCHER.match(trimmed, normalizedUri)
                        || (normalizedServletPath != null && PATH_MATCHER.match(trimmed, normalizedServletPath))) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 判断当前请求/响应上下文是否因仅接受或预置非 JSON 媒体类型（如 {@code Accept: text/event-stream}
     * 或流式控制器预设 {@code produces = text/event-stream}）而不兼容 {@code @ResponseBody} 默认 JSON 转换。
     *
     * @param request  HTTP 请求对象（允许为 null）
     * @param response HTTP 响应对象（允许为 null）
     * @return true 表示需清理媒体协商状态并直接向响应写出 JSON
     */
    public static boolean requiresDirectJsonResponse(HttpServletRequest request, HttpServletResponse response) {
        if (response == null) {
            return false;
        }
        String presetContentType = response.getContentType();
        if (StringUtils.hasText(presetContentType) && !isMediaTypeCompatibleWithJson(presetContentType)) {
            return true;
        }
        if (request != null) {
            Object producibleAttr = request.getAttribute(HandlerMapping.PRODUCIBLE_MEDIA_TYPES_ATTRIBUTE);
            if (producibleAttr instanceof Collection<?> producibleTypes && !producibleTypes.isEmpty()) {
                boolean supportsJson = false;
                for (Object item : producibleTypes) {
                    if (item instanceof MediaType mt && mt.isCompatibleWith(MediaType.APPLICATION_JSON)) {
                        supportsJson = true;
                        break;
                    }
                }
                if (!supportsJson) {
                    return true;
                }
            }
            String acceptHeader = getHeader(request, HEADER_ACCEPT);
            if (StringUtils.hasText(acceptHeader) && !isAcceptCompatibleWithJson(acceptHeader)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 当请求/响应处于非 JSON 媒体协商上下文（如 {@code Accept: text/event-stream}）时，
     * 清理 {@link HandlerMapping#PRODUCIBLE_MEDIA_TYPES_ATTRIBUTE} 并直接写入标准 UTF-8 JSON 错误响应，
     * 避免 Spring MVC {@code ExceptionHandlerExceptionResolver} 抛出 406/500 次生异常。
     *
     * @param payload     待写入的响应体对象（null 直接忽略）
     * @param traceHeader 可选链路追踪响应头名称（如 {@code X-Trace-Id}）
     * @param traceId     可选链路追踪标识值
     * @return true 表示已接管并直接写入响应（调用方应返回 {@code null}）；false 表示按常规 Spring MVC 转换器写出
     * @throws IOException 写入响应流异常
     */
    public static boolean writeDirectJsonIfNonJsonNegotiation(
            Object payload,
            String traceHeader,
            String traceId
    ) throws IOException {
        if (payload == null) {
            return false;
        }
        HttpServletRequest request = getRequest();
        HttpServletResponse response = getResponse();
        if (!requiresDirectJsonResponse(request, response)) {
            return false;
        }
        writeDirectJson(request, response, payload, traceHeader, traceId);
        return true;
    }

    /**
     * 清理请求可生产媒体类型属性并向未提交的 HTTP 响应直接写入 UTF-8 JSON（保留既有 CORS/链路响应头及既有 >= 400 错误状态码）。
     *
     * @param request     HTTP 请求对象（允许为 null）
     * @param response    HTTP 响应对象
     * @param payload     响应体对象
     * @param traceHeader 可选链路追踪响应头名称
     * @param traceId     可选链路追踪标识值
     * @throws IOException 写入响应流异常
     */
    public static void writeDirectJson(
            HttpServletRequest request,
            HttpServletResponse response,
            Object payload,
            String traceHeader,
            String traceId
    ) throws IOException {
        if (response == null || response.isCommitted()) {
            return;
        }
        if (request != null) {
            request.removeAttribute(HandlerMapping.PRODUCIBLE_MEDIA_TYPES_ATTRIBUTE);
        }
        if (StringUtils.hasText(traceHeader) && StringUtils.hasText(traceId) && !response.containsHeader(traceHeader)) {
            response.setHeader(traceHeader, traceId);
        }
        int statusToUse = response.getStatus() >= 400 ? response.getStatus() : HttpServletResponse.SC_OK;
        response.resetBuffer();
        writeJson(response, statusToUse, payload);
    }

    private static String sanitizeDownloadFilename(String filename) {
        return FileUtil.cleanFilename(filename);
    }

    private static String sanitizeContentType(String contentType) {
        if (contentType == null || contentType.isBlank()) {
            return MediaType.APPLICATION_OCTET_STREAM_VALUE;
        }
        for (int i = 0; i < contentType.length(); i++) {
            char c = contentType.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                return MediaType.APPLICATION_OCTET_STREAM_VALUE;
            }
        }
        return contentType.trim();
    }

    private static boolean isTextualContentType(String mimeType) {
        String lower = mimeType.toLowerCase(Locale.ROOT);
        return lower.startsWith("text/")
                || lower.contains("application/json")
                || lower.contains("application/xml")
                || lower.contains("+json")
                || lower.contains("+xml");
    }

    private static boolean isMediaTypeCompatibleWithJson(String rawMediaType) {
        try {
            return MediaType.parseMediaType(rawMediaType).isCompatibleWith(MediaType.APPLICATION_JSON);
        } catch (InvalidMediaTypeException ex) {
            return false;
        }
    }

    private static boolean isAcceptCompatibleWithJson(String acceptHeader) {
        try {
            List<MediaType> accepted = MediaType.parseMediaTypes(acceptHeader);
            if (accepted.isEmpty()) {
                return true;
            }
            for (MediaType mediaType : accepted) {
                if (mediaType.isCompatibleWith(MediaType.APPLICATION_JSON)) {
                    return true;
                }
            }
            return false;
        } catch (InvalidMediaTypeException ex) {
            return false;
        }
    }
}
