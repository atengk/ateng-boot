package io.github.atengk.boot.realtime.auth;

import cn.dev33.satoken.SaManager;
import cn.dev33.satoken.stp.StpLogic;
import cn.dev33.satoken.stp.StpUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 多账号 StpLogic 动态解析器单元测试
 *
 * @author Ateng
 * @since 2026-12-02
 */
@DisplayName("RealtimeStpLogicResolver 多账号解析器测试")
class RealtimeStpLogicResolverTest {

    private final List<String> registeredTypes = new ArrayList<>();

    @AfterEach
    void tearDown() {
        if (SaManager.stpLogicMap != null) {
            for (String type : registeredTypes) {
                SaManager.stpLogicMap.remove(type);
            }
        }
        registeredTypes.clear();
    }

    @Test
    @DisplayName("空或默认 login 类型回退 StpUtil.getStpLogic()")
    void testDefaultLoginTypeFallback() {
        DefaultRealtimeStpLogicResolver resolver = new DefaultRealtimeStpLogicResolver();
        assertThat(resolver.resolve(null)).isSameAs(StpUtil.getStpLogic());
        assertThat(resolver.resolve("")).isSameAs(StpUtil.getStpLogic());
        assertThat(resolver.resolve("   ")).isSameAs(StpUtil.getStpLogic());
        assertThat(resolver.resolve("login")).isSameAs(StpUtil.getStpLogic());
    }

    @Test
    @DisplayName("解析优先级：Spring 容器 StpLogic Bean 优先于 SaManager 与 LoginHelper")
    void testSpringBeanPrecedence() {
        String customType = "test-bean-admin";
        registeredTypes.add(customType);
        StpLogic beanLogic = new StpLogic(customType) {
            @Override
            public String splicingKeyTokenName() {
                return "X-Bean-Admin-Token";
            }
        };
        // 模拟不同步至 SaManager 之前仅存于 Spring 容器场景
        if (SaManager.stpLogicMap != null) {
            SaManager.stpLogicMap.remove(customType);
        }

        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("adminStpLogic", beanLogic);

        DefaultRealtimeStpLogicResolver resolver = new DefaultRealtimeStpLogicResolver(
                beanFactory.getBeanProvider(StpLogic.class), false);

        StpLogic resolved = resolver.resolve(customType);
        assertThat(resolved).isSameAs(beanLogic);
        assertThat(resolved.getTokenName()).isEqualTo("X-Bean-Admin-Token");
    }

    @Test
    @DisplayName("从 SaManager 已注册 StpLogic 实例解析自定义 loginType")
    void testSaManagerLookup() {
        String customType = "test-samanager-vip";
        registeredTypes.add(customType);
        StpLogic registeredLogic = new StpLogic(customType) {
            @Override
            public String splicingKeyTokenName() {
                return "X-Vip-Token";
            }
        };
        SaManager.putStpLogic(registeredLogic);

        DefaultRealtimeStpLogicResolver resolver = new DefaultRealtimeStpLogicResolver(null, false);
        StpLogic resolved = resolver.resolve(customType);
        assertThat(resolved).isSameAs(registeredLogic);
        assertThat(resolved.getTokenName()).isEqualTo("X-Vip-Token");
    }

    @Test
    @DisplayName("纯 sa-token-core（无 ateng-boot-satoken）下未注册 loginType 返回 null 且不污染 SaManager")
    void testPureSaTokenCoreUnregisteredReturnsNullWithoutPollutingSaManager() {
        String unregisteredType = "test-unregistered-pure";
        registeredTypes.add(unregisteredType);
        if (SaManager.stpLogicMap != null) {
            SaManager.stpLogicMap.remove(unregisteredType);
        }

        DefaultRealtimeStpLogicResolver resolver = new DefaultRealtimeStpLogicResolver(null, false);
        StpLogic resolved = resolver.resolve(unregisteredType);

        assertThat(resolved).isNull();
        if (SaManager.stpLogicMap != null) {
            assertThat(SaManager.stpLogicMap).doesNotContainKey(unregisteredType);
        }
    }

    @Test
    @DisplayName("存在 ateng-boot-satoken 时通过 LoginHelper 懒加载解析自定义 loginType")
    void testAtengSaTokenFallbackViaLoginHelper() {
        String lazyType = "test-lazy-member";
        registeredTypes.add(lazyType);
        if (SaManager.stpLogicMap != null) {
            SaManager.stpLogicMap.remove(lazyType);
        }

        DefaultRealtimeStpLogicResolver resolver = new DefaultRealtimeStpLogicResolver(null, true);
        StpLogic resolved = resolver.resolve(lazyType);

        assertThat(resolved).isNotNull();
        assertThat(resolved.getLoginType()).isEqualTo(lazyType);
    }
}
