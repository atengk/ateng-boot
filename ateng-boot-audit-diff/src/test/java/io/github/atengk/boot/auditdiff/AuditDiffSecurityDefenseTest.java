package io.github.atengk.boot.auditdiff;

import io.github.atengk.boot.auditdiff.annotation.DiffField;
import io.github.atengk.boot.auditdiff.annotation.DiffObject;
import io.github.atengk.boot.auditdiff.core.AuditDiffEngine;
import io.github.atengk.boot.auditdiff.enums.DiffChangeType;
import io.github.atengk.boot.auditdiff.enums.DiffProtectionMode;
import io.github.atengk.boot.auditdiff.model.AuditDiffItem;
import io.github.atengk.boot.auditdiff.model.AuditDiffResult;
import io.github.atengk.boot.auditdiff.model.DiffFieldContext;
import io.github.atengk.boot.auditdiff.properties.AuditDiffProperties;
import io.github.atengk.boot.auditdiff.spi.DefaultDiffSummaryFormatter;
import io.github.atengk.boot.auditdiff.spi.DiffFieldRedactor;
import io.github.atengk.boot.auditdiff.template.AuditDiffTemplate;
import io.github.atengk.boot.core.annotation.FieldSensitive;
import io.github.atengk.boot.core.enums.SensitiveType;
import io.github.atengk.boot.mybatisplus.annotation.FieldEncrypt;
import lombok.AllArgsConstructor;
import lombok.Data;
import org.junit.jupiter.api.Test;
import org.springframework.core.Ordered;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 三道 Fail-Safe 安全防线、零明文不变量与防误杀黑盒单元测试
 *
 * @author Ateng
 * @since 2026-12-14
 */
class AuditDiffSecurityDefenseTest {

    private AuditDiffTemplate createTemplate(AuditDiffProperties props, List<DiffFieldRedactor> redactors) {
        return new AuditDiffTemplate(new AuditDiffEngine(props, new DefaultDiffSummaryFormatter(), null, redactors));
    }

