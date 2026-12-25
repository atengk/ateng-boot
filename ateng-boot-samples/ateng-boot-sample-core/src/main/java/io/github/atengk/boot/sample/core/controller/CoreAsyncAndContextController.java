package io.github.atengk.boot.sample.core.controller;

import io.github.atengk.boot.core.autoconfigure.AsyncExecutorFactory;
import io.github.atengk.boot.core.constant.MessageHeaderConstants;
import io.github.atengk.boot.core.context.AsyncContext;
import io.github.atengk.boot.core.context.MessageContextPropagator;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.enums.TransactionCompletionStatus;
import io.github.atengk.boot.core.exception.MessageDeliveryException;
import io.github.atengk.boot.core.helper.FatalExceptionClassifier;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.core.model.ThreadPoolStatus;
import io.github.atengk.boot.core.spi.MessagePayloadSerializer;
import io.github.atengk.boot.core.util.AsyncUtil;
import io.github.atengk.boot.core.util.HexUtil;
import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.core.util.TransactionUtil;
import io.github.atengk.boot.sample.core.context.SampleCustomContextHolder;
import io.github.atengk.boot.sample.core.dto.AsyncBatchSupplyRequest;
import io.github.atengk.boot.sample.core.dto.AsyncPropagateRequest;
import io.github.atengk.boot.sample.core.dto.AsyncRiskCheckRequest;
import io.github.atengk.boot.sample.core.dto.PoolGovernanceRequest;
import io.github.atengk.boot.sample.core.dto.ReportExportRequest;
import io.github.atengk.boot.sample.core.dto.TxMqCooperateRequest;
import io.github.atengk.boot.sample.core.vo.AsyncBatchSupplyVO;
import io.github.atengk.boot.sample.core.vo.AsyncPropagateVO;
import io.github.atengk.boot.sample.core.vo.AsyncRiskCheckVO;
import io.github.atengk.boot.sample.core.vo.ContextGovernanceVO;
import io.github.atengk.boot.sample.core.vo.PoolGovernanceVO;
import io.github.atengk.boot.sample.core.vo.ReportExportVO;
import io.github.atengk.boot.sample.core.vo.TxMqCooperateVO;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.context.i18n.LocaleContext;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * Core 异步上下文、多业务线程池与事务消息协同控制器
 * 演示四维与扩展快照上下文跨线程透传、多业务受管线程池舱壁隔离、线程池运行时监控与热调参、事务生命周期钩子以及跨中间件消息传播契约
 *
 * @author Ateng
 * @since 2026-11-07
 */
@Slf4j
@RestController
@RequestMapping("/sample/core/async")
@RequiredArgsConstructor
@Validated
public class CoreAsyncAndContextController {

    /**
     * 1. 多维上下文与扩展快照跨受管线程池透传
     *
     * @param request 请求载荷
     * @return 跨线程传递镜像与比对结果
     */
    @PostMapping("/propagate")
    public Result<AsyncPropagateVO> propagateContext(@RequestBody @Valid AsyncPropagateRequest request) {
        String prevTraceId = MDC.get("traceId");
        String mainTraceId = prevTraceId;
        if (mainTraceId == null || mainTraceId.isBlank()) {
            mainTraceId = IdUtil.fastSimpleUUID();
            MDC.put("traceId", mainTraceId);
        }

        UserContextHolder.set(request.getUserId());
        TenantContextHolder.setTenantId(request.getTenantId());
        SampleCustomContextHolder.set(request.getCustomContextData());

        try {
            final String expectedTraceId = mainTraceId;
            final String expectedUserId = request.getUserId();
            final String expectedTenantId = request.getTenantId();
            final String expectedCustom = request.getCustomContextData();

            CompletableFuture<AsyncPropagateVO> future = AsyncUtil.supply("export", () -> {
                String asyncTraceId = MDC.get("traceId");
                String asyncUserId = UserContextHolder.get();
                String asyncTenantId = TenantContextHolder.getTenantId();
                String asyncCustom = SampleCustomContextHolder.get();
                String threadName = Thread.currentThread().getName();

                boolean matched = expectedTraceId.equals(asyncTraceId)
                        && expectedUserId.equals(asyncUserId)
                        && expectedTenantId.equals(asyncTenantId)
                        && (expectedCustom == null || expectedCustom.equals(asyncCustom));

                log.info("异步子线程接收到全量上下文 [thread={}]: traceId={}, userId={}, tenantId={}, custom={}, matched={}",
                        threadName, asyncTraceId, asyncUserId, asyncTenantId, asyncCustom, matched);

                return AsyncPropagateVO.builder()
                        .mainTraceId(expectedTraceId)
                        .asyncTraceId(asyncTraceId)
                        .mainUserId(expectedUserId)
                        .asyncUserId(asyncUserId)
                        .mainTenantId(expectedTenantId)
                        .asyncTenantId(asyncTenantId)
                        .contextMatched(matched)
                        .asyncThreadName(threadName)
                        .customSnapshotValue(asyncCustom)
                        .build();
            });

            return Result.success(future.join());
        } finally {
            if (prevTraceId == null) {
                MDC.remove("traceId");
            } else {
                MDC.put("traceId", prevTraceId);
            }
            UserContextHolder.clear();
            TenantContextHolder.clear();
            SampleCustomContextHolder.clear();
        }
    }

