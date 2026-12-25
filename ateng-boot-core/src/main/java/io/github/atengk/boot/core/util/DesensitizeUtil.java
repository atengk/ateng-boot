package io.github.atengk.boot.core.util;

/**
 * 敏感数据通用脱敏工具类
 * 基于 Zero-Bloat 原则提供高性能、纯 JDK 实现的全场景数据动态掩码能力
 *
 * @author Ateng
 * @since 2026-10-16
 */
public final class DesensitizeUtil {

    private static final char DEFAULT_MASK_CHAR = '*';
    private static final String DEFAULT_PASSWORD_MASK = "******";

    private DesensitizeUtil() {
    }

    /**
     * 通用字符串指定区间字符掩码
     *
     * @param str          待脱敏原始字符串
     * @param startInclude 掩码起始索引（包含，从 0 开始；小于 0 则自动按 0 处理）
     * @param endExclude   掩码结束索引（不包含；大于字符串长度则自动按长度处理）
     * @param maskChar     用于替换的掩码字符（如 '*'）
     * @return 脱敏后的字符串；若原始字符串为 null 则返回 null，若为空串返回空串
     */
    public static String mask(String str, int startInclude, int endExclude, char maskChar) {
        if (str == null) {
            return null;
        }
        int len = str.length();
        if (len == 0) {
            return "";
        }

        int start = Math.max(0, startInclude);
        int end = Math.min(len, endExclude);
        if (start >= end || start >= len) {
            return str;
        }

        char[] chars = str.toCharArray();
        for (int i = start; i < end; i++) {
            chars[i] = maskChar;
        }
        return new String(chars);
    }

    /**
     * 通用字符串指定区间字符掩码（默认使用 '*' 掩码字符）
     *
     * @param str          待脱敏原始字符串
     * @param startInclude 掩码起始索引（包含）
     * @param endExclude   掩码结束索引（不包含）
     * @return 脱敏后的字符串
     */
    public static String mask(String str, int startInclude, int endExclude) {
        return mask(str, startInclude, endExclude, DEFAULT_MASK_CHAR);
    }

    /**
     * 中文姓名脱敏（按 Unicode 码点索引切分，安全兼容 CJK 扩展区生僻字代理对）
     * 规则：单字姓名不脱敏；两字姓名脱敏后一字（如“张*”）；三字及以上保留首尾字，中间全部打码（如“李*四”、“诸**明”）
     *
     * @param name 中文姓名
     * @return 脱敏后的姓名
     */
    public static String chineseName(String name) {
        if (name == null || name.isEmpty()) {
            return name;
        }
        int cpCount = name.codePointCount(0, name.length());
        if (cpCount <= 1) {
            return name;
        }
        if (cpCount == 2) {
            return maskCodePoints(name, 1, 2, DEFAULT_MASK_CHAR);
        }
        return maskCodePoints(name, 1, cpCount - 1, DEFAULT_MASK_CHAR);
    }

    /**
     * 手机号码脱敏（保留前 3 位与后 4 位，中间打码；支持 {@code +区号-手机号} 或 {@code +区号 手机号} 国际格式）
     * 例如："13812345678" -> "138****5678"，"+86-13812345678" -> "+86-138****5678"
     *
     * @param phone 手机号码
     * @return 脱敏后的手机号码
     */
    public static String mobilePhone(String phone) {
        if (phone == null || phone.isEmpty()) {
            return phone;
        }
        if (phone.startsWith("+")) {
            int sep = phone.indexOf('-');
            if (sep < 0) {
                sep = phone.indexOf(' ');
            }
            if (sep > 1 && sep < phone.length() - 1) {
                return phone.substring(0, sep + 1) + maskLocalMobile(phone.substring(sep + 1));
            }
        }
        return maskLocalMobile(phone);
    }

    private static String maskLocalMobile(String phone) {
        int len = phone.length();
        if (len <= 1) {
            return String.valueOf(DEFAULT_MASK_CHAR);
        }
        if (len == 2) {
            return mask(phone, 1, 2);
        }
        if (len <= 7) {
            return mask(phone, 1, len - 1);
        }
        return mask(phone, 3, len - 4);
    }

