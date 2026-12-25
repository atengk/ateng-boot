package io.github.atengk.boot.sample.core.vo;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import io.github.atengk.boot.core.jackson.NumericLongSerializer;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * 64 位长整型序列化双轨契约演示视图对象
 * 演示全局默认 Long 转字符串防前端精度截断与 {@link NumericLongSerializer} 原生数值逃逸舱并存
 *
 * @author Ateng
 * @since 2026-12-25
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class NumericLongContractVO implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 分布式雪花订单号（默认经 ContextualLongToStringSerializer 序列化为 JSON 字符串防 JS 精度截断）
     */
    private Long snowflakeOrderId;

    /**
     * 商品件数（经 NumericLongSerializer 显式豁免，保持原生 JSON 数值类型）
     */
    @JsonSerialize(using = NumericLongSerializer.class)
    private Long itemQuantity;
}
