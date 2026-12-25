package io.github.atengk.boot.core.util;

import io.github.atengk.boot.core.concurrent.ConcurrentLruCache;
import io.github.atengk.boot.core.constant.DatePattern;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.Month;
import java.time.Period;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.time.temporal.Temporal;
import java.time.temporal.TemporalAdjusters;
import java.util.Date;

/**
 * 纯 JDK 17 原生日期时间互转与跨度计算门面
 * 提供 LocalDateTime、LocalDate、Date 与时间戳三者无损互转，绑定系统时区，支持天首天尾与时间跨度计算
 *
 * @author Ateng
 * @since 2026-10-18
 */
public final class DateTimeUtil {

    /**
     * 毫秒精度天尾时间（23:59:59.999），避免 MySQL DATETIME(3)/TIMESTAMP 写入 999999999 纳秒时进位至次日 00:00:00
     */
    private static final LocalTime END_OF_DAY_MILLIS = LocalTime.of(23, 59, 59, 999_000_000);

    /**
     * 秒级精度天尾时间（23:59:59.000），避免 MySQL DATETIME(0) 写入微秒/纳秒时四舍五入进位至次日 00:00:00
     */
    private static final LocalTime END_OF_DAY_SECONDS = LocalTime.of(23, 59, 59, 0);

    /**
     * 自定义格式模式 DateTimeFormatter 有界缓存（避免热路径反复解析编译模式串）
     */
    private static final ConcurrentLruCache<String, DateTimeFormatter> FORMATTER_CACHE = new ConcurrentLruCache<>(128);

    private DateTimeUtil() {
    }

    /**
     * 动态获取当前 JVM 默认系统时区
     * <p>不在类加载阶段静态冻结，确保运行时或测试通过 {@code TimeZone.setDefault} / 系统环境初始化调整时区后实时生效。</p>
     *
     * @return 当前 JVM 默认系统时区
     */
    public static ZoneId getDefaultZoneId() {
        return ZoneId.systemDefault();
    }

    // ==================== 核心互转：Date / 时间戳 -> LocalDateTime / LocalDate ====================

    /**
     * 将 Date 转换为 LocalDateTime（采用系统默认时区）
     *
     * @param date 待转换 Date 对象
     * @return LocalDateTime 实例；入参为 null 时安全返回 null
     */
    public static LocalDateTime toLocalDateTime(Date date) {
        return toLocalDateTime(date, getDefaultZoneId());
    }

    /**
     * 将 Date 转换为 LocalDateTime（指定时区）
     *
     * @param date   待转换 Date 对象
     * @param zoneId 指定时区，为 null 时自动回退至系统默认时区
     * @return LocalDateTime 实例；入参为 null 时安全返回 null
     */
    public static LocalDateTime toLocalDateTime(Date date, ZoneId zoneId) {
        if (date == null) {
            return null;
        }
        return date.toInstant().atZone(obtainZoneId(zoneId)).toLocalDateTime();
    }

    /**
     * 将毫秒时间戳转换为 LocalDateTime（采用系统默认时区）
     *
     * @param epochMilli 毫秒时间戳
     * @return LocalDateTime 实例；入参为 null 时安全返回 null
     */
    public static LocalDateTime toLocalDateTime(Long epochMilli) {
        return toLocalDateTime(epochMilli, getDefaultZoneId());
    }

    /**
     * 将毫秒时间戳转换为 LocalDateTime（指定时区）
     *
     * @param epochMilli 毫秒时间戳
     * @param zoneId     指定时区，为 null 时自动回退至系统默认时区
     * @return LocalDateTime 实例；入参为 null 时安全返回 null
     */
    public static LocalDateTime toLocalDateTime(Long epochMilli, ZoneId zoneId) {
        if (epochMilli == null) {
            return null;
        }
        return Instant.ofEpochMilli(epochMilli).atZone(obtainZoneId(zoneId)).toLocalDateTime();
    }

    /**
     * 将 Instant 转换为 LocalDateTime（采用系统默认时区）
     *
     * @param instant 待转换 Instant 对象
     * @return LocalDateTime 实例；入参为 null 时安全返回 null
     */
    public static LocalDateTime toLocalDateTime(Instant instant) {
        return toLocalDateTime(instant, getDefaultZoneId());
    }

    /**
     * 将 Instant 转换为 LocalDateTime（指定时区）
     *
     * @param instant 待转换 Instant 对象
     * @param zoneId  指定时区，为 null 时自动回退至系统默认时区
     * @return LocalDateTime 实例；入参为 null 时安全返回 null
     */
    public static LocalDateTime toLocalDateTime(Instant instant, ZoneId zoneId) {
        if (instant == null) {
            return null;
        }
        return instant.atZone(obtainZoneId(zoneId)).toLocalDateTime();
    }

    /**
     * 将 Date 转换为 LocalDate（采用系统默认时区）
     *
     * @param date 待转换 Date 对象
     * @return LocalDate 实例；入参为 null 时安全返回 null
     */
    public static LocalDate toLocalDate(Date date) {
        return toLocalDate(date, getDefaultZoneId());
    }

