package io.github.atengk.boot.auditdiff;

import io.github.atengk.boot.auditdiff.annotation.DiffField;
import io.github.atengk.boot.auditdiff.annotation.DiffIgnore;
import io.github.atengk.boot.auditdiff.annotation.DiffObject;
import io.github.atengk.boot.auditdiff.core.AuditDiffEngine;
import io.github.atengk.boot.auditdiff.enums.DiffChangeType;
import io.github.atengk.boot.auditdiff.enums.DiffProtectionMode;
import io.github.atengk.boot.auditdiff.enums.DiffScanMode;
import io.github.atengk.boot.auditdiff.exception.AuditDiffException;
import io.github.atengk.boot.auditdiff.exception.AuditDiffResultCode;
import io.github.atengk.boot.auditdiff.model.AuditDiffItem;
import io.github.atengk.boot.auditdiff.model.AuditDiffOptions;
import io.github.atengk.boot.auditdiff.model.AuditDiffResult;
import io.github.atengk.boot.auditdiff.properties.AuditDiffProperties;
import io.github.atengk.boot.auditdiff.spi.DefaultDiffSummaryFormatter;
import io.github.atengk.boot.auditdiff.template.AuditDiffTemplate;
import io.github.atengk.boot.core.audit.OperateTypeEnum;
import io.github.atengk.boot.core.enums.IBaseEnum;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link AuditDiffTemplate} 单对象精准比对黑盒单元测试
 *
 * @author Ateng
 * @since 2026-12-14
 */
class AuditDiffTemplateBasicDiffTest {

    private AuditDiffTemplate createTemplate(AuditDiffProperties properties) {
        return new AuditDiffTemplate(new AuditDiffEngine(properties, new DefaultDiffSummaryFormatter()));
    }

    @Test
    void shouldComparePojoWithInheritanceNoiseExclusionAndPrecisionNormalization() {
        AuditDiffTemplate template = createTemplate(new AuditDiffProperties());

        OrderSnapshot oldOrder = new OrderSnapshot();
        oldOrder.setId(1001L);
        oldOrder.setCreateTime(LocalDateTime.of(2026, 12, 1, 10, 0));
        oldOrder.setUpdateTime(LocalDateTime.of(2026, 12, 1, 10, 0));
        oldOrder.setVersion(1);
        oldOrder.setTitle("年度采购单");
        oldOrder.setAmount(new BigDecimal("100.50"));
        oldOrder.setDiscount(new BigDecimal("0.00"));
        oldOrder.setStatusCode(1);
        oldOrder.setPriority(OrderPriority.NORMAL);
        oldOrder.setAttachment(new byte[]{1, 2, 3});
        oldOrder.setCreatedAtInstant(OffsetDateTime.of(2026, 12, 14, 12, 0, 0, 0, ZoneOffset.ofHours(8)).toInstant());
        oldOrder.setRemark("");
        oldOrder.setInternalSecretHash("hash-v1");

        OrderSnapshot newOrder = new OrderSnapshot();
        newOrder.setId(1001L);
        newOrder.setCreateTime(LocalDateTime.of(2026, 12, 1, 10, 0));
        // 仅噪音字段变化应自动忽略
        newOrder.setUpdateTime(LocalDateTime.of(2026, 12, 14, 12, 0));
        newOrder.setVersion(2);
        newOrder.setTitle("年度采购单-修订");
        // BigDecimal 语义等值（100.50 vs 100.500）且 0.00 -> 0 也不应误报
        newOrder.setAmount(new BigDecimal("100.500"));
        newOrder.setDiscount(BigDecimal.ZERO);
        newOrder.setStatusCode(2);
        newOrder.setPriority(OrderPriority.HIGH);
        newOrder.setAttachment(new byte[]{1, 2, 3, 4});
        // 同一瞬间跨时区偏移（UTC 04:00 == +08:00 12:00）应判定相等
        newOrder.setCreatedAtInstant(Instant.parse("2026-12-14T04:00:00Z"));
        // 空串 "" 与 null 默认视为变更
        newOrder.setRemark(null);
        // @DiffIgnore 高优先级排除
        newOrder.setInternalSecretHash("hash-v2");

        AuditDiffResult result = template.diff(oldOrder, newOrder);

        assertThat(result.isHasChanged()).isTrue();
        assertThat(result.getBizType()).isEqualTo("ORDER");
        assertThat(result.getBizName()).isEqualTo("采购订单");
        assertThat(result.getBizId()).isEqualTo("1001");
        assertThat(result.getOperateType()).isEqualTo(OperateTypeEnum.UPDATE);
        assertThat(result.isTruncated()).isFalse();
        assertThat(result.getItems())
                .extracting(AuditDiffItem::getFieldName)
                .containsExactly("title", "statusCode", "priority", "remark", "attachment");

        AuditDiffItem statusItem = result.getItems().get(1);
        assertThat(statusItem.getChangeType()).isEqualTo(DiffChangeType.MODIFIED);
        assertThat(statusItem.getOldRawValue()).isEqualTo("1");
        assertThat(statusItem.getOldDisplayValue()).isEqualTo("待审批");
        assertThat(statusItem.getNewRawValue()).isEqualTo("2");
        assertThat(statusItem.getNewDisplayValue()).isEqualTo("已通过");
        assertThat(statusItem.getProtectionMode()).isEqualTo(DiffProtectionMode.NONE);

        AuditDiffItem priorityItem = result.getItems().get(2);
        assertThat(priorityItem.getOldRawValue()).isEqualTo("NORMAL");
        assertThat(priorityItem.getOldDisplayValue()).isEqualTo("普通");
        assertThat(priorityItem.getNewRawValue()).isEqualTo("HIGH");
        assertThat(priorityItem.getNewDisplayValue()).isEqualTo("加急");

        AuditDiffItem remarkItem = result.getItems().get(3);
        assertThat(remarkItem.getChangeType()).isEqualTo(DiffChangeType.REMOVED);
        assertThat(remarkItem.getOldRawValue()).isEqualTo("");
        assertThat(remarkItem.getNewRawValue()).isNull();

        AuditDiffItem binaryItem = result.getItems().get(4);
        assertThat(binaryItem.getOldDisplayValue()).isEqualTo("[binary:3B]");
        assertThat(binaryItem.getNewDisplayValue()).isEqualTo("[binary:4B]");

        assertThat(result.getSummary()).contains("修改采购订单[1001]").contains("订单状态(待审批 -> 已通过)");
    }

