package io.github.atengk.boot.web.util;

import io.github.atengk.boot.core.util.CidrMatcher;
import io.github.atengk.boot.core.util.ValidatorUtil;
import jakarta.servlet.http.HttpServletRequest;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 客户端 IP 地址提取与识别工具
 * <p>
 * 基于 Fail-Closed 授信反向代理防伪造模型提取真实客户端 IP：
 * 1. 当授信反向代理列表为空时，直接拒绝所有转发请求头并返回规范化 {@code remoteAddr}；
 * 2. 在授信代理场景下，合并读取多行同名转发头（默认仅信任 {@code X-Forwarded-For} 与 {@code X-Real-IP}，
 * 可按需启用 RFC 7239 {@code Forwarded} 或扩展 CDN 专属头），从右向左逆向剔除授信代理跳点；
 * 3. CIDR 与单 IP 匹配全面委托 {@code ateng-boot-core} 纯字节零 DNS 的 {@link CidrMatcher}，支持端口剥离与 IPv4-mapped IPv6。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-16
 */
public final class IpUtil {

    public static final String LOCAL_IPV4 = "127.0.0.1";
    public static final String LOCAL_IPV6 = "0:0:0:0:0:0:0:1";
    public static final String LOCAL_IPV6_SHORT = "::1";
    public static final String UNKNOWN = "unknown";
    public static final String HEADER_FORWARDED = "Forwarded";

    /**
     * 内置默认授信反向代理列表（本地 IPv4 / IPv6 环回地址）
     */
    public static final List<String> DEFAULT_TRUSTED_PROXIES = List.of(LOCAL_IPV4, LOCAL_IPV6_SHORT);

    /**
     * 内置默认授信转发请求头白名单（避免默认信任易伪造的 Proxy-Client-IP 等非标准遗留头）
     */
    public static final List<String> DEFAULT_TRUSTED_FORWARD_HEADERS = List.of(
            "X-Forwarded-For",
            "X-Real-IP"
    );

    /**
     * 受管全局默认授信反向代理列表（由自动装配在启动期去重注入）
     */
    private static volatile List<String> defaultTrustedProxies = DEFAULT_TRUSTED_PROXIES;

    /**
     * 受管全局默认授信转发请求头白名单
     */
    private static volatile List<String> defaultTrustedForwardHeaders = DEFAULT_TRUSTED_FORWARD_HEADERS;

    /**
     * 是否默认启用 RFC 7239 Forwarded 请求头解析
     */
    private static volatile boolean defaultTrustRfcForwardedHeader = false;

    private IpUtil() {
    }

    /**
     * 获取当前全局默认授信反向代理列表（只读不可变副本）
     *
     * @return 授信反向代理 IP / CIDR 网段列表
     */
    public static List<String> getDefaultTrustedProxies() {
        return defaultTrustedProxies;
    }

    /**
     * 设置全局默认授信反向代理列表
     * 若传入 null 或空集合，则清空默认授信列表（进入 Fail-Closed 拒信所有转发头模式，仅信任直连 remoteAddr）；
     * 若传入非空集合，则自动清洗空白项并冻结为不可变列表
     *
     * @param trustedProxies 授信反向代理 IP / CIDR 网段集合
     */
    public static void setDefaultTrustedProxies(Collection<String> trustedProxies) {
        if (trustedProxies == null || trustedProxies.isEmpty()) {
            defaultTrustedProxies = List.of();
            return;
        }
        Set<String> sanitized = new LinkedHashSet<>();
        appendSanitized(sanitized, trustedProxies);
        defaultTrustedProxies = sanitized.isEmpty() ? List.of() : List.copyOf(sanitized);
    }

    /**
     * 重置全局默认授信反向代理与转发头配置为内置默认值
     */
    public static void resetDefaultTrustedProxies() {
        defaultTrustedProxies = DEFAULT_TRUSTED_PROXIES;
        defaultTrustedForwardHeaders = DEFAULT_TRUSTED_FORWARD_HEADERS;
        defaultTrustRfcForwardedHeader = false;
    }

