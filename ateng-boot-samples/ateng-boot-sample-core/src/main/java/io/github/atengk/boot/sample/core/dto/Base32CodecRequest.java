package io.github.atengk.boot.sample.core.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * RFC 4648 Base32 编解码场景请求对象
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Base32CodecRequest implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 待编码的原始密钥或业务文本（如 TOTP 种子原文）
     */
    @NotBlank(message = "原始密钥文本不能为空")
    private String secretText;

    /**
     * 可选：带连字符、空格或大小写混排的 Base32 输入串（用于验证格式化容错解码）
     */
    private String formattedBase32;
}
