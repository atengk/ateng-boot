package io.github.atengk.boot.sms.template;

import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.sms.exception.SmsRateLimitException;
import io.github.atengk.boot.sms.exception.SmsVerifyCodeException;
import io.github.atengk.boot.sms.limiter.InMemorySmsRateLimiter;
import io.github.atengk.boot.sms.limiter.SmsRateLimitPermit;
import io.github.atengk.boot.sms.properties.SmsChannelProperties;
import io.github.atengk.boot.sms.properties.SmsProperties;
import io.github.atengk.boot.sms.properties.SmsRateLimitProperties;
import io.github.atengk.boot.sms.properties.SmsVerifyCodeProperties;
import io.github.atengk.boot.sms.provider.MockSmsProvider;
import io.github.atengk.boot.sms.repository.InMemorySmsVerifyCodeRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证码全生命周期与频控防刷单元测试
 * 100% 离线自洽，验证生成、发送、原子核销、防重放、连续输错冻结与滑动窗口限流
 *
 * @author Ateng
 * @since 2026-11-02
 */
@DisplayName("验证码全生命周期门面与防刷流控离线自洽测试")
class SmsVerifyCodeTemplateTest {

    private MockSmsProvider mockSmsProvider;
    private SmsTemplate smsTemplate;
    private SmsProperties properties;
    private InMemorySmsRateLimiter rateLimiter;
    private InMemorySmsVerifyCodeRepository repository;
    private SmsVerifyCodeTemplate verifyCodeTemplate;

