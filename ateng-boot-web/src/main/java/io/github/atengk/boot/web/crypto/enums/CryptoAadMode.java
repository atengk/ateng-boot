package io.github.atengk.boot.web.crypto.enums;

/**
 * API 传输层混合加密 AEAD 附加认证数据（AAD）绑定模式枚举
 *
 * @author Ateng
 * @since 2026-12-25
 */
public enum CryptoAadMode {

    /**
     * 不绑定 AAD（默认兼容最低接入门槛）
     */
    NONE,

    /**
     * 标准 AAD 模式（等价于历史 {@code bind-aad=true}）：绑定 {@code appId|keyId|algorithm}
     */
    STANDARD,

    /**
     * 严格 AAD 模式：采用定长前缀编码绑定 {@code direction|method|uri|appId|keyId|algorithm}，
     * 消除分隔符碰撞并防御跨接口密文移植与 {@code REQUEST_SESSION_KEY} 跨方向反射攻击
     */
    STRICT
}
