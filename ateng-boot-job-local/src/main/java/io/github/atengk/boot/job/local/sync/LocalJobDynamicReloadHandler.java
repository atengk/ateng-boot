package io.github.atengk.boot.job.local.sync;

import java.util.Optional;

/**
 * 动态任务按需重建回调 SPI
 * <p>
 * 响应显式 {@code LocalJobTemplate.reload(jobName)} 触发或跨节点 {@code RELOAD} 广播，
 * 由应用层从数据库、配置中心或脚本引擎重新装配目标任务的 {@link LocalJobRegistration}。
 * 返回 {@link Optional#empty()} 时，调度引擎将在任务级互斥锁内安全注销移除该任务。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-07
 */
@FunctionalInterface
public interface LocalJobDynamicReloadHandler {

    /**
     * 按任务名称重建动态受管任务定义与处理器
     *
     * @param jobName 任务唯一标识名称
     * @return 任务注册载体；若任务已下线或不存在则返回 {@link Optional#empty()}
     */
    Optional<LocalJobRegistration> reload(String jobName);
}
