package io.github.atengk.boot.web.properties;

import io.github.atengk.boot.web.captcha.properties.CaptchaProperties;
import io.github.atengk.boot.web.idempotent.properties.IdempotentProperties;
import io.github.atengk.boot.web.ip.properties.IpAccessControlProperties;
import io.github.atengk.boot.web.ratelimit.properties.RateLimiterProperties;
import io.github.atengk.boot.web.version.properties.ApiVersionProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.Errors;
import org.springframework.validation.Validator;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Web 模块 7 大 {@code @ConfigurationProperties} 原生 Spring {@link Validator} 启动期校验单元测试
 * 覆盖所有合法默认值零错误放行、非法配置精准拒绝与 Spring Boot 绑定阶段 Fail-Fast 阻断
 *
 * @author Ateng
 * @since 2026-12-25
 */
@DisplayName("Web 全量 Properties 启动期 Fail-Fast 校验测试")
class WebPropertiesValidationTest {

    @Configuration
    @EnableConfigurationProperties({
            WebProperties.class,
            ApiVersionProperties.class,
            CaptchaProperties.class,
            EnumDictionaryProperties.class,
            IdempotentProperties.class,
            IpAccessControlProperties.class,
            RateLimiterProperties.class
    })
    static class AllPropertiesConfig {
    }

    @Test
    @DisplayName("所有 7 个 Properties 类默认配置均应零错误通过校验")
    void shouldPassValidationForAllDefaults() {
        assertValid(new WebProperties());
        assertValid(new ApiVersionProperties());
        assertValid(new CaptchaProperties());
        assertValid(new EnumDictionaryProperties());
        assertValid(new IdempotentProperties());
        assertValid(new IpAccessControlProperties());
        assertValid(new RateLimiterProperties());
    }

    @Test
    @DisplayName("WebProperties 应阻断 CORS 凭证通配、CRLF 注入、越界 BodySize 与负 Duration")
    void shouldRejectInvalidWebProperties() {
        WebProperties props = new WebProperties();
        props.getTrace().setMaxLength(0);
        props.getTrace().setHeader("X-Trace\r\nEvil: 1");
        props.getCors().setEnabled(true);
        props.getCors().setAllowCredentials(true);
        props.getCors().setAllowedOrigins(List.of("*"));
        props.getCors().setMaxAge(Duration.ofSeconds(-1));
        props.getSign().setExpire(Duration.ZERO);
        props.getSign().setFutureSkew(Duration.ofSeconds(-5));
        props.getSign().setMaxBodySize(DataSize.ofMegabytes(256));
        props.getSign().setHeaderSignature("X-Sign\nBad");
        props.getBodyCache().setMaxBodySize(DataSize.ofBytes(0));
        props.getPayloadLog().setMaxPayloadSize(DataSize.ofBytes(-1));
        props.getOperateLog().setMaxParamLength(-10);
        props.getLog().setMaxResultLength(-1);
        props.getShutdown().setDrainTimeout(Duration.ofSeconds(-1));
        props.getSlowRequest().setThreshold(Duration.ofMillis(-10));
        props.getSecurityHeaders().setContentSecurityPolicy("default-src 'self'\r\nX-Injected: 1");
        props.getCrypto().setHeaderEncryptKey("X-Key\0Bad");

        Errors errors = validate(props);
        assertThat(errors.hasFieldErrors("trace.maxLength")).isTrue();
        assertThat(errors.hasFieldErrors("trace.header")).isTrue();
        assertThat(errors.hasFieldErrors("cors.allowedOrigins")).isTrue();
        assertThat(errors.hasFieldErrors("cors.maxAge")).isTrue();
        assertThat(errors.hasFieldErrors("sign.expire")).isTrue();
        assertThat(errors.hasFieldErrors("sign.futureSkew")).isTrue();
        assertThat(errors.hasFieldErrors("sign.maxBodySize")).isTrue();
        assertThat(errors.hasFieldErrors("sign.headerSignature")).isTrue();
        assertThat(errors.hasFieldErrors("bodyCache.maxBodySize")).isTrue();
        assertThat(errors.hasFieldErrors("payloadLog.maxPayloadSize")).isTrue();
        assertThat(errors.hasFieldErrors("operateLog.maxParamLength")).isTrue();
        assertThat(errors.hasFieldErrors("log.maxResultLength")).isTrue();
        assertThat(errors.hasFieldErrors("shutdown.drainTimeout")).isTrue();
        assertThat(errors.hasFieldErrors("slowRequest.threshold")).isTrue();
        assertThat(errors.hasFieldErrors("securityHeaders.contentSecurityPolicy")).isTrue();
        assertThat(errors.hasFieldErrors("crypto.headerEncryptKey")).isTrue();

        // CORS allow-credentials=true 同时拒绝 "null" 来源
        WebProperties nullOriginProps = new WebProperties();
        nullOriginProps.getCors().setEnabled(true);
        nullOriginProps.getCors().setAllowCredentials(true);
        nullOriginProps.getCors().setAllowedOrigins(List.of("null"));
        assertThat(validate(nullOriginProps).hasFieldErrors("cors.allowedOrigins")).isTrue();

        // CORS allowedCustomSchemes 合法桌面/扩展协议与冗余 http/https 应零错误放行
        WebProperties validCustomSchemeProps = new WebProperties();
        validCustomSchemeProps.getCors().setEnabled(true);
        validCustomSchemeProps.getCors().setAllowedCustomSchemes(
                List.of("tauri", "Capacitor", "chrome-extension", "my.app+v2", "http", "https"));
        assertValid(validCustomSchemeProps);

        // CORS allowedCustomSchemes 阻断永久危险黑名单、非法 RFC 3986 语法及空白项
        for (String badScheme : List.of(
                "javascript", "FILE", "data", "blob", "vbscript", "about", "mailto",
                "ftp", "ws", "wss", "jndi", "ldap", "tauri://", "tauri:", "*", "1abc", "bad scheme", "   ")) {
            WebProperties badSchemeProps = new WebProperties();
            badSchemeProps.getCors().setEnabled(true);
            badSchemeProps.getCors().setAllowedCustomSchemes(List.of(badScheme));
            assertThat(validate(badSchemeProps).hasFieldErrors("cors.allowedCustomSchemes"))
                    .as("期望拒绝非法或黑名单协议: %s", badScheme)
                    .isTrue();
        }
    }

