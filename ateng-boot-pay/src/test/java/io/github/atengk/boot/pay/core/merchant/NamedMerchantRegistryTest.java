package io.github.atengk.boot.pay.core.merchant;

import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.pay.config.properties.*;
import io.github.atengk.boot.pay.core.context.PayContextHolder;
import io.github.atengk.boot.pay.enums.PayResultCode;
import io.github.atengk.boot.pay.exception.PayException;
import io.github.atengk.boot.pay.spi.PayMerchantConfigProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 命名多商户与多应用注册表单元测试
 *
 * @author Ateng
 * @since 2026-10-23
 */
class NamedMerchantRegistryTest {

    private PayProperties payProperties;
    private NamedMerchantRegistry registry;

    @BeforeEach
    void setUp() {
        payProperties = new PayProperties();

        // 1. 配置微信默认商户与命名商户
        WechatPayProperties wechat = payProperties.getWechat();
        wechat.setDefaultMerchant("default");

        Map<String, WechatMerchantProperties> wechatMap = new HashMap<>();
        WechatMerchantProperties defaultMch = new WechatMerchantProperties();
        defaultMch.setMchId("1900000001");
        defaultMch.setAppId("wx_default_app");
        wechatMap.put("default", defaultMch);

        WechatMerchantProperties tenant1Mch = new WechatMerchantProperties();
        tenant1Mch.setMchId("1900000002");
        tenant1Mch.setAppId("wx_tenant1_app");
        // 服务商特约子商户属性
        tenant1Mch.setSpMchId("1900000000");
        tenant1Mch.setSubMchId("1900000002");
        wechatMap.put("tenant_1", tenant1Mch);
        wechat.setMerchants(wechatMap);

        // 2. 配置支付宝默认应用与命名应用
        AlipayPayProperties alipay = payProperties.getAlipay();
        alipay.setDefaultApp("default");

        Map<String, AlipayAppProperties> alipayMap = new HashMap<>();
        AlipayAppProperties defaultApp = new AlipayAppProperties();
        defaultApp.setAppId("2021000000000001");
        defaultApp.setPrivateKey("mock-private-key-1");
        alipayMap.put("default", defaultApp);

        AlipayAppProperties tenant1App = new AlipayAppProperties();
        tenant1App.setAppId("2021000000000002");
        tenant1App.setPrivateKey("mock-private-key-2");
        tenant1App.setAppAuthToken("auth-token-tenant-1");
        alipayMap.put("tenant_1", tenant1App);
        alipay.setApps(alipayMap);

        registry = new NamedMerchantRegistry(payProperties);
    }

    @AfterEach
    void tearDown() {
        PayContextHolder.clear();
        TenantContextHolder.clear();
    }

    @Test
    @DisplayName("微信商户三级级联解析策略测试")
    void testWechatMerchantResolutionCascade() {
        // 1. 显式参数优先解析
        WechatMerchantProperties explicit = registry.resolveWechatMerchant("tenant_1");
        assertEquals("1900000002", explicit.getMchId());
        assertEquals("1900000000", explicit.getSpMchId(), "服务商 spMchId 应正确保留");
        assertEquals("1900000002", explicit.getSubMchId(), "特约商户 subMchId 应正确保留");

        // 也可以通过 mchId 直接解析
        WechatMerchantProperties byMchId = registry.resolveWechatMerchant("1900000002");
        assertEquals("1900000002", byMchId.getMchId());

        // 2. 线程上下文覆盖解析
        PayContextHolder.setMerchantId("tenant_1");
        WechatMerchantProperties viaContext = registry.resolveWechatMerchant(null);
        assertEquals("1900000002", viaContext.getMchId());

        // 3. 租户上下文多租户级联无感回退解析
        PayContextHolder.clear();
        TenantContextHolder.setTenantId("tenant_1");
        WechatMerchantProperties viaTenant = registry.resolveWechatMerchant(null);
        assertEquals("1900000002", viaTenant.getMchId());

        // 4. 上下文未匹配时自动兜底默认商户
        TenantContextHolder.clear();
        WechatMerchantProperties viaDefault = registry.resolveWechatMerchant(null);
        assertEquals("1900000001", viaDefault.getMchId());

        // 5. 显式指定不存在的商户快速失败
        assertThrows(PayException.class, () -> registry.resolveWechatMerchant("non_existing_mch"));
    }

