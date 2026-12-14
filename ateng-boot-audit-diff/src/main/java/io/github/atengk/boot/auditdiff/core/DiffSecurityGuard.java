package io.github.atengk.boot.auditdiff.core;

import io.github.atengk.boot.auditdiff.enums.DiffProtectionMode;
import io.github.atengk.boot.auditdiff.model.AuditDiffItem;
import io.github.atengk.boot.auditdiff.model.DiffFieldContext;
import io.github.atengk.boot.auditdiff.properties.AuditDiffProperties;
import io.github.atengk.boot.auditdiff.spi.DiffFieldRedactor;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 三道 Fail-Safe 安全防线统一仲裁守卫
 * 严格遵循“内存真值判等，输出载体零明文”不变量，协调 PII 脱敏、加密与高敏词尾熔断及动态条件遮蔽
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Slf4j
final class DiffSecurityGuard {

    private static final Set<String> NON_SENSITIVE_SUFFIX_TOKENS = Set.of(
            "count", "time", "at", "date", "expire", "expires", "expiry",
            "ttl", "seconds", "millis", "ms", "length", "len", "flag",
            "enabled", "disabled", "type", "mode", "version", "ver", "id",
            "algorithm", "alg", "strategy", "policy", "status", "state",
            "url", "uri", "path", "name", "label", "desc", "description"
    );

    private static final Set<String> SINGLE_TAIL_SENSITIVE_TOKENS = Set.of(
            "password", "passwd", "pwd", "secret", "token",
            "salt", "credential", "credentials", "passphrase"
    );

    private static final Set<String> DOUBLE_TAIL_SENSITIVE_TOKENS = Set.of(
            "privatekey", "accesskey", "secretkey", "apikey",
            "appsecret", "privatecert", "authcode", "clientsecret",
            "signingkey", "encryptkey", "masterkey"
    );

    private final AuditDiffProperties.SecurityProperties security;
    private final List<DiffFieldRedactor> redactors;

    DiffSecurityGuard(AuditDiffProperties.SecurityProperties security, List<DiffFieldRedactor> redactors) {
        this.security = security != null ? security : new AuditDiffProperties.SecurityProperties();
        this.redactors = redactors != null ? redactors : List.of();
    }

    /**
     * 对拟输出的差异条目执行三道安全防线仲裁保护
     *
     * @param item      原始格式化差异条目
     * @param fieldMeta 字段元数据（手动追加或 Map 键场景可为 null）
     * @param dictType  字典类型编码
     * @param bizType   业务对象类型编码
     * @param bizId     业务主键标识
     * @param oldOwner  旧宿主对象引用
     * @param newOwner  新宿主对象引用
     * @param oldRawObj 变更前原始值引用
     * @param newRawObj 变更后原始值引用
     * @return 经安全防线仲裁后的不可变差异条目
     */
    AuditDiffItem protect(AuditDiffItem item,
                          DiffClassMetadata.DiffFieldMeta fieldMeta,
                          String dictType,
                          String bizType,
                          String bizId,
                          Object oldOwner,
                          Object newOwner,
                          Object oldRawObj,
                          Object newRawObj) {
        DiffClassMetadata.SensitiveRule sensitiveRule = fieldMeta != null ? fieldMeta.getSensitiveRule() : null;
        boolean hasPiiMask = sensitiveRule != null;

        boolean explicitEncrypted = fieldMeta != null && fieldMeta.isEncrypted();
        boolean reflectionEncrypted = fieldMeta != null
                && security.isDetectMybatisFieldEncrypt()
                && fieldMeta.isMybatisFieldEncrypt();
        boolean sensitiveNameMatched = matchesSensitiveFieldName(item.getFieldPath(), item.getFieldName());

        // 防线 2 仲裁：显式 encrypted、无 PII 脱敏的 @FieldEncrypt，或命中高敏字段名基线一律强制熔断
        if (explicitEncrypted || (reflectionEncrypted && !hasPiiMask) || sensitiveNameMatched) {
            return applyPlaceholder(item, DiffProtectionMode.ENCRYPTED,
                    AuditDiffProperties.SecurityProperties.ENCRYPTED_PLACEHOLDER);
        }

        // 防线 3 仲裁：动态条件遮蔽（命中或异常 Fail-Closed 均覆写为 ***[PROTECTED]）
        if (!redactors.isEmpty()) {
            Class<?> ownerClass = newOwner != null ? newOwner.getClass()
                    : (oldOwner != null ? oldOwner.getClass() : null);
            DiffFieldContext context = DiffFieldContext.builder()
                    .bizType(bizType)
                    .bizId(bizId)
                    .fieldPath(item.getFieldPath())
                    .fieldName(item.getFieldName())
                    .dictType(dictType)
                    .ownerClass(ownerClass)
                    .oldOwner(oldOwner)
                    .newOwner(newOwner)
                    .oldValue(oldRawObj)
                    .newValue(newRawObj)
                    .build();

            if (evaluateRedactorsFailClosed(context)) {
                return applyPlaceholder(item, DiffProtectionMode.REDACTED,
                        AuditDiffProperties.SecurityProperties.PROTECTED_PLACEHOLDER);
            }
        }

        // 防线 1 仲裁：PII 脱敏对照（含 @FieldEncrypt 共存显式非 NONE @FieldSensitive 场景）
        if (hasPiiMask) {
            String maskedOld = maskNullable(item.getOldDisplayValue(), item.getOldRawValue(), sensitiveRule);
            String maskedNew = maskNullable(item.getNewDisplayValue(), item.getNewRawValue(), sensitiveRule);
            return item.toBuilder()
                    .oldRawValue(maskedOld)
                    .newRawValue(maskedNew)
                    .oldDisplayValue(maskedOld)
                    .newDisplayValue(maskedNew)
                    .protectionMode(DiffProtectionMode.MASKED)
                    .build();
        }

        return item;
    }

