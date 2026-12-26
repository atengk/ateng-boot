package io.github.atengk.boot.redis.lock.template;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.redis.lock.enums.LockMode;
import io.github.atengk.boot.redis.properties.RedisProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RLock;
import org.redisson.api.RReadWriteLock;
import org.redisson.api.RedissonClient;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 编程式分布式锁执行模板单元测试
 *
 * @author Ateng
 * @since 2026-10-16
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("DistributedLockTemplate 单元测试")
class DistributedLockTemplateTest {

    @Mock
    private RedissonClient redissonClient;

    @Mock
    private RLock rLock;

    private RedisProperties redisProperties;
    private DistributedLockTemplate lockTemplate;

    @BeforeEach
    void setUp() {
        redisProperties = new RedisProperties();
        redisProperties.getLock().setPrefix("lock:");
        redisProperties.getLock().setWaitTime(Duration.ofMillis(3000));
        redisProperties.getLock().setLeaseTime(Duration.ofMillis(-1));
        redisProperties.getLock().setSlowThreshold(Duration.ofMillis(5000));

        lockTemplate = new DistributedLockTemplate(redissonClient, redisProperties);
    }

    @Test
    @DisplayName("execute(supplier): 正常加锁执行并安全释放")
    void execute_supplier_success() throws Throwable {
        when(redissonClient.getLock("lock:order:1001")).thenReturn(rLock);
        when(rLock.tryLock(3000L, TimeUnit.MILLISECONDS)).thenReturn(true);
        when(rLock.isHeldByCurrentThread()).thenReturn(true);

        String result = lockTemplate.execute("order:1001", () -> "SUCCESS");

        assertThat(result).isEqualTo("SUCCESS");
        verify(rLock).tryLock(3000L, TimeUnit.MILLISECONDS);
        verify(rLock).unlock();
    }

    @Test
    @DisplayName("execute(action): 正常无返回值代码块加锁执行并安全释放")
    void execute_action_success() throws Throwable {
        when(redissonClient.getLock("lock:order:1002")).thenReturn(rLock);
        when(rLock.tryLock(3000L, TimeUnit.MILLISECONDS)).thenReturn(true);
        when(rLock.isHeldByCurrentThread()).thenReturn(true);

        AtomicBoolean executed = new AtomicBoolean(false);
        lockTemplate.execute("order:1002", () -> executed.set(true));

        assertThat(executed.get()).isTrue();
        verify(rLock).tryLock(3000L, TimeUnit.MILLISECONDS);
        verify(rLock).unlock();
    }

    @Test
    @DisplayName("execute: 闭包内抛出 BusinessException 时原样透传且安全释放锁")
    void execute_businessException_propagated() throws Throwable {
        when(redissonClient.getLock("lock:order:1003")).thenReturn(rLock);
        when(rLock.tryLock(3000L, TimeUnit.MILLISECONDS)).thenReturn(true);
        when(rLock.isHeldByCurrentThread()).thenReturn(true);

        assertThatThrownBy(() -> lockTemplate.execute("order:1003", () -> {
            throw new BusinessException(CommonResultCode.BAD_REQUEST.getCode(), "库存不足");
        }))
                .isInstanceOf(BusinessException.class)
                .hasMessage("库存不足");

        verify(rLock).unlock();
    }

    @Test
    @DisplayName("execute: 闭包内抛出 CheckedException 时透传且安全释放锁")
    void execute_checkedException_propagated() throws Throwable {
        when(redissonClient.getLock("lock:order:1004")).thenReturn(rLock);
        when(rLock.tryLock(3000L, TimeUnit.MILLISECONDS)).thenReturn(true);
        when(rLock.isHeldByCurrentThread()).thenReturn(true);

        assertThatThrownBy(() -> lockTemplate.execute("order:1004", () -> {
            throw new IOException("网络不可达");
        }))
                .isInstanceOf(IOException.class)
                .hasMessage("网络不可达");

        verify(rLock).unlock();
    }

