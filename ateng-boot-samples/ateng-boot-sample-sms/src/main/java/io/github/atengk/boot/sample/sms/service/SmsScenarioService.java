package io.github.atengk.boot.sample.sms.service;

import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.DesensitizeUtil;
import io.github.atengk.boot.sample.sms.dto.*;
import io.github.atengk.boot.sample.sms.listener.SampleSmsEventListener;
import io.github.atengk.boot.sample.sms.vo.*;
import io.github.atengk.boot.sms.delay.SmsScheduledReceipt;
import io.github.atengk.boot.sms.exception.SmsException;
import io.github.atengk.boot.sms.exception.SmsResultCode;
import io.github.atengk.boot.sms.guard.DailyBudgetBreaker;
import io.github.atengk.boot.sms.guard.SmsChannelCircuitBreaker;
import io.github.atengk.boot.sms.interceptor.SmsSandboxInterceptor;
import io.github.atengk.boot.sms.interceptor.SmsSendContext;
import io.github.atengk.boot.sms.model.*;
import io.github.atengk.boot.sms.properties.SmsSandboxProperties;
import io.github.atengk.boot.sms.registry.SmsChannelRegistry;
import io.github.atengk.boot.sms.template.SmsTemplate;
import io.github.atengk.boot.sms.template.SmsVerifyCodeTemplate;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.CompletableFuture;

