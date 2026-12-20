package io.github.atengk.boot.auditdiff;

import io.github.atengk.boot.auditdiff.annotation.DiffField;
import io.github.atengk.boot.auditdiff.annotation.DiffObject;
import io.github.atengk.boot.auditdiff.autoconfigure.AtengAuditDiffAutoConfiguration;
import io.github.atengk.boot.auditdiff.core.AuditDiffEngine;
import io.github.atengk.boot.auditdiff.enums.DiffChangeType;
import io.github.atengk.boot.auditdiff.exception.AuditDiffException;
import io.github.atengk.boot.auditdiff.exception.AuditDiffResultCode;
import io.github.atengk.boot.auditdiff.model.AuditDiffItem;
import io.github.atengk.boot.auditdiff.model.AuditDiffOptions;
import io.github.atengk.boot.auditdiff.model.AuditDiffResult;
import io.github.atengk.boot.auditdiff.properties.AuditDiffProperties;
import io.github.atengk.boot.auditdiff.spi.DefaultDiffSummaryFormatter;
import io.github.atengk.boot.auditdiff.spi.DiffDictResolver;
import io.github.atengk.boot.auditdiff.template.AuditDiffTemplate;
import io.github.atengk.boot.core.audit.OperateTypeEnum;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Date;
import java.sql.Time;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link AuditDiffTemplate} 复杂结构遍历、多源聚合、批量字典与防爆截断黑盒测试
 *
 * @author Ateng
 * @since 2026-12-14
 */
class AuditDiffComplexStructureAndBuilderTest {

    private AuditDiffTemplate createTemplate(AuditDiffProperties properties, DiffDictResolver dictResolver) {
        return new AuditDiffTemplate(new AuditDiffEngine(properties, new DefaultDiffSummaryFormatter(), dictResolver));
    }

    @Test
    void shouldCompareUnorderedAndOrderedSimpleCollections() {
        AuditDiffTemplate template = createTemplate(new AuditDiffProperties(), null);

        CollectionBean oldBean = new CollectionBean();
        oldBean.setTags(List.of("vip", "finance"));
        oldBean.setAmounts(List.of(new BigDecimal("10.0"), new BigDecimal("20.00")));
        oldBean.setOrderedSteps(List.of("STEP_A", "STEP_B"));

        CollectionBean newBean = new CollectionBean();
        // 无序集合顺序变化与 BigDecimal 尾零变化不应产生任何误报
        newBean.setTags(List.of("finance", "vip"));
        newBean.setAmounts(List.of(new BigDecimal("20.0"), new BigDecimal("10.00")));
        // 有序集合调换位置应精准识别
        newBean.setOrderedSteps(List.of("STEP_B", "STEP_A"));

        AuditDiffResult result = template.diff(oldBean, newBean);
        assertThat(result.isHasChanged()).isTrue();
        assertThat(result.getItems())
                .extracting(AuditDiffItem::getFieldPath)
                .containsExactly("orderedSteps[0]", "orderedSteps[1]");

        // 验证无序增删按元素拆条
        CollectionBean addedRemovedNew = new CollectionBean();
        addedRemovedNew.setTags(List.of("finance", "auditor"));
        addedRemovedNew.setAmounts(List.of(new BigDecimal("10.0")));
        addedRemovedNew.setOrderedSteps(List.of("STEP_A", "STEP_B"));

        AuditDiffResult diffCol = template.diff(oldBean, addedRemovedNew);
        assertThat(diffCol.getItems())
                .filteredOn(i -> "tags".equals(i.getFieldPath()))
                .extracting(AuditDiffItem::getChangeType)
                .containsExactly(DiffChangeType.REMOVED, DiffChangeType.ADDED);
    }