    @Test
    void shouldEnforceAllThreeDefensesArbitrationAndZeroPlaintextInvariant() {
        AuditDiffTemplate template = createTemplate(new AuditDiffProperties(), List.of());

        AccountSecurityDTO oldDto = new AccountSecurityDTO(
                1L,
                "13811112222",
                "110101199001011234",
                "plain-aes-secret-1",
                "cipher-or-plain-1",
                "old-pwd-123",
                null,
                "tok-old-1",
                LocalDateTime.of(2026, 12, 1, 10, 0),
                120,
                1,
                2
        );

        AccountSecurityDTO newDto = new AccountSecurityDTO(
                1L,
                "13933334444",
                "110101199202025678",
                "plain-aes-secret-2",
                "cipher-or-plain-2",
                "new-pwd-456",
                "new-api-secret-xyz",
                "tok-new-2",
                LocalDateTime.of(2026, 12, 14, 12, 0),
                300,
                2,
                3
        );

        AuditDiffResult result = template.diff(oldDto, newDto);
        assertThat(result.isHasChanged()).isTrue();

        Map<String, AuditDiffItem> byField = new LinkedHashMap<>();
        result.getItems().forEach(item -> byField.put(item.getFieldName(), item));

        // 防线 1：纯 PII 脱敏对照
        AuditDiffItem mobileItem = byField.get("mobile");
        assertThat(mobileItem.getProtectionMode()).isEqualTo(DiffProtectionMode.MASKED);
        assertThat(mobileItem.getOldRawValue()).isEqualTo("138****2222");
        assertThat(mobileItem.getNewRawValue()).isEqualTo("139****4444");
        assertThat(mobileItem.getOldDisplayValue()).isEqualTo("138****2222");
        assertThat(mobileItem.getNewDisplayValue()).isEqualTo("139****4444");

        // 防线 1 与 @FieldEncrypt 共存仲裁：显式配非 NONE PII @FieldSensitive 允许脱敏对照
        AuditDiffItem idCardItem = byField.get("idCard");
        assertThat(idCardItem.getProtectionMode()).isEqualTo(DiffProtectionMode.MASKED);
        assertThat(idCardItem.getOldRawValue()).isEqualTo("110101********1234");
        assertThat(idCardItem.getNewRawValue()).isEqualTo("110101********5678");

        // 防线 2：裸 @FieldEncrypt 未配脱敏 -> 强制熔断
        AuditDiffItem bankTokenItem = byField.get("encryptedBankAccount");
        assertThat(bankTokenItem.getProtectionMode()).isEqualTo(DiffProtectionMode.ENCRYPTED);
        assertThat(bankTokenItem.getOldRawValue()).isEqualTo("***[ENCRYPTED_CHANGED]");
        assertThat(bankTokenItem.getNewRawValue()).isEqualTo("***[ENCRYPTED_CHANGED]");

        // 防线 2：@DiffField(encrypted = true) 强制熔断
        AuditDiffItem explicitEncItem = byField.get("explicitEncryptedField");
        assertThat(explicitEncItem.getProtectionMode()).isEqualTo(DiffProtectionMode.ENCRYPTED);
        assertThat(explicitEncItem.getNewDisplayValue()).isEqualTo("***[ENCRYPTED_CHANGED]");

        // 防线 2：敏感词尾且禁止 SensitiveType.NONE 绕过，同时保留 null 侧语义
        AuditDiffItem pwdItem = byField.get("loginPassword");
        assertThat(pwdItem.getProtectionMode()).isEqualTo(DiffProtectionMode.ENCRYPTED);
        assertThat(pwdItem.getOldRawValue()).isEqualTo("***[ENCRYPTED_CHANGED]");
        assertThat(pwdItem.getNewRawValue()).isEqualTo("***[ENCRYPTED_CHANGED]");

        AuditDiffItem apiSecretItem = byField.get("apiSecret");
        assertThat(apiSecretItem.getChangeType()).isEqualTo(DiffChangeType.ADDED);
        assertThat(apiSecretItem.getProtectionMode()).isEqualTo(DiffProtectionMode.ENCRYPTED);
        assertThat(apiSecretItem.getOldRawValue()).isNull();
        assertThat(apiSecretItem.getNewRawValue()).isEqualTo("***[ENCRYPTED_CHANGED]");

        // 防误杀验证：常规时间/过期/版本/次数元数据保留真实值且保护级别为 NONE
        assertThat(byField.get("passwordUpdatedAt").getProtectionMode()).isEqualTo(DiffProtectionMode.NONE);
        assertThat(byField.get("tokenExpireSeconds").getProtectionMode()).isEqualTo(DiffProtectionMode.NONE);
        assertThat(byField.get("tokenExpireSeconds").getNewDisplayValue()).isEqualTo("300");
        assertThat(byField.get("secretVersion").getProtectionMode()).isEqualTo(DiffProtectionMode.NONE);
        assertThat(byField.get("passwordRetryCount").getProtectionMode()).isEqualTo(DiffProtectionMode.NONE);

        // 全局零明文不变量：摘要与所有 Item 均绝不允许出现任何敏感原文
        assertThat(result.getSummary())
                .doesNotContain("13811112222", "13933334444", "19900101", "plain-aes-secret", "old-pwd-123", "new-api-secret-xyz");
    }

    @Test
    void shouldSupportExtraSensitiveKeywordsAndWhitelistExclusions() {
        AuditDiffProperties props = new AuditDiffProperties();
        props.getSecurity().setExtraSensitiveKeywords(Set.of("pinCode"));
        props.getSecurity().setExcludedSensitiveFields(Set.of("publicShareToken"));

        AuditDiffTemplate template = createTemplate(props, List.of());

        KeywordConfigDTO oldObj = new KeywordConfigDTO("123456", "share-abc");
        KeywordConfigDTO newObj = new KeywordConfigDTO("654321", "share-xyz");

        AuditDiffResult result = template.diff(oldObj, newObj);
        assertThat(result.getItems()).hasSize(2);

        AuditDiffItem pinItem = result.getItems().get(0);
        assertThat(pinItem.getProtectionMode()).isEqualTo(DiffProtectionMode.ENCRYPTED);
        assertThat(pinItem.getNewRawValue()).isEqualTo("***[ENCRYPTED_CHANGED]");

        AuditDiffItem shareItem = result.getItems().get(1);
        assertThat(shareItem.getProtectionMode()).isEqualTo(DiffProtectionMode.NONE);
        assertThat(shareItem.getOldRawValue()).isEqualTo("share-abc");
        assertThat(shareItem.getNewRawValue()).isEqualTo("share-xyz");
    }

