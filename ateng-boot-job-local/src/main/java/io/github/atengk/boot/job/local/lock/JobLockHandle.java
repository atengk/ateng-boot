package io.github.atengk.boot.job.local.lock;

import lombok.Getter;
import lombok.ToString;

import java.time.Instant;

/**
 * 集群互斥锁持有句柄
 * <p>
 * 封装锁标识、持有者唯一签名与租约到期时间，用于防死锁租约判定与释放时的所有权比对。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-25
 */
@Getter
@ToString
public class JobLockHandle {

    /**
     * 锁定的任务名称 / 锁资源标识
     */
    private final String lockKey;

    /**
     * 锁持有者的唯一节点与线程签名（格式：{@code nodeId@threadId:uuid}）
     */
    private final String lockOwner;

    /**
     * 锁租约绝对过期时间戳
     */
    private final Instant leaseExpireAt;

    /**
     * 锁成功获取的时间戳（用于非阻塞最小持有期计算，未获锁时为 null）
     */
    private final Instant acquiredAt;

    /**
     * 是否成功抢占并持有该锁
     */
    private final boolean acquired;

    /**
     * 是否因底层存储连接或命令执行异常导致加锁失败（用于区分“锁被他人竞争持有”与“存储故障”）
     */
    private final boolean error;

    /**
     * 底层存储异常原因（仅当 {@link #error} 为 true 时非空）
     */
    @Getter(lombok.AccessLevel.NONE)
    @ToString.Exclude
    private final Throwable cause;

    public JobLockHandle(String lockKey, String lockOwner, Instant leaseExpireAt, boolean acquired) {
        this(lockKey, lockOwner, leaseExpireAt, acquired, acquired ? Instant.now() : null, false, null);
    }

    public JobLockHandle(String lockKey, String lockOwner, Instant leaseExpireAt, boolean acquired, Instant acquiredAt) {
        this(lockKey, lockOwner, leaseExpireAt, acquired, acquiredAt, false, null);
    }

    private JobLockHandle(String lockKey, String lockOwner, Instant leaseExpireAt, boolean acquired,
                          Instant acquiredAt, boolean error, Throwable cause) {
        this.lockKey = lockKey;
        this.lockOwner = lockOwner;
        this.leaseExpireAt = leaseExpireAt;
        this.acquired = acquired;
        this.acquiredAt = acquiredAt;
        this.error = error;
        this.cause = cause;
    }

    /**
     * 构建加锁成功的锁句柄
     *
     * @param lockKey       锁标识
     * @param lockOwner     持有者签名
     * @param leaseExpireAt 租约到期时间
     * @return 成功句柄
     */
    public static JobLockHandle success(String lockKey, String lockOwner, Instant leaseExpireAt) {
        return new JobLockHandle(lockKey, lockOwner, leaseExpireAt, true, Instant.now());
    }

    /**
     * 构建加锁成功的锁句柄（指定精确获锁时间戳）
     *
     * @param lockKey       锁标识
     * @param lockOwner     持有者签名
     * @param leaseExpireAt 租约到期时间
     * @param acquiredAt    获锁时间戳
     * @return 成功句柄
     */
    public static JobLockHandle success(String lockKey, String lockOwner, Instant leaseExpireAt, Instant acquiredAt) {
        return new JobLockHandle(lockKey, lockOwner, leaseExpireAt, true, acquiredAt != null ? acquiredAt : Instant.now(), false, null);
    }

    /**
     * 构建加锁失败的锁句柄（正常锁竞争未获锁）
     *
     * @param lockKey 锁标识
     * @return 失败句柄
     */
    public static JobLockHandle failed(String lockKey) {
        return new JobLockHandle(lockKey, null, null, false, null, false, null);
    }

    /**
     * 构建底层锁存储异常错误态句柄
     *
     * @param lockKey 锁标识
     * @param cause   存储异常原因
     * @return 错误态句柄
     */
    public static JobLockHandle error(String lockKey, Throwable cause) {
        return new JobLockHandle(lockKey, null, null, false, null, true, cause);
    }

    /**
     * 判断当前锁句柄是否处于底层存储异常错误态
     *
     * @return true 表示发生存储连接或执行异常
     */
    public boolean isError() {
        return error;
    }

    /**
     * 获取底层锁存储异常原因（无异常时返回 null）
     *
     * @return 异常对象或 null
     */
    public Throwable getError() {
        return cause;
    }

    /**
     * 判断当前锁句柄是否已成功持有锁
     *
     * @return true 表示成功获取
     */
    public boolean isAcquired() {
        return acquired;
    }

    /**
     * 判断当前锁租约是否已超时过期
     *
     * @return true 表示租约已失效
     */
    public boolean isExpired() {
        return leaseExpireAt != null && Instant.now().isAfter(leaseExpireAt);
    }
}