    @Test
    void shouldCompareKeyedCollectionAndFailFastWhenElementKeyMissing() {
        AuditDiffTemplate template = createTemplate(new AuditDiffProperties(), null);

        OrderWithItems oldOrder = new OrderWithItems();
        oldOrder.setItems(List.of(
                new OrderLine("SKU-1", "无线鼠标", 2, new BigDecimal("99.00")),
                new OrderLine("SKU-2", "机械键盘", 1, new BigDecimal("299.00"))
        ));

        OrderWithItems newOrder = new OrderWithItems();
        newOrder.setItems(List.of(
                new OrderLine("SKU-1", "无线鼠标", 5, new BigDecimal("99.0")),
                new OrderLine("SKU-3", "显示器", 1, new BigDecimal("1299.00"))
        ));

        AuditDiffResult result = template.diff(oldOrder, newOrder);
        assertThat(result.isHasChanged()).isTrue();
        assertThat(result.getItems())
                .extracting(AuditDiffItem::getFieldPath)
                .containsExactlyInAnyOrder(
                        "items[skuId=SKU-1].quantity",
                        "items[skuId=SKU-2]",
                        "items[skuId=SKU-3]"
                );

        AuditDiffItem qtyItem = result.getItems().stream()
                .filter(i -> "items[skuId=SKU-1].quantity".equals(i.getFieldPath()))
                .findFirst()
                .orElseThrow();
        assertThat(qtyItem.getChangeType()).isEqualTo(DiffChangeType.MODIFIED);
        assertThat(qtyItem.getOldDisplayValue()).isEqualTo("2");
        assertThat(qtyItem.getNewDisplayValue()).isEqualTo("5");

        InvalidKeyedOrder invalidOld = new InvalidKeyedOrder(List.of(new OrderLine("SKU-1", "鼠标", 1, BigDecimal.ONE)));
        InvalidKeyedOrder invalidNew = new InvalidKeyedOrder(List.of(new OrderLine("SKU-1", "鼠标", 2, BigDecimal.ONE)));
        assertThatThrownBy(() -> template.diff(invalidOld, invalidNew))
                .isInstanceOf(AuditDiffException.class)
                .extracting("resultCode")
                .isEqualTo(AuditDiffResultCode.ELEMENT_KEY_NOT_FOUND);
    }

    @Test
    void shouldCompareMapNestedObjectsAndProtectCyclesAndDepth() {
        AuditDiffTemplate template = createTemplate(new AuditDiffProperties(), null);

        Map<String, Object> oldMap = new LinkedHashMap<>();
        oldMap.put("timeout", 30);
        oldMap.put("nested", Map.of("region", "cn-north"));

        Map<String, Object> newMap = new LinkedHashMap<>();
        newMap.put("timeout", 60);
        newMap.put("nested", Map.of("region", "cn-south", "zone", "az1"));

        AuditDiffResult mapResult = template.diff(oldMap, newMap, AuditDiffOptions.builder().bizId("cfg-1").build());
        assertThat(mapResult.getItems())
                .extracting(AuditDiffItem::getFieldPath)
                .containsExactly("timeout", "nested.region", "nested.zone");

        // 显式 nested = true 下钻 vs 未标 nested 默认不下钻；自引用与互引用环绝不栈溢出
        TreeNode oldRoot = new TreeNode("root", new ShallowBadge("V1"), null);
        oldRoot.setChild(new TreeNode("child", null, null));
        oldRoot.getChild().setParent(oldRoot);

        TreeNode newRoot = new TreeNode("root-updated", new ShallowBadge("V2"), null);
        newRoot.setChild(new TreeNode("child-updated", null, null));
        newRoot.getChild().setParent(newRoot);

        AuditDiffResult treeResult = template.diff(oldRoot, newRoot, AuditDiffOptions.builder().maxDepth(2).build());
        assertThat(treeResult.isHasChanged()).isTrue();
        assertThat(treeResult.getItems())
                .extracting(AuditDiffItem::getFieldPath)
                .contains("name", "shallowBadge", "child.name");
    }

