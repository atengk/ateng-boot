package io.github.atengk.boot.mfa.properties;

import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.PasswordUtil;
import io.github.atengk.boot.mfa.enums.MfaReplayFailurePolicy;
import io.github.atengk.boot.mfa.enums.TotpAlgorithm;
import io.github.atengk.boot.mfa.exception.MfaResultCode;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.NestedConfigurationProperty;

import java.time.Duration;
import java.util.Locale;

/**
 * MFA 多因素认证强类型配置属性类
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
@ConfigurationProperties(prefix = "ateng.boot.mfa")
public class MfaProperties {

    /**
     * 恢复码无歧义字符表常量（用于校验自定义分隔符不得与恢复码字符冲突）
     */
    private static final String RECOVERY_ALPHABET = "23456789ABCDEFGHJKMNPQRSTVWXYZ";

    /**
     * 是否启用 MFA 多因素认证自动装配（默认开启）
     */
    private boolean enabled = true;

    /**
     * TOTP 动态口令协议参数配置
     */
    @NestedConfigurationProperty
    private TotpProperties totp = new TotpProperties();

    /**
     * 一次性紧急恢复码生成与哈希安全参数配置
     */
    @NestedConfigurationProperty
    private RecoveryProperties recovery = new RecoveryProperties();

    /**
     * 同时间步防重放守卫配置
     */
    @NestedConfigurationProperty
    private ReplayProperties replay = new ReplayProperties();

    /**
     * 启动期或构建期主动校验全量配置边界（Fail-Fast）
     */
    public void validate() {
        if (totp == null) {
            throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID, "ateng.boot.mfa.totp 配置不能为空");
        }
        totp.validate();

        if (recovery == null) {
            throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID, "ateng.boot.mfa.recovery 配置不能为空");
        }
        recovery.validate();

        if (replay == null) {
            throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID, "ateng.boot.mfa.replay 配置不能为空");
        }
        replay.validate();
    }

    /**
     * 判断字符是否为 ASCII 控制字符（0x00~0x1F 或 0x7F）
     *
     * @param text 待检查文本
     * @return 若包含控制字符返回 true
     */
    public static boolean containsControlChar(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c <= 0x1F || c == 0x7F) {
                return true;
            }
        }
        return false;
    }

    /**
     * TOTP 动态口令子配置
     */
    @Data
    public static class TotpProperties {

        /**
         * 最小允许验证码位数
         */
        public static final int MIN_DIGITS = 6;

        /**
         * 最大允许验证码位数
         */
        public static final int MAX_DIGITS = 8;

        /**
         * 最小允许时间步长（秒）
         */
        public static final long MIN_PERIOD_SECONDS = 1L;

        /**
         * 最大允许时间步长（秒）
         */
        public static final long MAX_PERIOD_SECONDS = 300L;

        /**
         * 最大允许前后时间漂移步数
         */
        public static final int MAX_ALLOWED_SKEW = 5;

        /**
         * 默认签发方名称（如应用或控制台名称，生成 otpauth URI 时未显式传入 issuer 时回退使用）
         */
        private String issuer;

        /**
         * 默认 HMAC 摘要算法（默认 SHA1，兼容绝大多数手机认证器）
         */
        private TotpAlgorithm algorithm = TotpAlgorithm.SHA1;

        /**
         * 默认动态验证码位数（支持 6 ~ 8 位，默认 6 位）
         */
        private int digits = 6;

        /**
         * 默认时间步长周期（仅允许整秒，范围 1s ~ 300s，默认 30s）
         */
        private Duration period = Duration.ofSeconds(30);

        /**
         * 默认允许的前后时钟漂移步数（范围 0 ~ 5，默认 1 即 ±1 个步长）
         */
        private int allowedSkew = 1;

        /**
         * 校验 TOTP 子配置边界
         */
        public void validate() {
            if (issuer != null) {
                if (issuer.isBlank()) {
                    throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID,
                            "ateng.boot.mfa.totp.issuer 若显式配置则不能为空白字符");
                }
                if (containsControlChar(issuer) || issuer.indexOf(':') >= 0) {
                    throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID,
                            "ateng.boot.mfa.totp.issuer 不允许包含控制字符或冒号 ':'");
                }
            }
            if (algorithm == null) {
                throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID,
                        "ateng.boot.mfa.totp.algorithm 不能为空");
            }
            if (digits < MIN_DIGITS || digits > MAX_DIGITS) {
                throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID,
                        "ateng.boot.mfa.totp.digits 必须在 [" + MIN_DIGITS + ", " + MAX_DIGITS + "] 范围内，实际值: " + digits);
            }
            if (period == null || period.isNegative() || period.isZero()) {
                throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID,
                        "ateng.boot.mfa.totp.period 必须为正数");
            }
            if (period.getNano() != 0) {
                throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID,
                        "ateng.boot.mfa.totp.period 必须为整秒粒度，实际值: " + period);
            }
            long seconds = period.getSeconds();
            if (seconds < MIN_PERIOD_SECONDS || seconds > MAX_PERIOD_SECONDS) {
                throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID,
                        "ateng.boot.mfa.totp.period 秒数必须在 [" + MIN_PERIOD_SECONDS + ", " + MAX_PERIOD_SECONDS
                                + "] 范围内，实际值: " + seconds + "s");
            }
            if (allowedSkew < 0 || allowedSkew > MAX_ALLOWED_SKEW) {
                throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID,
                        "ateng.boot.mfa.totp.allowed-skew 必须在 [0, " + MAX_ALLOWED_SKEW + "] 范围内，实际值: " + allowedSkew);
            }
        }
    }

    /**
     * 一次性恢复码子配置
     */
    @Data
    public static class RecoveryProperties {

        /**
         * 单批默认生成恢复码组数上限
         */
        public static final int MAX_COUNT = 100;

        /**
         * 单条恢复码有效字符最短长度
         */
        public static final int MIN_CODE_LENGTH = 8;

        /**
         * 单条恢复码有效字符最长长度
         */
        public static final int MAX_CODE_LENGTH = 32;

        /**
         * 每批默认生成的恢复码数量（默认 8 个）
         */
        private int count = 8;

        /**
         * 单条恢复码去除分隔符后的有效字符长度（范围 8 ~ 32，默认 10 字符，约 49.1-bit 熵）
         */
        private int codeLength = 10;

        /**
         * 可读分组步长（0 表示不分组，默认 5 即 XXXXX-XXXXX）
         */
        private int groupSize = 5;

        /**
         * 分组分隔符（默认 "-"；不得为空白、控制字符或恢复码字符表内字符）
         */
        private String separator = "-";

        /**
         * PBKDF2-HMAC-SHA256 慢哈希迭代次数（默认 10000 次，平衡抗脱库穷举与防计算 DoS）
         */
        private int pbkdf2Iterations = 10_000;

        /**
         * 校验恢复码子配置边界
         */
        public void validate() {
            if (count < 1 || count > MAX_COUNT) {
                throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID,
                        "ateng.boot.mfa.recovery.count 必须在 [1, " + MAX_COUNT + "] 范围内，实际值: " + count);
            }
            if (codeLength < MIN_CODE_LENGTH || codeLength > MAX_CODE_LENGTH) {
                throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID,
                        "ateng.boot.mfa.recovery.code-length 必须在 [" + MIN_CODE_LENGTH + ", " + MAX_CODE_LENGTH
                                + "] 范围内，实际值: " + codeLength);
            }
            if (groupSize < 0 || groupSize > codeLength) {
                throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID,
                        "ateng.boot.mfa.recovery.group-size 必须在 [0, " + codeLength + "] 范围内，实际值: " + groupSize);
            }
            if (groupSize > 0) {
                if (separator == null || separator.isEmpty() || containsControlChar(separator)) {
                    throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID,
                            "ateng.boot.mfa.recovery.separator 在启用分组时不能为空或包含控制字符");
                }
                String upperSep = separator.toUpperCase(Locale.ROOT);
                for (int i = 0; i < upperSep.length(); i++) {
                    char c = upperSep.charAt(i);
                    if (Character.isWhitespace(c) || RECOVERY_ALPHABET.indexOf(c) >= 0) {
                        throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID,
                                "ateng.boot.mfa.recovery.separator 不允许包含空白符或恢复码字母表字符: " + separator);
                    }
                }
            }
            if (pbkdf2Iterations < PasswordUtil.MIN_ITERATIONS || pbkdf2Iterations > PasswordUtil.MAX_ITERATIONS) {
                throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID,
                        "ateng.boot.mfa.recovery.pbkdf2-iterations 必须在 ["
                                + PasswordUtil.MIN_ITERATIONS + ", " + PasswordUtil.MAX_ITERATIONS
                                + "] 范围内，实际值: " + pbkdf2Iterations);
            }
        }
    }

    /**
     * 同时间步防重放守卫子配置
     */
    @Data
    public static class ReplayProperties {

        /**
         * Redis 防重放键前缀
         */
        private String keyPrefix = "ateng:mfa:replay:";

        /**
         * 在覆盖窗口 (2 * skew + 1) * period 基础上追加的防时钟抖动缓冲时长（默认 5s）
         */
        private Duration extraTtl = Duration.ofSeconds(5);

        /**
         * 单机内存降级模式最大缓存主体条数（超过阈值先清过期再淘汰最早到期条目，默认 50000）
         */
        private int maxLocalEntries = 50_000;

        /**
         * Redis 防重放异常时的故障策略（默认 FAIL_CLOSED 阻断放行，严格防止防重放静默失效）
         */
        private MfaReplayFailurePolicy failurePolicy = MfaReplayFailurePolicy.FAIL_CLOSED;

        /**
         * 校验防重放子配置边界
         */
        public void validate() {
            if (keyPrefix == null || keyPrefix.isBlank() || containsControlChar(keyPrefix)) {
                throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID,
                        "ateng.boot.mfa.replay.key-prefix 不能为空或包含控制字符");
            }
            if (extraTtl == null || extraTtl.isNegative()) {
                throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID,
                        "ateng.boot.mfa.replay.extra-ttl 不能为空且不能为负数");
            }
            if (maxLocalEntries < 1) {
                throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID,
                        "ateng.boot.mfa.replay.max-local-entries 必须大于等于 1，实际值: " + maxLocalEntries);
            }
            if (failurePolicy == null) {
                throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID,
                        "ateng.boot.mfa.replay.failure-policy 不能为空");
            }
        }
    }
}