    /**
     * 2. 多业务受管线程池舱壁隔离与异步协同
     *
     * @param request 报表导出请求体
     * @return 包含双线程池执行线程名与耗时的响应
     */
    @PostMapping("/export-report")
    public Result<ReportExportVO> exportReportBulkhead(@RequestBody @Valid ReportExportRequest request) {
        long start = System.currentTimeMillis();

        CompletableFuture<String> exportFuture = AsyncUtil.supply("export", () -> {
            String name = Thread.currentThread().getName();
            log.info("专属 export 线程池执行文件流渲染: thread={}, report={}", name, request.getReportName());
            return name;
        });

        CompletableFuture<String> reportFuture = AsyncUtil.supply("report", () -> {
            String name = Thread.currentThread().getName();
            log.info("专属 report 线程池执行汇总聚合计算: thread={}, report={}", name, request.getReportName());
            return name;
        });

        AsyncUtil.allOf(List.of(exportFuture, reportFuture), Duration.ofSeconds(10));

        String exportThread = exportFuture.join();
        String reportThread = reportFuture.join();
        boolean bulkheadIsolated = !exportThread.equals(reportThread);
        long cost = System.currentTimeMillis() - start;

        ReportExportVO vo = ReportExportVO.builder()
                .reportName(request.getReportName())
                .exportThreadName(exportThread)
                .reportThreadName(reportThread)
                .bulkheadIsolated(bulkheadIsolated)
                .executionTimeMs(cost)
                .build();

        return Result.success(vo);
    }

    /**
     * 3. 线程池全景状态监控指标探测与动态热调参
     *
     * @param request 调参入参
     * @return 调参前后监控快照
     */
    @PostMapping("/pool-governance")
    public Result<PoolGovernanceVO> governThreadPool(@RequestBody @Valid PoolGovernanceRequest request) {
        String pool = request.getPoolName();
        ThreadPoolStatus before = AsyncUtil.getStatus(pool);

        AsyncUtil.resize(pool, request.getNewCorePoolSize(), request.getNewMaxPoolSize());

        ThreadPoolStatus after = AsyncUtil.getStatus(pool);

        int queueCapacity = after.queueSize() + after.remainingQueueCapacity();

        PoolGovernanceVO vo = PoolGovernanceVO.builder()
                .poolName(pool)
                .beforeCorePoolSize(before.corePoolSize())
                .beforeMaxPoolSize(before.maxPoolSize())
                .afterCorePoolSize(after.corePoolSize())
                .afterMaxPoolSize(after.maxPoolSize())
                .isVirtual(after.virtual())
                .queueCapacity(queueCapacity)
                .queueRemainingCapacity(after.remainingQueueCapacity())
                .completedTaskCount(after.completedTaskCount())
                .build();

        return Result.success(vo);
    }

