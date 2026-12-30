package io.github.atengk.boot.web.xss;

import org.springframework.web.util.HtmlUtils;

import java.util.Locale;

/**
 * XSS 跨站脚本安全清洗器
 * <p>
 * 提供纯 JDK 17 双轨无害化清洗能力：
 * 1. {@link XssMode#ESCAPE}：将 HTML 关键特殊字符转义为标准 HTML 实体；
 * 2. {@link XssMode#STRIP}：基于线性 O(N) 有界状态机 HTML Tokenizer 彻底剥离 script/style 块（含异常闭合变体）、
 *    HTML 注释（含 {@code --!>}）、处理指令、HTML 标签（含引号内 {@code >} 与未闭合畸形标签）及危险伪协议
 *    （{@code javascript:}、{@code vbscript:}、{@code data:}，防御控制字符与 HTML 字符实体混淆），彻底杜绝正则回溯与无界循环 DoS。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-27
 */
public class XssCleaner {

    /**
     * STRIP 模式最大多轮收敛次数上限，兼顾嵌套重构（如 {@code <scr<script>ipt>}）与严格线性 O(N) 上界
     */
    private static final int MAX_STRIP_PASSES = 6;

    /**
     * 伪协议前瞻扫描最大窗口字符数（防超长实体/控制符构造导致高开销）
     */
    private static final int MAX_PROTOCOL_LOOKAHEAD = 128;

    private static final String[] DANGEROUS_PROTOCOLS = {
            "javascript:",
            "vbscript:",
            "livescript:",
            "data:"
    };

    private final XssMode mode;

    public XssCleaner() {
        this(XssMode.ESCAPE);
    }

    public XssCleaner(XssMode mode) {
        this.mode = mode != null ? mode : XssMode.ESCAPE;
    }

    /**
     * 根据配置模式执行 XSS 安全清洗
     *
     * @param value 待清洗的原始字符串
     * @return 清洗后的安全字符串
     */
    public String clean(String value) {
        if (value == null || value.isEmpty()) {
            return value;
        }
        if (mode == XssMode.STRIP) {
            return strip(value);
        }
        return escape(value);
    }

    /**
     * 实体转义模式：将 HTML 关键特殊字符转义为 HTML 实体
     *
     * @param value 待转义的原始字符串
     * @return 转义后的安全字符串
     */
    public String escape(String value) {
        if (value == null || value.isEmpty()) {
            return value;
        }
        return HtmlUtils.htmlEscape(value);
    }

    /**
     * 标签剔除模式：依托线性有界状态机剥离 script/style 块、HTML 注释/处理指令/标签及危险伪协议
     *
     * @param value 待剔除标签的原始字符串
     * @return 剔除标签后的纯文本字符串
     */
    public String strip(String value) {
        if (value == null || value.isEmpty()) {
            return value;
        }
        String current = value;
        for (int pass = 0; pass < MAX_STRIP_PASSES; pass++) {
            String next = stripHtmlStructures(current);
            next = stripDangerousProtocols(next);
            if (next.equals(current)) {
                return next;
            }
            current = next;
        }
        // 超过最大收敛轮次仍发生嵌套重构（典型对抗构造）：执行一次兜底实体转义确保零残余可渲染向量
        String check = stripDangerousProtocols(stripHtmlStructures(current));
        if (!check.equals(current)) {
            return escape(check);
        }
        return current;
    }

