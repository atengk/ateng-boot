package io.github.atengk.boot.realtime.auth;

import cn.dev33.satoken.SaManager;
import cn.dev33.satoken.stp.StpLogic;
import cn.dev33.satoken.stp.StpUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;

/**
 * 默认多账号体系 {@link StpLogic} 动态解析器
 * <p>
 * 按以下优先顺序动态定位目标 {@link StpLogic}：
 * <ol>
 *     <li>Spring 容器中 {@code loginType} 匹配的自定义 {@link StpLogic} Bean；</li>
 *     <li>默认主体系（为空或 {@code "login"}）直接返回 {@link StpUtil#getStpLogic()}；</li>
 *     <li>{@code SaManager.getStpLogic(loginType, false)} 已注册实例；</li>
 *     <li>若类路径存在 {@code ateng-boot-satoken}，委托 {@code LoginHelper.getStpLogic(loginType)} 懒加载解析；</li>
 *     <li>纯 {@code sa-token-core} 下未注册时打印 {@code WARN} 并返回 {@code null}（绝不私自实例化污染 {@code SaManager}）。</li>
 * </ol>
 * </p>
 *
 * @author Ateng
 * @since 2026-12-02
 */
@Slf4j
public class DefaultRealtimeStpLogicResolver implements RealtimeStpLogicResolver {

    private final ObjectProvider<StpLogic> stpLogicBeans;
    private final boolean atengSaTokenAvailable;

    public DefaultRealtimeStpLogicResolver() {
        this(null, AtengSaTokenSupport.isAvailable());
    }

    public DefaultRealtimeStpLogicResolver(ObjectProvider<StpLogic> stpLogicBeans) {
        this(stpLogicBeans, AtengSaTokenSupport.isAvailable());
    }

    DefaultRealtimeStpLogicResolver(ObjectProvider<StpLogic> stpLogicBeans, boolean atengSaTokenAvailable) {
        this.stpLogicBeans = stpLogicBeans;
        this.atengSaTokenAvailable = atengSaTokenAvailable;
    }

    @Override
    public StpLogic resolve(String loginType) {
        String targetType = (loginType == null || loginType.isBlank()) ? StpUtil.TYPE : loginType.trim();

        StpLogic beanLogic = findInSpringBeans(targetType);
        if (beanLogic != null) {
            return beanLogic;
        }

        if (StpUtil.TYPE.equals(targetType)) {
            return StpUtil.getStpLogic();
        }

        StpLogic registeredLogic = findInSaManager(targetType);
        if (registeredLogic != null) {
            return registeredLogic;
        }

        if (atengSaTokenAvailable) {
            return AtengSaTokenSupport.getStpLogic(targetType);
        }

        log.warn("[Realtime] 未找到 loginType={} 对应的 Sa-Token StpLogic 实例，握手鉴权将被拒绝", targetType);
        return null;
    }

    boolean hasRegisteredBean(String loginType) {
        return findInSpringBeans(loginType) != null;
    }

    private StpLogic findInSpringBeans(String targetType) {
        if (stpLogicBeans == null) {
            return null;
        }
        try {
            for (StpLogic logic : stpLogicBeans.orderedStream().toList()) {
                if (logic != null && targetType.equals(logic.getLoginType())) {
                    return logic;
                }
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError err) {
                throw err;
            }
            log.debug("[Realtime] 遍历容器 StpLogic Bean 异常: {}", t.getMessage());
        }
        return null;
    }

    private StpLogic findInSaManager(String targetType) {
        try {
            return SaManager.getStpLogic(targetType, false);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError err) {
                throw err;
            }
            return SaManager.stpLogicMap != null ? SaManager.stpLogicMap.get(targetType) : null;
        }
    }
}
