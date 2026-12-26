package io.github.atengk.boot.job.local.storage;

import io.github.atengk.boot.job.local.model.JobExecutionRecord;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 基于内存的有界环形队列任务执行日志存储提供者
 * <p>
 * 默认每任务保留固定条数（默认 100 条）执行记录，超出容量时自动执行 FIFO 淘汰，杜绝高频调度堆内存溢出。
 * 全链路采用 {@link ReentrantLock} 替代内置监视器锁，消除 JDK 21+ 虚拟线程 Carrier Pinning。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-25
 */
public class InMemoryJobLogStorageProvider implements JobLogStorageProvider {

    private final int capacity;
    private final ConcurrentMap<String, LogBucket> logMap = new ConcurrentHashMap<>();

    public InMemoryJobLogStorageProvider() {
        this(100);
    }

    public InMemoryJobLogStorageProvider(int capacity) {
        this.capacity = capacity > 0 ? capacity : 100;
    }

    @Override
    public void saveLog(JobExecutionRecord record) {
        if (record == null || record.getJobName() == null) {
            return;
        }
        String jobName = record.getJobName();
        // 使用 compute 保证与空桶回收之间无丢失写入竞态
        logMap.compute(jobName, (k, existing) -> {
            LogBucket bucket = existing != null ? existing : new LogBucket();
            bucket.lock.lock();
            try {
                bucket.queue.addFirst(record);
                while (bucket.queue.size() > capacity) {
                    bucket.queue.removeLast();
                }
            } finally {
                if (bucket.lock.isHeldByCurrentThread()) {
                    bucket.lock.unlock();
                }
            }
            return bucket;
        });
    }

    @Override
    public List<JobExecutionRecord> listLogs(String jobName, int limit) {
        if (jobName == null) {
            return Collections.emptyList();
        }
        LogBucket bucket = logMap.get(jobName);
        if (bucket == null) {
            return Collections.emptyList();
        }
        bucket.lock.lock();
        try {
            int max = limit > 0 ? limit : capacity;
            List<JobExecutionRecord> result = new ArrayList<>(Math.min(bucket.queue.size(), max));
            int count = 0;
            for (JobExecutionRecord r : bucket.queue) {
                if (count++ >= max) {
                    break;
                }
                result.add(r);
            }
            return Collections.unmodifiableList(result);
        } finally {
            if (bucket.lock.isHeldByCurrentThread()) {
                bucket.lock.unlock();
            }
        }
    }

    @Override
    public int cleanExpiredLogs(Instant expireBefore) {
        if (expireBefore == null) {
            return 0;
        }
        int cleaned = 0;
        for (Map.Entry<String, LogBucket> entry : logMap.entrySet()) {
            String jobName = entry.getKey();
            LogBucket bucket = entry.getValue();
            boolean shouldRemoveBucket = false;
            bucket.lock.lock();
            try {
                Iterator<JobExecutionRecord> iterator = bucket.queue.iterator();
                while (iterator.hasNext()) {
                    JobExecutionRecord record = iterator.next();
                    if (record.getFireTime() != null && record.getFireTime().isBefore(expireBefore)) {
                        iterator.remove();
                        cleaned++;
                    }
                }
                shouldRemoveBucket = bucket.queue.isEmpty();
            } finally {
                if (bucket.lock.isHeldByCurrentThread()) {
                    bucket.lock.unlock();
                }
            }
            if (shouldRemoveBucket) {
                // 在 computeIfPresent 原子复核空桶，避免与并发 saveLog 产生写入丢失
                logMap.computeIfPresent(jobName, (k, current) -> {
                    if (current != bucket) {
                        return current;
                    }
                    current.lock.lock();
                    try {
                        return current.queue.isEmpty() ? null : current;
                    } finally {
                        if (current.lock.isHeldByCurrentThread()) {
                            current.lock.unlock();
                        }
                    }
                });
            }
        }
        return cleaned;
    }

    /**
     * 按任务名称移除对应内存日志桶（在动态任务注销下线时释放堆内存）
     *
     * @param jobName 任务名称
     */
    public void removeJobLogs(String jobName) {
        if (jobName != null && !jobName.isBlank()) {
            logMap.remove(jobName.trim());
        }
    }

    /**
     * 获取当前内存中持有的任务日志桶数量（用于测试与内存防爆监控）
     *
     * @return 日志桶数量
     */
    public int getBucketCount() {
        return logMap.size();
    }

    /**
     * 获取当前配置的有界队列容量上限
     *
     * @return 单任务最大记录条数
     */
    public int getCapacity() {
        return capacity;
    }

    /**
     * 获取指定任务当前内存队列中的实际日志数量（用于测试与监控断言）
     *
     * @param jobName 任务名称
     * @return 当前记录条数
     */
    public int getLogCount(String jobName) {
        if (jobName == null) {
            return 0;
        }
        LogBucket bucket = logMap.get(jobName);
        if (bucket == null) {
            return 0;
        }
        bucket.lock.lock();
        try {
            return bucket.queue.size();
        } finally {
            if (bucket.lock.isHeldByCurrentThread()) {
                bucket.lock.unlock();
            }
        }
    }

    /**
     * 清理所有内存日志记录
     */
    public void clear() {
        logMap.clear();
    }

    private static final class LogBucket {
        private final ReentrantLock lock = new ReentrantLock();
        private final Deque<JobExecutionRecord> queue = new ArrayDeque<>();
    }
}