    /**
     * 获取当前全局默认授信转发请求头列表
     *
     * @return 不可变请求头列表
     */
    public static List<String> getDefaultTrustedForwardHeaders() {
        return defaultTrustedForwardHeaders;
    }

    /**
     * 配置全局默认授信转发请求头白名单与 RFC 7239 Forwarded 开关
     *
     * @param forwardHeaders          授信转发请求头白名单（为空时回退默认 X-Forwarded-For / X-Real-IP）
     * @param trustRfcForwardedHeader 是否启用 RFC 7239 Forwarded 请求头解析
     */
    public static void configureDefaultForwardHeaders(Collection<String> forwardHeaders, boolean trustRfcForwardedHeader) {
        Set<String> sanitized = new LinkedHashSet<>();
        appendSanitized(sanitized, forwardHeaders);
        defaultTrustedForwardHeaders = sanitized.isEmpty() ? DEFAULT_TRUSTED_FORWARD_HEADERS : List.copyOf(sanitized);
        defaultTrustRfcForwardedHeader = trustRfcForwardedHeader;
    }

    /**
     * 去重并保序合并两份授信反向代理配置集合
     *
     * @param primary   主配置集合
     * @param secondary 次配置集合
     * @return 清洗去重后的不可变代理列表
     */
    public static List<String> mergeTrustedProxies(Collection<String> primary, Collection<String> secondary) {
        Set<String> merged = new LinkedHashSet<>();
        appendSanitized(merged, primary);
        appendSanitized(merged, secondary);
        return merged.isEmpty() ? List.of() : List.copyOf(merged);
    }

    /**
     * 合并清洗主备授信反向代理清单并刷新全局默认基线
     *
     * @param primary   主配置集合（为 null 时回退内置默认环回列表）
     * @param secondary 次配置集合（可选扩展）
     */
    public static void configureDefaultTrustedProxies(Collection<String> primary, Collection<String> secondary) {
        Collection<String> base = primary != null ? primary : DEFAULT_TRUSTED_PROXIES;
        setDefaultTrustedProxies(mergeTrustedProxies(base, secondary));
    }

    /**
     * 解析客户端真实 IP：将模块级覆盖授信代理与全局默认授信代理基线去重合并后统一校验
     * 保证 IP 防火墙与全站其他组件的客户端 IP 识别口径完全一致
     *
     * @param request                 HTTP 请求对象
     * @param preferredTrustedProxies 模块级授信代理列表（可选扩展）
     * @return 客户端真实 IP 地址；若请求为 null 则返回空串
     */
    public static String getClientIpWithDefaultFallback(HttpServletRequest request, Collection<String> preferredTrustedProxies) {
        if (preferredTrustedProxies == null || preferredTrustedProxies.isEmpty()) {
            return getClientIp(request);
        }
        List<String> effectiveProxies = mergeTrustedProxies(defaultTrustedProxies, preferredTrustedProxies);
        return getClientIp(request, effectiveProxies);
    }

    private static void appendSanitized(Set<String> target, Collection<String> source) {
        if (source == null || source.isEmpty()) {
            return;
        }
        for (String item : source) {
            if (item != null && !item.isBlank()) {
                target.add(item.trim());
            }
        }
    }

