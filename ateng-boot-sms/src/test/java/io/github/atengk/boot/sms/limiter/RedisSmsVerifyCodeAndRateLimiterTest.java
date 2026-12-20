package io.github.atengk.boot.sms.limiter;

import io.github.atengk.boot.sms.exception.SmsRateLimitException;
import io.github.atengk.boot.sms.properties.SmsRateLimitProperties;
import io.github.atengk.boot.sms.repository.RedisSmsVerifyCodeRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Redis 分布式验证码仓储与限流器键隔离、独立 IP 阈值与配额回滚测试
 *
 * @author Ateng
 * @since 2026-12-07
 */
@DisplayName("Redis 验证码键隔离与独立 IP 限流回滚测试")
class RedisSmsVerifyCodeAndRateLimiterTest {

    @Test
    @DisplayName("RedisSmsVerifyCodeRepository 保持默认 Key 格式兼容并支持命名空间隔离")
    @SuppressWarnings("unchecked")
    void shouldIsolateRedisVerifyCodeKeysByNamespaceWhilePreservingDefault() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        HashOperations<String, Object, Object> hashOps = mock(HashOperations.class);
        when(redisTemplate.opsForHash()).thenReturn(hashOps);

        Clock fixedClock = Clock.fixed(Instant.parse("2026-12-07T00:00:00Z"), ZoneOffset.UTC);
        RedisSmsVerifyCodeRepository repo = new RedisSmsVerifyCodeRepository(redisTemplate, fixedClock);

        // 1. 默认无命名空间：保持原 Key ateng:sms:code:{phone}:{bizType}
        repo.save("13800138000", "login", "123456", Duration.ofMinutes(5), Duration.ofSeconds(60), 5);
        verify(hashOps).putAll(eq("ateng:sms:code:13800138000:login"), any(Map.class));
        verify(redisTemplate).expire("ateng:sms:code:13800138000:login", Duration.ofSeconds(300));

        // 2. 指定租户命名空间：生成隔离 Key ateng:sms:code:{namespace}:{phone}:{bizType}
        repo.save("tenant-alpha", "13800138000", "login", "654321", Duration.ofMinutes(5), Duration.ofSeconds(60), 5);
        verify(hashOps).putAll(eq("ateng:sms:code:tenant-alpha:13800138000:login"), any(Map.class));
        verify(redisTemplate).expire("ateng:sms:code:tenant-alpha:13800138000:login", Duration.ofSeconds(300));

        repo.remove("tenant-alpha", "13800138000", "login");
        verify(redisTemplate).delete("ateng:sms:code:tenant-alpha:13800138000:login");
    }

    @Test
    @DisplayName("RedisSmsRateLimiter 使用独立 IP 阈值并在 IP 拦截或显式回滚时执行 ZREM 退还配额")
    @SuppressWarnings("unchecked")
    void shouldEnforceSeparateIpThresholdsAndRollbackInRedisRateLimiter() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ZSetOperations<String, String> zSetOps = mock(ZSetOperations.class);
        when(redisTemplate.opsForZSet()).thenReturn(zSetOps);

        SmsRateLimitProperties props = new SmsRateLimitProperties();
        props.setPerMinute(1);
        props.setPerHour(5);
        props.setPerDay(10);
        props.setIpEnabled(true);
        props.setIpPerMinute(25);
        props.setIpPerHour(120);
        props.setIpPerDay(400);

        RedisSmsRateLimiter limiter = new RedisSmsRateLimiter(redisTemplate, props);

        // 1. 验证手机号与 IP 分别传入各自的阈值参数，且允许成功返回可回滚凭证
        when(redisTemplate.execute(any(RedisScript.class), anyList(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(1L, 1L);

        SmsRateLimitPermit permit = limiter.acquireWithPermit("verify:tenant-a", "13800138000", "203.0.113.10");
        assertThat(permit.getEntries()).hasSize(2);
        assertThat(permit.getEntries().get(0).key()).isEqualTo("ateng:sms:rate:verify:tenant-a:13800138000");
        assertThat(permit.getEntries().get(1).key()).isEqualTo("ateng:sms:rate:verify:tenant-a:ip:203.0.113.10");

        verify(redisTemplate).execute(
                any(RedisScript.class),
                eq(List.of("ateng:sms:rate:verify:tenant-a:13800138000")),
                anyString(), anyString(), anyString(), anyString(),
                eq("1"), eq("5"), eq("10"), anyString()
        );
        verify(redisTemplate).execute(
                any(RedisScript.class),
                eq(List.of("ateng:sms:rate:verify:tenant-a:ip:203.0.113.10")),
                anyString(), anyString(), anyString(), anyString(),
                eq("25"), eq("120"), eq("400"), anyString()
        );

        // 回滚凭证应精准 ZREM 手机号与 IP 两条 memberId
        limiter.rollback(permit);
        verify(zSetOps).remove("ateng:sms:rate:verify:tenant-a:13800138000", permit.getEntries().get(0).memberId());
        verify(zSetOps).remove("ateng:sms:rate:verify:tenant-a:ip:203.0.113.10", permit.getEntries().get(1).memberId());

        // 2. 验证 IP 维度被拦截 (-1L) 时自动 ZREM 回滚刚才预扣的手机号记录
        when(redisTemplate.execute(any(RedisScript.class), eq(List.of("ateng:sms:rate:verify:13800138001")),
                any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(1L);
        when(redisTemplate.execute(any(RedisScript.class), eq(List.of("ateng:sms:rate:verify:ip:203.0.113.11")),
                any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(-1L);

        assertThatThrownBy(() -> limiter.acquireWithPermit("verify", "13800138001", "203.0.113.11"))
                .isInstanceOf(SmsRateLimitException.class);
        verify(zSetOps).remove(eq("ateng:sms:rate:verify:13800138001"), anyString());
    }
}