    @Test
    @DisplayName("execute: 争锁超时快速失败抛出 HTTP 429 异常")
    void execute_timeout_throwsBusinessException() throws Throwable {
        when(redissonClient.getLock("lock:order:1005")).thenReturn(rLock);
        when(rLock.tryLock(3000L, TimeUnit.MILLISECONDS)).thenReturn(false);

        assertThatThrownBy(() -> lockTemplate.execute("order:1005", () -> "RESULT"))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", CommonResultCode.TOO_MANY_REQUESTS.getCode());

        verify(rLock, never()).unlock();
    }

    @Test
    @DisplayName("execute: 争锁超时触发降级回调")
    void execute_timeout_executesFallback() throws Throwable {
        when(redissonClient.getLock("lock:order:1006")).thenReturn(rLock);
        when(rLock.tryLock(3000L, TimeUnit.MILLISECONDS)).thenReturn(false);

        String result = lockTemplate.execute("order:1006",
                () -> "PRIMARY",
                () -> "FALLBACK"
        );

        assertThat(result).isEqualTo("FALLBACK");
        verify(rLock, never()).unlock();
    }

    @Test
    @DisplayName("tryExecute: 争锁成功返回 true，争锁失败返回 false（默认 0 等待即时试探）")
    void tryExecute_success_and_failure() throws Throwable {
        when(redissonClient.getLock("lock:job:1")).thenReturn(rLock);
        when(rLock.tryLock(0L, TimeUnit.MILLISECONDS)).thenReturn(true);
        when(rLock.isHeldByCurrentThread()).thenReturn(true);

        AtomicBoolean executed = new AtomicBoolean(false);
        boolean success = lockTemplate.tryExecute("job:1", () -> executed.set(true));

        assertThat(success).isTrue();
        assertThat(executed.get()).isTrue();
        verify(rLock).unlock();

        when(rLock.tryLock(0L, TimeUnit.MILLISECONDS)).thenReturn(false);
        boolean failure = lockTemplate.tryExecute("job:1", () -> executed.set(false));
        assertThat(failure).isFalse();
    }

    @Test
    @DisplayName("execute: 指定明确租约时间时不激活看门狗")
    void execute_explicit_leaseTime() throws Throwable {
        when(redissonClient.getLock("lock:order:1007")).thenReturn(rLock);
        when(rLock.tryLock(1000L, 5000L, TimeUnit.MILLISECONDS)).thenReturn(true);
        when(rLock.isHeldByCurrentThread()).thenReturn(true);

        String result = lockTemplate.execute("order:1007", LockMode.REENTRANT, 1000L, 5000L, TimeUnit.MILLISECONDS, () -> "OK");

        assertThat(result).isEqualTo("OK");
        verify(rLock).tryLock(1000L, 5000L, TimeUnit.MILLISECONDS);
        verify(rLock).unlock();
    }

    @Test
    @DisplayName("execute: 安全释放防御当前线程非持锁时不调用 unlock()")
    void execute_safeUnlock_defense() throws Throwable {
        when(redissonClient.getLock("lock:order:1008")).thenReturn(rLock);
        when(rLock.tryLock(3000L, TimeUnit.MILLISECONDS)).thenReturn(true);
        when(rLock.isHeldByCurrentThread()).thenReturn(false);

        String result = lockTemplate.execute("order:1008", () -> "OK");

        assertThat(result).isEqualTo("OK");
        verify(rLock, never()).unlock();
    }