    /**
     * 规范化 IP 字符串（剥离端口、IPv6 中括号与 Zone ID，解包 IPv4-mapped IPv6 {@code ::ffff:a.b.c.d}，
     * 并将 IPv6 本地环回转换为标准 IPv4 环回）
     *
     * @param ip 原始 IP
     * @return 规整后的 IP
     */
    public static String normalizeIp(String ip) {
        if (ip == null || ip.isBlank()) {
            return ip;
        }
        String stripped = CidrMatcher.stripPort(ip.trim());
        int zoneIndex = stripped.indexOf('%');
        if (zoneIndex > 0) {
            stripped = stripped.substring(0, zoneIndex);
        }
        if (LOCAL_IPV6.equals(stripped) || LOCAL_IPV6_SHORT.equals(stripped)) {
            return LOCAL_IPV4;
        }
        String lower = stripped.toLowerCase(Locale.ROOT);
        String mappedIpv4 = null;
        if (lower.startsWith("::ffff:")) {
            mappedIpv4 = stripped.substring(7);
        } else if (lower.startsWith("0:0:0:0:0:ffff:")) {
            mappedIpv4 = stripped.substring(15);
        }
        if (mappedIpv4 != null && mappedIpv4.indexOf(':') < 0 && isValidIp(mappedIpv4)) {
            return mappedIpv4;
        }
        return stripped;
    }

    /**
     * 从当前请求上下文中获取客户端真实 IP 地址
     *
     * @return 客户端 IP 地址；若上下文无请求则返回空串
     */
    public static String getClientIp() {
        return getClientIp(ServletUtil.getRequest());
    }

    /**
     * 从当前请求上下文中获取客户端真实 IP 地址（配合授信反向代理防伪造）
     *
     * @param trustedProxies 授信反向代理 IP / CIDR 网段集合
     * @return 客户端 IP 地址；若上下文无请求则返回空串
     */
    public static String getClientIp(Collection<String> trustedProxies) {
        return getClientIp(ServletUtil.getRequest(), trustedProxies);
    }

    /**
     * 从指定 HttpServletRequest 提取客户端真实 IP 地址
     * 默认遵循全局 {@link #getDefaultTrustedProxies()} 授信反向代理防伪造校验
     *
     * @param request HTTP 请求对象
     * @return 客户端 IP 地址；若请求为 null 则返回空串
     */
    public static String getClientIp(HttpServletRequest request) {
        return getClientIp(request, defaultTrustedProxies);
    }

    /**
     * 从指定 HttpServletRequest 提取客户端真实 IP 地址（严格 Fail-Closed 授信反向代理防伪造）
     * <p>
     * 1. 当 {@code trustedProxies} 为 null 或空集合时，按 Fail-Closed 原则直接拒绝所有转发头并返回规范化 {@code remoteAddr}；
     * 2. 当直连 {@code remoteAddr} 不命中 {@code trustedProxies} 时，同样拒信转发头直接返回 {@code remoteAddr}；
     * 3. 命中授信代理后，合并同名多行转发头并从右向左逆向剔除授信代理跳点提取真实客户端 IP。
     * </p>
     *
     * @param request        HTTP 请求对象
     * @param trustedProxies 授信反向代理 IP / CIDR 网段集合
     * @return 客户端真实 IP 地址；若请求为 null 则返回空串
     */
    public static String getClientIp(HttpServletRequest request, Collection<String> trustedProxies) {
        return getClientIp(request, trustedProxies, defaultTrustedForwardHeaders, defaultTrustRfcForwardedHeader);
    }