    /**
     * 安全格式化摘要中的单字段文本，防止新增/删除复合元素摘要泄露敏感明文
     */
    String protectSummaryValue(String fieldPath,
                               String fieldName,
                               String rawDisplay,
                               DiffClassMetadata.DiffFieldMeta fieldMeta,
                               Object ownerObj) {
        if (rawDisplay == null) {
            return null;
        }
        DiffClassMetadata.SensitiveRule sensitiveRule = fieldMeta != null ? fieldMeta.getSensitiveRule() : null;
        boolean hasPiiMask = sensitiveRule != null;
        boolean explicitEncrypted = fieldMeta != null && fieldMeta.isEncrypted();
        boolean reflectionEncrypted = fieldMeta != null
                && security.isDetectMybatisFieldEncrypt()
                && fieldMeta.isMybatisFieldEncrypt();
        if (explicitEncrypted || (reflectionEncrypted && !hasPiiMask) || matchesSensitiveFieldName(fieldPath, fieldName)) {
            return AuditDiffProperties.SecurityProperties.ENCRYPTED_PLACEHOLDER;
        }
        if (!redactors.isEmpty()) {
            DiffFieldContext context = DiffFieldContext.builder()
                    .fieldPath(fieldPath)
                    .fieldName(fieldName)
                    .dictType(fieldMeta != null ? fieldMeta.getDictType() : "")
                    .ownerClass(ownerObj != null ? ownerObj.getClass() : null)
                    .newOwner(ownerObj)
                    .newValue(rawDisplay)
                    .build();
            if (evaluateRedactorsFailClosed(context)) {
                return AuditDiffProperties.SecurityProperties.PROTECTED_PLACEHOLDER;
            }
        }
        if (hasPiiMask) {
            return sensitiveRule.mask(rawDisplay);
        }
        return rawDisplay;
    }

    boolean matchesSensitiveFieldName(String fieldPath, String fieldName) {
        if (!security.isDetectSensitiveFieldNames()) {
            return false;
        }
        if (isExcludedField(fieldPath, fieldName)) {
            return false;
        }
        String candidate = (fieldName != null && !fieldName.isBlank()) ? fieldName : fieldPath;
        if (candidate == null || candidate.isBlank()) {
            return false;
        }
        List<String> tokens = splitIdentifierTokens(candidate);
        if (tokens.isEmpty()) {
            return false;
        }

        String lastToken = tokens.get(tokens.size() - 1);
        if (NON_SENSITIVE_SUFFIX_TOKENS.contains(lastToken)) {
            return false;
        }
        if (SINGLE_TAIL_SENSITIVE_TOKENS.contains(lastToken)) {
            return true;
        }
        if (tokens.size() >= 2) {
            String doubleTail = tokens.get(tokens.size() - 2) + lastToken;
            if (DOUBLE_TAIL_SENSITIVE_TOKENS.contains(doubleTail)) {
                return true;
            }
        }

        return matchesExtraKeywords(tokens);
    }

