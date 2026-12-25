package io.github.atengk.boot.core.util;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 纯 JDK 17 原生随机工具类
 * 区分两类随机源：
 * <ul>
 *     <li>安全随机（{@link SecureRandom}）：验证码、令牌、密钥/盐值、不可预测随机串（{@code secure*} 与 {@link #randomNumbers(int)}）；</li>
 *     <li>高性能伪随机（{@link ThreadLocalRandom}）：无安全诉求的采样、洗牌、测试数据与随机区间数。</li>
 * </ul>
 *
 * @author Ateng
 * @since 2026-10-18
 */
public final class RandomUtil {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final Base64.Encoder BASE64_URL_NO_PADDING = Base64.getUrlEncoder().withoutPadding();

    /**
     * 纯数字字符集
     */
    public static final String BASE_NUMBER = "0123456789";

    /**
     * 小写字母字符集
     */
    public static final String BASE_CHAR_LOWER = "abcdefghijklmnopqrstuvwxyz";

    /**
     * 大写字母字符集
     */
    public static final String BASE_CHAR_UPPER = "ABCDEFGHIJKLMNOPQRSTUVWXYZ";

    /**
     * 纯字母字符集（大小写）
     */
    public static final String BASE_CHAR = BASE_CHAR_LOWER + BASE_CHAR_UPPER;

    /**
     * 数字与字母混合字符集
     */
    public static final String BASE_CHAR_NUMBER = BASE_NUMBER + BASE_CHAR;

    private RandomUtil() {
    }

    // ==================== 随机验证码与字符串 ====================

    /**
     * 生成指定长度的密码学安全纯数字验证码字符串（可包含前导 0）
     * 底层采用 {@link SecureRandom}，可直接用于短信/邮件验证码、一次性动态码等安全敏感场景
     *
     * @param length 验证码长度
     * @return 纯数字字符串；length <= 0 时安全返回空字符串
     */
    public static String randomNumbers(int length) {
        return secureRandomNumbers(length);
    }

    /**
     * 基于 {@link SecureRandom} 生成指定长度的纯数字安全随机串（可包含前导 0）
     *
     * @param length 随机串长度
     * @return 纯数字安全随机串；length <= 0 时安全返回空字符串
     */
    public static String secureRandomNumbers(int length) {
        return secureRandomString(BASE_NUMBER, length);
    }

    /**
     * 基于 {@link SecureRandom} 生成指定长度的数字与字母混合安全随机字符串
     *
     * @param length 随机串长度
     * @return 安全随机字符串；length <= 0 时安全返回空字符串
     */
    public static String secureRandomString(int length) {
        return secureRandomString(BASE_CHAR_NUMBER, length);
    }

    /**
     * 基于 {@link SecureRandom} 与自定义候选字符池生成指定长度的安全随机字符串
     *
     * @param baseString 候选字符池
     * @param length     随机串长度
     * @return 安全随机字符串；baseString 为空或 length <= 0 时安全返回空字符串
     */
    public static String secureRandomString(String baseString, int length) {
        if (baseString == null || baseString.isEmpty() || length <= 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder(length);
        int baseLen = baseString.length();
        for (int i = 0; i < length; i++) {
            sb.append(baseString.charAt(SECURE_RANDOM.nextInt(baseLen)));
        }
        return sb.toString();
    }

    /**
     * 基于 {@link SecureRandom} 生成指定字节长度的安全随机字节数组
     *
     * @param byteLength 字节长度
     * @return 安全随机字节数组；byteLength <= 0 时返回空字节数组
     */
    public static byte[] secureRandomBytes(int byteLength) {
        if (byteLength <= 0) {
            return new byte[0];
        }
        byte[] bytes = new byte[byteLength];
        SECURE_RANDOM.nextBytes(bytes);
        return bytes;
    }

    /**
     * 基于 {@link SecureRandom} 生成指定熵字节长度的小写十六进制安全随机字符串
     *
     * @param byteLength 熵字节长度（返回字符串长度为 {@code byteLength * 2}）
     * @return 小写十六进制安全随机字符串；byteLength <= 0 时返回空字符串
     */
    public static String secureRandomHex(int byteLength) {
        if (byteLength <= 0) {
            return "";
        }
        return HexUtil.encodeHex(secureRandomBytes(byteLength));
    }

    /**
     * 基于 {@link SecureRandom} 生成 URL 安全的无填充 Base64Url 随机令牌（如 SessionId、CSRF Token、API Key）
     *
     * @param byteLength 熵字节长度（建议安全令牌至少 16~32 字节）
     * @return 无填充 Base64Url 安全令牌；byteLength <= 0 时返回空字符串
     */
    public static String secureTokenBase64Url(int byteLength) {
        if (byteLength <= 0) {
            return "";
        }
        return BASE64_URL_NO_PADDING.encodeToString(secureRandomBytes(byteLength));
    }

    /**
     * 生成指定长度的数字与字母混合随机字符串（包含大小写与数字）
     *
     * @param length 随机串长度
     * @return 混合随机字符串；length <= 0 时安全返回空字符串
     */
    public static String randomString(int length) {
        return randomString(BASE_CHAR_NUMBER, length);
    }

    /**
     * 生成指定长度的纯小写字母与数字混合随机字符串
     *
     * @param length 随机串长度
     * @return 随机字符串；length <= 0 时安全返回空字符串
     */
    public static String randomStringLower(int length) {
        return randomString(BASE_NUMBER + BASE_CHAR_LOWER, length);
    }

    /**
     * 生成指定长度的纯大写字母与数字混合随机字符串
     *
     * @param length 随机串长度
     * @return 随机字符串；length <= 0 时安全返回空字符串
     */
    public static String randomStringUpper(int length) {
        return randomString(BASE_NUMBER + BASE_CHAR_UPPER, length);
    }

    /**
     * 基于自定义候选字符池生成指定长度的随机字符串
     *
     * @param baseString 候选字符池
     * @param length     随机串长度
     * @return 随机字符串；baseString 为空或 length <= 0 时安全返回空字符串
     */
    public static String randomString(String baseString, int length) {
        if (baseString == null || baseString.isEmpty() || length <= 0) {
            return "";
        }
        ThreadLocalRandom random = ThreadLocalRandom.current();
        StringBuilder sb = new StringBuilder(length);
        int baseLen = baseString.length();
        for (int i = 0; i < length; i++) {
            sb.append(baseString.charAt(random.nextInt(baseLen)));
        }
        return sb.toString();
    }

    // ==================== 闭区间随机数 ====================

    /**
     * 生成指定闭区间 [min, max] 内的随机整数（双向包含）
     * 内部具备大小边界自动对调防御与防溢出保护
     *
     * @param minInclusive 最小值（包含）
     * @param maxInclusive 最大值（包含）
     * @return 闭区间内的随机整数
     */
    public static int randomInt(int minInclusive, int maxInclusive) {
        if (minInclusive == maxInclusive) {
            return minInclusive;
        }
        int min = Math.min(minInclusive, maxInclusive);
        int max = Math.max(minInclusive, maxInclusive);
        // 使用 long 防 max == Integer.MAX_VALUE 时越界溢出
        return (int) ThreadLocalRandom.current().nextLong(min, (long) max + 1);
    }

    /**
     * 生成 [0, limitExclusive) 范围内的随机非负整数
     *
     * @param limitExclusive 上限（不包含）
     * @return 随机整数；limitExclusive <= 0 时返回 0
     */
    public static int randomInt(int limitExclusive) {
        if (limitExclusive <= 0) {
            return 0;
        }
        return ThreadLocalRandom.current().nextInt(limitExclusive);
    }

    /**
     * 生成伪随机整型数值（全范围）
     *
     * @return 随机 int
     */
    public static int randomInt() {
        return ThreadLocalRandom.current().nextInt();
    }

    /**
     * 生成指定闭区间 [min, max] 内的随机长整数（双向包含）
     *
     * @param minInclusive 最小值（包含）
     * @param maxInclusive 最大值（包含）
     * @return 闭区间内的随机长整数
     */
    public static long randomLong(long minInclusive, long maxInclusive) {
        if (minInclusive == maxInclusive) {
            return minInclusive;
        }
        long min = Math.min(minInclusive, maxInclusive);
        long max = Math.max(minInclusive, maxInclusive);
        if (max < Long.MAX_VALUE) {
            return ThreadLocalRandom.current().nextLong(min, max + 1);
        }
        if (min == Long.MIN_VALUE) {
            return ThreadLocalRandom.current().nextLong();
        }
        // max == Long.MAX_VALUE 且 min > Long.MIN_VALUE：平移 1 位消除 +1 溢出并保持严格均匀分布
        return ThreadLocalRandom.current().nextLong(min - 1, max) + 1;
    }

    /**
     * 生成 [0, limitExclusive) 范围内的随机非负长整数
     *
     * @param limitExclusive 上限（不包含）
     * @return 随机长整数；limitExclusive <= 0 时返回 0
     */
    public static long randomLong(long limitExclusive) {
        if (limitExclusive <= 0) {
            return 0L;
        }
        return ThreadLocalRandom.current().nextLong(limitExclusive);
    }

    /**
     * 生成指定半开区间 [min, max) 内的随机双精度浮点数（当 min == max 时直接返回 min）
     *
     * @param minInclusive 最小值（必须为有限浮点数）
     * @param maxExclusive 最大值（必须为有限浮点数）
     * @return 随机浮点数
     * @throws IllegalArgumentException 边界为 NaN 或无穷大时抛出
     */
    public static double randomDouble(double minInclusive, double maxExclusive) {
        if (!Double.isFinite(minInclusive) || !Double.isFinite(maxExclusive)) {
            throw new IllegalArgumentException("随机浮点数边界必须为有限数值");
        }
        if (Double.compare(minInclusive, maxExclusive) == 0) {
            return minInclusive;
        }
        double min = Math.min(minInclusive, maxExclusive);
        double max = Math.max(minInclusive, maxExclusive);
        return ThreadLocalRandom.current().nextDouble(min, max);
    }

    /**
     * 生成伪随机布尔值
     *
     * @return 随机 true 或 false
     */
    public static boolean randomBoolean() {
        return ThreadLocalRandom.current().nextBoolean();
    }

    // ==================== 集合抽样与洗牌 ====================

    /**
     * 从列表中安全随机抽取 1 个元素
     *
     * @param list 待抽样列表
     * @param <T>  元素类型
     * @return 随机元素；列表为 null 或空时安全返回 null
     */
    public static <T> T randomEle(List<T> list) {
        if (list == null || list.isEmpty()) {
            return null;
        }
        return list.get(ThreadLocalRandom.current().nextInt(list.size()));
    }

    /**
     * 从数组中安全随机抽取 1 个元素
     *
     * @param array 待抽样数组
     * @param <T>   元素类型
     * @return 随机元素；数组为 null 或长度为 0 时安全返回 null
     */
    public static <T> T randomEle(T[] array) {
        if (array == null || array.length == 0) {
            return null;
        }
        return array[ThreadLocalRandom.current().nextInt(array.length)];
    }

    /**
     * 从列表中无放回安全随机抽取指定数量元素（独立浅拷贝，不破坏原列表）
     *
     * @param list  待抽样列表
     * @param count 抽取数量
     * @param <T>   元素类型
     * @return 抽样结果列表；列表为空或 count <= 0 时安全返回空列表
     */
    public static <T> List<T> randomEles(List<T> list, int count) {
        if (list == null || list.isEmpty() || count <= 0) {
            return Collections.emptyList();
        }
        List<T> copy = new ArrayList<>(list);
        shuffle(copy);
        int takeCount = Math.min(count, copy.size());
        return new ArrayList<>(copy.subList(0, takeCount));
    }

    /**
     * 就地洗牌（基于 Fisher-Yates 算法与 ThreadLocalRandom，对 RandomAccess 与非随机访问链表均为 O(N)）
     *
     * @param list 待打乱列表
     * @param <T>  元素类型
     * @return 打乱后的原列表；列表为 null 或长度 <= 1 时原样返回
     */
    public static <T> List<T> shuffle(List<T> list) {
        if (list == null || list.size() <= 1) {
            return list;
        }
        Collections.shuffle(list, ThreadLocalRandom.current());
        return list;
    }

    /**
     * 复制并返回打乱后的全新列表（不改变原列表顺序）
     *
     * @param list 待打乱列表
     * @param <T>  元素类型
     * @return 打乱后的全新列表副本；入参为 null 或空时安全返回空列表
     */
    public static <T> List<T> shuffleNew(List<T> list) {
        if (list == null || list.isEmpty()) {
            return Collections.emptyList();
        }
        List<T> copy = new ArrayList<>(list);
        return shuffle(copy);
    }
}
