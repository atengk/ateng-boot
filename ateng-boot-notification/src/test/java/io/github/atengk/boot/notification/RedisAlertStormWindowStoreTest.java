package io.github.atengk.boot.notification;

import io.github.atengk.boot.notification.alert.AlertContext;
import io.github.atengk.boot.notification.alert.AlertStormSuppressor;
import io.github.atengk.boot.notification.alert.RedisAlertStormWindowStore;
import io.github.atengk.boot.notification.exception.NotificationException;
import io.github.atengk.boot.notification.exception.NotificationResultCode;
import io.github.atengk.boot.notification.model.NotificationSendResult;
import io.github.atengk.boot.notification.model.Platform;
import io.github.atengk.boot.notification.properties.NotificationAlertProperties;
import io.github.atengk.boot.notification.template.NotificationTemplate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 基于 Redis 原子 Lua 的分布式防告警风暴窗口协同器单元测试
 *
 * @author Ateng
 * @since 2026-12-10
 */
@DisplayName("RedisAlertStormWindowStore 分布式防风暴测试")
class RedisAlertStormWindowStoreTest {

    @Test
    @DisplayName("验证 Hash Tag 双键生成、Leader 抢窗、拦截累加与到期原子拉取汇总")
    @SuppressWarnings("unchecked")
    void testDistributedLeaderAcquireAndWindowDrain() throws Exception {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        NotificationAlertProperties props = new NotificationAlertProperties();
        props.setDistributed(true);
        props.setSuppressWindow(Duration.ofMillis(120));
        props.setRedisKeyPrefix("test:storm:");

        RedisAlertStormWindowStore store = new RedisAlertStormWindowStore(redisTemplate, props);
        assertEquals("test:storm:{fp-dist-1}:active", store.buildActiveKey("fp-dist-1"));
        assertEquals("test:storm:{fp-dist-1}:counts", store.buildCountsKey("fp-dist-1"));

        // 首次调用返回 1L (Leader)，二次调用返回 0L (Suppressed)，到期 drain 返回 4L
        when(redisTemplate.execute(any(RedisScript.class), anyList(), anyString(), anyString(), anyString()))
                .thenReturn(1L, 0L);
        when(redisTemplate.execute(any(RedisScript.class), anyList(), anyString()))
                .thenReturn(4L);

        NotificationTemplate mockTemplate = mock(NotificationTemplate.class);
        when(mockTemplate.send(anyString(), any()))
                .thenReturn(NotificationSendResult.success("m1", "ops", Platform.WECOM, Duration.ZERO, "ok"));
        when(mockTemplate.sendAsync(anyString(), any()))
                .thenReturn(CompletableFuture.completedFuture(
                        NotificationSendResult.success("m2", "ops", Platform.WECOM, Duration.ZERO, "ok")));

        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.initialize();

        try {
            AlertStormSuppressor suppressor = new AlertStormSuppressor(mockTemplate, props, scheduler, store);
            AlertContext ctx = AlertContext.builder()
                    .fingerprint("fp-dist-1")
                    .channel("ops")
                    .title("分布式网关故障")
                    .methodSignature("PayService#pay")
                    .exceptionClassName("java.lang.RuntimeException")
                    .exceptionMessage("timeout")
                    .traceId("trace-dist-1")
                    .occurrenceTime(LocalDateTime.now())
                    .build();

            assertTrue(suppressor.processAlert(ctx), "首次异常应竞选为 Leader 并触发首发告警");
            assertFalse(suppressor.processAlert(ctx), "后续重复异常应在窗口内被静默拦截");

            // 等待窗口期满自动拉取 Redis 计数 4 并发送汇总卡片
            TimeUnit.MILLISECONDS.sleep(300);
            verify(mockTemplate, times(1)).send(eq("ops"), any());
            verify(mockTemplate, times(1)).sendAsync(eq("ops"), any());
        } finally {
            scheduler.destroy();
        }
    }

    @Test
    @DisplayName("验证 fail-open-on-redis-error=true 时降级单机内存抑制与 false 时快速失败")
    void testRedisErrorFailOpenAndFailClosed() {
        NotificationTemplate mockTemplate = mock(NotificationTemplate.class);
        when(mockTemplate.send(anyString(), any()))
                .thenReturn(NotificationSendResult.success("m1", "ops", Platform.WECOM, Duration.ZERO, "ok"));

        StringRedisTemplate brokenRedis = mock(StringRedisTemplate.class);
        when(brokenRedis.execute(any(RedisScript.class), anyList(), any(), any(), any()))
                .thenThrow(new RuntimeException("redis unavailable"));

        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.initialize();

        try {
            AlertContext ctx = AlertContext.builder()
                    .fingerprint("fp-fallback")
                    .channel("ops")
                    .title("测试异常")
                    .methodSignature("Demo#run")
                    .exceptionClassName("java.lang.IllegalStateException")
                    .traceId("trace-fb-1")
                    .occurrenceTime(LocalDateTime.now())
                    .build();

            // 1. failOpen=true：平滑降级至单机内存抑制（首发 true，二次 false）
            NotificationAlertProperties openProps = new NotificationAlertProperties();
            openProps.setDistributed(true);
            openProps.setFailOpenOnRedisError(true);
            RedisAlertStormWindowStore openStore = new RedisAlertStormWindowStore(brokenRedis, openProps);
            AlertStormSuppressor openSuppressor = new AlertStormSuppressor(mockTemplate, openProps, scheduler, openStore);

            assertTrue(openSuppressor.processAlert(ctx));
            assertFalse(openSuppressor.processAlert(ctx));
            assertEquals(1, openSuppressor.getActiveWindowsCount());
            openSuppressor.reset();

            // 2. failOpen=false：抛出受控 NotificationException(5710)
            NotificationAlertProperties closedProps = new NotificationAlertProperties();
            closedProps.setDistributed(true);
            closedProps.setFailOpenOnRedisError(false);
            RedisAlertStormWindowStore closedStore = new RedisAlertStormWindowStore(brokenRedis, closedProps);
            AlertStormSuppressor closedSuppressor = new AlertStormSuppressor(mockTemplate, closedProps, scheduler, closedStore);

            NotificationException ex = assertThrows(NotificationException.class, () -> closedSuppressor.processAlert(ctx));
            assertEquals(NotificationResultCode.NOTIFICATION_CIRCUIT_BROKEN, ex.getResultCode());
        } finally {
            scheduler.destroy();
        }
    }
}
