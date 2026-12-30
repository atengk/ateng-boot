package io.github.atengk.boot.core.util;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.LocalDate;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;

/**
 * 常用业务数据格式与字段合法性校验工具类
 * 基于纯 JDK 17 原生正则与算法实现，提供手机号、身份证（带加权模11校验码）、邮箱、IP、税号等高频编程式断言门面
 *
 * @author Ateng
 * @since 2026-10-17
 */
public final class ValidatorUtil {

    /**
     * 中国大陆 11 位手机号码正则 (13x ~ 19x)
     */
    public static final Pattern PATTERN_MOBILE = Pattern.compile("^1[3-9]\\d{9}$");

    /**
     * 中国大陆固定电话正则 (支持 3~4 位区号，7~8 位电话号码，带或不带短横线)
     */
    public static final Pattern PATTERN_TEL = Pattern.compile("^(?:0\\d{2,3}-?)?\\d{7,8}$");

    /**
     * 规范电子邮箱正则
     */
    public static final Pattern PATTERN_EMAIL = Pattern.compile("^[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}$");

    /**
     * IPv4 严格规范正则（0.0.0.0 ~ 255.255.255.255，禁止前导零以防八进制 SSRF 绕过）
     */
    public static final Pattern PATTERN_IPV4 = Pattern.compile(
            "^(?:(?:25[0-5]|2[0-4]\\d|1\\d{2}|[1-9]?\\d)\\.){3}(?:25[0-5]|2[0-4]\\d|1\\d{2}|[1-9]?\\d)$");

    /**
     * IPv6 RFC 4291 / RFC 5952 规范正则（兼容标准 8 组、任意位置 :: 压缩及 IPv4 映射后缀）
     */
    public static final Pattern PATTERN_IPV6 = Pattern.compile(
            "^(?:(?:[0-9a-fA-F]{1,4}:){7}[0-9a-fA-F]{1,4}"
                    + "|(?:[0-9a-fA-F]{1,4}:){1,7}:"
                    + "|(?:[0-9a-fA-F]{1,4}:){1,6}:[0-9a-fA-F]{1,4}"
                    + "|(?:[0-9a-fA-F]{1,4}:){1,5}(?::[0-9a-fA-F]{1,4}){1,2}"
                    + "|(?:[0-9a-fA-F]{1,4}:){1,4}(?::[0-9a-fA-F]{1,4}){1,3}"
                    + "|(?:[0-9a-fA-F]{1,4}:){1,3}(?::[0-9a-fA-F]{1,4}){1,4}"
                    + "|(?:[0-9a-fA-F]{1,4}:){1,2}(?::[0-9a-fA-F]{1,4}){1,5}"
                    + "|[0-9a-fA-F]{1,4}:(?::[0-9a-fA-F]{1,4}){1,6}"
                    + "|:(?:(?::[0-9a-fA-F]{1,4}){1,7}|:)"
                    + "|(?:[0-9a-fA-F]{1,4}:){6}(?:(?:25[0-5]|2[0-4]\\d|1\\d{2}|[1-9]?\\d)\\.){3}(?:25[0-5]|2[0-4]\\d|1\\d{2}|[1-9]?\\d)"
                    + "|(?:(?:[0-9a-fA-F]{1,4}:){0,5}[0-9a-fA-F]{1,4})?::(?:[0-9a-fA-F]{1,4}:){0,5}(?:(?:25[0-5]|2[0-4]\\d|1\\d{2}|[1-9]?\\d)\\.){3}(?:25[0-5]|2[0-4]\\d|1\\d{2}|[1-9]?\\d))$");

    /**
     * 中国车牌号正则 (含新能源车牌、民用、挂、学、警车牌)
     */
    public static final Pattern PATTERN_CAR_LICENSE = Pattern.compile("^[京津沪渝冀豫云辽黑湘皖鲁新苏浙赣鄂桂甘晋蒙陕吉闽贵粤青藏川宁琼使领][A-HJ-NP-Z][A-HJ-NP-Z0-9]{4,5}[A-HJ-NP-Z0-9挂学警港澳]$");

    /**
     * 纯中文字符正则
     */
    public static final Pattern PATTERN_CHINESE = Pattern.compile("^[\\u4e00-\\u9fa5]+$");

    /**
     * 统一社会信用代码正则 (18 位，GB 32100-2015，不含 I, O, Z, S, V)
     */
    public static final Pattern PATTERN_SOCIAL_CREDIT_CODE = Pattern.compile("^[0-9A-HJ-NPQRTUWXY]{2}\\d{6}[0-9A-HJ-NPQRTUWXY]{10}$");

