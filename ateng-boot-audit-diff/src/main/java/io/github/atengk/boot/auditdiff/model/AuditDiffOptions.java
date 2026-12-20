package io.github.atengk.boot.auditdiff.model;

import io.github.atengk.boot.auditdiff.enums.DiffScanMode;
import io.github.atengk.boot.core.audit.OperateTypeEnum;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.ToString;

import java.io.Serializable;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 单次对象差异比对与分发的可选参数覆写值对象
 * 未显式指定的字段自动回退全局 {@code AuditDiffProperties} 与类级元数据声明
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
@EqualsAndHashCode
@ToString
public class AuditDiffOptions implements Serializable {

    private static final long serialVersionUID = 1L;

    private static final AuditDiffOptions EMPTY = AuditDiffOptions.builder().build();

    /**
     * 覆盖业务对象类型编码
     */
    private final String bizType;

    /**
     * 覆盖业务对象可读名称
     */
    private final String bizName;

    /**
     * 覆盖业务主键标识
     */
    private final String bizId;

    /**
     * 覆盖顶层操作类型
     */
    private final OperateTypeEnum operateType;

    /**
     * 覆盖字段扫描策略（忽略 DEFAULT，支持 ALL_FIELDS 或 ANNOTATED_ONLY）
     */
    private final DiffScanMode scanMode;

    /**
     * 覆盖空字符串是否视为 null
     */
    private final Boolean treatBlankAsNull;

    /**
     * 覆盖是否自动下钻未标 nested 的普通嵌套对象
     */
    private final Boolean autoNested;

    /**
     * 覆盖最大嵌套递归深度
     */
    private final Integer maxDepth;

    /**
     * 覆盖单字段值截断长度上限
     */
    private final Integer maxValueLength;

    /**
     * 覆盖最大变更明细条目上限
     */
    private final Integer maxDiffItems;

    /**
     * 覆盖最大摘要字符上限
     */
    private final Integer maxSummaryLength;

    /**
     * 覆盖无变更时是否仍投递记录
     */
    private final Boolean recordWhenUnchanged;

    /**
     * 显式指定本次操作人标识（覆盖默认上下文解析）
     */
    private final String operatorUserId;

    /**
     * 显式指定本次操作人姓名（覆盖默认 SPI 解析）
     */
    private final String operatorUserName;

    /**
     * 业务扩展元数据字典
     */
    private final Map<String, Object> extra;

    @Builder(toBuilder = true)
    public AuditDiffOptions(String bizType,
                            String bizName,
                            String bizId,
                            OperateTypeEnum operateType,
                            DiffScanMode scanMode,
                            Boolean treatBlankAsNull,
                            Boolean autoNested,
                            Integer maxDepth,
                            Integer maxValueLength,
                            Integer maxDiffItems,
                            Integer maxSummaryLength,
                            Boolean recordWhenUnchanged,
                            String operatorUserId,
                            String operatorUserName,
                            Map<String, Object> extra) {
        this.bizType = bizType;
        this.bizName = bizName;
        this.bizId = bizId;
        this.operateType = operateType;
        this.scanMode = scanMode;
        this.treatBlankAsNull = treatBlankAsNull;
        this.autoNested = autoNested;
        this.maxDepth = maxDepth;
        this.maxValueLength = maxValueLength;
        this.maxDiffItems = maxDiffItems;
        this.maxSummaryLength = maxSummaryLength;
        this.recordWhenUnchanged = recordWhenUnchanged;
        this.operatorUserId = operatorUserId;
        this.operatorUserName = operatorUserName;
        this.extra = (extra == null || extra.isEmpty())
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(extra));
    }

    /**
     * 返回全部字段使用默认回退策略的空白选项实例
     *
     * @return 默认空白选项实例
     */
    public static AuditDiffOptions defaults() {
        return EMPTY;
    }
}
