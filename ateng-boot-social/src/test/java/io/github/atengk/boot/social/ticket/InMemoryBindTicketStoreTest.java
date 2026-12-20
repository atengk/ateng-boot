package io.github.atengk.boot.social.ticket;

import io.github.atengk.boot.social.model.SocialUser;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * InMemoryBindTicketStore 纯 JDK 有界 TTL 与原子阅后即焚单元测试
 *
 * @author Ateng
 * @since 2026-11-03
 */
class InMemoryBindTicketStoreTest {

    @Test
    @DisplayName("256-bit 高熵 BindTicket 签发与一次性消费销毁")
    void testCreateGetAndConsumeOnce() {
        InMemoryBindTicketStore store = new InMemoryBindTicketStore(100, Duration.ofMinutes(5));
        SocialUser user = SocialUser.builder()
                .appKey("github_app")
                .provider("GITHUB")
                .providerUserId("1001")
                .openId("1001")
                .nickname("阿腾")
                .build();

        String ticket = store.createTicket(user);
        assertThat(ticket).hasSize(43).matches("^[A-Za-z0-9_-]+$");
        assertThat(store.contains(ticket)).isTrue();
        assertThat(store.get(ticket)).isNotNull();

        SocialUser removed = store.remove(ticket);
        assertThat(removed).isNotNull();
        assertThat(removed.getProviderUserId()).isEqualTo("1001");
        assertThat(store.contains(ticket)).isFalse();
        assertThat(store.remove(ticket)).isNull();
    }

    @Test
    @DisplayName("基于可注入 Clock 确定性验证 BindTicket 过期与容量上限")
    void testExpirationAndBoundedSize() {
        AtomicLong nowMillis = new AtomicLong(1_700_000_000_000L);
        Clock clock = new Clock() {
            @Override
            public ZoneOffset getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return Instant.ofEpochMilli(nowMillis.get());
            }
        };

        InMemoryBindTicketStore store = new InMemoryBindTicketStore(2, Duration.ofMinutes(5), clock);
        SocialUser u1 = SocialUser.builder().openId("1").build();
        SocialUser u2 = SocialUser.builder().openId("2").build();
        SocialUser u3 = SocialUser.builder().openId("3").build();

        store.save("t1", u1, Duration.ofSeconds(10));
        store.save("t2", u2, Duration.ofSeconds(30));
        store.save("t3", u3, Duration.ofSeconds(30));

        assertThat(store.contains("t1")).isFalse();
        assertThat(store.contains("t2")).isTrue();
        nowMillis.addAndGet(31_000L);
        assertThat(store.contains("t2")).isFalse();
        assertThat(store.remove("t3")).isNull();
    }
}
