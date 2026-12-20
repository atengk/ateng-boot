package io.github.atengk.boot.mfa.core;

import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.Base32Util;
import io.github.atengk.boot.mfa.enums.MfaVerifyFailureReason;
import io.github.atengk.boot.mfa.enums.TotpAlgorithm;
import io.github.atengk.boot.mfa.exception.MfaResultCode;
import io.github.atengk.boot.mfa.model.TotpOptions;
import io.github.atengk.boot.mfa.model.TotpVerifyResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link TotpEngine} RFC 6238 Appendix B 标准测试向量与边界安全测试
 *
 * @author Ateng
 * @since 2026-12-09
 */
class TotpEngineTest {

    private static final String SEED_SHA1 = "12345678901234567890";
    private static final String SEED_SHA256 = "12345678901234567890123456789012";
    private static final String SEED_SHA512 =
            "1234567890123456789012345678901234567890123456789012345678901234";

    @ParameterizedTest
    @CsvSource({
            "59, SHA1, 94287082",
            "59, SHA256, 46119246",
            "59, SHA512, 90693936",
            "1111111109, SHA1, 07081804",
            "1111111109, SHA256, 68084774",
            "1111111109, SHA512, 25091201",
            "1111111111, SHA1, 14050471",
            "1111111111, SHA256, 67062674",
            "1111111111, SHA512, 99943326",
            "1234567890, SHA1, 89005924",
            "1234567890, SHA256, 91819424",
            "1234567890, SHA512, 93441116",
            "2000000000, SHA1, 69279037",
            "2000000000, SHA256, 90698825",
            "2000000000, SHA512, 38618901",
            "20000000000, SHA1, 65353130",
            "20000000000, SHA256, 77737706",
            "20000000000, SHA512, 47863826"
    })
    void shouldMatchAll18Rfc6238AppendixBVectors(long epochSeconds, TotpAlgorithm algorithm, String expectedOtp) {
        String rawSeed = switch (algorithm) {
            case SHA1 -> SEED_SHA1;
            case SHA256 -> SEED_SHA256;
            case SHA512 -> SEED_SHA512;
        };
        String base32Secret = Base32Util.encodeWithoutPadding(rawSeed.getBytes(StandardCharsets.US_ASCII));
        TotpOptions options = TotpOptions.builder()
                .algorithm(algorithm)
                .digits(8)
                .period(Duration.ofSeconds(30))
                .allowedSkew(0)
                .build();

        String generated = TotpEngine.generateCode(base32Secret, Instant.ofEpochSecond(epochSeconds), options);
        assertThat(generated).isEqualTo(expectedOtp);

        TotpVerifyResult verified = TotpEngine.verifyStateless(
                base32Secret, expectedOtp, Instant.ofEpochSecond(epochSeconds), options);
        assertThat(verified.valid()).isTrue();
        assertThat(verified.failureReason()).isEqualTo(MfaVerifyFailureReason.NONE);
        assertThat(verified.stepDrift()).isZero();
        assertThat(verified.matchedStep()).isEqualTo(epochSeconds / 30L);
    }

    @Test
    void shouldHandleDigitsAndTimeDriftWindowBoundaries() {
        String secret = TotpEngine.generateSecret(TotpAlgorithm.SHA1.getRecommendedSecretBytes());
        Instant baseTime = Instant.ofEpochSecond(1_700_000_010L);

        for (int digits : new int[]{6, 7, 8}) {
            TotpOptions options = TotpOptions.builder()
                    .algorithm(TotpAlgorithm.SHA1)
                    .digits(digits)
                    .period(Duration.ofSeconds(30))
                    .allowedSkew(1)
                    .build();

            String prevCode = TotpEngine.generateCode(secret, baseTime.minusSeconds(30), options);
            String curCode = TotpEngine.generateCode(secret, baseTime, options);
            String nextCode = TotpEngine.generateCode(secret, baseTime.plusSeconds(30), options);
            String tooOldCode = TotpEngine.generateCode(secret, baseTime.minusSeconds(60), options);
            String tooNewCode = TotpEngine.generateCode(secret, baseTime.plusSeconds(60), options);

            assertThat(prevCode).hasSize(digits);
            assertThat(curCode).hasSize(digits);
            assertThat(nextCode).hasSize(digits);

            TotpVerifyResult prevRes = TotpEngine.verifyStateless(secret, prevCode, baseTime, options);
            assertThat(prevRes.valid()).isTrue();
            assertThat(prevRes.stepDrift()).isEqualTo(-1);

            TotpVerifyResult curRes = TotpEngine.verifyStateless(secret, curCode, baseTime, options);
            assertThat(curRes.valid()).isTrue();
            assertThat(curRes.stepDrift()).isZero();

            TotpVerifyResult nextRes = TotpEngine.verifyStateless(secret, nextCode, baseTime, options);
            assertThat(nextRes.valid()).isTrue();
            assertThat(nextRes.stepDrift()).isEqualTo(1);

            TotpVerifyResult oldRes = TotpEngine.verifyStateless(secret, tooOldCode, baseTime, options);
            assertThat(oldRes.valid()).isFalse();
            assertThat(oldRes.failureReason()).isEqualTo(MfaVerifyFailureReason.MISMATCH);

            TotpVerifyResult newRes = TotpEngine.verifyStateless(secret, tooNewCode, baseTime, options);
            assertThat(newRes.valid()).isFalse();
            assertThat(newRes.failureReason()).isEqualTo(MfaVerifyFailureReason.MISMATCH);
        }
    }

