package io.github.atengk.boot.web.crypto.filter;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;

/**
 * 解密后明文请求体包装器
 * 将 {@link io.github.atengk.boot.web.crypto.filter.ApiCryptoFilter} 解密还原后的 UTF-8 明文 JSON 字节流替换进请求体，
 * 同步校正 {@code Content-Length} 请求头与字符集防止下游容器/框架按原始密文长度截断读取，
 * 并在请求结束时通过 {@link #clearSensitiveBody()} 主动抹零内存明文缓冲
 *
 * @author Ateng
 * @since 2026-11-27
 */
public class DecryptedBodyHttpServletRequest extends HttpServletRequestWrapper {

    private static final String HEADER_CONTENT_LENGTH = "Content-Length";

    private final byte[] decryptedBody;

    public DecryptedBodyHttpServletRequest(HttpServletRequest request, byte[] decryptedBody) {
        super(request);
        this.decryptedBody = decryptedBody != null ? decryptedBody.clone() : new byte[0];
    }

    @Override
    public ServletInputStream getInputStream() {
        ByteArrayInputStream bais = new ByteArrayInputStream(this.decryptedBody);
        return new ServletInputStream() {
            @Override
            public boolean isFinished() {
                return bais.available() == 0;
            }

            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public void setReadListener(ReadListener readListener) {
            }

            @Override
            public int read() {
                return bais.read();
            }

            @Override
            public int read(byte[] b, int off, int len) {
                return bais.read(b, off, len);
            }
        };
    }

    @Override
    public BufferedReader getReader() {
        return new BufferedReader(new InputStreamReader(getInputStream(), resolveCharset()));
    }

    @Override
    public int getContentLength() {
        return this.decryptedBody.length;
    }

    @Override
    public long getContentLengthLong() {
        return this.decryptedBody.length;
    }

    @Override
    public String getHeader(String name) {
        if (HEADER_CONTENT_LENGTH.equalsIgnoreCase(name)) {
            return String.valueOf(this.decryptedBody.length);
        }
        return super.getHeader(name);
    }

    @Override
    public Enumeration<String> getHeaders(String name) {
        if (HEADER_CONTENT_LENGTH.equalsIgnoreCase(name)) {
            return Collections.enumeration(List.of(String.valueOf(this.decryptedBody.length)));
        }
        return super.getHeaders(name);
    }

    @Override
    public int getIntHeader(String name) {
        if (HEADER_CONTENT_LENGTH.equalsIgnoreCase(name)) {
            return this.decryptedBody.length;
        }
        return super.getIntHeader(name);
    }

    @Override
    public String getCharacterEncoding() {
        return resolveCharset().name();
    }

    @Override
    public String getContentType() {
        String original = super.getContentType();
        if (original != null && !original.isBlank()) {
            return original;
        }
        return "application/json;charset=UTF-8";
    }

    /**
     * 获取解密后的明文请求体字节数组副本
     *
     * @return 明文字节数组副本
     */
    public byte[] getDecryptedBody() {
        return this.decryptedBody.clone();
    }

    /**
     * 请求完成后确定性清零内部解密明文缓冲（由 {@link ApiCryptoFilter} 在 {@code finally} 中调用）
     */
    void clearSensitiveBody() {
        Arrays.fill(this.decryptedBody, (byte) 0);
    }

    private Charset resolveCharset() {
        String encoding = super.getCharacterEncoding();
        if (encoding != null && !encoding.isBlank()) {
            try {
                return Charset.forName(encoding.trim());
            } catch (Exception ignored) {
                // 非法字符集声明统一回退 UTF-8
            }
        }
        return StandardCharsets.UTF_8;
    }
}
