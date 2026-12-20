package io.github.atengk.boot.mfa.core;

import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.mfa.enums.TotpAlgorithm;
import io.github.atengk.boot.mfa.exception.MfaResultCode;
import io.github.atengk.boot.mfa.model.TotpEnrollment;
import io.github.atengk.boot.mfa.model.TotpOptions;
import io.github.atengk.boot.mfa.model.TotpUri;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link OtpAuthUriCodec} RFC 3986 双向编解码、注入拦截与防泄漏测试
 *
 * @author Ateng
 * @since 2026-12-09
 */
class OtpAuthUriCodecTest {

    @Test
    void shouldBuildAndParseUriRoundTripWithStrictRfc3986Encoding() {
        String secret = TotpEngine.generateSecret(32);
        TotpOptions options = TotpOptions.builder()
                .algorithm(TotpAlgorithm.SHA256)
                .digits(8)
                .period(Duration.ofSeconds(45))
                .allowedSkew(1)
                .build();

        String issuer = "Ateng Cloud 控制台 & Demo";
        String account = "ops+admin@ateng.dev?tag=1#2";
        String uri = OtpAuthUriCodec.buildTotpUri(issuer, account, secret.toLowerCase(), options);

        assertThat(uri)
                .startsWith("otpauth://totp/")
                .contains("%20")
                .doesNotContain("+");
        assertThat(uri).contains("secret=" + secret);
        assertThat(uri).contains("&algorithm=SHA256&digits=8&period=45");

        TotpUri parsed = OtpAuthUriCodec.parseTotpUri(uri);
        assertThat(parsed.issuer()).isEqualTo(issuer);
        assertThat(parsed.account()).isEqualTo(account);
        assertThat(parsed.secret()).isEqualTo(secret);
        assertThat(parsed.algorithm()).isEqualTo(TotpAlgorithm.SHA256);
        assertThat(parsed.digits()).isEqualTo(8);
        assertThat(parsed.period()).isEqualTo(Duration.ofSeconds(45));
        assertThat(parsed.toString()).doesNotContain(secret);
    }

    @Test
    void shouldMaskSecretsInToString() {
        String secret = TotpEngine.generateSecret(20);
        TotpOptions options = TotpOptions.builder()
                .algorithm(TotpAlgorithm.SHA1)
                .digits(6)
                .period(Duration.ofSeconds(30))
                .allowedSkew(1)
                .build();
        String uri = OtpAuthUriCodec.buildTotpUri("Ateng", "alice@ateng.dev", secret, options);
        TotpEnrollment enrollment = new TotpEnrollment(
                secret, uri, "Ateng", "alice@ateng.dev", TotpAlgorithm.SHA1, 6, Duration.ofSeconds(30));

        assertThat(enrollment.toString()).doesNotContain(secret);
        assertThat(enrollment.toString()).contains("****" + secret.substring(secret.length() - 4));
    }

    @Test
    void shouldRejectControlCharactersColonAndMalformedInputs() {
        String secret = TotpEngine.generateSecret(20);
        TotpOptions options = TotpOptions.builder()
                .algorithm(TotpAlgorithm.SHA1)
                .digits(6)
                .period(Duration.ofSeconds(30))
                .allowedSkew(1)
                .build();

        assertThatThrownBy(() -> OtpAuthUriCodec.buildTotpUri("Ateng:Prod", "alice", secret, options))
                .isInstanceOf(BusinessException.class)
                .extracting("resultCode")
                .isEqualTo(MfaResultCode.OTPAUTH_URI_INVALID);

        for (String dangerous : new String[]{"Ateng\r\n", "Ateng\n", "Ateng\0", "Ateng\t"}) {
            assertThatThrownBy(() -> OtpAuthUriCodec.buildTotpUri(dangerous, "alice", secret, options))
                    .isInstanceOf(BusinessException.class)
                    .extracting("resultCode")
                    .isEqualTo(MfaResultCode.OTPAUTH_URI_INVALID);

            assertThatThrownBy(() -> OtpAuthUriCodec.buildTotpUri("Ateng", dangerous, secret, options))
                    .isInstanceOf(BusinessException.class)
                    .extracting("resultCode")
                    .isEqualTo(MfaResultCode.OTPAUTH_URI_INVALID);
        }

        String[] badUris = {
                null,
                "   ",
                "otpauth://hotp/Ateng:alice?secret=" + secret,
                "otpauth://totp/Ateng:alice?secret=" + secret + "#frag",
                "otpauth://totp/Ateng:alice?secret=" + secret + "&issuer=Other",
                "otpauth://totp/Ateng:al%ZZice?secret=" + secret,
                "otpauth://totp/Ateng:alice?secret=BAD*SECRET",
                "otpauth://totp/Ateng:alice?secret=" + secret + "&digits=9",
                "otpauth://totp/Ateng:alice?secret=" + secret + "&period=999",
                "otpauth://totp/Ateng:alice?secret=" + secret + "&algorithm=MD5",
                "otpauth://totp/Ateng:alice?secret=" + secret + "&secret=" + secret
        };
        for (String badUri : badUris) {
            assertThatThrownBy(() -> OtpAuthUriCodec.parseTotpUri(badUri))
                    .isInstanceOf(BusinessException.class)
                    .extracting("resultCode")
                    .isEqualTo(MfaResultCode.OTPAUTH_URI_INVALID);
        }
    }
}