    /**
     * HTTP / HTTPS 标准 URL 正则
     */
    public static final Pattern PATTERN_URL = Pattern.compile("^https?://[^\\s/$.?#].[^\\s]*$", Pattern.CASE_INSENSITIVE);

    /**
     * 18 位身份证前 17 位加权因子
     */
    private static final int[] ID_CARD_WEIGHTS = {7, 9, 10, 5, 8, 4, 2, 1, 6, 3, 7, 9, 10, 5, 8, 4, 2};

    /**
     * 18 位身份证模 11 余数对应的校验码字符 (余数 0~10)
     */
    private static final char[] ID_CARD_CHECK_CODES = {'1', '0', 'X', '9', '8', '7', '6', '5', '4', '3', '2'};

    /**
     * GB/T 2260 合法省级行政区划代码（含港澳台）
     */
    private static final Set<String> VALID_PROVINCE_CODES = Set.of(
            "11", "12", "13", "14", "15",
            "21", "22", "23",
            "31", "32", "33", "34", "35", "36", "37",
            "41", "42", "43", "44", "45", "46",
            "50", "51", "52", "53", "54",
            "61", "62", "63", "64", "65",
            "71", "81", "82", "83"
    );

    /**
     * GB 32100-2015 统一社会信用代码 31 字符表（排除 I、O、Z、S、V）
     */
    private static final String USCC_CHARS = "0123456789ABCDEFGHJKLMNPQRTUWXY";

    /**
     * GB 32100-2015 统一社会信用代码前 17 位加权因子（3^i mod 31）
     */
    private static final int[] USCC_WEIGHTS = {1, 3, 9, 27, 19, 26, 16, 17, 20, 29, 25, 13, 8, 24, 10, 30, 28};

    private ValidatorUtil() {
    }

    /**
     * 判断字符串是否匹配指定正则表达式
     *
     * @param pattern 预编译正则表达式
     * @param value   待校验字符序列
     * @return true 若匹配成功；若 pattern 或 value 为 null 则返回 false
     */
    public static boolean isMatch(Pattern pattern, CharSequence value) {
        if (pattern == null || value == null) {
            return false;
        }
        return pattern.matcher(value).matches();
    }

    /**
     * 判断是否为合法的中国大陆 11 位手机号码
     *
     * @param value 待校验字符序列
     * @return true 若符合手机号规则
     */
    public static boolean isMobile(CharSequence value) {
        return isMatch(PATTERN_MOBILE, value);
    }

    /**
     * 判断是否为合法的中国大陆固定电话
     *
     * @param value 待校验字符序列
     * @return true 若符合固定电话规则
     */
    public static boolean isTel(CharSequence value) {
        return isMatch(PATTERN_TEL, value);
    }

    /**
     * 判断是否为电话号码（手机号或固话）
     *
     * @param value 待校验字符序列
     * @return true 若符合手机号或固定电话规则
     */
    public static boolean isPhone(CharSequence value) {
        return isMobile(value) || isTel(value);
    }

    /**
     * 判断是否为合法的电子邮箱地址
     *
     * @param value 待校验字符序列
     * @return true 若符合电子邮箱规则
     */
    public static boolean isEmail(CharSequence value) {
        return isMatch(PATTERN_EMAIL, value);
    }

    /**
     * 判断是否为合法的 IPv4 地址
     *
     * @param value 待校验字符序列
     * @return true 若符合 IPv4 规范
     */
    public static boolean isIpv4(CharSequence value) {
        return isMatch(PATTERN_IPV4, value);
    }

    /**
     * 判断是否为合法的 IPv6 地址（基于 RFC 4291 / RFC 5952 状态机解析，支持任意合法 :: 压缩与 IPv4 映射后缀）
     *
     * @param value 待校验字符序列
     * @return true 若符合 IPv6 规范
     */
    public static boolean isIpv6(CharSequence value) {
        if (value == null) {
            return false;
        }
        String ip = value.toString();
        int len = ip.length();
        if (len < 2 || len > 45) {
            return false;
        }
        int doubleColonIdx = ip.indexOf("::");
        if (doubleColonIdx >= 0 && ip.indexOf("::", doubleColonIdx + 1) >= 0) {
            return false;
        }
        if (ip.contains(":::")) {
            return false;
        }
        if (doubleColonIdx < 0) {
            return parseIpv6Side(ip, false) == 8;
        }
        String left = ip.substring(0, doubleColonIdx);
        String right = ip.substring(doubleColonIdx + 2);
        if (left.startsWith(":") || left.endsWith(":") || right.startsWith(":") || right.endsWith(":")) {
            return false;
        }
        int leftGroups = left.isEmpty() ? 0 : parseIpv6Side(left, true);
        if (leftGroups < 0) {
            return false;
        }
        int rightGroups = right.isEmpty() ? 0 : parseIpv6Side(right, false);
        if (rightGroups < 0) {
            return false;
        }
        // :: 至少压缩 1 个 16-bit 组，因此左右总组数必须严格小于 8
        return leftGroups + rightGroups < 8;
    }

