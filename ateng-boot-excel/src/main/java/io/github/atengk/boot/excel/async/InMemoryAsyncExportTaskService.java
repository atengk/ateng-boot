package io.github.atengk.boot.excel.async;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.concurrent.ConcurrentLruCache;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.excel.async.storage.ExportFileStorage;
import io.github.atengk.boot.excel.async.storage.LocalFileSystemStorage;
import io.github.atengk.boot.excel.enums.AsyncOwnerIsolation;
import io.github.atengk.boot.excel.exception.ExcelCancelledException;
import io.github.atengk.boot.excel.metrics.ExcelMetricsRecorder;
import io.github.atengk.boot.excel.properties.ExcelAsyncExportProperties;
import io.github.atengk.boot.excel.properties.ExcelProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.core.env.Environment;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 内存与本地磁盘异步导出任务中心默认实现
 * <p>
 * 工业级加固设计：
 * <ul>
 *     <li><b>有界防 OOM 缓存</b>：底层采用 Core {@link ConcurrentLruCache} 限制最大内存任务数，容量淘汰自动回收持久化与临时文件；</li>
 *     <li><b>受管并发底座</b>：基于 Core {@code AsyncExecutorFactory} 创建平台/虚拟线程自适应执行器与定时调度器，自动透传四维上下文；</li>
 *     <li><b>无竞态原子状态机</b>：任务级 {@link ReentrantLock} 保证严格单向状态流转与 {@code Future} 绑定无竞态，杜绝已取消任务被覆写；</li>
 *     <li><b>上下文与属主隔离</b>：原生注入 {@link ExportTaskContext} 支持进度上报与取消检查点，并按 {@link AsyncOwnerIsolation} 执行 Fail-Closed 越权阻断。</li>
 * </ul>
 * </p>
 *
 * @author Ateng
 * @since 2026-10-17
 */
