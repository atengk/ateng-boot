package io.github.atengk.boot.core.util;

import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 空安全与抗异常通用类型转换门面工具类
 * 防御任意非法类型格式、精度丢失、溢出截断、大指数 DoS 与空指针输入，统一通过兜底值机制实现平滑类型转换
 *
 * @author Ateng
 * @since 2026-10-26
 */
public final class ConvertUtil {

    private static final BigDecimal LONG_MIN_BD = BigDecimal.valueOf(Long.MIN_VALUE);
    private static final BigDecimal LONG_MAX_BD = BigDecimal.valueOf(Long.MAX_VALUE);
    private static final BigDecimal INT_MIN_BD = BigDecimal.valueOf(Integer.MIN_VALUE);
    private static final BigDecimal INT_MAX_BD = BigDecimal.valueOf(Integer.MAX_VALUE);
    private static final int MAX_NUMERIC_STRING_LENGTH = 128;
    private static final int MAX_DECIMAL_EXPONENT_MAGNITUDE = 1000;

    private ConvertUtil() {
    }

    /**
     * 将对象安全转换为 Long，转换失败、数值溢出或输入为空时返回默认值
     *
     * @param value        待转换对象（支持 Number、String 等）
     * @param defaultValue 转换失败时的保底默认值
     * @return 转换后的 Long 值或默认值
     */
    public static Long toLong(Object value, Long defaultValue) {
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof Long l) {
            return l;
        }
        if (value instanceof Integer i) {
            return i.longValue();
        }
        if (value instanceof Short s) {
            return s.longValue();
        }
        if (value instanceof Byte b) {
            return b.longValue();
        }
        if (value instanceof BigInteger bi) {
            if (bi.compareTo(BigInteger.valueOf(Long.MIN_VALUE)) < 0
                    || bi.compareTo(BigInteger.valueOf(Long.MAX_VALUE)) > 0) {
                return defaultValue;
            }
            return bi.longValue();
        }
        if (value instanceof BigDecimal bd) {
            return safeBigDecimalToLong(bd, defaultValue);
        }
        if (value instanceof Double d) {
            if (!Double.isFinite(d) || d < Long.MIN_VALUE || d >= 9223372036854775808.0d) {
                return defaultValue;
            }
            return d.longValue();
        }
        if (value instanceof Float f) {
            if (!Float.isFinite(f) || f < Long.MIN_VALUE || f >= 9223372036854775808.0f) {
                return defaultValue;
            }
            return f.longValue();
        }
        if (value instanceof Number n) {
            return n.longValue();
        }
        String str = value.toString().trim();
        if (str.isEmpty() || str.length() > MAX_NUMERIC_STRING_LENGTH) {
            return defaultValue;
        }
        try {
            return Long.parseLong(str);
        } catch (NumberFormatException ignored) {
            BigDecimal bd = parseSafeBigDecimal(str);
            return bd != null ? safeBigDecimalToLong(bd, defaultValue) : defaultValue;
        }
    }

    /**
     * 将对象安全转换为 Long，转换失败或输入为空时返回 null
     *
     * @param value 待转换对象
     * @return Long 值或 null
     */
    public static Long toLong(Object value) {
        return toLong(value, null);
    }

    /**
     * 将对象安全转换为 Integer，转换失败、数值溢出或输入为空时返回默认值
     *
     * @param value        待转换对象
     * @param defaultValue 保底默认值
     * @return Integer 值或默认值
     */
    public static Integer toInt(Object value, Integer defaultValue) {
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof Integer i) {
            return i;
        }
        if (value instanceof Short s) {
            return s.intValue();
        }
        if (value instanceof Byte b) {
            return b.intValue();
        }
        if (value instanceof Long l) {
            if (l < Integer.MIN_VALUE || l > Integer.MAX_VALUE) {
                return defaultValue;
            }
            return l.intValue();
        }
        if (value instanceof BigInteger bi) {
            if (bi.compareTo(BigInteger.valueOf(Integer.MIN_VALUE)) < 0
                    || bi.compareTo(BigInteger.valueOf(Integer.MAX_VALUE)) > 0) {
                return defaultValue;
            }
            return bi.intValue();
        }
        if (value instanceof BigDecimal bd) {
            return safeBigDecimalToInt(bd, defaultValue);
        }
        if (value instanceof Double d) {
            if (!Double.isFinite(d) || d < Integer.MIN_VALUE || d > Integer.MAX_VALUE) {
                return defaultValue;
            }
            return d.intValue();
        }
        if (value instanceof Float f) {
            if (!Float.isFinite(f) || f < Integer.MIN_VALUE || f > Integer.MAX_VALUE) {
                return defaultValue;
            }
            return f.intValue();
        }
        if (value instanceof Number n) {
            long l = n.longValue();
            if (l < Integer.MIN_VALUE || l > Integer.MAX_VALUE) {
                return defaultValue;
            }
            return (int) l;
        }
        String str = value.toString().trim();
        if (str.isEmpty() || str.length() > MAX_NUMERIC_STRING_LENGTH) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(str);
        } catch (NumberFormatException ignored) {
            BigDecimal bd = parseSafeBigDecimal(str);
            return bd != null ? safeBigDecimalToInt(bd, defaultValue) : defaultValue;
        }
    }

    /**
     * 将对象安全转换为 Integer，转换失败或输入为空时返回 null
     *
     * @param value 待转换对象
     * @return Integer 值或 null
     */
    public static Integer toInt(Object value) {
        return toInt(value, null);
    }

    /**
     * 将对象安全转换为 Double，转换失败或输入为空时返回默认值
     *
     * @param value        待转换对象
     * @param defaultValue 保底默认值
     * @return Double 值或默认值
     */
    public static Double toDouble(Object value, Double defaultValue) {
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof Double d) {
            return Double.isFinite(d) ? d : defaultValue;
        }
        if (value instanceof Float f) {
            return Float.isFinite(f) ? f.doubleValue() : defaultValue;
        }
        if (value instanceof Number n) {
            double d = n.doubleValue();
            return Double.isFinite(d) ? d : defaultValue;
        }
        String str = value.toString().trim();
        if (str.isEmpty() || str.length() > MAX_NUMERIC_STRING_LENGTH) {
            return defaultValue;
        }
        try {
            double d = Double.parseDouble(str);
            return Double.isFinite(d) ? d : defaultValue;
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }

    /**
     * 将对象安全转换为 Double，转换失败或输入为空时返回 null
     *
     * @param value 待转换对象
     * @return Double 值或 null
     */
    public static Double toDouble(Object value) {
        return toDouble(value, null);
    }

    /**
     * 将对象安全转换为 BigDecimal（对 Long/Integer/BigInteger 保持无损高精度，防御 NaN/Infinity 与大指数 DoS）
     *
     * @param value        待转换对象
     * @param defaultValue 保底默认值
     * @return BigDecimal 值或默认值
     */
    public static BigDecimal toBigDecimal(Object value, BigDecimal defaultValue) {
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof BigDecimal bd) {
            return bd;
        }
        if (value instanceof BigInteger bi) {
            return new BigDecimal(bi);
        }
        if (value instanceof Long || value instanceof Integer || value instanceof Short || value instanceof Byte) {
            return BigDecimal.valueOf(((Number) value).longValue());
        }
        if (value instanceof Double d) {
            return Double.isFinite(d) ? BigDecimal.valueOf(d) : defaultValue;
        }
        if (value instanceof Float f) {
            return Float.isFinite(f) ? new BigDecimal(Float.toString(f)) : defaultValue;
        }
        if (value instanceof Number n) {
            double d = n.doubleValue();
            return Double.isFinite(d) ? BigDecimal.valueOf(d) : defaultValue;
        }
        String str = value.toString().trim();
        if (str.isEmpty() || str.length() > MAX_NUMERIC_STRING_LENGTH) {
            return defaultValue;
        }
        BigDecimal parsed = parseSafeBigDecimal(str);
        return parsed != null ? parsed : defaultValue;
    }

    /**
     * 将对象安全转换为 BigDecimal，转换失败或输入为空时返回 null
     *
     * @param value 待转换对象
     * @return BigDecimal 值或 null
     */
    public static BigDecimal toBigDecimal(Object value) {
        return toBigDecimal(value, null);
    }

    /**
     * 将对象安全转换为 Boolean，支持 boolean/非零数值/yes/no/true/false 智能解析
     *
     * @param value        待转换对象
     * @param defaultValue 保底默认值
     * @return Boolean 值或默认值
     */
    public static Boolean toBoolean(Object value, Boolean defaultValue) {
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof Boolean b) {
            return b;
        }
        if (value instanceof BigDecimal bd) {
            return bd.signum() != 0;
        }
        if (value instanceof BigInteger bi) {
            return bi.signum() != 0;
        }
        if (value instanceof Double d) {
            return Double.isFinite(d) ? (d != 0.0d) : defaultValue;
        }
        if (value instanceof Float f) {
            return Float.isFinite(f) ? (f != 0.0f) : defaultValue;
        }
        if (value instanceof Number n) {
            return n.longValue() != 0L;
        }
        String str = value.toString().trim().toLowerCase(Locale.ROOT);
        if (str.isEmpty()) {
            return defaultValue;
        }
        return switch (str) {
            case "true", "1", "yes", "y", "t", "ok" -> Boolean.TRUE;
            case "false", "0", "no", "n", "f" -> Boolean.FALSE;
            default -> defaultValue;
        };
    }

    /**
     * 将对象安全转换为 Boolean，转换失败或输入为空时返回 null
     *
     * @param value 待转换对象
     * @return Boolean 值或 null
     */
    public static Boolean toBoolean(Object value) {
        return toBoolean(value, null);
    }

    /**
     * 通用强类型安全转换（支持基础包装类型、String、BigDecimal、Enum、LocalDate、LocalDateTime 与直接赋值类型）
     *
     * @param value      待转换对象
     * @param targetType 目标类型 Class
     * @param <T>        目标类型泛型
     * @return 转换结果；无法转换或入参为空时返回 {@code null}
     */
    public static <T> T convert(Object value, Class<T> targetType) {
        return convert(value, targetType, null);
    }

    /**
     * 通用强类型安全转换（带兜底默认值）
     *
     * @param value        待转换对象
     * @param targetType   目标类型 Class
     * @param defaultValue 转换失败时的兜底值
     * @param <T>          目标类型泛型
     * @return 转换结果或默认值
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static <T> T convert(Object value, Class<T> targetType, T defaultValue) {
        if (value == null || targetType == null) {
            return defaultValue;
        }
        if (targetType.isInstance(value)) {
            return targetType.cast(value);
        }
        if (targetType == String.class) {
            return (T) toStr(value, (String) defaultValue);
        }
        if (targetType == Integer.class || targetType == int.class) {
            Integer res = toInt(value, null);
            return res != null ? (T) res : defaultValue;
        }
        if (targetType == Long.class || targetType == long.class) {
            Long res = toLong(value, null);
            return res != null ? (T) res : defaultValue;
        }
        if (targetType == Double.class || targetType == double.class) {
            Double res = toDouble(value, null);
            return res != null ? (T) res : defaultValue;
        }
        if (targetType == BigDecimal.class) {
            BigDecimal res = toBigDecimal(value, null);
            return res != null ? (T) res : defaultValue;
        }
        if (targetType == Boolean.class || targetType == boolean.class) {
            Boolean res = toBoolean(value, null);
            return res != null ? (T) res : defaultValue;
        }
        if (targetType == LocalDate.class) {
            try {
                LocalDate parsed = DateTimeUtil.parseDate(value.toString());
                return parsed != null ? (T) parsed : defaultValue;
            } catch (Exception ignored) {
                return defaultValue;
            }
        }
        if (targetType == LocalDateTime.class) {
            try {
                LocalDateTime parsed = DateTimeUtil.parseDateTime(value.toString());
                return parsed != null ? (T) parsed : defaultValue;
            } catch (Exception ignored) {
                return defaultValue;
            }
        }
        if (targetType.isEnum()) {
            String name = value.toString().trim();
            for (Object constant : targetType.getEnumConstants()) {
                if (((Enum<?>) constant).name().equalsIgnoreCase(name)) {
                    return (T) constant;
                }
            }
            return defaultValue;
        }
        return defaultValue;
    }

    private static BigDecimal parseSafeBigDecimal(String str) {
        try {
            BigDecimal bd = new BigDecimal(str);
            int magnitude = bd.precision() - bd.scale();
            if (Math.abs(magnitude) > MAX_DECIMAL_EXPONENT_MAGNITUDE || Math.abs(bd.scale()) > MAX_DECIMAL_EXPONENT_MAGNITUDE) {
                return null;
            }
            return bd;
        } catch (Exception ex) {
            return null;
        }
    }

    private static Long safeBigDecimalToLong(BigDecimal bd, Long defaultValue) {
        if (bd == null || bd.compareTo(LONG_MIN_BD) < 0 || bd.compareTo(LONG_MAX_BD) > 0) {
            return defaultValue;
        }
        return bd.longValue();
    }

    private static Integer safeBigDecimalToInt(BigDecimal bd, Integer defaultValue) {
        if (bd == null || bd.compareTo(INT_MIN_BD) < 0 || bd.compareTo(INT_MAX_BD) > 0) {
            return defaultValue;
        }
        return bd.intValue();
    }

    /**
     * 将对象安全转换为 String，转换失败或输入为空时返回默认值
     *
     * @param value        待转换对象
     * @param defaultValue 保底默认值
     * @return 字符串表示或默认值
     */
    public static String toStr(Object value, String defaultValue) {
        if (value == null) {
            return defaultValue;
        }
        return value.toString();
    }

    /**
     * 将对象安全转换为 String，输入为 null 时返回 null
     *
     * @param value 待转换对象
     * @return 字符串或 null
     */
    public static String toStr(Object value) {
        return toStr(value, null);
    }

    /**
     * 将异构对象安全转换为通用 Object List 集合（{@link #toList(Object, Class)} 的泛型通用重载）
     * 支持 Iterable（含 Collection）、Iterator、Array 与单个对象包装；若为 null 则保底返回空列表
     *
     * @param value 待转换对象
     * @return 转换后的元素列表，永不返回 null
     */
    public static List<Object> toList(Object value) {
        return toList(value, Object.class);
    }

    /**
     * 将异构对象安全转换为 List 集合
     * 支持 Iterable（含 Collection）、Iterator、Array 与单个对象包装；若为 null 则保底返回空列表
     *
     * @param value       待转换对象
     * @param elementType 目标元素类型
     * @param <T>         元素泛型
     * @return 转换后的元素列表，永不返回 null
     */
    public static <T> List<T> toList(Object value, Class<T> elementType) {
        if (value == null) {
            return Collections.emptyList();
        }
        List<T> result = new ArrayList<>();
        collectElements(value, elementType, result);
        return result;
    }

    /**
     * 将异构对象安全转换为通用 Object Set 集合（{@link #toSet(Object, Class)} 的泛型通用重载）
     * 支持 Iterable（含 Collection）、Iterator、Array 与单个对象包装；保持插入顺序去重；
     * 若为 null、空白字符序列或过滤后无匹配元素，保底返回不可变空 Set
     *
     * @param value 待转换对象
     * @return 转换后的保序去重集合，永不返回 null
     */
    public static Set<Object> toSet(Object value) {
        return toSet(value, Object.class);
    }

    /**
     * 将异构对象安全转换为保序去重 Set 集合
     * 支持 Iterable（含 Collection）、Iterator、Array 与单个对象包装；
     * 若为 null、空白字符序列或过滤后无匹配元素，保底返回不可变空 Set
     *
     * @param value       待转换对象
     * @param elementType 目标元素类型
     * @param <T>         元素泛型
     * @return 转换后的保序去重集合（非空时为 {@link LinkedHashSet}），永不返回 null
     */
    public static <T> Set<T> toSet(Object value, Class<T> elementType) {
        if (value == null || (value instanceof CharSequence cs && cs.toString().isBlank())) {
            return Collections.emptySet();
        }
        Set<T> result = new LinkedHashSet<>();
        collectElements(value, elementType, result);
        return result.isEmpty() ? Collections.emptySet() : result;
    }

    private static <T> void collectElements(Object value, Class<T> elementType, Collection<T> target) {
        if (value instanceof Iterable<?> iterable) {
            for (Object item : iterable) {
                addIfMatches(item, elementType, target);
            }
            return;
        }
        if (value instanceof Iterator<?> iterator) {
            while (iterator.hasNext()) {
                addIfMatches(iterator.next(), elementType, target);
            }
            return;
        }
        if (value.getClass().isArray()) {
            int length = Array.getLength(value);
            for (int i = 0; i < length; i++) {
                addIfMatches(Array.get(value, i), elementType, target);
            }
            return;
        }
        addIfMatches(value, elementType, target);
    }

    @SuppressWarnings("unchecked")
    private static <T> void addIfMatches(Object item, Class<T> elementType, Collection<T> target) {
        if (item != null && (elementType == null || elementType.isInstance(item))) {
            target.add((T) item);
        }
    }
}
