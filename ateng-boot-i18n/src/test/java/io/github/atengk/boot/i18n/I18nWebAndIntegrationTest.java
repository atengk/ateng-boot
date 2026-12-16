package io.github.atengk.boot.i18n;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.constant.MessageHeaderConstants;
import io.github.atengk.boot.core.context.AsyncContext;
import io.github.atengk.boot.core.enums.IBaseEnum;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.model.OptionItem;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.excel.handler.I18nHeadWriteHandler;
import io.github.atengk.boot.i18n.autoconfigure.AtengI18nAutoConfiguration;
import io.github.atengk.boot.i18n.core.DynamicMessageSource;
import io.github.atengk.boot.i18n.properties.I18nProperties;
import io.github.atengk.boot.i18n.spi.I18nMessageLoader;
import io.github.atengk.boot.i18n.template.I18nTemplate;
import io.github.atengk.boot.i18n.web.AtengLocaleResolver;
import io.github.atengk.boot.i18n.web.DynamicErrorMessageResolver;
import io.github.atengk.boot.web.autoconfigure.AtengWebAutoConfiguration;
import io.github.atengk.boot.web.dict.EnumDictionaryRegistry;
import io.github.atengk.boot.web.handler.ErrorMessageResolver;
import io.github.atengk.boot.web.handler.GlobalExceptionHandler;
import io.github.atengk.boot.web.properties.EnumDictionaryProperties;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Getter;
import org.apache.fesod.sheet.FesodSheet;
import org.apache.fesod.sheet.annotation.ExcelProperty;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.MessageSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.LocaleResolver;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 动态国际化 Web 语种协商、异常校验翻译、异步透传、枚举字典热刷新与 Excel 导出跨模块联动测试
 *
 * @author Ateng
 * @since 2026-12-16
 */
@DisplayName("I18n Web 协商与跨模块联动单元测试")
class I18nWebAndIntegrationTest {

