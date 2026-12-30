package io.github.atengk.boot.web.filter;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.web.properties.WebProperties;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import org.springframework.util.unit.DataSize;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/**
 * 可重复读取请求体的 HttpServletRequest 包装器
 * 缓存请求原始输入流，确保切面、日志采样与 Controller 参数反序列化可安全并发复用请求体，
 * 全程采用 {@code long} 长度防卫避免 >2GB 绕过与整数溢出，内置载荷上限快速失败防护
 *
 * @author Ateng
 * @since 2026-10-18
 */
public class CachedBodyHttpServletRequest extends HttpServletRequestWrapper {

    /**
     * 默认最大允许缓存的请求体大小（2MB）
     */
    public static final int DEFAULT_MAX_BODY_SIZE = 2 * 1024 * 1024;

    private final byte[] cachedBody;

    public CachedBodyHttpServletRequest(HttpServletRequest request) throws IOException {
        this(request, DEFAULT_MAX_BODY_SIZE);
    }

    public CachedBodyHttpServletRequest(HttpServletRequest request, int maxBodySize) throws IOException {
        this(request, (long) maxBodySize);
    }

    public CachedBodyHttpServletRequest(HttpServletRequest request, DataSize maxBodySize) throws IOException {
        this(request, maxBodySize != null ? maxBodySize.toBytes() : (long) DEFAULT_MAX_BODY_SIZE);
    }

    public CachedBodyHttpServletRequest(HttpServletRequest request, long maxBodySize) throws IOException {
        super(request);
        long limit = resolveSafeLimit(maxBodySize);
        long contentLength = request.getContentLengthLong();
        if (contentLength > limit) {
            throw new BusinessException(CommonResultCode.PAYLOAD_TOO_LARGE.getCode(),
                    "请求体大小超过允许的最大限制: " + limit + " 字节");
        }

        InputStream is = request.getInputStream();
        int initialCap = (contentLength > 0L) ? (int) Math.min(Math.min(contentLength, limit), 65536L) : 1024;
        ByteArrayOutputStream baos = new ByteArrayOutputStream(initialCap);
        byte[] buffer = new byte[4096];
        int bytesRead;
        long totalBytes = 0L;
        while ((bytesRead = is.read(buffer)) != -1) {
            totalBytes += bytesRead;
            if (totalBytes > limit) {
                throw new BusinessException(CommonResultCode.PAYLOAD_TOO_LARGE.getCode(),
                        "请求体大小超过允许的最大限制: " + limit + " 字节");
            }
            baos.write(buffer, 0, bytesRead);
        }
        this.cachedBody = baos.toByteArray();
    }

    static int resolveSafeLimit(long maxBodySize) {
        if (maxBodySize <= 0L) {
            return DEFAULT_MAX_BODY_SIZE;
        }
        long clamped = Math.min(maxBodySize, WebProperties.MAX_SAFE_BODY_CACHE_BYTES);
        return (int) Math.min(clamped, Integer.MAX_VALUE - 8L);
    }

    @Override
    public ServletInputStream getInputStream() {
        ByteArrayInputStream bais = new ByteArrayInputStream(this.cachedBody);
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
                // 缓存流为同步内存字节数组，不支持非阻塞回调监听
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
        Charset charset = resolveSafeCharset(getCharacterEncoding());
        return new BufferedReader(new InputStreamReader(getInputStream(), charset));
    }

    @Override
    public int getContentLength() {
        return this.cachedBody.length;
    }

    @Override
    public long getContentLengthLong() {
        return this.cachedBody.length;
    }

    /**
     * 获取缓存的请求体原始字节数组
     *
     * @return 请求体字节数组副本
     */
    public byte[] getCachedBody() {
        return this.cachedBody.clone();
    }

    private static Charset resolveSafeCharset(String encoding) {
        if (encoding == null || encoding.isBlank()) {
            return StandardCharsets.UTF_8;
        }
        try {
            return Charset.forName(encoding.trim());
        } catch (Exception ignored) {
            return StandardCharsets.UTF_8;
        }
    }
}
