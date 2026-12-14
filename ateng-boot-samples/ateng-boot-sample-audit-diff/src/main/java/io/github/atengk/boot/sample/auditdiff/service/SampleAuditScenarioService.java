package io.github.atengk.boot.sample.auditdiff.service;

import io.github.atengk.boot.auditdiff.enums.DiffChangeType;
import io.github.atengk.boot.auditdiff.enums.DiffProtectionMode;
import io.github.atengk.boot.auditdiff.model.AuditDiffItem;
import io.github.atengk.boot.auditdiff.model.AuditDiffOptions;
import io.github.atengk.boot.auditdiff.model.AuditDiffRecord;
import io.github.atengk.boot.auditdiff.model.AuditDiffResult;
import io.github.atengk.boot.auditdiff.template.AuditDiffTemplate;
import io.github.atengk.boot.core.audit.OperateTypeEnum;
import io.github.atengk.boot.sample.auditdiff.config.SampleAuditRecordStore;
import io.github.atengk.boot.sample.auditdiff.config.SampleDictResolver;
import io.github.atengk.boot.sample.auditdiff.dto.AccountSecurityDiffRequest;
import io.github.atengk.boot.sample.auditdiff.dto.DiffOptionsPreviewRequest;
import io.github.atengk.boot.sample.auditdiff.dto.EmployeeAggregateRequest;
import io.github.atengk.boot.sample.auditdiff.dto.EmployeeLifecycleRequest;
import io.github.atengk.boot.sample.auditdiff.dto.OrderItemsDiffRequest;
import io.github.atengk.boot.sample.auditdiff.dto.OrderPreviewRecordRequest;
import io.github.atengk.boot.sample.auditdiff.dto.SystemParamDiffRequest;
import io.github.atengk.boot.sample.auditdiff.dto.TransactionalAuditRequest;
import io.github.atengk.boot.sample.auditdiff.dto.TruncationPreviewRequest;
import io.github.atengk.boot.sample.auditdiff.dto.UnchangedAuditRequest;
import io.github.atengk.boot.sample.auditdiff.model.AccountSecurityProfile;
import io.github.atengk.boot.sample.auditdiff.model.EmployeeAddress;
import io.github.atengk.boot.sample.auditdiff.model.EmployeeBriefRecord;
import io.github.atengk.boot.sample.auditdiff.model.EmployeeProfile;
import io.github.atengk.boot.sample.auditdiff.model.LargePayloadSnapshot;
import io.github.atengk.boot.sample.auditdiff.model.OrderAggregate;
import io.github.atengk.boot.sample.auditdiff.model.OrderLineItem;
import io.github.atengk.boot.sample.auditdiff.model.SystemConfigParam;
import io.github.atengk.boot.sample.auditdiff.vo.AuditDiffRecordVO;
import io.github.atengk.boot.sample.auditdiff.vo.AuditDiffResultVO;
import io.github.atengk.boot.sample.auditdiff.vo.AuditDispatchTrailVO;
import io.github.atengk.boot.sample.auditdiff.vo.DictBatchStatsVO;
import io.github.atengk.boot.sample.auditdiff.vo.TransactionalAuditVO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 对象变更 Diff 全场景体验业务编排服务
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SampleAuditScenarioService {

    private final AuditDiffTemplate auditDiffTemplate;
    private final TransactionTemplate transactionTemplate;
    private final SampleAuditRecordStore recordStore;
    private final SampleDictResolver dictResolver;

    /**
     * 演示主子表多源聚合：比对员工主档案并追加角色集合差集与扩展元数据后同步冻结分发
     *
     * @param request 员工聚合变更请求
     * @return 主线程冻结的不可变审计记录视图
     */
    public AuditDiffRecordVO diffAndRecordEmployeeAggregate(EmployeeAggregateRequest request) {
        EmployeeProfile oldProfile = EmployeeProfile.builder()
                .id(request.getEmployeeId())
                .name("张明")
                .deptCode("D001")
                .mobile("13812345678")
                .monthlySalary(new BigDecimal("15000.0"))
                .hireDate(LocalDate.of(2023, 5, 10))
                .address(new EmployeeAddress("上海", "A座"))
                .internalNote("旧内部备注-忽略比对")
                .updateTime(LocalDateTime.of(2026, 12, 1, 10, 0))
                .build();

        EmployeeProfile newProfile = EmployeeProfile.builder()
                .id(request.getEmployeeId())
                .name(request.getNewName())
                .deptCode(request.getNewDeptCode())
                .mobile(request.getNewMobile())
                .monthlySalary(request.getNewSalary())
                .hireDate(LocalDate.of(2023, 5, 10))
                .address(new EmployeeAddress(request.getNewCity(), "A座"))
                .internalNote("新内部备注-依然忽略")
                .updateTime(LocalDateTime.of(2026, 12, 14, 13, 0))
                .build();

        List<String> oldRoles = List.of("OPERATOR", "VIEWER");
        List<String> newRoles = request.getNewRoleCodes();

        AuditDiffRecord record = auditDiffTemplate.builder("EMPLOYEE", request.getEmployeeId(), OperateTypeEnum.UPDATE)
                .bizName("员工档案")
                .compareObject(oldProfile, newProfile)
                .compareCollection("roleCodes", "分配角色", oldRoles, newRoles, "ROLE", false, 20)
                .extra("source", "HR_PORTAL")
                .extra("approvalRemark", request.getApprovalRemark() != null ? request.getApprovalRemark() : "")
                .buildAndRecord();
        return AuditDiffRecordVO.from(record);
    }

    /**
     * 演示单边创建（oldObj = null）与单边删除（newObj = null）全字段语义展开
     *
     * @param request 单边生命周期请求
     * @return 差异计算结果视图
     */
    public AuditDiffResultVO diffEmployeeLifecycle(EmployeeLifecycleRequest request) {
        EmployeeProfile target = EmployeeProfile.builder()
                .id(request.getEmployeeId())
                .name(request.getName())
                .deptCode(request.getDeptCode())
                .mobile(request.getMobile())
                .monthlySalary(new BigDecimal("16000.00"))
                .hireDate(LocalDate.of(2026, 12, 14))
                .build();

        AuditDiffResult result = request.isDeleteMode()
                ? auditDiffTemplate.diff("EMPLOYEE", request.getEmployeeId(), OperateTypeEnum.DELETE, target, null)
                : auditDiffTemplate.diff("EMPLOYEE", request.getEmployeeId(), OperateTypeEnum.INSERT, null, target);
        return AuditDiffResultVO.from(result);
    }

    /**
     * 演示 Java Record 扫描、ANNOTATED_ONLY 模式与单次 treatBlankAsNull 参数覆写
     *
     * @param request 选项预览请求
     * @return 差异计算结果视图
     */
    public AuditDiffResultVO previewRecordAndOptions(DiffOptionsPreviewRequest request) {
        EmployeeBriefRecord oldBrief = new EmployeeBriefRecord("NO-001", request.getOldDisplayName(), request.getOldBio());
        EmployeeBriefRecord newBrief = new EmployeeBriefRecord("NO-999", request.getNewDisplayName(), request.getNewBio());

        AuditDiffOptions options = AuditDiffOptions.builder()
                .bizId("NO-001")
                .treatBlankAsNull(request.isTreatBlankAsNull())
                .build();
        AuditDiffResult result = auditDiffTemplate.diff(oldBrief, newBrief, options);
        return AuditDiffResultVO.from(result);
    }

    /**
     * 演示先通过 AuditDiffBuilder 组合 compareField、compareKeyedCollection 与 addItem 生成预览结果，再显式调用 record 投递留痕
     *
     * @param request 预览并投递留痕请求
     * @return 冻结后的审计记录视图
     */
    public AuditDiffRecordVO previewAndRecordOrder(OrderPreviewRecordRequest request) {
        List<OrderLineItem> oldItems = List.of(
                OrderLineItem.builder()
                        .skuId("SKU-A01")
                        .skuName("工业无线扫码枪")
                        .quantity(1)
                        .unitPrice(new BigDecimal("320.00"))
                        .warehouseDept("D003")
                        .build()
        );
        List<OrderLineItem> newItems = List.of(
                OrderLineItem.builder()
                        .skuId("SKU-A01")
                        .skuName("工业无线扫码枪")
                        .quantity(request.getItem1NewQty())
                        .unitPrice(new BigDecimal("320.00"))
                        .warehouseDept("D003")
                        .build()
        );

        AuditDiffResult previewResult = auditDiffTemplate.builder("SALES_ORDER", request.getOrderNo(), OperateTypeEnum.UPDATE)
                .bizName("销售订单")
                .compareField("remark", "审批备注", request.getOldRemark(), request.getNewRemark(), "", 1)
                .compareKeyedCollection("items", "订单明细", oldItems, newItems, "skuId", 10)
                .addItem(AuditDiffItem.builder()
                        .fieldPath("manualReviewFlag")
                        .fieldName("manualReviewFlag")
                        .fieldLabel("人工复核项")
                        .changeType(DiffChangeType.MODIFIED)
                        .oldRawValue("PENDING")
                        .newRawValue("APPROVED")
                        .oldDisplayValue("待复核")
                        .newDisplayValue(request.getManualConfirmItemLabel())
                        .protectionMode(DiffProtectionMode.NONE)
                        .order(20)
                        .build())
                .build();

        AuditDiffOptions recordOptions = AuditDiffOptions.builder()
                .extra(Map.of("source", "ORDER_PREVIEW_CONFIRM"))
                .build();
        AuditDiffRecord record = auditDiffTemplate.record(previewResult, recordOptions);
        return AuditDiffRecordVO.from(record);
    }

    /**
     * 演示复合对象集合 elementKey 主键对齐下钻与批量字典防 N+1 解析
     *
     * @param request 订单明细变更请求
     * @return 差异结果及实际触发 resolveBatch 次数统计
     */
    public DictBatchStatsVO diffOrderItemsWithBatchDict(OrderItemsDiffRequest request) {
        dictResolver.resetStats();

        OrderAggregate oldOrder = OrderAggregate.builder()
                .orderNo(request.getOrderNo())
                .statusCode("PAID")
                .ownerDept("D003")
                .totalAmount(new BigDecimal("1000.00"))
                .tags(List.of("VIP", "INVOICE"))
                .items(List.of(
                        OrderLineItem.builder()
                                .skuId("SKU-A01")
                                .skuName("工业无线扫码枪")
                                .quantity(2)
                                .unitPrice(new BigDecimal("320.00"))
                                .warehouseDept("D003")
                                .build(),
                        OrderLineItem.builder()
                                .skuId("SKU-B02")
                                .skuName("热敏标签纸箱")
                                .quantity(10)
                                .unitPrice(new BigDecimal("36.00"))
                                .warehouseDept("D003")
                                .build()
                ))
                .approvalSteps(List.of("主管审核", "财务复核"))
                .build();

        List<OrderLineItem> newItems = new ArrayList<>();
        newItems.add(OrderLineItem.builder()
                .skuId("SKU-A01")
                .skuName("工业无线扫码枪")
                .quantity(request.getItem1NewQty())
                .unitPrice(request.getItem1NewPrice())
                .warehouseDept(request.getNewOwnerDept())
                .build());
        if (!request.isRemoveItem2()) {
            newItems.add(OrderLineItem.builder()
                    .skuId("SKU-B02")
                    .skuName("热敏标签纸箱")
                    .quantity(10)
                    .unitPrice(new BigDecimal("36.00"))
                    .warehouseDept("D003")
                    .build());
        }
        if (request.isAddItem3()) {
            newItems.add(OrderLineItem.builder()
                    .skuId("SKU-C03")
                    .skuName("防静电包装袋")
                    .quantity(50)
                    .unitPrice(new BigDecimal("2.50"))
                    .warehouseDept(request.getNewOwnerDept())
                    .build());
        }

        OrderAggregate newOrder = OrderAggregate.builder()
                .orderNo(request.getOrderNo())
                .statusCode(request.getNewStatusCode())
                .ownerDept(request.getNewOwnerDept())
                .totalAmount(new BigDecimal("1855.00"))
                .tags(List.of("VIP", "URGENT"))
                .items(newItems)
                .approvalSteps(List.of("财务复核", "主管审核"))
                .build();

        AuditDiffOptions options = AuditDiffOptions.builder()
                .bizId(request.getOrderNo())
                .build();
        AuditDiffResult result = auditDiffTemplate.diff(oldOrder, newOrder, options);

        return DictBatchStatsVO.builder()
                .diffResult(AuditDiffResultVO.from(result))
                .resolveBatchCalls(dictResolver.getBatchCallCount())
                .build();
    }

    /**
     * 演示大报文单值截断、明细条目截断与摘要长度防爆三重护栏
     *
     * @param request 截断阈值预览请求
     * @return 含截断标记的差异计算结果视图
     */
    public AuditDiffResultVO previewTruncationGuard(TruncationPreviewRequest request) {
        String oldText = "OLD-" + "A".repeat(request.getTextLength());
        String newText = "NEW-" + "B".repeat(request.getTextLength());

        Map<String, String> oldMap = new LinkedHashMap<>();
        Map<String, String> newMap = new LinkedHashMap<>();
        for (int i = 1; i <= request.getMapEntryCount(); i++) {
            String key = "node_" + i;
            oldMap.put(key, "val-old-" + i);
            newMap.put(key, "val-new-" + i);
        }

        LargePayloadSnapshot oldSnap = LargePayloadSnapshot.builder()
                .description(oldText)
                .shortNote("原始审批备注文案-0123456789")
                .properties(oldMap)
                .build();
        LargePayloadSnapshot newSnap = LargePayloadSnapshot.builder()
                .description(newText)
                .shortNote("更新后超长审批备注文案-ABCDEFGHIJKLMNOPQRSTUVWXYZ")
                .properties(newMap)
                .build();

        AuditDiffOptions options = AuditDiffOptions.builder()
                .bizId("TRUNC-DEMO-01")
                .maxValueLength(request.getMaxValueLength())
                .maxDiffItems(request.getMaxDiffItems())
                .maxSummaryLength(request.getMaxSummaryLength())
                .build();
        AuditDiffResult result = auditDiffTemplate.diff(oldSnap, newSnap, options);
        return AuditDiffResultVO.from(result);
    }

    /**
     * 演示账号安全档案三道安全防线精准对照（PII 脱敏、防线 2 词尾与显式加密熔断、非敏元数据防误杀）
     *
     * @param request 账号安全变更请求
     * @return 零明文对照差异结果视图
     */
    public AuditDiffResultVO diffAccountSecurity(AccountSecurityDiffRequest request) {
        LocalDateTime baseExpire = LocalDateTime.of(2026, 12, 31, 23, 59, 0);
        AccountSecurityProfile oldProfile = AccountSecurityProfile.builder()
                .mobile("13800001111")
                .idCard("110101199001011234")
                .bankCard("6222021001199887766")
                .loginPassword("DemoInitPwd@2026")
                .apiSecretKey("demo-api-secret-v1")
                .webhookKey("demo-wh-key-v1")
                .salaryCipher("ENC_V1_SAMPLE_20000")
                .passwordRetryCount(0)
                .tokenExpireTime(baseExpire)
                .build();

        AccountSecurityProfile newProfile = AccountSecurityProfile.builder()
                .mobile(request.getNewMobile())
                .idCard(request.getNewIdCard())
                .bankCard(request.getNewBankCard())
                .loginPassword(request.getNewLoginPassword())
                .apiSecretKey(request.getNewApiSecretKey())
                .webhookKey(request.getNewWebhookKey())
                .salaryCipher(request.getNewSalaryCipher())
                .passwordRetryCount(request.getNewPasswordRetryCount())
                .tokenExpireTime(request.isExtendTokenExpire() ? baseExpire.plusDays(30) : baseExpire)
                .build();

        AuditDiffResult result = auditDiffTemplate.diff("ACCOUNT_SECURITY", "SEC-1001", OperateTypeEnum.UPDATE, oldProfile, newProfile);
        return AuditDiffResultVO.from(result);
    }

    /**
     * 演示防线 3 动态条件敏感遮蔽（SystemConfigParam 宿主标记判定 + Map 动态敏感键按特征前缀遮蔽）
     *
     * @param request 系统参数变更请求
     * @return 动态遮蔽差异结果视图
     */
    public AuditDiffResultVO diffSystemParams(SystemParamDiffRequest request) {
        SystemConfigParam oldParam = SystemConfigParam.builder()
                .paramKey(request.getParamKey())
                .paramValue(request.getOldValue())
                .sensitive(request.isSensitive())
                .remark("变更前系统配置")
                .build();

        SystemConfigParam newParam = SystemConfigParam.builder()
                .paramKey(request.getParamKey())
                .paramValue(request.getNewValue())
                .sensitive(request.isSensitive())
                .remark("变更后系统配置")
                .build();

        Map<String, String> oldDynamicMap = new LinkedHashMap<>();
        oldDynamicMap.put("secret.webhookEndpoint", "https://example.invalid/hook-v1");
        oldDynamicMap.put("app.region", "cn-shanghai-a");

        Map<String, String> newDynamicMap = request.getNewDynamicMap() != null
                ? request.getNewDynamicMap()
                : Collections.emptyMap();

        AuditDiffResult result = auditDiffTemplate.builder("SYS_PARAM", request.getParamKey(), OperateTypeEnum.UPDATE)
                .bizName("系统参数")
                .compareObject(oldParam, newParam)
                .compareMap("params", "扩展参数", oldDynamicMap, newDynamicMap, 20)
                .build();
        return AuditDiffResultVO.from(result);
    }

    /**
     * 演示 Spring 事务同步：提交后触发异步存储与事件发布，异常回滚则绝不产出幻影审计记录
     *
     * @param request 事务提交/回滚对照请求
     * @return 事务提交与记录入库对照结果视图
     */
    public TransactionalAuditVO executeTransactionalDiff(TransactionalAuditRequest request) {
        int countBefore = recordStore.getStoredCount();
        final String[] frozenRecordId = new String[1];

        if (request.isSimulateRollback()) {
            try {
                transactionTemplate.executeWithoutResult(status -> {
                    AuditDiffRecord frozen = performTxDiffAndRecord(request);
                    frozenRecordId[0] = frozen != null ? frozen.getRecordId() : null;
                    throw new IllegalStateException("模拟业务异常触发事务回滚");
                });
            } catch (IllegalStateException ex) {
                log.info("事务回滚演示完成，已拦截回滚原因: {}", ex.getMessage());
                return TransactionalAuditVO.builder()
                        .committed(false)
                        .rolledBack(true)
                        .rollbackReason(ex.getMessage())
                        .recordId(frozenRecordId[0])
                        .storedCountBefore(countBefore)
                        .storedCountAfter(recordStore.getStoredCount())
                        .build();
            }
        }

        transactionTemplate.executeWithoutResult(status -> {
            AuditDiffRecord frozen = performTxDiffAndRecord(request);
            frozenRecordId[0] = frozen != null ? frozen.getRecordId() : null;
        });

        try {
            recordStore.awaitCounts(countBefore + 1, countBefore + 1, 2000L);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }

        return TransactionalAuditVO.builder()
                .committed(true)
                .rolledBack(false)
                .recordId(frozenRecordId[0])
                .storedCountBefore(countBefore)
                .storedCountAfter(recordStore.getStoredCount())
                .build();
    }

    /**
     * 演示无字段变更时的默认静默跳过与开启 recordWhenUnchanged 后的强制留痕
     *
     * @param request 无变更对照请求
     * @return 审计记录视图（静默跳过时 hasChanged=false 且 recordId 为空）
     */
    public AuditDiffRecordVO checkUnchangedDispatch(UnchangedAuditRequest request) {
        EmployeeProfile sameBefore = EmployeeProfile.builder()
                .id(request.getEmployeeId())
                .name("李华")
                .deptCode("D001")
                .mobile("13600001111")
                .monthlySalary(new BigDecimal("12000.00"))
                .hireDate(LocalDate.of(2024, 3, 1))
                .build();

        EmployeeProfile sameAfter = EmployeeProfile.builder()
                .id(request.getEmployeeId())
                .name("李华")
                .deptCode("D001")
                .mobile("13600001111")
                .monthlySalary(new BigDecimal("12000"))
                .hireDate(LocalDate.of(2024, 3, 1))
                .build();

        AuditDiffOptions options = AuditDiffOptions.builder()
                .bizId(request.getEmployeeId())
                .operateType(OperateTypeEnum.UPDATE)
                .recordWhenUnchanged(request.isRecordWhenUnchanged())
                .build();

        AuditDiffRecord record = auditDiffTemplate.diffAndRecord(sameBefore, sameAfter, options);
        return AuditDiffRecordVO.from(record);
    }

    /**
     * 查询内存审计存储累计记录、领域事件统计与最近异步线程透传的四维上下文快照
     *
     * @return 审计流水总览视图
     */
    public AuditDispatchTrailVO getAuditTrail() {
        List<AuditDiffRecord> stored = recordStore.getRecords();
        List<AuditDiffRecordVO> recordVos = stored.isEmpty()
                ? Collections.emptyList()
                : stored.stream().map(AuditDiffRecordVO::from).toList();
        return AuditDispatchTrailVO.builder()
                .storedCount(recordStore.getStoredCount())
                .eventCount(recordStore.getEventCount())
                .lastAsyncTraceId(recordStore.getLastAsyncTraceId())
                .lastAsyncTenantId(recordStore.getLastAsyncTenantId())
                .lastAsyncUserId(recordStore.getLastAsyncUserId())
                .records(recordVos)
                .build();
    }

    /**
     * 清空内存审计快照与统计计数器
     */
    public void clearAuditTrail() {
        recordStore.clear();
        dictResolver.resetStats();
    }

    private AuditDiffRecord performTxDiffAndRecord(TransactionalAuditRequest request) {
        EmployeeProfile oldProfile = EmployeeProfile.builder()
                .id(request.getEmployeeId())
                .name("陈晓")
                .deptCode("D001")
                .mobile("13500009999")
                .monthlySalary(new BigDecimal("14000.00"))
                .hireDate(LocalDate.of(2024, 1, 15))
                .build();

        EmployeeProfile newProfile = EmployeeProfile.builder()
                .id(request.getEmployeeId())
                .name(request.getNewName())
                .deptCode(request.getNewDeptCode())
                .mobile("13500009999")
                .monthlySalary(new BigDecimal("14000.00"))
                .hireDate(LocalDate.of(2024, 1, 15))
                .build();

        return auditDiffTemplate.diffAndRecord("EMPLOYEE", request.getEmployeeId(), OperateTypeEnum.UPDATE, oldProfile, newProfile);
    }
}
