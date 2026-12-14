package io.github.atengk.boot.auditdiff.spi;

import io.github.atengk.boot.core.context.UserContextHolder;

/**
 * 模块自治当前操作人解析 SPI 契约
 * 默认桥接 Core {@link UserContextHolder} 提取操作人 ID 与身份模拟态信息，不侵入核心底座既有接口；
 * 宿主应用可按需提供实现以补齐 {@link #getOperatorUserName()}
 *
 * @author Ateng
 * @since 2026-12-14
 */
@FunctionalInterface
public interface AuditDiffOperatorProvider {

    /**
     * 获取当前操作人姓名或登录账号
     *
     * @return 操作人姓名或账号，未接入或未登录可返回 null
     */
    String getOperatorUserName();

    /**
     * 获取当前操作人唯一标识（默认委托 Core {@link UserContextHolder#getUserId()}）
     *
     * @return 操作人唯一标识
     */
    default String getOperatorUserId() {
        return UserContextHolder.getUserId();
    }

    /**
     * 获取身份模拟态下的真实原始操作人唯一标识（默认委托 Core {@link UserContextHolder#getOriginalUserId()}）
     *
     * @return 原始操作人标识，非模拟态返回 null
     */
    default String getOriginalUserId() {
        return UserContextHolder.getOriginalUserId();
    }

    /**
     * 判断当前是否处于身份模拟态（默认委托 Core {@link UserContextHolder#isRunAs()}）
     *
     * @return true 表示处于身份模拟态
     */
    default boolean isRunAs() {
        return UserContextHolder.isRunAs();
    }
}
