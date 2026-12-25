package io.github.atengk.boot.web.sign.enums;

/**
 * API 签名规范化待签串协议版本枚举
 *
 * @author Ateng
 * @since 2026-12-25
 */
public enum SignCanonicalVersion {

    /**
     * V1 协议（默认）：保持与既有客户端 100% 线缆兼容
     */
    V1,

    /**
     * V2 协议：将 appId 纳入入站待签串并对 Query 参数键值执行 RFC 3986 百分号编码，
     * 彻底阻断跨应用重放与 Query 参数边界碰撞
     */
    V2
}
