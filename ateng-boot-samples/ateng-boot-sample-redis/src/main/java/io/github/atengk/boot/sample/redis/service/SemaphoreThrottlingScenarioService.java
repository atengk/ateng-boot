package io.github.atengk.boot.sample.redis.service;

import io.github.atengk.boot.core.util.DesensitizeUtil;
import io.github.atengk.boot.redis.ratelimit.RedisRateLimiterUtil;
import io.github.atengk.boot.redis.ratelimit.annotation.RedisRateLimit;
import io.github.atengk.boot.redis.ratelimit.model.RateLimitResult;
import io.github.atengk.boot.redis.semaphore.RedisSemaphoreTemplate;
import io.github.atengk.boot.redis.semaphore.RedisSemaphoreUtil;
import io.github.atengk.boot.redis.semaphore.annotation.RedisSemaphore;
import io.github.atengk.boot.redis.semaphore.enums.SemaphoreMode;
import io.github.atengk.boot.sample.redis.model.traffic.CreditCheckRequest;
import io.github.atengk.boot.sample.redis.model.traffic.CreditCheckVO;
import io.github.atengk.boot.sample.redis.model.traffic.RateLimitResultVO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Duration;

/**
 * 分布式受管信号量与并发度治理场景服务
 * <p>
 * 演示租约型信号量（{@link SemaphoreMode#EXPIRABLE}）、声明式 {@link RedisSemaphore}、声明式 {@link RedisRateLimit}、
 * 动态配额扩缩容及 ADR-0012“内存真明文，展示边界脱敏”规范。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-27
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SemaphoreThrottlingScenarioService {

    private final RedisSemaphoreTemplate redisSemaphoreTemplate;

    /**
     * 外部征信评估在途并发槽位管控（编程式模板带超时降级）
     *
     * @param request 征信评估请求
     * @return 征信评估结果 VO（内存保留明文身份证号，由 Jackson @FieldSensitive 出站脱敏）
     */
    public CreditCheckVO checkCredit(CreditCheckRequest request) {
        String semaphoreKey = "sem:credit:eval";
        String maskedForLog = DesensitizeUtil.idCard(request.getIdCard());
        return redisSemaphoreTemplate.execute(
                semaphoreKey,
                10,
                1,
                Duration.ofMillis(500),
                () -> {
                    log.info("[SemaphoreThrottling] 成功获取信号量槽位，执行征信评估: customerName={}, idCard={}",
                            request.getCustomerName(), maskedForLog);
                    return CreditCheckVO.builder()
                            .idCard(request.getIdCard())
                            .customerName(request.getCustomerName())
                            .creditScore(750)
                            .fallback(false)
                            .message("征信评估成功，信用等级极佳")
                            .build();
                },
                () -> {
                    log.warn("[SemaphoreThrottling] 获取信号量槽位超时，触发兜底排队降级: customerName={}", request.getCustomerName());
                    return CreditCheckVO.builder()
                            .idCard(request.getIdCard())
                            .customerName(request.getCustomerName())
                            .creditScore(null)
                            .fallback(true)
                            .message("征信下游通道在途并发饱和，已触发弹性降级保护")
                            .build();
                }
        );
    }

    /**
     * 声明式 @RedisSemaphore 租约型信号量征信评估（宕机超期自动回收许可）
     *
     * @param request 征信评估请求
     * @return 征信评估结果 VO
     */
    @RedisSemaphore(
            name = "'sem:decl:credit-eval'",
            totalPermits = 10,
            waitTimeout = "500ms",
            leaseTime = "30s",
            mode = SemaphoreMode.EXPIRABLE,
            fallbackMethod = "checkCreditDeclarativeFallback"
    )
    public CreditCheckVO checkCreditDeclarative(CreditCheckRequest request) {
        log.info("[SemaphoreThrottling] 声明式 @RedisSemaphore 获取租约许可成功: customerName={}, idCard={}",
                request.getCustomerName(), DesensitizeUtil.idCard(request.getIdCard()));
        return CreditCheckVO.builder()
                .idCard(request.getIdCard())
                .customerName(request.getCustomerName())
                .creditScore(790)
                .fallback(false)
                .message("声明式租约信号量征信评估成功")
                .build();
    }

    /**
     * 声明式信号量超限降级兜底方法
     */
    public CreditCheckVO checkCreditDeclarativeFallback(CreditCheckRequest request) {
        return CreditCheckVO.builder()
                .idCard(request.getIdCard())
                .customerName(request.getCustomerName())
                .creditScore(null)
                .fallback(true)
                .message("声明式信号量在途并发饱和，已触发同类降级方法")
                .build();
    }

    /**
     * 基于 RedisSemaphoreUtil 静态门面的外部征信评估
     *
     * @param request 征信评估请求
     * @return 征信评估结果 VO
     */
    public CreditCheckVO checkCreditStatic(CreditCheckRequest request) {
        String semaphoreKey = "sem:static:eval";
        String maskedForLog = DesensitizeUtil.idCard(request.getIdCard());
        return RedisSemaphoreUtil.execute(
                semaphoreKey,
                10,
                Duration.ofMillis(500),
                () -> {
                    log.info("[SemaphoreThrottling] 静态门面获取信号量成功: customerName={}, idCard={}",
                            request.getCustomerName(), maskedForLog);
                    return CreditCheckVO.builder()
                            .idCard(request.getIdCard())
                            .customerName(request.getCustomerName())
                            .creditScore(780)
                            .fallback(false)
                            .message("静态门面征信评估成功")
                            .build();
                },
                () -> {
                    log.warn("[SemaphoreThrottling] 静态门面获取信号量超时降级: customerName={}", request.getCustomerName());
                    return CreditCheckVO.builder()
                            .idCard(request.getIdCard())
                            .customerName(request.getCustomerName())
                            .creditScore(null)
                            .fallback(true)
                            .message("静态门面并发槽位繁忙，已触发弹性降级")
                            .build();
                }
        );
    }

    /**
     * 声明式 @RedisRateLimit 业务方法级分布式限流演示
     *
     * @param apiKey 业务接口限流标识
     * @return 限流判定结果 VO
     */
    @RedisRateLimit(key = "'decl:' + #apiKey", rate = 10, interval = "1s", permits = 1, fallbackMethod = "checkDeclarativeRateLimitFallback")
    public RateLimitResultVO checkDeclarativeRateLimit(String apiKey) {
        long remaining = RedisRateLimiterUtil.getAvailablePermits("decl:" + apiKey);
        return RateLimitResultVO.builder()
                .key("decl:" + apiKey)
                .allowed(true)
                .remainingPermits(remaining)
                .limit(10L)
                .retryAfterMs(0L)
                .build();
    }

    /**
     * 声明式 @RedisRateLimit 超限降级兜底方法
     */
    public RateLimitResultVO checkDeclarativeRateLimitFallback(String apiKey) {
        RateLimitResult probe = RedisRateLimiterUtil.tryAcquireWithResult("decl:" + apiKey, 10L, Duration.ofSeconds(1));
        return RateLimitResultVO.builder()
                .key("decl:" + apiKey)
                .allowed(false)
                .remainingPermits(probe.remaining())
                .limit(probe.limit())
                .retryAfterMs(probe.retryAfterMillis())
                .resetEpochMs(probe.resetEpochMillis())
                .build();
    }

    /**
     * 模拟高昂下游接口调用，带并发度治理与超时降级（兼容存量单测）
     *
     * @param serviceName  下游服务名
     * @param totalPermits 总配额
     * @param timeout      等待获取信号量超时时间
     * @return 业务结果或降级结果
     */
    public String callHeavyDownstream(String serviceName, int totalPermits, Duration timeout) {
        String semaphoreKey = "sem:heavy:" + serviceName;
        return redisSemaphoreTemplate.execute(
                semaphoreKey,
                totalPermits,
                1,
                timeout,
                () -> {
                    log.info("[Semaphore] 成功获取信号量许可证，执行高并发下游调用: service={}", serviceName);
                    return "SUCCESS_DOWNSTREAM_" + serviceName;
                },
                () -> {
                    log.warn("[Semaphore] 获取信号量许可证超时，触发兜底降级响应: service={}", serviceName);
                    return "FALLBACK_DOWNSTREAM_" + serviceName;
                }
        );
    }

    /**
     * 基于 RedisSemaphoreUtil 静态门面执行并发度限制（兼容存量单测）
     *
     * @param serviceName  下游服务名
     * @param totalPermits 总配额
     * @param timeout      等待时间
     * @return 业务结果
     */
    public String callWithStaticUtil(String serviceName, int totalPermits, Duration timeout) {
        String semaphoreKey = "sem:static:" + serviceName;
        return RedisSemaphoreUtil.execute(
                semaphoreKey,
                totalPermits,
                timeout,
                () -> "STATIC_SUCCESS_" + serviceName,
                () -> "STATIC_FALLBACK_" + serviceName
        );
    }

    /**
     * 动态设置/重置信号量总许可证配额
     *
     * @param serviceName 下游服务名
     * @param newPermits  新配额
     */
    public boolean resetPermits(String serviceName, int newPermits) {
        String semaphoreKey = serviceName.startsWith("sem:") ? serviceName : "sem:heavy:" + serviceName;
        boolean success = redisSemaphoreTemplate.resetPermits(semaphoreKey, newPermits);
        log.info("[Semaphore] 动态调配信号量许可证: key={}, newPermits={}, success={}", semaphoreKey, newPermits, success);
        return success;
    }

    /**
     * 动态缩减信号量许可证配额
     *
     * @param serviceName 下游服务名
     * @param permits     缩减数量
     */
    public void reducePermits(String serviceName, int permits) {
        String semaphoreKey = serviceName.startsWith("sem:") ? serviceName : "sem:heavy:" + serviceName;
        redisSemaphoreTemplate.reducePermits(semaphoreKey, permits);
        log.info("[Semaphore] 动态缩减信号量许可证: key={}, reduced={}", semaphoreKey, permits);
    }

    /**
     * 获取当前可用许可证数量
     */
    public int getAvailablePermits(String serviceName) {
        String semaphoreKey = serviceName.startsWith("sem:") ? serviceName : "sem:heavy:" + serviceName;
        return redisSemaphoreTemplate.availablePermits(semaphoreKey);
    }
}
