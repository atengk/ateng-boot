package io.github.atengk.boot.mfa.enums;

import io.github.atengk.boot.core.enums.IBaseEnum;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.HmacUtil;
import io.github.atengk.boot.mfa.exception.MfaResultCode;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.Locale;

/**
 * TOTP HMAC 摘要算法枚举（遵循 RFC 6238）
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Getter
@AllArgsConstructor
public enum TotpAlgorithm implements IBaseEnum<String> {

    /**
     * HMAC-SHA1（RFC 6238 默认算法，兼容全部主流手机认证器，推荐 20 字节密钥）
     */
    SHA1("SHA1", "HMAC-SHA1", HmacUtil.HMAC_SHA1, 20),

    /**
     * HMAC-SHA256（高强度算法，推荐 32 字节密钥）
     */
    SHA256("SHA256", "HMAC-SHA256", HmacUtil.HMAC_SHA256, 32),

    /**
     * HMAC-SHA512（最高强度算法，推荐 64 字节密钥）
     */
    SHA512("SHA512", "HMAC-SHA512", HmacUtil.HMAC_SHA512, 64);

    /**
     * otpauth URI 与字典标准算法编码
     */
    private final String code;

    /**
     * 展示标签
     */
    private final String label;

    /**
     * JDK JCA Mac 标准算法名称
     */
    private final String jcaAlgorithm;

    /**
     * 建议随机密钥字节数（对齐 RFC 6238 Appendix B 与哈希长度）
     */
    private final int recommendedSecretBytes;

    /**
     * 大小写不敏感解析算法编码（兼容 {@code SHA1}、{@code HmacSHA1}、{@code HMAC-SHA1} 等写法）
     *
     * @param value 算法字符串
     * @return 匹配的 {@link TotpAlgorithm}
     * @throws BusinessException 算法不支持或为空时抛出
     */
    public static TotpAlgorithm fromCode(String value) {
        if (value == null || value.isBlank()) {
            throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID, "TOTP 算法标识不能为空");
        }
        String normalized = value.trim().toUpperCase(Locale.ROOT)
                .replace("HMAC-", "")
                .replace("HMAC", "");
        for (TotpAlgorithm algorithm : values()) {
            if (algorithm.code.equals(normalized)) {
                return algorithm;
            }
        }
        throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID, "不支持的 TOTP 算法: " + value);
    }
}