    /**
     * 4. 事务生命周期钩子平滑降级与跨中间件消息传播协同
     *
     * @param request 事务与消息请求
     * @return 协同执行结果模型
     */
    @PostMapping("/tx-and-mq")
    public Result<TxMqCooperateVO> txAndMessageCooperate(@RequestBody @Valid TxMqCooperateRequest request) {
        AtomicBoolean beforeCommit = new AtomicBoolean(false);
        AtomicBoolean afterCommit = new AtomicBoolean(false);
        AtomicReference<TransactionCompletionStatus> statusRef = new AtomicReference<>();

        TransactionUtil.executeBeforeCommit(() -> beforeCommit.set(true));
        TransactionUtil.executeAfterCommit(() -> afterCommit.set(true));
        TransactionUtil.executeAfterCompletion(statusRef::set);

        // 模拟当前业务线程在消费前持有的原始上下文，并在 finally 确定性清理恢复请求线程
        String prevTraceId = MDC.get("traceId");
        String prevTenantId = TenantContextHolder.getTenantId();
        boolean prevIgnoreTenant = TenantContextHolder.isIgnoreTenant();
        String originTraceId = (prevTraceId == null || prevTraceId.isBlank())
                ? "TRACE-ORIGIN-" + IdUtil.fastSimpleUUID()
                : prevTraceId;
        String originTenantId = prevTenantId != null ? prevTenantId : "TENANT-ORIGIN";

        MDC.put("traceId", originTraceId);
        TenantContextHolder.setTenantId(originTenantId);
        TenantContextHolder.setIgnoreTenant(false);
        try {
            Map<String, Object> headers = new HashMap<>();
            MessageContextPropagator.inject(headers, request.getBizKey());
            // 模拟外部消息头携带 X-Ignore-Tenant: true，验证默认 Fail-Closed 防护与显式局部授权通道
            headers.put(MessageHeaderConstants.IGNORE_TENANT, "true");
            String msgTraceId = MessageContextPropagator.extractString(headers, MessageHeaderConstants.TRACE_ID);

            String consumedTraceId;
            boolean messageContextActivated;
            boolean inboundIgnoreTenantBlocked;
            try (MessageContextPropagator.ContextScope ignored = MessageContextPropagator.activate(headers)) {
                consumedTraceId = MDC.get("traceId");
                messageContextActivated = msgTraceId != null && msgTraceId.equals(consumedTraceId);
                inboundIgnoreTenantBlocked = !TenantContextHolder.isIgnoreTenant();
                log.info("消息消费作用域内上下文激活状态: traceId={}, activated={}, ignoreTenantBlocked={}",
                        consumedTraceId, messageContextActivated, inboundIgnoreTenantBlocked);
            }

            boolean trustedIgnoreTenantActivated;
            try (MessageContextPropagator.ContextScope ignored = MessageContextPropagator.activate(headers, true)) {
                trustedIgnoreTenantActivated = TenantContextHolder.isIgnoreTenant();
            }
            trustedIgnoreTenantActivated = trustedIgnoreTenantActivated && !TenantContextHolder.isIgnoreTenant();

            String restoredTraceId = MDC.get("traceId");
            String restoredTenantId = TenantContextHolder.getTenantId();
            boolean messageContextRestored = originTraceId.equals(restoredTraceId) && originTenantId.equals(restoredTenantId);

            MessagePayloadSerializer serializer = MessagePayloadSerializer.defaultSerializer();
            byte[] payloadBytes = serializer.serialize(request.getPayload());
            String hex = HexUtil.encodeHex(payloadBytes);
            String restoredPayload = serializer.deserialize(payloadBytes, String.class);

            boolean isFatal = false;
            String fatalReason = null;
            if (request.isSimulateFatalError()) {
                Exception poisonPill = new IllegalArgumentException("模拟载荷格式错误不可自愈毒丸异常");
                isFatal = FatalExceptionClassifier.isFatal(poisonPill);
                fatalReason = "IllegalArgumentException 被 FatalExceptionClassifier 判定为不可自愈毒丸异常，指导不予重试直接路由死信";
            }

            // 验证非致命异常白名单对称注册/注销逃生舱（独立异常子类隔离，不影响全局基类）
            boolean transientWhitelistOverridden;
            RecoverableSchemaDriftException sampleDriftEx = new RecoverableSchemaDriftException("可重试契约版本滞后");
            boolean fatalBeforeWhitelist = FatalExceptionClassifier.isFatal(sampleDriftEx);
            FatalExceptionClassifier.registerTransient(RecoverableSchemaDriftException.class);
            try {
                boolean fatalWhileWhitelisted = FatalExceptionClassifier.isFatal(sampleDriftEx);
                transientWhitelistOverridden = fatalBeforeWhitelist && !fatalWhileWhitelisted;
            } finally {
                FatalExceptionClassifier.unregisterTransient(RecoverableSchemaDriftException.class);
            }

            // 验证跨中间件出站投递异常契约与因果链保留
            MessageDeliveryException deliveryEx = new MessageDeliveryException(
                    "rabbitmq", "order.events.exchange", request.getBizKey(),
                    "模拟 Broker Confirm 超时", new IOException("Confirm timeout"));

            TxMqCooperateVO vo = TxMqCooperateVO.builder()
                    .bizKey(request.getBizKey())
                    .messageTraceId(msgTraceId)
                    .serializedHex(hex)
                    .deserializedPayload(restoredPayload)
                    .beforeCommitHookTriggered(beforeCommit.get())
                    .afterCommitHookTriggered(afterCommit.get())
                    .completionStatus(statusRef.get())
                    .fatalPoisonPill(isFatal)
                    .fatalReason(fatalReason)
                    .messageContextActivated(messageContextActivated)
                    .messageContextRestored(messageContextRestored)
                    .consumedTraceId(consumedTraceId)
                    .restoredTraceId(restoredTraceId)
                    .inboundIgnoreTenantBlocked(inboundIgnoreTenantBlocked)
                    .trustedIgnoreTenantActivated(trustedIgnoreTenantActivated)
                    .transientWhitelistOverridden(transientWhitelistOverridden)
                    .deliveryExceptionCode(deliveryEx.getCode())
                    .build();

            return Result.success(vo);
        } finally {
            if (prevTraceId == null) {
                MDC.remove("traceId");
            } else {
                MDC.put("traceId", prevTraceId);
            }
            if (prevTenantId == null) {
                TenantContextHolder.clear();
            } else {
                TenantContextHolder.setTenantId(prevTenantId);
                TenantContextHolder.setIgnoreTenant(prevIgnoreTenant);
            }
        }
    }

