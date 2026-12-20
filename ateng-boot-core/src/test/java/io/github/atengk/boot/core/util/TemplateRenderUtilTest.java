package io.github.atengk.boot.core.util;

import io.github.atengk.boot.core.util.TemplateRenderUtil.ChannelEscapeMode;
import io.github.atengk.boot.core.util.TemplateRenderUtil.MissingVariableStrategy;
import io.github.atengk.boot.core.util.TemplateRenderUtil.RenderOptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 防注入占位符模板渲染器 TemplateRenderUtil 单元测试
 *
 * @author Ateng
 * @since 2026-12-09
 */
@DisplayName("TemplateRenderUtil 模板渲染与分通道防注入测试")
class TemplateRenderUtilTest {

    @Test
    @DisplayName("extractVariables 保序去重、转义忽略及空边界校验")
    void shouldExtractVariablesInDeclarationOrder() {
        assertThat(TemplateRenderUtil.extractVariables(null)).isEmpty();
        assertThat(TemplateRenderUtil.extractVariables("")).isEmpty();
        assertThat(TemplateRenderUtil.extractVariables("纯静态文本无占位符")).isEmpty();

        String template = "尊敬的 ${userName}，订单 ${order_no}（${ userName }）已更新为 ${status-code}，字面量 \\${ignored}";
        Set<String> vars = TemplateRenderUtil.extractVariables(template);
        assertThat(vars).containsExactly("userName", "order_no", "status-code");

        // 仅含转义占位符时不提取
        assertThat(TemplateRenderUtil.extractVariables("\\${literal} \\$!{rawLiteral}")).isEmpty();
    }

    @Test
    @DisplayName("缺失变量策略 STRICT / EMPTY / KEEP 全覆盖验证")
    void shouldApplyMissingVariableStrategies() {
        String template = "订单 ${orderNo} 金额 ${amount}";
        Map<String, Object> partial = new HashMap<>();
        partial.put("orderNo", "ORD-001");
        partial.put("amount", null);

        // STRICT 模式：键缺失或值为 null 均严格报错
        assertThatThrownBy(() -> TemplateRenderUtil.render(template, partial))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("amount");
        assertThatThrownBy(() -> TemplateRenderUtil.render(template, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("orderNo");
        assertThatThrownBy(() -> TemplateRenderUtil.render(template, Collections.emptyMap(),
                ChannelEscapeMode.PLAIN_TEXT, MissingVariableStrategy.STRICT))
                .isInstanceOf(IllegalArgumentException.class);

        // 存在且为空串 "" 时 STRICT 模式合法放行
        assertThat(TemplateRenderUtil.render("前缀[${note}]", Map.of("note", ""))).isEqualTo("前缀[]");

        // EMPTY 模式：缺失或 null 置空
        assertThat(TemplateRenderUtil.render(template, partial,
                ChannelEscapeMode.PLAIN_TEXT, MissingVariableStrategy.EMPTY))
                .isEqualTo("订单 ORD-001 金额 ");
        assertThat(TemplateRenderUtil.render(template, null,
                ChannelEscapeMode.PLAIN_TEXT, MissingVariableStrategy.EMPTY))
                .isEqualTo("订单  金额 ");

        // KEEP 模式：缺失或 null 保留原始占位符
        assertThat(TemplateRenderUtil.render(template, partial,
                ChannelEscapeMode.PLAIN_TEXT, MissingVariableStrategy.KEEP))
                .isEqualTo("订单 ORD-001 金额 ${amount}");
        assertThat(TemplateRenderUtil.render("保留 ${ orderNo }", Collections.emptyMap(),
                ChannelEscapeMode.PLAIN_TEXT, MissingVariableStrategy.KEEP))
                .isEqualTo("保留 ${ orderNo }");
    }

    @Test
    @DisplayName("安全防线：禁止点号路径反射、禁止 $!{} 裸输出、免疫二阶注入与正则特殊字符")
    void shouldBlockReflectionRawDirectiveAndSecondOrderInjection() {
        Map<String, Object> vars = Map.of(
                "user", "Alice",
                "nested", "${secret}",
                "secret", "TOP_SECRET_VALUE",
                "amount", "$1\\2${secret}"
        );

        // 1. 禁止 '.' 路径反射调用
        assertThatThrownBy(() -> TemplateRenderUtil.render("${user.name}", vars))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("'.'");
        assertThatThrownBy(() -> TemplateRenderUtil.render("${user.class.classLoader}", vars))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TemplateRenderUtil.extractVariables("你好 ${user.email}"))
                .isInstanceOf(IllegalArgumentException.class);

        // 2. 禁止 $!{} 裸输出指令
        assertThatThrownBy(() -> TemplateRenderUtil.render("$!{user}", vars))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("$!{...}");
        assertThatThrownBy(() -> TemplateRenderUtil.extractVariables("内容 $!{htmlBody}"))
                .isInstanceOf(IllegalArgumentException.class);

        // 3. 禁止空占位符与非法操作符字符
        assertThatThrownBy(() -> TemplateRenderUtil.render("${}", vars))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TemplateRenderUtil.render("${user()}", vars))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TemplateRenderUtil.render("${a + b}", vars))
                .isInstanceOf(IllegalArgumentException.class);

