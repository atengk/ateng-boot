package io.github.atengk.boot.i18n;

import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.i18n.autoconfigure.AtengI18nAutoConfiguration;
import io.github.atengk.boot.i18n.core.DynamicMessageSource;
import io.github.atengk.boot.i18n.exception.I18nResultCode;
import io.github.atengk.boot.i18n.spi.I18nMessageLoader;
import io.github.atengk.boot.i18n.spi.I18nScopeResolver;
import io.github.atengk.boot.i18n.spi.NoOpI18nMessageLoader;
import io.github.atengk.boot.i18n.template.I18nTemplate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.MessageSourceAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 动态国际化核心消息源、门面与自动装配纯内存端到端测试
 *
 * @author Ateng
 * @since 2026-12-16
 */
@DisplayName("I18n 核心消息源与自动装配单元测试")
class I18nCoreAndAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    AtengI18nAutoConfiguration.class,
                    MessageSourceAutoConfiguration.class
            ));

    @BeforeEach
    @AfterEach
    void cleanupLocale() {
        LocaleContextHolder.resetLocaleContext();
    }

    @Test
    @DisplayName("缺省无自定义 I18nMessageLoader 时自动装配空载实现并无缝回退静态 ResourceBundle")
    void shouldAutoConfigureWithNoOpLoaderAndFallbackToStaticBundle() {
        contextRunner
                .withPropertyValues("spring.messages.encoding=UTF-8")
                .run(context -> {
                    assertThat(context).hasSingleBean(DynamicMessageSource.class);
                    assertThat(context).hasSingleBean(I18nTemplate.class);
                    assertThat(context).hasSingleBean(NoOpI18nMessageLoader.class);
                    assertThat(context.getBean("messageSource", MessageSource.class))
                            .isInstanceOf(DynamicMessageSource.class);
                    assertThat(context.getBean(MessageSource.class))
                            .isInstanceOf(DynamicMessageSource.class);

                    I18nTemplate template = context.getBean(I18nTemplate.class);
                    assertThat(template.getMessage("static.greeting", null, Locale.US))
                            .isEqualTo("Hello from Static Bundle");
                    assertThat(template.getMessage("static.args", new Object[]{"Ateng"}, Locale.US))
                            .isEqualTo("Hello Ateng from Static");
                    assertThat(context.getMessage("static.only", null, Locale.SIMPLIFIED_CHINESE))
                            .isEqualTo("仅静态兜底文案");
                });
    }

    @Test
    @DisplayName("关闭 ateng.boot.i18n.enabled=false 时完全退让回退 Spring Boot 原生 MessageSource")
    void shouldBackOffWhenDisabled() {
        contextRunner
                .withPropertyValues("ateng.boot.i18n.enabled=false")
                .run(context -> {
                    assertThat(context).doesNotHaveBean(DynamicMessageSource.class);
                    assertThat(context).doesNotHaveBean(I18nTemplate.class);
                    assertThat(context).hasSingleBean(MessageSource.class);
                });
    }

    @Test
    @DisplayName("多租户作用域优先级覆写、父级静态兜底、字面花括号保护及不规则作用域清洗")
    void shouldSupportMultiScopeOverrideStaticFallbackAndSanitization() {
        Map<String, Map<String, String>> store = new ConcurrentHashMap<>();
        store.put("default:en-US", Map.of(
                "ui.title", "Platform Console",
                "ui.subtitle", "Platform Subtitle",
                "json.literal", "payload={\"k\":\"v\"}"
        ));
        store.put("tenant:t1:en-US", Map.of(
                "ui.title", "Tenant T1 Console"
        ));

        AtomicReference<List<String>> currentScopes = new AtomicReference<>(
                Arrays.asList("tenant:t1", "  ", null, "tenant:t1", "bad scope", "default")
        );

        I18nMessageLoader loader = (scope, locale) ->
                store.getOrDefault(scope + ":" + DynamicMessageSource.toLocaleTag(locale), Map.of());
        I18nScopeResolver scopeResolver = currentScopes::get;

        contextRunner
                .withBean(I18nMessageLoader.class, () -> loader)
                .withBean(I18nScopeResolver.class, () -> scopeResolver)
                .run(context -> {
                    I18nTemplate template = context.getBean(I18nTemplate.class);
                    DynamicMessageSource messageSource = context.getBean(DynamicMessageSource.class);

                    // 1. 清洗去重并保留合法顺序
                    assertThat(messageSource.resolveEffectiveScopes()).containsExactly("tenant:t1", "default");

                    // 2. 租户覆写 + 平台基线兜底 + 静态 ResourceBundle 兜底
                    assertThat(template.getMessage("ui.title", null, Locale.US)).isEqualTo("Tenant T1 Console");
                    assertThat(template.getMessage("ui.subtitle", null, Locale.US)).isEqualTo("Platform Subtitle");
                    assertThat(template.getMessage("static.only", null, Locale.US)).isEqualTo("Static US Fallback");

                    // 3. 无参查词保持 alwaysUseMessageFormat=false，不因字面花括号抛格式化异常
                    assertThat(template.getMessage("json.literal", null, Locale.US))
                            .isEqualTo("payload={\"k\":\"v\"}");

                    // 4. 作用域返回全非法或 null 时自动回退 ["default"]
                    currentScopes.set(Arrays.asList(null, "   ", "bad*scope"));
                    assertThat(messageSource.resolveEffectiveScopes()).containsExactly("default");
                    assertThat(template.getMessage("ui.title", null, Locale.US)).isEqualTo("Platform Console");
                });
    }

    @Test
    @DisplayName("空集合哨兵防重复穿透回源且热路径查词不高频回调 getVersion")
    void shouldCacheEmptySentinelAndAvoidGetVersionOnHotPath() {
        AtomicInteger loadCount = new AtomicInteger(0);
        AtomicInteger versionCount = new AtomicInteger(0);

        I18nMessageLoader loader = new I18nMessageLoader() {
            @Override
            public Map<String, String> loadMessages(String scope, Locale locale) {
                loadCount.incrementAndGet();
                if (Locale.US.equals(locale)) {
                    return Map.of("k1", "v1");
                }
                return Map.of();
            }

            @Override
            public String getVersion(String scope, Locale locale) {
                versionCount.incrementAndGet();
                return "v1";
            }
        };

        contextRunner
                .withBean(I18nMessageLoader.class, () -> loader)
                .run(context -> {
                    I18nTemplate template = context.getBean(I18nTemplate.class);

                    // 空集合语种反复查词仅回源加载 1 次
                    for (int i = 0; i < 10; i++) {
                        assertThat(template.getMessage("missing.key", null, "fallback", Locale.JAPAN))
                                .isEqualTo("fallback");
                    }
                    assertThat(loadCount.get()).isEqualTo(1);
                    assertThat(versionCount.get()).isEqualTo(1);

                    // 命中语种高频读取均走 L1，不再次回调 loadMessages 或 getVersion
                    for (int i = 0; i < 20; i++) {
                        assertThat(template.getMessage("k1", null, Locale.US)).isEqualTo("v1");
                    }
                    assertThat(loadCount.get()).isEqualTo(2);
                    assertThat(versionCount.get()).isEqualTo(2);
                });
    }

    @Test
    @DisplayName("合并有效词条导出、确定性 SHA-256 ETag 计算与分维度失效重算")
    void shouldExportEffectiveMessagesComputeDeterministicEtagAndRecalculateOnInvalidate() {
        Map<String, Map<String, String>> backing = new ConcurrentHashMap<>();
        backing.put("default:en-US", new LinkedHashMap<>(Map.of("a", "1", "b", "2")));
        backing.put("tenant:t1:en-US", new LinkedHashMap<>(Map.of("b", "20", "c", "30")));

        I18nMessageLoader loader = (scope, locale) ->
                backing.getOrDefault(scope + ":" + DynamicMessageSource.toLocaleTag(locale), Map.of());
        I18nScopeResolver scopeResolver = () -> List.of("tenant:t1", "default");

        contextRunner
                .withBean(I18nMessageLoader.class, () -> loader)
                .withBean(I18nScopeResolver.class, () -> scopeResolver)
                .run(context -> {
                    I18nTemplate template = context.getBean(I18nTemplate.class);

                    Map<String, String> merged = template.getEffectiveMessages(Locale.US);
                    assertThat(merged).containsEntry("a", "1")
                            .containsEntry("b", "20")
                            .containsEntry("c", "30");

                    // ETag 摘要与插入顺序无关且 64 位 SHA-256 确定性一致
                    String digest1 = template.getVersionDigest(Locale.US);
                    String reversedOrderDigest = I18nTemplate.computeVersionDigest(
                            new LinkedHashMap<>() {{
                                put("c", "30");
                                put("a", "1");
                                put("b", "20");
                            }}
                    );
                    assertThat(digest1).hasSize(64).isEqualTo(reversedOrderDigest);
                    assertThat(template.getEtag(Locale.US)).isEqualTo("\"" + digest1 + "\"");

                    // 更新底层词库并执行作用域精确失效，摘要应立即变化
                    backing.put("tenant:t1:en-US", new LinkedHashMap<>(Map.of("b", "200", "c", "30")));
                    assertThat(template.getVersionDigest(Locale.US)).isEqualTo(digest1);

                    template.invalidate("tenant:t1", Locale.US);
                    String digest2 = template.getVersionDigest(Locale.US);
                    assertThat(digest2).isNotEqualTo(digest1);
                    assertThat(template.getMessage("b", null, Locale.US)).isEqualTo("200");

                    // 按作用域全语种失效与全量清空均正常生效
                    backing.put("default:en-US", new LinkedHashMap<>(Map.of("a", "100", "b", "2")));
                    template.invalidateScope("default");
                    assertThat(template.getMessage("a", null, Locale.US)).isEqualTo("100");

                    backing.put("tenant:t1:en-US", new LinkedHashMap<>(Map.of("b", "999", "c", "30")));
                    template.invalidateAll();
                    assertThat(template.getMessage("b", null, Locale.US)).isEqualTo("999");
                });
    }

    @Test
    @DisplayName("严格校验抛出归属 I18nResultCode(68001~68999) 异常，常规查词在加载器异常时 Fail-Safe 降级")
    void shouldThrowResultCodeOnStrictValidationAndFailSafeWhenLoaderThrows() {
        I18nMessageLoader failingLoader = (scope, locale) -> {
            throw new IllegalStateException("模拟数据源抖动");
        };
        I18nScopeResolver failingScopeResolver = () -> {
            throw new IllegalStateException("模拟作用域异常");
        };

        contextRunner
                .withBean(I18nMessageLoader.class, () -> failingLoader)
                .withBean(I18nScopeResolver.class, () -> failingScopeResolver)
                .run(context -> {
                    I18nTemplate template = context.getBean(I18nTemplate.class);

                    // 常规查词 Fail-Safe 回退静态资源或默认文案，绝不抛异常阻塞请求
                    assertThat(template.getMessage("static.only", null, Locale.US)).isEqualTo("Static US Fallback");
                    assertThat(template.getMessage("unknown.key", null, "安全兜底", Locale.US)).isEqualTo("安全兜底");

                    // 严格校验模式抛出对应 I18nResultCode 错码
                    assertThatThrownBy(() -> template.validateScope("invalid scope*"))
                            .isInstanceOf(BusinessException.class)
                            .extracting(ex -> ((BusinessException) ex).getCode())
                            .isEqualTo(I18nResultCode.INVALID_SCOPE.getCode());

                    assertThatThrownBy(() -> template.validateLocaleTag("!!!"))
                            .isInstanceOf(BusinessException.class)
                            .extracting(ex -> ((BusinessException) ex).getCode())
                            .isEqualTo(I18nResultCode.INVALID_LOCALE_TAG.getCode());

                    assertThat(template.validateLocaleTag("zh_cn")).isEqualTo(Locale.SIMPLIFIED_CHINESE);
                    assertThat(template.validateScope("tenant:t1")).isEqualTo("tenant:t1");
                });
    }
}