    @Test
    void shouldAggregateViaBuilderAndTranslateBatchDictionariesAntiNPlusOne() {
        AtomicInteger batchCallCount = new AtomicInteger(0);
        DiffDictResolver resolver = new DiffDictResolver() {
            @Override
            public String resolve(String dictType, String rawValue) {
                return null;
            }

            @Override
            public Map<String, String> resolveBatch(String dictType, Collection<String> rawValues) {
                batchCallCount.incrementAndGet();
                if ("SYS_ROLE".equals(dictType)) {
                    return Map.of("ADMIN", "超级管理员", "OPS", "运维专员", "AUDITOR", "合规审计员");
                }
                if ("DEPT".equals(dictType)) {
                    return Map.of("D1", "研发中心", "D2", "安全合规部");
                }
                return Map.of();
            }
        };

        AuditDiffTemplate template = createTemplate(new AuditDiffProperties(), resolver);

        UserAccount oldUser = new UserAccount(1001L, "李四", "D1");
        UserAccount newUser = new UserAccount(1001L, "李四-改", "D2");

        AuditDiffResult result = template.builder("USER", "1001", OperateTypeEnum.UPDATE)
                .bizName("后台用户")
                .compareObject(oldUser, newUser)
                .compareCollection("roles", "分配角色", Set.of("ADMIN", "OPS"), Set.of("ADMIN", "AUDITOR"), "SYS_ROLE", false, 10)
                .compareField("primaryRole", "主角色", "OPS", "AUDITOR", "SYS_ROLE", 20)
                .build();

        // SYS_ROLE 同时在 roles 集合与 primaryRole 使用，合计应仅触发 2 次 resolveBatch（DEPT 1次 + SYS_ROLE 1次）
        assertThat(batchCallCount.get()).isEqualTo(2);
        assertThat(result.getItems())
                .extracting(AuditDiffItem::getFieldPath)
                .containsExactly("realName", "deptCode", "roles", "roles", "primaryRole");

        AuditDiffItem deptItem = result.getItems().get(1);
        assertThat(deptItem.getOldRawValue()).isEqualTo("D1");
        assertThat(deptItem.getOldDisplayValue()).isEqualTo("研发中心");
        assertThat(deptItem.getNewRawValue()).isEqualTo("D2");
        assertThat(deptItem.getNewDisplayValue()).isEqualTo("安全合规部");

        // 同字段集合增删项在摘要中被聚合展示
        assertThat(result.getSummary()).contains("分配角色(").contains("新增[合规审计员]").contains("移除[运维专员]");

        // 验证 DictResolver 异常降级回退原值且不阻断计算
        DiffDictResolver brokenResolver = (dictType, rawValue) -> {
            throw new RuntimeException("dict service unavailable");
        };
        AuditDiffTemplate fallbackTemplate = createTemplate(new AuditDiffProperties(), brokenResolver);
        AuditDiffResult fallbackResult = fallbackTemplate.diff(oldUser, newUser);
        assertThat(fallbackResult.isHasChanged()).isTrue();
        assertThat(fallbackResult.getItems().get(1).getNewDisplayValue()).isEqualTo("D2");
    }

    @Test
    void shouldEnforceValueItemAndSummaryTruncationGuards() {
        AuditDiffProperties props = new AuditDiffProperties();
        props.setMaxValueLength(20);
        props.setMaxDiffItems(3);
        props.setMaxSummaryLength(60);

        AuditDiffTemplate template = createTemplate(props, null);

        LargePayload oldPayload = new LargePayload("short", "a".repeat(25), "c1", "d1", "e1");
        LargePayload newPayload = new LargePayload("0123456789ABCDEF", "b".repeat(30), "c2", "d2", "e2");

        AuditDiffResult result = template.diff(oldPayload, newPayload);

        assertThat(result.isHasChanged()).isTrue();
        assertThat(result.isTruncated()).isTrue();
        assertThat(result.getChangedCount()).isEqualTo(3);
        assertThat(result.getTotalChangedCount()).isEqualTo(5);

        // 第 1 个字段覆写了 maxLength = 8
        AuditDiffItem first = result.getItems().get(0);
        assertThat(first.isTruncated()).isTrue();
        assertThat(first.getNewDisplayValue()).startsWith("01234567...(truncated, total=16)");

        // 第 2 个字段继承全局 maxValueLength = 20
        AuditDiffItem second = result.getItems().get(1);
        assertThat(second.isTruncated()).isTrue();
        assertThat(second.getNewDisplayValue()).contains("...(truncated, total=30)");

        assertThat(result.getSummary().length()).isLessThanOrEqualTo(60);
        assertThat(result.getSummary()).endsWith("...");
    }

