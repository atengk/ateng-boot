package io.github.atengk.boot.excel.async;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.excel.async.storage.ExportFileStorage;
import io.github.atengk.boot.excel.async.storage.LocalFileSystemStorage;
import io.github.atengk.boot.excel.enums.AsyncOwnerIsolation;
import io.github.atengk.boot.excel.exception.ExcelCancelledException;
import io.github.atengk.boot.excel.metrics.ExcelMetricsRecorder;
import io.github.atengk.boot.excel.properties.ExcelAsyncExportProperties;
import io.github.atengk.boot.excel.properties.ExcelAsyncExportRedisProperties;
import io.github.atengk.boot.excel.properties.ExcelProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.core.env.Environment;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.util.Assert;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 基于 Redis 的分布式异步海量 Excel 导出任务中心实现
 * <p>
 * 工业级分布式状态机架构：
 * <ul>
 *     <li><b>全状态机原子 Lua CAS</b>：所有状态迁跃（{@code PENDING -> PROCESSING -> SUCCESS/FAILED}、
 *     {@code PENDING|PROCESSING -> CANCELLED}、进度/心跳续租与租约超时自恢复）统一经由 Lua CAS 原子校验，杜绝并发覆写与双重取消；</li>
 *     <li><b>跨节点取消传播</b>：后台租约心跳若探测到其他节点已取消该任务，立即向本机正在执行的工作线程发出中断与上下文取消信号；</li>
 *     <li><b>零孤儿键与零暂存泄漏</b>：队列满拒绝自动清理预写 Redis Key；{@code finally} 确定性销毁本地暂存文件（兼容移动型本地存储与拷贝型 OSS 存储）；</li>
 *     <li><b>非阻塞分批清理</b>：过期 ZSET 索引按 {@code cleanup-batch-size} 分批拉取并优先采用 Redis {@code UNLINK} 异步摘除元数据键；</li>
 *     <li><b>受管并发与属主隔离</b>：基于 Core {@code AsyncExecutorFactory} 装配双模线程执行器并强制执行 {@link AsyncOwnerIsolation} 防越权校验。</li>
 * </ul>
 * </p>
 *
 * @author Ateng
 * @since 2026-10-20
 */
