package io.github.atengk.boot.satoken.context;

import io.github.atengk.boot.core.context.AsyncContextSnapshotProvider;
import io.github.atengk.boot.satoken.util.LoginHelper;

/**
 * Sa-Token 异步上下文快照扩展提供者
 * <p>
 * 对接 {@code ateng-boot-core} 的 {@link AsyncContextSnapshotProvider} SPI，在受管线程池执行异步任务时
 * 无缝透传并对称还原两个 Sa-Token 扩展线程上下文维度：
 * <ul>
 *     <li>{@link SaTokenRouteContextHolder}：多账号路由命中的 {@code loginType}，确保异步链路中多账号体系感知一致；</li>
 *     <li>{@link LoginHelper} 瞬态 {@code RunAs} 身份模拟快照：确保异步子任务保留 {@code targetUserId} 与 {@code originalUserId} 双维审计身份。</li>
 * </ul>
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
public class SaTokenAsyncContextSnapshotProvider implements AsyncContextSnapshotProvider {

    @Override
    public Object capture() {
        String routeLoginType = SaTokenRouteContextHolder.get();
        Object runAsSnapshot = LoginHelper.captureRunAsSnapshot();
        if (routeLoginType == null && runAsSnapshot == null) {
            return null;
        }
        return new SaTokenAsyncSnapshot(routeLoginType, runAsSnapshot);
    }

    @Override
    public void apply(Object snapshot) {
        if (snapshot instanceof SaTokenAsyncSnapshot captured) {
            if (captured.routeLoginType() != null) {
                SaTokenRouteContextHolder.set(captured.routeLoginType());
            } else {
                SaTokenRouteContextHolder.clear();
            }
            LoginHelper.applyRunAsSnapshot(captured.runAsSnapshot());
        } else {
            SaTokenRouteContextHolder.clear();
            LoginHelper.applyRunAsSnapshot(null);
        }
    }

    @Override
    public void restore(Object previous) {
        if (previous instanceof SaTokenAsyncSnapshot prev) {
            if (prev.routeLoginType() != null) {
                SaTokenRouteContextHolder.set(prev.routeLoginType());
            } else {
                SaTokenRouteContextHolder.clear();
            }
            LoginHelper.restoreRunAsSnapshot(prev.runAsSnapshot());
        } else {
            SaTokenRouteContextHolder.clear();
            LoginHelper.restoreRunAsSnapshot(null);
        }
    }

    private record SaTokenAsyncSnapshot(String routeLoginType, Object runAsSnapshot) {
    }
}