    @Test
    @DisplayName("支付宝应用三级级联解析与 ISV 模式属性测试")
    void testAlipayAppResolutionCascade() {
        // 1. 显式参数优先解析
        AlipayAppProperties app = registry.resolveAlipayApp("tenant_1");
        assertEquals("2021000000000002", app.getAppId());
        assertEquals("auth-token-tenant-1", app.getAppAuthToken(), "ISV 特约商户 appAuthToken 应正确存储");

        // 2. 线程上下文解析
        PayContextHolder.setAppId("tenant_1");
        AlipayAppProperties viaContext = registry.resolveAlipayApp(null);
        assertEquals("2021000000000002", viaContext.getAppId());

        // 3. 兜底默认应用
        PayContextHolder.clear();
        AlipayAppProperties viaDefault = registry.resolveAlipayApp(null);
        assertEquals("2021000000000001", viaDefault.getAppId());

        // 4. 显式指定不存在的应用快速失败
        assertThrows(PayException.class, () -> registry.resolveAlipayApp("non_existing_app"));
    }

    @Test
    @DisplayName("运行态动态注册商户与应用")
    void testDynamicRegistration() {
        assertFalse(registry.hasWechatMerchant("dynamic_mch"));
        assertNull(registry.getWechatMerchant("dynamic_mch"));

        WechatMerchantProperties dynamicMch = new WechatMerchantProperties();
        dynamicMch.setMchId("1900000099");
        dynamicMch.setAppId("wx_dynamic_app");
        registry.registerWechatMerchant("dynamic_mch", dynamicMch);

        assertTrue(registry.hasWechatMerchant("dynamic_mch"));
        assertEquals("1900000099", registry.resolveWechatMerchant("dynamic_mch").getMchId());

        // 动态注册支付宝应用
        assertFalse(registry.hasAlipayApp("dynamic_app"));
        AlipayAppProperties dynamicApp = new AlipayAppProperties();
        dynamicApp.setAppId("2021000000000099");
        registry.registerAlipayApp("dynamic_app", dynamicApp);

        assertTrue(registry.hasAlipayApp("dynamic_app"));
        assertEquals("2021000000000099", registry.resolveAlipayApp("dynamic_app").getAppId());
    }

    @Test
    @DisplayName("无默认配置且上下文未匹配时的异常防御")
    void testNoDefaultMerchantException() {
        NamedMerchantRegistry emptyRegistry = new NamedMerchantRegistry(new PayProperties());
        assertThrows(PayException.class, () -> emptyRegistry.resolveWechatMerchant(null));
        assertThrows(PayException.class, () -> emptyRegistry.resolveAlipayApp(null));
    }

