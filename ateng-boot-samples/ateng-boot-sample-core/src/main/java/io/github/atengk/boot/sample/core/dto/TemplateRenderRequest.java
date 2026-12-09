package io.github.atengk.boot.sample.core.dto;

import io.github.atengk.boot.core.util.TemplateRenderUtil.ChannelEscapeMode;
import io.github.atengk.boot.core.util.TemplateRenderUtil.MissingVariableStrategy;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.Map;

/**
 * 零依赖分通道防注入模板渲染场景请求对象
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TemplateRenderRequest implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 扁平命名占位符模板文本（如 "尊敬的 ${userName}，订单 ${orderNo} 已创建"）
     */
    @NotBlank(message = "模板内容不能为空")
    private String template;

    /**
     * 模板变量映射字典
     */
    @NotNull(message = "模板变量映射不能为空")
    private Map<String, Object> variables;

    /**
     * 可选：通道安全转义预设（默认 PLAIN_TEXT）
     */
    private ChannelEscapeMode channelMode;

    /**
     * 可选：缺失变量处理策略（默认 STRICT）
     */
    private MissingVariableStrategy missingStrategy;
}