    @Test
    void shouldSupportJavaRecordAnnotatedOnlyAndTreatBlankAsNull() {
        AuditDiffTemplate template = createTemplate(new AuditDiffProperties());

        UserProfileRecord oldRecord = new UserProfileRecord(
                2001L, "张三", "  ", new BigDecimal("100.00"), LocalDate.of(2026, 12, 1), "unannotated-1"
        );
        UserProfileRecord newRecord = new UserProfileRecord(
                2001L, "张三", null, new BigDecimal("200.00"), LocalDate.of(2026, 12, 14), "unannotated-2"
        );

        AuditDiffResult result = template.diff(oldRecord, newRecord, AuditDiffOptions.builder()
                .treatBlankAsNull(true)
                .build());

        // UserProfileRecord 声明 ANNOTATED_ONLY，未标注 字段 unannotatedField 不参与；bio 空白与 null 归一化相等
        assertThat(result.isHasChanged()).isTrue();
        assertThat(result.getItems())
                .extracting(AuditDiffItem::getFieldName)
                .containsExactly("creditLimit", "birthday");

        AuditDiffItem limitItem = result.getItems().get(0);
        assertThat(limitItem.getOldDisplayValue()).isEqualTo("100");
        assertThat(limitItem.getNewDisplayValue()).isEqualTo("200");

        AuditDiffItem dateItem = result.getItems().get(1);
        assertThat(dateItem.getOldDisplayValue()).isEqualTo("2026/12/01");
        assertThat(dateItem.getNewDisplayValue()).isEqualTo("2026/12/14");
    }

    @Test
    void shouldExpandAddedAndRemovedItemsWhenOneSideIsNull() {
        AuditDiffTemplate template = createTemplate(new AuditDiffProperties());

        OrderSnapshot created = new OrderSnapshot();
        created.setId(3001L);
        created.setTitle("新立项单");
        created.setAmount(new BigDecimal("500.000"));
        created.setStatusCode(1);

        AuditDiffResult addResult = template.diff(null, created);
        assertThat(addResult.isHasChanged()).isTrue();
        assertThat(addResult.getOperateType()).isEqualTo(OperateTypeEnum.INSERT);
        assertThat(addResult.getItems()).allSatisfy(item -> {
            assertThat(item.getChangeType()).isEqualTo(DiffChangeType.ADDED);
            assertThat(item.getOldRawValue()).isNull();
            assertThat(item.getNewRawValue()).isNotNull();
        });
        assertThat(addResult.getSummary()).startsWith("新增采购订单[3001]：");

        AuditDiffResult deleteResult = template.diff(created, null);
        assertThat(deleteResult.isHasChanged()).isTrue();
        assertThat(deleteResult.getOperateType()).isEqualTo(OperateTypeEnum.DELETE);
        assertThat(deleteResult.getItems()).allSatisfy(item -> {
            assertThat(item.getChangeType()).isEqualTo(DiffChangeType.REMOVED);
            assertThat(item.getNewRawValue()).isNull();
        });
    }

