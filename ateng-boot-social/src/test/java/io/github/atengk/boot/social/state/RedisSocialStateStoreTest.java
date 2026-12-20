package io.github.atengk.boot.social.state;

import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.social.model.StateContext;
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
 * RedisSocialStateStore 单元测试
 *
 * @author Ateng
 * @since 2026-12-07
 */
class RedisSocialStateStoreTest {

    private StringRedisTemplate redisTemplate;
    private ValueOperations<String, String> valueOperations;
    private RedisSocialStateStore store;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redisTemplate = mock(StringRedisTemplate.class);
        valueOperations = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        store = new RedisSocialStateStore(redisTemplate, "social:state:", Duration.ofMinutes(5));
    }

    @Test
    @DisplayName("保存带前缀的 StateContext 与 Lua GETDEL 原子消费")
    @SuppressWarnings("unchecked")
    void testSaveAndAtomicConsume() {
        StateContext context = StateContext.builder()
                .appKey("github_app")
                .tenantId("tenant_01")
                .redirectUrl("/workspace")
                .callbackRedirectUri("https://tenant.example.com/oauth/cb")
                .codeVerifier("verifier_abc")
                .nonce("nonce_xyz")
                .build();

        String state = store.generateState(context);
        assertThat(state).hasSize(43);
        verify(valueOperations).set(eq("social:state:" + state), any(String.class), eq(Duration.ofMinutes(5)));

        String json = JsonUtil.toJsonString(context);
        when(redisTemplate.execute(any(DefaultRedisScript.class), eq(Collections.singletonList("social:state:" + state))))
                .thenReturn(json, (String) null);

        StateContext consumed = store.consume(state);
        assertThat(consumed).isNotNull();
        assertThat(consumed.getAppKey()).isEqualTo("github_app");
        assertThat(consumed.getRedirectUrl()).isEqualTo("/workspace");
        assertThat(consumed.getCallbackRedirectUri()).isEqualTo("https://tenant.example.com/oauth/cb");
        assertThat(consumed.getCodeVerifier()).isEqualTo("verifier_abc");

        assertThat(store.consume(state)).isNull();
    }

    @Test
    @DisplayName("反序列化不含 callbackRedirectUri 的历史 State JSON 时保持向后兼容")
    @SuppressWarnings("unchecked")
    void testLegacyStateJsonBackwardCompatibility() {
        String legacyJson = "{\"appKey\":\"github_app\",\"tenantId\":\"t_legacy\",\"redirectUrl\":\"/home\"}";
        when(redisTemplate.execute(any(DefaultRedisScript.class), eq(Collections.singletonList("social:state:legacy_st"))))
                .thenReturn(legacyJson);

        StateContext consumed = store.consume("legacy_st");
        assertThat(consumed).isNotNull();
        assertThat(consumed.getAppKey()).isEqualTo("github_app");
        assertThat(consumed.getRedirectUrl()).isEqualTo("/home");
        assertThat(consumed.getCallbackRedirectUri()).isNull();
    }
}
