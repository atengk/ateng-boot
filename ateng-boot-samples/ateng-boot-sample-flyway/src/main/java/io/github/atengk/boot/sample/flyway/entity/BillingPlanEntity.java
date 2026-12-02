package io.github.atengk.boot.sample.flyway.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import io.github.atengk.boot.mybatisplus.entity.BaseIdEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.ToString;

/**
 * 计费套餐插件配置持久层实体（严禁透出 Controller 边界）
 *
 * @author Ateng
 * @since 2026-12-02
 */
@Data
@EqualsAndHashCode(callSuper = true)
@ToString(callSuper = true)
@TableName("plugin_billing_plan")
public class BillingPlanEntity extends BaseIdEntity {

    @TableField("plan_code")
    private String planCode;

    @TableField("plan_name")
    private String planName;

    @TableField("currency")
    private String currency;

    @TableField("monthly_price")
    private Integer monthlyPrice;

    @TableField("module_name")
    private String moduleName;

    @TableField("status")
    private String status;
}
