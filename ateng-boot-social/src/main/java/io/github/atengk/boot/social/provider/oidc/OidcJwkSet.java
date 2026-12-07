package io.github.atengk.boot.social.provider.oidc;

import io.github.atengk.boot.core.util.CryptoUtil;
import io.github.atengk.boot.social.exception.SocialOidcTokenException;
import lombok.extern.slf4j.Slf4j;

import java.math.BigInteger;
import java.security.AlgorithmParameters;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * 基于纯 JDK 17 {@link KeyFactory} 与 {@link AlgorithmParameters} 解析的 JWKS 公钥集容器
 * <p>
 * 仅解析用于签名校验（{@code use=sig} / {@code key_ops} 含 {@code verify}）的 {@code RSA} 与
 * {@code EC}（{@code P-256}/{@code P-384}/{@code P-521}）公钥，安全忽略未知密钥类型以避免污染有效集合。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-07
 */
@Slf4j
public final class OidcJwkSet {

    private static final Map<String, String> EC_CURVE_TO_STD_NAME = Map.of(
            "P-256", "secp256r1",
            "P-384", "secp384r1",
            "P-521", "secp521r1"
    );

    private final List<OidcJwkKey> keys;

    private OidcJwkSet(List<OidcJwkKey> keys) {
        this.keys = Collections.unmodifiableList(new ArrayList<>(keys));
    }

    /**
     * 解析标准 JWKS JSON 字典为不可变公钥集
     *
     * @param jwksMap JWKS JSON 对象
     * @return 解析后的 JWKS 公钥集
     */
    public static OidcJwkSet parse(Map<String, Object> jwksMap) {
        if (jwksMap == null) {
            throw new SocialOidcTokenException("OIDC JWKS 响应为空");
        }
        Object rawKeys = jwksMap.get("keys");
        if (!(rawKeys instanceof Collection<?> keyCollection)) {
            throw new SocialOidcTokenException("OIDC JWKS 响应缺少有效的 keys 数组");
        }

        List<OidcJwkKey> parsedKeys = new ArrayList<>();
        for (Object item : keyCollection) {
            if (!(item instanceof Map<?, ?> rawKeyMap)) {
                log.debug("忽略非对象结构的 JWKS 密钥条目");
                continue;
            }
            OidcJwkKey jwkKey = parseSingleKey(rawKeyMap);
            if (jwkKey != null) {
                parsedKeys.add(jwkKey);
            }
        }
        return new OidcJwkSet(parsedKeys);
    }

    /**
     * 按 JWS 头部与算法约束检索候选签名公钥
     *
     * @param kid         JWS 头部密钥标识（为空时不限定 kid）
     * @param jwsAlg      JWS 算法名称（如 RS256、ES256）
     * @param expectedKty 期望密钥类型（RSA / EC）
     * @param expectedCrv 期望 EC 曲线名（RSA 时为 null）
     * @return 候选公钥列表（保底返回空集合）
     */
    public List<OidcJwkKey> findCandidates(String kid, String jwsAlg, String expectedKty, String expectedCrv) {
        if (expectedKty == null || keys.isEmpty()) {
            return Collections.emptyList();
        }
        boolean hasKid = kid != null && !kid.isBlank();
        List<OidcJwkKey> matches = new ArrayList<>();
        for (OidcJwkKey key : keys) {
            if (!expectedKty.equalsIgnoreCase(key.kty())) {
                continue;
            }
            if (expectedCrv != null && !expectedCrv.equalsIgnoreCase(key.crv())) {
                continue;
            }
            if (key.alg() != null && !key.alg().isBlank() && !key.alg().equals(jwsAlg)) {
                continue;
            }
            if (hasKid && !kid.equals(key.kid())) {
                continue;
            }
            matches.add(key);
        }
        return matches;
    }

    /**
     * 判断当前公钥集中是否包含指定 {@code kid}
     *
     * @param kid 密钥标识
     * @return true 表示存在匹配密钥
     */
    public boolean containsKid(String kid) {
        if (kid == null || kid.isBlank()) {
            return false;
        }
        for (OidcJwkKey key : keys) {
            if (kid.equals(key.kid())) {
                return true;
            }
        }
        return false;
    }

    public boolean isEmpty() {
        return keys.isEmpty();
    }

    public int size() {
        return keys.size();
    }

