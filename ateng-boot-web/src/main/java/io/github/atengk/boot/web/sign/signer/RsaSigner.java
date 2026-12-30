package io.github.atengk.boot.web.sign.signer;

import io.github.atengk.boot.core.concurrent.ConcurrentLruCache;
import io.github.atengk.boot.core.util.RsaUtil;
import io.github.atengk.boot.web.sign.spi.ApiSigner;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.util.Base64;

/**
 * 基于纯 JDK 原生 RSA (SHA256withRSA) 算法的非对称数字签名器
 * 严格分离公钥验签与私钥加签，底层密码学原语统一委托至 {@link RsaUtil}，
 * 并通过有界 {@link ConcurrentLruCache} 缓存解析后的密钥对象消除高频请求重复 DER 解码开销
 *
 * @author Ateng
 * @since 2026-10-16
 */
public class RsaSigner implements ApiSigner {

    private static final int KEY_CACHE_CAPACITY = 256;

    private final ConcurrentLruCache<String, PrivateKey> privateKeyCache = new ConcurrentLruCache<>(KEY_CACHE_CAPACITY);
    private final ConcurrentLruCache<String, PublicKey> publicKeyCache = new ConcurrentLruCache<>(KEY_CACHE_CAPACITY);

    @Override
    public String sign(String data, String privateKeyPem) {
        if (!StringUtils.hasText(data) || !StringUtils.hasText(privateKeyPem)) {
            throw new IllegalArgumentException("待签名数据与 RSA 私钥不能为空");
        }
        try {
            PrivateKey privateKey = privateKeyCache.computeIfAbsent(privateKeyPem, RsaUtil::parsePrivateKey);
            byte[] sigBytes = RsaUtil.signSha256(data.getBytes(StandardCharsets.UTF_8), privateKey);
            return Base64.getEncoder().encodeToString(sigBytes);
        } catch (Exception e) {
            throw new IllegalStateException("RSA 数据加签失败", e);
        }
    }

    @Override
    public boolean verify(String data, String signature, String publicKeyPem) {
        if (!StringUtils.hasText(data) || !StringUtils.hasText(signature) || !StringUtils.hasText(publicKeyPem)) {
            return false;
        }
        try {
            PublicKey publicKey = publicKeyCache.computeIfAbsent(publicKeyPem, RsaUtil::parsePublicKey);
            byte[] sigBytes = Base64.getDecoder().decode(signature.replaceAll("\\s+", ""));
            return RsaUtil.verifySha256(data.getBytes(StandardCharsets.UTF_8), sigBytes, publicKey);
        } catch (Exception e) {
            return false;
        }
    }
}