    /**
     * 5. 异步批量任务强类型超时汇聚与受管线程池协同
     *
     * @param request 批量汇聚请求
     * @return 强类型结果汇聚视图
     */
    @PostMapping("/batch-supply")
    public Result<AsyncBatchSupplyVO> batchSupply(@RequestBody @Valid AsyncBatchSupplyRequest request) {
        long start = System.currentTimeMillis();
        List<Supplier<String>> tasks = request.getMetrics().stream()
                .<Supplier<String>>map(metric -> () -> {
                    String threadName = Thread.currentThread().getName();
                    log.info("专属 report 线程池并发计算指标 [thread={}]: {}", threadName, metric);
                    return "FINANCE_METRIC_" + metric.toUpperCase();
                })
                .toList();

        List<String> results = AsyncUtil.supplyAll("report", tasks, Duration.ofSeconds(5));
        long cost = System.currentTimeMillis() - start;

        return Result.success(AsyncBatchSupplyVO.builder()
                .results(results)
                .executionTimeMs(cost)
                .totalTasks(results.size())
                .build());
    }

    /**
     * 6. 异步并行规则校验与快速失败早期短路拦截
     *
     * @param request 风控预检请求
     * @return 短路预检结果
     */
    @PostMapping("/risk-check")
    public Result<AsyncRiskCheckVO> riskCheck(@RequestBody @Valid AsyncRiskCheckRequest request) {
        long start = System.currentTimeMillis();
        List<Supplier<Integer>> tasks = request.getScores().stream()
                .<Supplier<Integer>>map(score -> () -> {
                    String threadName = Thread.currentThread().getName();
                    log.info("专属 export 线程池并发评估风控规则 [thread={}]: score={}", threadName, score);
                    return score;
                })
                .toList();

        boolean allPassed = AsyncUtil.allMatches("export", tasks, score -> score >= request.getSafetyThreshold(), Duration.ofSeconds(5));
        long cost = System.currentTimeMillis() - start;

        return Result.success(AsyncRiskCheckVO.builder()
                .allPassed(allPassed)
                .totalRules(request.getScores().size())
                .executionTimeMs(cost)
                .build());
    }