    @Test
    @DisplayName("fallbackToDefault=false 严格 Fail-Closed 阻断任何默认或首个商户回退")
    void testFailClosedWhenFallbackToDefaultDisabled() {
        PayProperties strictProps = new PayProperties();
        strictProps.getRegistry().setFallbackToDefault(false);

        WechatMerchantProperties defaultMch = new WechatMerchantProperties();
        defaultMch.setMchId("1900000001");
        strictProps.getWechat().getMerchants().put("default", defaultMch);
        WechatMerchantProperties tenantA = new WechatMerchantProperties();
        tenantA.setMchId("1900000002");
        strictProps.getWechat().getMerchants().put("tenant_a", tenantA);

        AlipayAppProperties defaultApp = new AlipayAppProperties();
        defaultApp.setAppId("2021000000000001");
        strictProps.getAlipay().getApps().put("default", defaultApp);

        NamedMerchantRegistry strictRegistry = new NamedMerchantRegistry(strictProps);

        // 1. 无显式键且无上下文时禁止回退 default
        PayException wxEmptyEx = assertThrows(PayException.class, () -> strictRegistry.resolveWechatMerchant(null));
        assertEquals(PayResultCode.PAY_MERCHANT_NOT_CONFIGURED, wxEmptyEx.getResultCode());
        PayException aliEmptyEx = assertThrows(PayException.class, () -> strictRegistry.resolveAlipayApp(null));
        assertEquals(PayResultCode.PAY_MERCHANT_NOT_CONFIGURED, aliEmptyEx.getResultCode());

        // 2. 上下文指定未配置租户时禁止静默回退 default（严防串户）
        TenantContextHolder.setTenantId("tenant_missing");
        assertThrows(PayException.class, () -> strictRegistry.resolveWechatMerchant(null));
        assertThrows(PayException.class, () -> strictRegistry.resolveAlipayApp(null));

        // 3. 当未配置 default 时，动态注册非 default 商户不会自动升格为默认商户
        PayProperties strictNoDefaultProps = new PayProperties();
        strictNoDefaultProps.getRegistry().setFallbackToDefault(false);
        strictNoDefaultProps.getWechat().getMerchants().put("tenant_only", tenantA);
        NamedMerchantRegistry strictNoDefaultRegistry = new NamedMerchantRegistry(strictNoDefaultProps);
        assertNull(strictNoDefaultRegistry.getDefaultWechatMerchant());
        WechatMerchantProperties nonDefault = new WechatMerchantProperties();
        nonDefault.setMchId("1900000099");
        strictNoDefaultRegistry.registerWechatMerchant("tenant_b", nonDefault);
        assertNull(strictNoDefaultRegistry.getDefaultWechatMerchant());
        assertThrows(PayException.class, () -> strictNoDefaultRegistry.resolveWechatMerchant(null));

        // 4. 命中自身租户或显式指定 "default" 均可正常解析
        TenantContextHolder.setTenantId("tenant_a");
        assertEquals("1900000002", strictRegistry.resolveWechatMerchant(null).getMchId());
        assertEquals("1900000001", strictRegistry.resolveWechatMerchant("default").getMchId());
        assertEquals("2021000000000001", strictRegistry.resolveAlipayApp("default").getAppId());
    }