    /**
     * 将 Date 转换为 LocalDate（指定时区）
     *
     * @param date   待转换 Date 对象
     * @param zoneId 指定时区，为 null 时自动回退至系统默认时区
     * @return LocalDate 实例；入参为 null 时安全返回 null
     */
    public static LocalDate toLocalDate(Date date, ZoneId zoneId) {
        if (date == null) {
            return null;
        }
        return date.toInstant().atZone(obtainZoneId(zoneId)).toLocalDate();
    }

    /**
     * 将毫秒时间戳转换为 LocalDate（采用系统默认时区）
     *
     * @param epochMilli 毫秒时间戳
     * @return LocalDate 实例；入参为 null 时安全返回 null
     */
    public static LocalDate toLocalDate(Long epochMilli) {
        return toLocalDate(epochMilli, getDefaultZoneId());
    }

    /**
     * 将毫秒时间戳转换为 LocalDate（指定时区）
     *
     * @param epochMilli 毫秒时间戳
     * @param zoneId     指定时区，为 null 时自动回退至系统默认时区
     * @return LocalDate 实例；入参为 null 时安全返回 null
     */
    public static LocalDate toLocalDate(Long epochMilli, ZoneId zoneId) {
        if (epochMilli == null) {
            return null;
        }
        return Instant.ofEpochMilli(epochMilli).atZone(obtainZoneId(zoneId)).toLocalDate();
    }

    // ==================== 核心互转：LocalDateTime / LocalDate -> Date / 时间戳 ====================

    /**
     * 将 LocalDateTime 转换为 Date（采用系统默认时区）
     *
     * @param localDateTime 待转换 LocalDateTime 对象
     * @return Date 实例；入参为 null 时安全返回 null
     */
    public static Date toDate(LocalDateTime localDateTime) {
        return toDate(localDateTime, getDefaultZoneId());
    }

    /**
     * 将 LocalDateTime 转换为 Date（指定时区）
     *
     * @param localDateTime 待转换 LocalDateTime 对象
     * @param zoneId        指定时区，为 null 时自动回退至系统默认时区
     * @return Date 实例；入参为 null 时安全返回 null
     */
    public static Date toDate(LocalDateTime localDateTime, ZoneId zoneId) {
        if (localDateTime == null) {
            return null;
        }
        return Date.from(localDateTime.atZone(obtainZoneId(zoneId)).toInstant());
    }

    /**
     * 将 LocalDate 转换为当天起始 00:00:00 的 Date（采用系统默认时区）
     *
     * @param localDate 待转换 LocalDate 对象
     * @return Date 实例；入参为 null 时安全返回 null
     */
    public static Date toDate(LocalDate localDate) {
        return toDate(localDate, getDefaultZoneId());
    }

    /**
     * 将 LocalDate 转换为当天起始 00:00:00 的 Date（指定时区）
     *
     * @param localDate 待转换 LocalDate 对象
     * @param zoneId    指定时区，为 null 时自动回退至系统默认时区
     * @return Date 实例；入参为 null 时安全返回 null
     */
    public static Date toDate(LocalDate localDate, ZoneId zoneId) {
        if (localDate == null) {
            return null;
        }
        return Date.from(localDate.atStartOfDay(obtainZoneId(zoneId)).toInstant());
    }

    /**
     * 将毫秒时间戳转换为 Date
     *
     * @param epochMilli 毫秒时间戳
     * @return Date 实例；入参为 null 时安全返回 null
     */
    public static Date toDate(Long epochMilli) {
        if (epochMilli == null) {
            return null;
        }
        return new Date(epochMilli);
    }

    /**
     * 将 Instant 转换为 Date
     *
     * @param instant 待转换 Instant 对象
     * @return Date 实例；入参为 null 时安全返回 null
     */
    public static Date toDate(Instant instant) {
        if (instant == null) {
            return null;
        }
        return Date.from(instant);
    }

    /**
     * 获取 LocalDateTime 对应的毫秒时间戳（采用系统默认时区）
     *
     * @param localDateTime 待转换 LocalDateTime 对象
     * @return 毫秒时间戳；入参为 null 时安全返回 null
     */
    public static Long toEpochMilli(LocalDateTime localDateTime) {
        return toEpochMilli(localDateTime, getDefaultZoneId());
    }

    /**
     * 获取 LocalDateTime 对应的毫秒时间戳（指定时区）
     *
     * @param localDateTime 待转换 LocalDateTime 对象
     * @param zoneId        指定时区，为 null 时自动回退至系统默认时区
     * @return 毫秒时间戳；入参为 null 时安全返回 null
     */
    public static Long toEpochMilli(LocalDateTime localDateTime, ZoneId zoneId) {
        if (localDateTime == null) {
            return null;
        }
        return localDateTime.atZone(obtainZoneId(zoneId)).toInstant().toEpochMilli();
    }

    /**
     * 获取 LocalDate 对应当天起始 00:00:00 的毫秒时间戳（采用系统默认时区）
     *
     * @param localDate 待转换 LocalDate 对象
     * @return 毫秒时间戳；入参为 null 时安全返回 null
     */
    public static Long toEpochMilli(LocalDate localDate) {
        return toEpochMilli(localDate, getDefaultZoneId());
    }

    /**
     * 获取 LocalDate 对应当天起始 00:00:00 的毫秒时间戳（指定时区）
     *
     * @param localDate 待转换 LocalDate 对象
     * @param zoneId    指定时区，为 null 时自动回退至系统默认时区
     * @return 毫秒时间戳；入参为 null 时安全返回 null
     */
    public static Long toEpochMilli(LocalDate localDate, ZoneId zoneId) {
        if (localDate == null) {
            return null;
        }
        return localDate.atStartOfDay(obtainZoneId(zoneId)).toInstant().toEpochMilli();
    }

