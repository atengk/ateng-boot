package io.github.atengk.boot.sample.web.controller;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.sample.web.dto.TrafficOrderDTO;
import io.github.atengk.boot.web.idempotent.annotation.Idempotent;
import io.github.atengk.boot.web.idempotent.store.IdempotentKeyStore;
import io.github.atengk.boot.web.ratelimit.annotation.LimitType;
import io.github.atengk.boot.web.ratelimit.annotation.RateLimiter;
import io.github.atengk.boot.web.ratelimit.annotation.RateLimiters;
import io.github.atengk.boot.web.ratelimit.store.RateLimiterStore;
import io.github.atengk.boot.web.util.IpUtil;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

/**
 * 接口防刷限流与防重幂等治理第三领域场景控制器
 * 覆盖三级自适应令牌桶限流（@RateLimiter）与三级自适应防重幂等（@Idempotent）
 * 涵盖电商订单防重支付、领券按钮特征指纹防抖、短信验证码客户端 IP 防刷、用户维度限流与 SaaS 多租户原生流量隔离
 *
 * @author Ateng
 * @since 2026-11-07
 */
@Validated
@RestController
@RequestMapping("/sample/web/traffic")
public class WebTrafficGovernanceController {

    private final IdempotentKeyStore idempotentKeyStore;
    private final RateLimiterStore rateLimiterStore;

    public WebTrafficGovernanceController(IdempotentKeyStore idempotentKeyStore, RateLimiterStore rateLimiterStore) {
        this.idempotentKeyStore = idempotentKeyStore;
        this.rateLimiterStore = rateLimiterStore;
    }

    /**
     * 全局默认接口限流演示端点（10秒内最多允许2次请求）
     *
     * @return 业务响应契约
     */
    @GetMapping("/ratelimit/default")
    @RateLimiter(count = 2, time = 10, message = "默认接口限流拦截")
    public Result<String> testDefaultRateLimit() {
        return Result.success("全局接口访问成功");
    }

    /**
     * 短信验证码客户端 IP 防刷限流演示端点（10秒内同一客户端 IP 最多允许2次发送）
     *
     * @param request HTTP 请求
     * @return 业务响应契约
     */
    @GetMapping("/ratelimit/ip")
    @RateLimiter(limitType = LimitType.IP, count = 2, time = 10, message = "短信验证码请求过于频繁，请稍后再试")
    public Result<String> testIpRateLimit(HttpServletRequest request) {
        String clientIp = IpUtil.getClientIp(request);
        return Result.success("验证码已发送至客户端 IP: " + clientIp);
    }

    /**
     * 用户维度限流演示端点（10秒内同一已登录用户最多允许2次调用）
     *
     * @return 业务响应契约
     */
    @GetMapping("/ratelimit/user")
    @RateLimiter(limitType = LimitType.USER, count = 2, time = 10, message = "用户操作过于频繁，请稍后再试")
    public Result<String> testUserRateLimit() {
        String userName = UserContextHolder.get();
        return Result.success("用户资料操作成功: " + (userName != null ? userName : "anonymous"));
    }

    /**
     * SpEL 与客户端 IP 复合限流演示端点（10秒内同一 IP 与同一租户最多允许2次调用）
     *
     * @param tenantId 租户标识
     * @return 业务响应契约
     */
    @GetMapping("/ratelimit/composite")
    @RateLimiter(limitType = LimitType.IP, key = "#tenantId", count = 2, time = 10, message = "复合租户限流拦截")
    public Result<String> testCompositeRateLimit(@RequestParam String tenantId) {
        return Result.success("租户配额请求成功: " + tenantId);
    }

    /**
     * SaaS 多租户原生流量隔离限流演示端点（每个租户 60 秒内最多允许 2 次调用，租户间完全隔离）
     *
     * @return 业务响应契约
     */
    @GetMapping("/ratelimit/tenant")
    @RateLimiter(limitType = LimitType.TENANT, count = 2, time = 60, timeUnit = TimeUnit.SECONDS, message = "当前租户请求过于频繁，请稍后再试")
    public Result<String> testTenantRateLimit() {
        String tenantId = TenantContextHolder.getTenantId();
        return Result.success("tenant=" + (tenantId != null ? tenantId : "default"));
    }

