package io.github.atengk.boot.mfa.core;

import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.mfa.enums.TotpAlgorithm;
import io.github.atengk.boot.mfa.exception.MfaResultCode;
import io.github.atengk.boot.mfa.model.TotpOptions;
import io.github.atengk.boot.mfa.model.TotpUri;
import io.github.atengk.boot.mfa.properties.MfaProperties;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 严格遵循 RFC 3986 与 Google Authenticator Key URI 规范的 {@code otpauth://totp/} 双向编解码器
 * <p>
 * 强制拦截 ASCII 控制字符、参数分隔符冒号注入、畸形百分号转义与同名参数冲突，
 * 空格统一编码为 {@code %20} 而非 {@code +}。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
public final class OtpAuthUriCodec {

    private static final String PREFIX = "otpauth://totp/";
    private static final char[] HEX_UPPER = "0123456789ABCDEF".toCharArray();

    private OtpAuthUriCodec() {
    }

    /**
     * 构建标准的 RFC 3986 {@code otpauth://totp/} 绑定 URI
     *
     * @param issuer  签发方名称（非空白，不可含控制字符或冒号 {@code ':'}）
     * @param account 用户账户名（非空白，不可含控制字符）
     * @param secret  Base32 密钥（将自动规范化为无填充大写形式）
     * @param options 已填充校验的 TOTP 参数选项
     * @return 标准 {@code otpauth://totp/...} URI 字符串
     */
    public static String buildTotpUri(String issuer, String account, String secret, TotpOptions options) {
        if (options == null) {
            throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID, "构建 otpauth URI 时 TOTP 参数选项不能为空");
        }
        options.validateResolved();

        String cleanIssuer = validateIssuer(issuer);
        String cleanAccount = validateAccount(account);
        String normalizedSecret = TotpEngine.normalizeSecret(secret);

        String encodedIssuer = percentEncodeRfc3986(cleanIssuer);
        String encodedAccount = percentEncodeRfc3986(cleanAccount);

        return PREFIX
                + encodedIssuer + ":" + encodedAccount
                + "?secret=" + normalizedSecret
                + "&issuer=" + encodedIssuer
                + "&algorithm=" + options.getAlgorithm().getCode()
                + "&digits=" + options.getDigits()
                + "&period=" + options.getPeriod().getSeconds();
    }

    /**
     * 对称解析并严格校验 {@code otpauth://totp/} URI
     *
     * @param uri 待解析的 {@code otpauth://totp/} 字符串
     * @return 不可变强类型 {@link TotpUri}
     */
    public static TotpUri parseTotpUri(String uri) {
        if (uri == null || uri.isBlank()) {
            throw new BusinessException(MfaResultCode.OTPAUTH_URI_INVALID, "otpauth URI 不能为空");
        }
        if (MfaProperties.containsControlChar(uri)) {
            throw new BusinessException(MfaResultCode.OTPAUTH_URI_INVALID, "otpauth URI 不允许包含控制字符");
        }
        if (!uri.startsWith(PREFIX)) {
            throw new BusinessException(MfaResultCode.OTPAUTH_URI_INVALID, "仅支持 otpauth://totp/ 协议头");
        }

        String remainder = uri.substring(PREFIX.length());
        if (remainder.indexOf('#') >= 0) {
            throw new BusinessException(MfaResultCode.OTPAUTH_URI_INVALID, "otpauth URI 不允许包含未编码片段 '#' ");
        }
        int questionIdx = remainder.indexOf('?');
        if (questionIdx <= 0 || questionIdx == remainder.length() - 1) {
            throw new BusinessException(MfaResultCode.OTPAUTH_URI_INVALID, "otpauth URI 缺少标签或查询参数");
        }

        String rawLabel = remainder.substring(0, questionIdx);
        String rawQuery = remainder.substring(questionIdx + 1);
        if (rawLabel.indexOf('/') >= 0) {
            throw new BusinessException(MfaResultCode.OTPAUTH_URI_INVALID, "otpauth 标签段不允许包含路径分隔符 '/'");
        }

        LabelPair label = parseLabel(rawLabel);
        Map<String, String> params = parseQueryParams(rawQuery);

        String rawSecret = params.get("secret");
        if (rawSecret == null || rawSecret.isBlank()) {
            throw new BusinessException(MfaResultCode.OTPAUTH_URI_INVALID, "otpauth URI 缺少必填 secret 参数");
        }
        String normalizedSecret;
        try {
            normalizedSecret = TotpEngine.normalizeSecret(rawSecret);
        } catch (BusinessException ex) {
            throw new BusinessException(MfaResultCode.OTPAUTH_URI_INVALID,
                    "otpauth URI 中 secret 格式非法: " + ex.getMessage(), ex);
        }

        String queryIssuer = params.get("issuer");
        if (queryIssuer != null) {
            queryIssuer = validateIssuer(queryIssuer);
            if (label.issuer != null && !Objects.equals(label.issuer, queryIssuer)) {
                throw new BusinessException(MfaResultCode.OTPAUTH_URI_INVALID,
                        "otpauth URI 标签签发方与 issuer 查询参数不一致");
            }
        }
        String effectiveIssuer = queryIssuer != null ? queryIssuer : label.issuer;

        TotpAlgorithm algorithm = TotpAlgorithm.SHA1;
        if (params.containsKey("algorithm")) {
            try {
                algorithm = TotpAlgorithm.fromCode(params.get("algorithm"));
            } catch (BusinessException ex) {
                throw new BusinessException(MfaResultCode.OTPAUTH_URI_INVALID,
                        "otpauth URI algorithm 参数非法: " + params.get("algorithm"), ex);
            }
        }

        int digits = 6;
        if (params.containsKey("digits")) {
            digits = parseBoundedInt(params.get("digits"), "digits",
                    MfaProperties.TotpProperties.MIN_DIGITS,
                    MfaProperties.TotpProperties.MAX_DIGITS);
        }

        long periodSeconds = 30L;
        if (params.containsKey("period")) {
            periodSeconds = parseBoundedInt(params.get("period"), "period",
                    (int) MfaProperties.TotpProperties.MIN_PERIOD_SECONDS,
                    (int) MfaProperties.TotpProperties.MAX_PERIOD_SECONDS);
        }

        return new TotpUri(effectiveIssuer, label.account, normalizedSecret,
                algorithm, digits, Duration.ofSeconds(periodSeconds));
    }

    /**
     * 按 RFC 3986 §2.3 规则执行严格百分号编码（空格编码为 {@code %20}）
     *
     * @param input 原始文本
     * @return RFC 3986 编码字符串
     */
    public static String percentEncodeRfc3986(String input) {
        byte[] bytes = input.getBytes(StandardCharsets.UTF_8);
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte raw : bytes) {
            int b = raw & 0xFF;
            if (isUnreserved(b)) {
                out.append((char) b);
            } else {
                out.append('%');
                out.append(HEX_UPPER[(b >>> 4) & 0x0F]);
                out.append(HEX_UPPER[b & 0x0F]);
            }
        }
        return out.toString();
    }

    /**
     * 严格 RFC 3986 百分号解码（不将 {@code '+'} 视作空格，拒绝残缺转义与控制字符）
     *
     * @param encoded 待解码文本
     * @return 解码后的 UTF-8 文本
     */
    public static String percentDecodeStrict(String encoded) {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream(encoded.length());
        for (int i = 0; i < encoded.length(); i++) {
            char c = encoded.charAt(i);
            if (c <= 0x1F || c == 0x7F) {
                throw new BusinessException(MfaResultCode.OTPAUTH_URI_INVALID, "otpauth URI 包含非法控制字符");
            }
            if (c == '%') {
                if (i + 2 >= encoded.length()) {
                    throw new BusinessException(MfaResultCode.OTPAUTH_URI_INVALID,
                            "otpauth URI 包含不完整的百分号编码");
                }
                int high = Character.digit(encoded.charAt(i + 1), 16);
                int low = Character.digit(encoded.charAt(i + 2), 16);
                if (high < 0 || low < 0) {
                    throw new BusinessException(MfaResultCode.OTPAUTH_URI_INVALID,
                            "otpauth URI 包含非法十六进制转义序列");
                }
                buffer.write((high << 4) | low);
                i += 2;
            } else {
                if (c < 0x80) {
                    buffer.write(c);
                } else {
                    byte[] utf8 = String.valueOf(c).getBytes(StandardCharsets.UTF_8);
                    buffer.writeBytes(utf8);
                }
            }
        }
        String decoded = buffer.toString(StandardCharsets.UTF_8);
        if (MfaProperties.containsControlChar(decoded)) {
            throw new BusinessException(MfaResultCode.OTPAUTH_URI_INVALID,
                    "otpauth URI 解码后包含非法控制字符");
        }
        return decoded;
    }

    private static LabelPair parseLabel(String rawLabel) {
        int firstColon = rawLabel.indexOf(':');
        if (firstColon >= 0) {
            if (rawLabel.indexOf(':', firstColon + 1) >= 0) {
                throw new BusinessException(MfaResultCode.OTPAUTH_URI_INVALID,
                        "otpauth URI 标签段不允许包含多个未编码冒号 ':'");
            }
            String issuer = validateIssuer(percentDecodeStrict(rawLabel.substring(0, firstColon)));
            String account = validateAccount(percentDecodeStrict(rawLabel.substring(firstColon + 1)));
            return new LabelPair(issuer, account);
        }

        String decoded = percentDecodeStrict(rawLabel);
        int decodedColon = decoded.indexOf(':');
        if (decodedColon >= 0) {
            String issuer = validateIssuer(decoded.substring(0, decodedColon));
            String account = validateAccount(decoded.substring(decodedColon + 1));
            return new LabelPair(issuer, account);
        }
        return new LabelPair(null, validateAccount(decoded));
    }

    private static Map<String, String> parseQueryParams(String rawQuery) {
        Map<String, String> params = new LinkedHashMap<>();
        String[] pairs = rawQuery.split("&", -1);
        for (String pair : pairs) {
            if (pair.isEmpty()) {
                throw new BusinessException(MfaResultCode.OTPAUTH_URI_INVALID, "otpauth URI 包含空查询参数段");
            }
            int eqIdx = pair.indexOf('=');
            if (eqIdx <= 0) {
                throw new BusinessException(MfaResultCode.OTPAUTH_URI_INVALID,
                        "otpauth URI 查询参数缺少 '=' 键名分隔符: " + pair);
            }
            String key = percentDecodeStrict(pair.substring(0, eqIdx));
            String value = percentDecodeStrict(pair.substring(eqIdx + 1));
            if (key.isBlank()) {
                throw new BusinessException(MfaResultCode.OTPAUTH_URI_INVALID, "otpauth URI 查询参数键不能为空");
            }
            if (params.containsKey(key)) {
                throw new BusinessException(MfaResultCode.OTPAUTH_URI_INVALID,
                        "otpauth URI 不允许重复出现参数键: " + key);
            }
            params.put(key, value);
        }
        return params;
    }

    private static String validateIssuer(String issuer) {
        if (issuer == null || issuer.isBlank()) {
            throw new BusinessException(MfaResultCode.OTPAUTH_URI_INVALID, "签发方 issuer 不能为空");
        }
        if (MfaProperties.containsControlChar(issuer)) {
            throw new BusinessException(MfaResultCode.OTPAUTH_URI_INVALID, "签发方 issuer 不允许包含控制字符");
        }
        String trimmed = issuer.trim();
        if (trimmed.indexOf(':') >= 0) {
            throw new BusinessException(MfaResultCode.OTPAUTH_URI_INVALID, "签发方 issuer 不允许包含冒号 ':'");
        }
        return trimmed;
    }

    private static String validateAccount(String account) {
        if (account == null || account.isBlank()) {
            throw new BusinessException(MfaResultCode.OTPAUTH_URI_INVALID, "账户标识 account 不能为空");
        }
        if (MfaProperties.containsControlChar(account)) {
            throw new BusinessException(MfaResultCode.OTPAUTH_URI_INVALID, "账户标识 account 不允许包含控制字符");
        }
        return account.trim();
    }

    private static int parseBoundedInt(String rawValue, String paramName, int min, int max) {
        if (rawValue == null || rawValue.isEmpty()) {
            throw new BusinessException(MfaResultCode.OTPAUTH_URI_INVALID,
                    "otpauth URI 参数 " + paramName + " 不能为空");
        }
        int parsed;
        try {
            parsed = Integer.parseInt(rawValue);
        } catch (NumberFormatException ex) {
            throw new BusinessException(MfaResultCode.OTPAUTH_URI_INVALID,
                    "otpauth URI 参数 " + paramName + " 不是合法整数: " + rawValue, ex);
        }
        if (parsed < min || parsed > max) {
            throw new BusinessException(MfaResultCode.OTPAUTH_URI_INVALID,
                    "otpauth URI 参数 " + paramName + " 超出范围 [" + min + ", " + max + "]: " + parsed);
        }
        return parsed;
    }

    private static boolean isUnreserved(int b) {
        return (b >= 'A' && b <= 'Z')
                || (b >= 'a' && b <= 'z')
                || (b >= '0' && b <= '9')
                || b == '-' || b == '.' || b == '_' || b == '~';
    }

    private record LabelPair(String issuer, String account) {
    }
}