    /**
     * 获取 Date 对应的毫秒时间戳
     *
     * @param date 待提取 Date 对象
     * @return 毫秒时间戳；入参为 null 时安全返回 null
     */
    public static Long toEpochMilli(Date date) {
        if (date == null) {
            return null;
        }
        return date.getTime();
    }

    /**
     * 获取 Instant 对应的毫秒时间戳
     *
     * @param instant 待提取 Instant 对象
     * @return 毫秒时间戳；入参为 null 时安全返回 null
     */
    public static Long toEpochMilli(Instant instant) {
        if (instant == null) {
            return null;
        }
        return instant.toEpochMilli();
    }

    /**
     * 将 LocalDateTime 转换为 Instant（采用系统默认时区）
     *
     * @param localDateTime 待转换 LocalDateTime 对象
     * @return Instant 实例；入参为 null 时安全返回 null
     */
    public static Instant toInstant(LocalDateTime localDateTime) {
        return toInstant(localDateTime, getDefaultZoneId());
    }

    /**
     * 将 LocalDateTime 转换为 Instant（指定时区）
     *
     * @param localDateTime 待转换 LocalDateTime 对象
     * @param zoneId        指定时区，为 null 时自动回退至系统默认时区
     * @return Instant 实例；入参为 null 时安全返回 null
     */
    public static Instant toInstant(LocalDateTime localDateTime, ZoneId zoneId) {
        if (localDateTime == null) {
            return null;
        }
        return localDateTime.atZone(obtainZoneId(zoneId)).toInstant();
    }

    /**
     * 将 Date 转换为 Instant
     *
     * @param date 待转换 Date 对象
     * @return Instant 实例；入参为 null 时安全返回 null
     */
    public static Instant toInstant(Date date) {
        if (date == null) {
            return null;
        }
        return date.toInstant();
    }

    /**
     * 将毫秒时间戳转换为 Instant
     *
     * @param epochMilli 毫秒时间戳
     * @return Instant 实例；入参为 null 时安全返回 null
     */
    public static Instant toInstant(Long epochMilli) {
        if (epochMilli == null) {
            return null;
        }
        return Instant.ofEpochMilli(epochMilli);
    }

    // ==================== 天首与天尾起止时间 ====================

    /**
     * 获取指定 LocalDateTime 所在天的起始时间（00:00:00.000000000）
     *
     * @param dateTime 指定时间
     * @return 当天起始时间；入参为 null 时安全返回 null
     */
    public static LocalDateTime beginOfDay(LocalDateTime dateTime) {
        if (dateTime == null) {
            return null;
        }
        return dateTime.with(LocalTime.MIN);
    }

    /**
     * 获取指定 LocalDateTime 所在天的结束时间（23:59:59.999999999）
     * <p>注意：若用于 MySQL {@code DATETIME(0)} 或 {@code DATETIME(3)} 区间查询条件，请优先使用
     * {@link #endOfDaySeconds(LocalDateTime)} 或 {@link #endOfDayMillis(LocalDateTime)} 避免数据库进位至次日 00:00:00。</p>
     *
     * @param dateTime 指定时间
     * @return 当天结束时间；入参为 null 时安全返回 null
     */
    public static LocalDateTime endOfDay(LocalDateTime dateTime) {
        if (dateTime == null) {
            return null;
        }
        return dateTime.with(LocalTime.MAX);
    }

    /**
     * 获取指定 LocalDateTime 所在天的毫秒精度结束时间（23:59:59.999）
     * <p>专用于 MySQL {@code DATETIME(3)}/{@code TIMESTAMP(3)} 等毫秒精度存储引擎，防止纳秒进位跨天。</p>
     *
     * @param dateTime 指定时间
     * @return 当天毫秒精度结束时间；入参为 null 时安全返回 null
     */
    public static LocalDateTime endOfDayMillis(LocalDateTime dateTime) {
        if (dateTime == null) {
            return null;
        }
        return dateTime.with(END_OF_DAY_MILLIS);
    }

    /**
     * 获取指定 LocalDateTime 所在天的秒级精度结束时间（23:59:59）
     * <p>专用于 MySQL {@code DATETIME(0)}/{@code TIMESTAMP} 等秒精度存储引擎，防止四舍五入进位跨天。</p>
     *
     * @param dateTime 指定时间
     * @return 当天秒级精度结束时间；入参为 null 时安全返回 null
     */
    public static LocalDateTime endOfDaySeconds(LocalDateTime dateTime) {
        if (dateTime == null) {
            return null;
        }
        return dateTime.with(END_OF_DAY_SECONDS);
    }

    /**
     * 获取指定 LocalDate 所在天的起始时间（00:00:00）
     *
     * @param date 指定日期
     * @return 当天起始时间；入参为 null 时安全返回 null
     */
    public static LocalDateTime beginOfDay(LocalDate date) {
        if (date == null) {
            return null;
        }
        return date.atStartOfDay();
    }

