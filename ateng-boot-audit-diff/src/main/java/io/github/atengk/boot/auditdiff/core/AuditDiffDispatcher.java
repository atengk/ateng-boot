package io.github.atengk.boot.auditdiff.core;

import io.github.atengk.boot.auditdiff.event.AuditDiffRecordedEvent;
import io.github.atengk.boot.auditdiff.exception.AuditDiffException;
import io.github.atengk.boot.auditdiff.exception.AuditDiffResultCode;
import io.github.atengk.boot.auditdiff.model.AuditDiffOptions;
import io.github.atengk.boot.auditdiff.model.AuditDiffRecord;
import io.github.atengk.boot.auditdiff.model.AuditDiffResult;
import io.github.atengk.boot.auditdiff.properties.AuditDiffProperties;
import io.github.atengk.boot.auditdiff.spi.AuditDiffOperatorProvider;
import io.github.atengk.boot.auditdiff.spi.AuditDiffStorageProvider;
import io.github.atengk.boot.auditdiff.spi.DefaultAuditDiffStorageProvider;
import io.github.atengk.boot.core.context.AsyncContext;
import io.github.atengk.boot.core.context.MessageContextPropagator;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.util.AsyncUtil;
import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.core.util.TransactionUtil;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.context.ApplicationEventPublisher;

import java.time.LocalDateTime;
import java.util.Objects;
import java.util.concurrent.Executor;