    /**
     * 固定电话脱敏（有短横线时保留首个短横线及之前区号，主体保留后 2 位、中间打码；支持尾部 {@code -分机} 或 {@code #分机} 脱敏）
     * 例如："010-12345678" -> "010-******78"，"0755-88889999" -> "0755-******99"，"010-12345678-801" -> "010-******78-***"
     *
     * @param phone 固定电话
     * @return 脱敏后的固定电话
     */
    public static String fixedPhone(String phone) {
        if (phone == null || phone.isEmpty()) {
            return phone;
        }
        int len = phone.length();
        int firstHyphen = phone.indexOf('-');
        int extIndex = phone.indexOf('#');
        if (extIndex < 0 && firstHyphen > 0) {
            extIndex = phone.indexOf('-', firstHyphen + 1);
        }
        int mainEnd = extIndex > 0 ? extIndex : len;
        int start = firstHyphen > 0 ? firstHyphen + 1 : Math.min(4, mainEnd);
        int end = Math.max(start, mainEnd - 2);
        String maskedMain;
        if (start < end) {
            maskedMain = mask(phone.substring(0, mainEnd), start, end);
        } else if (mainEnd > 2) {
            maskedMain = mask(phone.substring(0, mainEnd), 1, mainEnd - 1);
        } else {
            maskedMain = mask(phone.substring(0, mainEnd), 0, mainEnd);
        }
        if (extIndex > 0 && extIndex + 1 < len) {
            return maskedMain + phone.charAt(extIndex) + mask(phone.substring(extIndex + 1), 0, len - extIndex - 1);
        }
        return extIndex > 0 ? maskedMain + phone.charAt(extIndex) : maskedMain;
    }

    /**
     * 身份证号码脱敏（保留前 6 位与后 4 位，中间打码）
     * 例如："110101199003072345" -> "110101********2345"
     *
     * @param idCard 身份证号码
     * @return 脱敏后的身份证号码
     */
    public static String idCard(String idCard) {
        if (idCard == null || idCard.isEmpty()) {
            return idCard;
        }
        int len = idCard.length();
        if (len <= 4) {
            return mask(idCard, 0, len);
        }
        if (len <= 10) {
            return mask(idCard, 2, len - 2);
        }
        return mask(idCard, 6, len - 4);
    }

    /**
     * 电子邮箱脱敏
     * 规则：保留前 1 位和 '@' 前最后 1 位，中间打码；用户名仅 1~2 位时仍保证至少 1 位掩码
     * 例如："zhangsan@example.com" -> "z******n@example.com"，"a@example.com" -> "*@example.com"
     *
     * @param email 电子邮箱
     * @return 脱敏后的电子邮箱
     */
    public static String email(String email) {
        if (email == null || email.isEmpty()) {
            return email;
        }
        int atIndex = email.indexOf('@');
        if (atIndex <= 0) {
            return email;
        }
        if (atIndex == 1) {
            return DEFAULT_MASK_CHAR + email.substring(atIndex);
        }
        if (atIndex == 2) {
            return mask(email, 1, 2);
        }
        return mask(email, 1, atIndex - 1);
    }

    /**
     * 银行卡号脱敏（保留前 6 位与后 4 位，中间打码）
     * 例如："6222021234567890123" -> "622202*********0123"
     *
     * @param card 银行卡号
     * @return 脱敏后的银行卡号
     */
    public static String bankCard(String card) {
        if (card == null || card.isEmpty()) {
            return card;
        }
        int len = card.length();
        if (len <= 4) {
            return mask(card, 0, len);
        }
        if (len <= 10) {
            return mask(card, 2, len - 2);
        }
        return mask(card, 6, len - 4);
    }

    /**
     * 密码脱敏（返回固定 6 位 '*'，防止暴露密码实际字符长度）
     *
     * @param password 原始密码
     * @return 脱敏后的密码占位符（默认 "******"）
     */
    public static String password(String password) {
        return password(password, DEFAULT_PASSWORD_MASK);
    }