    @Test
    @DisplayName("ApiVersionProperties 应阻断非法默认版本号、空匹配模式与 CRLF 请求头")
    void shouldRejectInvalidApiVersionProperties() {
        ApiVersionProperties props = new ApiVersionProperties();
        props.setDefaultVersion("v1..bad");
        props.setMatchMode(null);
        props.setHeader("X-API-Version\r\nBad");

        Errors errors = validate(props);
        assertThat(errors.hasFieldErrors("defaultVersion")).isTrue();
        assertThat(errors.hasFieldErrors("matchMode")).isTrue();
        assertThat(errors.hasFieldErrors("header")).isTrue();
    }

    @Test
    @DisplayName("CaptchaProperties 应阻断空白前缀、越界尺寸/长度/重试/干扰项与非法算术运算符")
    void shouldRejectInvalidCaptchaProperties() {
        CaptchaProperties props = new CaptchaProperties();
        props.setKeyPrefix("   ");
        props.setLength(25);
        props.setWidth(20);
        props.setHeight(500);
        props.setExpire(Duration.ZERO);
        props.setMaxAttempts(11);
        props.setNoiseLineCount(60);
        props.setNoiseDotCount(600);
        props.setMathOperators("/");
        props.getInMemory().setMaxCapacity(0);
        props.getInMemory().setCleanInterval(Duration.ofSeconds(-1));

        Errors errors = validate(props);
        assertThat(errors.hasFieldErrors("keyPrefix")).isTrue();
        assertThat(errors.hasFieldErrors("length")).isTrue();
        assertThat(errors.hasFieldErrors("width")).isTrue();
        assertThat(errors.hasFieldErrors("height")).isTrue();
        assertThat(errors.hasFieldErrors("expire")).isTrue();
        assertThat(errors.hasFieldErrors("maxAttempts")).isTrue();
        assertThat(errors.hasFieldErrors("noiseLineCount")).isTrue();
        assertThat(errors.hasFieldErrors("noiseDotCount")).isTrue();
        assertThat(errors.hasFieldErrors("mathOperators")).isTrue();
        assertThat(errors.hasFieldErrors("inMemory.maxCapacity")).isTrue();
        assertThat(errors.hasFieldErrors("inMemory.cleanInterval")).isTrue();
    }

    @Test
    @DisplayName("EnumDictionaryProperties 应阻断非斜杠前缀、非法批量上限、空命名策略与 CRLF Cache-Control")
    void shouldRejectInvalidEnumDictionaryProperties() {
        EnumDictionaryProperties props = new EnumDictionaryProperties();
        props.setPathPrefix("api/enums");
        props.setMaxBatchSize(0);
        props.setNamingStrategy(null);
        props.setCacheControl("public\r\nSet-Cookie: a=1");

        Errors errors = validate(props);
        assertThat(errors.hasFieldErrors("pathPrefix")).isTrue();
        assertThat(errors.hasFieldErrors("maxBatchSize")).isTrue();
        assertThat(errors.hasFieldErrors("namingStrategy")).isTrue();
        assertThat(errors.hasFieldErrors("cacheControl")).isTrue();
    }

    @Test
    @DisplayName("IpAccessControlProperties 应阻断非法 IP/CIDR 规则与空白规则")
    void shouldRejectInvalidIpAccessControlProperties() {
        IpAccessControlProperties props = new IpAccessControlProperties();
        props.setMode(null);
        props.setRules(List.of("192.168.1.0/33", "   "));
        props.setTrustedProxies(List.of("evil.attacker.com"));
        props.getFilter().setRules(List.of("999.999.999.999/24"));

        Errors errors = validate(props);
        assertThat(errors.hasFieldErrors("mode")).isTrue();
        assertThat(errors.hasFieldErrors("rules")).isTrue();
        assertThat(errors.hasFieldErrors("trustedProxies")).isTrue();
        assertThat(errors.hasFieldErrors("filter.rules")).isTrue();

        assertThat(IpAccessControlProperties.isValidIpOrCidr("10.0.0.0/8")).isTrue();
        assertThat(IpAccessControlProperties.isValidIpOrCidr("2001:db8::/32")).isTrue();
        assertThat(IpAccessControlProperties.isValidIpOrCidr("10.0.0.1/33")).isFalse();
        assertThat(IpAccessControlProperties.isValidIpOrCidr("example.com")).isFalse();
    }

