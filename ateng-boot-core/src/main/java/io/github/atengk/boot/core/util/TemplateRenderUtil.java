package io.github.atengk.boot.core.util;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 纯 JDK 17 零外部依赖防注入占位符模板渲染与分通道转义工具类
 * 支持扁平命名占位符 {@code ${var}} 单趟线性安全渲染、引用变量提取（{@link #extractVariables}）及
 * 缺失变量策略（{@link MissingVariableStrategy}）；严格锁定安全边界（禁止 {@code '.'} 路径反射访问与 {@code $!{}} 默认裸输出），
 * 并内建覆盖纯文本、邮件头防 CRLF、HTML 防 XSS、Markdown 与短信通道的分通道防注入转义器
 *
 * @author Ateng
 * @since 2026-12-09
 */
public final class TemplateRenderUtil {

    private static final Pattern MARKDOWN_DANGEROUS_PROTOCOL_PATTERN = Pattern.compile(
            "(?i)(?<![a-zA-Z0-9+.-])("
                    + "j[\\t\\r\\n]*a[\\t\\r\\n]*v[\\t\\r\\n]*a[\\t\\r\\n]*s[\\t\\r\\n]*c[\\t\\r\\n]*r[\\t\\r\\n]*i[\\t\\r\\n]*p[\\t\\r\\n]*t"
                    + "|v[\\t\\r\\n]*b[\\t\\r\\n]*s[\\t\\r\\n]*c[\\t\\r\\n]*r[\\t\\r\\n]*i[\\t\\r\\n]*p[\\t\\r\\n]*t"
                    + "|d[\\t\\r\\n]*a[\\t\\r\\n]*t[\\t\\r\\n]*a"
                    + "|f[\\t\\r\\n]*i[\\t\\r\\n]*l[\\t\\r\\n]*e"
                    + ")[\\t\\r\\n ]*:"
    );

    private static final Pattern MARKDOWN_MENTION_PATTERN = Pattern.compile(
            "(?<![a-zA-Z0-9._%+-])@(?=\\S)"
    );

    private TemplateRenderUtil() {
    }

    /**
     * 模板缺失变量（键不存在或对应值为 {@code null}）处理策略
     */
    public enum MissingVariableStrategy {
        /**
         * 严格模式（默认）：发现缺失或空值占位符立即抛出 {@link IllegalArgumentException}
         */
        STRICT,
        /**
         * 置空模式：缺失或空值占位符替换为空字符串 {@code ""}
         */
        EMPTY,
        /**
         * 保留模式：缺失或空值占位符保留原样字面量（如 {@code ${var}}）
         */
        KEEP
    }

    /**
     * 分通道变量值安全转义预设模式
     */
    public enum ChannelEscapeMode {
        /**
         * 纯文本通道：变量值原样输出，不执行转义
         */
        PLAIN_TEXT,
        /**
         * 邮件头通道：默认严格拦截换行与控制字符（防 CRLF 头注入），可选降级清洗为空格
         */
        EMAIL_HEADER,
        /**
         * HTML 通道：剥离 NUL 并执行标准 HTML 实体转义（防 XSS 注入）
         */
        HTML,
        /**
         * Markdown 通道：转义控制字符并支持危险协议净化与群提及中和
         */
        MARKDOWN,
        /**
         * 短信通道：支持签名括号替换与控制换行剥离清洗
         */
        SMS
    }

    /**
     * 不可变模板渲染与分通道防注入配置选项
     */
    public static final class RenderOptions {

        private static final RenderOptions DEFAULTS = builder().build();

        private final ChannelEscapeMode channelEscapeMode;
        private final MissingVariableStrategy missingVariableStrategy;
        private final boolean rejectEmailHeaderCrlf;
        private final boolean escapeMarkdownMentions;
        private final boolean sanitizeMarkdownDangerousProtocols;
        private final boolean escapeSmsSignatureBrackets;
        private final boolean stripSmsControlNewlines;

        private RenderOptions(Builder builder) {
            this.channelEscapeMode = builder.channelEscapeMode != null
                    ? builder.channelEscapeMode : ChannelEscapeMode.PLAIN_TEXT;
            this.missingVariableStrategy = builder.missingVariableStrategy != null
                    ? builder.missingVariableStrategy : MissingVariableStrategy.STRICT;
            this.rejectEmailHeaderCrlf = builder.rejectEmailHeaderCrlf;
            this.escapeMarkdownMentions = builder.escapeMarkdownMentions;
            this.sanitizeMarkdownDangerousProtocols = builder.sanitizeMarkdownDangerousProtocols;
            this.escapeSmsSignatureBrackets = builder.escapeSmsSignatureBrackets;
            this.stripSmsControlNewlines = builder.stripSmsControlNewlines;
        }

        /**
         * 获取默认渲染选项（{@code PLAIN_TEXT} + {@code STRICT}，全部安全守卫默认开启）
         *
         * @return 默认不可变 {@link RenderOptions}
         */
        public static RenderOptions defaults() {
            return DEFAULTS;
        }

        /**
         * 按指定通道模式与默认严格缺失策略构造渲染选项
         *
         * @param channelEscapeMode 通道转义模式（为空时回退 {@link ChannelEscapeMode#PLAIN_TEXT}）
         * @return 不可变 {@link RenderOptions}
         */
        public static RenderOptions of(ChannelEscapeMode channelEscapeMode) {
            return builder().channelEscapeMode(channelEscapeMode).build();
        }

        /**
         * 按指定通道模式与缺失策略构造渲染选项
         *
         * @param channelEscapeMode       通道转义模式
         * @param missingVariableStrategy 缺失变量策略
         * @return 不可变 {@link RenderOptions}
         */
        public static RenderOptions of(ChannelEscapeMode channelEscapeMode,
                                       MissingVariableStrategy missingVariableStrategy) {
            return builder()
                    .channelEscapeMode(channelEscapeMode)
                    .missingVariableStrategy(missingVariableStrategy)
                    .build();
        }

        /**
         * 创建链式配置构建器
         *
         * @return {@link Builder}
         */
        public static Builder builder() {
            return new Builder();
        }

        public ChannelEscapeMode getChannelEscapeMode() {
            return channelEscapeMode;
        }

        public MissingVariableStrategy getMissingVariableStrategy() {
            return missingVariableStrategy;
        }

        public boolean isRejectEmailHeaderCrlf() {
            return rejectEmailHeaderCrlf;
        }

        public boolean isEscapeMarkdownMentions() {
            return escapeMarkdownMentions;
        }

        public boolean isSanitizeMarkdownDangerousProtocols() {
            return sanitizeMarkdownDangerousProtocols;
        }

        public boolean isEscapeSmsSignatureBrackets() {
            return escapeSmsSignatureBrackets;
        }

        public boolean isStripSmsControlNewlines() {
            return stripSmsControlNewlines;
        }

        /**
         * {@link RenderOptions} 链式构建器
         */
        public static final class Builder {

            private ChannelEscapeMode channelEscapeMode = ChannelEscapeMode.PLAIN_TEXT;
            private MissingVariableStrategy missingVariableStrategy = MissingVariableStrategy.STRICT;
            private boolean rejectEmailHeaderCrlf = true;
            private boolean escapeMarkdownMentions = true;
            private boolean sanitizeMarkdownDangerousProtocols = true;
            private boolean escapeSmsSignatureBrackets = true;
            private boolean stripSmsControlNewlines = true;

            private Builder() {
            }

            public Builder channelEscapeMode(ChannelEscapeMode channelEscapeMode) {
                if (channelEscapeMode != null) {
                    this.channelEscapeMode = channelEscapeMode;
                }
                return this;
            }

            public Builder missingVariableStrategy(MissingVariableStrategy missingVariableStrategy) {
                if (missingVariableStrategy != null) {
                    this.missingVariableStrategy = missingVariableStrategy;
                }
                return this;
            }

            public Builder rejectEmailHeaderCrlf(boolean rejectEmailHeaderCrlf) {
                this.rejectEmailHeaderCrlf = rejectEmailHeaderCrlf;
                return this;
            }

            public Builder escapeMarkdownMentions(boolean escapeMarkdownMentions) {
                this.escapeMarkdownMentions = escapeMarkdownMentions;
                return this;
            }

            public Builder sanitizeMarkdownDangerousProtocols(boolean sanitizeMarkdownDangerousProtocols) {
                this.sanitizeMarkdownDangerousProtocols = sanitizeMarkdownDangerousProtocols;
                return this;
            }

            public Builder escapeSmsSignatureBrackets(boolean escapeSmsSignatureBrackets) {
                this.escapeSmsSignatureBrackets = escapeSmsSignatureBrackets;
                return this;
            }

            public Builder stripSmsControlNewlines(boolean stripSmsControlNewlines) {
                this.stripSmsControlNewlines = stripSmsControlNewlines;
                return this;
            }

            public RenderOptions build() {
                return new RenderOptions(this);
            }
        }
    }

    /**
     * 使用默认配置（{@link ChannelEscapeMode#PLAIN_TEXT} 与 {@link MissingVariableStrategy#STRICT}）渲染模板
     *
     * @param template  待渲染模板字符串
     * @param variables 变量字典（允许为空，仍执行语法边界与缺失校验）
     * @return 渲染结果；模板为 {@code null} 时返回 {@code null}
     */
    public static String render(String template, Map<String, ?> variables) {
        return render(template, variables, RenderOptions.defaults());
    }

    /**
     * 使用指定通道防注入模式与默认严格缺失策略渲染模板
     *
     * @param template    待渲染模板字符串
     * @param variables   变量字典
     * @param channelMode 通道防注入转义模式
     * @return 渲染结果；模板为 {@code null} 时返回 {@code null}
     */
    public static String render(String template, Map<String, ?> variables, ChannelEscapeMode channelMode) {
        return render(template, variables, RenderOptions.of(channelMode));
    }

    /**
     * 使用指定通道防注入模式与缺失变量策略渲染模板
     *
     * @param template        待渲染模板字符串
     * @param variables       变量字典
     * @param channelMode     通道防注入转义模式
     * @param missingStrategy 缺失变量处理策略
     * @return 渲染结果；模板为 {@code null} 时返回 {@code null}
     */
    public static String render(String template,
                                Map<String, ?> variables,
                                ChannelEscapeMode channelMode,
                                MissingVariableStrategy missingStrategy) {
        return render(template, variables, RenderOptions.of(channelMode, missingStrategy));
    }

    /**
     * 基于完整 {@link RenderOptions} 执行单趟线性防注入模板渲染
     * <p>
     * 安全边界：
     * <ul>
     *     <li>严格禁止使用 {@code .} 路径访问或反射 getter 调用（如 {@code ${user.name}}）；</li>
     *     <li>严格禁止默认裸输出指令 {@code $!{...}}；</li>
     *     <li>变量值在替换后永不回溯二次解析，彻底免疫二阶模板注入；</li>
     *     <li>支持 {@code \${var}} 转义输出字面占位符及 {@code \\${var}} 输出字面反斜杠后继续插值。</li>
     * </ul>
     *
     * @param template  待渲染模板字符串
     * @param variables 变量字典
     * @param options   渲染配置（为空时采用默认配置）
     * @return 渲染结果；模板为 {@code null} 时返回 {@code null}
     * @throws IllegalArgumentException 遇到禁用语法、非法变量名、缺失必填变量或邮件头 CRLF 注入时抛出
     */
    public static String render(String template, Map<String, ?> variables, RenderOptions options) {
        if (template == null) {
            return null;
        }
        if (template.isEmpty()) {
            return "";
        }
        RenderOptions effectiveOptions = options != null ? options : RenderOptions.defaults();
        Map<String, ?> safeVars = variables != null ? variables : Collections.emptyMap();
        StringBuilder out = new StringBuilder(template.length() + 32);
        scanTemplate(template, safeVars, effectiveOptions, out, null);
        return out.toString();
    }

    /**
     * 提取模板中全部显式声明的合法扁平占位符变量名（保持声明顺序，自动去重）
     * <p>同步执行防反射、禁裸输出与合法标识符前置校验；转义字面量 {@code \${var}} 不会被提取。</p>
     *
     * @param template 待分析模板字符串
     * @return 不可变有序变量名集合；入参为 {@code null} 或空串时返回空集合
     * @throws IllegalArgumentException 模板内含 {@code .} 反射路径、{@code $!{...}} 裸输出或非法占位符时抛出
     */
    public static Set<String> extractVariables(String template) {
        if (template == null || template.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> vars = new LinkedHashSet<>();
        scanTemplate(template, Collections.emptyMap(), RenderOptions.defaults(), null, vars);
        return Collections.unmodifiableSet(vars);
    }

    /**
     * 按指定通道预设转义单个变量值
     *
     * @param value       原始字符串值
     * @param channelMode 通道转义模式
     * @return 清洗/转义后的字符串；入参为 {@code null} 时返回 {@code null}
     */
    public static String escapeValue(String value, ChannelEscapeMode channelMode) {
        return escapeValue(value, RenderOptions.of(channelMode));
    }

    /**
     * 按完整渲染选项转义单个变量值
     *
     * @param value   原始字符串值
     * @param options 渲染选项（为空时按 {@link ChannelEscapeMode#PLAIN_TEXT} 原样返回）
     * @return 清洗/转义后的字符串；入参为 {@code null} 时返回 {@code null}
     */
    public static String escapeValue(String value, RenderOptions options) {
        if (value == null) {
            return null;
        }
        RenderOptions effectiveOptions = options != null ? options : RenderOptions.defaults();
        return switch (effectiveOptions.getChannelEscapeMode()) {
            case PLAIN_TEXT -> value;
            case EMAIL_HEADER -> escapeEmailHeader(value, effectiveOptions.isRejectEmailHeaderCrlf());
            case HTML -> escapeHtml(value);
            case MARKDOWN -> escapeMarkdown(value, effectiveOptions);
            case SMS -> escapeSms(value, effectiveOptions);
        };
    }

    private static void scanTemplate(String template,
                                     Map<String, ?> variables,
                                     RenderOptions options,
                                     StringBuilder out,
                                     Set<String> extractedVars) {
        int len = template.length();
        boolean renderMode = out != null;
        boolean noMoreClosingBrace = false;
        int i = 0;

        while (i < len) {
            char c = template.charAt(i);

            // 1. 连续反斜杠奇偶转义处理：\${...}、\\${...}、\\\${...} 等，仅转义占位符前缀，不跨段吞噬后续占位符
            if (c == '\\') {
                int bsEnd = i;
                while (bsEnd < len && template.charAt(bsEnd) == '\\') {
                    bsEnd++;
                }
                int prefixLen = placeholderPrefixLength(template, bsEnd);
                if (prefixLen > 0) {
                    int bsCount = bsEnd - i;
                    int literalBackslashes = bsCount / 2;
                    if (renderMode) {
                        for (int k = 0; k < literalBackslashes; k++) {
                            out.append('\\');
                        }
                    }
                    if ((bsCount & 1) == 1) {
                        // 奇数个反斜杠：最后一个反斜杠转义紧随的 "${" 或 "$!{" 为字面量，不吞噬后续文本
                        if (renderMode) {
                            out.append(template, bsEnd, bsEnd + prefixLen);
                        }
                        i = bsEnd + prefixLen;
                    } else {
                        // 偶数个反斜杠：全部配对为字面反斜杠，保留紧随的占位符交由下一轮正常解析
                        i = bsEnd;
                    }
                    continue;
                }
                if (renderMode) {
                    out.append(template, i, bsEnd);
                }
                i = bsEnd;
                continue;
            }

            // 2. 占位符起点检测（noMoreClosingBrace 守卫确保未闭合 "${" 场景严格 O(N) 线性扫描，杜绝 O(N^2) DoS）
            if (c == '$' && !noMoreClosingBrace) {
                // 2.1 严格拦截 $!{...} 裸输出指令
                if (i + 2 < len && template.charAt(i + 1) == '!' && template.charAt(i + 2) == '{') {
                    int closeIdx = template.indexOf('}', i + 3);
                    if (closeIdx >= 0) {
                        throw new IllegalArgumentException(
                                "禁止在模板中使用裸输出指令 '$!{...}'，请改用 '${var}' 配合通道转义模式");
                    }
                    noMoreClosingBrace = true;
                }

                // 2.2 标准 ${var} 占位符解析
                if (!noMoreClosingBrace && i + 1 < len && template.charAt(i + 1) == '{') {
                    int closeIdx = template.indexOf('}', i + 2);
                    if (closeIdx >= 0) {
                        String varName = template.substring(i + 2, closeIdx).trim();
                        validatePlaceholderName(varName);

                        if (extractedVars != null) {
                            extractedVars.add(varName);
                        }
                        if (renderMode) {
                            Object rawValue = variables.get(varName);
                            boolean present = rawValue != null && variables.containsKey(varName);
                            if (present) {
                                out.append(escapeValue(String.valueOf(rawValue), options));
                            } else {
                                handleMissingVariable(template, i, closeIdx + 1, varName, options, out);
                            }
                        }
                        i = closeIdx + 1;
                        continue;
                    }
                    noMoreClosingBrace = true;
                }
            }

            if (renderMode) {
                out.append(c);
            }
            i++;
        }
    }

    private static int placeholderPrefixLength(String template, int idx) {
        int len = template.length();
        if (idx + 1 >= len || template.charAt(idx) != '$') {
            return 0;
        }
        char next = template.charAt(idx + 1);
        if (next == '{') {
            return 2;
        }
        if (next == '!' && idx + 2 < len && template.charAt(idx + 2) == '{') {
            return 3;
        }
        return 0;
    }

    private static void validatePlaceholderName(String varName) {
        if (varName.isEmpty()) {
            throw new IllegalArgumentException("模板占位符名称不能为空: ${}");
        }
        if (varName.indexOf('.') >= 0) {
            throw new IllegalArgumentException(
                    "禁止在模板占位符中使用 '.' 路径或反射访问表达式: ${" + varName + "}");
        }
        for (int i = 0; i < varName.length(); i++) {
            char ch = varName.charAt(i);
            boolean valid = (ch >= 'a' && ch <= 'z')
                    || (ch >= 'A' && ch <= 'Z')
                    || (ch >= '0' && ch <= '9')
                    || ch == '_'
                    || ch == '-';
            if (!valid) {
                throw new IllegalArgumentException(
                        "非法的模板占位符名称（仅允许 [a-zA-Z0-9_-]）: ${" + varName + "}");
            }
        }
    }

    private static void handleMissingVariable(String template,
                                              int startIdx,
                                              int endIdx,
                                              String varName,
                                              RenderOptions options,
                                              StringBuilder out) {
        switch (options.getMissingVariableStrategy()) {
            case STRICT -> throw new IllegalArgumentException("模板渲染缺少必填变量: ${" + varName + "}");
            case EMPTY -> {
                // 置空策略：不追加内容
            }
            case KEEP -> out.append(template, startIdx, endIdx);
        }
    }

    private static String escapeEmailHeader(String input, boolean rejectCrlf) {
        if (input.isEmpty()) {
            return input;
        }
        if (rejectCrlf) {
            for (int i = 0; i < input.length(); i++) {
                char c = input.charAt(i);
                if (isEmailHeaderUnsafeChar(c)) {
                    throw new IllegalArgumentException(
                            "邮件头变量值包含非法换行或控制字符（疑似 CRLF 头注入），位置: " + i);
                }
            }
            return input;
        }

        StringBuilder sb = new StringBuilder(input.length());
        int len = input.length();
        for (int i = 0; i < len; i++) {
            char c = input.charAt(i);
            if (c == '\r' || c == '\n' || c == '\t' || c == '\u0085' || c == '\u2028' || c == '\u2029') {
                if (c == '\r' && i + 1 < len && input.charAt(i + 1) == '\n') {
                    i++;
                }
                sb.append(' ');
            } else if (c >= 0x20 && c != 0x7F) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static boolean isEmailHeaderUnsafeChar(char c) {
        if (c == '\r' || c == '\n' || c == '\0' || c == '\u0085' || c == '\u2028' || c == '\u2029') {
            return true;
        }
        return (c < 0x20 && c != '\t') || c == 0x7F;
    }

    private static String escapeHtml(String input) {
        if (input.isEmpty()) {
            return input;
        }
        StringBuilder sb = new StringBuilder(input.length() + 16);
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            switch (c) {
                case '\0' -> {
                    // 剥离 NUL 控制字符
                }
                case '&' -> sb.append("&amp;");
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '"' -> sb.append("&quot;");
                case '\'' -> sb.append("&#39;");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String escapeMarkdown(String input, RenderOptions options) {
        if (input.isEmpty()) {
            return input;
        }
        String sanitized = stripDangerousControlCharsPreserveNewline(input);
        if (options.isSanitizeMarkdownDangerousProtocols()) {
            sanitized = MARKDOWN_DANGEROUS_PROTOCOL_PATTERN.matcher(sanitized)
                    .replaceAll("blocked-scheme ");
        }

        StringBuilder sb = new StringBuilder(sanitized.length() + 16);
        boolean atLineStart = true;
        for (int i = 0; i < sanitized.length(); i++) {
            char c = sanitized.charAt(i);
            if (c == '\n' || c == '\r') {
                sb.append(c);
                atLineStart = true;
                continue;
            }
            if (atLineStart && (c == ' ' || c == '\t')) {
                sb.append(c);
                continue;
            }
            if (isMarkdownEscapableChar(c, atLineStart)) {
                sb.append('\\').append(c);
            } else {
                sb.append(c);
            }
            atLineStart = false;
        }

        String escaped = sb.toString();
        if (options.isEscapeMarkdownMentions()) {
            Matcher mentionMatcher = MARKDOWN_MENTION_PATTERN.matcher(escaped);
            escaped = mentionMatcher.replaceAll("@\u200B");
        }
        return escaped;
    }

    private static boolean isMarkdownEscapableChar(char c, boolean atLineStart) {
        return switch (c) {
            case '\\', '`', '*', '_', '{', '}', '[', ']', '(', ')', '#', '~', '>', '<', '|', '!' -> true;
            case '-', '+' -> atLineStart;
            default -> false;
        };
    }

    private static String stripDangerousControlCharsPreserveNewline(String input) {
        StringBuilder sb = new StringBuilder(input.length());
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (c == '\n' || c == '\r' || c == '\t' || (c >= 0x20 && c != 0x7F)) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String escapeSms(String input, RenderOptions options) {
        if (input.isEmpty()) {
            return input;
        }
        boolean stripNewlines = options.isStripSmsControlNewlines();
        boolean escapeBrackets = options.isEscapeSmsSignatureBrackets();
        StringBuilder sb = new StringBuilder(input.length());
        int len = input.length();

        for (int i = 0; i < len; i++) {
            char c = input.charAt(i);
            if (c == '\0') {
                continue;
            }
            if (stripNewlines && (c == '\r' || c == '\n' || c == '\t'
                    || c == '\u0085' || c == '\u2028' || c == '\u2029')) {
                if (c == '\r' && i + 1 < len && input.charAt(i + 1) == '\n') {
                    i++;
                }
                sb.append(' ');
                continue;
            }
            if (c < 0x20 && c != '\n' && c != '\r' && c != '\t') {
                continue;
            }
            if (c == 0x7F) {
                continue;
            }
            if (escapeBrackets) {
                switch (c) {
                    case '【' -> sb.append('（');
                    case '】' -> sb.append('）');
                    case '[' -> sb.append('(');
                    case ']' -> sb.append(')');
                    default -> sb.append(c);
                }
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