    @Test
    @DisplayName("execute: 支持多键联锁与四阶模式")
    void execute_multiKeys_and_modes() throws Throwable {
        when(redissonClient.getFairLock("lock:fair:1")).thenReturn(rLock);
        when(rLock.tryLock(3000L, TimeUnit.MILLISECONDS)).thenReturn(true);
        when(rLock.isHeldByCurrentThread()).thenReturn(true);

        lockTemplate.execute(List.of("fair:1"), LockMode.FAIR, 3000L, -1L, TimeUnit.MILLISECONDS, () -> "FAIR_OK");
        verify(redissonClient).getFairLock("lock:fair:1");

        RReadWriteLock rwLock = mock(RReadWriteLock.class);
        when(redissonClient.getReadWriteLock("lock:rw:1")).thenReturn(rwLock);
        when(rwLock.readLock()).thenReturn(rLock);
        lockTemplate.execute(List.of("rw:1"), LockMode.READ, 3000L, -1L, TimeUnit.MILLISECONDS, () -> "READ_OK");
        verify(rwLock).readLock();

        when(rwLock.writeLock()).thenReturn(rLock);
        lockTemplate.execute(List.of("rw:1"), LockMode.WRITE, 3000L, -1L, TimeUnit.MILLISECONDS, () -> "WRITE_OK");
        verify(rwLock).writeLock();

        RLock lock1 = mock(RLock.class);
        RLock lock2 = mock(RLock.class);
        RLock multiLock = mock(RLock.class);
        when(redissonClient.getLock("lock:k1")).thenReturn(lock1);
        when(redissonClient.getLock("lock:k2")).thenReturn(lock2);
        when(redissonClient.getMultiLock(lock1, lock2)).thenReturn(multiLock);
        when(multiLock.tryLock(3000L, TimeUnit.MILLISECONDS)).thenReturn(true);
        when(multiLock.isHeldByCurrentThread()).thenReturn(true);

        lockTemplate.execute(List.of("k1", "k2"), LockMode.REENTRANT, 3000L, -1L, TimeUnit.MILLISECONDS, () -> "MULTI_OK");
        verify(redissonClient).getMultiLock(lock1, lock2);
        verify(multiLock).unlock();
    }

    @Test
    @DisplayName("execute: 支持传入自定义前缀且与全局前缀正确拼接")
    void execute_custom_prefix() throws Throwable {
        when(redissonClient.getLock("custom:order:1009")).thenReturn(rLock);
        when(rLock.tryLock(3000L, TimeUnit.MILLISECONDS)).thenReturn(true);
        when(rLock.isHeldByCurrentThread()).thenReturn(true);

        String result = lockTemplate.execute(List.of("order:1009"), "custom:", LockMode.REENTRANT, 3000L, -1L, TimeUnit.MILLISECONDS, null, () -> "CUSTOM_OK", null);

        assertThat(result).isEqualTo("CUSTOM_OK");
        verify(redissonClient).getLock("custom:order:1009");
        verify(rLock).unlock();
    }

    @Test
    @DisplayName("tryExecute: 默认试探锁应当使用 0 等待即时非阻塞语义")
    void tryExecute_immediate_non_blocking() throws Throwable {
        when(redissonClient.getLock("lock:order:try1")).thenReturn(rLock);
        when(rLock.tryLock(0L, TimeUnit.MILLISECONDS)).thenReturn(true);
        when(rLock.isHeldByCurrentThread()).thenReturn(true);

        AtomicBoolean executed = new AtomicBoolean(false);
        boolean success = lockTemplate.tryExecute("order:try1", () -> executed.set(true));

        assertThat(success).isTrue();
        assertThat(executed.get()).isTrue();
        verify(rLock).tryLock(0L, TimeUnit.MILLISECONDS);
        verify(rLock).unlock();
    }

    @Test
    @DisplayName("execute: 多键联锁自动对重复键去重")
    void execute_multiKeys_deduplication() throws Throwable {
        when(redissonClient.getLock("lock:same_key")).thenReturn(rLock);
        when(rLock.tryLock(3000L, TimeUnit.MILLISECONDS)).thenReturn(true);
        when(rLock.isHeldByCurrentThread()).thenReturn(true);

        lockTemplate.execute(List.of("same_key", "same_key"), LockMode.REENTRANT, 3000L, -1L, TimeUnit.MILLISECONDS, () -> "DEDUP_OK");

        verify(redissonClient, times(1)).getLock("lock:same_key");
        verify(rLock).unlock();
    }

