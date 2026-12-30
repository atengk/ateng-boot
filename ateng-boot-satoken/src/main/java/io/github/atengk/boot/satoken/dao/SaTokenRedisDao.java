package io.github.atengk.boot.satoken.dao;

import cn.dev33.satoken.dao.SaTokenDao;
import cn.dev33.satoken.dao.auto.SaTokenDaoByObjectFollowString;
import cn.dev33.satoken.util.SaFoxUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.connection.RedisClusterConnection;
import org.springframework.data.redis.connection.RedisClusterNode;
import org.springframework.data.redis.connection.RedisStringCommands;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.types.Expiration;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Sa-Token Redis 分布式会话与数据持久层实现
 * <p>
 * 基于 {@link StringRedisTemplate} 存储文本会话与业务 JSON 字符串（{@code LoginUser}、临时令牌与挑战令牌载荷采用纯 JSON 零 {@code @class} 封包，
 * {@code SaSession} 容器序列化委托 Sa-Token 原生 {@code SaSerializerTemplate}）；
 * <ul>
 *     <li>{@link #update(String, String)} 优先使用 Redis 6.0+ 原子 {@code SET XX KEEPTTL}（键不存在时零额外 RTT），仅对 Redis &lt; 6.0 语法不支持异常自动降级毫秒级 {@code PTTL + PSETEX}；</li>
 *     <li>{@link #searchData} 采用 {@code SCAN} 游标增量扫描，自动适配 Redis Cluster 全主分片遍历、转义 {@code keyword} Glob 元字符并受 {@code maxScanKeys} 硬上限保护，彻底杜绝 {@code KEYS *} 阻塞与 OOM。</li>
 * </ul>
 * </p>
 *
 * @author Ateng
 * @since 2026-10-17
 */
@Slf4j
public class SaTokenRedisDao implements SaTokenDaoByObjectFollowString, SaTokenDao {

    /**
     * 单次 searchData 游标扫描默认硬上限（防御海量键场景 OOM）
     */
    public static final int DEFAULT_MAX_SCAN_KEYS = 50_000;

    /**
     * 单键原子读取并删除 Lua 脚本（GET + DEL，杜绝并发 TOCTOU 双花）
     */
    private static final DefaultRedisScript<String> GET_AND_DELETE_SCRIPT = createGetAndDeleteScript();

    private final StringRedisTemplate stringRedisTemplate;
    private final int maxScanKeys;

    /**
     * 服务端是否支持 Redis 6.0+ KEEPTTL 参数（遇低版本语法错误自动降级缓存，避免每次请求重复抛错）
     */
    private volatile boolean keepTtlSupported = true;

    public SaTokenRedisDao(StringRedisTemplate stringRedisTemplate) {
        this(stringRedisTemplate, DEFAULT_MAX_SCAN_KEYS);
    }

    public SaTokenRedisDao(StringRedisTemplate stringRedisTemplate, int maxScanKeys) {
        if (stringRedisTemplate == null) {
            throw new IllegalArgumentException("SaTokenRedisDao 初始化失败：stringRedisTemplate 不能为空");
        }
        this.stringRedisTemplate = stringRedisTemplate;
        this.maxScanKeys = maxScanKeys > 0 ? maxScanKeys : DEFAULT_MAX_SCAN_KEYS;
    }

    private static DefaultRedisScript<String> createGetAndDeleteScript() {
        DefaultRedisScript<String> script = new DefaultRedisScript<>();
        script.setScriptText("""
                local val = redis.call('GET', KEYS[1])
                if val then
                    redis.call('DEL', KEYS[1])
                    return val
                end
                return nil
                """);
        script.setResultType(String.class);
        return script;
    }

    @Override
    public String get(String key) {
        return stringRedisTemplate.opsForValue().get(key);
    }

    @Override
    public void set(String key, String value, long timeout) {
        if (timeout == 0 || timeout <= SaTokenDao.NOT_VALUE_EXPIRE) {
            return;
        }
        if (timeout == SaTokenDao.NEVER_EXPIRE) {
            stringRedisTemplate.opsForValue().set(key, value);
        } else {
            stringRedisTemplate.opsForValue().set(key, value, timeout, TimeUnit.SECONDS);
        }
    }

    @Override
    public void update(String key, String value) {
        if (key == null) {
            return;
        }
        if (keepTtlSupported) {
            try {
                // 使用 Redis 6.0+ SET XX KEEPTTL：存在则原子覆写并保留原 TTL；不存在直接返回 false（零额外 RTT）
                stringRedisTemplate.execute((RedisCallback<Boolean>) connection ->
                        connection.stringCommands().set(
                                stringRedisTemplate.getStringSerializer().serialize(key),
                                stringRedisTemplate.getStringSerializer().serialize(value),
                                Expiration.keepTtl(),
                                RedisStringCommands.SetOption.ifPresent()
                        )
                );
                return;
            } catch (RuntimeException ex) {
                if (isKeepTtlUnsupportedError(ex)) {
                    keepTtlSupported = false;
                    log.info("检测到当前 Redis 服务端不支持 SET KEEPTTL（低于 6.0），已自动切换毫秒级 PTTL+PSETEX 兼容路径");
                } else {
                    throw ex;
                }
            }
        }
        updateWithMillisecondFallback(key, value);
    }

    private void updateWithMillisecondFallback(String key, String value) {
        Long pttl = stringRedisTemplate.getExpire(key, TimeUnit.MILLISECONDS);
        if (pttl == null || pttl == SaTokenDao.NOT_VALUE_EXPIRE) {
            return;
        }
        if (pttl == SaTokenDao.NEVER_EXPIRE) {
            stringRedisTemplate.opsForValue().set(key, value);
        } else if (pttl > 0L) {
            stringRedisTemplate.opsForValue().set(key, value, pttl, TimeUnit.MILLISECONDS);
        }
    }

    private static boolean isKeepTtlUnsupportedError(Throwable ex) {
        Throwable cursor = ex;
        while (cursor != null) {
            String msg = cursor.getMessage();
            if (msg != null) {
                String lower = msg.toLowerCase(Locale.ROOT);
                if (lower.contains("syntax error") || lower.contains("keepttl")) {
                    return true;
                }
            }
            cursor = cursor.getCause();
        }
        return false;
    }

    @Override
    public void delete(String key) {
        stringRedisTemplate.delete(key);
    }

    /**
     * 基于 Redis Lua 原子读取并删除指定键（单次阅后即焚消费原语，并发请求仅首次返回值）
     *
     * @param key Redis 完整键名
     * @return 原有字符串值；键不存在或已过期时返回 {@code null}
     */
    public String getAndDelete(String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        return stringRedisTemplate.execute(GET_AND_DELETE_SCRIPT, Collections.singletonList(key));
    }

    /**
     * 获取底层托管的 {@link StringRedisTemplate} 实例
     *
     * @return {@link StringRedisTemplate}
     */
    public StringRedisTemplate getStringRedisTemplate() {
        return stringRedisTemplate;
    }

    /**
     * 获取单次游标扫描键数硬上限
     *
     * @return 最大扫描键数
     */
    public int getMaxScanKeys() {
        return maxScanKeys;
    }

    @Override
    public long getTimeout(String key) {
        Long expire = stringRedisTemplate.getExpire(key, TimeUnit.SECONDS);
        return expire != null ? expire : SaTokenDao.NOT_VALUE_EXPIRE;
    }

    @Override
    public void updateTimeout(String key, long timeout) {
        if (timeout <= SaTokenDao.NOT_VALUE_EXPIRE) {
            return;
        }
        if (timeout == 0L) {
            stringRedisTemplate.delete(key);
            return;
        }
        if (timeout == SaTokenDao.NEVER_EXPIRE) {
            long currentExpire = getTimeout(key);
            if (currentExpire != SaTokenDao.NEVER_EXPIRE && currentExpire > 0) {
                stringRedisTemplate.persist(key);
            }
            return;
        }
        stringRedisTemplate.expire(key, timeout, TimeUnit.SECONDS);
    }

    @Override
    public List<String> searchData(String prefix, String keyword, int start, int size, boolean sortType) {
        String safePrefix = prefix != null ? prefix : "";
        String escapedKeyword = escapeRedisGlob(keyword);
        String matchPattern = escapedKeyword.isEmpty()
                ? safePrefix + "*"
                : safePrefix + "*" + escapedKeyword + "*";
        Set<String> keys = new HashSet<>();
        ScanOptions scanOptions = ScanOptions.scanOptions().match(matchPattern).count(1000).build();

        stringRedisTemplate.execute((RedisCallback<Void>) connection -> {
            if (connection instanceof RedisClusterConnection clusterConnection) {
                scanClusterMasters(clusterConnection, scanOptions, keys, matchPattern);
            } else {
                try (Cursor<byte[]> cursor = connection.keyCommands().scan(scanOptions)) {
                    drainCursor(cursor, keys, matchPattern);
                } catch (Exception e) {
                    log.warn("SaTokenRedisDao 执行游标扫描异常: pattern={}", matchPattern, e);
                }
            }
            return null;
        });

        return SaFoxUtil.searchList(new ArrayList<>(keys), start, size, sortType);
    }

    private void scanClusterMasters(RedisClusterConnection clusterConnection,
                                    ScanOptions scanOptions,
                                    Set<String> keys,
                                    String matchPattern) {
        Iterable<RedisClusterNode> nodes = clusterConnection.clusterGetNodes();
        if (nodes == null) {
            return;
        }
        for (RedisClusterNode node : nodes) {
            if (node == null || !node.isMaster()) {
                continue;
            }
            if (keys.size() >= maxScanKeys) {
                log.warn("SaTokenRedisDao Cluster 游标扫描触发最大键数保护上限 {}，提前终止扫描: pattern={}",
                        maxScanKeys, matchPattern);
                break;
            }
            try (Cursor<byte[]> cursor = clusterConnection.scan(node, scanOptions)) {
                drainCursor(cursor, keys, matchPattern);
            } catch (Exception e) {
                log.warn("SaTokenRedisDao Cluster 分片游标扫描异常: node={}, pattern={}", node.asString(), matchPattern, e);
            }
        }
    }

    private void drainCursor(Cursor<byte[]> cursor, Set<String> keys, String matchPattern) {
        if (cursor == null) {
            return;
        }
        while (cursor.hasNext()) {
            if (keys.size() >= maxScanKeys) {
                log.warn("SaTokenRedisDao 游标扫描触发最大键数保护上限 {}，提前终止扫描: pattern={}",
                        maxScanKeys, matchPattern);
                break;
            }
            String key = stringRedisTemplate.getStringSerializer().deserialize(cursor.next());
            if (key != null && !key.isBlank()) {
                keys.add(key);
            }
        }
    }

    /**
     * 转义 Redis SCAN MATCH Glob 通配元字符，防止 keyword 中的 {@code * ? [ ] \} 意外放宽匹配范围
     *
     * @param raw 原始关键字
     * @return 转义后的安全模式片段
     */
    public static String escapeRedisGlob(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(raw.length() + 8);
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\\' || c == '*' || c == '?' || c == '[' || c == ']') {
                sb.append('\\');
            }
            sb.append(c);
        }
        return sb.toString();
    }
}
