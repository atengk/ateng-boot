package io.github.atengk.boot.mybatisplus.enums;

import io.github.atengk.boot.core.enums.IBaseEnum;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 持久层字段透明加密算法枚举
 * 定义 {@code v2:} 认证加密协议支持的对称算法族（随机密文走 GCM、确定性密文走认证 SIV）。
 *
 * @author Ateng
 * @since 2026-12-25
 */
@Getter
@AllArgsConstructor
public enum CryptoAlgorithm implements IBaseEnum<String> {

    /**
     * 国际标准 AES-256-GCM（确定性字段自动映射为 HKDF-SHA256 认证 AES-SIV）
     */
    AES_GCM("AES_GCM", "AES-256-GCM 认证加密"),

    /**
     * 国密 SM4-GCM（确定性字段自动映射为 HKDF-SM3 认证 SM4-SIV）
     */
    SM4_GCM("SM4_GCM", "国密 SM4-GCM 认证加密");

    /**
     * 算法编码
     */
    private final String code;

    /**
     * 算法说明
     */
    private final String label;
}
