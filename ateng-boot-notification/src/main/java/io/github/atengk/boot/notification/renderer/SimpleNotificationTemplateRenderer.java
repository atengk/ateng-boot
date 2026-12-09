package io.github.atengk.boot.notification.renderer;

import io.github.atengk.boot.core.util.TemplateRenderUtil;
import io.github.atengk.boot.core.util.TemplateRenderUtil.ChannelEscapeMode;
import io.github.atengk.boot.core.util.TemplateRenderUtil.MissingVariableStrategy;
import io.github.atengk.boot.core.util.TemplateRenderUtil.RenderOptions;
import io.github.atengk.boot.notification.exception.NotificationException;
import io.github.atengk.boot.notification.exception.NotificationResultCode;

import java.util.Map;

/**
 * 纯原生轻量占位符插值渲染器
 * <p>
 * 底层收敛委托至 Core 底座 {@link TemplateRenderUtil}，执行单趟线性安全替换（禁止路径反射访问、
 * 禁止裸输出指令并免疫二阶模板注入），默认采用 {@link MissingVariableStrategy#KEEP} 保持向后兼容，
 * 并支持按 {@link ChannelEscapeMode} 对 Markdown 等通道变量执行防注入转义。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-23
 */
public class SimpleNotificationTemplateRenderer implements NotificationTemplateRenderer {

    private final MissingVariableStrategy missingVariableStrategy;
    private final boolean escapeMarkdownMentions;
    private final boolean sanitizeMarkdownDangerousProtocols;

    public SimpleNotificationTemplateRenderer() {
        this(MissingVariableStrategy.KEEP, true, true);
    }

    public SimpleNotificationTemplateRenderer(MissingVariableStrategy missingVariableStrategy) {
        this(missingVariableStrategy, true, true);
    }

    public SimpleNotificationTemplateRenderer(MissingVariableStrategy missingVariableStrategy,
                                              boolean escapeMarkdownMentions,
                                              boolean sanitizeMarkdownDangerousProtocols) {
        this.missingVariableStrategy = missingVariableStrategy != null
                ? missingVariableStrategy : MissingVariableStrategy.KEEP;
        this.escapeMarkdownMentions = escapeMarkdownMentions;
        this.sanitizeMarkdownDangerousProtocols = sanitizeMarkdownDangerousProtocols;
    }

    @Override
    public String render(String templateContent, Map<String, Object> variables) {
        return render(templateContent, variables, ChannelEscapeMode.PLAIN_TEXT);
    }

    @Override
    public String render(String templateContent, Map<String, Object> variables, ChannelEscapeMode channelMode) {
        if (templateContent == null || templateContent.isBlank()) {
            return templateContent;
        }
        ChannelEscapeMode effectiveMode = channelMode != null ? channelMode : ChannelEscapeMode.PLAIN_TEXT;
        RenderOptions options = RenderOptions.builder()
                .channelEscapeMode(effectiveMode)
                .missingVariableStrategy(missingVariableStrategy)
                .escapeMarkdownMentions(escapeMarkdownMentions)
                .sanitizeMarkdownDangerousProtocols(sanitizeMarkdownDangerousProtocols)
                .build();
        try {
            return TemplateRenderUtil.render(templateContent, variables, options);
        } catch (IllegalArgumentException ex) {
            throw new NotificationException(NotificationResultCode.NOTIFICATION_TEMPLATE_RENDER_ERROR,
                    "通知模板动态渲染失败: " + ex.getMessage(), ex);
        }
    }
}