    /**
     * 电商订单支付 SpEL 业务键精准防重（以订单号为业务锁，锁定2秒）
     *
     * @param dto 订单提交载荷
     * @return 业务订单号
     */
    @PostMapping("/idempotent/order")
    @Idempotent(key = "#dto.orderNo", prefix = "order:pay:", timeout = 2, message = "订单处理中，请勿重复提交")
    public Result<String> createOrder(@Valid @RequestBody TrafficOrderDTO dto) {
        return Result.success(dto.getOrderNo());
    }

    /**
     * 营销领券按钮特征指纹自动哈希防抖（无显式业务 key，基于入参自动生成 MD5 指纹防连击）
     *
     * @param formToken 领券防抖令牌
     * @return 领券响应契约
     */
    @PostMapping("/idempotent/button")
    @Idempotent(timeout = 2, message = "操作过于频繁，请稍后再试")
    public Result<String> submitButton(@RequestParam String formToken) {
        return Result.success("表单提交成功: " + formToken);
    }

    /**
     * 领券业务防重提交端点
     *
     * @param couponCode 优惠券编码
     * @return 领券结果
     */
    @PostMapping("/idempotent/coupon")
    @Idempotent(key = "#couponCode", prefix = "coupon:claim:", timeout = 2, message = "领券操作过于频繁，请稍后再试")
    public Result<String> claimCoupon(@RequestParam String couponCode) {
        return Result.success("优惠券领取成功: " + couponCode);
    }