    /**
     * 7. 统一上下文治理、嵌套 RunAs、多语言 Locale 跨线程透传与上下文感知定时调度器闭环
     *
     * @return 上下文作用域还原、RunAs 栈复原、Locale 透传与受管定时调度观测视图
     */
    @PostMapping("/context-governance")
    public Result<ContextGovernanceVO> governContextAndScheduler() {
        LocaleContext prevLocale = LocaleContextHolder.getLocaleContext();
        String prevTraceId = MDC.get("traceId");
        String prevUser = UserContextHolder.getUserId();
        String prevTenant = TenantContextHolder.getTenantId();

        String traceId = "TRACE-GOV-" + IdUtil.fastSimpleUUID();
        MDC.put("traceId", traceId);
        UserContextHolder.setUserId("ops-admin-01");
        TenantContextHolder.setTenantId("tenant-governance-01");
        LocaleContextHolder.setLocale(Locale.JAPAN);

        ThreadPoolTaskScheduler scheduler = AsyncExecutorFactory.createScheduledExecutor("order-timeout", 1, Duration.ofSeconds(5));
        scheduler.initialize();
        try {
            // 1. AsyncContext.capture() + openScope() 声明式快照挂载与退出还原
            AsyncContext.ContextSnapshot captured = AsyncContext.capture();
            TenantContextHolder.setTenantId("tenant-temporary-override");
            boolean scopeMatchedInside;
            try (AsyncContext.ContextScope ignored = captured.openScope()) {
                scopeMatchedInside = "tenant-governance-01".equals(TenantContextHolder.getTenantId())
                        && traceId.equals(MDC.get("traceId"));
            }
            boolean asyncScopeRestored = scopeMatchedInside
                    && "tenant-temporary-override".equals(TenantContextHolder.getTenantId());
            TenantContextHolder.setTenantId("tenant-governance-01");

            // 2. UserContextHolder 嵌套 RunAs 切换与自动出栈还原
            AtomicReference<String> nestedUserRef = new AtomicReference<>();
            String restoredOuterUser = UserContextHolder.runWithUser("ops-admin-01", () -> {
                UserContextHolder.runWithUser("auditor-proxy-02", () -> nestedUserRef.set(UserContextHolder.getUserId()));
                return UserContextHolder.getUserId();
            });
            boolean runAsRestored = "auditor-proxy-02".equals(nestedUserRef.get())
                    && "ops-admin-01".equals(restoredOuterUser);

            // 3. LocaleAsyncContextSnapshotProvider 经由 SPI 自动跨线程池透传语种上下文
            String propagatedLocaleTag = AsyncUtil.supply("export", () -> LocaleContextHolder.getLocale().toLanguageTag()).join();

            // 4. AsyncExecutorFactory.createScheduledExecutor 透传上下文至定时延迟任务
            CountDownLatch latch = new CountDownLatch(1);
            AtomicReference<String> schedThreadRef = new AtomicReference<>();
            AtomicReference<String> schedTraceRef = new AtomicReference<>();
            AtomicReference<String> schedTenantRef = new AtomicReference<>();
            scheduler.schedule(() -> {
                schedThreadRef.set(Thread.currentThread().getName());
                schedTraceRef.set(MDC.get("traceId"));
                schedTenantRef.set(TenantContextHolder.getTenantId());
                latch.countDown();
            }, Instant.now().plusMillis(10));

            try {
                latch.await(3, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }

            return Result.success(ContextGovernanceVO.builder()
                    .asyncScopeRestored(asyncScopeRestored)
                    .runAsRestored(runAsRestored)
                    .nestedRunAsUser(nestedUserRef.get())
                    .restoredOuterUser(restoredOuterUser)
                    .propagatedLocaleTag(propagatedLocaleTag)
                    .scheduledThreadName(schedThreadRef.get())
                    .scheduledTraceId(schedTraceRef.get())
                    .scheduledTenantId(schedTenantRef.get())
                    .build());
        } finally {
            scheduler.shutdown();
            if (prevLocale != null) {
                LocaleContextHolder.setLocaleContext(prevLocale);
            } else {
                LocaleContextHolder.resetLocaleContext();
            }
            if (prevTraceId == null) {
                MDC.remove("traceId");
            } else {
                MDC.put("traceId", prevTraceId);
            }
            if (prevUser == null) {
                UserContextHolder.clear();
            } else {
                UserContextHolder.setUserId(prevUser);
            }
            if (prevTenant == null) {
                TenantContextHolder.clear();
            } else {
                TenantContextHolder.setTenantId(prevTenant);
            }
        }
    }

    /**
     * 演示用独立异常子类，用于安全验证 FatalExceptionClassifier.registerTransient / unregisterTransient 对称覆写
     */
    private static final class RecoverableSchemaDriftException extends IllegalArgumentException {
        private RecoverableSchemaDriftException(String message) {
            super(message);
        }
    }
}
