package io.github.atengk.boot.sample.auditdiff.model;

import io.github.atengk.boot.auditdiff.annotation.DiffField;
import io.github.atengk.boot.auditdiff.annotation.DiffObject;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 动态系统参数配置领域模型（用于演示防线 3 DiffFieldRedactor 基于宿主对象条件动态遮蔽）
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@DiffObject(bizType = "SYS_PARAM", name = "系统参数")
public class SystemConfigParam {

    /**
     * 参数键名
     */
    @DiffField(label = "参数键", order = 1)
    private String paramKey;

    /**
     * 参数值（当宿主 sensitive=true 或键含敏感前缀时触发防线 3 动态遮蔽）
     */
    @DiffField(label = "参数值", order = 2)
    private String paramValue;

    /**
     * 是否为敏感参数标志位
     */
    @DiffField(label = "是否敏感", order = 3)
    private boolean sensitive;

    /**
     * 参数说明
     */
    @DiffField(label = "参数说明", order = 4)
    private String remark;
}