    /**
     * 从指定 HttpServletRequest 提取客户端真实 IP 地址（完整可定制转发头重载）
     *
     * @param request                 HTTP 请求对象
     * @param trustedProxies          授信反向代理 IP / CIDR 网段集合（空集合触发 Fail-Closed 直返 remoteAddr）
     * @param trustedForwardHeaders   允许解析的转发请求头白名单（按优先级排序）
     * @param trustRfcForwardedHeader 是否优先解析 RFC 7239 Forwarded 请求头
     * @return 客户端真实 IP 地址；若请求为 null 则返回空串
     */
    public static String getClientIp(HttpServletRequest request,
                                     Collection<String> trustedProxies,
                                     Collection<String> trustedForwardHeaders,
                                     boolean trustRfcForwardedHeader) {
        if (request == null) {
            return "";
        }
        String normalizedRemote = normalizeIp(request.getRemoteAddr());
        // Fail-Closed：无授信反向代理配置时，绝不信任任何客户端可伪造的转发请求头
        if (trustedProxies == null || trustedProxies.isEmpty()) {
            return normalizedRemote != null ? normalizedRemote : "";
        }

        // 直连来源不属于授信反向代理，直接返回 remoteAddr 防伪造
        if (!isInRange(normalizedRemote, trustedProxies)) {
            return normalizedRemote != null ? normalizedRemote : "";
        }

        List<String> headersToCheck = buildEffectiveHeaderOrder(trustedForwardHeaders, trustRfcForwardedHeader);
        String clientIp = null;
        String fallbackTrustedIp = null;

        for (String header : headersToCheck) {
            List<String> ipList = extractCandidateIps(request, header);
            if (ipList.isEmpty()) {
                continue;
            }
            // 从右向左（距当前代理最近的上一跳开始）查找首个非授信代理的真实客户端 IP
            for (int i = ipList.size() - 1; i >= 0; i--) {
                String candidate = ipList.get(i);
                if (!isInRange(candidate, trustedProxies)) {
                    clientIp = candidate;
                    break;
                }
            }
            if (clientIp != null) {
                break;
            }
            if (fallbackTrustedIp == null) {
                fallbackTrustedIp = ipList.get(0);
            }
        }

        String ip = clientIp != null ? clientIp : (fallbackTrustedIp != null ? fallbackTrustedIp : normalizedRemote);
        return ip != null ? ip : "";
    }

    /**
     * 显式无授信校验逃生方法：不核查 {@code remoteAddr} 是否为授信代理，直接从转发头提取首个有效 IP
     * 存在客户端伪造请求头风险，仅允许在受控内网诊断或明确知悉风险的兼容场景下显式调用
     *
     * @param request HTTP 请求对象
     * @return 客户端 IP 地址；若请求为 null 则返回空串
     */
    public static String getClientIpUnchecked(HttpServletRequest request) {
        if (request == null) {
            return "";
        }
        List<String> headersToCheck = buildEffectiveHeaderOrder(defaultTrustedForwardHeaders, defaultTrustRfcForwardedHeader);
        for (String header : headersToCheck) {
            List<String> ipList = extractCandidateIps(request, header);
            if (!ipList.isEmpty()) {
                return ipList.get(0);
            }
        }
        String remote = normalizeIp(request.getRemoteAddr());
        return remote != null ? remote : "";
    }

    private static List<String> buildEffectiveHeaderOrder(Collection<String> configured, boolean trustRfcForwarded) {
        Set<String> headers = new LinkedHashSet<>();
        if (trustRfcForwarded) {
            headers.add(HEADER_FORWARDED);
        }
        if (configured != null && !configured.isEmpty()) {
            for (String h : configured) {
                if (h != null && !h.isBlank()) {
                    headers.add(h.trim());
                }
            }
        }
        if (headers.isEmpty()) {
            return DEFAULT_TRUSTED_FORWARD_HEADERS;
        }
        return new ArrayList<>(headers);
    }

    /**
     * 合并读取请求中全部同名转发头行，彻底消除多行 X-Forwarded-For 伪造绕过
     */
    private static List<String> extractCandidateIps(HttpServletRequest request, String headerName) {
        List<String> result = new ArrayList<>();
        Enumeration<String> headerValues = request.getHeaders(headerName);
        if (headerValues == null) {
            String single = request.getHeader(headerName);
            if (single != null && !single.isBlank()) {
                parseHeaderValueInto(headerName, single, result);
            }
            return result;
        }
        while (headerValues.hasMoreElements()) {
            String rawValue = headerValues.nextElement();
            if (rawValue != null && !rawValue.isBlank()) {
                parseHeaderValueInto(headerName, rawValue, result);
            }
        }
        return result;
    }

