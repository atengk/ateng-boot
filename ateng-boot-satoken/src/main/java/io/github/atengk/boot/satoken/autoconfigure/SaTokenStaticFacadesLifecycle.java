package io.github.atengk.boot.satoken.autoconfigure;

import cn.dev33.satoken.fun.strategy.SaFirewallCheckFailHandleFunction;
import cn.dev33.satoken.listener.SaTokenEventCenter;
import cn.dev33.satoken.listener.SaTokenListener;
import cn.dev33.satoken.strategy.SaFirewallStrategy;
import cn.dev33.satoken.strategy.hooks.SaFirewallCheckHookForBlackPath;
import cn.dev33.satoken.strategy.hooks.SaFirewallCheckHookForHost;
import cn.dev33.satoken.strategy.hooks.SaFirewallCheckHookForHttpMethod;
import cn.dev33.satoken.strategy.hooks.SaFirewallCheckHookForPathBannedCharacter;
import cn.dev33.satoken.strategy.hooks.SaFirewallCheckHookForWhitePath;
import io.github.atengk.boot.core.context.AsyncContext;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.spi.CurrentTenantProvider;
import io.github.atengk.boot.core.spi.CurrentUserProvider;
import io.github.atengk.boot.satoken.context.SaTokenAsyncContextSnapshotProvider;
import io.github.atengk.boot.satoken.event.SaTokenEventPublisher;
import io.github.atengk.boot.satoken.metrics.SaTokenMetricsRecorder;
import io.github.atengk.boot.satoken.strategy.SaTokenAnnotationAutoRouteRegistrar;
import io.github.atengk.boot.satoken.util.LoginHelper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;

import java.util.ArrayList;
import java.util.List;