    @Test
    @DisplayName("execute: 全局配置 Duration 5s 默认按毫秒无损换算")
    void execute_defaultDurationConfig() throws Throwable {
        RedisProperties customProps = new RedisProperties();
        customProps.getLock().setWaitTime(Duration.ofSeconds(5));
        customProps.getLock().setLeaseTime(Duration.ofMillis(-1));
        DistributedLockTemplate template = new DistributedLockTemplate(redissonClient, customProps);

        when(redissonClient.getLock("lock:sec:1")).thenReturn(rLock);
        when(rLock.tryLock(5000L, TimeUnit.MILLISECONDS)).thenReturn(true);
        when(rLock.isHeldByCurrentThread()).thenReturn(true);

        String result = template.execute("sec:1", () -> "OK_SEC");
        assertThat(result).isEqualTo("OK_SEC");
        verify(rLock).tryLock(5000L, TimeUnit.MILLISECONDS);
        verify(rLock).unlock();
    }

    @Test
    @DisplayName("execute: 亚秒级 Duration 按毫秒无损换算，防止精度截断")
    void execute_subSecondDurationWithoutTruncation() throws Throwable {
        RedisProperties customProps = new RedisProperties();
        customProps.getLock().setWaitTime(Duration.ofMillis(500));
        customProps.getLock().setLeaseTime(Duration.ofMillis(-1));
        DistributedLockTemplate template = new DistributedLockTemplate(redissonClient, customProps);

        when(redissonClient.getLock("lock:sub:1")).thenReturn(rLock);
        when(rLock.tryLock(500L, TimeUnit.MILLISECONDS)).thenReturn(true);
        when(rLock.isHeldByCurrentThread()).thenReturn(true);

        String result = template.execute("sub:1", () -> "OK_SUB");
        assertThat(result).isEqualTo("OK_SUB");
        verify(rLock).tryLock(500L, TimeUnit.MILLISECONDS);
        verify(rLock).unlock();
    }

    @Test
    @DisplayName("LockProperties: 强类型 Duration 默认值与配置生效验证")
    void lockProperties_strongTypedDuration() {
        RedisProperties.LockProperties lock = new RedisProperties.LockProperties();
        assertThat(lock.getWaitTime()).isEqualTo(Duration.ofSeconds(3));
        assertThat(lock.getLeaseTime()).isEqualTo(Duration.ofMillis(-1));
        assertThat(lock.getSlowThreshold()).isEqualTo(Duration.ofMillis(3000L));

        lock.setWaitTime(Duration.ofSeconds(15));
        lock.setLeaseTime(Duration.ofSeconds(25));
        lock.setSlowThreshold(Duration.ofMillis(500));

        assertThat(lock.getWaitTime()).isEqualTo(Duration.ofSeconds(15));
        assertThat(lock.getLeaseTime()).isEqualTo(Duration.ofSeconds(25));
        assertThat(lock.getSlowThreshold()).isEqualTo(Duration.ofMillis(500));
    }

    @Test
    @DisplayName("execute: 多键联锁对乱序键进行字典序升序排序防止 AB-BA 死锁")
    void execute_multiKeys_sortedDictionaryOrder() throws Throwable {
        RLock lockA = mock(RLock.class);
        RLock lockB = mock(RLock.class);
        RLock lockC = mock(RLock.class);
        RLock multiLock = mock(RLock.class);
        when(redissonClient.getLock("lock:A")).thenReturn(lockA);
        when(redissonClient.getLock("lock:B")).thenReturn(lockB);
        when(redissonClient.getLock("lock:C")).thenReturn(lockC);
        when(redissonClient.getMultiLock(lockA, lockB, lockC)).thenReturn(multiLock);
        when(multiLock.tryLock(eq(2000L), eq(5000L), eq(TimeUnit.MILLISECONDS))).thenReturn(true);
        when(multiLock.isHeldByCurrentThread()).thenReturn(true);

        // 故意乱序传入 C, A, B
        String res = lockTemplate.execute(List.of("C", "A", "B"), LockMode.REENTRANT,
                Duration.ofSeconds(2), Duration.ofSeconds(5), () -> "SORTED_OK");

        assertThat(res).isEqualTo("SORTED_OK");
        // 校验底层 MultiLock 获得的锁数组严格按 A, B, C 字典序排列
        verify(redissonClient).getMultiLock(lockA, lockB, lockC);
        verify(multiLock).unlock();
    }