        // 4. 单趟线性替换：严禁二次插值，且免疫 Matcher $1 / \ 元字符异常
        assertThat(TemplateRenderUtil.render("nest=${nested}, raw=${amount}", vars))
                .isEqualTo("nest=${secret}, raw=$1\\2${secret}");

        // 5. 转义语法与未闭合边界
        assertThat(TemplateRenderUtil.render("\\${user} 和 \\\\${user}", vars))
                .isEqualTo("${user} 和 \\Alice");
        assertThat(TemplateRenderUtil.render("普通路径 C:\\data\\file 与未闭合 ${price", vars))
                .isEqualTo("普通路径 C:\\data\\file 与未闭合 ${price");
        assertThat(TemplateRenderUtil.render(null, vars)).isNull();
        assertThat(TemplateRenderUtil.render("", vars)).isEmpty();
    }

    @Test
    @DisplayName("邮件头通道 EMAIL_HEADER：默认严格拦截 CRLF/NUL 注入并支持可控清洗降级")
    void shouldProtectEmailHeaderAgainstCrlfInjection() {
        String tpl = "[告警] ${title}";
        assertThat(TemplateRenderUtil.render(tpl, Map.of("title", "服务器 CPU 超载"), ChannelEscapeMode.EMAIL_HEADER))
                .isEqualTo("[告警] 服务器 CPU 超载");

        assertThatThrownBy(() -> TemplateRenderUtil.render(tpl,
                Map.of("title", "正常标题\r\nBcc: attacker@evil.com"), ChannelEscapeMode.EMAIL_HEADER))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("CRLF");

        assertThatThrownBy(() -> TemplateRenderUtil.render(tpl,
                Map.of("title", "恶意标题\nSubject: Fake"), ChannelEscapeMode.EMAIL_HEADER))
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> TemplateRenderUtil.render(tpl,
                Map.of("title", "恶意\0空字节"), ChannelEscapeMode.EMAIL_HEADER))
                .isInstanceOf(IllegalArgumentException.class);

        // 显式开启软清洗模式（rejectEmailHeaderCrlf = false）
        RenderOptions sanitizeOptions = RenderOptions.builder()
                .channelEscapeMode(ChannelEscapeMode.EMAIL_HEADER)
                .rejectEmailHeaderCrlf(false)
                .build();
        assertThat(TemplateRenderUtil.render(tpl,
                Map.of("title", "标题\r\n副标题\0结束"), sanitizeOptions))
                .isEqualTo("[告警] 标题 副标题结束");
    }

    @Test
    @DisplayName("HTML 通道：防 XSS 实体转义与 NUL 剥离")
    void shouldEscapeHtmlEntitiesSafely() {
        String tpl = "<p>用户：${nick}</p>";
        String malicious = "<script>alert('xss' & \"1\")</script>\0";
        String rendered = TemplateRenderUtil.render(tpl, Map.of("nick", malicious), ChannelEscapeMode.HTML);
        assertThat(rendered)
                .isEqualTo("<p>用户：&lt;script&gt;alert(&#39;xss&#39; &amp; &quot;1&quot;)&lt;/script&gt;</p>");
    }

    @Test
    @DisplayName("MARKDOWN 通道：控制符转义、行首列表防护、危险协议净化与群提及中和")
    void shouldEscapeMarkdownSafelyWithoutFalsePositives() {
        String malicious = "通知 @all 与 @所有人 查看 [钓鱼](javascript:alert(1)) *重要* `code` #标题 <tag>";
        String rendered = TemplateRenderUtil.render(
                "摘要：${msg}", Map.of("msg", malicious), ChannelEscapeMode.MARKDOWN);

        assertThat(rendered)
                .doesNotContain("@all")
                .doesNotContain("@所有人")
                .contains("@\u200Ball")
                .doesNotContain("javascript:")
                .contains("blocked-scheme ")
                .contains("\\[钓鱼\\]\\(")
                .contains("\\*重要\\*")
                .contains("\\`code\\`")
                .contains("\\#标题")
                .contains("\\<tag\\>");

        // 危险协议大小写及空白混排拦截
        assertThat(TemplateRenderUtil.escapeValue("JaVaScRiPt :alert(1)", ChannelEscapeMode.MARKDOWN))
                .doesNotContainIgnoringCase("javascript:");
        assertThat(TemplateRenderUtil.escapeValue("data:text/html,<script>", ChannelEscapeMode.MARKDOWN))
                .doesNotContainIgnoringCase("data:");

        // 行首列表与引用前缀转义；行中连字符与常规业务文本保持完整
        assertThat(TemplateRenderUtil.escapeValue("- 注入项\n  + 子项\n> 引用", ChannelEscapeMode.MARKDOWN))
                .isEqualTo("\\- 注入项\n  \\+ 子项\n\\> 引用");
        assertThat(TemplateRenderUtil.escapeValue(
                "订单 ORD-2026-001 联系人 alice@example.com 详情 https://example.com metadata:123",
                ChannelEscapeMode.MARKDOWN))
                .isEqualTo("订单 ORD-2026-001 联系人 alice@example.com 详情 https://example.com metadata:123");

        // 关闭群提及与危险协议可选项
        RenderOptions customMd = RenderOptions.builder()
                .channelEscapeMode(ChannelEscapeMode.MARKDOWN)
                .escapeMarkdownMentions(false)
                .sanitizeMarkdownDangerousProtocols(false)
                .build();
        String customResult = TemplateRenderUtil.escapeValue("@all javascript:void", customMd);
        assertThat(customResult).contains("@all").contains("javascript:");
    }

    @Test
    @DisplayName("SMS 通道：签名括号中和、控制换行剥离清洗及可选配置验证")
    void shouldSanitizeSmsSignatureBracketsAndNewlines() {
        String tpl = "【阿腾科技】${content}";
        String input = "您的验证码【123456】请勿泄露[内部]\r\n立即有效\0";

        assertThat(TemplateRenderUtil.render(tpl, Map.of("content", input), ChannelEscapeMode.SMS))
                .isEqualTo("【阿腾科技】您的验证码（123456）请勿泄露(内部) 立即有效");

        RenderOptions rawBrackets = RenderOptions.builder()
                .channelEscapeMode(ChannelEscapeMode.SMS)
                .escapeSmsSignatureBrackets(false)
                .stripSmsControlNewlines(false)
                .build();
        assertThat(TemplateRenderUtil.escapeValue("【保留】\n换行\0", rawBrackets))
                .isEqualTo("【保留】\n换行");

        // escapeValue null 防御
        assertThat(TemplateRenderUtil.escapeValue(null, ChannelEscapeMode.HTML)).isNull();
    }
}
