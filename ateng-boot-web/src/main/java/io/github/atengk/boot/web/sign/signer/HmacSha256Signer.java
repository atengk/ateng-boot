package io.github.atengk.boot.web.sign.signer;

import io.github.atengk.boot.core.util.HmacUtil;
import io.github.atengk.boot.web.sign.spi.ApiSigner;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;

/**
 * 基于纯 JDK 原生 HmacSHA256 算法的对称数字签名器
 * 底层密钥擦除与恒定时间比对统一收敛至 Core {@link HmacUtil}，零外部重型依赖，适用于移动端及微服务间通信
 *
 * @author Ateng
 * @since 2026-10-16
 */
public class HmacSha256Signer implements ApiSigner {

    @Override
    public String sign(String data, String secretKey) {
        if (!StringUtils.hasText(data) || !StringUtils.hasText(secretKey)) {
            throw new IllegalArgumentException("待签名数据与对称密钥不能为空");
        }
        try {
            return HmacUtil.hmacSha256Base64(data, secretKey);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("HmacSHA256 签名计算失败", e);
        }
    }

    @Override
    public boolean verify(String data, String signature, String secretKey) {
        if (!StringUtils.hasText(data) || !StringUtils.hasText(signature) || !StringUtils.hasText(secretKey)) {
            return false;
        }
        byte[] keyBytes = secretKey.getBytes(StandardCharsets.UTF_8);
        try {
            byte[] expectedBytes = HmacUtil.hmacSha256(data.getBytes(StandardCharsets.UTF_8), keyBytes);
            String expectedBase64 = Base64.getEncoder().encodeToString(expectedBytes);
            if (HmacUtil.verifyBase64(expectedBase64, signature)) {
                return true;
            }
            // 兼容客户端传入十六进制小写或大写形式（基于 Locale.ROOT 恒定时间安全比对）
            String expectedHex = HexFormat.of().formatHex(expectedBytes);
            return HmacUtil.verifyHex(expectedHex, signature);
        } catch (Exception e) {
            return false;
        } finally {
            Arrays.fill(keyBytes, (byte) 0);
        }
    }
}