    /**
     * 业务异常时锁自动释放（delKeyOnException = true，业务可恢复异常时释放锁支持立即重试）
     *
     * @param bizId 业务流水号
     * @param fail  是否模拟抛出业务校验失败异常
     * @return 业务响应契约
     */
    @PostMapping("/idempotent/fail-retry")
    @Idempotent(key = "#bizId", prefix = "biz:retry:", timeout = 5, delKeyOnException = true)
    public Result<String> failAndRetry(@RequestParam String bizId, @RequestParam boolean fail) {
        if (fail) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST.getCode(), "可恢复业务校验失败");
        }
        return Result.success("success: " + bizId);
    }

    /**
     * 实时查询幂等锁占用状态
     *
     * @param key 全局幂等键
     * @return 锁定状态（true 处于锁定中；false 未锁定或已过期）
     */
    @GetMapping("/idempotent/is-locked")
    public Result<Boolean> isLocked(@RequestParam String key) {
        return Result.success(idempotentKeyStore.isLocked(key));
    }

    /**
     * 只读查询指定限流键当前时间窗口内的剩余可用配额
     *
     * @param key   限流业务键
     * @param count 时间窗口内最大允许请求数（默认 2）
     * @param time  时间窗口大小（默认 10）
     * @param unit  时间单位（默认 SECONDS）
     * @return 当前剩余可用许可数
     */
    @GetMapping("/ratelimit/permits")
    public Result<Long> getAvailablePermits(@NotBlank(message = "限流业务键不能为空") @RequestParam String key,
                                            @Positive(message = "限流配额必须大于 0") @RequestParam(defaultValue = "2") long count,
                                            @Positive(message = "限流时间窗口必须大于 0") @RequestParam(defaultValue = "10") long time,
                                            @RequestParam(defaultValue = "SECONDS") TimeUnit unit) {
        return Result.success(rateLimiterStore.getAvailablePermits(key, count, time, unit));
    }

    /**
     * 运维重置指定接口限流配额
     *
     * @param key 限流业务键
     * @return 业务响应契约
     */
    @PostMapping("/ratelimit/reset")
    public Result<Void> resetRateLimit(@RequestParam String key) {
        rateLimiterStore.reset(key);
        return Result.success();
    }

    /**
     * 请求头维度限流示例（按 X-Partner-Key 隔离，未携带请求头时按客户端 IP 兜底隔离）
     *
     * @param partnerKey 合作伙伴请求头值（可选，仅用于回显对照）
     * @return 当前限流放行标记
     */
    @RateLimiter(limitType = LimitType.HEADER, headerName = "X-Partner-Key", count = 2, time = 60, timeUnit = TimeUnit.SECONDS)
    @GetMapping("/ratelimit/header")
    public Result<String> testHeaderRateLimit(
            @org.springframework.web.bind.annotation.RequestHeader(value = "X-Partner-Key", required = false) String partnerKey) {
        return Result.success("HEADER_RATE_OK:" + (partnerKey != null ? partnerKey : "ANONYMOUS"));
    }

    /**
     * 请求头 SpEL 动态表达式限流示例（组合 {@code #header('X-Channel')} 与业务订单号）
     *
     * @param orderNo 订单号
     * @return 当前限流放行标记
     */
    @RateLimiter(key = "(#header('X-Channel') ?: 'web') + ':' + #orderNo", count = 1, time = 60, timeUnit = TimeUnit.SECONDS)
    @GetMapping("/ratelimit/header-spel")
    public Result<String> testHeaderSpelRateLimit(@RequestParam String orderNo) {
        return Result.success("HEADER_SPEL_OK:" + orderNo);
    }

    /**
     * 多规则叠加限流示例（{@code @Repeatable}：瞬时窗口 2 次/10s 与全局保护窗口 5 次/60s 同时生效）
     *
     * @return 业务放行标记
     */
    @RateLimiters({
            @RateLimiter(count = 5, time = 60, timeUnit = TimeUnit.SECONDS, message = "分钟级总配额耗尽"),
            @RateLimiter(count = 2, time = 10, timeUnit = TimeUnit.SECONDS, message = "瞬时突发请求过多，请稍后再试")
    })
    @GetMapping("/ratelimit/multi-rule")
    public Result<String> testMultiRuleRateLimit() {
        return Result.success("MULTI_RULE_OK");
    }

    /**
     * 标准 {@code Idempotency-Key} 请求头幂等防重示例（强制携带客户端幂等键头）
     *
     * @param dto 订单提交载荷
     * @return 订单号回执
     */
    @PostMapping("/idempotent/header-key")
    @Idempotent(header = "Idempotency-Key", headerRequired = true, prefix = "order:hdr:", timeout = 5,
            message = "重复的 Idempotency-Key 请求，已幂等拦截")
    public Result<String> submitWithIdempotencyHeader(@Valid @RequestBody TrafficOrderDTO dto) {
        return Result.success("HDR_ACCEPTED:" + dto.getOrderNo());
    }

    /**
     * 成功即释并发互斥锁模式（{@code delKeyOnSuccess = true}，执行结束后凭 ownerToken 精准释放）
     *
     * @param bizNo 业务流水号
     * @return 处理完成标记
     */
    @PostMapping("/idempotent/release-on-success")
    @Idempotent(key = "#bizNo", prefix = "biz:mutex:", timeout = 5, delKeyOnSuccess = true)
    public Result<String> processWithReleaseOnSuccess(@NotBlank(message = "业务流水号不能为空") @RequestParam String bizNo) {
        return Result.success("PROCESSED:" + bizNo);
    }

    /**
     * 文件上传自动特征指纹防重示例（无需手写 SpEL，自动基于租户/用户/文件名/大小/内容 SHA-256 摘要防重）
     *
     * @param file 上传文件
     * @return 文件名与实际读取到的字节数回执
     * @throws IOException 读取上传文件失败时抛出
     */
    @PostMapping("/idempotent/upload")
    @Idempotent(prefix = "file:upload:", timeout = 5, message = "相同文件正在处理中，请勿重复上传")
    public Result<String> uploadWithAutoFingerprint(@RequestParam("file") MultipartFile file) throws IOException {
        byte[] content = file.getBytes();
        return Result.success("UPLOADED:" + file.getOriginalFilename() + ":" + content.length);
    }
}
