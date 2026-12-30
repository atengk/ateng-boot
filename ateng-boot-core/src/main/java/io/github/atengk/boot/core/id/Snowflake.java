package io.github.atengk.boot.core.id;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.NetUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;

/**
 * 纯 JDK 17 原生 Twitter Snowflake 雪花算法发号引擎
 * 结构规范：1-bit 符号位 (0) + 41-bit 时间戳 + 5-bit 数据中心 ID (0~31) + 5-bit 工作节点 ID (0~31) + 12-bit 序列号 (0~4095)
 * 具备轻量 NTP 时钟回拨容忍（<= maxBackwardMs 等待追平，超限抛出 {@link BusinessException} 熔断）与 41 位时间戳上限防溢出守卫；
 * 支持四级自适应节点推导（系统属性/环境变量 -> 网卡完整 MAC + Hostname/PID 混合哈希 -> IP 哈希 -> 随机兜底）
 *
 * @author Ateng
 * @since 2026-10-16
 */
public class Snowflake {

    private static final Logger log = LoggerFactory.getLogger(Snowflake.class);

    /**
     * 框架默认基准时间戳（2026-01-01 00:00:00 UTC）
     * 41 位时间戳可支撑发号至 2095 年
     */
    public static final long DEFAULT_EPOCH = 1767225600000L;

    private static final long TIMESTAMP_BITS = 41L;
    private static final long MAX_TIMESTAMP_DELTA = (1L << TIMESTAMP_BITS) - 1L;
    private static final long WORKER_ID_BITS = 5L;
    private static final long DATACENTER_ID_BITS = 5L;
    private static final long MAX_WORKER_ID = -1L ^ (-1L << WORKER_ID_BITS); // 31
    private static final long MAX_DATACENTER_ID = -1L ^ (-1L << DATACENTER_ID_BITS); // 31
    private static final long SEQUENCE_BITS = 12L;

    private static final long WORKER_ID_SHIFT = SEQUENCE_BITS; // 12
    private static final long DATACENTER_ID_SHIFT = SEQUENCE_BITS + WORKER_ID_BITS; // 17
    private static final long TIMESTAMP_LEFT_SHIFT = SEQUENCE_BITS + WORKER_ID_BITS + DATACENTER_ID_BITS; // 22
    private static final long SEQUENCE_MASK = -1L ^ (-1L << SEQUENCE_BITS); // 4095

    /**
     * 默认最大允许时钟回拨容忍自旋时长（5 毫秒）
     */
    public static final long DEFAULT_MAX_BACKWARD_MS = 5L;

    private final long workerId;
    private final long datacenterId;
    private final long epoch;
    private final long maxBackwardMs;
    private final LongSupplier timeSupplier;

    private final ReentrantLock lock = new ReentrantLock();
    private long sequence = 0L;
    private long lastTimestamp = -1L;

    private record NodeIds(long workerId, long datacenterId) {}

    /**
     * 默认构造函数：自适应推导 workerId 与 datacenterId，采用框架默认基准时间戳与默认时钟回拨容忍阈值（5ms）
     */
    public Snowflake() {
        this(null, null, DEFAULT_EPOCH, DEFAULT_MAX_BACKWARD_MS);
    }

    private Snowflake(NodeIds nodeIds, long epoch, long maxBackwardMs) {
        this(nodeIds.workerId(), nodeIds.datacenterId(), epoch, maxBackwardMs, System::currentTimeMillis);
    }

    /**
     * 指定节点 ID 构造函数，采用框架默认基准时间戳与默认时钟回拨容忍阈值（5ms）
     *
     * @param workerId     工作节点 ID (0~31)
     * @param datacenterId 数据中心 ID (0~31)
     */
    public Snowflake(long workerId, long datacenterId) {
        this(workerId, datacenterId, DEFAULT_EPOCH, DEFAULT_MAX_BACKWARD_MS);
    }

    /**
     * 指定节点与基准时间戳构造函数，采用默认时钟回拨容忍阈值（5ms）
     *
     * @param workerId     工作节点 ID (0~31)
     * @param datacenterId 数据中心 ID (0~31)
     * @param epoch        基准时间戳（毫秒）
     */
    public Snowflake(long workerId, long datacenterId, long epoch) {
        this(workerId, datacenterId, epoch, DEFAULT_MAX_BACKWARD_MS);
    }

