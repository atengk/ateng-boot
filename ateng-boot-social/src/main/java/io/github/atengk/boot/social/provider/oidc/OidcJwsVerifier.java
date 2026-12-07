package io.github.atengk.boot.social.provider.oidc;

import io.github.atengk.boot.core.util.CryptoUtil;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.social.exception.SocialOidcTokenException;

import java.nio.charset.StandardCharsets;
import java.security.Signature;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.PSSParameterSpec;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 纯 JDK 17 OIDC JWS 签名校验器与 {@code id_token} 声明校对器
 * <p>
 * 强制实施非对称算法白名单（仅允许 {@code RS256/384/512}、{@code PS256/384/512} 与
 * {@code ES256/384/512} P1363 格式，无条件拒绝 {@code alg=none} 与任何对称 {@code HS*}），
 * 并严格核验 {@code iss}、{@code sub}、{@code aud}/{@code azp}、{@code exp}/{@code nbf}（含时钟偏移）与
 * 恒定时间 {@code nonce}。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-07
 */
public class OidcJwsVerifier {

    private static final Duration DEFAULT_CLOCK_SKEW = Duration.ofSeconds(60);

    private static final Map<String, SupportedJwsAlg> ALG_MAP;

    static {
        Map<String, SupportedJwsAlg> map = new LinkedHashMap<>();
        for (SupportedJwsAlg alg : SupportedJwsAlg.values()) {
            map.put(alg.jwtAlg, alg);
        }
        ALG_MAP = Collections.unmodifiableMap(map);
    }

    /**
     * 解析并校验 JWS 头部算法白名单
     *
     * @param idToken 原始 Compact JWS 字符串
     * @return 结构化 {@link ParsedJwt}
     */
    public ParsedJwt parseJwt(String idToken) {
        if (idToken == null || idToken.isBlank()) {
            throw new SocialOidcTokenException("OIDC 响应缺少 id_token");
        }
        String[] parts = idToken.split("\\.", -1);
        if (parts.length != 3 || parts[0].isBlank() || parts[1].isBlank() || parts[2].isBlank()) {
            throw new SocialOidcTokenException("OIDC id_token 非合法的三段式 Compact JWS 格式");
        }

        final Map<String, Object> header;
        final Map<String, Object> claims;
        final byte[] signatureBytes;
        try {
            String headerJson = new String(CryptoUtil.decodeBase64Url(parts[0]), StandardCharsets.UTF_8);
            String claimsJson = new String(CryptoUtil.decodeBase64Url(parts[1]), StandardCharsets.UTF_8);
            header = JsonUtil.parseMap(headerJson);
            claims = JsonUtil.parseMap(claimsJson);
            signatureBytes = CryptoUtil.decodeBase64Url(parts[2]);
        } catch (Exception ex) {
            throw new SocialOidcTokenException("OIDC id_token Base64URL 或 JSON 解析失败", ex);
        }

        if (header == null || claims == null || signatureBytes == null || signatureBytes.length == 0) {
            throw new SocialOidcTokenException("OIDC id_token 头部、声明或签名为空");
        }

        String alg = getString(header, "alg");
        if (alg == null || !ALG_MAP.containsKey(alg)) {
            throw new SocialOidcTokenException("OIDC id_token 使用了被拒绝或未受信任的 JWS 算法 [alg=" + alg + "]");
        }

        String kid = getString(header, "kid");
        byte[] signingInput = (parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII);
        return new ParsedJwt(
                alg,
                kid,
                signingInput,
                signatureBytes,
                Collections.unmodifiableMap(new LinkedHashMap<>(header)),
                Collections.unmodifiableMap(new LinkedHashMap<>(claims))
        );
    }

