package io.github.atengk.boot.auditdiff.properties;

import io.github.atengk.boot.auditdiff.enums.DiffScanMode;
import io.github.atengk.boot.auditdiff.exception.AuditDiffException;
import io.github.atengk.boot.auditdiff.exception.AuditDiffResultCode;
import io.github.atengk.boot.core.constant.DatePattern;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.NestedConfigurationProperty;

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
     * 三道 Fail-Safe 安全防线配置
     */
    @NestedConfigurationProperty
    private SecurityProperties security = new SecurityProperties();

    /**
     * 事务提交后异步分发与事件总线配置
     */
    @NestedConfigurationProperty
    private DispatchProperties dispatch = new DispatchProperties();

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
        if (security == null) {
            throw new AuditDiffException(AuditDiffResultCode.CONFIG_INVALID,
                    "ateng.boot.audit-diff.security 配置不能为空");
        }
        if (dispatch == null) {
            throw new AuditDiffException(AuditDiffResultCode.CONFIG_INVALID,
                    "ateng.boot.audit-diff.dispatch 配置不能为空");
        }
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

    /**
     * 安全防线子配置
     */
    @Data
    public static class SecurityProperties {

        /**
         * 加密列或高敏字段确认变化后输出的默认保护占位符
         */
        public static final String ENCRYPTED_PLACEHOLDER = "***[ENCRYPTED_CHANGED]";

        /**
         * 动态条件遮蔽钩子命中或异常降级时输出的保护占位符
         */
        public static final String PROTECTED_PLACEHOLDER = "***[PROTECTED]";

        /**
         * MyBatis-Plus 持久层加密注解全限定类名（用于零 ORM 编译耦合纯反射探测）
         */
        public static final String FIELD_ENCRYPT_ANNOTATION_NAME = "io.github.atengk.boot.mybatisplus.annotation.FieldEncrypt";

        /**
         * 是否启用高敏字段名基线自动熔断（默认开启）
         */
        private boolean detectSensitiveFieldNames = true;

        /**
         * 是否启用纯反射类名探测 @FieldEncrypt 注解（默认开启）
         */
        private boolean detectMybatisFieldEncrypt = true;

        /**
         * 业务线额外追加的高敏字段关键词集合
         */
        private Set<String> extraSensitiveKeywords = new LinkedHashSet<>();

        /**
         * 精确豁免高敏字段名词尾熔断的字段名或路径白名单集合
         */
        private Set<String> excludedSensitiveFields = new LinkedHashSet<>();
    }

    /**
     * 事务提交与异步分发子配置
     */
    @Data
    public static class DispatchProperties {

        /**
         * 是否启用异步分发（默认 true；false 时就地同步分发）
         */
        private boolean async = true;

        /**
         * 是否在存在活跃 Spring 事务时延迟至物理提交后执行分发（默认 true，杜绝回滚幻影记录）
         */
        private boolean afterCommit = true;

        /**
         * 是否在分发同时发布 Spring 领域事件 AuditDiffRecordedEvent（默认 true）
         */
        private boolean publishEvent = true;

        /**
         * 可选指定自定义异步线程池 Bean 名称（留空则委托 Core AsyncUtil.getExecutor()）
         */
        private String executorBeanName = "";
    }
}
