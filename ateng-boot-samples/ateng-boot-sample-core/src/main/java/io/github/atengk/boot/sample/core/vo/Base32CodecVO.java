package io.github.atengk.boot.sample.core.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * RFC 4648 Base32 编解码场景响应视图对象
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Base32CodecVO implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 标准带 '=' 填充的大写 Base32 编码结果
     */
    private String standardEncoded;

    /**
     * 无填充模式（withoutPadding）编码结果
     */
    private String unpaddedEncoded;

    /**
     * 标准编码解码还原后的明文文本
     */
    private String decodedText;

    /**
     * 带连字符/空白/小写格式 Base32 字符串的容错解码还原结果
     */
    private String formattedDecodedText;

    /**
     * 非法字符输入是否已按预期拦截抛出校验异常
     */
    private boolean invalidCharBlocked;
}
