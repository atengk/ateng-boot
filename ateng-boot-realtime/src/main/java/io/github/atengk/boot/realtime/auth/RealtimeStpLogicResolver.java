package io.github.atengk.boot.realtime.auth;

import cn.dev33.satoken.stp.StpLogic;

/**
 * 实时通信多账号体系 {@link StpLogic} 动态解析 SPI 扩展点
 * <p>
 * 根据配置或目标 {@code loginType} 动态定位对应的 Sa-Token {@link StpLogic} 鉴权实例，
 * 支撑独立 {@code StpLogic} Bean、{@code SaManager} 注册实例及多账号体系扩展解析。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-02
 */
@FunctionalInterface
public interface RealtimeStpLogicResolver {

    /**
     * 解析指定账号体系对应的 {@link StpLogic} 实例
     *
     * @param loginType 账号体系标识（为空或 {@code "login"} 时解析默认主体系）
     * @return 匹配的 {@link StpLogic} 实例，未找到时返回 {@code null}
     */
    StpLogic resolve(String loginType);
}