    /**
     * 单遍线性 O(N) HTML 状态机：剥离注释、处理指令、声明、script/style 内容块以及普通/畸形未闭合标签
     * 常规数学比较（如 {@code 5 < 10 and 10 > 5}）因 {@code <} 后非标签起始字符将被原样保留
     */
    private static String stripHtmlStructures(String input) {
        int len = input.length();
        StringBuilder out = new StringBuilder(len);
        int i = 0;

        while (i < len) {
            char ch = input.charAt(i);
            if (ch != '<') {
                out.append(ch);
                i++;
                continue;
            }

            if (i + 1 >= len) {
                out.append(ch);
                break;
            }

            char next = input.charAt(i + 1);
            // 1. HTML 注释 <!-- ... --> 或浏览器宽容闭合 --!>
            if (next == '!' && i + 3 < len && input.charAt(i + 2) == '-' && input.charAt(i + 3) == '-') {
                i = skipHtmlComment(input, i + 4);
                continue;
            }
            // 2. CDATA 段 <![CDATA[ ... ]]>
            if (next == '!' && regionMatchesIgnoreCase(input, i + 2, "[CDATA[")) {
                int end = input.indexOf("]]>", i + 9);
                i = (end >= 0) ? (end + 3) : len;
                continue;
            }
            // 3. 处理指令 <? ... ?>
            if (next == '?') {
                int end = input.indexOf("?>", i + 2);
                if (end >= 0) {
                    i = end + 2;
                } else {
                    int gt = input.indexOf('>', i + 2);
                    i = (gt >= 0) ? (gt + 1) : len;
                }
                continue;
            }
            // 4. 声明标签 <!DOCTYPE ...> 或其它 <!...>
            if (next == '!') {
                i = skipTagBody(input, i + 2);
                continue;
            }
            // 5. 常规开标签 / 闭标签（<tag...>、</tag...>）：仅当 '<' 后紧跟 ASCII 字母或 '/' 且后续为字母
            if (isAsciiLetter(next) || (next == '/' && i + 2 < len && isAsciiLetter(input.charAt(i + 2)))) {
                boolean closing = (next == '/');
                int nameStart = closing ? (i + 2) : (i + 1);
                int nameEnd = nameStart;
                while (nameEnd < len && isTagNameChar(input.charAt(nameEnd))) {
                    nameEnd++;
                }
                String tagName = input.substring(nameStart, nameEnd).toLowerCase(Locale.ROOT);
                int afterTag = skipTagBody(input, nameEnd);
                // script / style 开标签（非自闭合）需连同其内部脚本文本一并清除至对应闭合标签（允许 </script > 等带空白或属性闭合变体）
                if (!closing && ("script".equals(tagName) || "style".equals(tagName)) && !isSelfClosingTag(input, nameEnd, afterTag)) {
                    i = skipRawTextElementContent(input, afterTag, tagName);
                } else {
                    i = afterTag;
                }
                continue;
            }

            // 非 HTML 标签起始（例如 "5 < 10"），保留原字符
            out.append(ch);
            i++;
        }

        return out.toString();
    }

    private static int skipHtmlComment(String input, int start) {
        int len = input.length();
        for (int i = start; i < len - 2; i++) {
            if (input.charAt(i) == '-' && input.charAt(i + 1) == '-') {
                if (input.charAt(i + 2) == '>') {
                    return i + 3;
                }
                if (input.charAt(i + 2) == '!' && i + 3 < len && input.charAt(i + 3) == '>') {
                    return i + 4;
                }
            }
        }
        // 未闭合注释丢弃至末尾，防止截断构造注入
        return len;
    }