public class InMemoryAsyncExportTaskService implements AsyncExportTaskService, DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(InMemoryAsyncExportTaskService.class);

    private final ConcurrentLruCache<String, TaskSlot> taskCache;
    private final Set<String> activeTaskIds = ConcurrentHashMap.newKeySet(128);

    private final ExportFileStorage fileStorage;
    private final Path stagingDirPath;
    private final AsyncOwnerIsolation ownerIsolation;
    private final AsyncTaskExecutor workerExecutor;
    private final ThreadPoolTaskScheduler cleanerScheduler;

    public InMemoryAsyncExportTaskService() {
        this(new ExcelProperties(), null, null);
    }

    public InMemoryAsyncExportTaskService(ExcelProperties excelProperties) {
        this(excelProperties, null, null);
    }

    public InMemoryAsyncExportTaskService(ExcelProperties excelProperties, ExportFileStorage fileStorage) {
        this(excelProperties, fileStorage, null);
    }

    public InMemoryAsyncExportTaskService(ExcelProperties excelProperties,
                                          ExportFileStorage fileStorage,
                                          Environment environment) {
        this.fileStorage = (fileStorage != null) ? fileStorage : new LocalFileSystemStorage(excelProperties);
        ExcelAsyncExportProperties props = (excelProperties != null && excelProperties.getAsyncExport() != null)
                ? excelProperties.getAsyncExport()
                : new ExcelAsyncExportProperties();

        this.ownerIsolation = props.getOwnerIsolation() != null ? props.getOwnerIsolation() : AsyncOwnerIsolation.NONE;

        String dir = props.getTempDir();
        if (dir == null || dir.isBlank()) {
            this.stagingDirPath = Paths.get(System.getProperty("java.io.tmpdir"), "ateng-excel-async", "staging");
        } else {
            this.stagingDirPath = Paths.get(dir, "staging");
        }

        try {
            Files.createDirectories(this.stagingDirPath);
        } catch (IOException e) {
            log.warn("创建异步导出暂存目录失败: {}", e.getMessage());
        }

        int maxMemoryTasks = Math.max(1, props.getMaxMemoryTasks());
        this.taskCache = new ConcurrentLruCache<>(maxMemoryTasks, null, (evictedTaskId, slot, reason) -> {
            activeTaskIds.remove(evictedTaskId);
            if (reason == ConcurrentLruCache.EvictionReason.CAPACITY
                    || reason == ConcurrentLruCache.EvictionReason.EXPIRED) {
                cleanupEvictedSlot(evictedTaskId, slot);
            }
        });

        this.workerExecutor = AsyncExportTaskSupport.createManagedWorkerExecutor("ateng-excel-async-", props, environment);

        Duration retention = props.getRetentionPeriod() != null ? props.getRetentionPeriod() : Duration.ofHours(24);
        this.cleanerScheduler = AsyncExportTaskSupport.createManagedScheduler("excel-async-cleaner", 1);
        this.cleanerScheduler.getScheduledExecutor().scheduleAtFixedRate(
                () -> {
                    try {
                        cleanExpiredTasks(retention);
                    } catch (Throwable ex) {
                        log.warn("异步导出过期任务定时清理异常: {}", ex.getMessage());
                    }
                },
                1, 1, TimeUnit.HOURS
        );
    }

    @Override
    public String submit(String taskName, ExportTaskExecutor executor) {
        if (executor == null) {
            throw new IllegalArgumentException("ExportTaskExecutor 不可为空");
        }
        return submit(taskName, (out, ctx) -> executor.execute(out));
    }

    @Override
    public String submit(String taskName, ContextualExportTaskExecutor executor) {
        if (executor == null) {
            throw new IllegalArgumentException("ContextualExportTaskExecutor 不可为空");
        }
        final String finalTaskName = (taskName == null || taskName.isBlank()) ? "异步报表导出" : taskName;
        String taskId = IdUtil.fastSimpleUUID();
        Path stagingFile = stagingDirPath.resolve(taskId + ".tmp");

        AsyncExportTaskSupport.OwnerSnapshot owner = AsyncExportTaskSupport.captureCurrentOwner();
        ExportTask task = ExportTask.builder()
                .taskId(taskId)
                .taskName(finalTaskName)
                .status(ExportTaskStatus.PENDING)
                .progress(0)
                .userId(owner.userId())
                .tenantId(owner.tenantId())
                .traceId(owner.traceId())
                .createTime(LocalDateTime.now())
                .build();

        TaskSlot slot = new TaskSlot(task, stagingFile);
        taskCache.put(taskId, slot);
        activeTaskIds.add(taskId);
        ExcelMetricsRecorder.Holder.get().recordAsyncTask("memory", "submitted");

        ExportTaskContext context = new InMemoryTaskContext(taskId, finalTaskName, owner, slot);

        Future<?> future;
        try {
            future = workerExecutor.submit(() -> executeTask(taskId, finalTaskName, slot, context, executor));
        } catch (RejectedExecutionException rex) {
            taskCache.remove(taskId);
            activeTaskIds.remove(taskId);
            deleteQuietly(stagingFile);
            ExcelMetricsRecorder.Holder.get().recordAsyncTask("memory", "rejected");
            log.warn("异步导出任务队列已满，拒绝排队 [{}]: {}", taskId, finalTaskName);
            throw new BusinessException(CommonResultCode.TOO_MANY_REQUESTS.getCode(), "异步导出任务队列已满，请稍后重试", rex);
        }

        // 原子绑定 Future：若 cancel() 在 submit 返回前抢先到达，立即中断已提交任务
        boolean cancelImmediately = false;
        slot.stateLock.lock();
        try {
            if (slot.cancelRequested || slot.task.getStatus() == ExportTaskStatus.CANCELLED) {
                cancelImmediately = true;
            } else if (!AsyncExportTaskSupport.isTerminalStatus(slot.task.getStatus())) {
                slot.future = future;
            }
        } finally {
            if (slot.stateLock.isHeldByCurrentThread()) {
                slot.stateLock.unlock();
            }
        }
        if (cancelImmediately) {
            future.cancel(true);
        }

        return taskId;
    }

    private void executeTask(String taskId,
                             String taskName,
                             TaskSlot slot,
                             ExportTaskContext context,
                             ContextualExportTaskExecutor executor) {
        Thread.interrupted();
        // 1. 原子 CAS: PENDING -> PROCESSING（若排队期间已被取消则立即退出）
        slot.stateLock.lock();
        try {
            if (slot.cancelRequested || slot.task.getStatus() != ExportTaskStatus.PENDING) {
                return;
            }
            slot.task.setStatus(ExportTaskStatus.PROCESSING);
            slot.task.setProgress(10);
        } finally {
            if (slot.stateLock.isHeldByCurrentThread()) {
                slot.stateLock.unlock();
            }
        }

        log.info("开始执行异步导出任务 [{}]: {}", taskId, taskName);
        try {
            Files.createDirectories(stagingDirPath);
            try (OutputStream out = Files.newOutputStream(slot.stagingFile)) {
                executor.execute(out, context);
            }

            if (slot.cancelRequested || slot.task.getStatus() == ExportTaskStatus.CANCELLED || Thread.currentThread().isInterrupted()) {
                return;
            }

            long fileSize = Files.size(slot.stagingFile);
            String storageKey = fileStorage.store(taskId, slot.stagingFile.toFile(), taskName + ".xlsx");
            String downloadUrl = fileStorage.getDownloadUrl(taskId, storageKey);

            // 2. 原子 CAS: PROCESSING -> SUCCESS（若持久化期间已被并发取消则撤销产物）
            boolean committed = false;
            slot.stateLock.lock();
            try {
                if (!slot.cancelRequested && slot.task.getStatus() == ExportTaskStatus.PROCESSING) {
                    slot.task.setStorageKey(storageKey);
                    slot.task.setFilePath(storageKey);
                    slot.task.setDownloadUrl(downloadUrl);
                    slot.task.setFileSize(fileSize);
                    slot.task.setProgress(100);
                    slot.task.setFinishTime(LocalDateTime.now());
                    slot.task.setStatus(ExportTaskStatus.SUCCESS);
                    committed = true;
                }
            } finally {
                if (slot.stateLock.isHeldByCurrentThread()) {
                    slot.stateLock.unlock();
                }
            }

            if (!committed) {
                deleteFromStorageQuietly(taskId, storageKey);
                return;
            }
            ExcelMetricsRecorder.Holder.get().recordAsyncTask("memory", "success");
            log.info("异步导出任务完成 [{}]: 文件大小 = {} 字节", taskId, fileSize);
        } catch (Throwable ex) {
            boolean cancelled = slot.cancelRequested
                    || slot.task.getStatus() == ExportTaskStatus.CANCELLED
                    || ex instanceof ExcelCancelledException
                    || ex instanceof InterruptedException
                    || Thread.currentThread().isInterrupted();
            if (!cancelled) {
                boolean markedFailed = false;
                slot.stateLock.lock();
                try {
                    if (!slot.cancelRequested && !AsyncExportTaskSupport.isTerminalStatus(slot.task.getStatus())) {
                        slot.task.setErrorMsg(ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName());
                        slot.task.setFinishTime(LocalDateTime.now());
                        slot.task.setStatus(ExportTaskStatus.FAILED);
                        markedFailed = true;
                    }
                } finally {
                    if (slot.stateLock.isHeldByCurrentThread()) {
                        slot.stateLock.unlock();
                    }
                }
                if (markedFailed) {
                    ExcelMetricsRecorder.Holder.get().recordAsyncTask("memory", "failed");
                    log.error("异步导出任务执行失败 [{}]: {}", taskId, ex.getMessage(), ex);
                }
            } else {
                log.info("异步导出任务已按取消信号中止 [{}]", taskId);
            }
            if (ex instanceof Error err) {
                throw err;
            }
        } finally {
            slot.stateLock.lock();
            try {
                slot.future = null;
            } finally {
                if (slot.stateLock.isHeldByCurrentThread()) {
                    slot.stateLock.unlock();
                }
            }
            // 确定性清理本地暂存文件（LocalFileSystemStorage 已 move 走时不存在；OSS 拷贝型存储或失败/取消时可靠释放磁盘）
            deleteQuietly(slot.stagingFile);
            Thread.interrupted();
        }
    }

    @Override
    public ExportTask getTask(String taskId) {
        if (taskId == null || taskId.isBlank()) {
            return null;
        }
        TaskSlot slot = taskCache.get(taskId);
        if (slot == null) {
            return null;
        }
        AsyncExportTaskSupport.checkOwnerAccess(slot.task, ownerIsolation);
        return slot.task;
    }

    @Override
    public void updateProgress(String taskId, int progress) {
        if (taskId == null || taskId.isBlank()) {
            return;
        }
        TaskSlot slot = taskCache.get(taskId);
        if (slot == null) {
            return;
        }
        slot.stateLock.lock();
        try {
            if (AsyncExportTaskSupport.isTerminalStatus(slot.task.getStatus())) {
                return;
            }
            slot.task.setProgress(AsyncExportTaskSupport.clampInProgressPercent(progress));
        } finally {
            if (slot.stateLock.isHeldByCurrentThread()) {
                slot.stateLock.unlock();
            }
        }
    }

    @Override
    public boolean cancel(String taskId) {
        if (taskId == null || taskId.isBlank()) {
            return false;
        }
        TaskSlot slot = taskCache.get(taskId);
        if (slot == null) {
            return false;
        }
        AsyncExportTaskSupport.checkOwnerAccess(slot.task, ownerIsolation);

        Future<?> futureToCancel;
        String storageKeyToDelete;
        slot.stateLock.lock();
        try {
            ExportTaskStatus current = slot.task.getStatus();
            if (AsyncExportTaskSupport.isTerminalStatus(current)) {
                return false;
            }
            slot.cancelRequested = true;
            slot.task.setFinishTime(LocalDateTime.now());
            slot.task.setStatus(ExportTaskStatus.CANCELLED);
            futureToCancel = slot.future;
            slot.future = null;
            storageKeyToDelete = slot.task.getStorageKey();
        } finally {
            if (slot.stateLock.isHeldByCurrentThread()) {
                slot.stateLock.unlock();
            }
        }

        if (futureToCancel != null) {
            futureToCancel.cancel(true);
        }
        if (storageKeyToDelete != null) {
            deleteFromStorageQuietly(taskId, storageKeyToDelete);
        }
        deleteQuietly(slot.stagingFile);
        ExcelMetricsRecorder.Holder.get().recordAsyncTask("memory", "cancelled");
        return true;
    }

    @Override
    public void cleanExpiredTasks(Duration retention) {
        if (retention == null || retention.isNegative() || retention.isZero()) {
            retention = Duration.ofHours(24);
        }
        LocalDateTime threshold = LocalDateTime.now().minus(retention);
        List<String> snapshotIds = new ArrayList<>(activeTaskIds);

        for (String taskId : snapshotIds) {
            TaskSlot slot = taskCache.get(taskId);
            if (slot == null) {
                activeTaskIds.remove(taskId);
                continue;
            }
            LocalDateTime finishTime = slot.task.getFinishTime();
            if (finishTime != null && finishTime.isBefore(threshold)) {
                taskCache.remove(taskId);
                activeTaskIds.remove(taskId);
                if (slot.task.getStorageKey() != null) {
                    deleteFromStorageQuietly(taskId, slot.task.getStorageKey());
                }
                deleteQuietly(slot.stagingFile);
            }
        }
    }

    /**
     * 获取当前内存缓存中活跃记录数（主要用于监控与单元测试断言有界 LRU 行为）
     */
    public int getCachedTaskCount() {
        return taskCache.size();
    }

    private void cleanupEvictedSlot(String taskId, TaskSlot slot) {
        if (slot == null) {
            return;
        }
        if (slot.task.getStorageKey() != null) {
            deleteFromStorageQuietly(taskId, slot.task.getStorageKey());
        }
        deleteQuietly(slot.stagingFile);
    }

    private void deleteFromStorageQuietly(String taskId, String storageKey) {
        try {
            fileStorage.delete(taskId, storageKey);
        } catch (Throwable ex) {
            log.warn("清理异步导出存储文件失败 [taskId={}, storageKey={}]: {}", taskId, storageKey, ex.getMessage());
        }
    }

    private static void deleteQuietly(Path path) {
        if (path != null) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException ignored) {
            }
        }
    }

    @Override
    public void destroy() {
        AsyncExportTaskSupport.shutdownManagedScheduler(cleanerScheduler);
        AsyncExportTaskSupport.shutdownManagedExecutor(workerExecutor);
    }

    private static final class TaskSlot {
        private final ExportTask task;
        private final Path stagingFile;
        private final ReentrantLock stateLock = new ReentrantLock();
        private Future<?> future;
        private volatile boolean cancelRequested = false;

        private TaskSlot(ExportTask task, Path stagingFile) {
            this.task = task;
            this.stagingFile = stagingFile;
        }
    }

    private final class InMemoryTaskContext implements ExportTaskContext {
        private final String taskId;
        private final String taskName;
        private final AsyncExportTaskSupport.OwnerSnapshot owner;
        private final TaskSlot slot;

        private InMemoryTaskContext(String taskId, String taskName, AsyncExportTaskSupport.OwnerSnapshot owner, TaskSlot slot) {
            this.taskId = taskId;
            this.taskName = taskName;
            this.owner = owner;
            this.slot = slot;
        }

        @Override
        public String getTaskId() {
            return taskId;
        }

        @Override
        public String getTaskName() {
            return taskName;
        }

        @Override
        public void updateProgress(int progress) {
            InMemoryAsyncExportTaskService.this.updateProgress(taskId, progress);
        }

        @Override
        public boolean isCancelled() {
            return slot.cancelRequested
                    || slot.task.getStatus() == ExportTaskStatus.CANCELLED
                    || Thread.currentThread().isInterrupted();
        }

        @Override
        public String getUserId() {
            return owner.userId();
        }

        @Override
        public String getTenantId() {
            return owner.tenantId();
        }

        @Override
        public String getTraceId() {
            return owner.traceId();
        }
    }
}
