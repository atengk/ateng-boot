package io.github.atengk.boot.redis.script;

import com.fasterxml.jackson.core.type.TypeReference;
import io.github.atengk.boot.core.exception.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.data.redis.serializer.Jackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializer;
import org.springframework.data.redis.serializer.StringRedisSerializer;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * RedisScriptExecutor 受管原子 Lua 脚本执行器单元测试
 *
 * @author Ateng
 * @since 2026-10-27
 */
@DisplayName("RedisScriptExecutor 受管原子 Lua 脚本执行器单元测试")
class RedisScriptExecutorTest {

    @SuppressWarnings("unchecked")
    private final RedisTemplate<String, Object> redisTemplate = mock(RedisTemplate.class);
    private RedisScriptExecutor scriptExecutor;

    @BeforeEach
    void setUp() {
        when(redisTemplate.getValueSerializer()).thenReturn(mock(RedisSerializer.class));
        scriptExecutor = new RedisScriptExecutor(redisTemplate);
    }

    @Test
    @DisplayName("执行内联脚本返回 Long 且验证智能参数编码对标量零双引号、对 POJO 走纯净 JSON")
    @SuppressWarnings("unchecked")
    void testExecuteInlineLongAndSmartArgsSerialization() {
        String script = "return redis.call('incrby', KEYS[1], ARGV[1])";
        List<String> keys = List.of("counter:test");
        ArgumentCaptor<RedisSerializer<Object>> argsSerializerCaptor = ArgumentCaptor.forClass(RedisSerializer.class);
        when(redisTemplate.execute(any(RedisScript.class), argsSerializerCaptor.capture(), any(), eq(keys), any(Object[].class)))
                .thenReturn(10L);

        Long result = scriptExecutor.execute(script, Long.class, keys, 5L, "rawText");

        assertThat(result).isEqualTo(10L);
        assertThat(scriptExecutor.getCacheSize()).isEqualTo(1);
        assertThat(scriptExecutor.containsCachedInlineScript(script, Long.class)).isTrue();

        // 验证智能参数编码器：Long / String 无双引号包裹，POJO 为标准 JSON
        RedisSerializer<Object> serializer = argsSerializerCaptor.getValue();
        assertThat(new String(serializer.serialize(10L), StandardCharsets.UTF_8)).isEqualTo("10");
        assertThat(new String(serializer.serialize("abc"), StandardCharsets.UTF_8)).isEqualTo("abc");
        assertThat(new String(serializer.serialize(true), StandardCharsets.UTF_8)).isEqualTo("true");
        String pojoJson = new String(serializer.serialize(new TestUserDto(1L, "ateng", 20)), StandardCharsets.UTF_8);
        assertThat(pojoJson).contains("\"id\":1").contains("\"username\":\"ateng\"").doesNotContain("@class");
    }

    @Test
    @DisplayName("执行内联脚本返回 Integer 精确转换及溢出拦截")
    void testExecuteInlineIntegerAndOverflowGuard() {
        when(redisTemplate.execute(any(RedisScript.class), any(), any(), eq(Collections.emptyList()), any(Object[].class)))
                .thenReturn(42L, Long.MAX_VALUE);

        assertThat(scriptExecutor.execute("return 42", Integer.class, Collections.emptyList())).isEqualTo(42);
        assertThatThrownBy(() -> scriptExecutor.execute("return 9999999999999", Integer.class, Collections.emptyList()))
                .isInstanceOf(ArithmeticException.class);
    }

    @Test
    @DisplayName("执行内联脚本支持 String、Boolean、List、POJO 与 TypeReference 泛型")
    void testExecuteInlineMultipleReturnTypes() {
        when(redisTemplate.execute(any(RedisScript.class), any(), any(StringRedisSerializer.class), eq(Collections.emptyList()), any(Object[].class)))
                .thenReturn("hello world", "[{\"id\":1001,\"username\":\"ateng\",\"age\":25}]");

        assertThat(scriptExecutor.execute("return 'hello'", String.class, Collections.emptyList(), "world"))
                .isEqualTo("hello world");

        List<TestUserDto> users = scriptExecutor.execute(
                "return cjson.encode(res)", new TypeReference<List<TestUserDto>>() {}, Collections.emptyList());
        assertThat(users).hasSize(1);
        assertThat(users.get(0).getUsername()).isEqualTo("ateng");

        TestUserDto expectedUser = new TestUserDto(1001L, "ateng", 25);
        when(redisTemplate.execute(any(RedisScript.class), any(), any(Jackson2JsonRedisSerializer.class), eq(List.of("u:1")), any(Object[].class)))
                .thenReturn(expectedUser);
        assertThat(scriptExecutor.execute("return redis.call('get', KEYS[1])", TestUserDto.class, List.of("u:1")).getId())
                .isEqualTo(1001L);
    }