public class RedisAsyncExportTaskService implements AsyncExportTaskService, DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(RedisAsyncExportTaskService.class);

    private static final String EXPIRE_INDEX_SUFFIX = "expire-index";
    private static final int MAX_CLEANUP_ROUNDS = 1000;

    /**
     * 通用状态机原子 CAS Lua 脚本：
     * KEYS[1] = 任务键
     * ARGV[1] = 新任务 JSON
     * ARGV[2] = 过期秒数（>= 1）
     * ARGV[3] = 允许的当前前置状态逗号列表（如 "PENDING"、"PROCESSING"、"PENDING,PROCESSING"）
     */
    static final RedisScript<Long> CAS_STATUS_TRANSITION_SCRIPT = new DefaultRedisScript<>(
            "local current = redis.call('get', KEYS[1])\n" +
            "if not current then return 0 end\n" +
            "for expected in string.gmatch(ARGV[3], '[^,]+') do\n" +
            "    if string.find(current, '\"status\":\"' .. expected .. '\"', 1, true)\n" +
            "       or string.find(current, '\"status\": \"' .. expected .. '\"', 1, true) then\n" +
            "        redis.call('set', KEYS[1], ARGV[1], 'EX', tonumber(ARGV[2]))\n" +
            "        return 1\n" +
            "    end\n" +
            "end\n" +
            "return 0\n",
            Long.class
    );

    private final StringRedisTemplate redisTemplate;
    private final ExportFileStorage fileStorage;
    private final Map<String, LocalExecutionHandle> localHandles = new ConcurrentHashMap<>(128);

    private final Path tempDirPath;
    private final AsyncTaskExecutor workerExecutor;
    private final ThreadPoolTaskScheduler heartbeatScheduler;
    private final ThreadPoolTaskScheduler cleanerScheduler;
    private final String keyPrefix;
    private final Duration ttl;
    private final Duration retention;
    private final Duration leaseTimeout;
    private final int cleanupBatchSize;
    private final AsyncOwnerIsolation ownerIsolation;

    public RedisAsyncExportTaskService(ExcelProperties excelProperties, StringRedisTemplate redisTemplate) {
        this(excelProperties, redisTemplate, new LocalFileSystemStorage(excelProperties), null);
    }

    public RedisAsyncExportTaskService(ExcelProperties excelProperties,
                                       StringRedisTemplate redisTemplate,
                                       ExportFileStorage fileStorage) {
        this(excelProperties, redisTemplate, fileStorage, null);
    }

    public RedisAsyncExportTaskService(ExcelProperties excelProperties,
                                       StringRedisTemplate redisTemplate,
                                       ExportFileStorage fileStorage,
                                       Environment environment) {
        Assert.notNull(redisTemplate, "StringRedisTemplate 不可为空");
        Assert.notNull(fileStorage, "ExportFileStorage 不可为空");
        this.redisTemplate = redisTemplate;
        this.fileStorage = fileStorage;

        ExcelAsyncExportProperties props = (excelProperties != null && excelProperties.getAsyncExport() != null)
                ? excelProperties.getAsyncExport()
                : new ExcelAsyncExportProperties();
        ExcelAsyncExportRedisProperties redisProps = props.getRedis() != null
                ? props.getRedis()
                : new ExcelAsyncExportRedisProperties();

        this.keyPrefix = redisProps.getKeyPrefix();
        this.ttl = (redisProps.getTtl() != null) ? redisProps.getTtl() : Duration.ofHours(24);
        this.retention = (props.getRetentionPeriod() != null && !props.getRetentionPeriod().isNegative() && !props.getRetentionPeriod().isZero())
                ? props.getRetentionPeriod()
                : this.ttl;
        this.leaseTimeout = (props.getLeaseTimeout() != null) ? props.getLeaseTimeout() : Duration.ofMinutes(30);
        this.cleanupBatchSize = Math.max(1, redisProps.getCleanupBatchSize());
        this.ownerIsolation = props.getOwnerIsolation() != null ? props.getOwnerIsolation() : AsyncOwnerIsolation.NONE;

        String dir = props.getTempDir();
        if (dir == null || dir.isBlank()) {
            this.tempDirPath = Paths.get(System.getProperty("java.io.tmpdir"), "ateng-excel-async-temp");
        } else {
            this.tempDirPath = Paths.get(dir, "temp");
        }

        try {
            Files.createDirectories(this.tempDirPath);
        } catch (IOException e) {
            log.warn("创建 Redis 异步导出本地临时目录失败: {}", e.getMessage());
        }

        this.workerExecutor = AsyncExportTaskSupport.createManagedWorkerExecutor("ateng-excel-redis-async-", props, environment);
        this.heartbeatScheduler = AsyncExportTaskSupport.createManagedScheduler("excel-redis-heartbeat", 1);
        this.cleanerScheduler = AsyncExportTaskSupport.createManagedScheduler("excel-redis-cleaner", 1);
        this.cleanerScheduler.getScheduledExecutor().scheduleAtFixedRate(
                () -> {
                    try {
                        cleanExpiredTasks(this.retention);
                    } catch (Throwable ex) {
                        log.warn("分布式异步导出过期索引定时清理异常: {}", ex.getMessage());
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
        Path tempFile = tempDirPath.resolve(taskId + ".tmp");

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
                .leaseExpireTime(LocalDateTime.now().plus(leaseTimeout))
                .build();

        saveTask(task);
        LocalExecutionHandle handle = new LocalExecutionHandle();
        localHandles.put(taskId, handle);
        ExcelMetricsRecorder.Holder.get().recordAsyncTask("redis", "submitted");

        ExportTaskContext context = new RedisTaskContext(taskId, finalTaskName, owner, handle);

        Future<?> future;
        try {
            future = workerExecutor.submit(() -> executeTask(taskId, finalTaskName, task, tempFile, handle, context, executor));
        } catch (RejectedExecutionException rex) {
            localHandles.remove(taskId, handle);
            deleteQuietly(tempFile);
            // 队列满拒绝时彻底清理预写 Redis Key，杜绝孤儿键残留在缓存中
            unlinkOrDelete(keyPrefix + taskId);
            ExcelMetricsRecorder.Holder.get().recordAsyncTask("redis", "rejected");
            log.warn("异步导出任务队列已满，拒绝排队并已清理元数据 [{}]: {}", taskId, finalTaskName);
            throw new BusinessException(CommonResultCode.TOO_MANY_REQUESTS.getCode(), "异步导出任务队列已满，请稍后重试", rex);
        }

        // 原子绑定 Future：消除 submit 返回前 cancel() 抢先执行的竞态窗口
        handle.attachFuture(future);
        return taskId;
    }

    private void executeTask(String taskId,
                             String taskName,
                             ExportTask task,
                             Path tempFile,
                             LocalExecutionHandle handle,
                             ExportTaskContext context,
                             ContextualExportTaskExecutor executor) {
        Thread.interrupted();
        String key = keyPrefix + taskId;

        // 1. 原子 CAS: PENDING -> PROCESSING（排队期间已被任意节点取消则立即退出）
        task.setStatus(ExportTaskStatus.PROCESSING);
        task.setProgress(10);
        task.setLeaseExpireTime(LocalDateTime.now().plus(leaseTimeout));
        Long started = executeCasTransition(key, JsonUtil.toJsonString(task), ttl, "PENDING");
        if (started != null && started == 0L) {
            localHandles.remove(taskId, handle);
            log.info("分布式异步导出任务 [{}] 在排队期间已终止或被取消，放弃执行", taskId);
            return;
        }
        if (started == null) {
            saveTask(task);
        }

        log.info("开始执行分布式异步导出任务 [{}]: {}", taskId, taskName);
        long intervalSeconds = Math.max(1L, Math.min(60L, Math.max(1L, leaseTimeout.toSeconds() / 3L)));
        ScheduledFuture<?> heartbeatFuture = heartbeatScheduler.getScheduledExecutor().scheduleWithFixedDelay(
                () -> refreshLease(taskId, handle),
                intervalSeconds,
                intervalSeconds,
                TimeUnit.SECONDS
        );

        try {
            Files.createDirectories(tempDirPath);
            try (OutputStream fos = Files.newOutputStream(tempFile)) {
                executor.execute(fos, context);
            }

            if (handle.cancelRequested || Thread.currentThread().isInterrupted()) {
                return;
            }
            ExportTask latestBeforeStore = loadTaskRaw(taskId, false);
            if (latestBeforeStore != null && latestBeforeStore.getStatus() == ExportTaskStatus.CANCELLED) {
                return;
            }

            long fileSize = Files.size(tempFile);
            String storageKey = fileStorage.store(taskId, tempFile.toFile(), taskName + ".xlsx");
            String downloadUrl = fileStorage.getDownloadUrl(taskId, storageKey);

            // 2. 原子 CAS: PROCESSING -> SUCCESS（若写盘/上传期间被并发取消或超时接管，立即回滚删除已上传产物）
            ExportTask completed = ExportTask.builder()
                    .taskId(taskId)
                    .taskName(taskName)
                    .status(ExportTaskStatus.SUCCESS)
                    .progress(100)
                    .storageKey(storageKey)
                    .filePath(storageKey)
                    .downloadUrl(downloadUrl)
                    .fileSize(fileSize)
                    .userId(task.getUserId())
                    .tenantId(task.getTenantId())
                    .traceId(task.getTraceId())
                    .createTime(task.getCreateTime())
                    .finishTime(LocalDateTime.now())
                    .build();

            Duration completedTtl = ttl.plusHours(1);
            Long committed = executeCasTransition(key, JsonUtil.toJsonString(completed), completedTtl, "PROCESSING");
            if (committed != null && committed == 0L) {
                log.info("分布式异步导出任务 [{}] 完成落盘时检测到已被并发取消或终结，正在回收产物", taskId);
                deleteFromStorageQuietly(taskId, storageKey);
                return;
            }
            if (committed == null) {
                redisTemplate.opsForValue().set(key, JsonUtil.toJsonString(completed), completedTtl);
            }
            registerExpireIndex(taskId, storageKey);
            ExcelMetricsRecorder.Holder.get().recordAsyncTask("redis", "success");
            log.info("分布式异步导出任务完成 [{}]: 文件大小 = {} 字节", taskId, fileSize);
        } catch (Throwable ex) {
            boolean cancelled = handle.cancelRequested
                    || ex instanceof ExcelCancelledException
                    || ex instanceof InterruptedException
                    || Thread.currentThread().isInterrupted();
            if (!cancelled) {
                ExportTask latest = loadTaskRaw(taskId, false);
                cancelled = (latest != null && latest.getStatus() == ExportTaskStatus.CANCELLED);
            }
            if (!cancelled) {
                ExportTask failed = ExportTask.builder()
                        .taskId(taskId)
                        .taskName(taskName)
                        .status(ExportTaskStatus.FAILED)
                        .progress(task.getProgress())
                        .errorMsg(ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName())
                        .userId(task.getUserId())
                        .tenantId(task.getTenantId())
                        .traceId(task.getTraceId())
                        .createTime(task.getCreateTime())
                        .finishTime(LocalDateTime.now())
                        .build();
                Long updated = executeCasTransition(key, JsonUtil.toJsonString(failed), ttl, "PROCESSING");
                if (updated == null) {
                    saveTask(failed);
                    ExcelMetricsRecorder.Holder.get().recordAsyncTask("redis", "failed");
                } else if (updated == 1L) {
                    ExcelMetricsRecorder.Holder.get().recordAsyncTask("redis", "failed");
                }
                log.error("分布式异步导出任务执行失败 [{}]: {}", taskId, ex.getMessage(), ex);
            } else {
                log.info("分布式异步导出任务已按取消信号中止 [{}]", taskId);
            }
            if (ex instanceof Error err) {
                throw err;
            }
        } finally {
            heartbeatFuture.cancel(false);
            localHandles.remove(taskId, handle);
            // 无论成功（OSS 拷贝型存储）/失败/取消，均确定性清理本地暂存临时文件；LocalFileSystemStorage 移动走时文件已不存在
            deleteQuietly(tempFile);
            Thread.interrupted();
        }
    }

    @Override
    public ExportTask getTask(String taskId) {
        if (taskId == null || taskId.isBlank()) {
            return null;
        }
        // 先以纯只读模式加载并校验属主访问权，杜绝越权调用触发对他人任务的租约超时写操作
        ExportTask task = loadTaskRaw(taskId, false);
        if (task == null) {
            return null;
        }
        AsyncExportTaskSupport.checkOwnerAccess(task, ownerIsolation);
        return reconcileLeaseTimeoutIfExpired(taskId, task);
    }

    private ExportTask loadTaskRaw(String taskId, boolean checkLeaseTimeout) {
        String key = keyPrefix + taskId;
        String json = redisTemplate.opsForValue().get(key);
        if (json == null || json.isBlank()) {
            return null;
        }
        ExportTask task = JsonUtil.parseObject(json, ExportTask.class);
        if (task == null) {
            return null;
        }
        return checkLeaseTimeout ? reconcileLeaseTimeoutIfExpired(taskId, task) : task;
    }

    private ExportTask reconcileLeaseTimeoutIfExpired(String taskId, ExportTask task) {
        if (task != null && task.getStatus() == ExportTaskStatus.PROCESSING
                && task.getLeaseExpireTime() != null
                && LocalDateTime.now().isAfter(task.getLeaseExpireTime())) {
            String key = keyPrefix + taskId;
            task.setStatus(ExportTaskStatus.FAILED);
            task.setErrorMsg("导出节点异常离线或任务执行超时（租约超期）");
            task.setFinishTime(LocalDateTime.now());
            String failedJson = JsonUtil.toJsonString(task);
            Long updated = executeCasTransition(key, failedJson, ttl, "PROCESSING");
            if (updated != null && updated == 1L) {
                ExcelMetricsRecorder.Holder.get().recordAsyncTask("redis", "timeout");
                log.warn("检测到分布式异步导出任务 [{}] 执行租约超期，已原子流转为 FAILED 状态", taskId);
            } else if (updated == null) {
                saveTask(task);
                ExcelMetricsRecorder.Holder.get().recordAsyncTask("redis", "timeout");
                log.warn("检测到分布式异步导出任务 [{}] 执行租约超期，已流转为 FAILED 状态 (降级回写)", taskId);
            } else {
                String latestJson = redisTemplate.opsForValue().get(key);
                if (latestJson != null && !latestJson.isBlank()) {
                    task = JsonUtil.parseObject(latestJson, ExportTask.class);
                }
            }
        }
        return task;
    }

    @Override
    public void updateProgress(String taskId, int progress) {
        if (taskId == null || taskId.isBlank()) {
            return;
        }
        ExportTask task = loadTaskRaw(taskId, false);
        if (task == null || AsyncExportTaskSupport.isTerminalStatus(task.getStatus())) {
            return;
        }
        ExportTaskStatus currentStatus = task.getStatus();
        task.setProgress(AsyncExportTaskSupport.clampInProgressPercent(progress));
        task.setLeaseExpireTime(LocalDateTime.now().plus(leaseTimeout));
        String key = keyPrefix + taskId;
        String updatedJson = JsonUtil.toJsonString(task);
        Long updated = executeCasTransition(key, updatedJson, ttl, currentStatus.name());
        if (updated == null) {
            saveTask(task);
        }
    }

    private void refreshLease(String taskId, LocalExecutionHandle handle) {
        try {
            ExportTask task = loadTaskRaw(taskId, false);
            if (task == null || AsyncExportTaskSupport.isTerminalStatus(task.getStatus())) {
                // 跨节点取消/终态实时传播至本机工作线程
                handle.cancelLocalExecution();
                return;
            }
            if (task.getStatus() == ExportTaskStatus.PROCESSING) {
                task.setLeaseExpireTime(LocalDateTime.now().plus(leaseTimeout));
                Long updated = executeCasTransition(keyPrefix + taskId, JsonUtil.toJsonString(task), ttl, "PROCESSING");
                if (updated == null) {
                    saveTask(task);
                } else if (updated == 0L) {
                    ExportTask latest = loadTaskRaw(taskId, false);
                    if (latest == null || AsyncExportTaskSupport.isTerminalStatus(latest.getStatus())) {
                        handle.cancelLocalExecution();
                    }
                    return;
                }
                log.debug("分布式异步导出任务 [{}] 租约心跳续期成功", taskId);
            }
        } catch (Throwable ex) {
            log.warn("分布式异步导出任务 [{}] 租约心跳续期异常: {}", taskId, ex.getMessage());
        }
    }

    private Long executeCasTransition(String key, String newJson, Duration expireDuration, String allowedStatuses) {
        long expireSeconds = Math.max(1L, expireDuration != null ? expireDuration.toSeconds() : ttl.toSeconds());
        try {
            return redisTemplate.execute(
                    CAS_STATUS_TRANSITION_SCRIPT,
                    Collections.singletonList(key),
                    newJson,
                    String.valueOf(expireSeconds),
                    allowedStatuses
            );
        } catch (Throwable ex) {
            log.debug("Redis CAS 脚本执行异常，将按场景降级处理: {}", ex.getMessage());
            return null;
        }
    }

    @Override
    public boolean cancel(String taskId) {
        if (taskId == null || taskId.isBlank()) {
            return false;
        }
        // 先只读加载并校验属主隔离，防止越权取消触发对他人任务状态的写副作用
        ExportTask task = loadTaskRaw(taskId, false);
        if (task == null) {
            return false;
        }
        AsyncExportTaskSupport.checkOwnerAccess(task, ownerIsolation);
        task = reconcileLeaseTimeoutIfExpired(taskId, task);
        if (task == null || AsyncExportTaskSupport.isTerminalStatus(task.getStatus())) {
            return false;
        }

        task.setStatus(ExportTaskStatus.CANCELLED);
        task.setFinishTime(LocalDateTime.now());
        String key = keyPrefix + taskId;
        Long updated = executeCasTransition(key, JsonUtil.toJsonString(task), ttl, "PENDING,PROCESSING");
        if (updated != null && updated == 0L) {
            // 并发状态下已被其他节点完成、失败或取消，严格防重复返回 true
            return false;
        }
        if (updated == null) {
            saveTask(task);
        }

        LocalExecutionHandle handle = localHandles.remove(taskId);
        if (handle != null) {
            handle.cancelLocalExecution();
        }

        if (task.getStorageKey() != null) {
            ZSetOperations<String, String> zSetOps = redisTemplate.opsForZSet();
            if (zSetOps != null) {
                zSetOps.remove(keyPrefix + EXPIRE_INDEX_SUFFIX, taskId + "|" + task.getStorageKey());
            }
            deleteFromStorageQuietly(taskId, task.getStorageKey());
        }
        ExcelMetricsRecorder.Holder.get().recordAsyncTask("redis", "cancelled");
        return true;
    }

    @Override
    public void cleanExpiredTasks(Duration retention) {
        Duration effectiveRetention = (retention != null && !retention.isNegative() && !retention.isZero())
                ? retention
                : this.retention;

        // 1. 按 cleanupBatchSize 分批扫描 Redis ZSet 过期索引并通过 ZREM 原子抢占到期条目，防止单次大范围扫表阻塞 Redis 主线程
        ZSetOperations<String, String> zSetOps = redisTemplate.opsForZSet();
        if (zSetOps != null) {
            String expireIndexKey = keyPrefix + EXPIRE_INDEX_SUFFIX;
            long deltaMillis = this.retention.toMillis() - effectiveRetention.toMillis();
            double cutoffScore = (double) (System.currentTimeMillis() + deltaMillis);
            Set<String> deferredMembers = new HashSet<>();

            for (int round = 0; round < MAX_CLEANUP_ROUNDS; round++) {
                Set<String> batch = fetchExpiredBatch(zSetOps, expireIndexKey, cutoffScore);
                if (batch == null || batch.isEmpty()) {
                    break;
                }
                int claimedInBatch = 0;
                for (String member : batch) {
                    if (member == null || member.isBlank() || deferredMembers.contains(member)) {
                        continue;
                    }
                    Long removed = zSetOps.remove(expireIndexKey, member);
                    if (removed != null && removed > 0L) {
                        claimedInBatch++;
                        boolean reclaimed = reclaimClaimedEntry(zSetOps, expireIndexKey, member);
                        if (!reclaimed) {
                            deferredMembers.add(member);
                        }
                    }
                }
                if (batch.size() < cleanupBatchSize || claimedInBatch == 0) {
                    break;
                }
            }
        }

        // 2. 防御性清理本地临时遗留的未闭合 tmp 文件
        try (var stream = Files.list(tempDirPath)) {
            stream.filter(Files::isRegularFile)
                    .forEach(path -> {
                        try {
                            var lastModified = Files.getLastModifiedTime(path).toInstant();
                            if (lastModified.plus(effectiveRetention).isBefore(Instant.now())) {
                                Files.deleteIfExists(path);
                            }
                        } catch (IOException ignored) {
                        }
                    });
        } catch (IOException ignored) {
        }
    }

    private Set<String> fetchExpiredBatch(ZSetOperations<String, String> zSetOps, String expireIndexKey, double cutoffScore) {
        Set<String> paged = zSetOps.rangeByScore(expireIndexKey, 0D, cutoffScore, 0L, cleanupBatchSize);
        if (paged != null) {
            return paged;
        }
        return zSetOps.rangeByScore(expireIndexKey, 0D, cutoffScore);
    }

    private boolean reclaimClaimedEntry(ZSetOperations<String, String> zSetOps, String expireIndexKey, String member) {
        int sepIndex = member.indexOf('|');
        if (sepIndex <= 0 || sepIndex >= member.length() - 1) {
            log.warn("忽略格式非法的 Redis 异步导出过期索引成员: {}", member);
            return true;
        }
        String expiredTaskId = member.substring(0, sepIndex);
        String storageKey = member.substring(sepIndex + 1);
        try {
            fileStorage.delete(expiredTaskId, storageKey);
        } catch (Throwable ex) {
            log.warn("回收过期分布式异步导出存储文件失败 [taskId={}, storageKey={}]，将重新入队等待重试: {}", expiredTaskId, storageKey, ex.getMessage());
            try {
                zSetOps.add(expireIndexKey, member, (double) (System.currentTimeMillis() + 60_000L));
            } catch (Throwable reAddEx) {
                log.warn("重入队 Redis 异步导出过期索引失败 [member={}]: {}", member, reAddEx.getMessage());
            }
            return false;
        }
        unlinkOrDelete(keyPrefix + expiredTaskId);
        return true;
    }

    private void unlinkOrDelete(String key) {
        try {
            Boolean unlinked = redisTemplate.unlink(key);
            if (Boolean.TRUE.equals(unlinked)) {
                return;
            }
            // Mock 或不支持 UNLINK 时兼容回退 delete
            redisTemplate.delete(key);
        } catch (Throwable ex) {
            try {
                redisTemplate.delete(key);
            } catch (Throwable delEx) {
                log.warn("删除 Redis 异步导出元数据键失败 [key={}]: {}", key, delEx.getMessage());
            }
        }
    }

    private void registerExpireIndex(String taskId, String storageKey) {
        if (storageKey != null && !storageKey.isBlank()) {
            ZSetOperations<String, String> zSetOps = redisTemplate.opsForZSet();
            if (zSetOps != null) {
                double expireAtMillis = (double) (System.currentTimeMillis() + retention.toMillis());
                zSetOps.add(keyPrefix + EXPIRE_INDEX_SUFFIX, taskId + "|" + storageKey, expireAtMillis);
            }
        }
    }

    private void saveTask(ExportTask task) {
        if (task == null || task.getTaskId() == null) {
            return;
        }
        String key = keyPrefix + task.getTaskId();
        String json = JsonUtil.toJsonString(task);
        redisTemplate.opsForValue().set(key, json, ttl);
    }

    private void deleteFromStorageQuietly(String taskId, String storageKey) {
        try {
            fileStorage.delete(taskId, storageKey);
        } catch (Throwable ex) {
            log.warn("清理分布式异步导出存储文件失败 [taskId={}, storageKey={}]: {}", taskId, storageKey, ex.getMessage());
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
        AsyncExportTaskSupport.shutdownManagedScheduler(heartbeatScheduler);
        AsyncExportTaskSupport.shutdownManagedExecutor(workerExecutor);
    }

    private static final class LocalExecutionHandle {
        private final ReentrantLock lock = new ReentrantLock();
        private Future<?> future;
        private volatile boolean cancelRequested = false;

        private void attachFuture(Future<?> submitted) {
            boolean cancelImmediately = false;
            lock.lock();
            try {
                if (cancelRequested) {
                    cancelImmediately = true;
                } else {
                    this.future = submitted;
                }
            } finally {
                if (lock.isHeldByCurrentThread()) {
                    lock.unlock();
                }
            }
            if (cancelImmediately && submitted != null) {
                submitted.cancel(true);
            }
        }

        private void cancelLocalExecution() {
            Future<?> target;
            lock.lock();
            try {
                this.cancelRequested = true;
                target = this.future;
                this.future = null;
            } finally {
                if (lock.isHeldByCurrentThread()) {
                    lock.unlock();
                }
            }
            if (target != null) {
                target.cancel(true);
            }
        }
    }

    private final class RedisTaskContext implements ExportTaskContext {
        private final String taskId;
        private final String taskName;
        private final AsyncExportTaskSupport.OwnerSnapshot owner;
        private final LocalExecutionHandle handle;

        private RedisTaskContext(String taskId, String taskName, AsyncExportTaskSupport.OwnerSnapshot owner, LocalExecutionHandle handle) {
            this.taskId = taskId;
            this.taskName = taskName;
            this.owner = owner;
            this.handle = handle;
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
            RedisAsyncExportTaskService.this.updateProgress(taskId, progress);
        }

        @Override
        public boolean isCancelled() {
            return handle.cancelRequested || Thread.currentThread().isInterrupted();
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
