package io.github.atengk.boot.wechat.mp.model;

import lombok.Getter;

import java.util.Arrays;
import java.util.Base64;

/**
 * 微信小程序无限制小程序码二进制响应模型
 * 提供 {@link #toBase64()} 与 {@link #toDataUri()} 便捷视图，{@code toString()} 仅输出 {@code contentType} 与字节长度
 *
 * @author Ateng
 * @since 2026-12-24
 */
@Getter
public final class WechatMpQrCodeResult {

    private static final String DEFAULT_CONTENT_TYPE = "image/png";

    private final byte[] content;
    private final String contentType;
    private final long contentLength;

    public WechatMpQrCodeResult(byte[] content, String contentType) {
        this.content = content != null ? Arrays.copyOf(content, content.length) : new byte[0];
        this.contentType = (contentType != null && !contentType.isBlank()) ? contentType.trim() : DEFAULT_CONTENT_TYPE;
        this.contentLength = this.content.length;
    }

    /**
     * 获取图片字节数组防御性拷贝
     *
     * @return 图片字节拷贝
     */
    public byte[] getContent() {
        return Arrays.copyOf(content, content.length);
    }

    /**
     * 编码为标准 Base64 字符串
     *
     * @return Base64 字符串
     */
    public String toBase64() {
        return Base64.getEncoder().encodeToString(content);
    }

    /**
     * 编码为可直接嵌入前端图片的 Data URI（去除 Content-Type 中可能的附加参数）
     *
     * @return Data URI 字符串
     */
    public String toDataUri() {
        String mime = contentType;
        int semi = mime.indexOf(';');
        if (semi > 0) {
            mime = mime.substring(0, semi).trim();
        }
        return "data:" + mime + ";base64," + toBase64();
    }

    @Override
    public String toString() {
        return "WechatMpQrCodeResult{"
                + "contentType='" + contentType + '\''
                + ", contentLength=" + contentLength
                + '}';
    }
}