    @Test
    @DisplayName("IdempotentProperties 与 RateLimiterProperties 应阻断 CRLF 前缀、非法文件指纹上限与非法内存参数")
    void shouldRejectInvalidTrafficProperties() {
        IdempotentProperties idem = new IdempotentProperties();
        idem.setKeyPrefix("idem\r\n");
        idem.setMaxMultipartFingerprintSize(DataSize.ofBytes(-1));
        idem.getInMemory().setMaxCapacity(0);
        idem.getInMemory().setCleanInterval(Duration.ZERO);
        Errors idemErrors = validate(idem);
        assertThat(idemErrors.hasFieldErrors("keyPrefix")).isTrue();
        assertThat(idemErrors.hasFieldErrors("maxMultipartFingerprintSize")).isTrue();
        assertThat(idemErrors.hasFieldErrors("inMemory.maxCapacity")).isTrue();
        assertThat(idemErrors.hasFieldErrors("inMemory.cleanInterval")).isTrue();

        // null 与 0B 边界：null 拒绝，0B 表示禁用流式内容摘要应放行
        IdempotentProperties nullLimit = new IdempotentProperties();
        nullLimit.setMaxMultipartFingerprintSize(null);
        assertThat(validate(nullLimit).hasFieldErrors("maxMultipartFingerprintSize")).isTrue();

        IdempotentProperties zeroLimit = new IdempotentProperties();
        zeroLimit.setMaxMultipartFingerprintSize(DataSize.ofBytes(0));
        assertValid(zeroLimit);

        RateLimiterProperties rl = new RateLimiterProperties();
        rl.setKeyPrefix("rl\n");
        rl.getInMemory().setMaxCapacity(-5);
        rl.getInMemory().setCleanInterval(Duration.ofSeconds(-2));
        Errors rlErrors = validate(rl);
        assertThat(rlErrors.hasFieldErrors("keyPrefix")).isTrue();
        assertThat(rlErrors.hasFieldErrors("inMemory.maxCapacity")).isTrue();
        assertThat(rlErrors.hasFieldErrors("inMemory.cleanInterval")).isTrue();
    }

    @Test
    @DisplayName("Spring Boot 上下文绑定非法配置时应在启动期立即 Fail-Fast 失败")
    void shouldFailFastDuringSpringContextBinding() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AllPropertiesConfig.class))
                .withPropertyValues(
                        "ateng.boot.web.cors.enabled=true",
                        "ateng.boot.web.cors.allow-credentials=true",
                        "ateng.boot.web.cors.allowed-origins[0]=*"
                )
                .run(context -> assertThat(context).hasFailed());

        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AllPropertiesConfig.class))
                .withPropertyValues("ateng.boot.web.ip-access-control.rules[0]=invalid-cidr/99")
                .run(context -> assertThat(context).hasFailed());

        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AllPropertiesConfig.class))
                .withPropertyValues("ateng.boot.web.captcha.max-attempts=99")
                .run(context -> assertThat(context).hasFailed());

        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AllPropertiesConfig.class))
                .withPropertyValues("ateng.boot.web.idempotent.max-multipart-fingerprint-size=-1B")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    @DisplayName("WebProperties 应校验 trustedProxies、shutdown.allowedIps 与 sign.apps.*.allowedIps 的非法 CIDR")
    void shouldRejectInvalidCidrInWebProperties() {
        WebProperties props = new WebProperties();
        props.setTrustedProxies(List.of("10.0.0.1/33"));
        props.getShutdown().setAllowedIps(List.of("not-an-ip"));
        WebProperties.SignAppProperties app = new WebProperties.SignAppProperties();
        app.setAllowedIps(List.of("2001:db8::/129"));
        props.getSign().getApps().put("partner-a", app);

        Errors errors = validate(props);
        assertThat(errors.hasFieldErrors("trustedProxies")).isTrue();
        assertThat(errors.hasFieldErrors("shutdown.allowedIps")).isTrue();
        assertThat(errors.hasFieldErrors("sign.apps")).isTrue();
    }

    private static void assertValid(Validator validator) {
        Errors errors = validate(validator);
        assertThat(errors.hasErrors())
                .as("默认配置应无校验错误: " + validator.getClass().getSimpleName() + " -> " + errors.getAllErrors())
                .isFalse();
    }

    private static Errors validate(Validator target) {
        assertThat(target.supports(target.getClass())).isTrue();
        BeanPropertyBindingResult errors = new BeanPropertyBindingResult(target, target.getClass().getSimpleName());
        target.validate(target, errors);
        return errors;
    }
}
