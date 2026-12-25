package io.github.atengk.boot.sample.core.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.Map;

/**
 * 出站 SSRF 内网与保留地址段判定响应视图对象
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SsrfAddressCheckVO implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 待判定的目标地址字面量
     */
    private String targetAddress;

    /**
     * 是否命中内网、回环、链路本地、CGNAT 或保留地址段（true 表示须拒绝外呼）
     */
    private boolean internalOrReserved;

    /**
     * 是否为合法公网可达单播地址
     */
    private boolean publicAddress;

    /**
     * 常见 IPv4/IPv6/IPv4-mapped SSRF 靶向探针矩阵判定结果（true 表示被拦截为内网/保留地址）
     */
    private Map<String, Boolean> probeMatrix;

    /**
     * 分级 SSRF 策略判定详情（回环/通配、RFC1918 私网、云元数据/特殊保留地址）
     */
    private Map<String, Boolean> tieredPolicyCheck;
}
