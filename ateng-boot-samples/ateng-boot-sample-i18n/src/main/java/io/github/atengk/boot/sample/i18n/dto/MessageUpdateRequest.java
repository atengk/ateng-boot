package io.github.atengk.boot.sample.i18n.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 动态词条在线更新请求体
 *
 * @author Ateng
 * @since 2026-12-16
 */
@Data
public class MessageUpdateRequest {

    /**
     * 目标作用域（如 default、tenant:tenant-vip）
     */
    @NotBlank(message = "作用域不能为空")
    private String scope;

    /**
     * 目标语种标签（如 zh-CN、en-US）
     */
    @NotBlank(message = "语种标签不能为空")
    private String locale;

    /**
     * 词条编码
     */
    @NotBlank(message = "词条编码不能为空")
    private String code;

    /**
     * 更新后的译文内容
     */
    @NotBlank(message = "译文内容不能为空")
    private String message;
}