    @Test
    @DisplayName("PayMerchantConfigProvider 多源按需懒加载、has/get 联动与负缓存及异常不污染负缓存")
    void testDynamicProviderLazyLoadAndNegativeCache() {
        PayProperties props = new PayProperties();
        props.getRegistry().setFallbackToDefault(false);
        props.getRegistry().setDynamicCacheTtl(Duration.ofMinutes(10));
        props.getRegistry().setNegativeCacheTtl(Duration.ofSeconds(30));

        MutableClock clock = new MutableClock(Instant.parse("2026-12-16T10:00:00Z"));
        AtomicInteger wxLoadCount = new AtomicInteger(0);
        AtomicInteger aliLoadCount = new AtomicInteger(0);
        AtomicInteger missLoadCount = new AtomicInteger(0);
        AtomicReference<RuntimeException> failTrigger = new AtomicReference<>();

        PayMerchantConfigProvider primaryProvider = new PayMerchantConfigProvider() {
            @Override
            public Optional<WechatMerchantProperties> loadWechatMerchant(String merchantKey) {
                if ("tenant_err".equals(merchantKey) && failTrigger.get() != null) {
                    throw failTrigger.get();
                }
                if ("tenant_wx".equals(merchantKey)) {
                    wxLoadCount.incrementAndGet();
                    WechatMerchantProperties mch = new WechatMerchantProperties();
                    mch.setMchId("1900100001");
                    return Optional.of(mch);
                }
                if ("tenant_missing".equals(merchantKey)) {
                    missLoadCount.incrementAndGet();
                }
                return Optional.empty();
            }
        };
        PayMerchantConfigProvider secondaryProvider = new PayMerchantConfigProvider() {
            @Override
            public Optional<AlipayAppProperties> loadAlipayApp(String merchantKey) {
                if ("tenant_ali".equals(merchantKey)) {
                    aliLoadCount.incrementAndGet();
                    AlipayAppProperties app = new AlipayAppProperties();
                    app.setAppId("2021100000000001");
                    return Optional.of(app);
                }
                return Optional.empty();
            }
        };

        NamedMerchantRegistry dynRegistry = new NamedMerchantRegistry(
                props, List.of(primaryProvider, secondaryProvider), clock);

        // 1. has / get / resolve 均触发懒加载且命中缓存
        assertTrue(dynRegistry.hasWechatMerchant(" tenant_wx "));
        assertEquals("1900100001", dynRegistry.getWechatMerchant("tenant_wx").getMchId());
        assertEquals("1900100001", dynRegistry.resolveWechatMerchant("tenant_wx").getMchId());
        assertEquals(1, wxLoadCount.get(), "命中动态缓存后不应重复调用 Provider");

        assertEquals("2021100000000001", dynRegistry.resolveAlipayApp("tenant_ali").getAppId());
        assertEquals(1, aliLoadCount.get());

        // 2. 负缓存生效，避免未配置租户反复打穿 Provider；TTL 到期后重新探测
        assertFalse(dynRegistry.hasWechatMerchant("tenant_missing"));
        assertNull(dynRegistry.getWechatMerchant("tenant_missing"));
        assertEquals(1, missLoadCount.get(), "负缓存窗口内应拦截重复回源");

        clock.advance(Duration.ofSeconds(31));
        assertNull(dynRegistry.getWechatMerchant("tenant_missing"));
        assertEquals(2, missLoadCount.get(), "负缓存过期后应允许重新回源");

        // 3. Provider 抛异常保留原始 cause 转译且绝不污染负缓存
        failTrigger.set(new IllegalStateException("db timeout"));
        PayException loadEx = assertThrows(PayException.class, () -> dynRegistry.resolveWechatMerchant("tenant_err"));
        assertEquals(PayResultCode.PAY_MERCHANT_NOT_CONFIGURED, loadEx.getResultCode());
        assertNotNull(loadEx.getCause());
        assertEquals("db timeout", loadEx.getCause().getMessage());

        failTrigger.set(null);
        assertNull(dynRegistry.getWechatMerchant("tenant_err"), "异常未进负缓存，恢复后可立即正常回源");

        // 4. 动态 TTL 到期后重新拉取
        clock.advance(Duration.ofMinutes(11));
        assertEquals("1900100001", dynRegistry.resolveWechatMerchant("tenant_wx").getMchId());
        assertEquals(2, wxLoadCount.get(), "动态缓存 TTL 到期后应重新向 Provider 加载");
    }

    @Test
    @DisplayName("并发 Single-Flight 懒加载幂等性验证：同 key 并发仅触发一次 Provider 调用")
    void testConcurrentSingleFlightLoading() throws Exception {
        PayProperties props = new PayProperties();
        AtomicInteger calls = new AtomicInteger(0);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);

        PayMerchantConfigProvider provider = new PayMerchantConfigProvider() {
            @Override
            public Optional<WechatMerchantProperties> loadWechatMerchant(String merchantKey) {
                calls.incrementAndGet();
                entered.countDown();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                WechatMerchantProperties mch = new WechatMerchantProperties();
                mch.setMchId("1900999001");
                return Optional.of(mch);
            }
        };

