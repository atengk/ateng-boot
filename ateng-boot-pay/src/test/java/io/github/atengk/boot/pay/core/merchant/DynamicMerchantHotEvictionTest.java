package io.github.atengk.boot.pay.core.merchant;

import com.alipay.api.AlipayClient;
import com.wechat.pay.java.core.RSAPublicKeyConfig;
import io.github.atengk.boot.pay.autoconfigure.AtengPayAutoConfiguration;
import io.github.atengk.boot.pay.config.properties.AlipayAppProperties;
import io.github.atengk.boot.pay.config.properties.PayProperties;
import io.github.atengk.boot.pay.config.properties.WechatMerchantProperties;
import io.github.atengk.boot.pay.core.AlipayTemplate;
import io.github.atengk.boot.pay.core.WechatPayTemplate;
import io.github.atengk.boot.pay.core.certificate.WechatAutoCertificateManager;
import io.github.atengk.boot.pay.core.context.PayContextHolder;
import io.github.atengk.boot.pay.exception.PaySignException;
import io.github.atengk.boot.pay.spi.PayMerchantConfigProvider;
import io.github.atengk.boot.pay.util.PayKeyLoader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 动态商户密钥/证书轮换热驱逐闭环与自动装配单元测试
 *
 * @author Ateng
 * @since 2026-12-16
 */
class DynamicMerchantHotEvictionTest {

    @AfterEach
    void tearDown() {
        PayContextHolder.clear();
        PayKeyLoader.clearPublicKeyCache();
    }

    @Test
    @DisplayName("微信/支付宝密钥轮换后执行 registry.evict 联动重建模板客户端并精准驱逐公钥缓存")
    void testKeyRotationAndHotEvictionAcrossTemplates() throws Exception {
        KeyPair pair1 = generateRsaKeyPair();
        KeyPair pair2 = generateRsaKeyPair();
        KeyPair otherPair = generateRsaKeyPair();

        String otherPubPem = toPublicKeyPem(otherPair);
        PublicKey otherCachedBefore = PayKeyLoader.loadPublicKey(otherPubPem);

        AtomicReference<String> wxPubPemRef = new AtomicReference<>(toPublicKeyPem(pair1));
        AtomicReference<String> wxPubIdRef = new AtomicReference<>("PUB_KEY_ID_V1");
        AtomicReference<String> aliPrivRef = new AtomicReference<>(toPrivateKeyPem(pair1));
        AtomicReference<String> aliPubRef = new AtomicReference<>(toPublicKeyPem(pair1));

        PayMerchantConfigProvider provider = new PayMerchantConfigProvider() {
            @Override
            public Optional<WechatMerchantProperties> loadWechatMerchant(String merchantKey) {
                if (!"tenant_hot".equals(merchantKey)) {
                    return Optional.empty();
                }
                WechatMerchantProperties mch = new WechatMerchantProperties();
                mch.setMchId("1900888001");
                mch.setAppId("wx_hot_app");
                mch.setMerchantSerialNumber("SERIAL_HOT");
                mch.setPrivateKeyPem(toPrivateKeyPem(pair1));
                mch.setWechatPayPublicKey(wxPubPemRef.get());
                mch.setWechatPayPublicKeyId(wxPubIdRef.get());
                mch.setAutoCertificate(false);
                return Optional.of(mch);
            }

            @Override
            public Optional<AlipayAppProperties> loadAlipayApp(String merchantKey) {
                if (!"tenant_hot".equals(merchantKey)) {
                    return Optional.empty();
                }
                AlipayAppProperties app = new AlipayAppProperties();
                app.setAppId("2021888000000001");
                app.setPrivateKey(aliPrivRef.get());
                app.setAlipayPublicKey(aliPubRef.get());
                return Optional.of(app);
            }
        };

        PayProperties payProperties = new PayProperties();
        payProperties.getRegistry().setFallbackToDefault(false);
        NamedMerchantRegistry registry = new NamedMerchantRegistry(payProperties, provider);
        WechatAutoCertificateManager certManager = new WechatAutoCertificateManager(Duration.ofMinutes(10));
        try {
            WechatPayTemplate wechatPayTemplate = new WechatPayTemplate(registry, certManager, payProperties);
            AlipayTemplate alipayTemplate = new AlipayTemplate(registry, payProperties);

            // 1. 首次加载 V1 配置并缓存模板客户端
            RSAPublicKeyConfig wxConfigV1 = assertInstanceOf(RSAPublicKeyConfig.class,
                    wechatPayTemplate.getWechatConfig("tenant_hot"));
            String payload = "hot-evict-verify-payload";
            assertTrue(wxConfigV1.createVerifier().verify("PUB_KEY_ID_V1", payload, signSha256Rsa(pair1.getPrivate(), payload)));

            // 校验 PayContextHolder.setAppId 在 AlipayTemplate 下直接生效
            PayContextHolder.setAppId("tenant_hot");
            AlipayClient aliClientV1 = alipayTemplate.getAlipayClient("tenant_hot");
            assertNotNull(aliClientV1);

            // 2. 轮换密钥并调用 registry.evict("tenant_hot")
            wxPubPemRef.set(toPublicKeyPem(pair2));
            wxPubIdRef.set("PUB_KEY_ID_V2");
            aliPrivRef.set(toPrivateKeyPem(pair2));
            aliPubRef.set(toPublicKeyPem(pair2));

            registry.evict("tenant_hot");

            // 其他无关租户的公钥缓存不应被误清空
            assertSame(otherCachedBefore, PayKeyLoader.loadPublicKey(otherPubPem),
                    "精准驱逐单租户公钥时严禁清空其他租户公钥缓存");

            // 3. 驱逐后重新获取客户端必须基于 V2 新密钥重建
            RSAPublicKeyConfig wxConfigV2 = assertInstanceOf(RSAPublicKeyConfig.class,
                    wechatPayTemplate.getWechatConfig("tenant_hot"));
            assertNotSame(wxConfigV1, wxConfigV2);
            assertTrue(wxConfigV2.createVerifier().verify("PUB_KEY_ID_V2", payload, signSha256Rsa(pair2.getPrivate(), payload)));
            assertFalse(wxConfigV2.createVerifier().verify("PUB_KEY_ID_V2", payload, signSha256Rsa(pair1.getPrivate(), payload)));

            AlipayClient aliClientV2 = alipayTemplate.getAlipayClient("tenant_hot");
            assertNotSame(aliClientV1, aliClientV2);

            // 4. 直接调用 template.evictApp / evictMerchant 同样驱逐重建
            alipayTemplate.evictApp("tenant_hot");
            AlipayClient aliClientV3 = alipayTemplate.getAlipayClient("tenant_hot");
            assertNotSame(aliClientV2, aliClientV3);
        } finally {
            certManager.destroy();
        }
    }

