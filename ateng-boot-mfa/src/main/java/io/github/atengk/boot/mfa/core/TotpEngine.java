package io.github.atengk.boot.mfa.core;

import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.Base32Util;
import io.github.atengk.boot.core.util.CryptoUtil;
import io.github.atengk.boot.core.util.HmacUtil;
import io.github.atengk.boot.mfa.enums.MfaVerifyFailureReason;
import io.github.atengk.boot.mfa.enums.TotpAlgorithm;
import io.github.atengk.boot.mfa.exception.MfaResultCode;
import io.github.atengk.boot.mfa.model.TotpOptions;
import io.github.atengk.boot.mfa.model.TotpVerifyResult;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Arrays;

/**
 * 纯 JDK 17 原生 RFC 6238 TOTP 生成与恒定时间全窗口校验引擎
 * <p>
 * 全面复用 {@code ateng-boot-core} 的 {@link Base32Util}、{@link HmacUtil} 与 {@link CryptoUtil#constantTimeEquals}，
 * 内置步长安全上下界保护、全漂移窗口恒定扫描防御步长偏移侧信道以及解码后密钥内存瞬态清零。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
public final class TotpEngine {

    /**
     * 新生成 TOTP 密钥最小安全熵长度（16 字节 = 128-bit）
     */
    public static final int MIN_SECRET_BYTES = 16;

    /**
     * 单次生成 TOTP 密钥最大允许字节数
     */
    public static final int MAX_SECRET_BYTES = 128;

    /**
     * 时间步长安全上界（IEEE 754 精确整数上限 2^53 - 1，兼容 Redis Lua 双精度整型比较）
     */
    public static final long MAX_SAFE_STEP = 9_007_199_254_740_991L;

    private static final int[] POW10 = {
            1, 10, 100, 1_000, 10_000, 100_000, 1_000_000, 10_000_000, 100_000_000
    };
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private TotpEngine() {
    }

    /**
     * 生成指定字节长度的密码学随机 Base32 密钥（无 {@code '='} 填充）
     *
     * @param byteLength 随机熵字节长度（必须在 [{@link #MIN_SECRET_BYTES}, {@link #MAX_SECRET_BYTES}] 范围内）
     * @return 无填充大写 RFC 4648 Base32 密钥串
     */
    public static String generateSecret(int byteLength) {
        if (byteLength < MIN_SECRET_BYTES || byteLength > MAX_SECRET_BYTES) {
            throw new BusinessException(MfaResultCode.TOTP_SECRET_INVALID,
                    "TOTP 密钥熵字节数必须在 [" + MIN_SECRET_BYTES + ", " + MAX_SECRET_BYTES + "] 范围内，实际值: "
                            + byteLength);
        }
        byte[] bytes = new byte[byteLength];
        try {
            SECURE_RANDOM.nextBytes(bytes);
            return Base32Util.encodeWithoutPadding(bytes);
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    /**
     * 校验并解码 Base32 密钥（验算场景允许任意非空合法 Base32 密钥，以兼容 RFC 6238 标准测试向量）
     *
     * @param base32Secret Base32 密钥字符串
     * @return 原始二进制密钥字节数组（调用方须在 finally 中清零）
     */
    public static byte[] decodeSecret(String base32Secret) {
        if (base32Secret == null || base32Secret.isBlank()) {
            throw new BusinessException(MfaResultCode.TOTP_SECRET_INVALID, "MFA Base32 密钥不能为空");
        }
        byte[] decoded;
        try {
            decoded = Base32Util.decode(base32Secret);
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(MfaResultCode.TOTP_SECRET_INVALID,
                    "MFA Base32 密钥格式非法: " + ex.getMessage(), ex);
        }
        if (decoded == null || decoded.length == 0) {
            throw new BusinessException(MfaResultCode.TOTP_SECRET_INVALID, "MFA 密钥解码结果不能为空");
        }
        return decoded;
    }

    /**
     * 规范化 Base32 密钥为标准无填充大写形式
     *
     * @param base32Secret 待规范化密钥
     * @return 无填充大写 Base32 密钥串
     */
    public static String normalizeSecret(String base32Secret) {
        byte[] decoded = decodeSecret(base32Secret);
        try {
            return Base32Util.encodeWithoutPadding(decoded);
        } finally {
            Arrays.fill(decoded, (byte) 0);
        }
    }

    /**
     * 基于指定时间戳与参数生成当前时间步的 TOTP 动态口令
     *
     * @param base32Secret Base32 密钥
     * @param timestamp    目标时间戳
     * @param options      已校验填充的 TOTP 参数选项
     * @return 定长左侧补零的 TOTP 数字字符串
     */
    public static String generateCode(String base32Secret, Instant timestamp, TotpOptions options) {
        if (timestamp == null) {
            throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID, "TOTP 计算时间戳不能为空");
        }
        if (options == null) {
            throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID, "TOTP 参数选项不能为空");
        }
        options.validateResolved();
        long step = computeTimeStep(timestamp, options.getPeriod().getSeconds());
        byte[] secretBytes = decodeSecret(base32Secret);
        try {
            return generateCode(secretBytes, step, options.getAlgorithm(), options.getDigits());
        } finally {
            Arrays.fill(secretBytes, (byte) 0);
        }
    }

    /**
     * 直接基于原始密钥字节与时间步计数器执行 RFC 4226 / RFC 6238 动态截断运算
     *
     * @param secretBytes 原始密钥字节数组
     * @param timeStep    时间步长计数器（非负且不超过 {@link #MAX_SAFE_STEP}）
     * @param algorithm   HMAC 摘要算法
     * @param digits      验证码位数（6 ~ 8）
     * @return 定长数字验证码
     */
    public static String generateCode(byte[] secretBytes, long timeStep, TotpAlgorithm algorithm, int digits) {
        if (secretBytes == null || secretBytes.length == 0) {
            throw new BusinessException(MfaResultCode.TOTP_SECRET_INVALID, "TOTP 密钥字节数组不能为空");
        }
        if (timeStep < 0L || timeStep > MAX_SAFE_STEP) {
            throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID,
                    "TOTP 时间步长必须在 [0, " + MAX_SAFE_STEP + "] 范围内，实际值: " + timeStep);
        }
        if (algorithm == null) {
            throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID, "TOTP 算法不能为空");
        }
        if (digits < 6 || digits > 8) {
            throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID, "TOTP 位数必须在 [6, 8] 范围内: " + digits);
        }

        byte[] counter = new byte[8];
        long value = timeStep;
        for (int i = 7; i >= 0; i--) {
            counter[i] = (byte) (value & 0xFFL);
            value >>>= 8;
        }

        byte[] hmac = HmacUtil.hmac(algorithm.getJcaAlgorithm(), counter, secretBytes);
        try {
            int offset = hmac[hmac.length - 1] & 0x0F;
            int binary = ((hmac[offset] & 0x7F) << 24)
                    | ((hmac[offset + 1] & 0xFF) << 16)
                    | ((hmac[offset + 2] & 0xFF) << 8)
                    | (hmac[offset + 3] & 0xFF);
            int otp = binary % POW10[digits];
            return formatZeroPadded(otp, digits);
        } finally {
            Arrays.fill(hmac, (byte) 0);
        }
    }

    /**
     * 无状态全窗口恒定时间验证 TOTP 动态口令（不含防重放判定）
     *
     * @param base32Secret Base32 密钥
     * @param rawCode      用户输入的动态口令（允许首尾或内部包含 ASCII 空格）
     * @param timestamp    验证时间基准
     * @param options      已填充校验的 TOTP 参数选项
     * @return 不可变验证结果，包含命中步长与偏移量或失败原因
     */
    public static TotpVerifyResult verifyStateless(String base32Secret,
                                                   String rawCode,
                                                   Instant timestamp,
                                                   TotpOptions options) {
        if (timestamp == null) {
            throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID, "TOTP 验证时间戳不能为空");
        }
        if (options == null) {
            throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID, "TOTP 参数选项不能为空");
        }
        options.validateResolved();

        byte[] secretBytes = decodeSecret(base32Secret);
        try {
            String normalizedCode = normalizeAndValidateDigits(rawCode, options.getDigits());
            if (normalizedCode == null) {
                return TotpVerifyResult.failure(MfaVerifyFailureReason.INVALID_FORMAT);
            }

            long currentStep = computeTimeStep(timestamp, options.getPeriod().getSeconds());
            long skew = options.getAllowedSkew();
            if (currentStep > MAX_SAFE_STEP - skew) {
                throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID,
                        "TOTP 时间步长叠加偏移窗口超出安全上限: " + currentStep);
            }

            long minStep = Math.max(0L, currentStep - skew);
            long maxStep = currentStep + skew;
            byte[] actualBytes = normalizedCode.getBytes(StandardCharsets.US_ASCII);

            boolean matched = false;
            long matchedStep = -1L;
            long bestAbsDrift = Long.MAX_VALUE;

            // 全窗口恒定扫描所有候选时间步，杜绝因命中后提前跳出而泄露步长偏移时序侧信道
            for (long step = minStep; step <= maxStep; step++) {
                String expectedCode = generateCode(secretBytes, step, options.getAlgorithm(), options.getDigits());
                byte[] expectedBytes = expectedCode.getBytes(StandardCharsets.US_ASCII);
                boolean stepMatch = CryptoUtil.constantTimeEquals(expectedBytes, actualBytes);
                long absDrift = Math.abs(step - currentStep);
                if (stepMatch && (!matched || absDrift < bestAbsDrift)) {
                    matched = true;
                    matchedStep = step;
                    bestAbsDrift = absDrift;
                }
            }

            if (matched) {
                int drift = (int) (matchedStep - currentStep);
                return TotpVerifyResult.success(matchedStep, drift);
            }
            return TotpVerifyResult.failure(MfaVerifyFailureReason.MISMATCH);
        } finally {
            Arrays.fill(secretBytes, (byte) 0);
        }
    }

    /**
     * 计算给定时间戳对应的非负时间步长
     *
     * @param timestamp     时间戳
     * @param periodSeconds 时间步长秒数（正数）
     * @return 时间步长计数器
     */
    public static long computeTimeStep(Instant timestamp, long periodSeconds) {
        long epochSecond = timestamp.getEpochSecond();
        if (epochSecond < 0L) {
            throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID,
                    "TOTP 时间戳不能早于 Unix 纪元 (1970-01-01T00:00:00Z): " + timestamp);
        }
        long step = Math.floorDiv(epochSecond, periodSeconds);
        if (step > MAX_SAFE_STEP) {
            throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID,
                    "TOTP 时间步长超出安全上限: " + step);
        }
        return step;
    }

    /**
     * 清洗用户输入验证码并严格验证长度与纯 ASCII 数字约束
     *
     * @param rawCode        用户输入验证码
     * @param expectedDigits 期望位数
     * @return 清洗后的纯数字串；格式非法时返回 {@code null}
     */
    static String normalizeAndValidateDigits(String rawCode, int expectedDigits) {
        if (rawCode == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder(expectedDigits);
        for (int i = 0; i < rawCode.length(); i++) {
            char c = rawCode.charAt(i);
            if (c == ' ') {
                continue;
            }
            if (c < '0' || c > '9') {
                return null;
            }
            if (sb.length() >= expectedDigits) {
                return null;
            }
            sb.append(c);
        }
        return sb.length() == expectedDigits ? sb.toString() : null;
    }

    private static String formatZeroPadded(int value, int digits) {
        char[] chars = new char[digits];
        int remaining = value;
        for (int i = digits - 1; i >= 0; i--) {
            chars[i] = (char) ('0' + (remaining % 10));
            remaining /= 10;
        }
        return new String(chars);
    }
}
