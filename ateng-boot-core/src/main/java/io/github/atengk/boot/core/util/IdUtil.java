package io.github.atengk.boot.core.util;

import io.github.atengk.boot.core.id.Snowflake;
import io.github.atengk.boot.core.id.SnowflakeIdInfo;

import java.security.SecureRandom;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 分布式与高性能唯一 ID 生成门面工具类
 * 基于 Zero-Bloat 原则提供高并发雪花算法发号器、RFC 9562 时间有序 UUIDv7、高性能无锁 UUID、纯原生轻量短 ID (NanoId) 及 Base62 短码编解码
 *
 * @author Ateng
 * @since 2026-10-16
 */
public final class IdUtil {

    /**
     * 惰性持有默认自适应雪花发号器，避免仅调用 UUID / Base62 / NanoId 等纯工具方法时提前触发物理网卡扫描 I/O
     */
    private static final class DefaultSnowflakeHolder {
        private static final Snowflake INSTANCE = new Snowflake();
    }

    /**
     * 容器受管或外部显式注入的活动雪花发号器实例（为 null 时平滑回退至惰性默认实例）
     */
    private static final AtomicReference<Snowflake> CUSTOM_SNOWFLAKE = new AtomicReference<>();

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final ReentrantLock UUID_V7_LOCK = new ReentrantLock();
    private static long lastUuidV7Millis = -1L;
    private static int lastUuidV7Seq = 0;

    private static final char[] HEX_DIGITS = "0123456789abcdef".toCharArray();

    /**
     * 内部不可变 NanoId 默认字符集（防外部篡改 {@link #DEFAULT_NANO_ID_ALPHABET} 污染全局行为）
     */
    private static final char[] INTERNAL_NANO_ID_ALPHABET =
            "_-0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ".toCharArray();

    /**
     * 默认 NanoId 字符集字符串常量（URL 安全字符：A-Za-z0-9_-）
     */
    public static final String DEFAULT_NANO_ID_ALPHABET_STR =
            "_-0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ";

    /**
     * 默认 NanoId 字符集（向后兼容保留，内部方法不依赖该可变数组，建议使用 {@link #DEFAULT_NANO_ID_ALPHABET_STR}）
     */
    public static final char[] DEFAULT_NANO_ID_ALPHABET = INTERNAL_NANO_ID_ALPHABET.clone();

    /**
     * 默认 NanoId 长度（21 字符）
     */
    public static final int DEFAULT_NANO_ID_SIZE = 21;

    private IdUtil() {
        throw new UnsupportedOperationException("IdUtil is a utility class and cannot be instantiated");
    }

    // ==================== Snowflake 雪花算法发号门面 ====================

    /**
     * 显式设置当前全局活动的雪花发号器实例（通常由 Spring 自动配置自动桥接注入，亦支持手动覆盖）
     *
     * @param snowflake 待注入的 Snowflake 发号器实例（不可为 null）
     */
    public static void setSnowflake(Snowflake snowflake) {
        BusinessAssert.notNull(snowflake, "Snowflake 实例不能为空");
        CUSTOM_SNOWFLAKE.set(snowflake);
    }

    /**
     * 重置全局活动雪花发号器，恢复为内建自适应默认实例（用于测试隔离或生命周期清理）
     */
    public static void resetSnowflake() {
        CUSTOM_SNOWFLAKE.set(null);
    }

    /**
     * 原子 CAS 条件解绑：仅当当前全局活动实例与预期引用完全相同时才重置为默认实例，杜绝多容器并发启停误解绑
     *
     * @param expected 期望解绑的 Snowflake 实例引用
     * @return 若原子解绑成功返回 true，否则返回 false
     */
    public static boolean resetSnowflakeIfSame(Snowflake expected) {
        return expected != null && CUSTOM_SNOWFLAKE.compareAndSet(expected, null);
    }

    private static Snowflake activeSnowflake() {
        Snowflake current = CUSTOM_SNOWFLAKE.get();
        return current != null ? current : DefaultSnowflakeHolder.INSTANCE;
    }

    /**
     * 获取当前全局活动的雪花发号器实例（优先返回容器注入实例，否则回退为默认自适应实例）
     *
     * @return 当前活动的 Snowflake 实例
     */
    public static Snowflake getSnowflake() {
        return activeSnowflake();
    }

    /**
     * 创建独立的雪花发号器实例（使用默认 2026 纪元）
     *
     * @param workerId     工作节点 ID (0~31)
     * @param datacenterId 数据中心 ID (0~31)
     * @return 独立的 Snowflake 实例
     */
    public static Snowflake createSnowflake(long workerId, long datacenterId) {
        return new Snowflake(workerId, datacenterId);
    }

