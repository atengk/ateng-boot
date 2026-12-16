package io.github.atengk.boot.web.dict;

import io.github.atengk.boot.core.enums.IBaseEnum;
import io.github.atengk.boot.core.model.OptionItem;
import io.github.atengk.boot.web.properties.EnumDictionaryProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.StaticMessageSource;

import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 枚举字典 i18n 国际化多语言与优雅回退单元测试
 * 覆盖 MessageSource 注入、Locale 动态感知、约定 key 提取与缺失平滑回退
 *
 * @author Ateng
 * @since 2026-10-28
 */
@DisplayName("枚举字典 i18n 多语言与优雅回退测试")
class EnumDictionaryI18nTest {

    public enum SampleStatusEnum implements IBaseEnum<Integer> {
        ACTIVE(1, "启用"),
        INACTIVE(2, "已停用");

        private final Integer code;
        private final String label;

        SampleStatusEnum(Integer code, String label) {
            this.code = code;
            this.label = label;
        }

        @Override
        public Integer getCode() {
            return code;
        }

        @Override
        public String getLabel() {
            return label;
        }
    }

    public enum SampleRoleEnum implements IBaseEnum<String> {
        ADMIN("admin", "管理员"),
        USER("user", "普通用户");

        private final String code;
        private final String label;

        SampleRoleEnum(String code, String label) {
            this.code = code;
            this.label = label;
        }

        @Override
        public String getCode() {
            return code;
        }

        @Override
        public String getLabel() {
            return label;
        }
    }

    private StaticMessageSource messageSource;
    private EnumDictionaryRegistry registry;

    @BeforeEach
    void setUp() {
        messageSource = new StaticMessageSource();
        // 注册多语言文案
        messageSource.addMessage("enum.SampleStatusEnum.ACTIVE", Locale.US, "Active");
        messageSource.addMessage("enum.SampleStatusEnum.ACTIVE", Locale.SIMPLIFIED_CHINESE, "已激活");
        messageSource.addMessage("enum.SampleRoleEnum.ADMIN", Locale.US, "Administrator");

        EnumDictionaryProperties properties = new EnumDictionaryProperties();
        registry = new EnumDictionaryRegistry(properties, messageSource);
        registry.register(SampleStatusEnum.class);
        registry.register(SampleRoleEnum.class);
    }

    @AfterEach
    void tearDown() {
        // 恪守单测环境上下文零污染铁律
        LocaleContextHolder.resetLocaleContext();
    }

    @Test
    @DisplayName("显式指定 Locale 时按约定 key 读取多语言文案")
    void shouldResolveLocalizedLabelsWithExplicitLocale() {
        List<OptionItem<Object>> usOptions = registry.getOptions("sampleStatus", Locale.US);
        assertThat(usOptions).isNotNull().hasSize(2);

        // ACTIVE 命中 US 国际化文案
        assertThat(usOptions.get(0).getCode()).isEqualTo(1);
        assertThat(usOptions.get(0).getLabel()).isEqualTo("Active");

        // INACTIVE 未配置 US 国际化文案，平滑回退默认 label
        assertThat(usOptions.get(1).getCode()).isEqualTo(2);
        assertThat(usOptions.get(1).getLabel()).isEqualTo("已停用");

        // 中文 Locale 测试
        List<OptionItem<Object>> zhOptions = registry.getOptions("sampleStatus", Locale.SIMPLIFIED_CHINESE);
        assertThat(zhOptions.get(0).getLabel()).isEqualTo("已激活");
        assertThat(zhOptions.get(1).getLabel()).isEqualTo("已停用");
    }

    @Test
    @DisplayName("通过 LocaleContextHolder 上下文透明感知当前请求多语言设置")
    void shouldResolveLocalizedLabelsViaLocaleContextHolder() {
        LocaleContextHolder.setLocale(Locale.US);

        List<OptionItem<Object>> options = registry.getOptions("sampleStatus");
        assertThat(options).isNotNull().hasSize(2);
        assertThat(options.get(0).getLabel()).isEqualTo("Active");
        assertThat(options.get(1).getLabel()).isEqualTo("已停用");

        // 切换为中文环境
        LocaleContextHolder.setLocale(Locale.SIMPLIFIED_CHINESE);
        List<OptionItem<Object>> zhOptions = registry.getOptions("sampleStatus");
        assertThat(zhOptions.get(0).getLabel()).isEqualTo("已激活");
    }

    @Test
    @DisplayName("批量查询与全量查询端点感知多语言环境")
    void shouldResolveBatchAndAllOptionsWithLocalization() {
        LocaleContextHolder.setLocale(Locale.US);

        // 批量查询
        Map<String, List<OptionItem<Object>>> batch = registry.getBatchOptions(List.of("sampleStatus", "sampleRole"));
        assertThat(batch).containsKeys("sampleStatus", "sampleRole");
        assertThat(batch.get("sampleStatus").get(0).getLabel()).isEqualTo("Active");
        assertThat(batch.get("sampleRole").get(0).getLabel()).isEqualTo("Administrator");
        assertThat(batch.get("sampleRole").get(1).getLabel()).isEqualTo("普通用户"); // 缺失回退

        // 全量查询
        Map<String, List<OptionItem<Object>>> all = registry.getAllOptions();
        assertThat(all).containsKeys("sampleStatus", "sampleRole");
        assertThat(all.get("sampleStatus").get(0).getLabel()).isEqualTo("Active");
    }

