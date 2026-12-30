package io.github.atengk.boot.sample.storage.interceptor;

import io.github.atengk.boot.storage.interceptor.StorageInterceptor;
import io.github.atengk.boot.storage.interceptor.StorageOperationContext;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * 存储操作审计拦截器示例组件
 * <p>
 * 演示如何通过 {@link StorageInterceptor} SPI 介入对象上传、下载与删除全生命周期，
 * 实现审计埋点、耗时统计及按需元数据注入（前置 Fail-Fast、后置 Fail-Safe）。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
@Slf4j
@Order(100)
@Component
public class SampleStorageAuditInterceptor implements StorageInterceptor {

    private final AtomicInteger beforeUploadCount = new AtomicInteger(0);
    private final AtomicInteger afterUploadCount = new AtomicInteger(0);
    private final AtomicInteger afterDownloadCount = new AtomicInteger(0);
    private final AtomicInteger afterDeleteCount = new AtomicInteger(0);

    @Getter
    private volatile String lastAuditedPath;

    @Getter
    private volatile String lastAuditedChannel;

    @Override
    public void beforeUpload(StorageOperationContext context) {
        beforeUploadCount.incrementAndGet();
        context.putAttribute("auditStartMark", Boolean.TRUE);
    }

    @Override
    public void afterUpload(StorageOperationContext context) {
        afterUploadCount.incrementAndGet();
        this.lastAuditedPath = context.getPath();
        this.lastAuditedChannel = context.getChannel();
        log.debug("存储上传审计完成: source={}, channel={}, path={}, durationMs={}, success={}",
                context.getSourceKey(), context.getChannel(), context.getPath(),
                context.getDuration() != null ? context.getDuration().toMillis() : -1L,
                context.getError() == null);
    }

    @Override
    public void afterDownload(StorageOperationContext context) {
        afterDownloadCount.incrementAndGet();
        this.lastAuditedPath = context.getPath();
        this.lastAuditedChannel = context.getChannel();
    }

    @Override
    public void afterDelete(StorageOperationContext context) {
        afterDeleteCount.incrementAndGet();
        this.lastAuditedPath = context.getPath();
        this.lastAuditedChannel = context.getChannel();
    }

    public int getBeforeUploadCount() {
        return beforeUploadCount.get();
    }

    public int getAfterUploadCount() {
        return afterUploadCount.get();
    }

    public int getAfterDownloadCount() {
        return afterDownloadCount.get();
    }

    public int getAfterDeleteCount() {
        return afterDeleteCount.get();
    }

    public void reset() {
        beforeUploadCount.set(0);
        afterUploadCount.set(0);
        afterDownloadCount.set(0);
        afterDeleteCount.set(0);
        this.lastAuditedPath = null;
        this.lastAuditedChannel = null;
    }
}