    @Test
    @DisplayName("Classpath 脚本加载、有界 LRU 容量淘汰与路径穿越防卫")
    void testClasspathScriptCachingBoundsAndPathTraversalGuard() {
        List<String> keys = List.of("seq:key");
        when(redisTemplate.execute(any(RedisScript.class), any(), any(), eq(keys), any(Object[].class))).thenReturn(100L);

        assertThat(scriptExecutor.executeClasspath("classpath:scripts/test-script.lua", Long.class, keys, 5)).isEqualTo(100L);
        assertThat(scriptExecutor.executeClasspathWithStringArgs("scripts/test-script.lua", Long.class, keys, "5")).isEqualTo(100L);
        assertThat(scriptExecutor.getCacheSize()).isEqualTo(1);
        assertThat(scriptExecutor.containsCachedClasspathScript("classpath:scripts/test-script.lua", Long.class)).isTrue();

        // 严格防卫路径穿越
        assertThatThrownBy(() -> scriptExecutor.executeClasspath("../application.yml", Long.class, Collections.emptyList()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("..");
        assertThatThrownBy(() -> scriptExecutor.executeClasspath("scripts\\test-script.lua", Long.class, Collections.emptyList()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> scriptExecutor.executeClasspath("scripts/not-exist.lua", Long.class, Collections.emptyList()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Lua 脚本文件在 classpath 下不存在");

        // 有界 LRU 缓存防 OOM
        RedisScriptExecutor bounded = new RedisScriptExecutor(redisTemplate, io.github.atengk.boot.redis.serializer.RedisSerializerFactory.sharedSafeObjectMapper(), 2);
        when(redisTemplate.execute(any(RedisScript.class), any(), any(), eq(Collections.emptyList()), any(Object[].class))).thenReturn(1L);
        bounded.execute("return 1", Long.class, Collections.emptyList());
        bounded.execute("return 2", Long.class, Collections.emptyList());
        bounded.execute("return 3", Long.class, Collections.emptyList());
        assertThat(bounded.getCacheSize()).isEqualTo(2);
    }

    @Test
    @DisplayName("底层驱动异常受控转译为保留原始 cause 的 BusinessException，自定义序列化器正确透传")
    void testExceptionTranslationAndCustomSerializer() {
        List<String> keys = List.of("k");
        QueryTimeoutException timeoutException = new QueryTimeoutException("Redis command timed out");
        when(redisTemplate.execute(any(RedisScript.class), any(), any(), eq(keys), any(Object[].class))).thenThrow(timeoutException);

        assertThatThrownBy(() -> scriptExecutor.execute("return redis.call('get', KEYS[1])", Long.class, keys))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("执行 Redis Lua 脚本异常")
                .hasCause(timeoutException);

        DefaultRedisScript<Long> customScript = new DefaultRedisScript<>("return 1", Long.class);
        when(redisTemplate.execute(eq(customScript), eq(StringRedisSerializer.UTF_8), any(), eq(Collections.emptyList()), any(Object[].class)))
                .thenReturn(1L);
        assertThat(scriptExecutor.execute(customScript, StringRedisSerializer.UTF_8, null, Collections.emptyList(), "arg1")).isEqualTo(1L);
        verify(redisTemplate).execute(eq(customScript), eq(StringRedisSerializer.UTF_8), any(), eq(Collections.emptyList()), any(Object[].class));

        scriptExecutor.clearCache();
        assertThat(scriptExecutor.getCacheSize()).isZero();
    }

    public static class TestUserDto {
        private Long id;
        private String username;
        private Integer age;

        public TestUserDto() {
        }

        public TestUserDto(Long id, String username, Integer age) {
            this.id = id;
            this.username = username;
            this.age = age;
        }

        public Long getId() {
            return id;
        }

        public void setId(Long id) {
            this.id = id;
        }

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }

        public Integer getAge() {
            return age;
        }

        public void setAge(Integer age) {
            this.age = age;
        }
    }
}
