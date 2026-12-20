package io.github.atengk.boot.notification.renderer;

import io.github.atengk.boot.core.util.TemplateRenderUtil.ChannelEscapeMode;

import java.util.Map;

/**
 * 协同通知动态模板渲染引擎 SPI
 * 解耦具体模板引擎实现，内置依托 Core {@code TemplateRenderUtil} 的安全占位符替换保底，支持按通道模式防注入转义
 *
 * @author Ateng
 * @since 2026-10-23
 */
public interface NotificationTemplateRenderer {

    /**
     * 依据模板正文与变量键值对执行动态插值渲染
     *
     * @param templateContent 模板正文（包含占位符）
     * @param variables       变量上下文键值对
     * @return 渲染后的最终文本
     */
    String render(String templateContent, Map<String, Object> variables);

    /**
     * 按指定通道防注入转义模式执行模板插值渲染（默认实现兼容委托至 {@link #render(String, Map)}）
     *
     * @param templateContent 模板正文（包含占位符）
     * @param variables       变量上下文键值对
     * @param channelMode     通道防注入转义模式
     * @return 渲染后的最终文本
     */
    default String render(String templateContent, Map<String, Object> variables, ChannelEscapeMode channelMode) {
        return render(templateContent, variables);
    }
}