    @Test
    void shouldWireCustomDiffDictResolverThroughAutoConfiguration() {
        DiffDictResolver customResolver = (dictType, rawValue) -> "LABEL_" + rawValue;
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengAuditDiffAutoConfiguration.class))
                .withBean(DiffDictResolver.class, () -> customResolver)
                .run(context -> {
                    AuditDiffTemplate template = context.getBean(AuditDiffTemplate.class);
                    AuditDiffResult res = template.diff(
                            new UserAccount(1L, "A", "10"),
                            new UserAccount(1L, "A", "20")
                    );
                    assertThat(res.getItems()).hasSize(1);
                    assertThat(res.getItems().get(0).getOldRawValue()).isEqualTo("10");
                    assertThat(res.getItems().get(0).getOldDisplayValue()).isEqualTo("LABEL_10");
                    assertThat(res.getItems().get(0).getNewDisplayValue()).isEqualTo("LABEL_20");
                });
    }

    @Test
    void shouldDistinguishCollidingByteArraysSqlTemporalPrecisionPreserveBizNameAndBuilderObjOptions() {
        AuditDiffTemplate template = createTemplate(new AuditDiffProperties(), null);

        // 1. "Aa" 与 "BB" 具有相同的长度与 Arrays.hashCode(2112)，无序集合中不得误判相等
        BinaryCollectionBean oldBin = new BinaryCollectionBean(List.of("Aa".getBytes(StandardCharsets.UTF_8)));
        BinaryCollectionBean newBin = new BinaryCollectionBean(List.of("BB".getBytes(StandardCharsets.UTF_8)));
        AuditDiffResult binResult = template.diff(oldBin, newBin);
        assertThat(binResult.isHasChanged()).isTrue();
        assertThat(binResult.getItems())
                .extracting(AuditDiffItem::getChangeType)
                .containsExactly(DiffChangeType.REMOVED, DiffChangeType.ADDED);

        // 2. 显式传入同值 bizType 时保留 @DiffObject(name)
        UserAccount oldUser = new UserAccount(1L, "张三", "D1");
        UserAccount newUser = new UserAccount(1L, "李四", "D1");
        AuditDiffResult namedResult = template.diff("USER", "1", oldUser, newUser);
        assertThat(namedResult.getBizName()).isEqualTo("系统用户");

        // 3. AuditDiffBuilder.compareObject 局部 objOptions(treatBlankAsNull) 与全局共存
        BlankFieldBean blankOld = new BlankFieldBean("  ", "same");
        BlankFieldBean blankNew = new BlankFieldBean(null, "same");
        AuditDiffResult builderResult = template.builder("BLANK_DEMO", "B-1")
                .compareObject(blankOld, blankNew, AuditDiffOptions.builder().treatBlankAsNull(true).build())
                .build();
        assertThat(builderResult.isHasChanged()).isFalse();

        // 4. java.sql.Date / Time 格式归一与 java.sql.Timestamp 纳秒精度判等
        Timestamp tsOld = Timestamp.valueOf("2026-12-14 10:00:00.123456789");
        Timestamp tsNew = Timestamp.valueOf("2026-12-14 10:00:00.987654321");
        SqlTemporalBean sqlOld = new SqlTemporalBean(Date.valueOf("2026-12-14"), Time.valueOf("09:30:00"), tsOld);
        SqlTemporalBean sqlNew = new SqlTemporalBean(Date.valueOf("2026-12-14"), Time.valueOf("09:30:05"), tsNew);
        AuditDiffResult sqlResult = template.diff(sqlOld, sqlNew);
        assertThat(sqlResult.getItems())
                .extracting(AuditDiffItem::getFieldPath)
                .containsExactly("sqlTime", "sqlTimestamp");
        assertThat(sqlResult.getItems().get(0).getOldDisplayValue()).isEqualTo("09:30:00");
        assertThat(sqlResult.getItems().get(0).getNewDisplayValue()).isEqualTo("09:30:05");

        // 5. 重复 elementKey 立即 Fail-Fast
        OrderWithItems dupOld = new OrderWithItems();
        dupOld.setItems(List.of(
                new OrderLine("SKU-1", "鼠标A", 1, BigDecimal.TEN),
                new OrderLine("SKU-1", "鼠标B", 2, BigDecimal.TEN)
        ));
        OrderWithItems dupNew = new OrderWithItems();
        dupNew.setItems(List.of());
        assertThatThrownBy(() -> template.diff(dupOld, dupNew))
                .isInstanceOf(AuditDiffException.class)
                .extracting("resultCode")
                .isEqualTo(AuditDiffResultCode.INVALID_PARAMETER);

        // 6. 父嵌套字段 order=0 时，子对象高 order 字段不漂移越过父之后顶层字段
        OrderedParent parentOld = new OrderedParent(new OrderedChild("v1"), "sib1");
        OrderedParent parentNew = new OrderedParent(new OrderedChild("v2"), "sib2");
        AuditDiffResult orderResult = template.diff(parentOld, parentNew);
        assertThat(orderResult.getItems())
                .extracting(AuditDiffItem::getFieldPath)
                .containsExactly("child.deepProp", "sibling");
    }

    @Data
    static class CollectionBean {
        @DiffField(label = "标签")
        private List<String> tags;
        @DiffField(label = "金额集")
        private List<BigDecimal> amounts;
        @DiffField(label = "有序步骤", ordered = true)
        private List<String> orderedSteps;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    static class OrderLine {
        private String skuId;
        @DiffField(label = "商品名")
        private String productName;
        @DiffField(label = "数量")
        private Integer quantity;
        @DiffField(label = "单价")
        private BigDecimal price;
    }

    @Data
    static class OrderWithItems {
        @DiffField(label = "订单行", elementKey = "skuId")
        private List<OrderLine> items = new ArrayList<>();
    }

    @Data
    @AllArgsConstructor
    static class InvalidKeyedOrder {
        @DiffField(label = "非法主键集合", elementKey = "nonExistentKey")
        private List<OrderLine> items;
    }

    @Data
    @AllArgsConstructor
    static class ShallowBadge {
        private String code;
    }

    @Data
    static class TreeNode {
        @DiffField(label = "节点名")
        private String name;
        @DiffField(label = "徽章")
        private ShallowBadge shallowBadge;
        @DiffField(label = "子节点", nested = true)
        private TreeNode child;
        @DiffField(label = "父节点", nested = true)
        private TreeNode parent;

        TreeNode(String name, ShallowBadge shallowBadge, TreeNode child) {
            this.name = name;
            this.shallowBadge = shallowBadge;
            this.child = child;
        }
    }

    @Data
    @AllArgsConstructor
    @DiffObject(bizType = "USER", name = "系统用户")
    static class UserAccount {
        private Long id;
        @DiffField(label = "真实姓名", order = 1)
        private String realName;
        @DiffField(label = "部门", order = 2, dictType = "DEPT")
        private String deptCode;
    }

    @Data
    @AllArgsConstructor
    static class LargePayload {
        @DiffField(label = "短字段", order = 1, maxLength = 8)
        private String f1;
        @DiffField(label = "长字段", order = 2)
        private String f2;
        @DiffField(label = "字段3", order = 3)
        private String f3;
        @DiffField(label = "字段4", order = 4)
        private String f4;
        @DiffField(label = "字段5", order = 5)
        private String f5;
    }

    @Data
    @AllArgsConstructor
    static class BinaryCollectionBean {
        @DiffField(label = "二进制载荷集")
        private List<byte[]> payloads;
    }

    @Data
    @AllArgsConstructor
    static class BlankFieldBean {
        private String memo;
        private String code;
    }

    @Data
    @AllArgsConstructor
    static class SqlTemporalBean {
        @DiffField(label = "SQL日期", order = 1)
        private Date sqlDate;
        @DiffField(label = "SQL时间", order = 2)
        private Time sqlTime;
        @DiffField(label = "SQL时间戳", order = 3)
        private Timestamp sqlTimestamp;
    }

    @Data
    @AllArgsConstructor
    static class OrderedChild {
        @DiffField(label = "子属性", order = 99)
        private String deepProp;
    }

    @Data
    @AllArgsConstructor
    static class OrderedParent {
        @DiffField(label = "子对象", nested = true, order = 0)
        private OrderedChild child;
        @DiffField(label = "同级属性", order = 5)
        private String sibling;
    }
}