    @Test
    void shouldExecuteOrderedDynamicRedactorsAndFailClosedOnException() {
        List<String> invocationOrder = new ArrayList<>();

        DiffFieldRedactor firstRedactor = new OrderedRedactor(1, ctx -> {
            invocationOrder.add("first:" + ctx.getFieldPath());
            if ("SYS_PARAM".equals(ctx.getBizType())
                    && "paramValue".equals(ctx.getFieldName())
                    && ctx.getNewOwner() instanceof SysParamEntity param) {
                return param.getParamKey() != null && param.getParamKey().contains("smtp.pass");
            }
            return false;
        });

        DiffFieldRedactor throwingRedactor = new OrderedRedactor(2, ctx -> {
            invocationOrder.add("second:" + ctx.getFieldPath());
            if (ctx.getFieldPath().endsWith("brokenCheck")) {
                throw new IllegalStateException("redactor check crashed");
            }
            return false;
        });

        AuditDiffTemplate template = createTemplate(new AuditDiffProperties(), List.of(throwingRedactor, firstRedactor));

        SysParamEntity oldParam = new SysParamEntity(10L, "mail.smtp.pass", "old-smtp-pass");
        SysParamEntity newParam = new SysParamEntity(10L, "mail.smtp.pass", "new-smtp-pass");

        AuditDiffResult paramResult = template.diff(oldParam, newParam);
        assertThat(paramResult.getItems()).hasSize(1);
        AuditDiffItem paramItem = paramResult.getItems().get(0);
        assertThat(paramItem.getProtectionMode()).isEqualTo(DiffProtectionMode.REDACTED);
        assertThat(paramItem.getOldRawValue()).isEqualTo("***[PROTECTED]");
        assertThat(paramItem.getNewRawValue()).isEqualTo("***[PROTECTED]");
        assertThat(invocationOrder).startsWith("first:paramValue");

        // Map 与 AuditDiffBuilder 聚合场景下的 Fail-Closed 异常遮蔽验证（无序 Map 按键名确定排序）
        AuditDiffResult builderResult = template.builder("CFG", "cfg-1")
                .compareMap("ext", "扩展参数",
                        Map.of("brokenCheck", "secret-val-1", "normalKey", "v1"),
                        Map.of("brokenCheck", "secret-val-2", "normalKey", "v2"))
                .build();

        assertThat(builderResult.getItems())
                .extracting(AuditDiffItem::getFieldPath)
                .containsExactly("ext.brokenCheck", "ext.normalKey");

        Map<String, AuditDiffItem> builderItems = new LinkedHashMap<>();
        builderResult.getItems().forEach(item -> builderItems.put(item.getFieldPath(), item));

        AuditDiffItem brokenItem = builderItems.get("ext.brokenCheck");
        assertThat(brokenItem.getProtectionMode()).isEqualTo(DiffProtectionMode.REDACTED);
        assertThat(brokenItem.getOldRawValue()).isEqualTo("***[PROTECTED]");
        assertThat(brokenItem.getNewRawValue()).isEqualTo("***[PROTECTED]");

        AuditDiffItem normalItem = builderItems.get("ext.normalKey");
        assertThat(normalItem.getProtectionMode()).isEqualTo(DiffProtectionMode.NONE);
        assertThat(normalItem.getNewRawValue()).isEqualTo("v2");
    }