    private static int parseIpv6Side(String segment, boolean forbidIpv4Suffix) {
        String[] parts = segment.split(":", -1);
        int groupCount = 0;
        for (int i = 0; i < parts.length; i++) {
            String part = parts[i];
            if (part.isEmpty()) {
                return -1;
            }
            if (part.indexOf('.') >= 0) {
                if (forbidIpv4Suffix || i != parts.length - 1 || !isIpv4(part)) {
                    return -1;
                }
                groupCount += 2;
            } else {
                if (part.length() > 4 || !isHexDigits(part)) {
                    return -1;
                }
                groupCount++;
            }
            if (groupCount > 8) {
                return -1;
            }
        }
        return groupCount;
    }

    private static boolean isHexDigits(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!hex) {
                return false;
            }
        }
        return true;
    }

    /**
     * 判断是否为合法的 IP 地址（IPv4 或 IPv6）
     *
     * @param value 待校验字符序列
     * @return true 若为合法 IP 地址
     */
    public static boolean isIp(CharSequence value) {
        return isIpv4(value) || isIpv6(value);
    }

    /**
     * 判断是否为中国车牌号码（含新能源车牌）
     *
     * @param value 待校验字符序列
     * @return true 若符合车牌规则
     */
    public static boolean isCarLicense(CharSequence value) {
        return isMatch(PATTERN_CAR_LICENSE, value);
    }

    /**
     * 判断字符串是否全部由纯中文字符组成
     *
     * @param value 待校验字符序列
     * @return true 若全部为中文字符
     */
    public static boolean isChinese(CharSequence value) {
        return isMatch(PATTERN_CHINESE, value);
    }

    /**
     * 判断是否为合法的 18 位统一社会信用代码（严格执行 GB 32100-2015 字符集与模 31 加权校验位算法）
     *
     * @param value 待校验字符序列
     * @return true 若通过格式与模 31 校验位完整校验
     */
    public static boolean isSocialCreditCode(CharSequence value) {
        if (!isMatch(PATTERN_SOCIAL_CREDIT_CODE, value)) {
            return false;
        }
        int sum = 0;
        for (int i = 0; i < 17; i++) {
            int codeVal = USCC_CHARS.indexOf(value.charAt(i));
            if (codeVal < 0) {
                return false;
            }
            sum += codeVal * USCC_WEIGHTS[i];
        }
        int checkIndex = (31 - (sum % 31)) % 31;
        return value.charAt(17) == USCC_CHARS.charAt(checkIndex);
    }

    /**
     * 判断是否为以 http:// 或 https:// 开头的合法网络 URL（校验 RFC 3986 URI 结构、合法主机名/IPv6 与端口范围）
     *
     * @param value 待校验字符序列
     * @return true 若符合 HTTP/HTTPS URL 规范
     */
    public static boolean isUrl(CharSequence value) {
        if (value == null) {
            return false;
        }
        String raw = value.toString();
        if (raw.isEmpty() || !isMatch(PATTERN_URL, raw)) {
            return false;
        }
        URI uri;
        try {
            uri = new URI(raw);
        } catch (URISyntaxException ex) {
            return false;
        }
        String scheme = uri.getScheme();
        if (scheme == null) {
            return false;
        }
        String lowerScheme = scheme.toLowerCase(Locale.ROOT);
        if (!"http".equals(lowerScheme) && !"https".equals(lowerScheme)) {
            return false;
        }
        String host = uri.getHost();
        if (host == null || host.isEmpty()) {
            return false;
        }
        int port = uri.getPort();
        if (port != -1 && (port < 1 || port > 65535)) {
            return false;
        }
        if (host.startsWith("[") && host.endsWith("]")) {
            return isIpv6(host.substring(1, host.length() - 1));
        }
        if (host.startsWith(".") || host.endsWith(".") || host.contains("..")) {
            return false;
        }
        String[] labels = host.split("\\.", -1);
        for (String label : labels) {
            if (label.isEmpty() || label.length() > 63 || label.startsWith("-") || label.endsWith("-")) {
                return false;
            }
            for (int i = 0; i < label.length(); i++) {
                char c = label.charAt(i);
                boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                        || (c >= '0' && c <= '9') || c == '-';
                if (!ok) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * 高精度校验中国居民身份证号码合法性
     * 支持 18 位身份证权威加权模 11 算法 (ISO 7064:1983.MOD 11-2) 与出生日期真实性校验，兼容 15 位老身份证
     *
     * @param idCard 待校验身份证号码
     * @return true 若通过完整校验
     */
    public static boolean isIdCard(CharSequence idCard) {
        if (idCard == null) {
            return false;
        }
        String str = idCard.toString().trim();
        int len = str.length();

        if (len == 18) {
            return validate18IdCard(str);
        } else if (len == 15) {
            return validate15IdCard(str);
        }
        return false;
    }

    private static boolean validate18IdCard(String idCard) {
        // 1. 前 17 位必须全为 ASCII 数字，末位可为 ASCII 数字或 X/x
        for (int i = 0; i < 17; i++) {
            if (!isAsciiDigit(idCard.charAt(i))) {
                return false;
            }
        }
        char lastChar = Character.toUpperCase(idCard.charAt(17));
        if (!isAsciiDigit(lastChar) && lastChar != 'X') {
            return false;
        }
        // 2. 校验前 2 位省级行政区划代码（GB/T 2260）
        if (!VALID_PROVINCE_CODES.contains(idCard.substring(0, 2))) {
            return false;
        }

        // 3. 出生日期真实性验证 (yyyyMMdd)
        try {
            int year = Integer.parseInt(idCard.substring(6, 10));
            int month = Integer.parseInt(idCard.substring(10, 12));
            int day = Integer.parseInt(idCard.substring(12, 14));

            int currentYear = LocalDate.now().getYear();
            if (year < 1900 || year > currentYear) {
                return false;
            }
            LocalDate birthDate = LocalDate.of(year, month, day);
            if (birthDate.isAfter(LocalDate.now())) {
                return false;
            }
        } catch (Exception ex) {
            return false;
        }

        // 4. ISO 7064:1983.MOD 11-2 加权模 11 校验码算法
        int sum = 0;
        for (int i = 0; i < 17; i++) {
            sum += (idCard.charAt(i) - '0') * ID_CARD_WEIGHTS[i];
        }
        int remainder = sum % 11;
        char expectedCheckCode = ID_CARD_CHECK_CODES[remainder];

        return lastChar == expectedCheckCode;
    }

    private static boolean validate15IdCard(String idCard) {
        for (int i = 0; i < 15; i++) {
            if (!isAsciiDigit(idCard.charAt(i))) {
                return false;
            }
        }
        if (!VALID_PROVINCE_CODES.contains(idCard.substring(0, 2))) {
            return false;
        }
        try {
            int year = 1900 + Integer.parseInt(idCard.substring(6, 8));
            int month = Integer.parseInt(idCard.substring(8, 10));
            int day = Integer.parseInt(idCard.substring(10, 12));
            LocalDate.of(year, month, day);
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    private static boolean isAsciiDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static volatile jakarta.validation.ValidatorFactory defaultValidatorFactory;
    private static volatile jakarta.validation.Validator defaultValidator;
    private static final ReentrantLock LOCK = new ReentrantLock();

    /**
     * 获取受管或默认的 Jakarta Validator 实例
     * 优先从已初始化的 Spring 上下文中获取 Spring 受管 Validator；若未处于 Spring 容器或容器中无该 Bean，
     * 则延迟创建并复用标准单例工厂（兼容无 EL 依赖时的 Hibernate Validator 降级构建）
     *
     * @return Validator 校验器实例
     */
    public static jakarta.validation.Validator getValidator() {
        if (SpringUtil.isInitialized()) {
            try {
                jakarta.validation.Validator springValidator = SpringUtil.getBean(jakarta.validation.Validator.class);
                if (springValidator != null) {
                    return springValidator;
                }
            } catch (RuntimeException ignored) {
                // 容器中未注册 Validator Bean 或上下文已关闭，回退至单例工厂
            }
        }
        jakarta.validation.Validator cached = defaultValidator;
        if (cached != null) {
            return cached;
        }
        LOCK.lock();
        try {
            if (defaultValidator == null) {
                jakarta.validation.ValidatorFactory factory = buildFallbackValidatorFactory();
                defaultValidatorFactory = factory;
                defaultValidator = factory.getValidator();
            }
            return defaultValidator;
        } finally {
            if (LOCK.isHeldByCurrentThread()) {
                LOCK.unlock();
            }
        }
    }

    private static jakarta.validation.ValidatorFactory buildFallbackValidatorFactory() {
        try {
            return jakarta.validation.Validation.buildDefaultValidatorFactory();
        } catch (RuntimeException | LinkageError ex) {
            // 若类路径缺失 jakarta.el 依赖，尝试通过 Hibernate Validator 的 ParameterMessageInterpolator 无 EL 降级构建
            try {
                jakarta.validation.Configuration<?> configuration = jakarta.validation.Validation.byDefaultProvider().configure();
                Class<?> interpolatorClass = Class.forName("org.hibernate.validator.messageinterpolation.ParameterMessageInterpolator");
                jakarta.validation.MessageInterpolator interpolator =
                        (jakarta.validation.MessageInterpolator) interpolatorClass.getDeclaredConstructor().newInstance();
                configuration.messageInterpolator(interpolator);
                return configuration.buildValidatorFactory();
            } catch (Exception fallbackEx) {
                ex.addSuppressed(fallbackEx);
                throw ex;
            }
        }
    }

    /**
     * 编程式整对象 JSR-303 校验并执行快速失败断言
     * 若对象校验不通过，直接截取第一条违规信息抛出 BusinessException(400, message)
     *
     * @param <T>    待校验对象类型
     * @param object 待校验对象实体
     * @param groups 可选校验分组
     * @throws io.github.atengk.boot.core.exception.BusinessException 当对象为 null 或存在字段违规时抛出
     */
    public static <T> void validate(T object, Class<?>... groups) {
        if (object == null) {
            throw new io.github.atengk.boot.core.exception.BusinessException(
                    io.github.atengk.boot.core.code.CommonResultCode.BAD_REQUEST.getCode(),
                    "待校验对象不能为 null"
            );
        }
        java.util.Set<jakarta.validation.ConstraintViolation<T>> violations = validateResult(object, groups);
        if (!violations.isEmpty()) {
            String message = violations.iterator().next().getMessage();
            throw new io.github.atengk.boot.core.exception.BusinessException(
                    io.github.atengk.boot.core.code.CommonResultCode.BAD_REQUEST.getCode(),
                    message
            );
        }
    }

    /**
     * 编程式整对象 JSR-303 校验并返回全部违规集合
     *
     * @param <T>    待校验对象类型
     * @param object 待校验对象实体
     * @param groups 可选校验分组
     * @return 违规信息集合，若无违规则返回空集合
     */
    public static <T> java.util.Set<jakarta.validation.ConstraintViolation<T>> validateResult(T object, Class<?>... groups) {
        if (object == null) {
            return java.util.Collections.emptySet();
        }
        jakarta.validation.Validator validator = getValidator();
        if (validator == null) {
            return java.util.Collections.emptySet();
        }
        return validator.validate(object, groups);
    }

    /**
     * 编程式单属性 JSR-303 校验并执行快速失败断言
     *
     * @param <T>          待校验对象类型
     * @param object       待校验对象实体
     * @param propertyName 待校验属性名
     * @param groups       可选校验分组
     * @throws io.github.atengk.boot.core.exception.BusinessException 当对象为 null 或属性违规时抛出
     */
    public static <T> void validateProperty(T object, String propertyName, Class<?>... groups) {
        if (object == null) {
            throw new io.github.atengk.boot.core.exception.BusinessException(
                    io.github.atengk.boot.core.code.CommonResultCode.BAD_REQUEST.getCode(),
                    "待校验对象不能为 null"
            );
        }
        if (propertyName == null || propertyName.isBlank()) {
            throw new io.github.atengk.boot.core.exception.BusinessException(
                    io.github.atengk.boot.core.code.CommonResultCode.BAD_REQUEST.getCode(),
                    "待校验属性名 propertyName 不能为空"
            );
        }
        jakarta.validation.Validator validator = getValidator();
        if (validator == null) {
            return;
        }
        java.util.Set<jakarta.validation.ConstraintViolation<T>> violations = validator.validateProperty(object, propertyName, groups);
        if (!violations.isEmpty()) {
            String message = violations.iterator().next().getMessage();
            throw new io.github.atengk.boot.core.exception.BusinessException(
                    io.github.atengk.boot.core.code.CommonResultCode.BAD_REQUEST.getCode(),
                    message
            );
        }
    }
}