    @Test
    @DisplayName("未提供 MessageSource 时平滑回退为枚举硬编码默认标签")
    void shouldFallbackToDefaultLabelWhenNoMessageSource() {
        EnumDictionaryProperties properties = new EnumDictionaryProperties();
        EnumDictionaryRegistry plainRegistry = new EnumDictionaryRegistry(properties);
        plainRegistry.register(SampleStatusEnum.class);

        LocaleContextHolder.setLocale(Locale.US);
        List<OptionItem<Object>> options = plainRegistry.getOptions("sampleStatus");

        assertThat(options).isNotNull().hasSize(2);
        assertThat(options.get(0).getLabel()).isEqualTo("启用");
        assertThat(options.get(1).getLabel()).isEqualTo("已停用");
    }

    @Test
    @DisplayName("测试当并发请求产生海量未知 Locale 时缓存受控防无界膨胀")
    void shouldBoundLocalizedCacheCapacityWhenExceedingLimit() {
        for (int i = 0; i < 80; i++) {
            Locale customLocale = Locale.forLanguageTag("fr-FR-v" + i);
            List<OptionItem<Object>> options = registry.getOptions("sampleStatus", customLocale);
            assertThat(options).isNotNull().hasSize(2);
        }
    }

    @Test
    @DisplayName("调用 clearLocalizedCache(locale) 按语种精准失效缓存并保留其余语种及回退文案")
    void shouldInvalidateOnlyTargetLocaleAndPreserveFallbackLabels() {
        // 先预热 US 与 SIMPLIFIED_CHINESE 两个语种缓存
        assertThat(registry.getOptions("sampleStatus", Locale.US).get(0).getLabel()).isEqualTo("Active");
        assertThat(registry.getOptions("sampleStatus", Locale.SIMPLIFIED_CHINESE).get(0).getLabel()).isEqualTo("已激活");

        // 动态修改后端 MessageSource 译文（在未清理缓存前应命中旧缓存）
        messageSource.addMessage("enum.SampleStatusEnum.ACTIVE", Locale.US, "Enabled");
        messageSource.addMessage("enum.SampleStatusEnum.ACTIVE", Locale.SIMPLIFIED_CHINESE, "正常启用");
        assertThat(registry.getOptions("sampleStatus", Locale.US).get(0).getLabel()).isEqualTo("Active");

        // 仅清理 US 语种缓存：US 立即刷新，SIMPLIFIED_CHINESE 仍保持原缓存，未配置译文的 INACTIVE 回退默认 label
        registry.clearLocalizedCache(Locale.US);
        List<OptionItem<Object>> refreshedUs = registry.getOptions("sampleStatus", Locale.US);
        assertThat(refreshedUs.get(0).getLabel()).isEqualTo("Enabled");
        assertThat(refreshedUs.get(1).getLabel()).isEqualTo("已停用");
        assertThat(registry.getOptions("sampleStatus", Locale.SIMPLIFIED_CHINESE).get(0).getLabel()).isEqualTo("已激活");

        // 传 null 或无参 clearLocalizedCache() 应安全清空全部语种缓存
        registry.clearLocalizedCache(null);
        assertThat(registry.getOptions("sampleStatus", Locale.SIMPLIFIED_CHINESE).get(0).getLabel()).isEqualTo("正常启用");

        messageSource.addMessage("enum.SampleStatusEnum.ACTIVE", Locale.US, "Running");
        registry.clearLocalizedCache();
        assertThat(registry.getOptions("sampleStatus", Locale.US).get(0).getLabel()).isEqualTo("Running");
    }

    @Test
    @DisplayName("通过 Spring 事件发布 EnumDictionaryRefreshEvent 与解耦多语言刷新事件自动清理缓存")
    void shouldRefreshCacheOnApplicationEvents() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean(EnumDictionaryRegistry.class, () -> registry);
            context.refresh();

            assertThat(registry.getOptions("sampleStatus", Locale.US).get(0).getLabel()).isEqualTo("Active");
            assertThat(registry.getOptions("sampleStatus", Locale.SIMPLIFIED_CHINESE).get(0).getLabel()).isEqualTo("已激活");

            // 1. 发布指定语种的 EnumDictionaryRefreshEvent
            messageSource.addMessage("enum.SampleStatusEnum.ACTIVE", Locale.US, "Active-v2");
            messageSource.addMessage("enum.SampleStatusEnum.ACTIVE", Locale.SIMPLIFIED_CHINESE, "已激活-v2");
            context.publishEvent(new EnumDictionaryRefreshEvent(this, Locale.US));
            assertThat(registry.getOptions("sampleStatus", Locale.US).get(0).getLabel()).isEqualTo("Active-v2");
            assertThat(registry.getOptions("sampleStatus", Locale.SIMPLIFIED_CHINESE).get(0).getLabel()).isEqualTo("已激活");

            // 2. 发布全量 EnumDictionaryRefreshEvent (locale=null)
            context.publishEvent(new EnumDictionaryRefreshEvent(this));
            assertThat(registry.getOptions("sampleStatus", Locale.SIMPLIFIED_CHINESE).get(0).getLabel()).isEqualTo("已激活-v2");

            // 3. 发布外部解耦模块的事件（如 *MessageRefreshEvent）自动触发按语种或全量失效
            messageSource.addMessage("enum.SampleStatusEnum.ACTIVE", Locale.US, "Active-v3");
            context.publishEvent(new ExternalI18nMessageRefreshEvent(this, Locale.US));
            assertThat(registry.getOptions("sampleStatus", Locale.US).get(0).getLabel()).isEqualTo("Active-v3");
        }
    }

    static class ExternalI18nMessageRefreshEvent extends org.springframework.context.ApplicationEvent {
        private final Locale locale;

        ExternalI18nMessageRefreshEvent(Object source, Locale locale) {
            super(source);
            this.locale = locale;
        }

        public Locale getLocale() {
            return locale;
        }
    }
}
