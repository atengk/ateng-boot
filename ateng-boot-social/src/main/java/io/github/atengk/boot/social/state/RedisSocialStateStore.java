package io.github.atengk.boot.social.state;

import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.social.model.StateContext;
import io.github.atengk.boot.social.support.RedisLuaScripts;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.time.Duration;
import java.util.Collections;

/**
 * 基于 Redis 与原子 Lua GETDEL 脚本的分布式防伪 State 存储实现
 *
 * @author Ateng
 * @since 2026-12-07
 */
public class RedisSocialStateStore implements SocialStateStore {

    private static final String DEFAULT_KEY_PREFIX = "social:state:";

    private final StringRedisTemplate redisTemplate;
    private final String keyPrefix;
    private final Duration defaultTimeout;
    private final DefaultRedisScript<String> getAndDeleteScript;

    public RedisSocialStateStore(StringRedisTemplate redisTemplate) {
        this(redisTemplate, DEFAULT_KEY_PREFIX, DEFAULT_STATE_TIMEOUT);
    }

    public RedisSocialStateStore(StringRedisTemplate redisTemplate, String keyPrefix) {
        this(redisTemplate, keyPrefix, DEFAULT_STATE_TIMEOUT);
    }

    public RedisSocialStateStore(StringRedisTemplate redisTemplate, String keyPrefix, Duration defaultTimeout) {
        this.redisTemplate = redisTemplate;
        this.keyPrefix = keyPrefix != null ? keyPrefix : DEFAULT_KEY_PREFIX;
        this.defaultTimeout = defaultTimeout != null ? defaultTimeout : DEFAULT_STATE_TIMEOUT;
        this.getAndDeleteScript = new DefaultRedisScript<>(RedisLuaScripts.LUA_GET_AND_DELETE, String.class);
    }

    @Override
    public String generateState(StateContext context) {
        return generateState(context, this.defaultTimeout);
    }

    @Override
    public void save(String state, StateContext context, Duration timeout) {
        if (state == null || state.isBlank() || context == null) {
            return;
        }
        Duration effectiveTimeout = timeout != null ? timeout : this.defaultTimeout;
        String key = buildKey(state);
        String json = JsonUtil.toJsonString(context);
        redisTemplate.opsForValue().set(key, json, effectiveTimeout);
    }

    @Override
    public StateContext consume(String state) {
        if (state == null || state.isBlank()) {
            return null;
        }
        String key = buildKey(state);
        String json = redisTemplate.execute(getAndDeleteScript, Collections.singletonList(key));
        if (json == null || json.isBlank()) {
            return null;
        }
        return JsonUtil.parseObject(json, StateContext.class);
    }

    @Override
    public StateContext get(String state) {
        if (state == null || state.isBlank()) {
            return null;
        }
        String key = buildKey(state);
        String json = redisTemplate.opsForValue().get(key);
        if (json == null || json.isBlank()) {
            return null;
        }
        return JsonUtil.parseObject(json, StateContext.class);
    }

    @Override
    public boolean contains(String state) {
        if (state == null || state.isBlank()) {
            return false;
        }
        return Boolean.TRUE.equals(redisTemplate.hasKey(buildKey(state)));
    }

    private String buildKey(String state) {
        return keyPrefix + state;
    }
}