    /**
     * 获取指定 LocalDate 所在天的结束时间（23:59:59.999999999）
     *
     * @param date 指定日期
     * @return 当天结束时间；入参为 null 时安全返回 null
     */
    public static LocalDateTime endOfDay(LocalDate date) {
        if (date == null) {
            return null;
        }
        return date.atTime(LocalTime.MAX);
    }

    /**
     * 获取指定 LocalDate 所在天的毫秒精度结束时间（23:59:59.999）
     *
     * @param date 指定日期
     * @return 当天毫秒精度结束时间；入参为 null 时安全返回 null
     */
    public static LocalDateTime endOfDayMillis(LocalDate date) {
        if (date == null) {
            return null;
        }
        return date.atTime(END_OF_DAY_MILLIS);
    }

    /**
     * 获取指定 LocalDate 所在天的秒级精度结束时间（23:59:59）
     *
     * @param date 指定日期
     * @return 当天秒级精度结束时间；入参为 null 时安全返回 null
     */
    public static LocalDateTime endOfDaySeconds(LocalDate date) {
        if (date == null) {
            return null;
        }
        return date.atTime(END_OF_DAY_SECONDS);
    }

    /**
     * 获取指定 Date 所在天的起始时间 Date（采用系统默认时区）
     *
     * @param date 指定日期
     * @return 当天起始 Date；入参为 null 时安全返回 null
     */
    public static Date beginOfDay(Date date) {
        return beginOfDay(date, getDefaultZoneId());
    }

    /**
     * 获取指定 Date 所在天的起始时间 Date（指定时区）
     *
     * @param date   指定日期
     * @param zoneId 指定时区，为 null 时自动回退至系统默认时区
     * @return 当天起始 Date；入参为 null 时安全返回 null
     */
    public static Date beginOfDay(Date date, ZoneId zoneId) {
        if (date == null) {
            return null;
        }
        ZoneId zone = obtainZoneId(zoneId);
        LocalDateTime start = toLocalDateTime(date, zone).with(LocalTime.MIN);
        return toDate(start, zone);
    }

    /**
     * 获取指定 Date 所在天的结束时间 Date（采用系统默认时区）
     *
     * @param date 指定日期
     * @return 当天结束 Date；入参为 null 时安全返回 null
     */
    public static Date endOfDay(Date date) {
        return endOfDay(date, getDefaultZoneId());
    }

    /**
     * 获取指定 Date 所在天的结束时间 Date（指定时区）
     *
     * @param date   指定日期
     * @param zoneId 指定时区，为 null 时自动回退至系统默认时区
     * @return 当天结束 Date；入参为 null 时安全返回 null
     */
    public static Date endOfDay(Date date, ZoneId zoneId) {
        if (date == null) {
            return null;
        }
        ZoneId zone = obtainZoneId(zoneId);
        LocalDateTime end = toLocalDateTime(date, zone).with(LocalTime.MAX);
        return toDate(end, zone);
    }

    /**
     * 获取今天起始时间（00:00:00，采用系统默认时区）
     *
     * @return 今天的起始 LocalDateTime
     */
    public static LocalDateTime beginOfToday() {
        return beginOfToday(getDefaultZoneId());
    }

    /**
     * 获取指定时区下今天的起始时间（00:00:00）
     *
     * @param zoneId 指定时区，为 null 时自动回退至系统默认时区
     * @return 今天的起始 LocalDateTime
     */
    public static LocalDateTime beginOfToday(ZoneId zoneId) {
        return LocalDate.now(obtainZoneId(zoneId)).atStartOfDay();
    }

    /**
     * 获取今天结束时间（23:59:59.999999999，采用系统默认时区）
     *
     * @return 今天的结束 LocalDateTime
     */
    public static LocalDateTime endOfToday() {
        return endOfToday(getDefaultZoneId());
    }

    /**
     * 获取指定时区下今天的结束时间（23:59:59.999999999）
     *
     * @param zoneId 指定时区，为 null 时自动回退至系统默认时区
     * @return 今天的结束 LocalDateTime
     */
    public static LocalDateTime endOfToday(ZoneId zoneId) {
        return LocalDate.now(obtainZoneId(zoneId)).atTime(LocalTime.MAX);
    }

    /**
     * 获取今天起始时间的 Date 实例（采用系统默认时区）
     *
     * @return 今天的起始 Date
     */
    public static Date beginOfTodayDate() {
        ZoneId zone = getDefaultZoneId();
        return toDate(beginOfToday(zone), zone);
    }

    /**
     * 获取今天结束时间的 Date 实例（采用系统默认时区）
     *
     * @return 今天的结束 Date
     */
    public static Date endOfTodayDate() {
        ZoneId zone = getDefaultZoneId();
        return toDate(endOfToday(zone), zone);
    }

    // ==================== 周/月/季/年 起止边界 ====================

    /**
     * 获取指定日期所在自然周的起始日期（周一）
     *
     * @param date 指定日期
     * @return 所在周周一；入参为 null 时安全返回 null
     */
    public static LocalDate beginOfWeek(LocalDate date) {
        return date == null ? null : date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
    }

