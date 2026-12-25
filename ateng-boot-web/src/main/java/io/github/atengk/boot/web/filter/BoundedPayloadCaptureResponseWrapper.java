package io.github.atengk.boot.web.filter;

import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 直通透传并旁路有界捕获响应载荷的 {@link HttpServletResponseWrapper}
 * <p>
 * 解决 Spring {@code ContentCachingResponseWrapper} 全量无界内存缓冲引发的大文件下载 OOM 与 SSE 实时推送阻塞问题：
 * 1. 所有写入与 {@code flush} 操作均零延迟直通底层响应流；
 * 2. 旁路仅捕获最多 {@code maxCaptureBytes + 1} 字节用于安全日志采样与截断判定；
 * 3. 一旦响应声明为二进制、SSE、导出流或 {@code Content-Disposition: attachment}，立即熔断停止旁路缓冲并清空已捕获字节。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-25
 */
public class BoundedPayloadCaptureResponseWrapper extends HttpServletResponseWrapper {

    private final int maxCaptureBytes;
    private final ByteArrayOutputStream captureBuffer;
    private final ReentrantLock captureLock = new ReentrantLock();
    private volatile boolean captureAborted;
    private volatile boolean truncated;
    private ServletOutputStream teeOutputStream;
    private PrintWriter teeWriter;
    private boolean outputStreamUsed;
    private boolean writerUsed;

    /**
     * 构造直通旁路有界捕获响应包装器
     *
     * @param response        原始 HTTP 响应
     * @param maxCaptureBytes 允许旁路捕获的最大字节数（超限时自动截断并停止旁路写入）
     */
    public BoundedPayloadCaptureResponseWrapper(HttpServletResponse response, int maxCaptureBytes) {
        super(response);
        this.maxCaptureBytes = Math.max(0, maxCaptureBytes);
        this.captureBuffer = new ByteArrayOutputStream(Math.min(Math.max(this.maxCaptureBytes, 0), 4096));
    }

    @Override
    public void setContentType(String type) {
        super.setContentType(type);
        if (PayloadLoggingFilter.isBinaryOrMultipart(type)) {
            abortCapture();
        }
    }

    @Override
    public void setHeader(String name, String value) {
        super.setHeader(name, value);
        inspectHeaderForAbort(name, value);
    }

    @Override
    public void addHeader(String name, String value) {
        super.addHeader(name, value);
        inspectHeaderForAbort(name, value);
    }

    @Override
    public ServletOutputStream getOutputStream() throws IOException {
        if (this.writerUsed) {
            throw new IllegalStateException("getWriter() has already been called for this response");
        }
        this.outputStreamUsed = true;
        return getOrCreateTeeOutputStream();
    }

    @Override
    public PrintWriter getWriter() throws IOException {
        if (this.outputStreamUsed) {
            throw new IllegalStateException("getOutputStream() has already been called for this response");
        }
        this.writerUsed = true;
        if (this.teeWriter == null) {
            Charset charset = resolveWriterCharset();
            this.teeWriter = new PrintWriter(new OutputStreamWriter(getOrCreateTeeOutputStream(), charset), false);
        }
        return this.teeWriter;
    }

    private ServletOutputStream getOrCreateTeeOutputStream() throws IOException {
        if (this.teeOutputStream == null) {
            ServletOutputStream delegate = super.getOutputStream();
            this.teeOutputStream = new TeeServletOutputStream(delegate);
        }
        return this.teeOutputStream;
    }

    @Override
    public void flushBuffer() throws IOException {
        if (this.teeWriter != null) {
            this.teeWriter.flush();
        }
        super.flushBuffer();
    }

    @Override
    public void resetBuffer() {
        super.resetBuffer();
        resetCaptureState();
    }

    @Override
    public void reset() {
        super.reset();
        resetCaptureState();
    }

    /**
     * 刷新内部包装 Writer 缓冲区（若已使用 Writer 写出）
     */
    public void flushWriterIfUsed() {
        if (this.teeWriter != null) {
            this.teeWriter.flush();
        }
    }

    /**
     * 判断本次响应是否因命中二进制/流式/附件下载而中止旁路捕获
     *
     * @return true 表示已中止旁路捕获
     */
    public boolean isCaptureAborted() {
        return this.captureAborted;
    }

