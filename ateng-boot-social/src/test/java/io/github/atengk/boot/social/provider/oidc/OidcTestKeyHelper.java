package io.github.atengk.boot.social.provider.oidc;

import io.github.atengk.boot.core.util.CryptoUtil;
import io.github.atengk.boot.core.util.JsonUtil;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.PSSParameterSpec;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * OIDC 单元测试用纯 JDK 17 真实 RSA / EC 密钥生成与 JWS 签名夹具
 *
 * @author Ateng
 * @since 2026-12-07
 */
public final class OidcTestKeyHelper {

    private OidcTestKeyHelper() {
    }

    public static KeyPair generateRsaKeyPair() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (Exception ex) {
            throw new IllegalStateException("生成测试 RSA 密钥对失败", ex);
        }
    }

    public static KeyPair generateEcKeyPair(String stdCurveName) {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
            generator.initialize(new ECGenParameterSpec(stdCurveName));
            return generator.generateKeyPair();
        } catch (Exception ex) {
            throw new IllegalStateException("生成测试 EC 密钥对失败: " + stdCurveName, ex);
        }
    }

    public static Map<String, Object> toRsaJwk(String kid, RSAPublicKey publicKey, String alg, String use) {
        Map<String, Object> jwk = new LinkedHashMap<>();
        jwk.put("kty", "RSA");
        jwk.put("kid", kid);
        if (alg != null) {
            jwk.put("alg", alg);
        }
        if (use != null) {
            jwk.put("use", use);
        }
        jwk.put("n", CryptoUtil.encodeBase64Url(toUnsignedBigIntBytes(publicKey.getModulus())));
        jwk.put("e", CryptoUtil.encodeBase64Url(toUnsignedBigIntBytes(publicKey.getPublicExponent())));
        return jwk;
    }

    public static Map<String, Object> toEcJwk(String kid, String crv, ECPublicKey publicKey, String alg) {
        int coordLen = switch (crv) {
            case "P-256" -> 32;
            case "P-384" -> 48;
            case "P-521" -> 66;
            default -> throw new IllegalArgumentException("Unsupported curve: " + crv);
        };
        Map<String, Object> jwk = new LinkedHashMap<>();
        jwk.put("kty", "EC");
        jwk.put("kid", kid);
        jwk.put("crv", crv);
        if (alg != null) {
            jwk.put("alg", alg);
        }
        jwk.put("use", "sig");
        jwk.put("x", CryptoUtil.encodeBase64Url(toFixedUnsignedBytes(publicKey.getW().getAffineX(), coordLen)));
        jwk.put("y", CryptoUtil.encodeBase64Url(toFixedUnsignedBytes(publicKey.getW().getAffineY(), coordLen)));
        return jwk;
    }

    public static String toJwksJson(List<Map<String, Object>> keys) {
        return JsonUtil.toJsonString(Map.of("keys", keys));
    }

    public static String signJwt(String alg, String kid, Map<String, Object> claims, PrivateKey privateKey) {
        try {
            Map<String, Object> header = new LinkedHashMap<>();
            header.put("typ", "JWT");
            header.put("alg", alg);
            if (kid != null) {
                header.put("kid", kid);
            }
            String headerEnc = CryptoUtil.encodeBase64Url(JsonUtil.toJsonString(header).getBytes(StandardCharsets.UTF_8));
            String payloadEnc = CryptoUtil.encodeBase64Url(JsonUtil.toJsonString(claims).getBytes(StandardCharsets.UTF_8));
            byte[] signingInput = (headerEnc + "." + payloadEnc).getBytes(StandardCharsets.US_ASCII);

            Signature sig = switch (alg) {
                case "RS256" -> Signature.getInstance("SHA256withRSA");
                case "RS384" -> Signature.getInstance("SHA384withRSA");
                case "RS512" -> Signature.getInstance("SHA512withRSA");
                case "PS256", "PS384", "PS512" -> Signature.getInstance("RSASSA-PSS");
                case "ES256" -> Signature.getInstance("SHA256withECDSAinP1363Format");
                case "ES384" -> Signature.getInstance("SHA384withECDSAinP1363Format");
                case "ES512" -> Signature.getInstance("SHA512withECDSAinP1363Format");
                default -> throw new IllegalArgumentException("Unsupported alg: " + alg);
            };
            sig.initSign(privateKey);
            if ("PS256".equals(alg)) {
                sig.setParameter(new PSSParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, 32, 1));
            } else if ("PS384".equals(alg)) {
                sig.setParameter(new PSSParameterSpec("SHA-384", "MGF1", MGF1ParameterSpec.SHA384, 48, 1));
            } else if ("PS512".equals(alg)) {
                sig.setParameter(new PSSParameterSpec("SHA-512", "MGF1", MGF1ParameterSpec.SHA512, 64, 1));
            }
            sig.update(signingInput);
            byte[] signatureBytes = sig.sign();
            return headerEnc + "." + payloadEnc + "." + CryptoUtil.encodeBase64Url(signatureBytes);
        } catch (Exception ex) {
            throw new IllegalStateException("构造测试 JWS 失败: " + alg, ex);
        }
    }

    public static String signHmacJwt(String alg, String kid, Map<String, Object> claims, String sharedSecret) {
        try {
            Map<String, Object> header = new LinkedHashMap<>();
            header.put("typ", "JWT");
            header.put("alg", alg);
            if (kid != null) {
                header.put("kid", kid);
            }
            String headerEnc = CryptoUtil.encodeBase64Url(JsonUtil.toJsonString(header).getBytes(StandardCharsets.UTF_8));
            String payloadEnc = CryptoUtil.encodeBase64Url(JsonUtil.toJsonString(claims).getBytes(StandardCharsets.UTF_8));
            byte[] signingInput = (headerEnc + "." + payloadEnc).getBytes(StandardCharsets.US_ASCII);

            String macAlg = switch (alg) {
                case "HS256" -> "HmacSHA256";
                case "HS384" -> "HmacSHA384";
                case "HS512" -> "HmacSHA512";
                default -> throw new IllegalArgumentException("Unsupported HMAC alg: " + alg);
            };
            Mac mac = Mac.getInstance(macAlg);
            mac.init(new SecretKeySpec(sharedSecret.getBytes(StandardCharsets.UTF_8), macAlg));
            byte[] sigBytes = mac.doFinal(signingInput);
            return headerEnc + "." + payloadEnc + "." + CryptoUtil.encodeBase64Url(sigBytes);
        } catch (Exception ex) {
            throw new IllegalStateException("构造测试 HMAC JWT 失败", ex);
        }
    }

    public static String unsignedNoneJwt(String algName, Map<String, Object> claims, boolean nonEmptySig) {
        Map<String, Object> header = Map.of("typ", "JWT", "alg", algName);
        String headerEnc = CryptoUtil.encodeBase64Url(JsonUtil.toJsonString(header).getBytes(StandardCharsets.UTF_8));
        String payloadEnc = CryptoUtil.encodeBase64Url(JsonUtil.toJsonString(claims).getBytes(StandardCharsets.UTF_8));
        return headerEnc + "." + payloadEnc + "." + (nonEmptySig ? "ZmFrZXNpZw" : "");
    }

    private static byte[] toUnsignedBigIntBytes(BigInteger value) {
        byte[] raw = value.toByteArray();
        if (raw.length > 1 && raw[0] == 0) {
            return Arrays.copyOfRange(raw, 1, raw.length);
        }
        return raw;
    }

    private static byte[] toFixedUnsignedBytes(BigInteger value, int targetLength) {
        byte[] raw = toUnsignedBigIntBytes(value);
        if (raw.length == targetLength) {
            return raw;
        }
        if (raw.length > targetLength) {
            return Arrays.copyOfRange(raw, raw.length - targetLength, raw.length);
        }
        byte[] padded = new byte[targetLength];
        System.arraycopy(raw, 0, padded, targetLength - raw.length, raw.length);
        return padded;
    }
}