    /**
     * 获取指定日期所在自然周的结束日期（周日）
     *
     * @param date 指定日期
     * @return 所在周周日；入参为 null 时安全返回 null
     */
    public static LocalDate endOfWeek(LocalDate date) {
        return date == null ? null : date.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY));
    }

    /**
     * 获取指定时间所在自然周的起始时间（周一 00:00:00）
     *
     * @param dateTime 指定时间
     * @return 所在周起始时间；入参为 null 时安全返回 null
     */
    public static LocalDateTime beginOfWeek(LocalDateTime dateTime) {
        return dateTime == null ? null : dateTime.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).with(LocalTime.MIN);
    }

    /**
     * 获取指定时间所在自然周的结束时间（周日 23:59:59.999999999）
     *
     * @param dateTime 指定时间
     * @return 所在周结束时间；入参为 null 时安全返回 null
     */
    public static LocalDateTime endOfWeek(LocalDateTime dateTime) {
        return dateTime == null ? null : dateTime.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY)).with(LocalTime.MAX);
    }

    /**
     * 获取指定日期所在月份的首日
     *
     * @param date 指定日期
     * @return 当月 1 日；入参为 null 时安全返回 null
     */
    public static LocalDate beginOfMonth(LocalDate date) {
        return date == null ? null : date.with(TemporalAdjusters.firstDayOfMonth());
    }

    /**
     * 获取指定日期所在月份的末日
     *
     * @param date 指定日期
     * @return 当月最后一日；入参为 null 时安全返回 null
     */
    public static LocalDate endOfMonth(LocalDate date) {
        return date == null ? null : date.with(TemporalAdjusters.lastDayOfMonth());
    }

    /**
     * 获取指定时间所在月份的起始时间（当月 1 日 00:00:00）
     *
     * @param dateTime 指定时间
     * @return 当月起始时间；入参为 null 时安全返回 null
     */
    public static LocalDateTime beginOfMonth(LocalDateTime dateTime) {
        return dateTime == null ? null : dateTime.with(TemporalAdjusters.firstDayOfMonth()).with(LocalTime.MIN);
    }

    /**
     * 获取指定时间所在月份的结束时间（当月末日 23:59:59.999999999）
     *
     * @param dateTime 指定时间
     * @return 当月结束时间；入参为 null 时安全返回 null
     */
    public static LocalDateTime endOfMonth(LocalDateTime dateTime) {
        return dateTime == null ? null : dateTime.with(TemporalAdjusters.lastDayOfMonth()).with(LocalTime.MAX);
    }

    /**
     * 获取指定日期所在季度的首日
     *
     * @param date 指定日期
     * @return 所在季度第一天；入参为 null 时安全返回 null
     */
    public static LocalDate beginOfQuarter(LocalDate date) {
        if (date == null) {
            return null;
        }
        Month firstMonth = date.getMonth().firstMonthOfQuarter();
        return LocalDate.of(date.getYear(), firstMonth, 1);
    }

    /**
     * 获取指定日期所在季度的末日
     *
     * @param date 指定日期
     * @return 所在季度最后一天；入参为 null 时安全返回 null
     */
    public static LocalDate endOfQuarter(LocalDate date) {
        if (date == null) {
            return null;
        }
        Month lastMonth = date.getMonth().firstMonthOfQuarter().plus(2);
        return LocalDate.of(date.getYear(), lastMonth, 1).with(TemporalAdjusters.lastDayOfMonth());
    }

    /**
     * 获取指定时间所在季度的起始时间（季度首日 00:00:00）
     *
     * @param dateTime 指定时间
     * @return 所在季度起始时间；入参为 null 时安全返回 null
     */
    public static LocalDateTime beginOfQuarter(LocalDateTime dateTime) {
        return dateTime == null ? null : beginOfQuarter(dateTime.toLocalDate()).atStartOfDay();
    }

    /**
     * 获取指定时间所在季度的结束时间（季度末日 23:59:59.999999999）
     *
     * @param dateTime 指定时间
     * @return 所在季度结束时间；入参为 null 时安全返回 null
     */
    public static LocalDateTime endOfQuarter(LocalDateTime dateTime) {
        return dateTime == null ? null : endOfQuarter(dateTime.toLocalDate()).atTime(LocalTime.MAX);
    }

    /**
     * 获取指定日期所在年份的首日（1 月 1 日）
     *
     * @param date 指定日期
     * @return 当年 1 月 1 日；入参为 null 时安全返回 null
     */
    public static LocalDate beginOfYear(LocalDate date) {
        return date == null ? null : date.with(TemporalAdjusters.firstDayOfYear());
    }

    /**
     * 获取指定日期所在年份的末日（12 月 31 日）
     *
     * @param date 指定日期
     * @return 当年 12 月 31 日；入参为 null 时安全返回 null
     */
    public static LocalDate endOfYear(LocalDate date) {
        return date == null ? null : date.with(TemporalAdjusters.lastDayOfYear());
    }

    /**
     * 获取指定时间所在年份的起始时间（当年 1 月 1 日 00:00:00）
     *
     * @param dateTime 指定时间
     * @return 当年起始时间；入参为 null 时安全返回 null
     */
    public static LocalDateTime beginOfYear(LocalDateTime dateTime) {
        return dateTime == null ? null : dateTime.with(TemporalAdjusters.firstDayOfYear()).with(LocalTime.MIN);
    }

    /**
     * 获取指定时间所在年份的结束时间（当年 12 月 31 日 23:59:59.999999999）
     *
     * @param dateTime 指定时间
     * @return 当年结束时间；入参为 null 时安全返回 null
     */
    public static LocalDateTime endOfYear(LocalDateTime dateTime) {
        return dateTime == null ? null : dateTime.with(TemporalAdjusters.lastDayOfYear()).with(LocalTime.MAX);
    }

    // ==================== 格式化与解析 ====================

    /**
     * 使用标准格式 (yyyy-MM-dd HH:mm:ss) 格式化 LocalDateTime
     *
     * @param dateTime 待格式化时间
     * @return 格式化后的字符串；入参为 null 时安全返回 null
     */
    public static String format(LocalDateTime dateTime) {
        if (dateTime == null) {
            return null;
        }
        return DatePattern.NORM_DATETIME_FORMATTER.format(dateTime);
    }

    /**
     * 使用指定格式模式格式化 LocalDateTime
     *
     * @param dateTime 待格式化时间
     * @param pattern  格式化模式，如 yyyyMMddHHmmss
     * @return 格式化后的字符串；入参为 null 时安全返回 null
     */
    public static String format(LocalDateTime dateTime, String pattern) {
        if (dateTime == null || pattern == null || pattern.isEmpty()) {
            return null;
        }
        return getFormatter(pattern).format(dateTime);
    }

    /**
     * 使用指定 DateTimeFormatter 格式化 LocalDateTime
     *
     * @param dateTime  待格式化时间
     * @param formatter 格式化器
     * @return 格式化后的字符串；入参为 null 时安全返回 null
     */
    public static String format(LocalDateTime dateTime, DateTimeFormatter formatter) {
        if (dateTime == null || formatter == null) {
            return null;
        }
        return formatter.format(dateTime);
    }

    /**
     * 使用标准日期格式 (yyyy-MM-dd) 格式化 LocalDate
     *
     * @param date 待格式化日期
     * @return 格式化后的字符串；入参为 null 时安全返回 null
     */
    public static String format(LocalDate date) {
        if (date == null) {
            return null;
        }
        return DatePattern.NORM_DATE_FORMATTER.format(date);
    }

    /**
     * 使用指定格式模式格式化 LocalDate
     *
     * @param date    待格式化日期
     * @param pattern 格式化模式，如 yyyyMMdd
     * @return 格式化后的字符串；入参为 null 时安全返回 null
     */
    public static String format(LocalDate date, String pattern) {
        if (date == null || pattern == null || pattern.isEmpty()) {
            return null;
        }
        return getFormatter(pattern).format(date);
    }

    /**
     * 使用标准格式 (yyyy-MM-dd HH:mm:ss) 格式化 Date（采用系统默认时区）
     *
     * @param date 待格式化 Date
     * @return 格式化后的字符串；入参为 null 时安全返回 null
     */
    public static String format(Date date) {
        return format(date, getDefaultZoneId());
    }

    /**
     * 使用标准格式 (yyyy-MM-dd HH:mm:ss) 格式化 Date（指定时区）
     *
     * @param date   待格式化 Date
     * @param zoneId 指定时区，为 null 时自动回退至系统默认时区
     * @return 格式化后的字符串；入参为 null 时安全返回 null
     */
    public static String format(Date date, ZoneId zoneId) {
        if (date == null) {
            return null;
        }
        return format(toLocalDateTime(date, zoneId));
    }

    /**
     * 使用指定格式模式格式化 Date（采用系统默认时区）
     *
     * @param date    待格式化 Date
     * @param pattern 格式化模式
     * @return 格式化后的字符串；入参为 null 时安全返回 null
     */
    public static String format(Date date, String pattern) {
        return format(date, pattern, getDefaultZoneId());
    }

    /**
     * 使用指定格式模式格式化 Date（指定时区）
     *
     * @param date    待格式化 Date
     * @param pattern 格式化模式
     * @param zoneId  指定时区，为 null 时自动回退至系统默认时区
     * @return 格式化后的字符串；入参为 null 时安全返回 null
     */
    public static String format(Date date, String pattern, ZoneId zoneId) {
        if (date == null || pattern == null || pattern.isEmpty()) {
            return null;
        }
        return format(toLocalDateTime(date, zoneId), pattern);
    }

    /**
     * 解析标准格式 (yyyy-MM-dd HH:mm:ss) 字符串为 LocalDateTime
     *
     * @param text 待解析文本
     * @return LocalDateTime 实例；入参为空时安全返回 null
     */
    public static LocalDateTime parseDateTime(String text) {
        if (text == null || text.trim().isEmpty()) {
            return null;
        }
        return LocalDateTime.parse(text.trim(), DatePattern.NORM_DATETIME_FORMATTER);
    }

    /**
     * 解析指定格式模式字符串为 LocalDateTime
     *
     * @param text    待解析文本
     * @param pattern 格式化模式
     * @return LocalDateTime 实例；入参为空时安全返回 null
     */
    public static LocalDateTime parseDateTime(String text, String pattern) {
        if (text == null || text.trim().isEmpty() || pattern == null || pattern.isEmpty()) {
            return null;
        }
        return LocalDateTime.parse(text.trim(), getFormatter(pattern));
    }

    /**
     * 解析指定格式化器字符串为 LocalDateTime
     *
     * @param text      待解析文本
     * @param formatter 格式化器
     * @return LocalDateTime 实例；入参为空时安全返回 null
     */
    public static LocalDateTime parseDateTime(String text, DateTimeFormatter formatter) {
        if (text == null || text.trim().isEmpty() || formatter == null) {
            return null;
        }
        return LocalDateTime.parse(text.trim(), formatter);
    }

    /**
     * 解析标准格式 (yyyy-MM-dd) 字符串为 LocalDate
     *
     * @param text 待解析文本
     * @return LocalDate 实例；入参为空时安全返回 null
     */
    public static LocalDate parseDate(String text) {
        if (text == null || text.trim().isEmpty()) {
            return null;
        }
        return LocalDate.parse(text.trim(), DatePattern.NORM_DATE_FORMATTER);
    }

    /**
     * 解析指定格式模式字符串为 LocalDate
     *
     * @param text    待解析文本
     * @param pattern 格式化模式
     * @return LocalDate 实例；入参为空时安全返回 null
     */
    public static LocalDate parseDate(String text, String pattern) {
        if (text == null || text.trim().isEmpty() || pattern == null || pattern.isEmpty()) {
            return null;
        }
        return LocalDate.parse(text.trim(), getFormatter(pattern));
    }

    // ==================== 时间跨度与间隔计算 ====================

    /**
     * 计算两个时间对象之间在指定单位上的跨度
     *
     * @param startInclusive 起始时间（包含）
     * @param endExclusive   结束时间（不包含）
     * @param unit           时间单位
     * @return 跨度差值；入参有 null 时安全返回 0
     */
    public static long between(Temporal startInclusive, Temporal endExclusive, ChronoUnit unit) {
        if (startInclusive == null || endExclusive == null || unit == null) {
            return 0L;
        }
        return unit.between(startInclusive, endExclusive);
    }

    /**
     * 计算两个时间对象之间的天数差
     *
     * @param startInclusive 起始时间（包含）
     * @param endExclusive   结束时间（不包含）
     * @return 天数差；入参有 null 时安全返回 0
     */
    public static long betweenDays(Temporal startInclusive, Temporal endExclusive) {
        return between(startInclusive, endExclusive, ChronoUnit.DAYS);
    }

    /**
     * 计算两个时间对象之间的小时差
     *
     * @param startInclusive 起始时间（包含）
     * @param endExclusive   结束时间（不包含）
     * @return 小时差；入参有 null 时安全返回 0
     */
    public static long betweenHours(Temporal startInclusive, Temporal endExclusive) {
        return between(startInclusive, endExclusive, ChronoUnit.HOURS);
    }

    /**
     * 计算两个时间对象之间的分钟差
     *
     * @param startInclusive 起始时间（包含）
     * @param endExclusive   结束时间（不包含）
     * @return 分钟差；入参有 null 时安全返回 0
     */
    public static long betweenMinutes(Temporal startInclusive, Temporal endExclusive) {
        return between(startInclusive, endExclusive, ChronoUnit.MINUTES);
    }

    /**
     * 计算两个时间对象之间的秒数差
     *
     * @param startInclusive 起始时间（包含）
     * @param endExclusive   结束时间（不包含）
     * @return 秒数差；入参有 null 时安全返回 0
     */
    public static long betweenSeconds(Temporal startInclusive, Temporal endExclusive) {
        return between(startInclusive, endExclusive, ChronoUnit.SECONDS);
    }

    /**
     * 计算两个时间对象之间的毫秒差
     *
     * @param startInclusive 起始时间（包含）
     * @param endExclusive   结束时间（不包含）
     * @return 毫秒差；入参有 null 时安全返回 0
     */
    public static long betweenMillis(Temporal startInclusive, Temporal endExclusive) {
        return between(startInclusive, endExclusive, ChronoUnit.MILLIS);
    }

    /**
     * 计算两个时间对象之间的 Duration 时间跨度
     *
     * @param startInclusive 起始时间（包含）
     * @param endExclusive   结束时间（不包含）
     * @return Duration 实例；入参有 null 时返回 Duration.ZERO
     */
    public static Duration betweenDuration(Temporal startInclusive, Temporal endExclusive) {
        if (startInclusive == null || endExclusive == null) {
            return Duration.ZERO;
        }
        return Duration.between(startInclusive, endExclusive);
    }

    /**
     * 计算两个日期之间的 Period 跨度（年/月/日）
     *
     * @param startDateInclusive 起始日期（包含）
     * @param endDateExclusive   结束日期（不包含）
     * @return Period 实例；入参有 null 时返回 Period.ZERO
     */
    public static Period betweenPeriod(LocalDate startDateInclusive, LocalDate endDateExclusive) {
        if (startDateInclusive == null || endDateExclusive == null) {
            return Period.ZERO;
        }
        return Period.between(startDateInclusive, endDateExclusive);
    }

    /**
     * 判断指定日期是否为工作日（非周六与周日）
     *
     * @param date 目标日期
     * @return true 若为周一至周五；false 若为周末或 null
     */
    public static boolean isWorkday(LocalDate date) {
        if (date == null) {
            return false;
        }
        DayOfWeek dow = date.getDayOfWeek();
        return dow != DayOfWeek.SATURDAY && dow != DayOfWeek.SUNDAY;
    }

    /**
     * 在指定日期基础上增加（或扣减）指定工作日天数（自动跳过周六周日）
     * <p>采用 O(1) 整数周数数学折算，支持任意大跨度及 {@link Integer#MIN_VALUE} 安全无溢出计算。</p>
     *
     * @param date     基准日期
     * @param workdays 工作日天数（支持正负数）
     * @return 计算后的日期；若 date 为 null 则返回 null
     */
    public static LocalDate plusWorkdays(LocalDate date, int workdays) {
        if (date == null || workdays == 0) {
            return date;
        }
        LocalDate current = date;
        if (workdays > 0) {
            long remaining = workdays;
            DayOfWeek dow = current.getDayOfWeek();
            if (dow == DayOfWeek.SATURDAY) {
                current = current.plusDays(2);
                remaining--;
            } else if (dow == DayOfWeek.SUNDAY) {
                current = current.plusDays(1);
                remaining--;
            }
            if (remaining == 0L) {
                return current;
            }
            long fullWeeks = remaining / 5L;
            int rem = (int) (remaining % 5L);
            int curDow = current.getDayOfWeek().getValue();
            long extraDays = (curDow + rem > 5) ? (rem + 2L) : rem;
            return current.plusDays(Math.addExact(Math.multiplyExact(fullWeeks, 7L), extraDays));
        }

        // 转为 long 再取反，避免 Math.abs(Integer.MIN_VALUE) 符号溢出
        long absRemaining = -(long) workdays;
        DayOfWeek dow = current.getDayOfWeek();
        if (dow == DayOfWeek.SUNDAY) {
            current = current.minusDays(2);
            absRemaining--;
        } else if (dow == DayOfWeek.SATURDAY) {
            current = current.minusDays(1);
            absRemaining--;
        }
        if (absRemaining == 0L) {
            return current;
        }
        long fullWeeks = absRemaining / 5L;
        int rem = (int) (absRemaining % 5L);
        int curDow = current.getDayOfWeek().getValue();
        long extraDays = (curDow - rem < 1) ? (rem + 2L) : rem;
        return current.minusDays(Math.addExact(Math.multiplyExact(fullWeeks, 7L), extraDays));
    }

    /**
     * 计算两个日期之间的工作日天数（开闭区间：[startDateInclusive, endDateExclusive)）
     * <p>采用 O(1) 数学折算实现，跨千年区间亦可瞬时返回。</p>
     *
     * @param startInclusive 起始日期（包含）
     * @param endExclusive   结束日期（不包含）
     * @return 工作日天数（若 startInclusive > endExclusive 则返回负数）
     */
    public static long betweenWorkdays(LocalDate startInclusive, LocalDate endExclusive) {
        if (startInclusive == null || endExclusive == null || startInclusive.isEqual(endExclusive)) {
            return 0L;
        }
        boolean negative = startInclusive.isAfter(endExclusive);
        LocalDate start = negative ? endExclusive : startInclusive;
        LocalDate end = negative ? startInclusive : endExclusive;
        long totalDays = ChronoUnit.DAYS.between(start, end);
        long fullWeeks = totalDays / 7L;
        long count = fullWeeks * 5L;
        int remainder = (int) (totalDays % 7L);
        int startDow = start.getDayOfWeek().getValue();
        for (int i = 0; i < remainder; i++) {
            int dow = ((startDow - 1 + i) % 7) + 1;
            if (dow <= 5) {
                count++;
            }
        }
        return negative ? -count : count;
    }

    /**
     * 将 LocalDateTime 从源时区换算至目标时区（同一物理瞬时的时间表示互转）
     *
     * @param dateTime 原始日期时间
     * @param fromZone 源时区（为 null 时使用系统默认时区）
     * @param toZone   目标时区（为 null 时使用系统默认时区）
     * @return 目标时区的 LocalDateTime
     */
    public static LocalDateTime atZone(LocalDateTime dateTime, ZoneId fromZone, ZoneId toZone) {
        if (dateTime == null) {
            return null;
        }
        ZoneId src = obtainZoneId(fromZone);
        ZoneId dst = obtainZoneId(toZone);
        return dateTime.atZone(src).withZoneSameInstant(dst).toLocalDateTime();
    }

    /**
     * 判定目标日期时间是否处于指定闭区间内 [startInclusive, endInclusive]
     *
     * @param target         待判定日期时间
     * @param startInclusive 起始时间（包含）
     * @param endInclusive   结束时间（包含）
     * @return true 若处于区间内；否则 false
     */
    public static boolean isBetween(LocalDateTime target, LocalDateTime startInclusive, LocalDateTime endInclusive) {
        if (target == null || startInclusive == null || endInclusive == null) {
            return false;
        }
        return !target.isBefore(startInclusive) && !target.isAfter(endInclusive);
    }

    /**
     * 判定目标日期是否处于指定闭区间内 [startInclusive, endInclusive]
     *
     * @param target         待判定日期
     * @param startInclusive 起始日期（包含）
     * @param endInclusive   结束日期（包含）
     * @return true 若处于区间内；否则 false
     */
    public static boolean isBetween(LocalDate target, LocalDate startInclusive, LocalDate endInclusive) {
        if (target == null || startInclusive == null || endInclusive == null) {
            return false;
        }
        return !target.isBefore(startInclusive) && !target.isAfter(endInclusive);
    }

    private static DateTimeFormatter getFormatter(String pattern) {
        return FORMATTER_CACHE.computeIfAbsent(pattern, DateTimeFormatter::ofPattern);
    }

    private static ZoneId obtainZoneId(ZoneId zoneId) {
        return zoneId != null ? zoneId : getDefaultZoneId();
    }
}