    @Test
    @DisplayName("WechatAutoCertificateManager 热更新联动与并发驱逐代际防回写保护")
    void testWechatAutoCertificateHotReloadAndGenerationGuard() throws Exception {
        WechatAutoCertificateManager certManager = new WechatAutoCertificateManager(Duration.ofMinutes(10));
        try {
            X509Certificate cert = PayKeyLoader.loadCertificate("classpath:certs/test_certificate.pem");
            String serial = PayKeyLoader.getCertificateSerialNumber(cert);

            PayProperties props = new PayProperties();
            NamedMerchantRegistry registry = new NamedMerchantRegistry(props);
            WechatPayTemplate template = new WechatPayTemplate(registry, certManager, props);

            WechatMerchantProperties mch = new WechatMerchantProperties();
            mch.setMchId("1900777001");
            mch.setMerchantSerialNumber("SER_1");
            mch.setApiV3Key("test_api_v3_key_32_bytes_long!!");
            mch.setPrivateKeyPath("classpath:certs/test_private_key.pem");
            mch.setAutoCertificate(true);
            registry.registerWechatMerchant("tenant_cert", mch);

            // 预热证书缓存并确认关联驱逐生效
            certManager.registerCertificates("1900777001", Map.of(serial, cert));
            assertTrue(certManager.hasCertificates("1900777001"));

            // 模板直接按逻辑键或商户号驱逐应同步清理自动证书管理器
            template.evictMerchant("1900777001");
            assertFalse(certManager.hasCertificates("1900777001"));
            assertThrows(PaySignException.class, () -> certManager.getAvailableCertificate("1900777001"));

            // 代际防并发回写测试：注册时在途任务被并发 unregister，之后任务不得写入旧证书
            CountDownLatch started = new CountDownLatch(1);
            CountDownLatch proceed = new CountDownLatch(1);
            ExecutorService executor = Executors.newSingleThreadExecutor();
            try {
                Future<?> future = executor.submit(() -> certManager.registerMerchant("1900777002", () -> {
                    started.countDown();
                    try {
                        proceed.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    // 注意：wrapGuardedTask 在进入前校验代际，此处验证 unregister 后不覆盖新状态
                }));
                assertTrue(started.await(5, TimeUnit.SECONDS));
                certManager.unregisterMerchant("1900777002");
                proceed.countDown();
                future.get(5, TimeUnit.SECONDS);
                assertFalse(certManager.hasCertificates("1900777002"));
            } finally {
                executor.shutdownNow();
            }
        } finally {
            certManager.destroy();
        }
    }

    @Test
    @DisplayName("AtengPayAutoConfiguration 自动聚合 PayMerchantConfigProvider Bean 并支持多租户动态加载")
    void testAutoConfigurationWiresDynamicProvider() {
        PayMerchantConfigProvider customProvider = new PayMerchantConfigProvider() {
            @Override
            public Optional<WechatMerchantProperties> loadWechatMerchant(String merchantKey) {
                if ("saas_tenant_1".equals(merchantKey)) {
                    WechatMerchantProperties props = new WechatMerchantProperties();
                    props.setMchId("1900666001");
                    return Optional.of(props);
                }
                return Optional.empty();
            }
        };

        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengPayAutoConfiguration.class))
                .withPropertyValues("ateng.boot.pay.registry.fallback-to-default=false")
                .withBean(PayMerchantConfigProvider.class, () -> customProvider)
                .run(context -> {
                    assertThat(context).hasSingleBean(NamedMerchantRegistry.class);
                    NamedMerchantRegistry registry = context.getBean(NamedMerchantRegistry.class);
                    assertThat(registry.isFallbackToDefault()).isFalse();
                    assertThat(registry.resolveWechatMerchant("saas_tenant_1").getMchId()).isEqualTo("1900666001");
                });
    }

    private static String signSha256Rsa(PrivateKey privateKey, String payload) throws Exception {
        Signature signature = Signature.getInstance("SHA256withRSA");
        signature.initSign(privateKey);
        signature.update(payload.getBytes(StandardCharsets.UTF_8));
        return Base64.getEncoder().encodeToString(signature.sign());
    }

    private static KeyPair generateRsaKeyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    private static String toPrivateKeyPem(KeyPair pair) {
        return "-----BEGIN PRIVATE KEY-----\n"
                + Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded())
                + "\n-----END PRIVATE KEY-----";
    }

    private static String toPublicKeyPem(KeyPair pair) {
        return "-----BEGIN PUBLIC KEY-----\n"
                + Base64.getEncoder().encodeToString(pair.getPublic().getEncoded())
                + "\n-----END PUBLIC KEY-----";
    }
}
