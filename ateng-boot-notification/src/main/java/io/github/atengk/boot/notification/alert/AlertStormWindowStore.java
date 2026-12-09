package io.github.atengk.boot.notification.alert;

import java.time.Duration;

/**
 * 防告警风暴分布式窗口协同存储 SPI
 * <p>
 * 负责在多实例集群部署下协调同一异常指纹的首发 Leader 竞选与窗口期抑制计数累加，
 * 通过与 {@link AlertStormSuppressor} 的接口解耦保证无 Redis 依赖时零 ClassNotFound 风险。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-10
 */
public interface AlertStormWindowStore {

    /**
     * 原子竞选当前指纹的抑制窗口 Leader，若窗口已存在则原子累加抑制计数
     *
     * @param fingerprint    异常指纹标识
     * @param windowId       本次尝试创建的窗口唯一标识
     * @param windowDuration 抑制窗口时长
     * @return true 若成功抢占为首发 Leader 窗口；false 若命中活跃窗口并已累加抑制计数
     */
    boolean tryAcquireOrIncrement(String fingerprint, String windowId, Duration windowDuration);

    /**
     * 原子读取并清理指定窗口标识累计的静默抑制次数
     *
     * @param fingerprint 异常指纹标识
     * @param windowId    窗口唯一标识
     * @return 窗口期内拦截的重复次数（不含首发 1 次）
     */
    int drainWindowCount(String fingerprint, String windowId);

    /**
     * 主动释放指定指纹对应的本地持有窗口状态（用于调度失败回滚或重置清理）
     *
     * @param fingerprint 异常指纹标识
     * @param windowId    窗口唯一标识
     */
    void releaseWindow(String fingerprint, String windowId);
}