    /**
     * 密码自定义占位符脱敏
     *
     * @param password 原始密码
     * @param mask     自定义密码掩码占位符（如 "######"）；若为 null 则使用默认 "******"
     * @return 脱敏后的密码占位符
     */
    public static String password(String password, String mask) {
        if (password == null) {
            return null;
        }
        if (password.isEmpty()) {
            return "";
        }
        return mask != null ? mask : DEFAULT_PASSWORD_MASK;
    }

    /**
     * 国内地址脱敏（按 Unicode 码点索引切分，安全兼容 CJK 扩展区字符）
     * 规则：保留前 6 位省市区信息，后续详细门牌号等长替换为 '*'；对于 <= 6 且 > 2 字符的短地址保留前 2 位；<= 2 字符则原样防御返回
     *
     * @param address 原始地址字符串
     * @return 脱敏后的地址字符串
     */
    public static String address(String address) {
        if (address == null || address.isEmpty()) {
            return address;
        }
        int cpCount = address.codePointCount(0, address.length());
        if (cpCount <= 2) {
            return address;
        }
        if (cpCount <= 6) {
            return maskCodePoints(address, 2, cpCount, DEFAULT_MASK_CHAR);
        }
        return maskCodePoints(address, 6, cpCount, DEFAULT_MASK_CHAR);
    }

    /**
     * 车牌号码脱敏
     * 规则：保留前 2 位（省份与代号，如“京A”）与后 2 位，中间字符等长替换为 '*'；穿透保留点号或短横线等间隔符；兼容 7 位传统车牌与 8 位新能源车牌
     *
     * @param carLicense 车牌号码
     * @return 脱敏后的车牌号码
     */
    public static String carLicense(String carLicense) {
        if (carLicense == null || carLicense.isEmpty()) {
            return carLicense;
        }
        int len = carLicense.length();
        if (len <= 4) {
            return carLicense;
        }
        char[] chars = carLicense.toCharArray();
        int start = 2;
        int end = len - 2;
        for (int i = start; i < end; i++) {
            char c = chars[i];
            if (c != '·' && c != '-' && c != ' ' && c != '.') {
                chars[i] = DEFAULT_MASK_CHAR;
            }
        }
        return new String(chars);
    }

    /**
     * IPv4 地址脱敏（默认掩码末位段）
     * 例如："192.168.1.100" -> "192.168.1.*"
     *
     * @param ip IPv4 地址字符串
     * @return 脱敏后的 IPv4 地址
     */
    public static String ipv4(String ip) {
        return ipv4(ip, false);
    }

    /**
     * IPv4 地址脱敏
     *
     * @param ip              IPv4 地址字符串
     * @param maskTwoSegments 是否掩码最后两段（true 为 192.168.*.*，false 为 192.168.1.*）
     * @return 脱敏后的 IPv4 地址
     */
    public static String ipv4(String ip, boolean maskTwoSegments) {
        if (ip == null || ip.isEmpty()) {
            return ip;
        }
        int dotCount = 0;
        int firstDot = -1;
        int secondDot = -1;
        int thirdDot = -1;
        int len = ip.length();
        for (int i = 0; i < len; i++) {
            if (ip.charAt(i) == '.') {
                dotCount++;
                if (firstDot < 0) {
                    firstDot = i;
                } else if (secondDot < 0) {
                    secondDot = i;
                } else if (thirdDot < 0) {
                    thirdDot = i;
                }
            }
        }
        if (dotCount != 3 || firstDot == 0 || thirdDot == len - 1) {
            return ip;
        }
        if (!maskTwoSegments) {
            return ip.substring(0, thirdDot + 1) + "*";
        }
        return ip.substring(0, secondDot + 1) + "*.*";
    }

