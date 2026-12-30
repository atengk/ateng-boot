package io.github.atengk.boot.redis.properties;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.BeanPropertyBindingResult;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * RedisProperties 全局键前缀幂等合成规则与纯 Spring Validator 启动期校验单元测试
 *
 * @author Ateng
 * @since 2026-11-13
 */
@DisplayName("RedisProperties 单元测试")
class RedisPropertiesTest {

    @Test
    @DisplayName("normalizePrefix: 空白返回空串，非空去除首尾空格并自动补齐末尾冒号")
    void testNormalizePrefix() {
        assertThat(RedisProperties.normalizePrefix(null)).isEmpty();
        assertThat(RedisProperties.normalizePrefix("")).isEmpty();
        assertThat(RedisProperties.normalizePrefix("   ")).isEmpty();
        assertThat(RedisProperties.normalizePrefix("prod")).isEqualTo("prod:");
        assertThat(RedisProperties.normalizePrefix("  prod  ")).isEqualTo("prod:");
        assertThat(RedisProperties.normalizePrefix("prod:")).isEqualTo("prod:");
        assertThat(RedisProperties.normalizePrefix("  prod:  ")).isEqualTo("prod:");
    }

    @Test
    @DisplayName("buildKey(rawKey): 覆盖空前缀、带冒号、不带冒号、幂等防重与近似前缀边界")
    void testBuildKeySingleArg() {
        RedisProperties properties = new RedisProperties();

        assertThat(properties.buildKey(null)).isNull();
        assertThat(properties.buildKey("order:1")).isEqualTo("order:1");

        properties.setKeyPrefix("prod");
        assertThat(properties.buildKey("order:1")).isEqualTo("prod:order:1");
        assertThat(properties.buildKey("prod:order:1")).isEqualTo("prod:order:1");
        assertThat(properties.buildKey("product:1")).isEqualTo("prod:product:1");

        properties.setKeyPrefix("  app:  ");
        assertThat(properties.buildKey("user:100")).isEqualTo("app:user:100");
        assertThat(properties.buildKey("app:user:100")).isEqualTo("app:user:100");
        assertThat(properties.buildKey("sys-dict::")).isEqualTo("app:sys-dict::");
    }

    @Test
    @DisplayName("buildKey(modulePrefix, rawKey): 覆盖空前缀、幂等去重以及 rawKey 恰等于 global 的边界")
    void testBuildKeyWithModulePrefix() {
        RedisProperties properties = new RedisProperties();

        assertThat(properties.buildKey("lock", "order:1")).isEqualTo("lock:order:1");
        assertThat(properties.buildKey("lock", "lock:order:1")).isEqualTo("lock:order:1");
        assertThat(properties.buildKey("", "order:1")).isEqualTo("order:1");

        properties.setKeyPrefix("prod");
        assertThat(properties.buildKey("lock", "order:1")).isEqualTo("prod:lock:order:1");
        assertThat(properties.buildKey("lock", "lock:order:1")).isEqualTo("prod:lock:order:1");
        assertThat(properties.buildKey("lock:", "prod:lock:order:1")).isEqualTo("prod:lock:order:1");
        assertThat(properties.buildKey("lock:", "prod:order:1")).isEqualTo("prod:lock:order:1");
        // rawKey 恰好等于全局前缀时必须保留模块前缀，不得跳过模块隔离
        assertThat(properties.buildKey("lock:", "prod:")).isEqualTo("prod:lock:");

        properties.setKeyPrefix("sample:");
        assertThat(properties.buildKey("lock:cache:", "sample:user:1")).isEqualTo("sample:lock:cache:user:1");
        assertThat(properties.buildKey("bloom:", "bloom:blacklist")).isEqualTo("sample:bloom:blacklist");
        assertThat(properties.buildKey("idemp", ":pay:99")).isEqualTo("sample:idemp:pay:99");
    }

    @Test
    @DisplayName("Spring 原生 Validator: 默认配置 0 错误，非法配置全部精准拦截")
    void testSpringNativeValidator() {
        RedisProperties valid = new RedisProperties();
        assertThat(valid.supports(RedisProperties.class)).isTrue();
        BeanPropertyBindingResult okErrors = new BeanPropertyBindingResult(valid, "redisProperties");
        valid.validate(valid, okErrors);
        assertThat(okErrors.hasErrors()).isFalse();

        RedisProperties invalid = new RedisProperties();
        invalid.getLock().setWaitTime(Duration.ofSeconds(-1));
        invalid.getLock().setMaxMultiLockKeys(0);
        invalid.getRedisson().setConnectionPoolSize(8);
        invalid.getRedisson().setConnectionMinimumIdleSize(16);
        invalid.getRedisson().setReadMode("INVALID_MODE");
        invalid.getIdempotent().setDefaultExpire(Duration.ZERO);
        invalid.getIdempotent().setMaxResultSize(DataSize.ofBytes(0));
        invalid.getSemaphore().setDefaultLeaseTime(Duration.ZERO);
        invalid.getRatelimit().setMaxAcquireWait(Duration.ofMillis(-5));
        invalid.getBloom().setWarnThreshold(1.5);
        invalid.getStream().setMaxDeliveryCount(0);
        invalid.getPubSub().setConcurrency(0);
        invalid.getScript().setMaxCacheSize(0);

        BeanPropertyBindingResult errors = new BeanPropertyBindingResult(invalid, "redisProperties");
        invalid.validate(invalid, errors);
        assertThat(errors.getErrorCount()).isGreaterThanOrEqualTo(12);
    }
}