        NamedMerchantRegistry dynRegistry = new NamedMerchantRegistry(props, provider);
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<WechatMerchantProperties>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> dynRegistry.resolveWechatMerchant("concurrent_tenant")));
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            release.countDown();
            for (Future<WechatMerchantProperties> future : futures) {
                assertEquals("1900999001", future.get(5, TimeUnit.SECONDS).getMchId());
            }
            assertEquals(1, calls.get(), "Single-Flight 应保证并发冷加载同键仅回源一次");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("有界 LRU 淘汰、evict/evictAll 保留静态配置与 unregister 全量移除")
    void testLruEvictionAndStaticDynamicIsolation() {
        PayProperties props = new PayProperties();
        props.getRegistry().setDynamicCacheMaxSize(2);
        props.getRegistry().setDynamicCacheTtl(Duration.ZERO);
        props.getRegistry().setNegativeCacheTtl(Duration.ZERO);

        WechatMerchantProperties staticMch = new WechatMerchantProperties();
        staticMch.setMchId("1900000010");
        props.getWechat().getMerchants().put("static_mch", staticMch);

        AtomicInteger version = new AtomicInteger(1);
        PayMerchantConfigProvider provider = new PayMerchantConfigProvider() {
            @Override
            public Optional<WechatMerchantProperties> loadWechatMerchant(String merchantKey) {
                if ("static_mch".equals(merchantKey) || "1900000010".equals(merchantKey)) {
                    return Optional.empty();
                }
                WechatMerchantProperties mch = new WechatMerchantProperties();
                mch.setMchId("dyn_" + merchantKey + "_v" + version.get());
                return Optional.of(mch);
            }

            @Override
            public Optional<AlipayAppProperties> loadAlipayApp(String merchantKey) {
                AlipayAppProperties app = new AlipayAppProperties();
                app.setAppId("ali_" + merchantKey + "_v" + version.get());
                return Optional.of(app);
            }
        };

        List<MerchantEvictEvent> events = new ArrayList<>();
        NamedMerchantRegistry dynRegistry = new NamedMerchantRegistry(props, provider);
        dynRegistry.addEvictListener(events::add);

        // 1. 有界 LRU 容量上限测试（maxSize=2）
        assertEquals("dyn_k1_v1", dynRegistry.resolveWechatMerchant("k1").getMchId());
        assertEquals("dyn_k2_v1", dynRegistry.resolveWechatMerchant("k2").getMchId());
        assertEquals("dyn_k3_v1", dynRegistry.resolveWechatMerchant("k3").getMchId());
        assertEquals(2, dynRegistry.dynamicWechatSize());

        // 2. evict(key) 热驱逐重加载最新配置，同时保留静态配置
        version.set(2);
        dynRegistry.evict("k3");
        assertEquals("dyn_k3_v2", dynRegistry.resolveWechatMerchant("k3").getMchId());
        assertEquals("1900000010", dynRegistry.resolveWechatMerchant("static_mch").getMchId());

        // 3. evictAll() 清空动态缓存但保留静态 YAML 商户
        dynRegistry.evictAll();
        assertEquals(0, dynRegistry.dynamicWechatSize());
        assertEquals(0, dynRegistry.dynamicAlipaySize());
        assertEquals("1900000010", dynRegistry.resolveWechatMerchant("static_mch").getMchId());
        assertTrue(events.stream().anyMatch(MerchantEvictEvent::clearAll));

        // 4. unregisterWechatMerchant 同时移除静态配置与对应 mchId 别名及动态缓存
        assertNotNull(dynRegistry.unregisterWechatMerchant("static_mch"));
        assertFalse(dynRegistry.hasWechatMerchant("static_mch"));
        assertFalse(dynRegistry.hasWechatMerchant("1900000010"));
    }

    private static final class MutableClock extends Clock {
        private Instant instant;

        private MutableClock(Instant initial) {
            this.instant = initial;
        }

        private void advance(Duration duration) {
            this.instant = this.instant.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