    private static void parseHeaderValueInto(String headerName, String rawValue, List<String> out) {
        boolean isRfcForwarded = HEADER_FORWARDED.equalsIgnoreCase(headerName);
        String[] segments = rawValue.split(",");
        for (String segment : segments) {
            if (segment == null || segment.isBlank()) {
                continue;
            }
            String extracted = isRfcForwarded ? extractRfc7239ForToken(segment) : segment;
            if (extracted == null || extracted.isBlank()) {
                continue;
            }
            String candidate = normalizeIp(extracted);
            if (isValidIp(candidate)) {
                out.add(candidate);
            }
        }
    }

    /**
     * 解析 RFC 7239 Forwarded 单段中的 {@code for=...} 指令（支持引号包裹与 IPv6 中括号端口）
     */
    private static String extractRfc7239ForToken(String segment) {
        String[] directives = segment.split(";");
        for (String directive : directives) {
            String trimmed = directive.trim();
            int eq = trimmed.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String key = trimmed.substring(0, eq).trim().toLowerCase(Locale.ROOT);
            if (!"for".equals(key)) {
                continue;
            }
            String value = trimmed.substring(eq + 1).trim();
            if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
                value = value.substring(1, value.length() - 1).trim();
            }
            // RFC 7239 obfuscated 标识以 '_' 开头，直接忽略
            if (value.startsWith("_")) {
                return null;
            }
            return value;
        }
        return null;
    }

    /**
     * 校验 IP 字符串是否有效（非空、非 unknown 且符合严格的 IPv4/IPv6 或本地环回规范，零 DNS 风险、禁前导零八进制）
     *
     * @param ip 待校验 IP
     * @return true 表示有效
     */
    public static boolean isValidIp(String ip) {
        if (ip == null || ip.isBlank() || UNKNOWN.equalsIgnoreCase(ip.trim())) {
            return false;
        }
        String trimmed = CidrMatcher.stripPort(ip.trim());
        int scopeIdx = trimmed.indexOf('%');
        if (scopeIdx > 0) {
            trimmed = trimmed.substring(0, scopeIdx);
        }
        if (LOCAL_IPV4.equals(trimmed) || LOCAL_IPV6.equals(trimmed) || LOCAL_IPV6_SHORT.equals(trimmed)) {
            return true;
        }
        return ValidatorUtil.isIp(trimmed);
    }

    /**
     * 判定指定 IP 地址是否属于指定的目标 IP 或 CIDR 网段
     * 全量委托 Core 纯字节零 DNS 解析的 {@link CidrMatcher#matches(String, String)}，
     * 兼容 IPv4、IPv6、端口剥离、作用域 ID、本地环回等价及 IPv4-mapped IPv6（{@code ::ffff:x.x.x.x}）双向匹配
     *
     * @param ip       待判定的客户端真实 IP
     * @param cidrOrIp 单个目标 IP 地址或带子网掩码前缀的 CIDR 网段（如 "192.168.1.0/24", "127.0.0.1", "::1"）
     * @return true 表示属于该网段或等于该 IP；若任一参数为空或格式非法则返回 false
     */
    public static boolean isInRange(String ip, String cidrOrIp) {
        return CidrMatcher.matches(ip, cidrOrIp);
    }

    /**
     * 判定指定 IP 地址是否命中指定规则集合中的任意一项
     *
     * @param ip        待判定的客户端真实 IP
     * @param cidrOrIps 单个 IP 或 CIDR 网段规则集合
     * @return true 表示命中其中至少一条规则；若无匹配或参数为空则返回 false
     */
    public static boolean isInRange(String ip, Collection<String> cidrOrIps) {
        return CidrMatcher.matchesAny(ip, cidrOrIps);
    }

    /**
     * 判定指定 IP 地址是否命中指定规则数组中的任意一项
     *
     * @param ip        待判定的客户端真实 IP
     * @param cidrOrIps 单个 IP 或 CIDR 网段规则数组
     * @return true 表示命中其中至少一条规则；若无匹配或参数为空则返回 false
     */
    public static boolean isInRange(String ip, String... cidrOrIps) {
        return CidrMatcher.matchesAny(ip, cidrOrIps);
    }
}
