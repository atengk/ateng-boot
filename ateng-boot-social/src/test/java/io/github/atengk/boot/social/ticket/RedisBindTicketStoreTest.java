package io.github.atengk.boot.social.ticket;

import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.social.model.SocialUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.time.Duration;
import java.util.Collections;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * RedisBindTicketStore 单元测试
 *
 * @author Ateng
 * @since 2026-11-03
 */
class RedisBindTicketStoreTest {

    private StringRedisTemplate redisTemplate;
    private ValueOperations<String, String> valueOperations;
    private RedisBindTicketStore store;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redisTemplate = mock(StringRedisTemplate.class);
        valueOperations = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        store = new RedisBindTicketStore(redisTemplate, "social:bind_ticket:", Duration.ofMinutes(5));
    }

    @Test
    @DisplayName("保存与 Lua GETDEL 原子消费 BindTicket")
    @SuppressWarnings("unchecked")
    void testSaveAndAtomicRemove() {
        SocialUser user = SocialUser.builder()
                .appKey("github_app")
                .provider("GITHUB")
                .providerUserId("1001")
                .openId("1001")
                .nickname("阿腾")
                .build();

        String ticket = store.createTicket(user);
        assertThat(ticket).hasSize(43);
        verify(valueOperations).set(eq("social:bind_ticket:" + ticket), any(String.class), eq(Duration.ofMinutes(5)));

        String json = JsonUtil.toJsonString(user);
        when(redisTemplate.execute(any(DefaultRedisScript.class), eq(Collections.singletonList("social:bind_ticket:" + ticket))))
                .thenReturn(json, (String) null);

        SocialUser removed = store.remove(ticket);
        assertThat(removed).isNotNull();
        assertThat(removed.getProviderUserId()).isEqualTo("1001");
        assertThat(store.remove(ticket)).isNull();
    }
}