    /**
     * 跳过标签内部属性体直至匹配的未引号包裹 '>'；未闭合标签丢弃至末尾
     */
    private static int skipTagBody(String input, int start) {
        int len = input.length();
        char quote = 0;
        for (int i = start; i < len; i++) {
            char c = input.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                }
            } else {
                if (c == '"' || c == '\'') {
                    quote = c;
                } else if (c == '>') {
                    return i + 1;
                }
            }
        }
        return len;
    }

    private static boolean isSelfClosingTag(String input, int nameEnd, int afterTag) {
        if (afterTag <= nameEnd || afterTag > input.length() || input.charAt(afterTag - 1) != '>') {
            return false;
        }
        int idx = afterTag - 2;
        while (idx >= nameEnd && Character.isWhitespace(input.charAt(idx))) {
            idx--;
        }
        return idx >= nameEnd && input.charAt(idx) == '/';
    }

    /**
     * 跳过 script / style 块内部全部文本，直到命中匹配的 {@code </script...>} / {@code </style...>}（或末尾）
     */
    private static int skipRawTextElementContent(String input, int start, String tagName) {
        int len = input.length();
        int tagLen = tagName.length();
        for (int i = start; i < len; i++) {
            if (input.charAt(i) == '<' && i + 2 + tagLen <= len && input.charAt(i + 1) == '/') {
                if (regionMatchesIgnoreCase(input, i + 2, tagName)) {
                    int boundaryIdx = i + 2 + tagLen;
                    if (boundaryIdx >= len) {
                        return len;
                    }
                    char boundary = input.charAt(boundaryIdx);
                    if (boundary == '>' || boundary == '/' || Character.isWhitespace(boundary)) {
                        return skipTagBody(input, boundaryIdx);
                    }
                }
            }
        }
        // 未闭合 script/style 块：彻底丢弃至末尾
        return len;
    }

    /**
     * 线性扫描并剔除危险伪协议（javascript: / vbscript: / livescript: / data:），
     * 同时穿透 ASCII 控制符、空白字符及十进制/十六进制/常见命名 HTML 实体混淆
     */
    private static String stripDangerousProtocols(String input) {
        int len = input.length();
        StringBuilder out = new StringBuilder(len);
        int i = 0;

        while (i < len) {
            char ch = input.charAt(i);
            if (mayStartProtocol(ch)) {
                int matchedEnd = matchDangerousProtocolEnd(input, i);
                if (matchedEnd > i) {
                    i = matchedEnd;
                    continue;
                }
            }
            out.append(ch);
            i++;
        }

        return out.toString();
    }

    private static boolean mayStartProtocol(char ch) {
        char lower = toAsciiLower(ch);
        return lower == 'j' || lower == 'v' || lower == 'l' || lower == 'd' || ch == '&';
    }

    /**
     * 在有界窗口内解码字符/HTML 实体并跳过控制符与空白，检测是否构成危险伪协议前缀
     *
     * @return 若命中返回跳过整个协议及冒号后的下标，否则返回 -1
     */
    private static int matchDangerousProtocolEnd(String input, int start) {
        int len = input.length();
        int limit = Math.min(len, start + MAX_PROTOCOL_LOOKAHEAD);
        StringBuilder decoded = new StringBuilder(16);
        int idx = start;
        boolean started = false;

        while (idx < limit && decoded.length() < 16) {
            int nextIdx;
            int codePoint;

            char c = input.charAt(idx);
            if (c == '&') {
                EntityDecode entity = decodeHtmlEntity(input, idx, limit);
                if (entity != null) {
                    codePoint = entity.codePoint;
                    nextIdx = entity.endIndex;
                } else {
                    codePoint = c;
                    nextIdx = idx + 1;
                }
            } else {
                codePoint = c;
                nextIdx = idx + 1;
            }

            if (isIgnorableProtocolNoise(codePoint)) {
                if (!started) {
                    // 不从前导空白/控制符处吞掉正常空格
                    return -1;
                }
                idx = nextIdx;
                continue;
            }

            started = true;
            char normalized = (codePoint <= 0x7F) ? toAsciiLower((char) codePoint) : 0;
            if (normalized == 0) {
                return -1;
            }
            decoded.append(normalized);
            idx = nextIdx;

            String prefix = decoded.toString();
            if (normalized == ':') {
                for (String proto : DANGEROUS_PROTOCOLS) {
                    if (proto.equals(prefix)) {
                        return idx;
                    }
                }
                return -1;
            }
            if (!isPrefixOfAnyProtocol(prefix)) {
                return -1;
            }
        }
        return -1;
    }

    private static boolean isPrefixOfAnyProtocol(String prefix) {
        for (String proto : DANGEROUS_PROTOCOLS) {
            if (proto.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isIgnorableProtocolNoise(int codePoint) {
        // ASCII 空白与控制字符（\0 ~ 0x20, DEL）及常见零宽字符
        return codePoint <= 0x20
                || codePoint == 0x7F
                || codePoint == 0x200B
                || codePoint == 0x200C
                || codePoint == 0x200D
                || codePoint == 0xFEFF;
    }

    /**
     * 解码单条十进制/十六进制或常用命名 HTML 字符引用（允许浏览器宽容缺省分号）
     */
    private static EntityDecode decodeHtmlEntity(String input, int ampIdx, int limit) {
        if (ampIdx + 2 >= limit) {
            return null;
        }
        char c1 = input.charAt(ampIdx + 1);
        if (c1 == '#') {
            int p = ampIdx + 2;
            boolean hex = false;
            if (p < limit && (input.charAt(p) == 'x' || input.charAt(p) == 'X')) {
                hex = true;
                p++;
            }
            int digitsStart = p;
            int value = 0;
            while (p < limit && (p - digitsStart) < 8) {
                int digit = hex ? Character.digit(input.charAt(p), 16) : Character.digit(input.charAt(p), 10);
                if (digit < 0) {
                    break;
                }
                value = value * (hex ? 16 : 10) + digit;
                if (value > 0x10FFFF) {
                    return null;
                }
                p++;
            }
            if (p == digitsStart) {
                return null;
            }
            if (p < limit && input.charAt(p) == ';') {
                p++;
            }
            return new EntityDecode(value, p);
        }
        // 常见用于构造伪协议的命名实体
        if (regionMatchesIgnoreCase(input, ampIdx + 1, "colon;")) {
            return new EntityDecode(':', ampIdx + 7);
        }
        if (regionMatchesIgnoreCase(input, ampIdx + 1, "tab;")) {
            return new EntityDecode('\t', ampIdx + 5);
        }
        if (regionMatchesIgnoreCase(input, ampIdx + 1, "newline;")) {
            return new EntityDecode('\n', ampIdx + 9);
        }
        return null;
    }

    private static boolean isAsciiLetter(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    private static boolean isTagNameChar(char c) {
        return isAsciiLetter(c) || (c >= '0' && c <= '9') || c == '-' || c == ':' || c == '_';
    }

    private static char toAsciiLower(char c) {
        return (c >= 'A' && c <= 'Z') ? (char) (c + 32) : c;
    }

    private static boolean regionMatchesIgnoreCase(String source, int offset, String target) {
        return source.regionMatches(true, offset, target, 0, target.length());
    }

    private record EntityDecode(int codePoint, int endIndex) {
    }

    public XssMode getMode() {
        return mode;
    }
}