/**
 * 变更审计记录上下文冻结与事务级异步分发协调器
 * 在调用方主业务线程内同步冻结链路、租户与操作人上下文快照，并依托 Core {@link TransactionUtil}
 * 与 {@link AsyncContext} 实现事务提交后受管异步双轨派发及旁路异常隔离
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Slf4j
public class AuditDiffDispatcher {

    private final AuditDiffProperties properties;
    private final AuditDiffStorageProvider storageProvider;
    private final AuditDiffOperatorProvider operatorProvider;
    private final ApplicationEventPublisher eventPublisher;
    private final Executor executor;

    /**
     * 构造变更审计分发协调器
     *
     * @param properties       全局配置属性
     * @param storageProvider  审计记录持久化 SPI（缺省回退 SLF4J JSON 默认实现）
     * @param operatorProvider 操作人解析 SPI（缺省回退 Core UserContextHolder）
     * @param eventPublisher   Spring 事件发布器（可为 null）
     * @param executor         自定义异步执行器（可为 null，默认委托 Core AsyncUtil.getExecutor()）
     */
    public AuditDiffDispatcher(AuditDiffProperties properties,
                               AuditDiffStorageProvider storageProvider,
                               AuditDiffOperatorProvider operatorProvider,
                               ApplicationEventPublisher eventPublisher,
                               Executor executor) {
        this.properties = properties != null ? properties : new AuditDiffProperties();
        this.storageProvider = storageProvider != null ? storageProvider : new DefaultAuditDiffStorageProvider();
        this.operatorProvider = operatorProvider != null ? operatorProvider : () -> null;
        this.eventPublisher = eventPublisher;
        this.executor = executor;
    }

    /**
     * 冻结主线程上下文并分发对象变更审计结果（使用默认选项）
     *
     * @param result 变更计算结果
     * @return 主线程冻结的不可变审计记录；若无变更且未开启强制留痕则静默返回 null
     */
    public AuditDiffRecord dispatch(AuditDiffResult result) {
        return dispatch(result, AuditDiffOptions.defaults());
    }

    /**
     * 冻结主线程上下文并分发对象变更审计结果
     *
     * @param result  变更计算结果
     * @param options 单次参数覆写选项
     * @return 主线程冻结的不可变审计记录；若无变更且未开启强制留痕则静默返回 null
     */
    public AuditDiffRecord dispatch(AuditDiffResult result, AuditDiffOptions options) {
        if (result == null) {
            throw new AuditDiffException(AuditDiffResultCode.INVALID_PARAMETER, "AuditDiffResult 不能为空");
        }
        if (!hasText(result.getBizType())) {
            throw new AuditDiffException(AuditDiffResultCode.INVALID_PARAMETER, "AuditDiffResult.bizType 不能为空");
        }
        AuditDiffOptions effectiveOptions = options != null ? options : AuditDiffOptions.defaults();
        boolean recordWhenUnchanged = effectiveOptions.getRecordWhenUnchanged() != null
                ? effectiveOptions.getRecordWhenUnchanged()
                : properties.isRecordWhenUnchanged();
        if (!result.isHasChanged() && !recordWhenUnchanged) {
            return null;
        }

        AuditDiffRecord record = freezeRecord(result, effectiveOptions);
        AuditDiffProperties.DispatchProperties dispatchProps = properties.getDispatch();

        Runnable dispatchTask = () -> executeBypassIsolated(record, dispatchProps);
        if (dispatchProps.isAfterCommit()) {
            if (dispatchProps.isAsync()) {
                TransactionUtil.executeAfterCommitAsync(dispatchTask, executor);
            } else {
                TransactionUtil.executeAfterCommit(dispatchTask);
            }
        } else if (dispatchProps.isAsync()) {
            Runnable wrapped = AsyncContext.wrap(dispatchTask);
            Executor targetExecutor = executor != null ? executor : AsyncUtil.getExecutor();
            try {
                targetExecutor.execute(wrapped);
            } catch (Throwable ex) {
                log.warn("变更审计异步投递提交至线程池失败，已旁路隔离: recordId={}, bizType={}, error={}",
                        record.getRecordId(), record.getBizType(), ex.getMessage(), ex);
            }
        } else {
            dispatchTask.run();
        }

        return record;
    }

    private AuditDiffRecord freezeRecord(AuditDiffResult result, AuditDiffOptions options) {
        String traceId = MDC.get(MessageContextPropagator.MDC_TRACE_ID_KEY);
        String tenantId = safeGetTenantId();

        String currentUserId = safeResolveOperatorUserId();
        boolean hasExplicitUserId = hasText(options.getOperatorUserId());
        String resolvedUserId = hasExplicitUserId ? options.getOperatorUserId().trim() : currentUserId;
        boolean matchesCurrentUser = !hasExplicitUserId || Objects.equals(resolvedUserId, currentUserId);

        String resolvedUserName = hasText(options.getOperatorUserName())
                ? options.getOperatorUserName().trim()
                : (matchesCurrentUser ? safeResolveOperatorUserName() : null);
        String originalUserId = matchesCurrentUser ? safeResolveOriginalUserId() : null;
        boolean runAs = matchesCurrentUser && safeResolveRunAs();

        return AuditDiffRecord.builder()
                .recordId(IdUtil.fastSimpleUUID())
                .traceId(traceId)
                .tenantId(tenantId)
                .operatorUserId(resolvedUserId)
                .operatorUserName(resolvedUserName)
                .originalUserId(originalUserId)
                .runAs(runAs)
                .occurredAt(LocalDateTime.now(properties.resolveZoneId()))
                .bizType(result.getBizType())
                .bizName(result.getBizName())
                .bizId(result.getBizId())
                .operateType(result.getOperateType())
                .hasChanged(result.isHasChanged())
                .changedCount(result.getChangedCount())
                .totalChangedCount(result.getTotalChangedCount())
                .truncated(result.isTruncated())
                .summary(result.getSummary())
                .items(result.getItems())
                .extra(options.getExtra())
                .build();
    }

    private void executeBypassIsolated(AuditDiffRecord record, AuditDiffProperties.DispatchProperties dispatchProps) {
        if (storageProvider != null) {
            try {
                storageProvider.store(record);
            } catch (Throwable ex) {
                log.warn("变更审计存储提供者执行失败，已受控旁路隔离: recordId={}, bizType={}, error={}",
                        record.getRecordId(), record.getBizType(), ex.getMessage(), ex);
            }
        }
        if (dispatchProps.isPublishEvent() && eventPublisher != null) {
            try {
                eventPublisher.publishEvent(new AuditDiffRecordedEvent(this, record));
            } catch (Throwable ex) {
                log.warn("变更审计领域事件发布或监听处理失败，已受控旁路隔离: recordId={}, bizType={}, error={}",
                        record.getRecordId(), record.getBizType(), ex.getMessage(), ex);
            }
        }
    }

    private String safeGetTenantId() {
        try {
            return TenantContextHolder.getTenantId();
        } catch (Throwable ex) {
            log.warn("读取当前租户上下文失败: {}", ex.getMessage());
            return null;
        }
    }

    private String safeResolveOperatorUserId() {
        try {
            return operatorProvider.getOperatorUserId();
        } catch (Throwable ex) {
            log.warn("解析当前操作人 ID 失败，已回退默认上下文: {}", ex.getMessage());
            return UserContextHolder.getUserId();
        }
    }

    private String safeResolveOperatorUserName() {
        try {
            return operatorProvider.getOperatorUserName();
        } catch (Throwable ex) {
            log.warn("解析当前操作人姓名失败，已安全降级为 null: {}", ex.getMessage());
            return null;
        }
    }

    private String safeResolveOriginalUserId() {
        try {
            return operatorProvider.getOriginalUserId();
        } catch (Throwable ex) {
            log.warn("解析原始操作人标识失败，已回退默认上下文: {}", ex.getMessage());
            return UserContextHolder.getOriginalUserId();
        }
    }

    private boolean safeResolveRunAs() {
        try {
            return operatorProvider.isRunAs();
        } catch (Throwable ex) {
            log.warn("解析身份模拟态标记失败，已回退默认上下文: {}", ex.getMessage());
            return UserContextHolder.isRunAs();
        }
    }

    private static boolean hasText(String text) {
        return text != null && !text.isBlank();
    }
}
