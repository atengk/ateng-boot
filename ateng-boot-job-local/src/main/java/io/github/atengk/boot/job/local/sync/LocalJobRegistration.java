package io.github.atengk.boot.job.local.sync;

import io.github.atengk.boot.job.local.handler.JobHandler;
import io.github.atengk.boot.job.local.model.JobDefinition;
import lombok.Getter;
import org.springframework.util.Assert;

/**
 * 动态任务重建不可变注册值对象
 * <p>
 * 封装待注册或替换的 {@link JobDefinition} 与 {@link JobHandler}，供 {@link LocalJobDynamicReloadHandler}
 * 向 {@code LocalJobRegistry} 原子交付任务定义与执行器。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-07
 */
@Getter
public final class LocalJobRegistration {

    /**
     * 任务元数据定义
     */
    private final JobDefinition definition;

    /**
     * 任务执行处理器
     */
    private final JobHandler handler;

    private LocalJobRegistration(JobDefinition definition, JobHandler handler) {
        Assert.notNull(definition, "JobDefinition must not be null");
        Assert.hasText(definition.getJobName(), "jobName must not be empty");
        Assert.notNull(handler, "JobHandler must not be null");
        this.definition = definition;
        this.handler = handler;
    }

    /**
     * 构建动态任务注册值对象
     *
     * @param definition 任务定义
     * @param handler    任务执行器
     * @return 不可变注册载体
     */
    public static LocalJobRegistration of(JobDefinition definition, JobHandler handler) {
        return new LocalJobRegistration(definition, handler);
    }
}
