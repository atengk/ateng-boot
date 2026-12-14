package io.github.atengk.boot.workflow.repository.memory;

import io.github.atengk.boot.core.model.PageQuery;
import io.github.atengk.boot.core.model.PageResult;
import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.workflow.model.domain.CcRecord;
import io.github.atengk.boot.workflow.model.domain.ExecutionToken;
import io.github.atengk.boot.workflow.model.domain.ProcessDefinition;
import io.github.atengk.boot.workflow.model.domain.ProcessDefinitionVersion;
import io.github.atengk.boot.workflow.model.domain.ProcessInstance;
import io.github.atengk.boot.workflow.model.domain.TaskHistory;
import io.github.atengk.boot.workflow.model.domain.WorkflowTask;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * 工作流纯内存有界参考存储容器
 * 基于 {@link ReentrantLock} 保障虚拟线程并发安全，使用深拷贝隔离防止外部突变污染
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class InMemoryWorkflowStore {

    private static final Logger log = LoggerFactory.getLogger(InMemoryWorkflowStore.class);

    private final ReentrantLock lock = new ReentrantLock();
    private final int maxEntries;

    final Map<Long, ProcessDefinition> definitions = new LinkedHashMap<>();
    final Map<Long, ProcessDefinitionVersion> versions = new LinkedHashMap<>();
    final Map<Long, ProcessInstance> instances = new LinkedHashMap<>();
    final Map<Long, ExecutionToken> tokens = new LinkedHashMap<>();
    final Map<Long, WorkflowTask> tasks = new LinkedHashMap<>();
    final Map<Long, TaskHistory> histories = new LinkedHashMap<>();
    final Map<Long, CcRecord> ccRecords = new LinkedHashMap<>();

    public InMemoryWorkflowStore(int maxEntries) {
        this.maxEntries = Math.max(1, maxEntries);
        log.warn("ateng-boot-workflow 当前启用有界内存参考仓储 (maxEntries={})，仅建议用于单元测试与轻量嵌入式演示，生产环境请接入持久化仓储",
                this.maxEntries);
    }

    /**
     * 在显式互斥锁保护下执行读/写操作
     *
     * @param supplier 操作闭包
     * @param <T>      返回值类型
     * @return 执行结果
     */
    public <T> T inLock(Supplier<T> supplier) {
        lock.lock();
        try {
            return supplier.get();
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    /**
     * 生成全局雪花主键
     *
     * @param current 当前主键值
     * @return 原主键或新生成主键
     */
    public Long ensureId(Long current) {
        return current != null ? current : IdUtil.getSnowflakeNextId();
    }

    /**
     * 向有界 LinkedHashMap 写入克隆对象，满容时淘汰最老记录
     *
     * @param target 目标存储映射
     * @param id     主键
     * @param value  待保存对象
     * @param <T>    对象类型
     * @return 写入副本
     */
    public <T> T putBounded(Map<Long, T> target, Long id, T value) {
        if (!target.containsKey(id) && target.size() >= maxEntries) {
            Iterator<Long> it = target.keySet().iterator();
            if (it.hasNext()) {
                it.next();
                it.remove();
            }
        }
        T stored = JsonUtil.deepClone(value);
        target.put(id, stored);
        return JsonUtil.deepClone(stored);
    }

    /**
     * 规范化空租户标识并比对相等性
     *
     * @param tenantId 期望租户
     * @param actual   记录租户
     * @return true 表示归属一致
     */
    public static boolean sameTenant(String tenantId, String actual) {
        String expected = tenantId == null ? "" : tenantId;
        String current = actual == null ? "" : actual;
        return Objects.equals(expected, current);
    }

    /**
     * 捕获单个流程实例关联全部运行态记录的深拷贝快照（用于内存态原子回滚）
     *
     * @param instanceId 流程实例 ID
     * @return 实例级快照对象
     */
    public InstanceSnapshot captureInstance(Long instanceId) {
        if (instanceId == null) {
            return InstanceSnapshot.EMPTY;
        }
        return inLock(() -> {
            ProcessInstance inst = instances.get(instanceId);
            return new InstanceSnapshot(
                    inst != null ? JsonUtil.deepClone(inst) : null,
                    copyByInstance(tokens, instanceId, ExecutionToken::getInstanceId),
                    copyByInstance(tasks, instanceId, WorkflowTask::getInstanceId),
                    copyByInstance(histories, instanceId, TaskHistory::getInstanceId),
                    copyByInstance(ccRecords, instanceId, CcRecord::getInstanceId)
            );
        });
    }

    /**
     * 将单个流程实例关联的运行态记录恢复至指定快照，不影响其他并发实例
     *
     * @param instanceId 流程实例 ID
     * @param snapshot   先前回滚前捕获的快照
     */
    public void restoreInstance(Long instanceId, InstanceSnapshot snapshot) {
        if (instanceId == null || snapshot == null || snapshot == InstanceSnapshot.EMPTY) {
            return;
        }
        inLock(() -> {
            if (snapshot.instance == null) {
                instances.remove(instanceId);
            } else {
                instances.put(instanceId, JsonUtil.deepClone(snapshot.instance));
            }
            restoreByInstance(tokens, snapshot.tokens, instanceId, ExecutionToken::getInstanceId);
            restoreByInstance(tasks, snapshot.tasks, instanceId, WorkflowTask::getInstanceId);
            restoreByInstance(histories, snapshot.histories, instanceId, TaskHistory::getInstanceId);
            restoreByInstance(ccRecords, snapshot.ccRecords, instanceId, CcRecord::getInstanceId);
            return null;
        });
    }

    private <V> Map<Long, V> copyByInstance(Map<Long, V> source,
                                            Long instanceId,
                                            Function<V, Long> extractor) {
        Map<Long, V> copy = new LinkedHashMap<>();
        for (Map.Entry<Long, V> entry : source.entrySet()) {
            if (Objects.equals(instanceId, extractor.apply(entry.getValue()))) {
                copy.put(entry.getKey(), JsonUtil.deepClone(entry.getValue()));
            }
        }
        return copy;
    }

    private <V> void restoreByInstance(Map<Long, V> target,
                                       Map<Long, V> snapshot,
                                       Long instanceId,
                                       Function<V, Long> extractor) {
        target.entrySet().removeIf(entry -> Objects.equals(instanceId, extractor.apply(entry.getValue())));
        for (Map.Entry<Long, V> entry : snapshot.entrySet()) {
            target.put(entry.getKey(), JsonUtil.deepClone(entry.getValue()));
        }
    }

    /**
     * 对已过滤并排好序的列表执行标准 PageResult 内存分页切片
     *
     * @param ordered 已过滤且排序的集合
     * @param query   分页条件
     * @param <T>     元素类型
     * @return 标准 PageResult
     */
    public static <T> PageResult<T> paginate(List<T> ordered, PageQuery query) {
        long current = query != null ? query.safeCurrent() : 1L;
        long size = query != null ? query.safeSize() : 10L;
        long total = ordered.size();
        long offsetLong = (current - 1L) * size;
        if (offsetLong >= total) {
            return PageResult.of(Collections.emptyList(), total, current, size);
        }
        int from = (int) offsetLong;
        int to = (int) Math.min(total, offsetLong + size);
        return PageResult.of(ordered.subList(from, to), total, current, size);
    }

    /**
     * 单实例不可变内存快照容器
     */
    public static final class InstanceSnapshot {

        private static final InstanceSnapshot EMPTY = new InstanceSnapshot(
                null,
                Collections.emptyMap(),
                Collections.emptyMap(),
                Collections.emptyMap(),
                Collections.emptyMap());

        private final ProcessInstance instance;
        private final Map<Long, ExecutionToken> tokens;
        private final Map<Long, WorkflowTask> tasks;
        private final Map<Long, TaskHistory> histories;
        private final Map<Long, CcRecord> ccRecords;

        private InstanceSnapshot(ProcessInstance instance,
                                 Map<Long, ExecutionToken> tokens,
                                 Map<Long, WorkflowTask> tasks,
                                 Map<Long, TaskHistory> histories,
                                 Map<Long, CcRecord> ccRecords) {
            this.instance = instance;
            this.tokens = tokens;
            this.tasks = tasks;
            this.histories = histories;
            this.ccRecords = ccRecords;
        }
    }
}
