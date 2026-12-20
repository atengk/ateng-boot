package io.github.atengk.boot.oauth2.server.store;

import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;

/**
 * OAuth 2.0 分布式 Redis 原子操作 Lua 脚本集
 * <p>
 * 严禁使用任何 {@code KEYS *} 或阻塞扫描指令；不依赖外部 {@code cjson} 扩展，
 * 在单次 Redis Lua 事务边界内原子保障：
 * <ol>
 *     <li>授权码 {@code GET + DEL} 一次性消费并留存重放标记；</li>
 *     <li>刷新令牌零宽限一次一密轮换与 Reuse Detection 家族级联自毁；</li>
 *     <li>基于家族索引 Set 的全族活跃访问令牌与刷新令牌瞬间同步清理。</li>
 * </ol>
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
final class OAuth2RedisLuaScripts {

    private OAuth2RedisLuaScripts() {
    }

    /**
     * 授权码原子消费与重放标记 Lua 脚本
     * <p>
     * KEYS: [1]=codeKey, [2]=usedCodeKey<br/>
     * ARGV: [1]=replayMarkerTtlSeconds
     * </p>
     */
    static final RedisScript<String> CONSUME_CODE_SCRIPT = new DefaultRedisScript<>("""
            local raw = redis.call('GET', KEYS[1])
            if raw then
              redis.call('DEL', KEYS[1])
              local nl = string.find(raw, '\\n', 1, true)
              local meta = nl and string.sub(raw, 1, nl - 1) or ''
              redis.call('SET', KEYS[2], meta, 'EX', tonumber(ARGV[1]))
              return 'VALID\\n' .. raw
            end
            local used = redis.call('GET', KEYS[2])
            if used then
              return 'REPLAYED\\n' .. used
            end
            return 'NOT_FOUND'
            """, String.class);

    /**
     * 刷新令牌零宽限原子轮换与 Reuse Detection 家族级联自毁 Lua 脚本
     * <p>
     * KEYS: [1]=oldRtKey, [2]=oldRtStateKey, [3]=familyRevokedKey, [4]=familyAtsKey, [5]=familyRtsKey,
     *       [6]=newAtKey, [7]=newRtKey, [8]=newRtStateKey<br/>
     * ARGV: [1]=nowMillis, [2]=familyRetentionSec, [3]=prefix,
     *       [4]=newAtHash, [5]=newAtJson, [6]=newAtTtlSec,
     *       [7]=newRtHash, [8]=newRtJson, [9]=newRtStateVal, [10]=newRtTtlSec,
     *       [11]=rotatedOldStateVal
     * </p>
     */
    static final RedisScript<String> ROTATE_REFRESH_TOKEN_SCRIPT = new DefaultRedisScript<>("""
            local stateVal = redis.call('GET', KEYS[2])
            if not stateVal then
              return 'NOT_FOUND'
            end
            local famRevoked = redis.call('GET', KEYS[3])
            local statusStr, expMsStr, maxExpMsStr = string.match(
              stateVal,
              '^([A-Z]+)|[^|]*|[^|]*|[^|]*|[^|]*|(-?%d+)|(-?%d+)$'
            )
            if famRevoked == '1' or statusStr == 'ROTATED' or statusStr == 'REVOKED' then
              local retention = tonumber(ARGV[2])
              local prefix = ARGV[3]
              redis.call('SET', KEYS[3], '1', 'EX', retention)
              local ats = redis.call('SMEMBERS', KEYS[4])
              for _, h in ipairs(ats) do
                redis.call('DEL', prefix .. 'at:' .. h)
              end
              local rts = redis.call('SMEMBERS', KEYS[5])
              for _, h in ipairs(rts) do
                redis.call('DEL', prefix .. 'rt:' .. h)
                local stKey = prefix .. 'rt:state:' .. h
                local st = redis.call('GET', stKey)
                if st then
                  local pipe = string.find(st, '|', 1, true)
                  if pipe then
                    redis.call('SET', stKey, 'REVOKED' .. string.sub(st, pipe), 'EX', retention)
                  end
                end
              end
              redis.call('DEL', KEYS[4], KEYS[5])
              return 'REUSE_DETECTED'
            end
            local nowMs = tonumber(ARGV[1])
            local expMs = tonumber(expMsStr)
            local maxExpMs = tonumber(maxExpMsStr)
            if not expMs or nowMs >= expMs then
              redis.call('DEL', KEYS[1], KEYS[2])
              return 'NOT_FOUND'
            end
            if maxExpMs and maxExpMs > 0 and nowMs >= maxExpMs then
              return 'FAMILY_EXPIRED'
            end
            local oldRtJson = redis.call('GET', KEYS[1])
            if not oldRtJson then
              return 'NOT_FOUND'
            end
            local retention = tonumber(ARGV[2])
            redis.call('DEL', KEYS[1])
            redis.call('SET', KEYS[2], ARGV[11], 'EX', retention)
            if ARGV[4] ~= '' and ARGV[5] ~= '' then
              redis.call('SET', KEYS[6], ARGV[5], 'EX', tonumber(ARGV[6]))
              redis.call('SADD', KEYS[4], ARGV[4])
              redis.call('EXPIRE', KEYS[4], retention)
            end
            if ARGV[7] ~= '' and ARGV[8] ~= '' then
              redis.call('SET', KEYS[7], ARGV[8], 'EX', tonumber(ARGV[10]))
              redis.call('SET', KEYS[8], ARGV[9], 'EX', retention)
              redis.call('SADD', KEYS[5], ARGV[7])
              redis.call('EXPIRE', KEYS[5], retention)
            end
            return 'ROTATED\\n' .. oldRtJson
            """, String.class);

    /**
     * 令牌家族全量级联吊销 Lua 脚本
     * <p>
     * KEYS: [1]=familyRevokedKey, [2]=familyAtsKey, [3]=familyRtsKey<br/>
     * ARGV: [1]=prefix, [2]=familyRetentionSec
     * </p>
     */
    static final RedisScript<String> REVOKE_FAMILY_SCRIPT = new DefaultRedisScript<>("""
            local prefix = ARGV[1]
            local retention = tonumber(ARGV[2])
            redis.call('SET', KEYS[1], '1', 'EX', retention)
            local ats = redis.call('SMEMBERS', KEYS[2])
            for _, h in ipairs(ats) do
              redis.call('DEL', prefix .. 'at:' .. h)
            end
            local rts = redis.call('SMEMBERS', KEYS[3])
            for _, h in ipairs(rts) do
              redis.call('DEL', prefix .. 'rt:' .. h)
              local stKey = prefix .. 'rt:state:' .. h
              local st = redis.call('GET', stKey)
              if st then
                local pipe = string.find(st, '|', 1, true)
                if pipe then
                  redis.call('SET', stKey, 'REVOKED' .. string.sub(st, pipe), 'EX', retention)
                end
              end
            end
            redis.call('DEL', KEYS[2], KEYS[3])
            return 'OK'
            """, String.class);
}