    /**
     * 创建独立的雪花发号器实例（指定自定义纪元）
     *
     * @param workerId     工作节点 ID (0~31)
     * @param datacenterId 数据中心 ID (0~31)
     * @param epoch        基准时间戳（毫秒）
     * @return 独立的 Snowflake 实例
     */
    public static Snowflake createSnowflake(long workerId, long datacenterId, long epoch) {
        return new Snowflake(workerId, datacenterId, epoch);
    }

    /**
     * 基于当前活动雪花发号器获取下一个长整型唯一 ID
     *
     * @return 64 位全局唯一递增雪花 ID
     */
    public static long getSnowflakeNextId() {
        return activeSnowflake().nextId();
    }

    /**
     * 基于当前活动雪花发号器获取下一个长整型唯一 ID（{@link #getSnowflakeNextId()} 的便捷别名）
     *
     * @return 64 位全局唯一递增雪花 ID
     */
    public static long nextId() {
        return activeSnowflake().nextId();
    }

    /**
     * 基于当前活动雪花发号器获取下一个字符串形式的唯一 ID
     *
     * @return 字符串形式的全局唯一雪花 ID
     */
    public static String getSnowflakeNextIdStr() {
        return activeSnowflake().nextIdStr();
    }

    /**
     * 基于当前活动雪花发号器获取下一个字符串形式的唯一 ID（{@link #getSnowflakeNextIdStr()} 的便捷别名）
     *
     * @return 字符串形式的全局唯一雪花 ID
     */
    public static String nextIdStr() {
        return activeSnowflake().nextIdStr();
    }

    /**
     * 基于当前活动雪花发号器反解雪花 ID 结构化信息（同步继承容器自定义基准纪元）
     *
     * @param id 待反解的雪花长整型 ID
     * @return 包含发号时间戳、Instant、LocalDateTime、数据中心、节点与序列号的结构化信息
     */
    public static SnowflakeIdInfo parseSnowflake(long id) {
        return activeSnowflake().parse(id);
    }

    // ==================== 高性能 UUID 门面 ====================

    /**
     * 获取基于 ThreadLocalRandom 的高性能 32 位无横线 UUID（去除了 '-' 符号）
     * 规避传统 SecureRandom 在高并发下的锁竞争与正则 replace 的内存拷贝开销
     *
     * @return 32 位小写 16 进制 UUID 字符串
     */
    public static String fastSimpleUUID() {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        long msb = (random.nextLong() & ~0x000000000000F000L) | 0x0000000000004000L; // RFC 4122 Version 4
        long lsb = (random.nextLong() & ~0xC000000000000000L) | 0x8000000000000000L; // IETF Variant
        return formatUuid(msb, lsb, false);
    }

    /**
     * 获取基于 ThreadLocalRandom 的高性能 36 位标准 UUID（包含 '-' 符号）
     * 遵循 RFC 4122 Version 4 规范，避免多线程全局锁瓶颈
     *
     * @return 36 位标准格式 UUID 字符串
     */
    public static String fastUUID() {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        long msb = (random.nextLong() & ~0x000000000000F000L) | 0x0000000000004000L; // Version 4
        long lsb = (random.nextLong() & ~0xC000000000000000L) | 0x8000000000000000L; // IETF Variant
        return formatUuid(msb, lsb, true);
    }

    /**
     * 获取原生标准安全随机 UUID（包含 '-' 符号，基于 SecureRandom）
     *
     * @return 36 位标准格式 UUID
     */
    public static String randomUUID() {
        return UUID.randomUUID().toString();
    }

    /**
     * 获取原生标准安全随机 32 位无横线 UUID（基于 SecureRandom，零正则替换分配）
     *
     * @return 32 位无横线 UUID
     */
    public static String simpleUUID() {
        UUID uuid = UUID.randomUUID();
        return formatUuid(uuid.getMostSignificantBits(), uuid.getLeastSignificantBits(), false);
    }

    /**
     * 生成遵循 RFC 9562 规范的 36 位时间有序 UUIDv7（48-bit 毫秒时间戳 + 12-bit 同毫秒单调递增序列 + 62-bit 安全随机尾）
     * 兼具全局唯一性、时间字典序单调递增性与 B+Tree 数据库主键聚簇索引友好性
     *
     * @return 36 位标准格式 UUIDv7 字符串（如 {@code 019b5342-9c10-7001-8abc-1234567890ef}）
     */
    public static String uuidV7() {
        return generateUuidV7(true);
    }

    /**
     * 生成遵循 RFC 9562 规范的 32 位无横线时间有序 UUIDv7
     *
     * @return 32 位小写十六进制 UUIDv7 字符串
     */
    public static String simpleUuidV7() {
        return generateUuidV7(false);
    }