    /**
     * 全参构造函数（支持自定义时钟回拨容忍阈值）
     *
     * @param workerId      工作节点 ID (0~31，为 null 时自动推导)
     * @param datacenterId  数据中心 ID (0~31，为 null 时自动推导)
     * @param epoch         基准时间戳（毫秒）
     * @param maxBackwardMs 最大允许时钟回拨容忍自旋毫秒数
     */
    public Snowflake(Long workerId, Long datacenterId, long epoch, long maxBackwardMs) {
        this(deriveNodeIds(workerId, datacenterId), epoch, maxBackwardMs);
    }

    /**
     * 包级测试构造函数（支持时间生成器依赖注入，采用默认时钟回拨容忍阈值）
     *
     * @param workerId     工作节点 ID (0~31)
     * @param datacenterId 数据中心 ID (0~31)
     * @param epoch        基准时间戳（毫秒）
     * @param timeSupplier 毫秒时间生成器
     */
    Snowflake(long workerId, long datacenterId, long epoch, LongSupplier timeSupplier) {
        this(workerId, datacenterId, epoch, DEFAULT_MAX_BACKWARD_MS, timeSupplier);
    }

    /**
     * 包级全参测试构造函数（支持时间生成器与时钟回拨容忍阈值依赖注入）
     *
     * @param workerId      工作节点 ID (0~31)
     * @param datacenterId  数据中心 ID (0~31)
     * @param epoch         基准时间戳（毫秒）
     * @param maxBackwardMs 最大允许时钟回拨容忍自旋毫秒数
     * @param timeSupplier  毫秒时间生成器
     */
    Snowflake(long workerId, long datacenterId, long epoch, long maxBackwardMs, LongSupplier timeSupplier) {
        Objects.requireNonNull(timeSupplier, "timeSupplier 不能为空");
        if (workerId > MAX_WORKER_ID || workerId < 0) {
            throw new IllegalArgumentException(String.format("Worker ID can't be greater than %d or less than 0, current: %d", MAX_WORKER_ID, workerId));
        }
        if (datacenterId > MAX_DATACENTER_ID || datacenterId < 0) {
            throw new IllegalArgumentException(String.format("Datacenter ID can't be greater than %d or less than 0, current: %d", MAX_DATACENTER_ID, datacenterId));
        }
        if (epoch < 0) {
            throw new IllegalArgumentException("Epoch can't be negative, epoch: " + epoch);
        }
        long now = timeSupplier.getAsLong();
        if (epoch > now) {
            throw new IllegalArgumentException(String.format("Epoch can't be greater than current timestamp, epoch: %d", epoch));
        }
        if (now - epoch > MAX_TIMESTAMP_DELTA) {
            throw new IllegalArgumentException(String.format("Timestamp delta exceeds 41-bit Snowflake limit, epoch: %d", epoch));
        }
        if (maxBackwardMs < 0) {
            throw new IllegalArgumentException("maxBackwardMs 不能为负数");
        }
        this.workerId = workerId;
        this.datacenterId = datacenterId;
        this.epoch = epoch;
        this.maxBackwardMs = maxBackwardMs;
        this.timeSupplier = timeSupplier;
    }