    @Test
    void shouldClampLowerBoundAtEpochZeroWithoutNegativeStep() {
        String secret = Base32Util.encodeWithoutPadding(SEED_SHA1.getBytes(StandardCharsets.US_ASCII));
        TotpOptions options = TotpOptions.builder()
                .algorithm(TotpAlgorithm.SHA1)
                .digits(6)
                .period(Duration.ofSeconds(30))
                .allowedSkew(2)
                .build();

        Instant epochZero = Instant.ofEpochSecond(0);
        String stepZeroCode = TotpEngine.generateCode(secret, epochZero, options);
        String stepOneCode = TotpEngine.generateCode(secret, Instant.ofEpochSecond(30), options);

        TotpVerifyResult resZero = TotpEngine.verifyStateless(secret, stepZeroCode, Instant.ofEpochSecond(15), options);
        assertThat(resZero.valid()).isTrue();
        assertThat(resZero.matchedStep()).isZero();
        assertThat(resZero.stepDrift()).isZero();

        TotpVerifyResult resStepOne = TotpEngine.verifyStateless(secret, stepOneCode, epochZero, options);
        assertThat(resStepOne.valid()).isTrue();
        assertThat(resStepOne.matchedStep()).isEqualTo(1L);
        assertThat(resStepOne.stepDrift()).isEqualTo(1);
    }

    @Test
    void shouldSanitizeAsciiSpacesAndRejectMalformedFormats() {
        String secret = TotpEngine.generateSecret(20);
        TotpOptions options = TotpOptions.builder()
                .algorithm(TotpAlgorithm.SHA1)
                .digits(6)
                .period(Duration.ofSeconds(30))
                .allowedSkew(1)
                .build();
        Instant now = Instant.ofEpochSecond(1_700_000_000L);
        String code = TotpEngine.generateCode(secret, now, options);
        String spaced = " " + code.substring(0, 3) + " " + code.substring(3) + "  ";

        TotpVerifyResult spacedResult = TotpEngine.verifyStateless(secret, spaced, now, options);
        assertThat(spacedResult.valid()).isTrue();

        String[] badInputs = {
                null,
                "",
                "      ",
                "123-456",
                "12345",
                "1234567",
                "12345a",
                "12345\n",
                "\u0661\u0662\u0663\u0664\u0665\u0666"
        };
        for (String bad : badInputs) {
            TotpVerifyResult res = TotpEngine.verifyStateless(secret, bad, now, options);
            assertThat(res.valid()).isFalse();
            assertThat(res.failureReason()).isEqualTo(MfaVerifyFailureReason.INVALID_FORMAT);
        }
    }

    @Test
    void shouldEnforceSecretEntropyAndBase32Validation() {
        String s1 = TotpEngine.generateSecret(TotpAlgorithm.SHA1.getRecommendedSecretBytes());
        String s256 = TotpEngine.generateSecret(TotpAlgorithm.SHA256.getRecommendedSecretBytes());
        String s512 = TotpEngine.generateSecret(TotpAlgorithm.SHA512.getRecommendedSecretBytes());
        assertThat(s1).doesNotContain("=");
        assertThat(Base32Util.decode(s1)).hasSize(20);
        assertThat(Base32Util.decode(s256)).hasSize(32);
        assertThat(Base32Util.decode(s512)).hasSize(64);

        assertThatThrownBy(() -> TotpEngine.generateSecret(15))
                .isInstanceOf(BusinessException.class)
                .extracting("resultCode")
                .isEqualTo(MfaResultCode.TOTP_SECRET_INVALID);

        assertThatThrownBy(() -> TotpEngine.generateSecret(129))
                .isInstanceOf(BusinessException.class)
                .extracting("resultCode")
                .isEqualTo(MfaResultCode.TOTP_SECRET_INVALID);

        assertThatThrownBy(() -> TotpEngine.decodeSecret("INVALID*BASE32!"))
                .isInstanceOf(BusinessException.class)
                .extracting("resultCode")
                .isEqualTo(MfaResultCode.TOTP_SECRET_INVALID);

        assertThatThrownBy(() -> TotpEngine.decodeSecret("   "))
                .isInstanceOf(BusinessException.class)
                .extracting("resultCode")
                .isEqualTo(MfaResultCode.TOTP_SECRET_INVALID);
    }
}