    private static String generateUuidV7(boolean hyphenated) {
        long millis;
        int seq;
        UUID_V7_LOCK.lock();
        try {
            long now = System.currentTimeMillis();
            if (now > lastUuidV7Millis) {
                lastUuidV7Millis = now;
                lastUuidV7Seq = SECURE_RANDOM.nextInt(1 << 11); // 留出高位避免单毫秒快速回绕
            } else {
                lastUuidV7Seq++;
                if (lastUuidV7Seq > 0xFFF) {
                    lastUuidV7Millis++;
                    lastUuidV7Seq = 0;
                }
            }
            millis = lastUuidV7Millis;
            seq = lastUuidV7Seq;
        } finally {
            if (UUID_V7_LOCK.isHeldByCurrentThread()) {
                UUID_V7_LOCK.unlock();
            }
        }
        long randB = SECURE_RANDOM.nextLong();
        long msb = ((millis & 0xFFFFFFFFFFFFL) << 16)
                | 0x0000000000007000L // RFC 9562 Version 7
                | (seq & 0x0FFFL);
        long lsb = (randB & 0x3FFFFFFFFFFFFFFFL) | 0x8000000000000000L; // RFC 4122/9562 Variant 10
        return formatUuid(msb, lsb, hyphenated);
    }

    /**
     * 高性能无拷贝格式化 UUID 字符串
     *
     * @param msb          高 64 位
     * @param lsb          低 64 位
     * @param isHyphenated 是否包含横线
     * @return 格式化后的字符串
     */
    private static String formatUuid(long msb, long lsb, boolean isHyphenated) {
        if (isHyphenated) {
            char[] buf = new char[36];
            formatHex(buf, 0, 8, msb >>> 32);
            buf[8] = '-';
            formatHex(buf, 9, 4, (msb >>> 16) & 0xFFFF);
            buf[13] = '-';
            formatHex(buf, 14, 4, msb & 0xFFFF);
            buf[18] = '-';
            formatHex(buf, 19, 4, lsb >>> 48);
            buf[23] = '-';
            formatHex(buf, 24, 12, lsb & 0xFFFFFFFFFFFFL);
            return new String(buf);
        } else {
            char[] buf = new char[32];
            formatHex(buf, 0, 16, msb);
            formatHex(buf, 16, 16, lsb);
            return new String(buf);
        }
    }

    private static void formatHex(char[] buf, int offset, int length, long val) {
        for (int i = offset + length - 1; i >= offset; i--) {
            buf[i] = HEX_DIGITS[(int) (val & 0x0F)];
            val >>>= 4;
        }
    }

    // ==================== 纯原生轻量短 ID (NanoId) 门面 ====================

    /**
     * 获取默认 21 位 URL 安全短 ID（NanoId，基于 ThreadLocalRandom，适合普通展示短码；安全令牌/邀请码请使用 {@link #secureNanoId()}）
     *
     * @return 21 位短 ID 字符串
     */
    public static String nanoId() {
        return nanoId(DEFAULT_NANO_ID_SIZE, INTERNAL_NANO_ID_ALPHABET);
    }

    /**
     * 获取指定长度的 URL 安全短 ID（基于 ThreadLocalRandom；安全凭据请使用 {@link #secureNanoId(int)}）
     *
     * @param size 期望长度
     * @return 指定长度的短 ID 字符串
     */
    public static String nanoId(int size) {
        return nanoId(size, INTERNAL_NANO_ID_ALPHABET);
    }

    /**
     * 获取密码学安全的默认 21 位 URL 安全短 ID（基于 {@link SecureRandom}，适合安全短链、邀请码与业务凭据）
     *
     * @return 21 位高熵安全 NanoId
     */
    public static String secureNanoId() {
        return secureNanoId(DEFAULT_NANO_ID_SIZE, INTERNAL_NANO_ID_ALPHABET);
    }

    /**
     * 获取密码学安全的指定长度 URL 安全短 ID（基于 {@link SecureRandom}）
     *
     * @param size 期望长度（必须大于 0）
     * @return 高熵安全 NanoId
     */
    public static String secureNanoId(int size) {
        return secureNanoId(size, INTERNAL_NANO_ID_ALPHABET);
    }

    /**
     * 获取密码学安全的自定义长度与字符集短 ID（基于 {@link SecureRandom}）
     *
     * @param size     期望长度（必须大于 0）
     * @param alphabet 候选字符集数组（不能为空）
     * @return 高熵安全 NanoId
     */
    public static String secureNanoId(int size, char[] alphabet) {
        if (size <= 0) {
            throw new IllegalArgumentException("Size must be greater than 0, current: " + size);
        }
        if (alphabet == null || alphabet.length == 0) {
            throw new IllegalArgumentException("Alphabet must not be null or empty");
        }
        char[] chars = new char[size];
        int alphabetLen = alphabet.length;
        for (int i = 0; i < size; i++) {
            chars[i] = alphabet[SECURE_RANDOM.nextInt(alphabetLen)];
        }
        return new String(chars);
    }

