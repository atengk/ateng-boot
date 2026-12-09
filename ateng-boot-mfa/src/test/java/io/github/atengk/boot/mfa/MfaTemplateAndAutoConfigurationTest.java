package io.github.atengk.boot.mfa;

import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.mfa.autoconfigure.AtengMfaAutoConfiguration;
import io.github.atengk.boot.mfa.enums.MfaVerifyFailureReason;
import io.github.atengk.boot.mfa.enums.TotpAlgorithm;
import io.github.atengk.boot.mfa.event.MfaTotpVerifiedEvent;
import io.github.atengk.boot.mfa.exception.MfaResultCode;
import io.github.atengk.boot.mfa.model.TotpEnrollment;
import io.github.atengk.boot.mfa.model.TotpOptions;
import io.github.atengk.boot.mfa.model.TotpUri;
import io.github.atengk.boot.mfa.model.TotpVerifyResult;
import io.github.atengk.boot.mfa.properties.MfaProperties;
import io.github.atengk.boot.mfa.replay.InMemoryMfaReplayGuard;
import io.github.atengk.boot.mfa.replay.MfaReplayGuard;
import io.github.atengk.boot.mfa.replay.RedisMfaReplayGuard;
import io.github.atengk.boot.mfa.template.MfaTemplate;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link MfaTemplate} 全链路串联与 {@link AtengMfaAutoConfiguration} 条件装配测试
 *
 * @author Ateng
 * @since 2026-12-09
 */
class MfaTemplateAndAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AtengMfaAutoConfiguration.class));

    @Test
    void shouldCompleteEndToEndEnrollmentVerifyReplayClearAndEventPublishing() {
        List<MfaTotpVerifiedEvent> events = new ArrayList<>();
        Clock fixedClock = Clock.fixed(Instant.ofEpochSecond(1_700_000_000L), ZoneOffset.UTC);
        MfaProperties properties = new MfaProperties();
        properties.getTotp().setIssuer("AtengTest");
        InMemoryMfaReplayGuard guard = new InMemoryMfaReplayGuard(1000, fixedClock);
        MfaTemplate template = new MfaTemplate(properties, guard, fixedClock, event -> {
            if (event instanceof MfaTotpVerifiedEvent verified) {
                events.add(verified);
            }
        });

        TotpEnrollment enrollment = template.createTotpEnrollment(null, "alice@ateng.dev");
        assertThat(enrollment.issuer()).isEqualTo("AtengTest");
        TotpUri parsed = template.parseTotpUri(enrollment.otpAuthUri());
        assertThat(parsed.secret()).isEqualTo(enrollment.secret());

        String code = template.generateTotpCode(enrollment.secret());
        TotpVerifyResult first = template.verifyTotp("user:alice", enrollment.secret(), code);
        assertThat(first.valid()).isTrue();
        assertThat(first.failureReason()).isEqualTo(MfaVerifyFailureReason.NONE);

        TotpVerifyResult replayed = template.verifyTotp("user:alice", enrollment.secret(), code);
        assertThat(replayed.valid()).isFalse();
        assertThat(replayed.failureReason()).isEqualTo(MfaVerifyFailureReason.REPLAYED);

        assertThatThrownBy(() -> template.verifyTotpOrThrow("user:alice", enrollment.secret(), code))
                .isInstanceOf(BusinessException.class)
                .extracting("resultCode")
                .isEqualTo(MfaResultCode.TOTP_CODE_REPLAYED);

        assertThat(template.verifyTotpStateless(enrollment.secret(), code).valid()).isTrue();

        template.clearReplayState("user:alice");
        assertThat(template.getLastAcceptedStep("user:alice")).isNull();
        assertThat(template.verifyTotpOrThrow("user:alice", enrollment.secret(), code).valid()).isTrue();

        assertThatThrownBy(() -> template.verifyTotpOrThrow("user:alice", enrollment.secret(), "12-34"))
                .isInstanceOf(BusinessException.class)
                .extracting("resultCode")
                .isEqualTo(MfaResultCode.TOTP_CODE_FORMAT_INVALID);

        assertThatThrownBy(() -> template.verifyTotpOrThrow("user:alice", enrollment.secret(), "000000"))
                .isInstanceOf(BusinessException.class)
                .extracting("resultCode")
                .isEqualTo(MfaResultCode.TOTP_CODE_INVALID);

        TotpOptions customOptions = TotpOptions.builder()
                .algorithm(TotpAlgorithm.SHA256)
                .digits(8)
                .period(Duration.ofSeconds(60))
                .allowedSkew(2)
                .build();
        String sha256Secret = template.generateSecret(TotpAlgorithm.SHA256);
        String sha256Code = template.generateTotpCode(sha256Secret, fixedClock.instant(), customOptions);
        assertThat(sha256Code).hasSize(8);
        assertThat(template.verifyTotp("user:alice:sha256", sha256Secret, sha256Code,
                fixedClock.instant(), customOptions).valid()).isTrue();

        assertThat(events).hasSize(7);
        assertThat(events).allSatisfy(event -> {
            assertThat(event.getSubjectKey()).isNotBlank();
            assertThat(event.getOccurredAt()).isNotNull();
        });
    }

    @Test
    void shouldAutoConfigureInMemoryGuardByDefaultAndWorkWithoutRedisOnClasspath() {
        contextRunner
                .withClassLoader(new FilteredClassLoader(StringRedisTemplate.class))
                .withPropertyValues("ateng.boot.mfa.totp.issuer=AtengApp")
                .run(context -> {
                    assertThat(context).hasSingleBean(MfaTemplate.class);
                    assertThat(context).hasSingleBean(MfaReplayGuard.class);
                    assertThat(context.getBean(MfaReplayGuard.class)).isInstanceOf(InMemoryMfaReplayGuard.class);
                });
    }

    @Test
    void shouldAutoConfigureRedisGuardWhenStringRedisTemplatePresent() {
        contextRunner
                .withBean(StringRedisTemplate.class, () -> Mockito.mock(StringRedisTemplate.class))
                .run(context -> {
                    assertThat(context).hasSingleBean(MfaTemplate.class);
                    assertThat(context).hasSingleBean(MfaReplayGuard.class);
                    assertThat(context.getBean(MfaReplayGuard.class)).isInstanceOf(RedisMfaReplayGuard.class);
                });
    }

    @Test
    void shouldBackOffWhenDisabledOrCustomReplayGuardProvided() {
        contextRunner
                .withPropertyValues("ateng.boot.mfa.enabled=false")
                .run(context -> {
                    assertThat(context).doesNotHaveBean(MfaTemplate.class);
                    assertThat(context).doesNotHaveBean(MfaReplayGuard.class);
                });

        MfaReplayGuard customGuard = new InMemoryMfaReplayGuard(64);
        contextRunner
                .withBean(MfaReplayGuard.class, () -> customGuard)
                .run(context -> assertThat(context.getBean(MfaReplayGuard.class)).isSameAs(customGuard));
    }

    @Test
    void shouldFailFastOnInvalidConfiguration() {
        contextRunner
                .withPropertyValues("ateng.boot.mfa.totp.digits=5")
                .run(context -> assertThat(context).hasFailed());

        contextRunner
                .withPropertyValues("ateng.boot.mfa.totp.allowed-skew=9")
                .run(context -> assertThat(context).hasFailed());
    }
}