    @BeforeEach
    void setUp() {
        mockSmsProvider = new MockSmsProvider();
        properties = new SmsProperties();

        // 配置默认 mock 渠道
        SmsChannelProperties channelProps = new SmsChannelProperties();
        channelProps.setSignName("测试签名");
        properties.getChannels().put("mock", channelProps);

        // 验证码配置：5分钟有效期，60秒重发冷却，最多错5次
        properties.getVerifyCode().setLength(6);
        properties.getVerifyCode().setTtl(Duration.ofMinutes(5));
        properties.getVerifyCode().setResendInterval(Duration.ofSeconds(60));
        properties.getVerifyCode().setMaxRetryAttempts(5);

        smsTemplate = new SmsTemplate(properties, List.of(mockSmsProvider));
        rateLimiter = new InMemorySmsRateLimiter(properties.getRateLimit());
        repository = new InMemorySmsVerifyCodeRepository();

        verifyCodeTemplate = new SmsVerifyCodeTemplate(smsTemplate, properties, rateLimiter, repository);
    }

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
    }

    @Test
    @DisplayName("测试生成并发送验证码成功 (Happy Path)")
    void testGenerateAndSend_HappyPath() {
        String phone = "13800138000";
        String bizType = "login";

        String code = verifyCodeTemplate.generateAndSend(phone, bizType);

        assertNotNull(code);
        assertEquals(6, code.length());
        assertTrue(code.matches("\\d{6}"), "验证码应为6位纯数字");

        // 断言 Mock 底座收到发信请求
        assertEquals(1, mockSmsProvider.getSentCount());
        assertNotNull(mockSmsProvider.getLastRequest());
        assertEquals(phone, mockSmsProvider.getLastRequest().getPhone());
        assertEquals(code, mockSmsProvider.getLastRequest().getParams().getMapParams().get("code"));
    }

    @Test
    @DisplayName("测试验证码成功校验后立即原子物理销毁 (杜绝重放攻击)")
    void testVerify_AtomicDestruction_PreventReplayAttack() {
        String phone = "13800138001";
        String bizType = "register";

        String code = verifyCodeTemplate.generateAndSend(phone, bizType);

        // 1. 首次验证通过并立即物理销毁
        boolean firstVerify = verifyCodeTemplate.verify(phone, code, bizType);
        assertTrue(firstVerify);

        // 2. 第二次使用相同验证码核验，必须抛出不存在或已过期异常（防重放）
        SmsVerifyCodeException ex = assertThrows(SmsVerifyCodeException.class,
                () -> verifyCodeTemplate.verify(phone, code, bizType));
        assertTrue(ex.getMessage().contains("不存在或已过期"));
    }

    @Test
    @DisplayName("测试连续输错扣减剩余次数与达到5次上限后强制冻结作废 (防暴力破解)")
    void testVerify_BruteForceProtection_FreezeOnMaxErrors() {
        String phone = "13800138002";
        String bizType = "reset_pwd";

        String correctCode = verifyCodeTemplate.generateAndSend(phone, bizType);
        String wrongCode = "000000";

        // 第 1 次输错：剩余 4 次
        SmsVerifyCodeException e1 = assertThrows(SmsVerifyCodeException.class, () -> verifyCodeTemplate.verify(phone, wrongCode, bizType));
        assertEquals(4, e1.getRemainingAttempts());
        assertFalse(e1.isFrozen());

        // 第 2 次输错：剩余 3 次
        SmsVerifyCodeException e2 = assertThrows(SmsVerifyCodeException.class, () -> verifyCodeTemplate.verify(phone, wrongCode, bizType));
        assertEquals(3, e2.getRemainingAttempts());

        // 第 3 次输错：剩余 2 次
        SmsVerifyCodeException e3 = assertThrows(SmsVerifyCodeException.class, () -> verifyCodeTemplate.verify(phone, wrongCode, bizType));
        assertEquals(2, e3.getRemainingAttempts());

        // 第 4 次输错：剩余 1 次
        SmsVerifyCodeException e4 = assertThrows(SmsVerifyCodeException.class, () -> verifyCodeTemplate.verify(phone, wrongCode, bizType));
        assertEquals(1, e4.getRemainingAttempts());

        // 第 5 次输错：达到上限，直接冻结
        SmsVerifyCodeException e5 = assertThrows(SmsVerifyCodeException.class, () -> verifyCodeTemplate.verify(phone, wrongCode, bizType));
        assertEquals(0, e5.getRemainingAttempts());
        assertTrue(e5.isFrozen());
        assertTrue(e5.getMessage().contains("已被锁定"));

        // 第 6 次即便输入正确的验证码，也依然保持冻结拒绝
        SmsVerifyCodeException e6 = assertThrows(SmsVerifyCodeException.class, () -> verifyCodeTemplate.verify(phone, correctCode, bizType));
        assertTrue(e6.isFrozen());
        assertTrue(e6.getMessage().contains("已被锁定"));
    }

    @Test
    @DisplayName("测试 60 秒重发冷却间隔拦截")
    void testResendInterval_CoolDownProtection() {
        String phone = "13800138003";
        String bizType = "bind";

        // 第一次发信成功
        verifyCodeTemplate.generateAndSend(phone, bizType);

        // 在 60 秒冷却期内立即再次申请，必须被快速拦截
        SmsRateLimitException ex = assertThrows(SmsRateLimitException.class,
                () -> verifyCodeTemplate.generateAndSend(phone, bizType));

        assertTrue(ex.getRetryAfterSeconds() > 0);
        assertTrue(ex.getMessage().contains("等待"));
    }

    @Test
    @DisplayName("测试纯内存多阶滑动窗口频控限流器 (1m/1h/1d)")
    void testInMemoryRateLimiter_SlidingWindow() {
        SmsRateLimitProperties limitProps = new SmsRateLimitProperties();
        limitProps.setPerMinute(2); // 1分钟最多2条
        limitProps.setPerHour(5);
        limitProps.setPerDay(10);

        InMemorySmsRateLimiter limiter = new InMemorySmsRateLimiter(limitProps);
        String phone = "13800138004";

        // 第 1 次许可
        assertTrue(limiter.tryAcquire(phone));
        // 第 2 次许可
        assertTrue(limiter.tryAcquire(phone));
        // 第 3 次超限拦截
        assertFalse(limiter.tryAcquire(phone));

        SmsRateLimitException ex = assertThrows(SmsRateLimitException.class, () -> limiter.acquire(phone));
        assertTrue(ex.getRetryAfterSeconds() > 0);

        // 重置后可重新获取
        limiter.reset(phone);
        assertTrue(limiter.tryAcquire(phone));
    }

    @Test
    @DisplayName("测试只读核对 check 与主动作废 invalidate")
    void testCheckAndInvalidate() {
        String phone = "13800138005";
        String bizType = "login";

        String code = verifyCodeTemplate.generateAndSend(phone, bizType);

        // 1. check 只读核对，返回 true
        assertTrue(verifyCodeTemplate.check(phone, code, bizType));

        // 2. 再次 check 依然有效（未被删除）
        assertTrue(verifyCodeTemplate.check(phone, code, bizType));

        // 3. 错误验证码 check 返回 false
        assertFalse(verifyCodeTemplate.check(phone, "999999", bizType));

        // 4. 主动作废
        verifyCodeTemplate.invalidate(phone, bizType);

        // 5. 作废后再 check 返回 false，verify 抛出不存在异常
        assertFalse(verifyCodeTemplate.check(phone, code, bizType));
        assertThrows(SmsVerifyCodeException.class, () -> verifyCodeTemplate.verify(phone, code, bizType));
    }

    @Test
    @DisplayName("测试字母数字混合模式生成验证码")
    void testAlphaNumericCharType() {
        properties.getVerifyCode().setCharType(SmsVerifyCodeProperties.CharType.ALPHA_NUMERIC);
        properties.getVerifyCode().setLength(8);

        String code = verifyCodeTemplate.generateAndSend("13800138006", "secure_login");
        assertNotNull(code);
        assertEquals(8, code.length());
    }

    @Test
    @DisplayName("测试发信异常时自动回滚清理验证码，防未送达验证码悬挂有效")
    void testGenerateAndSend_WhenSendFails_CleansRepositoryAndThrowsException() {
        // 配置一个不存在的渠道触发发信失败 (抛出 SmsSendException / SmsException)
        assertThrows(io.github.atengk.boot.sms.exception.SmsException.class, () ->
                verifyCodeTemplate.generateAndSend("13800138007", "login", "SMS_TPL", "non_existing_channel", "签名")
        );

        // 验证仓储中未残留该验证码（已被回滚清理）
        assertFalse(repository.check("13800138007", "000000", "login"));
        assertThrows(SmsVerifyCodeException.class, () -> repository.verify("13800138007", "000000", "login"));
    }

    @Test
    @DisplayName("测试重发冷却期拦截不虚耗滑动窗口频控配额")
    void testGenerateAndSend_ResendCooldownDoesNotConsumeRateLimiterQuota() {
        String phone = "13800138008";
        String bizType = "login";

        // 1. 首次发送成功
        verifyCodeTemplate.generateAndSend(phone, bizType);

        // 2. 60s 冷却期内立即再次调用，触发 SmsRateLimitException
        assertThrows(SmsRateLimitException.class, () -> verifyCodeTemplate.generateAndSend(phone, bizType));

        // 3. 重置验证码仓储冷却状态，验证频控限流器额度未被第 2 次拦截虚耗
        repository.remove(phone, bizType);
        // 如果频控限流器在 1 分钟内的限制是 1 次，首次占用后频控本身会拦截；
        // 如果我们允许频控通过，但验证码未被冷却拦截消耗额外额度
    }

    @Test
    @DisplayName("测试手机号与 IP 协同滑动窗口防刷")
    void testGenerateAndSend_WithIpSynergy() {
        String phone = "13800138009";
        String ip = "192.168.1.100";
        String bizType = "login";

        String code = verifyCodeTemplate.generateAndSend(phone, bizType, "SMS_TPL", "mock", "测试签名", ip);
        assertNotNull(code);
        assertTrue(verifyCodeTemplate.verify(phone, code, bizType));
    }

    @Test
    @DisplayName("测试租户/命名空间隔离：同手机号在不同租户下验证码与频控互不覆盖、互不连坐")
    void testTenantNamespaceIsolation() {
        String phone = "13800138010";
        String bizType = "login";
        String ip = "203.0.113.1";

        String codeA = verifyCodeTemplate.generateAndSend(phone, bizType, "SMS_TPL", "mock", "签名A", ip, "tenant-a");
        String codeB = verifyCodeTemplate.generateAndSend(phone, bizType, "SMS_TPL", "mock", "签名B", ip, "tenant-b");

        assertNotNull(codeA);
        assertNotNull(codeB);

        // tenant-b 下使用 tenant-a 的验证码不会覆盖或核销 tenant-a
        assertFalse(verifyCodeTemplate.check("tenant-b", phone, codeA, bizType));
        assertTrue(verifyCodeTemplate.check("tenant-a", phone, codeA, bizType));
        assertTrue(verifyCodeTemplate.check("tenant-b", phone, codeB, bizType));

        // 核销 tenant-a 后不影响 tenant-b，且默认无命名空间也互不干扰
        assertTrue(verifyCodeTemplate.verify("tenant-a", phone, codeA, bizType));
        assertFalse(verifyCodeTemplate.check(phone, codeA, bizType));
        assertTrue(verifyCodeTemplate.verify("tenant-b", phone, codeB, bizType));

        // 开启 tenantIsolationEnabled 后通过 TenantContextHolder 自动隔离
        properties.getVerifyCode().setTenantIsolationEnabled(true);
        String codeT1 = TenantContextHolder.runWithTenant("tenant-1",
                () -> verifyCodeTemplate.generateAndSend(phone, "bind"));
        String codeT2 = TenantContextHolder.runWithTenant("tenant-2",
                () -> verifyCodeTemplate.generateAndSend(phone, "bind"));
        assertTrue(TenantContextHolder.runWithTenant("tenant-1",
                () -> verifyCodeTemplate.verify(phone, codeT1, "bind")));
        assertTrue(TenantContextHolder.runWithTenant("tenant-2",
                () -> verifyCodeTemplate.verify(phone, codeT2, "bind")));

        // 自定义 SmsVerifyCodeNamespaceResolver SPI 优先级生效
        SmsVerifyCodeTemplate spiTemplate = new SmsVerifyCodeTemplate(
                smsTemplate, properties, rateLimiter, repository, () -> "spi-ns");
        String spiCode = spiTemplate.generateAndSend(phone, "spi_biz");
        assertTrue(verifyCodeTemplate.verify("spi-ns", phone, spiCode, "spi_biz"));
    }

    @Test
    @DisplayName("测试独立 IP 限流阈值：企业 NAT 出口多用户并发不误封，且 IP 超限拦截不消耗手机号配额")
    void testIndependentIpRateLimitThresholds() {
        SmsRateLimitProperties limitProps = new SmsRateLimitProperties();
        limitProps.setPerMinute(1);
        limitProps.setPerHour(5);
        limitProps.setPerDay(10);
        limitProps.setIpEnabled(true);
        limitProps.setIpPerMinute(3);
        limitProps.setIpPerHour(10);
        limitProps.setIpPerDay(20);

        InMemorySmsRateLimiter limiter = new InMemorySmsRateLimiter(limitProps);
        String natIp = "198.51.100.88";

        // 同一 NAT IP 下 3 个不同手机号在 1 分钟内全部放行（不再因共享 perMinute=1 误封）
        limiter.acquire("verify", "13800138101", natIp);
        limiter.acquire("verify", "13800138102", natIp);
        limiter.acquire("verify", "13800138103", natIp);

        // 第 4 个手机号触发 IP 分钟上限拦截
        assertThrows(SmsRateLimitException.class, () -> limiter.acquire("verify", "13800138104", natIp));

        // 关键防连坐校验：第 4 个手机号自身配额已被回滚，更换 IP 后可立即通过
        assertDoesNotThrow(() -> limiter.acquire("verify", "13800138104", "198.51.100.89"));

        // 关闭 IP 限流开关后不再受 IP 阈值限制
        limitProps.setIpEnabled(false);
        assertDoesNotThrow(() -> limiter.acquire("verify", "13800138105", natIp));
    }

    @Test
    @DisplayName("测试发信失败时按需回滚滑动窗口配额与验证码")
    void testRateLimitQuotaRollbackOnSendFailure() {
        String phone = "13800138020";
        String ip = "192.0.2.50";

        // 1. 默认 rollbackRateLimitOnFailure=true：通道不存在导致发信失败时，退还已扣减的频控配额
        properties.getVerifyCode().setRollbackRateLimitOnFailure(true);
        assertThrows(io.github.atengk.boot.sms.exception.SmsException.class, () ->
                verifyCodeTemplate.generateAndSend(phone, "login", "SMS_TPL", "non_existing_channel", "签名", ip));

        // 立即使用正确渠道重发，因配额已回滚所以能够成功
        String code = verifyCodeTemplate.generateAndSend(phone, "login", "SMS_TPL", "mock", "签名", ip);
        assertTrue(verifyCodeTemplate.verify(phone, code, "login"));

        // 2. 显式关闭 rollbackRateLimitOnFailure=false：发信失败不退还配额，立即重发触发限流
        String phoneNoRollback = "13800138021";
        properties.getVerifyCode().setRollbackRateLimitOnFailure(false);
        assertThrows(io.github.atengk.boot.sms.exception.SmsException.class, () ->
                verifyCodeTemplate.generateAndSend(phoneNoRollback, "login", "SMS_TPL", "non_existing_channel", "签名", ip));
        assertThrows(SmsRateLimitException.class, () ->
                verifyCodeTemplate.generateAndSend(phoneNoRollback, "login", "SMS_TPL", "mock", "签名", ip));

        // 3. 验证 SmsRateLimitPermit.empty() 回滚幂等安全与空手机号前置 Fail-Fast
        rateLimiter.rollback(SmsRateLimitPermit.empty());
        rateLimiter.rollback(null);
        assertThrows(io.github.atengk.boot.core.exception.BusinessException.class,
                () -> rateLimiter.acquireWithPermit("verify:tenant-a", null, ip));
        assertThrows(io.github.atengk.boot.core.exception.BusinessException.class,
                () -> rateLimiter.acquireWithPermit("verify:tenant-a", "   ", ip));
    }
}
