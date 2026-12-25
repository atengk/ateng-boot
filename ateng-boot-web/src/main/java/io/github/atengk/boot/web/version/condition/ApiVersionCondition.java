package io.github.atengk.boot.web.version.condition;

import io.github.atengk.boot.web.util.ServletUtil;
import io.github.atengk.boot.web.version.enums.ApiVersionMatchMode;
import io.github.atengk.boot.web.version.properties.ApiVersionProperties;
import jakarta.servlet.http.HttpServletRequest;
import lombok.Getter;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.mvc.condition.RequestCondition;

import java.util.Arrays;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * API 版本请求匹配条件
 * <p>
 * 实现 Spring MVC 原生 {@link RequestCondition} 契约：
 * 1. 基于去除尾零后的规范化点分整数段数组（{@code int[]}）实现 {@code equals} / {@code hashCode} / {@code compareTo} 与匹配语义数学一致，彻底消除 {@code "1"} 与 {@code "1.0"} 绕过启动期路由查重的隐患；
 * 2. 请求头与路径版本号采用长度上限（{@value #MAX_VERSION_LENGTH}）与严格正则零异常解析，防范畸形超长点分串诱发 {@link NumberFormatException} CPU 放大；
 * 3. 支持 {@link ApiVersionMatchMode#EXACT} 精确匹配与 {@link ApiVersionMatchMode#COMPATIBLE} 向下兼容择优匹配，并复用规范化路径消除 {@code contextPath} 截断边界漏洞。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-27
 */
@Getter
public class ApiVersionCondition implements RequestCondition<ApiVersionCondition> {

    /**
     * 版本号最大允许字符长度（防御畸形超长请求头 CPU 放大）
     */
    public static final int MAX_VERSION_LENGTH = 32;

    /**
     * 严格数字点分版本号正则（每段 1~9 位确保无 int 溢出，最多 8 段）
     */
    private static final Pattern STRICT_VERSION_PATTERN = Pattern.compile("^[0-9]{1,9}(?:\\.[0-9]{1,9}){0,7}$");

    /**
     * 默认 URL 路径前缀提取 API 版本的正则表达式（严格锚定路径起始 /v1/... 防中段误识别如 /api/items/v2/details）
     */
    private static final Pattern VERSION_PATH_PATTERN = Pattern.compile("^/v([0-9]{1,9}(?:\\.[0-9]{1,9}){0,7})(?:/|$)");

    /**
     * 显式非法请求版本哨兵标记（当客户端显式携带畸形版本头时拒绝隐式回退至默认版本）
     */
    private static final int[] INVALID_REQUEST_VERSION = new int[0];

    /**
     * 当前接口声明的 API 版本号（如 "1", "2", "1.0"）
     */
    private final String version;

    /**
     * 去除尾零后的规范化版本整数段（如 "1" 与 "1.0.0" 均规范化为 [1]）
     */
    private final int[] canonicalSegments;

    /**
     * API 版本控制配置属性
     */
    private final ApiVersionProperties properties;

    /**
     * 可选占位符路径版本提取正则（仅当接口路径使用中段 {version} 占位符如 /api/v{version}/users 时注入）
     */
    private final Pattern customPathVersionPattern;

    public ApiVersionCondition(String version, ApiVersionProperties properties) {
        this(version, properties, null);
    }

    public ApiVersionCondition(String version, ApiVersionProperties properties, Pattern customPathVersionPattern) {
        this.properties = properties != null ? properties : new ApiVersionProperties();
        String resolved = StringUtils.hasText(version) ? version.trim() : "1";
        int[] parsed = parseCanonicalSegments(resolved);
        if (parsed == null) {
            throw new IllegalArgumentException("非法的 API 版本声明 [" + version + "]，必须为不超过 "
                    + MAX_VERSION_LENGTH + " 字符的合法点分非负数字（如 1、1.0、2.1）");
        }
        this.version = resolved;
        this.canonicalSegments = parsed;
        this.customPathVersionPattern = customPathVersionPattern;
    }

    /**
     * 合并类级别与方法级别的条件
     * 遵循 Spring MVC 规范，方法级注解优先于（覆盖）类级别注解
     *
     * @param other 方法级别的条件对象
     * @return 最终生效的条件
     */
    @Override
    public ApiVersionCondition combine(ApiVersionCondition other) {
        return other != null ? other : this;
    }

    /**
     * 根据当前 HTTP 请求进行版本匹配探测
     *
     * @param request 当前 HTTP 请求
     * @return 若匹配成功返回当前条件实例，否则返回 null
     */
    @Override
    public ApiVersionCondition getMatchingCondition(HttpServletRequest request) {
        if (!properties.isEnabled()) {
            return this;
        }

        int[] requestSegments = extractVersionSegments(request);
        if (requestSegments == null || requestSegments == INVALID_REQUEST_VERSION) {
            return null;
        }

        ApiVersionMatchMode mode = properties.getMatchMode() != null
                ? properties.getMatchMode()
                : ApiVersionMatchMode.EXACT;
        if (mode == ApiVersionMatchMode.COMPATIBLE) {
            return compareSegments(requestSegments, this.canonicalSegments) >= 0 ? this : null;
        }
        return Arrays.equals(requestSegments, this.canonicalSegments) ? this : null;
    }

    /**
     * 比较两个匹配条件的优先级（版本号更高的优先胜出）
     *
     * @param other   另一个待比较的条件
     * @param request 当前 HTTP 请求
     * @return 负数表示当前条件更优先，正数表示 other 更优先，0 表示相等
     */
    @Override
    public int compareTo(ApiVersionCondition other, HttpServletRequest request) {
        if (other == null) {
            return -1;
        }
        return compareSegments(other.canonicalSegments, this.canonicalSegments);
    }

    /**
     * 从 HTTP 请求中提取规范化版本段数组
     * 优先级：URL 路径版本段 > 请求头 > 缺省默认版本
     */
    private int[] extractVersionSegments(HttpServletRequest request) {
        if (request == null) {
            return parseCanonicalSegments(properties.getDefaultVersion());
        }

        // 1. 尝试从规范化后的应用相对路径中提取（优先匹配当前路由的占位符正则，否则严格锚定起始 /v{version}）
        if (properties.isPathPrefixEnabled()) {
            String path = ServletUtil.resolveNormalizedPath(request);
            if (StringUtils.hasText(path)) {
                Pattern pattern = this.customPathVersionPattern != null
                        ? this.customPathVersionPattern
                        : VERSION_PATH_PATTERN;
                Matcher matcher = pattern.matcher(path);
                if (matcher.find()) {
                    return parseCanonicalSegments(matcher.group(1));
                }
            }
        }

        // 2. 尝试从请求头中提取（如 X-API-Version: 2）
        if (StringUtils.hasText(properties.getHeader())) {
            String headerVersion = request.getHeader(properties.getHeader());
            if (StringUtils.hasText(headerVersion)) {
                int[] parsed = parseCanonicalSegments(headerVersion);
                return parsed != null ? parsed : INVALID_REQUEST_VERSION;
            }
        }

        // 3. 回退为配置的缺省默认版本
        return parseCanonicalSegments(properties.getDefaultVersion());
    }

    /**
     * 清理版本号前缀（去除 'v' 或 'V'）并规范化
     */
    public static String cleanVersion(String version) {
        if (!StringUtils.hasText(version)) {
            return "";
        }
        String trimmed = version.trim();
        if (trimmed.startsWith("v") || trimmed.startsWith("V")) {
            return trimmed.substring(1).trim();
        }
        return trimmed;
    }

    /**
     * 将版本号字符串解析为去除尾零的规范化点分整数段数组（零异常、长度受控）
     *
     * @param version 版本号字符串（支持可选 v/V 前缀）
     * @return 规范化整数段数组；格式非法或超长时返回 {@code null}
     */
    public static int[] parseCanonicalSegments(String version) {
        String cleaned = cleanVersion(version);
        if (cleaned.isEmpty() || cleaned.length() > MAX_VERSION_LENGTH) {
            return null;
        }
        if (!STRICT_VERSION_PATTERN.matcher(cleaned).matches()) {
            return null;
        }
        String[] parts = cleaned.split("\\.");
        int[] raw = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            raw[i] = Integer.parseInt(parts[i]);
        }
        // 剥离尾部多余的 0（保证 "1"、"1.0"、"1.0.0" 归一化为 [1]，"0.0" 归一化为 [0]）
        int effectiveLen = raw.length;
        while (effectiveLen > 1 && raw[effectiveLen - 1] == 0) {
            effectiveLen--;
        }
        return effectiveLen == raw.length ? raw : Arrays.copyOf(raw, effectiveLen);
    }

    /**
     * 判定请求版本与声明版本是否精确等价（基于规范化点分整数段比对）
     */
    public static boolean isVersionMatch(String requestVersion, String targetVersion) {
        int[] req = parseCanonicalSegments(requestVersion);
        int[] target = parseCanonicalSegments(targetVersion);
        if (req == null || target == null) {
            return false;
        }
        return Arrays.equals(req, target);
    }

    /**
     * 语义化版本数值比对（v1 大于 v2 返回正数，v1 小于 v2 返回负数，相等返回 0）
     *
     * @param v1 版本1
     * @param v2 版本2
     * @return 比较结果数值
     */
    public static int compareVersion(String v1, String v2) {
        int[] seg1 = parseCanonicalSegments(v1);
        int[] seg2 = parseCanonicalSegments(v2);
        if (seg1 != null && seg2 != null) {
            return compareSegments(seg1, seg2);
        }
        String s1 = cleanVersion(v1);
        String s2 = cleanVersion(v2);
        return s1.compareToIgnoreCase(s2);
    }

    private static int compareSegments(int[] a, int[] b) {
        int maxLen = Math.max(a.length, b.length);
        for (int i = 0; i < maxLen; i++) {
            int n1 = i < a.length ? a[i] : 0;
            int n2 = i < b.length ? b[i] : 0;
            int cmp = Integer.compare(n1, n2);
            if (cmp != 0) {
                return cmp;
            }
        }
        return 0;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        ApiVersionCondition that = (ApiVersionCondition) o;
        return Arrays.equals(this.canonicalSegments, that.canonicalSegments);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(this.canonicalSegments);
    }

    @Override
    public String toString() {
        return "[ApiVersion: " + version + "]";
    }
}