/**
 * 短信多场景业务编排服务
 *
 * @author Ateng
 * @since 2026-11-02
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SmsScenarioService {

    private final SmsTemplate smsTemplate;
    private final SmsVerifyCodeTemplate verifyCodeTemplate;
    private final SmsChannelRegistry channelRegistry;
    private final SampleSmsEventListener eventListener;

    /**
     * 单条短信同步发送
     *
     * @param req 发信请求传输对象
     * @return SmsResult
     */
    public SmsResult sendSingleSms(SendSmsRequest req) {
        SmsRequest request = buildRequest(req);
        log.info("[SmsScenarioService] 发起单条短信同步投递 -> 目标号码: {}, 模板: {}",
                DesensitizeUtil.mobilePhone(req.getPhone()), req.getTemplateId());
        return smsTemplate.send(request);
    }

    /**
     * 单条短信受管异步发送
     *
     * @param req 发信请求传输对象
     * @return CompletableFuture<SmsResult>
     */
    public CompletableFuture<SmsResult> sendSingleSmsAsync(SendSmsRequest req) {
        SmsRequest request = buildRequest(req);
        log.info("[SmsScenarioService] 发起单条短信受管异步投递 -> 目标号码: {}, 模板: {}",
                DesensitizeUtil.mobilePhone(req.getPhone()), req.getTemplateId());
        return smsTemplate.sendAsync(request);
    }

    /**
     * 本地事务感知发信 (演示事务提交与回滚防幽灵短信)
     *
     * @param req            发信请求
     * @param shouldRollback 是否模拟业务异常触发事务回滚
     */
    @Transactional(rollbackFor = Exception.class)
    public void sendTransactional(SendSmsRequest req, boolean shouldRollback) {
        SmsRequest request = buildRequest(req);
        log.info("[SmsScenarioService] 开启本地物理事务，注册发信提交钩子 (目标号码: {})",
                DesensitizeUtil.mobilePhone(req.getPhone()));

        // 1. 注册事务提交后投递钩子
        smsTemplate.sendAfterCommit(request);

        // 2. 模拟业务逻辑执行（如抛出异常回滚）
        if (shouldRollback) {
            log.warn("[SmsScenarioService] 触发业务异常，预期事务回滚并自动取消短信发信！");
            throw new BusinessException("模拟业务异常触发事务回滚，防幽灵短信生效");
        }

        log.info("[SmsScenarioService] 业务逻辑正常结束，事务即将物理 COMMIT！");
    }

    /**
     * 本地事务提交后受管异步发信 (演示事务提交后异步发信与回滚防幽灵短信)
     *
     * @param req            发信请求
     * @param shouldRollback 是否模拟业务异常触发事务回滚
     */
    @Transactional(rollbackFor = Exception.class)
    public void sendTransactionalAsync(SendSmsRequest req, boolean shouldRollback) {
        SmsRequest request = buildRequest(req);
        log.info("[SmsScenarioService] 开启本地物理事务，注册发信提交后受管异步投递钩子 (目标号码: {})",
                DesensitizeUtil.mobilePhone(req.getPhone()));

        // 1. 注册事务提交后受管异步发信钩子
        smsTemplate.sendAsyncAfterCommit(request);

        // 2. 模拟业务逻辑执行（如抛出异常回滚）
        if (shouldRollback) {
            log.warn("[SmsScenarioService] 触发业务异常，预期事务回滚并自动取消短信发信！");
            throw new BusinessException("模拟业务异常触发事务回滚，防幽灵短信生效");
        }

        log.info("[SmsScenarioService] 业务逻辑正常结束，事务即将物理 COMMIT！");
    }

    /**
     * 批量营销短信群发切片
     *
     * @param req 批量发信请求传输对象
     * @return BatchSmsResult
     */
    public BatchSmsResult sendBatchSms(BatchSmsSendRequest req) {
        BatchSmsRequest request = BatchSmsRequest.builder()
                .phones(req.getPhones())
                .templateId(req.getTemplateId())
                .signName(req.getSignName())
                .channel(req.getChannel())
                .params(toSmsParam(req.getParams()))
                .build();

        log.info("[SmsScenarioService] 发起海量营销短信批量切片发送 -> 总手机号数: {}, 模板: {}",
                req.getPhones().size(), req.getTemplateId());
        return smsTemplate.sendBatch(request);
    }

    /**
     * 千人千面差异化个性化批量发信
     *
     * @param req 差异化批量请求
     * @return BatchSmsResult
     */
    public BatchSmsResult sendDifferentialBatchSms(DifferentialBatchSmsRequest req) {
        Map<String, SmsParam> phoneParams = new LinkedHashMap<>();
        if (req.getPhoneParams() != null) {
            req.getPhoneParams().forEach((p, paramMap) -> phoneParams.put(p, toSmsParam(paramMap)));
        }

        BatchSmsRequest request = BatchSmsRequest.builder()
                .templateId(req.getTemplateId())
                .signName(req.getSignName())
                .channel(req.getChannel())
                .bizId(req.getBizId())
                .urgent(req.isUrgent())
                .phoneParams(phoneParams)
                .build();

        log.info("[SmsScenarioService] 发起千人千面差异化批量群发 -> 目标号码数: {}, 模板: {}",
                request.getPhones().size(), req.getTemplateId());
        return smsTemplate.sendBatch(request);
    }

    /**
     * 发送业务验证码 (全生命周期治理 + 滑动窗口防刷限流)
     *
     * @param req 验证码请求
     * @return 生成的验证码字符串
     */
    public String sendVerifyCode(SendVerifyCodeRequest req) {
        log.info("[SmsScenarioService] 触发业务验证码生成与投递 -> 号码: {}, 业务类型: {}, 命名空间: {}",
                DesensitizeUtil.mobilePhone(req.getPhone()), req.getBizType(), req.getNamespace());
        return verifyCodeTemplate.generateAndSend(
                req.getPhone(), req.getBizType(), null, null, null, req.getClientIp(), req.getNamespace());
    }

    /**
     * 验证码只读预检（不自毁，不扣减重试次数）
     *
     * @param req 核验请求
     * @return 是否有效
     */
    public boolean checkVerifyCode(VerifyCodeCheckRequest req) {
        log.info("[SmsScenarioService] 触发业务验证码只读预检 -> 号码: {}, 业务类型: {}, 命名空间: {}",
                DesensitizeUtil.mobilePhone(req.getPhone()), req.getBizType(), req.getNamespace());
        return verifyCodeTemplate.check(req.getNamespace(), req.getPhone(), req.getCode(), req.getBizType());
    }

    /**
     * 核验业务验证码 (通过后立即物理自毁)
     *
     * @param req 验证码核验请求
     * @return 是否核验成功
     */
    public boolean verifyCode(VerifyCodeCheckRequest req) {
        log.info("[SmsScenarioService] 触发业务验证码核验 -> 号码: {}, 业务类型: {}, 命名空间: {}",
                DesensitizeUtil.mobilePhone(req.getPhone()), req.getBizType(), req.getNamespace());
        return verifyCodeTemplate.verify(req.getNamespace(), req.getPhone(), req.getCode(), req.getBizType());
    }

    /**
     * 验证码主动作废
     *
     * @param req 作废请求
     */
    public void invalidateVerifyCode(VerifyCodeInvalidateRequest req) {
        log.info("[SmsScenarioService] 触发业务验证码主动作废 -> 号码: {}, 业务类型: {}, 命名空间: {}",
                DesensitizeUtil.mobilePhone(req.getPhone()), req.getBizType(), req.getNamespace());
        verifyCodeTemplate.invalidate(req.getNamespace(), req.getPhone(), req.getBizType());
    }

    /**
     * 动态注册或更新短信渠道
     *
     * @param req 渠道注册请求传输对象
     */
    public void registerDynamicChannel(DynamicChannelRegisterRequest req) {
        Map<String, io.github.atengk.boot.sms.properties.SmsTemplateProperties> templateMap = null;
        if (req.getTemplates() != null) {
            templateMap = new LinkedHashMap<>();
            for (Map.Entry<String, String> entry : req.getTemplates().entrySet()) {
                io.github.atengk.boot.sms.properties.SmsTemplateProperties prop = new io.github.atengk.boot.sms.properties.SmsTemplateProperties();
                prop.setTemplateId(entry.getValue());
                templateMap.put(entry.getKey(), prop);
            }
        }

        SmsChannel channel = SmsChannel.builder()
                .name(req.getName())
                .supplier(req.getSupplier())
                .providerCode(req.getProviderCode())
                .accessKeyId(req.getAccessKeyId())
                .accessKeySecret(req.getAccessKeySecret())
                .signName(req.getSignName())
                .appId(req.getAppId())
                .region(req.getRegion())
                .endpoint(req.getEndpoint())
                .failoverChannel(req.getFailoverChannel())
                .templates(templateMap)
                .weight(req.getWeight() != null ? req.getWeight() : 1)
                .maxQuota(req.getMaxQuota() != null ? req.getMaxQuota() : 0L)
                .quotaResetCycle(req.getQuotaResetCycle() != null ? req.getQuotaResetCycle() : SmsQuotaResetCycle.DAILY)
                .build();
        channelRegistry.register(channel);
    }

    /**
     * 注销短信渠道
     *
     * @param channelName 渠道名称
     */
    public void unregisterChannel(String channelName) {
        log.info("[SmsScenarioService] 动态注销短信渠道 -> 名称: {}", channelName);
        channelRegistry.unregister(channelName);
    }

    /**
     * 主动驱逐动态渠道缓存（并联动清理负载均衡权重与熔断健康态）
     *
     * @param channelName 指定渠道名称（为空时全量清空）
     */
    public void evictChannelCache(String channelName) {
        if (channelName != null && !channelName.isBlank()) {
            log.info("[SmsScenarioService] 触发渠道 [{}] 热驱逐缓存清理", channelName);
            smsTemplate.evictChannelCache(channelName);
        } else {
            log.info("[SmsScenarioService] 触发全量渠道热驱逐缓存清理");
            smsTemplate.evictAllChannelCache();
        }
    }

    /**
     * 查询指定渠道当前配额使用情况
     *
     * @param channelName 渠道名称
     * @return 渠道配额视图对象
     */
    public SmsChannelQuotaVO getChannelQuota(String channelName) {
        SmsChannel channel = channelRegistry.get(channelName);
        if (channel == null) {
            throw new BusinessException(SmsResultCode.SMS_CHANNEL_NOT_FOUND, "未找到短信渠道: " + channelName);
        }
        long used = smsTemplate.getChannelQuotaUsed(channel.getName());
        long max = channel.getMaxQuota();
        long remaining = max > 0 ? Math.max(0L, max - used) : -1L;
        return SmsChannelQuotaVO.builder()
                .channelName(channel.getName())
                .maxQuota(max)
                .usedQuota(used)
                .remainingQuota(remaining)
                .quotaResetCycle(channel.getQuotaResetCycle())
                .build();
    }

    /**
     * 重置指定渠道（或全部渠道）的配额计数
     *
     * @param channelName 渠道名称（为空时重置全部渠道）
     */
    public void resetChannelQuota(String channelName) {
        log.info("[SmsScenarioService] 重置渠道配额计数 -> 渠道: {}", channelName);
        smsTemplate.resetChannelQuota(channelName);
    }

    /**
     * 获取所有已注册的短信渠道视图列表（已过滤敏感凭据）
     *
     * @return 渠道视图集合
     */
    public Collection<SmsChannelVO> getChannels() {
        return channelRegistry.getChannels().values().stream()
                .map(c -> {
                    Map<String, String> tplMap = null;
                    if (c.getTemplates() != null) {
                        tplMap = new LinkedHashMap<>();
                        for (Map.Entry<String, io.github.atengk.boot.sms.properties.SmsTemplateProperties> entry : c.getTemplates().entrySet()) {
                            tplMap.put(entry.getKey(), entry.getValue() != null ? entry.getValue().getTemplateId() : null);
                        }
                    }
                    return SmsChannelVO.builder()
                            .name(c.getName())
                            .supplier(c.getSupplier())
                            .providerCode(c.resolveProviderCode())
                            .signName(c.getSignName())
                            .appId(c.getAppId())
                            .region(c.getRegion())
                            .endpoint(c.getEndpoint())
                            .failoverChannel(c.getFailoverChannel())
                            .weight(c.getWeight())
                            .maxQuota(c.getMaxQuota())
                            .quotaResetCycle(c.getQuotaResetCycle())
                            .templates(tplMap)
                            .build();
                })
                .toList();
    }

    /**
     * 平滑加权轮询负载均衡发信
     *
     * @param req 发信请求
     * @return SmsResult
     */
    public SmsResult sendLoadBalanced(SendSmsRequest req) {
        req.setChannel(SmsTemplate.LOAD_BALANCE_CHANNEL);
        return sendSingleSms(req);
    }

    /**
     * 获取所有渠道健康度熔断状态
     *
     * @return 渠道名称 -> 熔断状态视图对象
     */
    public Map<String, SmsCircuitBreakerStatusVO> getCircuitBreakerStatus() {
        SmsChannelCircuitBreaker cb = smsTemplate.getCircuitBreaker();
        Map<String, SmsCircuitBreakerStatusVO> statusMap = new LinkedHashMap<>();
        for (String channelName : channelRegistry.getChannels().keySet()) {
            boolean open = cb != null && cb.isOpen(channelName);
            statusMap.put(channelName, SmsCircuitBreakerStatusVO.builder()
                    .channel(channelName)
                    .isOpen(open)
                    .status(open ? "OPEN" : "CLOSED")
                    .build());
        }
        return statusMap;
    }

    /**
     * 重置渠道健康度熔断状态
     *
     * @param channelName 渠道名称（为 null 或 blank 时重置全部渠道）
     */
    public void resetCircuitBreaker(String channelName) {
        SmsChannelCircuitBreaker cb = smsTemplate.getCircuitBreaker();
        if (cb != null) {
            if (channelName != null && !channelName.isBlank()) {
                cb.reset(channelName);
                log.info("[SmsScenarioService] 重置渠道 [{}] 熔断状态为 CLOSED", channelName);
            } else {
                cb.resetAll();
                log.info("[SmsScenarioService] 重置全部渠道熔断状态为 CLOSED");
            }
        }
    }

    /**
     * 获取当前出站黑名单号码集合
     *
     * @return 黑名单手机号集合
     */
    public Set<String> getBlacklist() {
        return smsTemplate.getBlacklist();
    }

    /**
     * 添加手机号到出站黑名单
     *
     * @param phone  手机号
     * @param reason 拉黑原因
     */
    public void addBlacklist(String phone, String reason) {
        log.info("[SmsScenarioService] 将手机号 [{}] 纳入出站黑名单 (原因: {})",
                DesensitizeUtil.mobilePhone(phone), reason);
        smsTemplate.addBlacklist(phone, reason != null ? reason : "手动添加黑名单");
    }

    /**
     * 从出站黑名单移除手机号
     *
     * @param phone 手机号
     */
    public void removeBlacklist(String phone) {
        log.info("[SmsScenarioService] 将手机号 [{}] 从出站黑名单移除", DesensitizeUtil.mobilePhone(phone));
        smsTemplate.removeBlacklist(phone);
    }

    /**
     * 清空出站黑名单
     */
    public void clearBlacklist() {
        if (smsTemplate.getBlacklistProvider() != null) {
            smsTemplate.getBlacklistProvider().clear();
            log.info("[SmsScenarioService] 清空出站黑名单");
        }
    }

    /**
     * 获取全链路发信审计事件流水
     *
     * @return 审计视图对象列表
     */
    public List<SmsSendAuditVO> getAuditEvents() {
        return eventListener.getAuditEvents().stream()
                .map(SmsSendAuditVO::fromEvent)
                .toList();
    }

    /**
     * 提交延迟发送短信任务（两阶段校验）
     */
    public SmsScheduledReceiptVO scheduleDelayedSms(DelaySmsRequest req) {
        SmsRequest smsReq = SmsRequest.builder()
                .phone(req.getPhone())
                .templateId(req.getTemplateId())
                .content(req.getContent())
                .signName(req.getSignName())
                .channel(req.getChannel())
                .bizId(req.getBizId())
                .urgent(req.isUrgent())
                .params(toSmsParam(req.getParams()))
                .build();
        SmsScheduledReceipt receipt = smsTemplate.sendDelayed(smsReq, Duration.ofSeconds(Math.max(0L, req.getDelaySeconds())));
        return SmsScheduledReceiptVO.fromReceipt(receipt);
    }

    /**
     * 提交定时发送短信任务
     */
    public SmsScheduledReceiptVO scheduleAtTimeSms(DelaySmsRequest req) {
        SmsRequest smsReq = SmsRequest.builder()
                .phone(req.getPhone())
                .templateId(req.getTemplateId())
                .content(req.getContent())
                .signName(req.getSignName())
                .channel(req.getChannel())
                .bizId(req.getBizId())
                .urgent(req.isUrgent())
                .params(toSmsParam(req.getParams()))
                .build();
        Instant triggerAt = req.getTriggerAt() != null
                ? req.getTriggerAt()
                : Instant.now().plusSeconds(Math.max(0L, req.getDelaySeconds()));
        SmsScheduledReceipt receipt = smsTemplate.sendAt(smsReq, triggerAt);
        return SmsScheduledReceiptVO.fromReceipt(receipt);
    }

    /**
     * 取消尚未触发的延迟或定时短信任务
     */
    public boolean cancelScheduledSms(String taskId) {
        return smsTemplate.cancelScheduled(taskId);
    }

    /**
     * 发送无模板纯文本或国际 E.164 号码短信
     */
    public SmsResult sendPlainOrInternationalSms(PlainOrIntlSmsRequest req) {
        SmsRequest smsReq = SmsRequest.builder()
                .phone(req.getPhone())
                .templateId(req.getTemplateId())
                .content(req.getContent())
                .signName(req.getSignName())
                .channel(req.getChannel())
                .bizId(req.getBizId())
                .urgent(req.isUrgent())
                .params(toSmsParam(req.getParams()))
                .build();
        return smsTemplate.send(smsReq);
    }

    /**
     * 主动查询单条短信送达回执（返回脱敏视图对象）
     */
    public SmsDeliveryQueryVO queryDeliveryStatus(String channelName, String phone, String bizId, LocalDate sendDate) {
        return SmsDeliveryQueryVO.fromResult(smsTemplate.querySendStatus(channelName, phone, bizId, sendDate));
    }

    /**
     * 只读探查指定渠道账户余额
     */
    public SmsBalanceVO queryChannelBalance(String channelName) {
        return SmsBalanceVO.fromResult(smsTemplate.queryBalance(channelName));
    }

    /**
     * 安全沙箱零外发模拟演练（模拟 log-only 沙箱短路脱敏，绝不真实下发外部短信）
     */
    public SmsResult simulateSandboxDryRun(SendSmsRequest req) {
        SmsRequest smsReq = buildRequest(req);
        SmsChannel resolvedChannel = smsTemplate.resolveChannel(req.getChannel());
        SmsSandboxProperties dryRunSandbox = new SmsSandboxProperties();
        dryRunSandbox.setEnabled(true);
        dryRunSandbox.setLogOnly(true);
        SmsSandboxInterceptor dryRunInterceptor = new SmsSandboxInterceptor(dryRunSandbox, smsTemplate.getProperties().getGuard());
        SmsSendContext context = SmsSendContext.forSingle(smsReq, resolvedChannel);
        dryRunInterceptor.preSend(context);
        return context.getShortCircuitResult() != null
                ? context.getShortCircuitResult()
                : SmsResult.mock(resolvedChannel.getName(), "DRY_RUN_BIZ", "DRY_RUN_REQ");
    }

    /**
     * 使用临时渠道直发短信（管理后台保存凭据前连通性测试，绝不写入注册中心或污染熔断/配额）
     *
     * @param req 临时渠道直发测试请求
     * @return SmsResult 发信结果
     */
    public SmsResult testSendWithTransientChannel(TransientChannelSendRequest req) {
        log.info("[SmsScenarioService] 发起临时渠道凭据直发测试 -> 目标号码: {}, 服务商: {}, 驱动编码: {}, 渠道标识: {}",
                DesensitizeUtil.mobilePhone(req.getPhone()),
                req.getSupplier(),
                req.getProviderCode(),
                req.getChannelName());
        SmsChannel transientChannel = SmsChannel.builder()
                .name(req.getChannelName())
                .supplier(req.getSupplier())
                .providerCode(req.getProviderCode())
                .accessKeyId(req.getAccessKeyId())
                .accessKeySecret(req.getAccessKeySecret())
                .signName(req.getSignName())
                .defaultTemplateId(req.getDefaultTemplateId())
                .appId(req.getAppId())
                .region(req.getRegion())
                .endpoint(req.getEndpoint())
                .build();
        SmsRequest smsReq = SmsRequest.builder()
                .phone(req.getPhone())
                .templateId(req.getTemplateId())
                .content(req.getContent())
                .signName(req.getSignName())
                .bizId(req.getBizId())
                .params(toSmsParam(req.getParams()))
                .build();
        return smsTemplate.sendWithChannel(transientChannel, smsReq);
    }

    /**
     * 按作用域非抛异常尝试扣减单日发信预算
     *
     * @param scope 作用域标识（为空代表全局作用域）
     * @param count 本次拟扣减发信条数
     * @param quota 覆盖该作用域的日预算上限（<= 0 时采用全局默认 dailyMaxQuota）
     * @return 作用域预算状态视图
     */
    public ScopedBudgetStatusVO tryAcquireScopedBudget(String scope, long count, long quota) {
        DailyBudgetBreaker breaker = smsTemplate.getDailyBudgetBreaker();
        String displayScope = (scope != null && !scope.isBlank()) ? scope.trim() : "global";
        if (breaker == null) {
            return ScopedBudgetStatusVO.builder()
                    .scope(displayScope)
                    .dailyMaxQuota(0L)
                    .currentDailyCount(0L)
                    .remainingQuota(-1L)
                    .acquired(true)
                    .build();
        }
        boolean acquired = quota > 0
                ? breaker.tryAcquire(scope, count, quota)
                : breaker.tryAcquire(scope, count);
        long used = breaker.getCurrentDailyCount(scope);
        long effectiveMax = quota > 0 ? quota : breaker.getDailyMaxQuota();
        long remaining = effectiveMax > 0 ? Math.max(0L, effectiveMax - used) : -1L;
        return ScopedBudgetStatusVO.builder()
                .scope(displayScope)
                .dailyMaxQuota(effectiveMax)
                .currentDailyCount(used)
                .remainingQuota(remaining)
                .acquired(acquired)
                .build();
    }

    /**
     * 查询指定作用域当前单日预算消耗统计
     *
     * @param scope 作用域标识（为空代表全局作用域）
     * @param quota 参考覆盖配额上限（<= 0 时采用全局默认 dailyMaxQuota）
     * @return 作用域预算状态视图
     */
    public ScopedBudgetStatusVO getScopedBudgetStatus(String scope, long quota) {
        DailyBudgetBreaker breaker = smsTemplate.getDailyBudgetBreaker();
        String displayScope = (scope != null && !scope.isBlank()) ? scope.trim() : "global";
        if (breaker == null) {
            return ScopedBudgetStatusVO.builder()
                    .scope(displayScope)
                    .dailyMaxQuota(0L)
                    .currentDailyCount(0L)
                    .remainingQuota(-1L)
                    .build();
        }
        long used = breaker.getCurrentDailyCount(scope);
        long effectiveMax = quota > 0 ? quota : breaker.getDailyMaxQuota();
        long remaining = effectiveMax > 0 ? Math.max(0L, effectiveMax - used) : -1L;
        return ScopedBudgetStatusVO.builder()
                .scope(displayScope)
                .dailyMaxQuota(effectiveMax)
                .currentDailyCount(used)
                .remainingQuota(remaining)
                .build();
    }

    /**
     * 重置指定作用域的今日发信预算计数器
     *
     * @param scope 作用域标识（为空代表全局作用域）
     */
    public void resetScopedBudget(String scope) {
        DailyBudgetBreaker breaker = smsTemplate.getDailyBudgetBreaker();
        if (breaker != null) {
            breaker.reset(scope);
        }
    }

    private SmsRequest buildRequest(SendSmsRequest req) {
        return SmsRequest.builder()
                .phone(req.getPhone())
                .templateId(req.getTemplateId())
                .signName(req.getSignName())
                .channel(req.getChannel())
                .bizId(req.getBizId())
                .urgent(req.isUrgent())
                .skipRateLimit(req.isSkipRateLimit())
                .params(toSmsParam(req.getParams()))
                .build();
    }

    private SmsParam toSmsParam(Map<String, String> map) {
        SmsParam param = SmsParam.create();
        if (map != null) {
            map.forEach(param::add);
        }
        return param;
    }
}