    private final WebApplicationContextRunner webContextRunner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    AtengI18nAutoConfiguration.class,
                    MessageSourceAutoConfiguration.class,
                    AtengWebAutoConfiguration.class,
                    WebMvcAutoConfiguration.class
            ));

    @BeforeEach
    @AfterEach
    void cleanupLocale() {
        LocaleContextHolder.resetLocaleContext();
    }

    @Test
    @DisplayName("AtengLocaleResolver 优先级协商、BCP-47 标签归一化与白名单同语族回退")
    void shouldNegotiateNormalizeAndFallbackLocale() {
        I18nProperties props = new I18nProperties();
        props.setDefaultLocale(Locale.SIMPLIFIED_CHINESE);
        props.getLocaleResolver().setSupportedLocales(List.of("zh-CN", "en-US"));
        props.getLocaleResolver().setFallbackToLanguage(true);

        AtengLocaleResolver resolver = new AtengLocaleResolver(props);

        // 1. Query 参数优先级高于 X-Locale 与 Accept-Language
        MockHttpServletRequest req1 = new MockHttpServletRequest();
        req1.setParameter("lang", "en_us");
        req1.addHeader("X-Locale", "zh-CN");
        req1.addHeader(MessageHeaderConstants.ACCEPT_LANGUAGE, "zh-CN");
        assertThat(resolver.resolveLocale(req1)).isEqualTo(Locale.US);

        // 2. X-Locale 优先级高于 Accept-Language，并支持 zh-Hans-CN ➔ zh-CN 归一化
        MockHttpServletRequest req2 = new MockHttpServletRequest();
        req2.addHeader("X-Locale", "zh-Hans-CN");
        req2.addHeader(MessageHeaderConstants.ACCEPT_LANGUAGE, "en-US");
        assertThat(resolver.resolveLocale(req2)).isEqualTo(Locale.SIMPLIFIED_CHINESE);

        // 3. Accept-Language 加权匹配与同语族降级（跳过不支持的 fr-FR，en-GB 降级为白名单 en-US）
        MockHttpServletRequest req3 = new MockHttpServletRequest();
        req3.addHeader(MessageHeaderConstants.ACCEPT_LANGUAGE, "fr-FR;q=0.9, en-GB;q=0.8, zh-CN;q=0.5");
        assertThat(resolver.resolveLocale(req3)).isEqualTo(Locale.US);

        // 4. 无请求头与不支持语种安全回退 defaultLocale
        MockHttpServletRequest req4 = new MockHttpServletRequest();
        req4.addHeader(MessageHeaderConstants.ACCEPT_LANGUAGE, "ja-JP");
        assertThat(resolver.resolveLocale(req4)).isEqualTo(Locale.SIMPLIFIED_CHINESE);

        // 5. 关闭 fallbackToLanguage 后非精确匹配（如 zh-TW）直接回退 defaultLocale（zh-CN 或其他配置默认值）
        props.setDefaultLocale(Locale.US);
        props.getLocaleResolver().setFallbackToLanguage(false);
        AtengLocaleResolver strictResolver = new AtengLocaleResolver(props);
        MockHttpServletRequest req5 = new MockHttpServletRequest();
        req5.setParameter("lang", "zh-TW");
        assertThat(strictResolver.resolveLocale(req5)).isEqualTo(Locale.US);
    }

    @Test
    @DisplayName("自动装配接入 GlobalExceptionHandler，MockMvc 验证异常/校验多语种翻译与显式自定义文案保护")
    void shouldTranslateExceptionsAndValidationViaMockMvcWithoutOverwritingCustomMessages() throws Exception {
        Map<String, Map<String, String>> store = new ConcurrentHashMap<>();
        store.put("default:en-US", Map.of(
                "error.400", "Bad Request",
                "account.banned", "Account {0} is banned",
                "order.locked", "Order is locked",
                "user.name.required", "Username is required"
        ));
        I18nMessageLoader loader = (scope, locale) ->
                store.getOrDefault(scope + ":" + DynamicMessageSource.toLocaleTag(locale), Map.of());

        webContextRunner
                .withBean(I18nMessageLoader.class, () -> loader)
                .run(context -> {
                    assertThat(context).hasSingleBean(AtengLocaleResolver.class);
                    assertThat(context.getBean("localeResolver", LocaleResolver.class))
                            .isInstanceOf(AtengLocaleResolver.class);
                    assertThat(context).hasSingleBean(DynamicErrorMessageResolver.class);
                    assertThat(context).hasSingleBean(ErrorMessageResolver.class);
                    assertThat(context).hasSingleBean(GlobalExceptionHandler.class);

                    GlobalExceptionHandler handler = context.getBean(GlobalExceptionHandler.class);
                    AtengLocaleResolver localeResolver = context.getBean(AtengLocaleResolver.class);

                    MockMvc mockMvc = MockMvcBuilders.standaloneSetup(new SampleExceptionController())
                            .setControllerAdvice(handler)
                            .setLocaleResolver(localeResolver)
                            .setMessageConverters(new MappingJackson2HttpMessageConverter())
                            .build();

                    // 设置请求语种为 en-US（通过 AtengLocaleResolver 协商并挂载到 LocaleContextHolder）
                    MockHttpServletRequest headerProbe = new MockHttpServletRequest();
                    headerProbe.addHeader(MessageHeaderConstants.ACCEPT_LANGUAGE, "en-US");
                    LocaleContextHolder.setLocale(localeResolver.resolveLocale(headerProbe));

                    // 1. 默认状态码 error.400 翻译
                    mockMvc.perform(get("/i18n-test/default-code")
                                    .header(MessageHeaderConstants.ACCEPT_LANGUAGE, "en-US"))
                            .andExpect(status().isOk())
                            .andExpect(jsonPath("$.code").value(400))
                            .andExpect(jsonPath("$.msg").value("Bad Request"));

                    // 2. i18n:{key} 前缀带参翻译
                    mockMvc.perform(get("/i18n-test/i18n-prefix")
                                    .header(MessageHeaderConstants.ACCEPT_LANGUAGE, "en-US"))
                            .andExpect(status().isOk())
                            .andExpect(jsonPath("$.code").value(403))
                            .andExpect(jsonPath("$.msg").value("Account Ateng is banned"));

                    // 3. {i18n:code:defaultMsg} 复合占位符（命中译文与缺失回退 inline default）
                    mockMvc.perform(get("/i18n-test/placeholder")
                                    .header(MessageHeaderConstants.ACCEPT_LANGUAGE, "en-US"))
                            .andExpect(status().isOk())
                            .andExpect(jsonPath("$.code").value(409))
                            .andExpect(jsonPath("$.msg").value("Failed: Order is locked / 默认补充"));

                    // 4. 显式自定义动态拼接文案严禁被覆盖
                    mockMvc.perform(get("/i18n-test/custom-dynamic")
                                    .header(MessageHeaderConstants.ACCEPT_LANGUAGE, "en-US"))
                            .andExpect(status().isOk())
                            .andExpect(jsonPath("$.code").value(403))
                            .andExpect(jsonPath("$.msg").value("余额不足：当前剩余 5 元"));

                    // 5. Bean Validation {i18n:code:defaultMsg} 与 i18n: 校验提示翻译
                    mockMvc.perform(post("/i18n-test/validate")
                                    .header(MessageHeaderConstants.ACCEPT_LANGUAGE, "en-US")
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content("{}"))
                            .andExpect(status().isOk())
                            .andExpect(jsonPath("$.code").value(400))
                            .andExpect(jsonPath("$.msg").value("Username is required"));
                });
    }

    @Test
    @DisplayName("异步任务通过 Core LocaleAsyncContextSnapshotProvider 透传请求语种且结束后零残留")
    void shouldPropagateLocaleAcrossAsyncContextAndCleanWorkerThread() throws Exception {
        I18nMessageLoader loader = (scope, locale) -> {
            if (Locale.US.equals(locale)) {
                return Map.of("async.export.title", "Async Export Report");
            }
            return Map.of("async.export.title", "异步导出报表");
        };

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            webContextRunner
                    .withBean(I18nMessageLoader.class, () -> loader)
                    .run(context -> {
                        I18nTemplate template = context.getBean(I18nTemplate.class);
                        LocaleContextHolder.setLocale(Locale.US);

                        Callable<String> wrapped = AsyncContext.wrap((Callable<String>) () ->
                                template.getMessage("async.export.title"));
                        LocaleContextHolder.resetLocaleContext();

                        String asyncResult = executor.submit(wrapped).get(2, TimeUnit.SECONDS);
                        assertThat(asyncResult).isEqualTo("Async Export Report");

                        // 校验工作线程执行后语种上下文已清理
                        assertThat(executor.submit(LocaleContextHolder::getLocaleContext).get(2, TimeUnit.SECONDS))
                                .isNull();
                    });
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    @DisplayName("发布 I18nMessageRefreshEvent 自动联动刷新 EnumDictionaryRegistry 并保留未命中回退文案")
    void shouldAutoInvalidateEnumDictionaryRegistryOnI18nMessageRefreshEvent() {
        Map<String, Map<String, String>> backing = new ConcurrentHashMap<>();
        backing.put("default:en-US", new ConcurrentHashMap<>(Map.of(
                "enum.OrderStateEnum.CREATED", "Created"
        )));
        backing.put("default:zh-CN", new ConcurrentHashMap<>(Map.of(
                "enum.OrderStateEnum.CREATED", "已创建"
        )));

        I18nMessageLoader loader = (scope, locale) ->
                backing.getOrDefault(scope + ":" + DynamicMessageSource.toLocaleTag(locale), Map.of());

        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            I18nProperties props = new I18nProperties();
            DynamicMessageSource dynamicMessageSource = new DynamicMessageSource(
                    loader, io.github.atengk.boot.i18n.spi.I18nScopeResolver.single("default"), props);
            I18nTemplate i18nTemplate = new I18nTemplate(
                    dynamicMessageSource, props,
                    new io.github.atengk.boot.i18n.broadcaster.LocalI18nInvalidationBroadcaster(context));

            EnumDictionaryRegistry registry = new EnumDictionaryRegistry(new EnumDictionaryProperties(), dynamicMessageSource);
            registry.register(OrderStateEnum.class);
            context.registerBean(EnumDictionaryRegistry.class, () -> registry);
            context.refresh();

            // 预热缓存
            List<OptionItem<Object>> usBefore = registry.getOptions("orderState", Locale.US);
            assertThat(usBefore.get(0).getLabel()).isEqualTo("Created");
            assertThat(usBefore.get(1).getLabel()).isEqualTo("已取消");
            assertThat(registry.getOptions("orderState", Locale.SIMPLIFIED_CHINESE).get(0).getLabel())
                    .isEqualTo("已创建");

            // 更新动态译文并触发 en-US 失效广播（发布 I18nMessageRefreshEvent）
            backing.get("default:en-US").put("enum.OrderStateEnum.CREATED", "Order Created");
            backing.get("default:zh-CN").put("enum.OrderStateEnum.CREATED", "订单已创建");
            i18nTemplate.invalidate("default", Locale.US);

            // en-US 立即更新，CANCELLED 保持回退原 label；zh-CN 仍命中原缓存
            List<OptionItem<Object>> usAfter = registry.getOptions("orderState", Locale.US);
            assertThat(usAfter.get(0).getLabel()).isEqualTo("Order Created");
            assertThat(usAfter.get(1).getLabel()).isEqualTo("已取消");
            assertThat(registry.getOptions("orderState", Locale.SIMPLIFIED_CHINESE).get(0).getLabel())
                    .isEqualTo("已创建");
        }
    }

    @Test
    @DisplayName("ateng-boot-excel I18nHeadWriteHandler 无缝消费 DynamicMessageSource 翻译导出表头")
    void shouldTranslateExcelHeadersViaDynamicMessageSource() throws Exception {
        I18nMessageLoader loader = (scope, locale) -> {
            if (Locale.US.equals(locale)) {
                return Map.of("excel.user.name", "User Name");
            }
            return Map.of("excel.user.name", "用户姓名");
        };

        webContextRunner
                .withBean(I18nMessageLoader.class, () -> loader)
                .run(context -> {
                    DynamicMessageSource dms = context.getBean(DynamicMessageSource.class);
                    LocaleContextHolder.setLocale(Locale.US);

                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    FesodSheet.write(out, SampleExcelRow.class)
                            .registerWriteHandler(new I18nHeadWriteHandler(dms, Locale.US))
                            .sheet("Users")
                            .doWrite(List.of(new SampleExcelRow("Ateng")));

                    try (var wb = WorkbookFactory.create(new ByteArrayInputStream(out.toByteArray()))) {
                        String headerCell = wb.getSheetAt(0).getRow(0).getCell(0).getStringCellValue();
                        assertThat(headerCell).isEqualTo("User Name");
                    }
                });
    }

    @RestController
    static class SampleExceptionController {

        @GetMapping("/i18n-test/default-code")
        public Result<Void> defaultCode() {
            throw new BusinessException(CommonResultCode.BAD_REQUEST);
        }

        @GetMapping("/i18n-test/i18n-prefix")
        public Result<Void> i18nPrefix() {
            throw new BusinessException(403, "i18n:account.banned").withArgs("Ateng");
        }

        @GetMapping("/i18n-test/placeholder")
        public Result<Void> placeholder() {
            throw new BusinessException(409, "Failed: {i18n:order.locked:订单已锁定} / {i18n:order.unknown:默认补充}");
        }

        @GetMapping("/i18n-test/custom-dynamic")
        public Result<Void> customDynamic() {
            throw new BusinessException(403, "余额不足：当前剩余 5 元");
        }

        @PostMapping("/i18n-test/validate")
        public Result<Void> validate(@Valid @RequestBody ValidationPayload payload) {
            return Result.success();
        }
    }

    static class ValidationPayload {
        @NotBlank(message = "{i18n:user.name.required:用户名不能为空}")
        private String username;

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }
    }

    @Getter
    @AllArgsConstructor
    public enum OrderStateEnum implements IBaseEnum<Integer> {
        CREATED(1, "新建"),
        CANCELLED(2, "已取消");

        private final Integer code;
        private final String label;
    }

    public static class SampleExcelRow {
        @ExcelProperty("{i18n:excel.user.name:默认姓名}")
        private String name;

        public SampleExcelRow() {
        }

        public SampleExcelRow(String name) {
            this.name = name;
        }

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }
    }
}
