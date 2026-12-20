package io.github.atengk.boot.excel.listener;

import io.github.atengk.boot.core.util.SpringUtil;
import io.github.atengk.boot.excel.model.ImportUserVO;
import io.github.atengk.boot.excel.util.ExcelUtil;
import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;
import jakarta.validation.Validator;
import org.apache.fesod.sheet.FesodSheet;
import org.apache.fesod.sheet.annotation.ExcelProperty;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 验证 BatchValidationListener 在 Spring 上下文切换、销毁与降级 JSR-303 兜底时的 Validator 生命周期安全性
 *
 * @author Ateng
 * @since 2026-12-18
 */
class BatchValidationListenerSpringLifecycleTest {

    @AfterEach
    void tearDown() {
        SpringUtil.clear();
    }

    @Test
    @DisplayName("早期 Spring 上下文关闭并切换至新上下文后，BatchValidationListener 不应继续持有已销毁容器 Validator")
    void shouldSwitchToActiveSpringValidatorAndFallbackWhenContextClosed() {
        byte[] sampleBytes = exportSampleRows(List.of(
                new ContextTaggedRow("alpha-ok"),
                new ContextTaggedRow("bad-row")
        ));

        try (AnnotationConfigApplicationContext contextA = new AnnotationConfigApplicationContext(ContextAConfig.class)) {
            BatchValidationListener<ContextTaggedRow> listenerA = new BatchValidationListener<>(ContextTaggedRow.class);
            FesodSheet.read(new ByteArrayInputStream(sampleBytes), ContextTaggedRow.class, listenerA).sheet().doRead();
            assertThat(listenerA.getValidDataList()).extracting(ContextTaggedRow::getCode).containsExactly("alpha-ok");
            assertThat(listenerA.getErrorList()).hasSize(1);
        }

        // 上下文 A 已关闭后未显式调用 SpringUtil.clear()：应自动检测非活跃上下文并平滑降级至纯 JSR-303 兜底校验器
        byte[] userBytes = exportUserRows(List.of(
                ImportUserVO.builder().name("张三").phone("13800138000").age(25).email("ok@test.com").build(),
                ImportUserVO.builder().name("").phone("bad").age(25).email("ok@test.com").build()
        ));
        BatchValidationListener<ImportUserVO> fallbackListener = new BatchValidationListener<>(ImportUserVO.class);
        FesodSheet.read(new ByteArrayInputStream(userBytes), ImportUserVO.class, fallbackListener).sheet().doRead();
        assertThat(fallbackListener.getValidDataList()).hasSize(1);
        assertThat(fallbackListener.getErrorList()).hasSize(2);

        // 切换至新的活跃上下文 B：应动态获取 B 容器中的 Validator 与注入依赖，而不是复用已销毁的 A
        byte[] sampleBytesB = exportSampleRows(List.of(
                new ContextTaggedRow("beta-ok"),
                new ContextTaggedRow("alpha-ok")
        ));
        try (AnnotationConfigApplicationContext contextB = new AnnotationConfigApplicationContext(ContextBConfig.class)) {
            BatchValidationListener<ContextTaggedRow> listenerB = new BatchValidationListener<>(ContextTaggedRow.class);
            FesodSheet.read(new ByteArrayInputStream(sampleBytesB), ContextTaggedRow.class, listenerB).sheet().doRead();
            assertThat(listenerB.getValidDataList()).extracting(ContextTaggedRow::getCode).containsExactly("beta-ok");
            assertThat(listenerB.getErrorList()).hasSize(1);
        }
    }

    private static byte[] exportSampleRows(List<ContextTaggedRow> rows) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ExcelUtil.export(out, rows, ContextTaggedRow.class);
        return out.toByteArray();
    }

    private static byte[] exportUserRows(List<ImportUserVO> rows) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ExcelUtil.export(out, rows, ImportUserVO.class);
        return out.toByteArray();
    }

    @Configuration
    static class ContextAConfig {
        @Bean
        SpringUtil springUtil() {
            return new SpringUtil();
        }

        @Bean
        PrefixRuleService prefixRuleService() {
            return new PrefixRuleService("alpha-");
        }

        @Bean
        Validator validator() {
            return new LocalValidatorFactoryBean();
        }
    }

    @Configuration
    static class ContextBConfig {
        @Bean
        SpringUtil springUtil() {
            return new SpringUtil();
        }

        @Bean
        PrefixRuleService prefixRuleService() {
            return new PrefixRuleService("beta-");
        }

        @Bean
        Validator validator() {
            return new LocalValidatorFactoryBean();
        }
    }

    record PrefixRuleService(String requiredPrefix) {
    }

    @Target(ElementType.FIELD)
    @Retention(RetentionPolicy.RUNTIME)
    @Constraint(validatedBy = SpringPrefixValidator.class)
    @interface SpringPrefixValid {
        String message() default "前缀不匹配";
        Class<?>[] groups() default {};
        Class<? extends Payload>[] payload() default {};
    }

    public static class SpringPrefixValidator implements ConstraintValidator<SpringPrefixValid, String> {

        private final PrefixRuleService prefixRuleService;

        @Autowired
        public SpringPrefixValidator(PrefixRuleService prefixRuleService) {
            this.prefixRuleService = prefixRuleService;
        }

        @Override
        public boolean isValid(String value, ConstraintValidatorContext context) {
            return value != null && value.startsWith(prefixRuleService.requiredPrefix());
        }
    }

    public static class ContextTaggedRow {
        @ExcelProperty("编码")
        @SpringPrefixValid
        private String code;

        public ContextTaggedRow() {
        }

        public ContextTaggedRow(String code) {
            this.code = code;
        }

        public String getCode() {
            return code;
        }

        public void setCode(String code) {
            this.code = code;
        }
    }
}
