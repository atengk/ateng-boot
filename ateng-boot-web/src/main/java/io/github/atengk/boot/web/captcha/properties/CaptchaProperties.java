package io.github.atengk.boot.web.captcha.properties;

import io.github.atengk.boot.web.captcha.enums.CaptchaCharType;
import io.github.atengk.boot.web.captcha.enums.CaptchaRendererType;
import io.github.atengk.boot.web.captcha.enums.CaptchaType;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.NestedConfigurationProperty;
import org.springframework.util.StringUtils;
import org.springframework.validation.Errors;
import org.springframework.validation.Validator;

import java.time.Duration;

/**
 * 图形验证码运行时强类型配置属性
 * 实现 Spring 原生 {@link Validator}，在启动期对前缀、尺寸、长度、过期时长、尝试次数与干扰项上限执行 Fail-Fast 校验
 *
 * @author Ateng
 * @since 2026-11-17
 */
@Data
@ConfigurationProperties(prefix = "ateng.boot.web.captcha")
public class CaptchaProperties implements Validator {

    /**
     * 是否启用图形验证码自动装配（默认 true）
     */
    private boolean enabled = true;

    /**
     * 存储全局 Key 前缀（不得为空白，防误删任意外部 Redis 键）
     */
    private String keyPrefix = "captcha:";

    /**
     * 默认图像渲染引擎类型（默认 SVG 矢量路径，零系统字体依赖）
     */
    private CaptchaRendererType renderer = CaptchaRendererType.SVG;

    /**
     * 默认验证码内容模式（默认 CHAR 随机字符）
     */
    private CaptchaType type = CaptchaType.CHAR;

    /**
     * 随机字符模式字符集策略（默认剔除易混淆字符 0/O/o/1/I/l）
     */
    private CaptchaCharType charType = CaptchaCharType.ALPHANUMERIC_SAFE;

    /**
     * 随机字符模式验证码长度（默认 4 位，范围 1~20）
     */
    private int length = 4;

    /**
     * 算术模式支持的运算符集合（默认 +-*，减法保证非负且乘法限于个位数）
     */
    private String mathOperators = "+-*";

    /**
     * 验证码图像宽度（像素，默认 130，范围 40~1000）
     */
    private int width = 130;

    /**
     * 验证码图像高度（像素，默认 44，范围 20~400）
     */
    private int height = 44;

    /**
     * 验证码有效时长（默认 2 分钟）
     */
    private Duration expire = Duration.ofMinutes(2);

    /**
     * 核验时是否忽略大小写（默认 true）
     */
    private boolean ignoreCase = true;

    /**
     * 是否按当前租户上下文自动隔离验证码 Key 空间（默认 false；开启后跨租户不可交叉核验）
     */
    private boolean tenantIsolated = false;

    /**
     * 单个验证码允许的最大核验尝试次数（默认 1 表示严格一次一密；可按业务体验设为 1~10，耗尽即焚毁）
     */
    private int maxAttempts = 1;

    /**
     * 干扰线数量（默认 4 条，范围 0~50）
     */
    private int noiseLineCount = 4;

    /**
     * 干扰噪点数量（默认 30 个，范围 0~500）
     */
    private int noiseDotCount = 30;

    /**
     * 底层分布式存储异常时是否降级至单机内存存储（默认 false，Fail-Closed 抛出受管异常防集群状态裂脑）
     */
    private boolean failOpen = false;

    /**
     * 单机内存存储兜底配置
     */
    @NestedConfigurationProperty
    private InMemory inMemory = new InMemory();

    @Override
    public boolean supports(Class<?> clazz) {
        return CaptchaProperties.class.isAssignableFrom(clazz);
    }

    @Override
    public void validate(Object target, Errors errors) {
        CaptchaProperties props = (CaptchaProperties) target;
        if (!StringUtils.hasText(props.keyPrefix) || props.keyPrefix.indexOf('\r') >= 0 || props.keyPrefix.indexOf('\n') >= 0) {
            errors.rejectValue("keyPrefix", "invalid.keyPrefix",
                    "ateng.boot.web.captcha.key-prefix 不能为空白且不得包含换行符");
        }
        if (props.length < 1 || props.length > 20) {
            errors.rejectValue("length", "invalid.length",
                    "ateng.boot.web.captcha.length 必须在 [1, 20] 范围内");
        }
        if (props.width < 40 || props.width > 1000) {
            errors.rejectValue("width", "invalid.width",
                    "ateng.boot.web.captcha.width 必须在 [40, 1000] 范围内");
        }
        if (props.height < 20 || props.height > 400) {
            errors.rejectValue("height", "invalid.height",
                    "ateng.boot.web.captcha.height 必须在 [20, 400] 范围内");
        }
        if (props.expire == null || props.expire.isZero() || props.expire.isNegative()) {
            errors.rejectValue("expire", "invalid.expire",
                    "ateng.boot.web.captcha.expire 必须大于 0");
        }
        if (props.maxAttempts < 1 || props.maxAttempts > 10) {
            errors.rejectValue("maxAttempts", "invalid.maxAttempts",
                    "ateng.boot.web.captcha.max-attempts 必须在 [1, 10] 范围内");
        }
        if (props.noiseLineCount < 0 || props.noiseLineCount > 50) {
            errors.rejectValue("noiseLineCount", "invalid.noiseLineCount",
                    "ateng.boot.web.captcha.noise-line-count 必须在 [0, 50] 范围内");
        }
        if (props.noiseDotCount < 0 || props.noiseDotCount > 500) {
            errors.rejectValue("noiseDotCount", "invalid.noiseDotCount",
                    "ateng.boot.web.captcha.noise-dot-count 必须在 [0, 500] 范围内");
        }
        if (!hasSupportedMathOperator(props.mathOperators)) {
            errors.rejectValue("mathOperators", "invalid.mathOperators",
                    "ateng.boot.web.captcha.math-operators 至少需包含 '+', '-', '*' 之一");
        }
        if (props.inMemory != null) {
            if (props.inMemory.getMaxCapacity() < 1) {
                errors.rejectValue("inMemory.maxCapacity", "invalid.inMemory.maxCapacity",
                        "ateng.boot.web.captcha.in-memory.max-capacity 必须 >= 1");
            }
            Duration interval = props.inMemory.getCleanInterval();
            if (interval == null || interval.isZero() || interval.isNegative()) {
                errors.rejectValue("inMemory.cleanInterval", "invalid.inMemory.cleanInterval",
                        "ateng.boot.web.captcha.in-memory.clean-interval 必须大于 0");
            }
        }
    }

    private static boolean hasSupportedMathOperator(String ops) {
        if (ops == null) {
            return false;
        }
        for (int i = 0; i < ops.length(); i++) {
            char c = ops.charAt(i);
            if (c == '+' || c == '-' || c == '*') {
                return true;
            }
        }
        return false;
    }

    /**
     * 单机内存存储配置参数
     */
    @Data
    public static class InMemory {

        /**
         * 内存最大容量软上限（超过后触发过期扫描与最旧条目淘汰，默认 100,000）
         */
        private int maxCapacity = 100_000;

        /**
         * 后台惰性清理触发周期（默认 60 秒）
         */
        private Duration cleanInterval = Duration.ofSeconds(60);
    }
}