    /**
     * 判断响应体是否超过旁路捕获上限
     *
     * @return true 表示实际响应字节数超出 {@code maxCaptureBytes}
     */
    public boolean isTruncated() {
        return this.truncated;
    }

    /**
     * 获取已旁路捕获的有界响应体字节数组副本
     *
     * @return 捕获字节数组（中止捕获时返回空数组）
     */
    public byte[] getCapturedBytes() {
        flushWriterIfUsed();
        if (this.captureAborted) {
            return new byte[0];
        }
        this.captureLock.lock();
        try {
            return this.captureBuffer.toByteArray();
        } finally {
            if (this.captureLock.isHeldByCurrentThread()) {
                this.captureLock.unlock();
            }
        }
    }

    private void inspectHeaderForAbort(String name, String value) {
        if (name == null || value == null) {
            return;
        }
        if ("Content-Type".equalsIgnoreCase(name) && PayloadLoggingFilter.isBinaryOrMultipart(value)) {
            abortCapture();
            return;
        }
        if ("Content-Disposition".equalsIgnoreCase(name)) {
            int semi = value.indexOf(';');
            String directive = (semi >= 0 ? value.substring(0, semi) : value).trim().toLowerCase(Locale.ROOT);
            if ("attachment".equals(directive)) {
                abortCapture();
            }
        }
    }

    private void abortCapture() {
        this.captureAborted = true;
        this.captureLock.lock();
        try {
            this.captureBuffer.reset();
        } finally {
            if (this.captureLock.isHeldByCurrentThread()) {
                this.captureLock.unlock();
            }
        }
    }

    private void resetCaptureState() {
        this.captureAborted = false;
        this.truncated = false;
        this.captureLock.lock();
        try {
            this.captureBuffer.reset();
        } finally {
            if (this.captureLock.isHeldByCurrentThread()) {
                this.captureLock.unlock();
            }
        }
    }

    private void captureByte(int b) {
        if (this.captureAborted || this.truncated) {
            return;
        }
        this.captureLock.lock();
        try {
            if (this.captureAborted || this.truncated) {
                return;
            }
            if (this.captureBuffer.size() < this.maxCaptureBytes) {
                this.captureBuffer.write(b);
            } else {
                this.truncated = true;
            }
        } finally {
            if (this.captureLock.isHeldByCurrentThread()) {
                this.captureLock.unlock();
            }
        }
    }

    private void captureBytes(byte[] b, int off, int len) {
        if (this.captureAborted || this.truncated || len <= 0) {
            return;
        }
        this.captureLock.lock();
        try {
            if (this.captureAborted || this.truncated) {
                return;
            }
            int remaining = this.maxCaptureBytes - this.captureBuffer.size();
            if (remaining <= 0) {
                this.truncated = true;
                return;
            }
            if (len > remaining) {
                this.captureBuffer.write(b, off, remaining);
                this.truncated = true;
            } else {
                this.captureBuffer.write(b, off, len);
            }
        } finally {
            if (this.captureLock.isHeldByCurrentThread()) {
                this.captureLock.unlock();
            }
        }
    }

    private Charset resolveWriterCharset() {
        String encoding = getCharacterEncoding();
        if (encoding != null && !encoding.isBlank()) {
            try {
                return Charset.forName(encoding);
            } catch (Exception ignored) {
                // 忽略非法编码回退 UTF-8
            }
        }
        return StandardCharsets.UTF_8;
    }

    private final class TeeServletOutputStream extends ServletOutputStream {

        private final ServletOutputStream delegate;

        private TeeServletOutputStream(ServletOutputStream delegate) {
            this.delegate = delegate;
        }

        @Override
        public boolean isReady() {
            return this.delegate.isReady();
        }

        @Override
        public void setWriteListener(WriteListener writeListener) {
            this.delegate.setWriteListener(writeListener);
        }

        @Override
        public void write(int b) throws IOException {
            this.delegate.write(b);
            captureByte(b);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            this.delegate.write(b, off, len);
            captureBytes(b, off, len);
        }

        @Override
        public void flush() throws IOException {
            this.delegate.flush();
        }

        @Override
        public void close() throws IOException {
            this.delegate.close();
        }
    }
}