    /**
     * 生成下一个全局唯一长整型雪花 ID（线程安全）
     * 内部使用 ReentrantLock 替代 synchronized，避免在极端时钟回拨休眠时产生虚拟线程 Carrier Thread Pinning
     *
     * @return 64 位全局唯一递增雪花 ID
     */
    public long nextId() {
        lock.lock();
        try {
            long timestamp = timeGen();

            // 1. 时钟回拨防御（在 maxBackwardMs 预算内循环等待追平，超限立即熔断）
            if (timestamp < lastTimestamp) {
                timestamp = waitForClockRecovery(lastTimestamp, timestamp);
            }

            // 2. 毫秒内序列递增与溢出处理
            if (lastTimestamp == timestamp) {
                sequence = (sequence + 1) & SEQUENCE_MASK;
                if (sequence == 0) {
                    timestamp = tilNextMillis(lastTimestamp);
                }
            } else {
                sequence = 0L;
            }

            long timestampDelta = timestamp - epoch;
            if (timestampDelta < 0 || timestampDelta > MAX_TIMESTAMP_DELTA) {
                throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                        "雪花算法 41 位时间戳区间已耗尽或越界，无法继续发号: delta=" + timestampDelta);
            }

            lastTimestamp = timestamp;

            // 3. 位运算拼装 64 位 ID
            return (timestampDelta << TIMESTAMP_LEFT_SHIFT)
                    | (datacenterId << DATACENTER_ID_SHIFT)
                    | (workerId << WORKER_ID_SHIFT)
                    | sequence;
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    /**
     * 生成下一个雪花 ID 的字符串形式
     *
     * @return 字符串形式的全局唯一雪花 ID
     */
    public String nextIdStr() {
        return Long.toString(nextId());
    }

    private long waitForClockRecovery(long targetTimestamp, long currentTimestamp) {
        long offset = targetTimestamp - currentTimestamp;
        if (offset > maxBackwardMs) {
            throwClockBackoffException(offset, null);
        }
        long deadlineNanos = System.nanoTime() + Math.max(1L, maxBackwardMs) * 1_000_000L;
        long ts = currentTimestamp;
        while (ts < targetTimestamp) {
            long remainingMs = targetTimestamp - ts;
            if (remainingMs > maxBackwardMs) {
                throwClockBackoffException(remainingMs, null);
            }
            long sleepMs = Math.min(remainingMs, 5L);
            try {
                Thread.sleep(Math.max(1L, sleepMs));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throwClockBackoffException(remainingMs, e);
            }
            ts = timeGen();
            if (ts < targetTimestamp && System.nanoTime() - deadlineNanos > 0L) {
                throwClockBackoffException(targetTimestamp - ts, null);
            }
        }
        return ts;
    }

    /**
     * 等待进入下一毫秒（内置时钟回拨防死循环守卫，避免 NTP 大幅回拨时持锁永久假死）
     *
     * @param lastTimestamp 上一次发号毫秒时间戳
     * @return 下一毫秒时间戳
     */
    private long tilNextMillis(long lastTimestamp) {
        long timestamp = timeGen();
        while (timestamp <= lastTimestamp) {
            if (timestamp < lastTimestamp) {
                timestamp = waitForClockRecovery(lastTimestamp, timestamp);
                if (timestamp > lastTimestamp) {
                    return timestamp;
                }
            }
            Thread.onSpinWait();
            timestamp = timeGen();
        }
        return timestamp;
    }

    /**
     * 获取当前系统毫秒时间
     *
     * @return 当前毫秒时间戳
     */
    private long timeGen() {
        return timeSupplier.getAsLong();
    }

    private void throwClockBackoffException(long offsetMs, Throwable cause) {
        String msg = String.format("Clock moved backwards. Refusing to generate id for %d milliseconds", offsetMs);
        if (cause != null) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR, msg, cause);
        }
        throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR, msg);
    }

    /**
     * 获取当前工作节点 ID
     *
     * @return 工作节点 ID (0~31)
     */
    public long getWorkerId() {
        return workerId;
    }

    /**
     * 获取当前数据中心 ID
     *
     * @return 数据中心 ID (0~31)
     */
    public long getDatacenterId() {
        return datacenterId;
    }

    /**
     * 获取当前基准时间戳
     *
     * @return 基准时间戳（毫秒）
     */
    public long getEpoch() {
        return epoch;
    }

    /**
     * 获取当前最大允许时钟回拨容忍时长（毫秒）
     *
     * @return 时钟回拨容忍毫秒数
     */
    public long getMaxBackwardMs() {
        return maxBackwardMs;
    }

    /**
     * 将雪花 ID 逆向反解为结构化不可变信息载体（采用当前实例的 epoch）
     *
     * @param id 待反解的雪花长整型 ID
     * @return 包含发号时间戳、Instant、LocalDateTime、数据中心、节点与序列号的结构化信息
     */
    public SnowflakeIdInfo parse(long id) {
        return parse(id, this.epoch);
    }

    // ==================== 静态工具与位段解析方法 ====================

    /**
     * 将雪花 ID 逆向反解为结构化不可变信息载体（指定基准时间戳 epoch）
     *
     * @param id    待反解的雪花长整型 ID
     * @param epoch 生成该 ID 所使用的基准时间戳（毫秒）
     * @return 包含发号时间戳、Instant、LocalDateTime、数据中心、节点与序列号的结构化信息
     */
    public static SnowflakeIdInfo parse(long id, long epoch) {
        if (id < 0) {
            throw new IllegalArgumentException("雪花 ID 不能为负数: " + id);
        }
        long timestamp = getTimestamp(id, epoch);
        long datacenterId = getDatacenterId(id);
        long workerId = getWorkerId(id);
        long sequence = getSequence(id);
        Instant instant = Instant.ofEpochMilli(timestamp);
        LocalDateTime dateTime = LocalDateTime.ofInstant(instant, ZoneId.systemDefault());
        return new SnowflakeIdInfo(id, timestamp, instant, dateTime, datacenterId, workerId, sequence, epoch);
    }

    /**
     * 从生成的雪花 ID 中反向解析发号时间戳（毫秒）
     *
     * @param id    雪花 ID（必须为非负数）
     * @param epoch 生成该 ID 所使用的基准时间戳（毫秒）
     * @return 发号毫秒时间戳
     */
    public static long getTimestamp(long id, long epoch) {
        if (id < 0) {
            throw new IllegalArgumentException("雪花 ID 不能为负数: " + id);
        }
        return (id >>> TIMESTAMP_LEFT_SHIFT) + epoch;
    }

    /**
     * 从生成的雪花 ID 中反向解析工作节点 ID
     *
     * @param id 雪花 ID
     * @return 工作节点 ID (0~31)
     */
    public static long getWorkerId(long id) {
        return (id >> WORKER_ID_SHIFT) & MAX_WORKER_ID;
    }

    /**
     * 从生成的雪花 ID 中反向解析数据中心 ID
     *
     * @param id 雪花 ID
     * @return 数据中心 ID (0~31)
     */
    public static long getDatacenterId(long id) {
        return (id >> DATACENTER_ID_SHIFT) & MAX_DATACENTER_ID;
    }

    /**
     * 从生成的雪花 ID 中反向解析毫秒内序列号
     *
     * @param id 雪花 ID
     * @return 序列号 (0~4095)
     */
    public static long getSequence(long id) {
        return id & SEQUENCE_MASK;
    }

    // ==================== 自适应四级节点推导实现 ====================

    /**
     * 一次性平滑推导 workerId 与 datacenterId (0~31)
     * 1. JVM 系统属性/环境变量 -> 2. 网卡 MAC 地址哈希 -> 3. 本机 IP 地址低位哈希 -> 4. 随机数兜底
     * 单次遍历网卡与 IP 解析，杜绝重复网络 I/O，并防御 Math.abs 绝对值负溢出
     *
     * @return 推导得到的节点 ID 载体
     */
    private static NodeIds deriveNodeIds(Long explicitWorkerId, Long explicitDatacenterId) {
        Long workerId = explicitWorkerId;
        Long datacenterId = explicitDatacenterId;
        if (workerId == null) {
            workerId = parseIdProperty("ateng.boot.core.snowflake.worker-id", "ATENG_BOOT_CORE_SNOWFLAKE_WORKER_ID", MAX_WORKER_ID);
            if (workerId == null) {
                workerId = parseIdProperty("ateng.boot.snowflake.worker-id", "ATENG_BOOT_SNOWFLAKE_WORKER_ID", MAX_WORKER_ID);
            }
        }
        if (datacenterId == null) {
            datacenterId = parseIdProperty("ateng.boot.core.snowflake.datacenter-id", "ATENG_BOOT_CORE_SNOWFLAKE_DATACENTER_ID", MAX_DATACENTER_ID);
            if (datacenterId == null) {
                datacenterId = parseIdProperty("ateng.boot.snowflake.datacenter-id", "ATENG_BOOT_SNOWFLAKE_DATACENTER_ID", MAX_DATACENTER_ID);
            }
        }
        if (workerId != null && datacenterId != null) {
            return new NodeIds(workerId, datacenterId);
        }

        long pid = currentProcessId();
        String hostName = resolveHostName();

        // 尝试从 NetUtil 受信物理网卡 MAC 地址推导（混合完整 6 字节 MAC、主机名与 PID，降低云/容器同 OUI 与同机多实例撞号概率）
        byte[] mac = NetUtil.getLocalMacBytes();
        if (mac.length > 0) {
            if (workerId == null) {
                int hash = fnv1aHash(mac);
                hash = mixInt(hash, Long.hashCode(pid));
                workerId = (long) ((hash & 0x7FFFFFFF) % (MAX_WORKER_ID + 1));
            }
            if (datacenterId == null) {
                int hash = fnv1aHash(mac);
                if (hostName != null) {
                    hash = mixInt(hash, fnv1aHash(hostName.getBytes(StandardCharsets.UTF_8)));
                }
                datacenterId = (long) ((hash & 0x7FFFFFFF) % (MAX_DATACENTER_ID + 1));
            }
        }

        // 尝试从 NetUtil 受信本机内网非回环 IPv4 推导（同步混入 PID / Hostname）
        if (workerId == null || datacenterId == null) {
            try {
                String localIpv4 = NetUtil.getLocalIpv4();
                if (localIpv4 != null && !NetUtil.LOCALHOST_IPV4.equals(localIpv4)) {
                    byte[] address = InetAddress.getByName(localIpv4).getAddress();
                    if (address != null && address.length > 0) {
                        if (workerId == null) {
                            int seed = mixInt(fnv1aHash(address), Long.hashCode(pid));
                            workerId = (long) ((seed & 0x7FFFFFFF) % (MAX_WORKER_ID + 1));
                        }
                        if (datacenterId == null) {
                            int dcSeed = address.length >= 2 ? (address[address.length - 2] & 0xFF) : (address[0] & 0xFF);
                            if (hostName != null) {
                                dcSeed = mixInt(dcSeed, fnv1aHash(hostName.getBytes(StandardCharsets.UTF_8)));
                            }
                            datacenterId = (long) ((dcSeed & 0x7FFFFFFF) % (MAX_DATACENTER_ID + 1));
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }

        // 随机兜底
        if (workerId == null) {
            workerId = ThreadLocalRandom.current().nextLong(MAX_WORKER_ID + 1);
            log.warn("无法从环境变量、网卡 MAC 或本机 IP 推导 workerId，降级采用随机兜底值: {}", workerId);
        }
        if (datacenterId == null) {
            datacenterId = ThreadLocalRandom.current().nextLong(MAX_DATACENTER_ID + 1);
            log.warn("无法从环境变量、网卡 MAC 或本机 IP 推导 datacenterId，降级采用随机兜底值: {}", datacenterId);
        }

        return new NodeIds(workerId, datacenterId);
    }

    private static long currentProcessId() {
        try {
            return ProcessHandle.current().pid();
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    private static String resolveHostName() {
        String envHost = System.getenv("HOSTNAME");
        if (envHost != null && !envHost.isBlank()) {
            return envHost.trim();
        }
        String computerName = System.getenv("COMPUTERNAME");
        if (computerName != null && !computerName.isBlank()) {
            return computerName.trim();
        }
        return null;
    }

    private static int fnv1aHash(byte[] data) {
        int hash = 0x811c9dc5;
        for (byte b : data) {
            hash ^= (b & 0xFF);
            hash *= 0x01000193;
        }
        return hash;
    }

    private static int mixInt(int a, int b) {
        int h = a ^ (b + 0x9e3779b9 + (a << 6) + (a >>> 2));
        h ^= (h >>> 16);
        return h;
    }

    private static Long parseIdProperty(String sysProp, String envProp, long maxId) {
        String prop = System.getProperty(sysProp);
        String source = sysProp;
        if (prop == null || prop.isBlank()) {
            prop = System.getenv(envProp);
            source = envProp;
        }
        if (prop != null && !prop.isBlank()) {
            try {
                long id = Long.parseLong(prop.trim());
                if (id >= 0 && id <= maxId) {
                    return id;
                }
                log.warn("ateng-boot: 雪花节点配置 [{}={}] 超出合法范围 [0, {}]，将自动回退推导", source, prop, maxId);
            } catch (NumberFormatException ignored) {
                log.warn("ateng-boot: 雪花节点配置 [{}={}] 非合法整数，将自动回退推导", source, prop);
            }
        }
        return null;
    }
}
