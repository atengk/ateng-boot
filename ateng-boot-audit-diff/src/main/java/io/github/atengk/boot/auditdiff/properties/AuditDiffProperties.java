package io.github.atengk.boot.auditdiff.properties;

import io.github.atengk.boot.auditdiff.enums.DiffScanMode;
import io.github.atengk.boot.auditdiff.exception.AuditDiffException;
import io.github.atengk.boot.auditdiff.exception.AuditDiffResultCode;
import io.github.atengk.boot.core.constant.DatePattern;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.DateTimeException;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 对象变更审计底座强类型配置属性类
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@ConfigurationProperties(prefix = "ateng.boot.audit-diff")
public class AuditDiffProperties {

    /**
     * 默认排除的持久化与序列化技术噪音字段基线
     */
    public static final Set<String> DEFAULT_NOISE_FIELDS = Set.of(
            "serialVersionUID",
            "createTime",
            "updateTime",
            "createBy",
            "updateBy",
            "version",
            "deleted"
    );

    /**
     * 允许的最大嵌套递归深度上限
     */
    public static final int MAX_ALLOWED_DEPTH = 32;

    /**
     * 是否启用对象变更审计自动装配（默认开启）
     */
    private boolean enabled = true;

    /**
     * 全局默认字段扫描策略（允许 ALL_FIELDS 或 ANNOTATED_ONLY，默认 ALL_FIELDS）
     */
    private DiffScanMode defaultScanMode = DiffScanMode.ALL_FIELDS;

    /**
     * 是否自动排除默认技术噪音字段基线（默认开启；显式标注 @DiffField 的字段不受此排除限制）
     */
    private boolean excludeDefaultNoiseFields = true;

    /**
     * 全局追加排除的字段名集合
     */
    private Set<String> extraIgnoredFields = new LinkedHashSet<>();

    /**
     * 是否将空字符串与纯空白字符串视同 null 参与判等（默认 false，严格区分 null 与空串）
     */
    private boolean treatBlankAsNull = false;

    /**
     * 是否在未显式标注 @DiffField(nested = true) 时自动递归下钻普通嵌套 POJO（默认 false）
     */
    private boolean autoNested = false;

    /**
     * 嵌套对象与集合下钻最大递归深度（范围 1 ~ 32，默认 5）
     */
    private int maxDepth = 5;

    /**
     * 单字段值最大保留字符长度（默认 2048，超长将安全截断并附原始长度标记）
     */
    private int maxValueLength = 2048;

    /**
     * 单次 Diff 最多保留的变更明细条目数（默认 200，超限截断并置位 truncated 标志）
     */
    private int maxDiffItems = 200;

    /**
     * 默认人类可读摘要最大字符长度（默认 500）
     */
    private int maxSummaryLength = 500;

    /**
     * 默认日期时间格式化模板
     */
    private String dateTimePattern = DatePattern.NORM_DATETIME_PATTERN;

    /**
     * 默认纯日期格式化模板
     */
    private String datePattern = DatePattern.NORM_DATE_PATTERN;

    /**
     * 默认纯时间格式化模板
     */
    private String timePattern = DatePattern.NORM_TIME_PATTERN;

    /**
     * 时间瞬间类型（Instant / Date 等）格式化时区（默认 Asia/Shanghai）
     */
    private String timeZone = DatePattern.DEFAULT_TIME_ZONE;

    /**
     * 无字段发生变更时是否仍分发记录（默认 false 静默跳过）
     */
    private boolean recordWhenUnchanged = false;

    /**
     * 启动期主动校验配置合法性（Fail-Fast）
     */
    public void validate() {
        if (defaultScanMode == null || defaultScanMode == DiffScanMode.DEFAULT) {
            throw new AuditDiffException(AuditDiffResultCode.CONFIG_INVALID,
                    "ateng.boot.audit-diff.default-scan-mode 仅支持 ALL_FIELDS 或 ANNOTATED_ONLY");
        }
        if (maxDepth < 1 || maxDepth > MAX_ALLOWED_DEPTH) {
            throw new AuditDiffException(AuditDiffResultCode.CONFIG_INVALID,
                    "ateng.boot.audit-diff.max-depth 必须在 [1, " + MAX_ALLOWED_DEPTH + "] 范围内，实际值: " + maxDepth);
        }
        if (maxValueLength < 1) {
            throw new AuditDiffException(AuditDiffResultCode.CONFIG_INVALID,
                    "ateng.boot.audit-diff.max-value-length 必须大于等于 1，实际值: " + maxValueLength);
        }
        if (maxDiffItems < 1) {
            throw new AuditDiffException(AuditDiffResultCode.CONFIG_INVALID,
                    "ateng.boot.audit-diff.max-diff-items 必须大于等于 1，实际值: " + maxDiffItems);
        }
        if (maxSummaryLength < 1) {
            throw new AuditDiffException(AuditDiffResultCode.CONFIG_INVALID,
                    "ateng.boot.audit-diff.max-summary-length 必须大于等于 1，实际值: " + maxSummaryLength);
        }
        validatePattern("ateng.boot.audit-diff.date-time-pattern", dateTimePattern);
        validatePattern("ateng.boot.audit-diff.date-pattern", datePattern);
        validatePattern("ateng.boot.audit-diff.time-pattern", timePattern);
        resolveZoneId();
    }

    /**
     * 解析并校验目标时区
     *
     * @return 时区对象
     */
    public ZoneId resolveZoneId() {
        if (timeZone == null || timeZone.isBlank()) {
            throw new AuditDiffException(AuditDiffResultCode.CONFIG_INVALID,
                    "ateng.boot.audit-diff.time-zone 不能为空");
        }
        try {
            return ZoneId.of(timeZone.trim());
        } catch (DateTimeException ex) {
            throw new AuditDiffException(AuditDiffResultCode.CONFIG_INVALID,
                    "ateng.boot.audit-diff.time-zone 非法: " + timeZone, ex);
        }
    }

    /**
     * 获取当前生效的默认忽略字段名不可变集合
     *
     * @return 忽略字段名集合
     */
    public Set<String> effectiveIgnoredFields() {
        Set<String> ignored = new LinkedHashSet<>();
        if (excludeDefaultNoiseFields) {
            ignored.addAll(DEFAULT_NOISE_FIELDS);
        }
        if (extraIgnoredFields != null) {
            for (String field : extraIgnoredFields) {
                if (field != null && !field.isBlank()) {
                    ignored.add(field.trim());
                }
            }
        }
        return Collections.unmodifiableSet(ignored);
    }

    private static void validatePattern(String propertyName, String pattern) {
        if (pattern == null || pattern.isBlank()) {
            throw new AuditDiffException(AuditDiffResultCode.CONFIG_INVALID, propertyName + " 不能为空");
        }
        try {
            DateTimeFormatter.ofPattern(pattern);
        } catch (IllegalArgumentException ex) {
            throw new AuditDiffException(AuditDiffResultCode.CONFIG_INVALID,
                    propertyName + " 格式模板非法: " + pattern, ex);
        }
    }
}
