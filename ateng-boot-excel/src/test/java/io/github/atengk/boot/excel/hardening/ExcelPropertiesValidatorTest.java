package io.github.atengk.boot.excel.hardening;

import io.github.atengk.boot.excel.properties.ExcelProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.Errors;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link ExcelProperties} 纯 Spring {@code Validator} 启动期强校验对抗测试
 *
 * @author Ateng
 * @since 2026-12-26
 */
@DisplayName("ExcelProperties 启动期配置强校验测试")
class ExcelPropertiesValidatorTest {

    private static Errors validate(ExcelProperties props) {
        BeanPropertyBindingResult errors = new BeanPropertyBindingResult(props, "excelProperties");
        assertThat(props.supports(ExcelProperties.class)).isTrue();
        props.validate(props, errors);
        return errors;
    }

    @Test
    @DisplayName("默认配置对象应 100% 通过校验且零错误")
    void shouldPassDefaultProperties() {
        Errors errors = validate(new ExcelProperties());
        assertThat(errors.hasErrors()).isFalse();
    }

    @Test
    @DisplayName("非法核心批次与同步行数参数应精准报错")
    void shouldRejectInvalidCoreProperties() {
        ExcelProperties props = new ExcelProperties();
        props.setDefaultBatchSize(0);
        props.setMaxSyncRows(-1);

        Errors errors = validate(props);
        assertThat(errors.getFieldError("defaultBatchSize")).isNotNull();
        assertThat(errors.getFieldError("maxSyncRows")).isNotNull();
    }

    @Test
    @DisplayName("非法样式列宽上下限与流式分页上限应精准报错")
    void shouldRejectInvalidStyleAndStreamingProperties() {
        ExcelProperties props = new ExcelProperties();
        props.getStyle().setMinColumnWidth(50);
        props.getStyle().setMaxColumnWidth(20);
        props.getStyle().setPaddingColumnWidth(-1);
        props.getStreamingExport().setMaxRowsPerSheet(2_000_000);
        props.getStreamingExport().setDefaultPageSize(0);

        Errors errors = validate(props);
        assertThat(errors.getFieldError("style.minColumnWidth")).isNotNull();
        assertThat(errors.getFieldError("style.paddingColumnWidth")).isNotNull();
        assertThat(errors.getFieldError("streamingExport.maxRowsPerSheet")).isNotNull();
        assertThat(errors.getFieldError("streamingExport.defaultPageSize")).isNotNull();
    }

    @Test
    @DisplayName("非法安全护栏与 ZipBomb/图片/加密阈值参数应精准报错")
    void shouldRejectInvalidSecurityProperties() {
        ExcelProperties props = new ExcelProperties();
        props.getSecurity().setMinInflateRatio(1.5d);
        props.getSecurity().setMaxEntrySize(DataSize.ofBytes(-1));
        props.getSecurity().setMaxTextSize(-10L);
        props.getSecurity().setMaxUploadSize(DataSize.ofBytes(-1));
        props.getSecurity().setMaxSheetCount(-5);
        props.getSecurity().setCryptoTempThreshold(DataSize.ofBytes(-1));
        props.getSecurity().setImageConnectTimeout(Duration.ZERO);
        props.getSecurity().setImageReadTimeout(Duration.ofSeconds(-1));
        props.getSecurity().setMaxImageSize(DataSize.ofBytes(-1));

        Errors errors = validate(props);
        assertThat(errors.getFieldError("security.minInflateRatio")).isNotNull();
        assertThat(errors.getFieldError("security.maxEntrySize")).isNotNull();
        assertThat(errors.getFieldError("security.maxTextSize")).isNotNull();
        assertThat(errors.getFieldError("security.maxUploadSize")).isNotNull();
        assertThat(errors.getFieldError("security.maxSheetCount")).isNotNull();
        assertThat(errors.getFieldError("security.cryptoTempThreshold")).isNotNull();
        assertThat(errors.getFieldError("security.imageConnectTimeout")).isNotNull();
        assertThat(errors.getFieldError("security.imageReadTimeout")).isNotNull();
        assertThat(errors.getFieldError("security.maxImageSize")).isNotNull();
    }

    @Test
    @DisplayName("非法 CSV 字符集与分隔符配置应精准报错")
    void shouldRejectInvalidCsvProperties() {
        ExcelProperties props = new ExcelProperties();
        props.getCsv().setCharset("NOT-A-VALID-CHARSET");
        props.getCsv().setDelimiter("\n");

        Errors errors = validate(props);
        assertThat(errors.getFieldError("csv.charset")).isNotNull();
        assertThat(errors.getFieldError("csv.delimiter")).isNotNull();

        ExcelProperties multiChar = new ExcelProperties();
        multiChar.getCsv().setDelimiter("::");
        assertThat(validate(multiChar).getFieldError("csv.delimiter")).isNotNull();
    }

    @Test
    @DisplayName("非法异步导出线程池、LRU 上限与 Redis 含 CRLF 键前缀应精准报错")
    void shouldRejectInvalidAsyncAndRedisProperties() {
        ExcelProperties props = new ExcelProperties();
        props.getAsyncExport().setCorePoolSize(8);
        props.getAsyncExport().setMaxPoolSize(4);
        props.getAsyncExport().setQueueCapacity(-1);
        props.getAsyncExport().setMaxMemoryTasks(0);
        props.getAsyncExport().setRetentionPeriod(Duration.ZERO);
        props.getAsyncExport().setLeaseTimeout(Duration.ofSeconds(-5));
        props.getAsyncExport().getRedis().setKeyPrefix("bad\r\nprefix:");
        props.getAsyncExport().getRedis().setTtl(Duration.ZERO);
        props.getAsyncExport().getRedis().setCleanupBatchSize(0);

        Errors errors = validate(props);
        assertThat(errors.getFieldError("asyncExport.maxPoolSize")).isNotNull();
        assertThat(errors.getFieldError("asyncExport.queueCapacity")).isNotNull();
        assertThat(errors.getFieldError("asyncExport.maxMemoryTasks")).isNotNull();
        assertThat(errors.getFieldError("asyncExport.retentionPeriod")).isNotNull();
        assertThat(errors.getFieldError("asyncExport.leaseTimeout")).isNotNull();
        assertThat(errors.getFieldError("asyncExport.redis.keyPrefix")).isNotNull();
        assertThat(errors.getFieldError("asyncExport.redis.ttl")).isNotNull();
        assertThat(errors.getFieldError("asyncExport.redis.cleanupBatchSize")).isNotNull();
    }
}
