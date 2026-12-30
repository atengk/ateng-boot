package io.github.atengk.boot.wechat.mp.metrics;

import java.time.Duration;

/**
 * 微信小程序协议低基数指标记录 SPI（零 Micrometer 依赖抽象）
 *
 * @author Ateng
 * @since 2026-12-24
 */
public interface WechatMpMetricsRecorder {

    WechatMpMetricsRecorder NOOP = new WechatMpMetricsRecorder() {
        @Override
        public void recordOperation(String operation, String outcome, String appSource, Duration duration) {
        }

        @Override
        public void recordConfigCache(String outcome, String appSource) {
        }
    };

    /**
     * 记录一次微信小程序协议或令牌操作结果与耗时
     *
     * @param operation 操作名（低基数固定值，如 code2Session、getPhoneNumber）
     * @param outcome   结果枚举值（success / rate_limited / failure）
     * @param appSource 应用配置来源（static / dynamic）
     * @param duration  调用耗时
     */
    void recordOperation(String operation, String outcome, String appSource, Duration duration);

    /**
     * 记录一次多应用配置缓存查询结果
     *
     * @param outcome   命中结果（hit / miss / negative_hit / evict）
     * @param appSource 应用配置来源（static / dynamic）
     */
    void recordConfigCache(String outcome, String appSource);

    /**
     * 返回零开销空操作实现
     *
     * @return NOOP 记录器
     */
    static WechatMpMetricsRecorder noop() {
        return NOOP;
    }
}