    @Test
    @DisplayName("execute: Duration 强类型重载加锁执行与负数防御校验")
    void execute_durationOverloadsAndValidation() throws Throwable {
        when(redissonClient.getLock("lock:dur:1")).thenReturn(rLock);
        when(rLock.tryLock(eq(2000L), eq(10000L), eq(TimeUnit.MILLISECONDS))).thenReturn(true);
        when(rLock.isHeldByCurrentThread()).thenReturn(true);

        String result = lockTemplate.execute("dur:1", LockMode.REENTRANT,
                Duration.ofSeconds(2), Duration.ofSeconds(10), () -> "DUR_OK");
        assertThat(result).isEqualTo("DUR_OK");
        verify(rLock).tryLock(eq(2000L), eq(10000L), eq(TimeUnit.MILLISECONDS));
        verify(rLock).unlock();

        // null waitTime 快速失败校验
        assertThatThrownBy(() -> lockTemplate.execute(List.of("dur:1"), LockMode.REENTRANT,
                (Duration) null, Duration.ofSeconds(10), () -> "FAIL"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("waitTime must not be null");

        // null leaseTime 快速失败校验
        assertThatThrownBy(() -> lockTemplate.execute(List.of("dur:1"), LockMode.REENTRANT,
                Duration.ofSeconds(1), (Duration) null, () -> "FAIL"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("leaseTime must not be null");

        // 负数 waitTime 快速失败校验
        assertThatThrownBy(() -> lockTemplate.execute(List.of("dur:1"), LockMode.REENTRANT,
                Duration.ofSeconds(-1), Duration.ofSeconds(10), () -> "FAIL"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("waitTime must not be negative");

        // 负数 leaseTime 快速失败校验
        assertThatThrownBy(() -> lockTemplate.execute(List.of("dur:1"), LockMode.REENTRANT,
                Duration.ofSeconds(1), Duration.ofSeconds(-5), () -> "FAIL"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("leaseTime must not be negative");
    }

    @Test
    @DisplayName("tryExecute: Duration 强类型重载试探加锁")
    void tryExecute_durationOverloads() throws Throwable {
        when(redissonClient.getLock("lock:try:dur")).thenReturn(rLock);
        when(rLock.tryLock(eq(1500L), eq(TimeUnit.MILLISECONDS))).thenReturn(true);
        when(rLock.isHeldByCurrentThread()).thenReturn(true);

        AtomicBoolean executed = new AtomicBoolean(false);
        boolean success = lockTemplate.tryExecute("try:dur", Duration.ofMillis(1500), () -> executed.set(true));

        assertThat(success).isTrue();
        assertThat(executed.get()).isTrue();
        verify(rLock).tryLock(eq(1500L), eq(TimeUnit.MILLISECONDS));
        verify(rLock).unlock();

        assertThatThrownBy(() -> lockTemplate.tryExecute("try:dur", (Duration) null, () -> {}))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("waitTime must not be null");

        assertThatThrownBy(() -> lockTemplate.tryExecute(List.of("try:dur"), LockMode.REENTRANT, (Duration) null, Duration.ofSeconds(1), () -> {}))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("waitTime must not be null");

        assertThatThrownBy(() -> lockTemplate.tryExecute(List.of("try:dur"), LockMode.REENTRANT, Duration.ofSeconds(1), (Duration) null, () -> {}))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("leaseTime must not be null");
    }

    @Test
    @DisplayName("测试锁键全局与模块前缀无冒号规范化与幂等去重")
    void resolveKeys_idempotentPrefixNormalization() throws Throwable {
        io.github.atengk.boot.redis.properties.RedisProperties props = new io.github.atengk.boot.redis.properties.RedisProperties();
        props.setKeyPrefix("prod");
        props.getLock().setPrefix("lock");
        DistributedLockTemplate prefixedLock = new DistributedLockTemplate(redissonClient, props);

        when(redissonClient.getLock(org.mockito.ArgumentMatchers.anyString())).thenReturn(rLock);
        when(rLock.tryLock(anyLong(), any(TimeUnit.class))).thenReturn(true);
        when(rLock.isHeldByCurrentThread()).thenReturn(true);

        prefixedLock.execute("order:1", () -> {});
        prefixedLock.execute("lock:order:2", () -> {});
        prefixedLock.execute("prod:order:3", () -> {});
        prefixedLock.execute("prod:lock:order:4", () -> {});

        verify(redissonClient).getLock("prod:lock:order:1");
        verify(redissonClient).getLock("prod:lock:order:2");
        verify(redissonClient).getLock("prod:lock:order:3");
        verify(redissonClient).getLock("prod:lock:order:4");
    }

    @Test
    @DisplayName("修复单位降级：亚秒全局 waitTime(500ms) + 显式秒级 leaseTime(10s) 均精确换算为毫秒")
    void execute_mixedSubSecondWaitAndSecondLeaseNoUnitDowngrade() throws Throwable {
        RedisProperties props = new RedisProperties();
        props.getLock().setWaitTime(Duration.ofMillis(500));
        DistributedLockTemplate template = new DistributedLockTemplate(redissonClient, props);

        when(redissonClient.getLock("lock:order:mix")).thenReturn(rLock);
        when(rLock.tryLock(500L, 10000L, TimeUnit.MILLISECONDS)).thenReturn(true);
        when(rLock.isHeldByCurrentThread()).thenReturn(true);

        String result = template.execute(List.of("order:mix"), LockMode.REENTRANT, -1L, 10L, TimeUnit.SECONDS, () -> "OK");
        assertThat(result).isEqualTo("OK");
        verify(rLock).tryLock(500L, 10000L, TimeUnit.MILLISECONDS);
        verify(rLock).unlock();
    }

    @Test
    @DisplayName("FENCED 栅栏锁、SPIN 自旋锁、Optional tryExecute 与锁状态运维查询")
    void execute_fencedSpinOptionalAndStatusQueries() throws Throwable {
        org.redisson.api.RFencedLock fencedLock = mock(org.redisson.api.RFencedLock.class);
        when(redissonClient.getFencedLock("lock:fenced:1")).thenReturn(fencedLock);
        when(fencedLock.tryLockAndGetToken(3000L, TimeUnit.MILLISECONDS)).thenReturn(9001L);
        when(fencedLock.isHeldByCurrentThread()).thenReturn(true);

        String fencedRes = lockTemplate.executeFenced("fenced:1", token -> "token:" + token);
        assertThat(fencedRes).isEqualTo("token:9001");
        verify(fencedLock).unlock();

        RLock spinLock = mock(RLock.class);
        when(redissonClient.getSpinLock("lock:spin:1")).thenReturn(spinLock);
        when(spinLock.tryLock(3000L, TimeUnit.MILLISECONDS)).thenReturn(true);
        when(spinLock.isHeldByCurrentThread()).thenReturn(true);

        assertThat(lockTemplate.execute("spin:1", LockMode.SPIN, -1L, -1L, null, () -> "SPIN_OK")).isEqualTo("SPIN_OK");
        verify(spinLock).unlock();

        when(redissonClient.getLock("lock:opt:1")).thenReturn(rLock);
        when(rLock.tryLock(0L, TimeUnit.MILLISECONDS)).thenReturn(true, false);
        when(rLock.isHeldByCurrentThread()).thenReturn(true);
        assertThat(lockTemplate.tryExecute("opt:1", () -> "VAL")).contains("VAL");
        assertThat(lockTemplate.tryExecute("opt:1", () -> "VAL")).isEmpty();

        when(redissonClient.getLock("lock:ops:1")).thenReturn(rLock);
        when(rLock.isLocked()).thenReturn(true);
        when(rLock.remainTimeToLive()).thenReturn(15000L);
        when(rLock.forceUnlock()).thenReturn(true);
        assertThat(lockTemplate.isLocked("ops:1")).isTrue();
        assertThat(lockTemplate.isHeldByCurrentThread("ops:1")).isTrue();
        assertThat(lockTemplate.remainTimeToLive("ops:1")).isEqualTo(Duration.ofSeconds(15));
        assertThat(lockTemplate.forceUnlock("ops:1")).isTrue();
    }

    @Test
    @DisplayName("MultiLock 逆序独立隔离释放：首子锁过期抛异常时不阻碍其余子锁释放；超上限键数 Fail-Fast")
    void execute_multiLockIsolatedUnlockAndKeyLimitGuard() throws Throwable {
        RLock lockA = mock(RLock.class);
        RLock lockB = mock(RLock.class);
        org.redisson.RedissonMultiLock realMultiLock = mock(org.redisson.RedissonMultiLock.class);
        when(redissonClient.getLock("lock:a")).thenReturn(lockA);
        when(redissonClient.getLock("lock:b")).thenReturn(lockB);
        when(redissonClient.getMultiLock(lockA, lockB)).thenReturn(realMultiLock);
        when(realMultiLock.tryLock(3000L, TimeUnit.MILLISECONDS)).thenReturn(true);
        // 模拟逆序先释放 lockB 时发生异常，lockA 必须依然成功释放
        when(lockB.isHeldByCurrentThread()).thenReturn(true);
        org.mockito.Mockito.doThrow(new IllegalMonitorStateException("lockB expired")).when(lockB).unlock();
        when(lockA.isHeldByCurrentThread()).thenReturn(true);

        assertThat(lockTemplate.execute(List.of("b", "a"), LockMode.REENTRANT, 3000L, -1L, TimeUnit.MILLISECONDS, () -> "OK"))
                .isEqualTo("OK");
        verify(lockB).unlock();
        verify(lockA).unlock();

        // MultiLock 键数超限与空白元素 Fail-Fast
        redisProperties.getLock().setMaxMultiLockKeys(2);
        assertThatThrownBy(() -> lockTemplate.execute(List.of("k1", "k2", "k3"), LockMode.REENTRANT,
                Duration.ofSeconds(1), Duration.ZERO, () -> "FAIL"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("上限");
        assertThatThrownBy(() -> lockTemplate.execute(List.of("k1", " "), LockMode.REENTRANT,
                Duration.ofSeconds(1), Duration.ZERO, () -> "FAIL"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("底层 Redisson 异常因果转译与 429 超时保留 CommonResultCode 枚举 i18n messageKey")
    void execute_sdkExceptionTranslatedAndTimeoutPreservesMessageKey() throws Throwable {
        RuntimeException sdkErr = new RuntimeException("redis timeout");
        when(redissonClient.getLock("lock:err:1")).thenReturn(rLock);
        when(rLock.tryLock(3000L, TimeUnit.MILLISECONDS)).thenThrow(sdkErr);

        assertThatThrownBy(() -> lockTemplate.execute("err:1", () -> "OK"))
                .isInstanceOf(BusinessException.class)
                .hasCause(sdkErr);

        RLock busyLock = mock(RLock.class);
        when(redissonClient.getLock("lock:busy:1")).thenReturn(busyLock);
        when(busyLock.tryLock(3000L, TimeUnit.MILLISECONDS)).thenReturn(false);
        assertThatThrownBy(() -> lockTemplate.execute("busy:1", () -> "OK"))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> {
                    BusinessException be = (BusinessException) ex;
                    assertThat(be.getCode()).isEqualTo(CommonResultCode.TOO_MANY_REQUESTS.getCode());
                    assertThat(be.getResultCode()).isEqualTo(CommonResultCode.TOO_MANY_REQUESTS);
                });
    }
}
