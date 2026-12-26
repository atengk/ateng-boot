package io.github.atengk.boot.satoken.util;

import cn.dev33.satoken.SaManager;
import cn.dev33.satoken.dao.SaTokenDao;
import cn.dev33.satoken.dao.SaTokenDaoDefaultImpl;
import cn.dev33.satoken.temp.SaTempUtil;
import com.fasterxml.jackson.core.type.TypeReference;
import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.JsonUtil;
import lombok.extern.slf4j.Slf4j;

import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.UnaryOperator;

/**
 * 强类型临时业务令牌静态门面
 * 面向短效一次性业务凭证场景（如限时文件下载签名、扫码确认、邮件激活、敏感操作二次校验票据），
 * 基于 Sa-Token {@link SaTempUtil} 与 {@link JsonUtil} 封装，提供 Duration 强类型有效期控制与零 @class 序列化存储
 *
 * @author Ateng
 * @since 2026-11-13
 */
@Slf4j
public final class TempTokenHelper {

    private static final int CONSUME_LOCK_STRIPES = 64;
    private static final ReentrantLock[] CONSUME_LOCKS = new ReentrantLock[CONSUME_LOCK_STRIPES];
    private static final boolean REDIS_SUPPORT_PRESENT = isClassPresent("org.springframework.data.redis.core.StringRedisTemplate");

    private static volatile UnaryOperator<String> redisConsumeAdapter;

    static {
        for (int i = 0; i < CONSUME_LOCK_STRIPES; i++) {
            CONSUME_LOCKS[i] = new ReentrantLock();
        }
    }

    private TempTokenHelper() {
    }

    private static boolean isClassPresent(String className) {
        try {
            Class.forName(className, false, TempTokenHelper.class.getClassLoader());
            return true;
        } catch (Throwable ex) {
            return false;
        }
    }

    static void setRedisConsumeAdapter(UnaryOperator<String> adapter) {
        redisConsumeAdapter = adapter;
    }

    static void resetRedisConsumeAdapter() {
        redisConsumeAdapter = null;
    }