    /**
     * IPv6 地址脱敏（兼容标准格式、{@code ::} 压缩形式、{@code ::ffff:x.x.x.x} IPv4 映射及 {@code %zone} 作用域标识）
     * 规则：
     * <ul>
     *     <li>标准与压缩 IPv6：保留首段与尾段，中间替换为 {@code ****}（如 {@code "2001:0db8:...:7334" -> "2001:****:7334"}、{@code "fe80::1%eth0" -> "fe80:****:1%eth0"}）</li>
     *     <li>前导压缩（如 {@code "::1"}）：输出 {@code "::****:1"}；全零地址 {@code "::"} 输出 {@code "::****"}</li>
     *     <li>IPv4 映射后缀（如 {@code "::ffff:192.168.1.100"}）：对 IPv4 段执行末段掩码（{@code "::ffff:192.168.1.*"}）</li>
     * </ul>
     *
     * @param ip IPv6 地址字符串
     * @return 脱敏后的 IPv6 地址
     */
    public static String ipv6(String ip) {
        if (ip == null || ip.isEmpty()) {
            return ip;
        }
        int zoneIdx = ip.indexOf('%');
        String core = zoneIdx >= 0 ? ip.substring(0, zoneIdx) : ip;
        String zoneSuffix = zoneIdx >= 0 ? ip.substring(zoneIdx) : "";
        int firstColon = core.indexOf(':');
        int lastColon = core.lastIndexOf(':');
        if (firstColon < 0 || lastColon <= firstColon) {
            return ip;
        }
        if ("::".equals(core)) {
            return "::****" + zoneSuffix;
        }
        String last = core.substring(lastColon + 1);
        if (last.indexOf('.') >= 0) {
            String maskedV4 = ipv4(last);
            String prefix = core.substring(0, lastColon + 1);
            if (prefix.startsWith("::")) {
                return prefix + maskedV4 + zoneSuffix;
            }
            String first = core.substring(0, firstColon);
            return first + ":****:" + maskedV4 + zoneSuffix;
        }
        if (core.startsWith("::")) {
            // 仅含单段前导压缩（如 ::1 本地环回）保持原样，多段前导压缩（如 ::1:2:3）脱敏中间段
            if (lastColon == 1) {
                return ip;
            }
            return "::****:" + last + zoneSuffix;
        }
        String first = core.substring(0, firstColon);
        if (last.isEmpty()) {
            return first + ":****::" + zoneSuffix;
        }
        return first + ":****:" + last + zoneSuffix;
    }

    /**
     * 统一社会信用代码脱敏
     * 规则：标准 18 位代码保留前 2 位登记管理部门与机构类别代码、后 4 位校验码，中间 12 位等长替换为 '*'；非 18 位短代码做防御性掩码
     * 例如："91110000MA001ABC12" -> "91************BC12"
     *
     * @param code 统一社会信用代码
     * @return 脱敏后的信用代码
     */
    public static String socialCreditCode(String code) {
        if (code == null || code.isEmpty()) {
            return code;
        }
        int len = code.length();
        if (len <= 2) {
            return mask(code, 0, len);
        }
        if (len <= 6) {
            return mask(code, 1, len - 1);
        }
        return mask(code, 2, len - 4);
    }

    /**
     * 统一社会信用代码脱敏（{@link #socialCreditCode(String)} 规范命名别名）
     * 规则：标准 18 位代码保留前 2 位登记管理部门与机构类别代码、后 4 位校验码，中间 12 位等长替换为 '*'
     * 例如："91110000MA001ABC12" -> "91************BC12"
     *
     * @param code 统一社会信用代码
     * @return 脱敏后的信用代码
     */
    public static String unifiedCreditCode(String code) {
        return socialCreditCode(code);
    }

    /**
     * 密钥 / AccessToken 脱敏
     * 规则：保留前 4 位与后 4 位，中间全部等长替换为 '*'；长度不足或等于 8 位时做全掩码
     * 例如："sk-proj-1234567890abcdef" -> "sk-p****************cdef"
     *
     * @param key 待脱敏的密钥明文
     * @return 脱敏后的密钥字符串
     */
    public static String secretKey(String key) {
        if (key == null || key.isEmpty()) {
            return key;
        }
        int len = key.length();
        if (len <= 8) {
            return mask(key, 0, len);
        }
        return mask(key, 4, len - 4);
    }