    /**
     * 获取指定长度与字符集的自定义短 ID
     *
     * @param size     期望长度（必须大于 0）
     * @param alphabet 字符集候选数组（不能为空）
     * @return 自定义短 ID 字符串
     */
    public static String nanoId(int size, char[] alphabet) {
        if (size <= 0) {
            throw new IllegalArgumentException("Size must be greater than 0, current: " + size);
        }
        if (alphabet == null || alphabet.length == 0) {
            throw new IllegalArgumentException("Alphabet must not be null or empty");
        }
        ThreadLocalRandom random = ThreadLocalRandom.current();
        char[] chars = new char[size];
        int alphabetLen = alphabet.length;
        for (int i = 0; i < size; i++) {
            chars[i] = alphabet[random.nextInt(alphabetLen)];
        }
        return new String(chars);
    }

    // ==================== 纯原生零依赖无锁 Base62 短码编解码门面 ====================

    /**
     * 标准 Base62 字符集（0-9, A-Z, a-z）
     */
    private static final char[] BASE62_CHARS =
            "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz".toCharArray();

    /**
     * Base62 ASCII 解码速查表（-1 表示非法字符）
     */
    private static final byte[] BASE62_DECODE_TABLE = new byte[128];

    static {
        Arrays.fill(BASE62_DECODE_TABLE, (byte) -1);
        for (int i = 0; i < BASE62_CHARS.length; i++) {
            BASE62_DECODE_TABLE[BASE62_CHARS[i]] = (byte) i;
        }
    }

    /**
     * 将 64 位长整型数值进行无损 Base62 短码编码（支持负数安全与边界值 0、Long.MAX_VALUE、Long.MIN_VALUE）
     * 针对雪花 ID（约 18~19 位十进制）可压缩至 10~11 位紧凑短码，天然 URL 安全且无锁高吞吐
     *
     * @param id 64 位长整型数值
     * @return 紧凑的 Base62 短码字符串
     */
    public static String toBase62(long id) {
        if (id == 0) {
            return "0";
        }
        boolean negative = id < 0;
        char[] buf = new char[13]; // 64位数值在 62 进制下最多 11 位，加负号最多 12 位
        int charPos = buf.length;
        if (!negative) {
            long temp = id;
            while (temp > 0) {
                buf[--charPos] = BASE62_CHARS[(int) (temp % 62)];
                temp /= 62;
            }
        } else {
            long temp = id;
            while (temp < 0) {
                buf[--charPos] = BASE62_CHARS[(int) -(temp % 62)];
                temp /= 62;
            }
            buf[--charPos] = '-';
        }
        return new String(buf, charPos, buf.length - charPos);
    }

    /**
     * 将 Base62 短码字符串解码还原为 64 位长整型数值
     *
     * @param base62 Base62 短码字符串（不可为空白）
     * @return 还原后的 64 位长整型数值
     * @throws IllegalArgumentException 当输入为 null、空白或包含非法字符时抛出
     * @throws ArithmeticException      当数值超出 64 位长整型上下限溢出时抛出
     */
    public static long fromBase62(String base62) {
        if (base62 == null || base62.isBlank()) {
            throw new IllegalArgumentException("Base62 string must not be null or blank");
        }
        int len = base62.length();
        int i = 0;
        boolean negative = false;
        char firstChar = base62.charAt(0);
        if (firstChar == '-') {
            negative = true;
            i = 1;
            if (len == 1) {
                throw new IllegalArgumentException("Invalid Base62 string: " + base62);
            }
        }
        long result = 0;
        for (; i < len; i++) {
            char c = base62.charAt(i);
            if (c >= 128) {
                throw new IllegalArgumentException("Invalid Base62 character: " + c);
            }
            int digit = BASE62_DECODE_TABLE[c];
            if (digit < 0) {
                throw new IllegalArgumentException("Invalid Base62 character: " + c);
            }
            // 溢出检查（负数计算）
            if (result < (Long.MIN_VALUE + digit) / 62) {
                throw new ArithmeticException("Base62 string causes 64-bit integer overflow: " + base62);
            }
            result = result * 62 - digit;
        }
        if (!negative) {
            if (result == Long.MIN_VALUE) {
                throw new ArithmeticException("Base62 string causes 64-bit integer overflow: " + base62);
            }
            return -result;
        }
        return result;
    }
}