    @Test
    void shouldReturnUnchangedWhenBothNullOrIgnoredClass() {
        AuditDiffTemplate template = createTemplate(new AuditDiffProperties());

        AuditDiffResult bothNull = template.diff("ORDER", "99", null, null);
        assertThat(bothNull.isHasChanged()).isFalse();
        assertThat(bothNull.getItems()).isEmpty();
        assertThat(bothNull.getSummary()).isEmpty();

        IgnoredPayload p1 = new IgnoredPayload("a");
        IgnoredPayload p2 = new IgnoredPayload("b");
        assertThat(template.diff(p1, p2).isHasChanged()).isFalse();
    }

    @Test
    void shouldFailFastOnInvalidArgsOrUnsupportedTypes() {
        AuditDiffTemplate template = createTemplate(new AuditDiffProperties());
        OrderSnapshot order = new OrderSnapshot();

        assertThatThrownBy(() -> template.diff(" ", "1", order, order))
                .isInstanceOf(AuditDiffException.class)
                .extracting("resultCode")
                .isEqualTo(AuditDiffResultCode.INVALID_PARAMETER);

        assertThatThrownBy(() -> template.diff("plain-old", "plain-new"))
                .isInstanceOf(AuditDiffException.class)
                .extracting("resultCode")
                .isEqualTo(AuditDiffResultCode.UNSUPPORTED_TYPE);

        assertThatThrownBy(() -> template.diff(List.of("a"), List.of("b")))
                .isInstanceOf(AuditDiffException.class)
                .extracting("resultCode")
                .isEqualTo(AuditDiffResultCode.UNSUPPORTED_TYPE);

        assertThatThrownBy(() -> template.diff(order, new IgnoredPayload("x")))
                .isInstanceOf(AuditDiffException.class)
                .extracting("resultCode")
                .isEqualTo(AuditDiffResultCode.UNSUPPORTED_TYPE);
    }

    @Getter
    @AllArgsConstructor
    enum OrderStatusEnum implements IBaseEnum<Integer> {
        PENDING(1, "待审批"),
        APPROVED(2, "已通过");

        private final Integer code;
        private final String label;
    }

    @Getter
    @AllArgsConstructor
    enum OrderPriority implements IBaseEnum<String> {
        NORMAL("NORMAL", "普通"),
        HIGH("HIGH", "加急");

        private final String code;
        private final String label;
    }

    @Data
    @NoArgsConstructor
    static class BaseAuditEntity {
        private Long id;
        private LocalDateTime createTime;
        private LocalDateTime updateTime;
        private Integer version;
        @DiffField(label = "继承字段", order = 50)
        private String inheritedMemo;
    }

    @Data
    @NoArgsConstructor
    @EqualsAndHashCode(callSuper = true)
    @DiffObject(bizType = "ORDER", name = "采购订单")
    static class OrderSnapshot extends BaseAuditEntity {
        @DiffField(label = "订单标题", order = 1)
        private String title;

        @DiffField(label = "订单金额", order = 2)
        private BigDecimal amount;

        private BigDecimal discount;

        @DiffField(label = "订单状态", order = 3, enumClass = OrderStatusEnum.class)
        private Integer statusCode;

        @DiffField(label = "优先级", order = 4)
        private OrderPriority priority;

        @DiffField(label = "备注", order = 5)
        private String remark;

        @DiffField(label = "附件", order = 6)
        private byte[] attachment;

        private Instant createdAtInstant;

        @DiffField(label = "不该出现的哈希")
        @DiffIgnore
        private String internalSecretHash;
    }

    @DiffObject(bizType = "USER_PROFILE", name = "用户档案", scanMode = DiffScanMode.ANNOTATED_ONLY)
    record UserProfileRecord(
            Long id,
            @DiffField(label = "姓名", order = 1) String name,
            @DiffField(label = "简介", order = 2) String bio,
            @DiffField(label = "授信额度", order = 3) BigDecimal creditLimit,
            @DiffField(label = "出生日期", order = 4, datePattern = "yyyy/MM/dd") LocalDate birthday,
            String unannotatedField
    ) {
    }

    @DiffIgnore
    @Data
    @AllArgsConstructor
    static class IgnoredPayload {
        private String value;
    }
}