    /**
     * 签发临时业务令牌（支持字符串与任意 POJO 载荷，零 @class 序列化存储）
     *
     * @param value   业务载荷（字符串直存，POJO 自动转为纯净 JSON 字符串），不能为空
     * @param timeout 令牌有效期，必须为正数且不少于 1 秒
     * @return 生成的临时业务令牌凭据
     */
    public static String createTempToken(Object value, Duration timeout) {
        if (value == null) {
            throw new IllegalArgumentException("签发临时令牌失败：载荷 (value) 不能为空");
        }
        if (value instanceof CharSequence cs && cs.toString().isBlank()) {
            throw new IllegalArgumentException("签发临时令牌失败：字符串载荷不能为空白");
        }
        long timeoutSeconds = validatePositiveDurationSeconds(timeout, "签发临时令牌");
        String rawPayload = (value instanceof CharSequence cs) ? cs.toString() : JsonUtil.toJsonString(value);
        try {
            return SaTempUtil.createToken(rawPayload, timeoutSeconds);
        } catch (Exception ex) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR, "签发临时业务令牌失败: " + ex.getMessage(), ex);
        }
    }

    /**
     * 签发临时业务令牌并按需记录反向索引（对接 Sa-Token 1.46.0 {@code createToken(value, timeout, isRecordIndex)}）
     * <p>
     * 开启 {@code isRecordIndex=true} 后可通过 {@link #getTempTokenList(Object)} 反查同一载荷下签发的活跃临时令牌列表；
     * 若配合 {@link #consumeTempToken} 经 Redis Lua 原子删除主键，反向索引中的已消费令牌将在 {@link #getTempTokenList(Object)}
     * 查询时自动过滤或随原 TTL 过期清理。
     * </p>
     *
     * @param value         业务载荷（字符串直存，POJO 自动转为纯净 JSON 字符串），不能为空
     * @param timeout       令牌有效期，必须为正数且不少于 1 秒
     * @param isRecordIndex 是否记录反向索引
     * @return 生成的临时业务令牌凭据
     */
    public static String createTempToken(Object value, Duration timeout, boolean isRecordIndex) {
        if (value == null) {
            throw new IllegalArgumentException("签发临时令牌失败：载荷 (value) 不能为空");
        }
        if (value instanceof CharSequence cs && cs.toString().isBlank()) {
            throw new IllegalArgumentException("签发临时令牌失败：字符串载荷不能为空白");
        }
        long timeoutSeconds = validatePositiveDurationSeconds(timeout, "签发临时令牌");
        String rawPayload = (value instanceof CharSequence cs) ? cs.toString() : JsonUtil.toJsonString(value);
        try {
            return SaTempUtil.createToken(rawPayload, timeoutSeconds, isRecordIndex);
        } catch (Exception ex) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR, "签发临时业务令牌失败: " + ex.getMessage(), ex);
        }
    }

    /**
     * 反查指定业务载荷已记录反向索引的活跃临时令牌列表（空安全保底，无匹配返回空列表）
     *
     * @param value 签发时传入的业务载荷（字符串直查，POJO 自动按相同 JSON 序列化键反查）
     * @return 活跃临时令牌列表
     */
    public static List<String> getTempTokenList(Object value) {
        if (value == null) {
            throw new IllegalArgumentException("查询临时令牌反向索引失败：载荷 (value) 不能为空");
        }
        if (value instanceof CharSequence cs && cs.toString().isBlank()) {
            throw new IllegalArgumentException("查询临时令牌反向索引失败：字符串载荷不能为空白");
        }
        String rawPayload = (value instanceof CharSequence cs) ? cs.toString() : JsonUtil.toJsonString(value);
        try {
            List<String> tokens = SaTempUtil.getTempTokenList(rawPayload);
            return tokens != null ? tokens : Collections.emptyList();
        } catch (Exception ex) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR, "查询临时令牌反向索引失败: " + ex.getMessage(), ex);
        }
    }

    /**
     * 解析临时业务令牌并还原为原始字符串载荷
     *
     * @param token 临时业务令牌凭据
     * @return 原始字符串载荷；若令牌已过期或不存在则返回 null
     */
    public static String parseTempToken(String token) {
        String normalizedToken = validateToken(token, "解析临时令牌");
        try {
            Object raw = SaTempUtil.parseToken(normalizedToken);
            if (raw == null) {
                return null;
            }
            return (raw instanceof String str) ? str : String.valueOf(raw);
        } catch (Exception ex) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR, "解析临时业务令牌失败: " + ex.getMessage(), ex);
        }
    }

    /**
     * 解析临时业务令牌并还原为目标强类型对象（支持 String 直返与 POJO 反序列化）
     *
     * @param token 临时业务令牌凭据
     * @param clazz 目标反序列化类型 Class，不能为 null
     * @param <T>   目标返回类型泛型
     * @return 强类型对象实例；若令牌已过期或不存在则返回 null
     */
    public static <T> T parseTempToken(String token, Class<T> clazz) {
        String normalizedToken = validateToken(token, "解析临时令牌");
        if (clazz == null) {
            throw new IllegalArgumentException("解析临时令牌失败：目标类型 (clazz) 不能为 null");
        }
        Object raw;
        try {
            raw = SaTempUtil.parseToken(normalizedToken);
        } catch (Exception ex) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR, "解析临时业务令牌失败: " + ex.getMessage(), ex);
        }
        if (raw == null) {
            return null;
        }
        if (String.class.equals(clazz) || CharSequence.class.equals(clazz)) {
            return clazz.cast(raw instanceof String str ? str : String.valueOf(raw));
        }
        if (clazz.isInstance(raw)) {
            return clazz.cast(raw);
        }
        String rawJson = String.valueOf(raw);
        try {
            return JsonUtil.parseObject(rawJson, clazz);
        } catch (Exception ex) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST,
                    "临时令牌载荷反序列化为 " + clazz.getSimpleName() + " 失败: " + ex.getMessage(), ex);
        }
    }

    /**
     * 解析临时业务令牌并反序列化为复杂泛型对象（如 {@code List<T>}、{@code Map<String, Object>}）
     *
     * @param token         临时业务令牌凭据
     * @param typeReference Jackson 泛型类型引用，不能为 null
     * @param <T>           目标返回类型泛型
     * @return 强类型对象实例；若令牌已过期或不存在则返回 null
     */
    public static <T> T parseTempToken(String token, TypeReference<T> typeReference) {
        String normalizedToken = validateToken(token, "解析临时令牌");
        if (typeReference == null) {
            throw new IllegalArgumentException("解析临时令牌失败：目标泛型引用 (typeReference) 不能为 null");
        }
        Object raw;
        try {
            raw = SaTempUtil.parseToken(normalizedToken);
        } catch (Exception ex) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR, "解析临时业务令牌失败: " + ex.getMessage(), ex);
        }
        if (raw == null) {
            return null;
        }
        String rawJson = raw instanceof String str ? str : String.valueOf(raw);
        try {
            return JsonUtil.parseObject(rawJson, typeReference);
        } catch (Exception ex) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST,
                    "临时令牌载荷反序列化为目标泛型失败: " + ex.getMessage(), ex);
        }
    }

    /**
     * 查询临时业务令牌剩余有效时间（秒）
     *
     * @param token 临时业务令牌凭据
     * @return 剩余有效秒数；已过期或不存在时返回 -2（或非正数）
     */
    public static long getTempTokenTimeout(String token) {
        String normalizedToken = validateToken(token, "查询临时令牌有效期");
        try {
            return SaTempUtil.getTimeout(normalizedToken);
        } catch (Exception ex) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR, "查询临时令牌有效期失败: " + ex.getMessage(), ex);
        }
    }

    /**
     * 主动销毁临时业务令牌（实现阅后即焚一次性消费闭环）
     *
     * @param token 待销毁的临时业务令牌凭据
     */
    public static void deleteTempToken(String token) {
        String normalizedToken = validateToken(token, "销毁临时令牌");
        try {
            SaTempUtil.deleteToken(normalizedToken);
        } catch (Exception ex) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR, "销毁临时业务令牌失败: " + ex.getMessage(), ex);
        }
    }

    /**
     * 单次原子消费临时业务令牌并还原为原始字符串载荷（读取与删除在同一原子操作内完成，并发仅首次成功）
     * <p>当底层装配 {@code SaTokenRedisDao} 或注入 Redis 消费适配器时，通过 Redis Lua {@code GET + DEL} 原子执行；
     * 非 Redis 内存 DAO 环境下采用 64 分段 {@link ReentrantLock} 保证进程内并发安全且零虚拟线程 Pinning。</p>
     *
     * @param token 临时业务令牌凭据
     * @return 原始字符串载荷；若令牌不存在、已过期或已被并发消费则返回 {@code null}
     */
    public static String consumeTempToken(String token) {
        String normalizedToken = validateToken(token, "原子消费临时令牌");
        Object raw = consumeRaw(normalizedToken);
        if (raw == null) {
            return null;
        }
        return (raw instanceof String str) ? str : String.valueOf(raw);
    }

    /**
     * 单次原子消费临时业务令牌并还原为目标强类型对象（支持 {@link String} 直返与 POJO 反序列化，并发仅首次成功）
     * <p>入参校验失败（如 {@code clazz == null}）将在消费前立即 Fail-Fast 抛出异常，绝不误销毁合法令牌。</p>
     *
     * @param token 临时业务令牌凭据
     * @param clazz 目标反序列化类型 Class，不能为 {@code null}
     * @param <T>   目标返回类型泛型
     * @return 强类型对象实例；若令牌不存在、已过期或已被其他请求消费则返回 {@code null}
     */
    public static <T> T consumeTempToken(String token, Class<T> clazz) {
        String normalizedToken = validateToken(token, "原子消费临时令牌");
        if (clazz == null) {
            throw new IllegalArgumentException("原子消费临时令牌失败：目标类型 (clazz) 不能为 null");
        }
        Object raw = consumeRaw(normalizedToken);
        if (raw == null) {
            return null;
        }
        if (String.class.equals(clazz) || CharSequence.class.equals(clazz)) {
            return clazz.cast(raw instanceof String str ? str : String.valueOf(raw));
        }
        if (clazz.isInstance(raw)) {
            return clazz.cast(raw);
        }
        String rawJson = String.valueOf(raw);
        try {
            return JsonUtil.parseObject(rawJson, clazz);
        } catch (Exception ex) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST,
                    "临时令牌载荷反序列化为 " + clazz.getSimpleName() + " 失败: " + ex.getMessage(), ex);
        }
    }

    /**
     * 单次原子消费临时业务令牌并反序列化为复杂泛型对象（入参校验失败先 Fail-Fast，绝不误销毁合法令牌）
     *
     * @param token         临时业务令牌凭据
     * @param typeReference Jackson 泛型类型引用，不能为 {@code null}
     * @param <T>           目标返回类型泛型
     * @return 强类型对象实例；若令牌不存在、已过期或已被其他请求消费则返回 {@code null}
     */
    public static <T> T consumeTempToken(String token, TypeReference<T> typeReference) {
        String normalizedToken = validateToken(token, "原子消费临时令牌");
        if (typeReference == null) {
            throw new IllegalArgumentException("原子消费临时令牌失败：目标泛型引用 (typeReference) 不能为 null");
        }
        Object raw = consumeRaw(normalizedToken);
        if (raw == null) {
            return null;
        }
        String rawJson = raw instanceof String str ? str : String.valueOf(raw);
        try {
            return JsonUtil.parseObject(rawJson, typeReference);
        } catch (Exception ex) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST,
                    "临时令牌载荷反序列化为目标泛型失败: " + ex.getMessage(), ex);
        }
    }

    private static Object consumeRaw(String normalizedToken) {
        try {
            SaTokenDao dao = SaManager.getSaTokenDao();
            String saveKey = SaManager.getSaTempTemplate().splicingTempTokenSaveKey(normalizedToken);

            // 1. 分布式 Redis 模式：通过 Lua 脚本原子执行 GET + DEL
            if (REDIS_SUPPORT_PRESENT && TempTokenRedisSupport.isSaTokenRedisDao(dao)) {
                String serialized = TempTokenRedisSupport.getAndDeleteFromDao(dao, saveKey);
                return serialized == null ? null : deserializeSaTokenValue(serialized);
            }
            UnaryOperator<String> adapter = redisConsumeAdapter;
            if (adapter != null && !(dao instanceof SaTokenDaoDefaultImpl)) {
                String serialized = adapter.apply(saveKey);
                return serialized == null ? null : deserializeSaTokenValue(serialized);
            }

            // 2. 非 Redis 内存 DAO 模式：64 分段 ReentrantLock 原子读取并删除（防并发双花与虚拟线程 Pinning）
            ReentrantLock lock = CONSUME_LOCKS[Math.floorMod(normalizedToken.hashCode(), CONSUME_LOCK_STRIPES)];
            lock.lock();
            try {
                Object raw = SaTempUtil.parseToken(normalizedToken);
                if (raw == null) {
                    return null;
                }
                SaTempUtil.deleteToken(normalizedToken);
                return raw;
            } finally {
                if (lock.isHeldByCurrentThread()) {
                    lock.unlock();
                }
            }
        } catch (BusinessException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "原子消费临时业务令牌失败: " + ex.getMessage(), ex);
        }
    }

    private static Object deserializeSaTokenValue(String rawStored) {
        if (rawStored == null) {
            return null;
        }
        try {
            Object deserialized = SaManager.getSaSerializerTemplate().stringToObject(rawStored);
            return deserialized != null ? deserialized : rawStored;
        } catch (Exception ignored) {
            // 测试桩或直接写入的纯字符串/JSON 场景兼容回退
            return rawStored;
        }
    }

    private static String validateToken(String token, String action) {
        if (token == null || token.isBlank()) {
            throw new IllegalArgumentException(action + "失败：token 不能为空");
        }
        return token.trim();
    }

    static long validatePositiveDurationSeconds(Duration timeout, String action) {
        if (timeout == null) {
            throw new IllegalArgumentException(action + "失败：有效期 (timeout) 不能为空");
        }
        if (timeout.isZero() || timeout.isNegative() || timeout.toSeconds() <= 0) {
            throw new IllegalArgumentException(action + "失败：有效期 (timeout) 必须为正数且不少于 1 秒: " + timeout);
        }
        return timeout.toSeconds();
    }
}