    /**
     * 护照号码脱敏
     * 规则：保留前 2 位与后 3 位，中间全部等长替换为 '*'；长度不足或等于 5 位时做防御性掩码
     * 例如："E12345678" -> "E1****678"
     *
     * @param passport 护照号码
     * @return 脱敏后的护照号码
     */
    public static String passport(String passport) {
        if (passport == null || passport.isEmpty()) {
            return passport;
        }
        int len = passport.length();
        if (len <= 5) {
            return mask(passport, 0, len);
        }
        return mask(passport, 2, len - 3);
    }

    /**
     * 字符串保留首尾指定位数，中间等长掩码
     * 契约：当保留字符数之和超过或等于原字符串长度（keepHead + keepTail >= length）时，原样防御返回
     *
     * @param str      原始字符串
     * @param keepHead 头部保留字符数（小于 0 按 0 处理）
     * @param keepTail 尾部保留字符数（小于 0 按 0 处理）
     * @param maskChar 用于替换的掩码字符
     * @return 脱敏后的字符串
     */
    public static String maskKeepHeadTail(String str, int keepHead, int keepTail, char maskChar) {
        if (str == null || str.isEmpty()) {
            return str;
        }
        int head = Math.max(0, keepHead);
        int tail = Math.max(0, keepTail);
        int len = str.length();
        if ((long) head + (long) tail >= len) {
            return str;
        }
        return mask(str, head, len - tail, maskChar);
    }

    /**
     * 字符串保留首尾指定位数，中间使用默认 '*' 掩码
     *
     * @param str      原始字符串
     * @param keepHead 头部保留字符数
     * @param keepTail 尾部保留字符数
     * @return 脱敏后的字符串
     */
    public static String maskKeepHeadTail(String str, int keepHead, int keepTail) {
        return maskKeepHeadTail(str, keepHead, keepTail, DEFAULT_MASK_CHAR);
    }

    /**
     * 字符串保留首尾指定位数，中间使用默认 '*' 掩码（{@link #maskKeepHeadTail(String, int, int)} 别名）
     *
     * @param str      原始字符串
     * @param keepHead 头部保留字符数
     * @param keepTail 尾部保留字符数
     * @return 脱敏后的字符串
     */
    public static String keepHeadAndTail(String str, int keepHead, int keepTail) {
        return maskKeepHeadTail(str, keepHead, keepTail);
    }

    /**
     * 字符串保留首尾指定位数，中间使用指定掩码字符（{@link #maskKeepHeadTail(String, int, int, char)} 别名）
     *
     * @param str      原始字符串
     * @param keepHead 头部保留字符数
     * @param keepTail 尾部保留字符数
     * @param maskChar 自定义掩码字符
     * @return 脱敏后的字符串
     */
    public static String keepHeadAndTail(String str, int keepHead, int keepTail, char maskChar) {
        return maskKeepHeadTail(str, keepHead, keepTail, maskChar);
    }

    /**
     * 字符串保留头部指定位数，后部全部掩码
     *
     * @param str      原始字符串
     * @param keepHead 头部保留字符数
     * @return 脱敏后的字符串
     */
    public static String maskKeepHead(String str, int keepHead) {
        return maskKeepHeadTail(str, keepHead, 0);
    }

    /**
     * 字符串保留尾部指定位数，前部全部掩码
     *
     * @param str      原始字符串
     * @param keepTail 尾部保留字符数
     * @return 脱敏后的字符串
     */
    public static String maskKeepTail(String str, int keepTail) {
        return maskKeepHeadTail(str, 0, keepTail);
    }

    private static String maskCodePoints(String str, int startCpInclude, int endCpExclude, char maskChar) {
        int cpCount = str.codePointCount(0, str.length());
        int start = Math.max(0, startCpInclude);
        int end = Math.min(cpCount, endCpExclude);
        if (start >= end || start >= cpCount) {
            return str;
        }
        int startCharIdx = str.offsetByCodePoints(0, start);
        int endCharIdx = str.offsetByCodePoints(startCharIdx, end - start);
        StringBuilder sb = new StringBuilder(str.length());
        sb.append(str, 0, startCharIdx);
        for (int i = start; i < end; i++) {
            sb.append(maskChar);
        }
        sb.append(str, endCharIdx, str.length());
        return sb.toString();
    }
}