    @Test
    void shouldBlockSeparatorFreeCompositeKeywordsAndPrioritizeExtraKeywords() {
        AuditDiffProperties props = new AuditDiffProperties();
        props.getSecurity().setExtraSensitiveKeywords(Set.of("sessionId", "certPath", "tokenUrl"));
        props.getSecurity().setExcludedSensitiveFields(Set.of("publicSessionId"));

        AuditDiffTemplate template = createTemplate(props, List.of());

        CompositeKeywordDTO oldObj = new CompositeKeywordDTO(
                "k1", "s1", "ak1", "pk1", "sid-1", "/a/1.pem", "https://a/1", "pub-1"
        );
        CompositeKeywordDTO newObj = new CompositeKeywordDTO(
                "k2", "s2", "ak2", "pk2", "sid-2", "/a/2.pem", "https://a/2", "pub-2"
        );

        AuditDiffResult result = template.diff(oldObj, newObj);
        Map<String, AuditDiffItem> byField = new LinkedHashMap<>();
        result.getItems().forEach(item -> byField.put(item.getFieldName(), item));

        for (String sensitiveField : List.of("apikey", "APPSECRET", "myApikey", "privatekey", "sessionId", "certPath", "tokenUrl")) {
            AuditDiffItem item = byField.get(sensitiveField);
            assertThat(item).as("field %s", sensitiveField).isNotNull();
            assertThat(item.getProtectionMode()).isEqualTo(DiffProtectionMode.ENCRYPTED);
            assertThat(item.getOldRawValue()).isEqualTo("***[ENCRYPTED_CHANGED]");
            assertThat(item.getNewRawValue()).isEqualTo("***[ENCRYPTED_CHANGED]");
        }

        AuditDiffItem publicItem = byField.get("publicSessionId");
        assertThat(publicItem.getProtectionMode()).isEqualTo(DiffProtectionMode.NONE);
        assertThat(publicItem.getNewRawValue()).isEqualTo("pub-2");
    }

    @Test
    void shouldEnforceZeroPlaintextAnnotatedOnlyAndContextInKeyedCollectionElementSummary() {
        AtomicInteger redactorMatchedOnRemovedOldOwner = new AtomicInteger(0);
        DiffFieldRedactor contextRedactor = ctx -> {
            if ("ORDER".equals(ctx.getBizType())
                    && "ORD-9".equals(ctx.getBizId())
                    && "dynamicPayload".equals(ctx.getFieldName())
                    && ctx.getOldOwner() instanceof AnnotatedKeyedItem) {
                redactorMatchedOnRemovedOldOwner.incrementAndGet();
                return true;
            }
            return false;
        };

        AuditDiffTemplate template = createTemplate(new AuditDiffProperties(), List.of(contextRedactor));

        KeyedContainer oldContainer = new KeyedContainer(
                List.of(new AnnotatedKeyedItem("K1", "公开标签1", "动态绝密1", "绝密未标注解1",
                        Map.of("apiSecret", "nested-secret-old", "region", "cn-east"))),
                List.of(new IgnoredKeyedItem("IG-1", "不应泄露旧值"))
        );
        KeyedContainer newContainer = new KeyedContainer(
                List.of(new AnnotatedKeyedItem("K2", "公开标签2", "动态绝密2", "绝密未标注解2",
                        Map.of("apiSecret", "nested-secret-new", "region", "cn-south"))),
                List.of()
        );

        AuditDiffResult result = template.diff("ORDER", "ORD-9", oldContainer, newContainer);
        assertThat(result.getSummary())
                .doesNotContain("绝密未标注解1", "绝密未标注解2", "动态绝密1", "nested-secret-old", "nested-secret-new", "不应泄露旧值");

        Map<String, AuditDiffItem> byPath = new LinkedHashMap<>();
        result.getItems().forEach(item -> byPath.put(item.getFieldPath(), item));

        AuditDiffItem removedElem = byPath.get("items[itemId=K1]");
        assertThat(removedElem).isNotNull();
        assertThat(removedElem.getProtectionMode()).isEqualTo(DiffProtectionMode.ENCRYPTED);
        assertThat(removedElem.getOldRawValue())
                .contains("***[ENCRYPTED_CHANGED]")
                .contains("***[PROTECTED]")
                .doesNotContain("绝密未标注解1", "动态绝密1", "nested-secret-old");
        assertThat(redactorMatchedOnRemovedOldOwner.get()).isGreaterThan(0);

        AuditDiffItem removedIgnored = byPath.get("ignoredItems[itemId=IG-1]");
        assertThat(removedIgnored).isNotNull();
        assertThat(removedIgnored.getOldRawValue()).isEqualTo("[ignored]");
    }

