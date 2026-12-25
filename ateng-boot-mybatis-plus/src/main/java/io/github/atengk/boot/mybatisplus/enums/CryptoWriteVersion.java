package io.github.atengk.boot.mybatisplus.enums;

import io.github.atengk.boot.core.enums.IBaseEnum;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 持久层字段加密写入协议版本枚举
 * 用于控制新写入密文的协议版本，解密端始终自动识别并向下兼容历史 {@code v1:} 与无前缀明文。
 *
 * @author Ateng
 * @since 2026-12-25
 */
@Getter
@AllArgsConstructor
public enum CryptoWriteVersion implements IBaseEnum<String> {

    /**
     * v2 认证加密协议（默认）：支持 AES-GCM / SM4-GCM、认证 SIV 与多密钥环轮换
     */
    V2("v2", "v2 认证加密协议"),

    /**
     * v1 兼容协议：仅用于多节点跨版本灰度滚动发布期间临时回退写入
     */
    V1("v1", "v1 历史兼容协议");

    /**
     * 协议版本编码
     */
    private final String code;

    /**
     * 协议版本说明
     */
    private final String label;
}