    private static OidcJwkKey parseSingleKey(Map<?, ?> rawKeyMap) {
        String use = getString(rawKeyMap, "use");
        if (use != null && !"sig".equalsIgnoreCase(use)) {
            log.debug("忽略非签名用途的 JWK: kid=[{}], use=[{}]", getString(rawKeyMap, "kid"), use);
            return null;
        }
        if (!isKeyOpsCompatible(rawKeyMap.get("key_ops"))) {
            log.debug("忽略 key_ops 不含 verify 的 JWK: kid=[{}]", getString(rawKeyMap, "kid"));
            return null;
        }

        String kty = getString(rawKeyMap, "kty");
        String kid = getString(rawKeyMap, "kid");
        String alg = getString(rawKeyMap, "alg");
        if ("RSA".equalsIgnoreCase(kty)) {
            return buildRsaKey(rawKeyMap, kid, alg);
        }
        if ("EC".equalsIgnoreCase(kty)) {
            return buildEcKey(rawKeyMap, kid, alg);
        }

        log.debug("忽略未支持的 JWK 密钥类型: kid=[{}], kty=[{}]", kid, kty);
        return null;
    }

    private static OidcJwkKey buildRsaKey(Map<?, ?> rawKeyMap, String kid, String alg) {
        String n = getString(rawKeyMap, "n");
        String e = getString(rawKeyMap, "e");
        if (n == null || e == null) {
            log.debug("忽略缺少 n/e 参数的 RSA JWK: kid=[{}]", kid);
            return null;
        }
        try {
            byte[] nBytes = CryptoUtil.decodeBase64Url(n);
            byte[] eBytes = CryptoUtil.decodeBase64Url(e);
            if (nBytes == null || nBytes.length == 0 || eBytes == null || eBytes.length == 0) {
                return null;
            }
            BigInteger modulus = new BigInteger(1, nBytes);
            BigInteger exponent = new BigInteger(1, eBytes);
            if (modulus.signum() <= 0 || exponent.signum() <= 0) {
                return null;
            }
            PublicKey publicKey = KeyFactory.getInstance("RSA")
                    .generatePublic(new RSAPublicKeySpec(modulus, exponent));
            return new OidcJwkKey(kid, "RSA", alg, null, publicKey);
        } catch (Exception ex) {
            log.debug("解析 RSA JWK 失败并跳过: kid=[{}], cause=[{}]", kid, ex.getMessage());
            return null;
        }
    }

    private static OidcJwkKey buildEcKey(Map<?, ?> rawKeyMap, String kid, String alg) {
        String crv = getString(rawKeyMap, "crv");
        String x = getString(rawKeyMap, "x");
        String y = getString(rawKeyMap, "y");
        String stdCurve = crv != null ? EC_CURVE_TO_STD_NAME.get(crv) : null;
        if (stdCurve == null || x == null || y == null) {
            log.debug("忽略未支持曲线或缺少坐标的 EC JWK: kid=[{}], crv=[{}]", kid, crv);
            return null;
        }
        try {
            byte[] xBytes = CryptoUtil.decodeBase64Url(x);
            byte[] yBytes = CryptoUtil.decodeBase64Url(y);
            if (xBytes == null || xBytes.length == 0 || yBytes == null || yBytes.length == 0) {
                return null;
            }
            AlgorithmParameters parameters = AlgorithmParameters.getInstance("EC");
            parameters.init(new ECGenParameterSpec(stdCurve));
            ECParameterSpec ecSpec = parameters.getParameterSpec(ECParameterSpec.class);
            ECPoint point = new ECPoint(new BigInteger(1, xBytes), new BigInteger(1, yBytes));
            PublicKey publicKey = KeyFactory.getInstance("EC")
                    .generatePublic(new ECPublicKeySpec(point, ecSpec));
            return new OidcJwkKey(kid, "EC", alg, crv, publicKey);
        } catch (Exception ex) {
            log.debug("解析 EC JWK 失败并跳过: kid=[{}], crv=[{}], cause=[{}]", kid, crv, ex.getMessage());
            return null;
        }
    }

    private static boolean isKeyOpsCompatible(Object keyOps) {
        if (!(keyOps instanceof Collection<?> ops) || ops.isEmpty()) {
            return true;
        }
        for (Object op : ops) {
            if ("verify".equalsIgnoreCase(String.valueOf(op))) {
                return true;
            }
        }
        return false;
    }

    private static String getString(Map<?, ?> map, String key) {
        Object val = map.get(key);
        if (val == null) {
            return null;
        }
        String str = String.valueOf(val).trim();
        return str.isBlank() ? null : str;
    }

    /**
     * 单条不可变 JWK 公钥记录
     *
     * @param kid       密钥标识
     * @param kty       密钥类型（RSA / EC）
     * @param alg       可选绑定算法
     * @param crv       可选 EC 曲线名称
     * @param publicKey JDK 标准公钥实例
     */
    public record OidcJwkKey(String kid, String kty, String alg, String crv, PublicKey publicKey) {
    }
}