    @Data
    @AllArgsConstructor
    @DiffObject(bizType = "ACCOUNT", name = "安全账号")
    static class AccountSecurityDTO {
        private Long id;

        @FieldSensitive(SensitiveType.MOBILE_PHONE)
        @DiffField(label = "手机号", order = 1)
        private String mobile;

        @FieldEncrypt
        @FieldSensitive(SensitiveType.ID_CARD)
        @DiffField(label = "身份证", order = 2)
        private String idCard;

        @FieldEncrypt
        @DiffField(label = "银行账户密文", order = 3)
        private String encryptedBankAccount;

        @DiffField(label = "显式加密字段", order = 4, encrypted = true)
        private String explicitEncryptedField;

        @DiffField(label = "登录密码", order = 5, sensitiveType = SensitiveType.NONE)
        private String loginPassword;

        @DiffField(label = "接口密钥", order = 6)
        private String apiSecret;

        @DiffField(label = "访问令牌", order = 7)
        private String accessToken;

        @DiffField(label = "改密时间", order = 8)
        private LocalDateTime passwordUpdatedAt;

        @DiffField(label = "令牌有效期", order = 9)
        private Integer tokenExpireSeconds;

        @DiffField(label = "密钥版本", order = 10)
        private Integer secretVersion;

        @DiffField(label = "重试次数", order = 11)
        private Integer passwordRetryCount;
    }

    @Data
    @AllArgsConstructor
    static class KeywordConfigDTO {
        private String payPinCode;
        private String publicShareToken;
    }

    @Data
    @AllArgsConstructor
    static class CompositeKeywordDTO {
        private String apikey;
        private String APPSECRET;
        private String myApikey;
        private String privatekey;
        private String sessionId;
        private String certPath;
        private String tokenUrl;
        private String publicSessionId;
    }

    @Data
    @AllArgsConstructor
    @DiffObject(bizType = "ANNOTATED_ITEM", scanMode = io.github.atengk.boot.auditdiff.enums.DiffScanMode.ANNOTATED_ONLY)
    static class AnnotatedKeyedItem {
        @DiffField(label = "元素键")
        private String itemId;
        @DiffField(label = "公开标签")
        private String publicTag;
        @DiffField(label = "动态字段")
        private String dynamicPayload;
        private String secretUnannotated;
        @DiffField(label = "嵌套属性")
        private Map<String, String> extMap;
    }

    @io.github.atengk.boot.auditdiff.annotation.DiffIgnore
    @Data
    @AllArgsConstructor
    static class IgnoredKeyedItem {
        private String itemId;
        private String secretData;
    }

    @Data
    @AllArgsConstructor
    static class KeyedContainer {
        @DiffField(label = "复合元素", elementKey = "itemId")
        private List<AnnotatedKeyedItem> items;
        @DiffField(label = "忽略元素", elementKey = "itemId")
        private List<IgnoredKeyedItem> ignoredItems;
    }

    @Data
    @AllArgsConstructor
    @DiffObject(bizType = "SYS_PARAM", name = "系统参数")
    static class SysParamEntity {
        private Long id;
        private String paramKey;
        @DiffField(label = "参数值")
        private String paramValue;
    }

    static class OrderedRedactor implements DiffFieldRedactor, Ordered {
        private final int order;
        private final DiffFieldRedactor delegate;

        OrderedRedactor(int order, DiffFieldRedactor delegate) {
            this.order = order;
            this.delegate = delegate;
        }

        @Override
        public int getOrder() {
            return order;
        }

        @Override
        public boolean shouldRedact(DiffFieldContext context) {
            return delegate.shouldRedact(context);
        }
    }
}