/**
 * Sa-Token 全局静态门面与进程级注册表对称生命周期守护器
 * <p>
 * 解决 Spring 容器关闭、热重载或多测试上下文并行缓存场景下 Sa-Token 静态全局状态残留泄漏问题：
 * <ul>
 *     <li>从 {@link SaTokenEventCenter} 精确摘除本上下文注册的 {@code SaTokenEventPublisher}，彻底根治重复触发登录/注销事件；</li>
 *     <li>从 {@link AsyncContext} 摘除 {@link SaTokenAsyncContextSnapshotProvider}；</li>
 *     <li>仅在当前挂载仍归属本上下文实例时，对称清空 {@link UserContextHolder} / {@link TenantContextHolder} SPI；</li>
 *     <li>复位 {@link LoginHelper} 静态配置、{@link SaTokenAnnotationAutoRouteRegistrar} 托管策略、{@link SaFirewallStrategy} 快照与 {@link SaTokenMetricsRecorder.Holder}。</li>
 * </ul>
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
@Slf4j
public class SaTokenStaticFacadesLifecycle implements DisposableBean {

    private volatile SaTokenListener managedEventListener;
    private volatile SaTokenAsyncContextSnapshotProvider asyncSnapshotProvider;
    private volatile CurrentUserProvider managedUserProvider;
    private volatile CurrentTenantProvider managedTenantProvider;
    private volatile SaTokenMetricsRecorder managedMetricsRecorder;
    private volatile SaFirewallCheckFailHandleFunction managedFirewallFailHandle;
    private volatile FirewallStateSnapshot originalFirewallState;

    public void registerEventListener(SaTokenListener listener) {
        this.managedEventListener = listener;
    }

    /**
     * 清理静态 {@link SaTokenEventCenter} 中来自历史缓存上下文的过期 {@link SaTokenEventPublisher} 实例，
     * 保留当前上下文唯一实例、官方日志监听器及所有业务自定义 {@link SaTokenListener}，
     * 根治多测试上下文并行缓存或热重载场景下的事件 N 倍重复触发与重复集群广播。
     */
    public void deduplicateManagedEventListener() {
        SaTokenListener current = this.managedEventListener;
        if (current == null) {
            return;
        }
        try {
            List<SaTokenListener> snapshot = new ArrayList<>(SaTokenEventCenter.getListenerList());
            boolean seenCurrent = false;
            for (SaTokenListener item : snapshot) {
                if (item instanceof SaTokenEventPublisher) {
                    if (item == current && !seenCurrent) {
                        seenCurrent = true;
                    } else {
                        SaTokenEventCenter.removeListener(item);
                    }
                }
            }
        } catch (Exception ex) {
            log.debug("去重 SaTokenEventCenter 托管事件监听器异常（已忽略）: {}", ex.getMessage());
        }
    }

    public void registerAsyncSnapshotProvider(SaTokenAsyncContextSnapshotProvider provider) {
        if (provider != null) {
            this.asyncSnapshotProvider = provider;
            AsyncContext.registerSnapshotProvider(provider);
        }
    }

    public void registerContextProviders(CurrentUserProvider userProvider, CurrentTenantProvider tenantProvider) {
        this.managedUserProvider = userProvider;
        this.managedTenantProvider = tenantProvider;
        if (userProvider != null) {
            UserContextHolder.setUserProvider(userProvider);
        }
        if (tenantProvider != null) {
            TenantContextHolder.setTenantProvider(tenantProvider);
        }
    }

    public void registerMetricsRecorder(SaTokenMetricsRecorder recorder) {
        this.managedMetricsRecorder = recorder;
        if (recorder != null) {
            SaTokenMetricsRecorder.Holder.set(recorder);
        }
    }

    public void recordFirewallSnapshot(FirewallStateSnapshot snapshot, SaFirewallCheckFailHandleFunction managedFailHandle) {
        this.originalFirewallState = snapshot;
        this.managedFirewallFailHandle = managedFailHandle;
    }

    @Override
    public void destroy() {
        // 1. 精确摘除本上下文绑定的 SaTokenListener，根治多测试上下文缓存引发的事件 N 倍重复触发
        if (managedEventListener != null) {
            try {
                SaTokenEventCenter.removeListener(managedEventListener);
            } catch (Exception ex) {
                log.debug("摘除 SaTokenEventCenter 监听器异常（已忽略）: {}", ex.getMessage());
            }
        }

        // 2. 摘除 Core 异步上下文扩展提供者
        if (asyncSnapshotProvider != null) {
            try {
                AsyncContext.unregisterSnapshotProvider(asyncSnapshotProvider);
            } catch (Exception ex) {
                log.debug("摘除 SaTokenAsyncContextSnapshotProvider 异常（已忽略）: {}", ex.getMessage());
            }
        }

        // 3. 仅当 Core 静态 SPI 仍指向本上下文实例时复位，防止多上下文切换时误清其他存活上下文
        if (managedUserProvider != null && UserContextHolder.getUserProvider() == managedUserProvider) {
            UserContextHolder.setUserProvider(null);
        }
        if (managedTenantProvider != null && TenantContextHolder.getTenantProvider() == managedTenantProvider) {
            TenantContextHolder.setTenantProvider(null);
        }

        // 4. 复位静态指标桥接
        if (managedMetricsRecorder != null && SaTokenMetricsRecorder.Holder.get() == managedMetricsRecorder) {
            SaTokenMetricsRecorder.Holder.reset();
        }

        // 5. 复位 LoginHelper 与注解路由/元注解增强策略
        LoginHelper.resetPrimaryLoginType();
        LoginHelper.resetSuperAdminConfig();
        LoginHelper.resetOnlineSessionConfig();
        SaTokenAnnotationAutoRouteRegistrar.restoreDefaultsIfManaged();
        SaTokenAnnotationAutoRouteRegistrar.restoreAnnotationStrategyDefaultsIfManaged();

        // 6. 若防火墙钩子仍处于本实例托管态，对称还原启动前快照
        if (originalFirewallState != null && SaFirewallStrategy.instance.checkFailHandle == managedFirewallFailHandle) {
            originalFirewallState.restore();
        }
    }

    /**
     * 安全防火墙启动前原始状态快照
     */
    public record FirewallStateSnapshot(
            SaFirewallCheckFailHandleFunction checkFailHandle,
            boolean checkMethod,
            List<String> allowMethods,
            boolean checkHost,
            List<String> allowHosts,
            List<String> whitePaths,
            List<String> blackPaths,
            boolean bannedPercentage
    ) {
        public static FirewallStateSnapshot capture() {
            return new FirewallStateSnapshot(
                    SaFirewallStrategy.instance.checkFailHandle,
                    SaFirewallCheckHookForHttpMethod.instance.isCheckMethod,
                    new ArrayList<>(SaFirewallCheckHookForHttpMethod.instance.allowMethods),
                    SaFirewallCheckHookForHost.instance.isCheckHost,
                    new ArrayList<>(SaFirewallCheckHookForHost.instance.allowHosts),
                    new ArrayList<>(SaFirewallCheckHookForWhitePath.instance.whitePaths),
                    new ArrayList<>(SaFirewallCheckHookForBlackPath.instance.blackPaths),
                    SaFirewallCheckHookForPathBannedCharacter.instance.bannedPercentage
            );
        }

        public void restore() {
            SaFirewallStrategy.instance.checkFailHandle = checkFailHandle;
            SaFirewallCheckHookForHttpMethod.instance.isCheckMethod = checkMethod;
            SaFirewallCheckHookForHttpMethod.instance.allowMethods = new ArrayList<>(allowMethods);
            SaFirewallCheckHookForHost.instance.isCheckHost = checkHost;
            SaFirewallCheckHookForHost.instance.allowHosts = new ArrayList<>(allowHosts);
            SaFirewallCheckHookForWhitePath.instance.whitePaths = new ArrayList<>(whitePaths);
            SaFirewallCheckHookForBlackPath.instance.blackPaths = new ArrayList<>(blackPaths);
            SaFirewallCheckHookForPathBannedCharacter.instance.bannedPercentage = bannedPercentage;
        }
    }
}