    private boolean evaluateRedactorsFailClosed(DiffFieldContext context) {
        for (DiffFieldRedactor redactor : redactors) {
            if (redactor == null) {
                continue;
            }
            try {
                if (redactor.shouldRedact(context)) {
                    return true;
                }
            } catch (Throwable ex) {
                log.warn("动态遮蔽钩子 [{}] 执行异常，按 Fail-Closed 策略强制遮蔽字段 [{}]: {}",
                        redactor.getClass().getName(), context.getFieldPath(), ex.getMessage(), ex);
                return true;
            }
        }
        return false;
    }

    private boolean isExcludedField(String fieldPath, String fieldName) {
        Set<String> excluded = security.getExcludedSensitiveFields();
        if (excluded == null || excluded.isEmpty()) {
            return false;
        }
        for (String white : excluded) {
            if (white == null || white.isBlank()) {
                continue;
            }
            String trimmed = white.trim();
            if ((fieldName != null && trimmed.equalsIgnoreCase(fieldName))
                    || (fieldPath != null && trimmed.equalsIgnoreCase(fieldPath))) {
                return true;
            }
        }
        return false;
    }

    private boolean matchesExtraKeywords(List<String> tokens) {
        Set<String> extraKeywords = security.getExtraSensitiveKeywords();
        if (extraKeywords == null || extraKeywords.isEmpty()) {
            return false;
        }
        for (String keyword : extraKeywords) {
            if (keyword == null || keyword.isBlank()) {
                continue;
            }
            List<String> kwTokens = splitIdentifierTokens(keyword);
            if (kwTokens.isEmpty() || kwTokens.size() > tokens.size()) {
                continue;
            }
            boolean tailMatched = true;
            int offset = tokens.size() - kwTokens.size();
            for (int i = 0; i < kwTokens.size(); i++) {
                if (!tokens.get(offset + i).equals(kwTokens.get(i))) {
                    tailMatched = false;
                    break;
                }
            }
            if (tailMatched) {
                return true;
            }
        }
        return false;
    }

    private static AuditDiffItem applyPlaceholder(AuditDiffItem item, DiffProtectionMode mode, String placeholder) {
        return item.toBuilder()
                .oldRawValue(item.getOldRawValue() != null ? placeholder : null)
                .newRawValue(item.getNewRawValue() != null ? placeholder : null)
                .oldDisplayValue(item.getOldDisplayValue() != null ? placeholder : null)
                .newDisplayValue(item.getNewDisplayValue() != null ? placeholder : null)
                .protectionMode(mode)
                .build();
    }

    private static String maskNullable(String primaryText, String fallbackText, DiffClassMetadata.SensitiveRule rule) {
        String source = primaryText != null ? primaryText : fallbackText;
        return source != null ? rule.mask(source) : null;
    }

    /**
     * 按驼峰与分隔符切分标识符为小写词元序列（如 "SSHPrivateKey" -> ["ssh", "private", "key"]）
     */
    static List<String> splitIdentifierTokens(String identifier) {
        List<String> tokens = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        int len = identifier.length();
        for (int i = 0; i < len; i++) {
            char ch = identifier.charAt(i);
            if (!Character.isLetterOrDigit(ch)) {
                flushToken(tokens, current);
                continue;
            }
            if (!current.isEmpty() && Character.isUpperCase(ch)) {
                char prev = identifier.charAt(i - 1);
                boolean prevLowerOrDigit = Character.isLowerCase(prev) || Character.isDigit(prev);
                boolean nextLower = (i + 1 < len) && Character.isLowerCase(identifier.charAt(i + 1));
                if (prevLowerOrDigit || (Character.isUpperCase(prev) && nextLower)) {
                    flushToken(tokens, current);
                }
            }
            current.append(Character.toLowerCase(ch));
        }
        flushToken(tokens, current);
        return tokens;
    }

    private static void flushToken(List<String> tokens, StringBuilder current) {
        if (!current.isEmpty()) {
            tokens.add(current.toString());
            current.setLength(0);
        }
    }
}