    /**
     * 使用 JWKS 公钥集验证已解析 JWT 签名
     *
     * @param jwt    已通过算法白名单校验的 JWT
     * @param jwkSet 公钥集
     * @return 验签三态结果（通过 / 未找到匹配密钥 / 签名非法）
     */
    public VerifyOutcome verifySignature(ParsedJwt jwt, OidcJwkSet jwkSet) {
        if (jwt == null) {
            throw new IllegalArgumentException("ParsedJwt 不能为空");
        }
        if (jwkSet == null || jwkSet.isEmpty()) {
            return VerifyOutcome.KEY_NOT_FOUND;
        }
        SupportedJwsAlg algSpec = ALG_MAP.get(jwt.alg());
        if (algSpec == null) {
            throw new SocialOidcTokenException("OIDC id_token 算法不受支持: " + jwt.alg());
        }

        List<OidcJwkSet.OidcJwkKey> candidates = jwkSet.findCandidates(
                jwt.kid(), jwt.alg(), algSpec.kty, algSpec.crv);
        if (candidates.isEmpty()) {
            return VerifyOutcome.KEY_NOT_FOUND;
        }

        if (algSpec.p1363SignatureLength > 0 && jwt.signatureBytes().length != algSpec.p1363SignatureLength) {
            return VerifyOutcome.SIGNATURE_INVALID;
        }

        for (OidcJwkSet.OidcJwkKey candidate : candidates) {
            if (verifySingleCandidate(jwt, algSpec, candidate)) {
                return VerifyOutcome.VERIFIED;
            }
        }
        return VerifyOutcome.SIGNATURE_INVALID;
    }

    /**
     * 严格核验 {@code id_token} 必校声明集与防重放 {@code nonce}
     *
     * @param claims         已验签后的 Claims 字典
     * @param expectedIssuer 期望发行方 {@code iss}
     * @param clientId       当前客户端标识 {@code clientId}
     * @param expectedNonce  期望防重放 {@code nonce}（为 null/空白时跳过校验）
     * @param clockSkew      允许的时钟偏移（默认 60 秒）
     * @param clock          可注入时钟
     */
    public void verifyClaims(Map<String, Object> claims,
                             String expectedIssuer,
                             String clientId,
                             String expectedNonce,
                             Duration clockSkew,
                             Clock clock) {
        if (claims == null || claims.isEmpty()) {
            throw new SocialOidcTokenException("OIDC id_token 缺少 Claims 载荷");
        }

        String iss = getString(claims, "iss");
        if (expectedIssuer == null || expectedIssuer.isBlank() || iss == null || !expectedIssuer.equals(iss)) {
            throw new SocialOidcTokenException("OIDC id_token iss 校验失败: expected=["
                    + expectedIssuer + "], actual=[" + iss + "]");
        }

        String sub = getString(claims, "sub");
        if (sub == null) {
            throw new SocialOidcTokenException("OIDC id_token 缺少必填声明 [sub]");
        }

        List<String> audiences = extractAudiences(claims.get("aud"));
        if (audiences.isEmpty() || clientId == null || clientId.isBlank() || !audiences.contains(clientId)) {
            throw new SocialOidcTokenException("OIDC id_token aud 未包含当前应用 clientId");
        }

        String azp = getString(claims, "azp");
        if (audiences.size() > 1 && (azp == null || !azp.equals(clientId))) {
            throw new SocialOidcTokenException("OIDC id_token 多值 aud 场景缺少匹配的 azp 声明");
        }
        if (azp != null && !azp.equals(clientId)) {
            throw new SocialOidcTokenException("OIDC id_token azp 与当前应用 clientId 不匹配");
        }

        Clock effectiveClock = clock != null ? clock : Clock.systemUTC();
        long nowSec = effectiveClock.instant().getEpochSecond();
        Duration effectiveSkew = (clockSkew != null && !clockSkew.isNegative()) ? clockSkew : DEFAULT_CLOCK_SKEW;
        long skewSec = effectiveSkew.getSeconds();

        if (!claims.containsKey("exp") || claims.get("exp") == null) {
            throw new SocialOidcTokenException("OIDC id_token 缺少必填声明 [exp]");
        }
        Long exp = getEpochSeconds(claims.get("exp"));
        if (exp == null) {
            throw new SocialOidcTokenException("OIDC id_token [exp] 声明格式非法");
        }
        if (nowSec >= exp + skewSec) {
            throw new SocialOidcTokenException("OIDC id_token 已过期: exp=" + exp + ", now=" + nowSec);
        }

        if (claims.containsKey("nbf") && claims.get("nbf") != null) {
            Long nbf = getEpochSeconds(claims.get("nbf"));
            if (nbf == null) {
                throw new SocialOidcTokenException("OIDC id_token [nbf] 声明格式非法");
            }
            if (nowSec + skewSec < nbf) {
                throw new SocialOidcTokenException("OIDC id_token 尚未生效: nbf=" + nbf + ", now=" + nowSec);
            }
        }

        if (expectedNonce != null && !expectedNonce.isBlank()) {
            String actualNonce = getString(claims, "nonce");
            if (!CryptoUtil.constantTimeEquals(expectedNonce, actualNonce)) {
                throw new SocialOidcTokenException("OIDC id_token 防重放 nonce 校验失败");
            }
        }
    }

    private static boolean verifySingleCandidate(ParsedJwt jwt,
                                                 SupportedJwsAlg algSpec,
                                                 OidcJwkSet.OidcJwkKey candidate) {
        try {
            Signature signature = Signature.getInstance(algSpec.jcaAlgorithm);
            signature.initVerify(candidate.publicKey());
            if (algSpec.pssSpec != null) {
                signature.setParameter(algSpec.pssSpec);
            }
            signature.update(jwt.signingInputBytes());
            return signature.verify(jwt.signatureBytes());
        } catch (Exception ex) {
            return false;
        }
    }

    private static List<String> extractAudiences(Object audObj) {
        if (audObj == null) {
            return Collections.emptyList();
        }
        if (audObj instanceof String str) {
            return str.isBlank() ? Collections.emptyList() : List.of(str.trim());
        }
        if (audObj instanceof Collection<?> col) {
            List<String> list = new ArrayList<>(col.size());
            for (Object item : col) {
                if (item != null) {
                    String s = String.valueOf(item).trim();
                    if (!s.isBlank()) {
                        list.add(s);
                    }
                }
            }
            return list;
        }
        return Collections.emptyList();
    }

    private static Long getEpochSeconds(Object rawVal) {
        if (rawVal instanceof Number num) {
            return num.longValue();
        }
        if (rawVal instanceof String str && !str.isBlank()) {
            try {
                return Long.parseLong(str.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static String getString(Map<String, Object> map, String key) {
        Object val = map.get(key);
        if (val == null) {
            return null;
        }
        String str = String.valueOf(val).trim();
        return str.isBlank() ? null : str;
    }

    /**
     * JWS 算法白名单枚举表
     */
    private enum SupportedJwsAlg {
        RS256("RS256", "RSA", null, "SHA256withRSA", null, 0),
        RS384("RS384", "RSA", null, "SHA384withRSA", null, 0),
        RS512("RS512", "RSA", null, "SHA512withRSA", null, 0),
        PS256("PS256", "RSA", null, "RSASSA-PSS",
                new PSSParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, 32, 1), 0),
        PS384("PS384", "RSA", null, "RSASSA-PSS",
                new PSSParameterSpec("SHA-384", "MGF1", MGF1ParameterSpec.SHA384, 48, 1), 0),
        PS512("PS512", "RSA", null, "RSASSA-PSS",
                new PSSParameterSpec("SHA-512", "MGF1", MGF1ParameterSpec.SHA512, 64, 1), 0),
        ES256("ES256", "EC", "P-256", "SHA256withECDSAinP1363Format", null, 64),
        ES384("ES384", "EC", "P-384", "SHA384withECDSAinP1363Format", null, 96),
        ES512("ES512", "EC", "P-521", "SHA512withECDSAinP1363Format", null, 132);

        private final String jwtAlg;
        private final String kty;
        private final String crv;
        private final String jcaAlgorithm;
        private final PSSParameterSpec pssSpec;
        private final int p1363SignatureLength;

        SupportedJwsAlg(String jwtAlg,
                        String kty,
                        String crv,
                        String jcaAlgorithm,
                        PSSParameterSpec pssSpec,
                        int p1363SignatureLength) {
            this.jwtAlg = jwtAlg;
            this.kty = kty;
            this.crv = crv;
            this.jcaAlgorithm = jcaAlgorithm;
            this.pssSpec = pssSpec;
            this.p1363SignatureLength = p1363SignatureLength;
        }
    }

    /**
     * JWS 验签三态结果
     */
    public enum VerifyOutcome {
        /**
         * 验签通过
         */
        VERIFIED,
        /**
         * 本地缓存未命中匹配候选公钥（可触发一次受冷却窗口约束的 JWKS 刷新）
         */
        KEY_NOT_FOUND,
        /**
         * 已找到候选密钥但密码学签名校验未通过
         */
        SIGNATURE_INVALID
    }

    /**
     * 已通过算法白名单校验的 JWT 不可变解析视图
     */
    public record ParsedJwt(
            String alg,
            String kid,
            byte[] signingInputBytes,
            byte[] signatureBytes,
            Map<String, Object> header,
            Map<String, Object> claims
    ) {
    }
}
