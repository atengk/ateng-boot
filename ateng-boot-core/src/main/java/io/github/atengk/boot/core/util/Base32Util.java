package io.github.atengk.boot.core.util;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * 纯 JDK 17 原生 RFC 4648 Base32 编解码工具类
 * 支持标准填充与无填充（withoutPadding）编解码、大小写不敏感解析、空白与连字符容错，
 * 并严格校验非法字符、非法长度、非法填充及 RFC 4648 §3.5 末尾非零填充位，面向 TOTP 密钥与紧凑文本编码场景
 *
 * @author Ateng
 * @since 2026-12-09
 */
public final class Base32Util {

    /**
     * RFC 4648 标准 Base32 大写字母表（A-Z, 2-7）
     */
    public static final String ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";

    /**
     * RFC 4648 标准填充字符
     */
    public static final char PADDING_CHAR = '=';

    private static final char[] ENCODE_TABLE = ALPHABET.toCharArray();
    private static final byte[] DECODE_TABLE = new byte[128];
    private static final byte[] EMPTY_BYTES = new byte[0];
    private static final int MAX_ENCODE_INPUT_BYTES = (Integer.MAX_VALUE / 8) * 5;

    static {
        Arrays.fill(DECODE_TABLE, (byte) -1);
        for (int i = 0; i < ENCODE_TABLE.length; i++) {
            char upper = ENCODE_TABLE[i];
            DECODE_TABLE[upper] = (byte) i;
            if (upper >= 'A' && upper <= 'Z') {
                DECODE_TABLE[upper + ('a' - 'A')] = (byte) i;
            }
        }
    }

    private Base32Util() {
    }

    /**
     * 使用 RFC 4648 标准 Base32（带 {@code '='} 填充）对字节数组编码
     *
     * @param data 原始二进制字节数组
     * @return 标准大写 Base32 字符串；入参为 {@code null} 时返回 {@code null}，空数组返回空串
     */
    public static String encode(byte[] data) {
        return encode(data, true);
    }

    /**
     * 使用 RFC 4648 标准 Base32 无填充模式（withoutPadding）对字节数组编码
     *
     * @param data 原始二进制字节数组
     * @return 无填充大写 Base32 字符串；入参为 {@code null} 时返回 {@code null}，空数组返回空串
     */
    public static String encodeWithoutPadding(byte[] data) {
        return encode(data, false);
    }

    /**
     * 使用 RFC 4648 标准 Base32 对字节数组编码
     *
     * @param data    原始二进制字节数组
     * @param padding 是否补充标准 {@code '='} 填充字符（{@code true} 补足 8 字符倍长；{@code false} 省略尾部填充）
     * @return 标准大写 Base32 字符串；入参为 {@code null} 时返回 {@code null}，空数组返回空串
     * @throws IllegalArgumentException 输入长度超出单字符串最大安全容量时抛出
     */
    public static String encode(byte[] data, boolean padding) {
        if (data == null) {
            return null;
        }
        if (data.length == 0) {
            return "";
        }
        if (data.length > MAX_ENCODE_INPUT_BYTES) {
            throw new IllegalArgumentException("Base32 编码输入字节数超出最大允许范围: " + data.length);
        }

        int fullGroups = data.length / 5;
        int remainder = data.length % 5;
        int unpaddedLen = fullGroups * 8 + switch (remainder) {
            case 0 -> 0;
            case 1 -> 2;
            case 2 -> 4;
            case 3 -> 5;
            case 4 -> 7;
            default -> throw new IllegalStateException("Unexpected remainder: " + remainder);
        };
        int totalLen = padding ? ((data.length + 4) / 5) * 8 : unpaddedLen;

        char[] out = new char[totalLen];
        int outPos = 0;
        int buffer = 0;
        int bitsLeft = 0;

        for (byte b : data) {
            buffer = (buffer << 8) | (b & 0xFF);
            bitsLeft += 8;
            while (bitsLeft >= 5) {
                bitsLeft -= 5;
                out[outPos++] = ENCODE_TABLE[(buffer >>> bitsLeft) & 0x1F];
                buffer &= (1 << bitsLeft) - 1;
            }
        }
        if (bitsLeft > 0) {
            out[outPos++] = ENCODE_TABLE[(buffer << (5 - bitsLeft)) & 0x1F];
        }
        if (padding) {
            while (outPos < totalLen) {
                out[outPos++] = PADDING_CHAR;
            }
        }
        return new String(out);
    }

    /**
     * 将 UTF-8 字符串编码为带填充的标准 RFC 4648 Base32 字符串
     *
     * @param text 待编码文本
     * @return 标准 Base32 字符串；入参为 {@code null} 时返回 {@code null}
     */
    public static String encodeUtf8(String text) {
        return text == null ? null : encode(text.getBytes(StandardCharsets.UTF_8), true);
    }

    /**
     * 将 UTF-8 字符串编码为无填充 RFC 4648 Base32 字符串
     *
     * @param text 待编码文本
     * @return 无填充 Base32 字符串；入参为 {@code null} 时返回 {@code null}
     */
    public static String encodeUtf8WithoutPadding(String text) {
        return text == null ? null : encode(text.getBytes(StandardCharsets.UTF_8), false);
    }

    /**
     * 解码 RFC 4648 Base32 字符串为原始字节数组
     * 默认大小写不敏感，兼容无填充格式，并自动忽略空白符与连字符（{@code '-'}）
     *
     * @param base32 Base32 编码文本
     * @return 原始字节数组；入参为 {@code null} 时返回 {@code null}，空文本返回空字节数组
     * @throws IllegalArgumentException 包含非法字符、错误长度或错误填充时抛出
     */
    public static byte[] decode(String base32) {
        return decode(base32, true);
    }

    /**
     * 解码 RFC 4648 Base32 字符串为原始字节数组
     * 严格校验字母表范围、末尾填充符位置与数量、有效字符数合法性及 RFC 4648 §3.5 末尾非零位
     *
     * @param base32                    Base32 编码文本
     * @param ignoreWhitespaceAndHyphen 是否忽略空白字符（空格/换行/制表符）与连字符 {@code '-'}
     * @return 原始字节数组；入参为 {@code null} 时返回 {@code null}，有效字符为空返回空字节数组
     * @throws IllegalArgumentException 包含非法字符、错误长度、错误填充或非规范尾位时抛出
     */
    public static byte[] decode(String base32, boolean ignoreWhitespaceAndHyphen) {
        if (base32 == null) {
            return null;
        }
        int len = base32.length();
        if (len == 0) {
            return EMPTY_BYTES;
        }

        // 1. 第一遍扫描：校验字符合法性、填充结构并统计有效数据字符数
        int dataChars = 0;
        int padCount = 0;
        boolean paddingStarted = false;
        for (int i = 0; i < len; i++) {
            char c = base32.charAt(i);
            if (ignoreWhitespaceAndHyphen && (Character.isWhitespace(c) || c == '-')) {
                continue;
            }
            if (c == PADDING_CHAR) {
                paddingStarted = true;
                padCount++;
                continue;
            }
            if (paddingStarted) {
                throw new IllegalArgumentException("非法 Base32 编码：填充字符 '=' 后不能再出现有效字符，位置: " + i);
            }
            if (c >= 128 || DECODE_TABLE[c] < 0) {
                throw new IllegalArgumentException("非法 Base32 字符: '" + c + "'，位置: " + i);
            }
            dataChars++;
        }

        if (dataChars == 0) {
            if (padCount > 0) {
                throw new IllegalArgumentException("非法 Base32 编码：不允许仅包含填充字符 '='");
            }
            return EMPTY_BYTES;
        }

        // 2. 校验有效字符长度与显式填充数量（余数仅允许 0/2/4/5/7）
        int remainder = dataChars % 8;
        int expectedPad = switch (remainder) {
            case 0 -> 0;
            case 2 -> 6;
            case 4 -> 4;
            case 5 -> 3;
            case 7 -> 1;
            default -> throw new IllegalArgumentException(
                    "非法 Base32 编码长度：有效字符数 mod 8 不能为 " + remainder);
        };
        if (padCount > 0 && padCount != expectedPad) {
            throw new IllegalArgumentException(
                    "非法 Base32 填充数量：期望 " + expectedPad + " 个 '='，实际 " + padCount + " 个");
        }

        // 3. 第二遍扫描：按 5-bit 移位解码并校验末尾未使用比特位必须为零
        int outLen = (int) (((long) dataChars * 5L) / 8L);
        byte[] out = new byte[outLen];
        int outPos = 0;
        int buffer = 0;
        int bitsLeft = 0;

        for (int i = 0; i < len; i++) {
            char c = base32.charAt(i);
            if (c == PADDING_CHAR) {
                break;
            }
            if (ignoreWhitespaceAndHyphen && (Character.isWhitespace(c) || c == '-')) {
                continue;
            }
            buffer = (buffer << 5) | DECODE_TABLE[c];
            bitsLeft += 5;
            if (bitsLeft >= 8) {
                bitsLeft -= 8;
                out[outPos++] = (byte) ((buffer >>> bitsLeft) & 0xFF);
                buffer &= (1 << bitsLeft) - 1;
            }
        }

        if (bitsLeft > 0 && buffer != 0) {
            throw new IllegalArgumentException("非法 Base32 编码：末尾未使用的填充位必须为 0");
        }
        return out;
    }

    /**
     * 解码 RFC 4648 Base32 字符串并还原为 UTF-8 文本
     *
     * @param base32 Base32 编码文本
     * @return UTF-8 解码文本；入参为 {@code null} 时返回 {@code null}
     * @throws IllegalArgumentException 输入非法时抛出
     */
    public static String decodeToUtf8(String base32) {
        byte[] decoded = decode(base32);
        return decoded == null ? null : new String(decoded, StandardCharsets.UTF_8);
    }

    /**
     * 判断给定字符串是否为合法的 RFC 4648 Base32 编码（默认忽略空白与连字符）
     *
     * @param base32 待检字符串
     * @return 合法返回 {@code true}；为 {@code null} 或格式非法返回 {@code false}
     */
    public static boolean isValid(String base32) {
        return isValid(base32, true);
    }

    /**
     * 零分配判断给定字符串是否为合法的 RFC 4648 Base32 编码（不分配字节数组，不通过异常控制流）
     *
     * @param base32                    待检字符串
     * @param ignoreWhitespaceAndHyphen 是否忽略空白符与连字符 {@code '-'}
     * @return 合法返回 {@code true}；为 {@code null} 或格式非法返回 {@code false}
     */
    public static boolean isValid(String base32, boolean ignoreWhitespaceAndHyphen) {
        if (base32 == null) {
            return false;
        }
        int len = base32.length();
        if (len == 0) {
            return true;
        }
        int dataChars = 0;
        int padCount = 0;
        boolean paddingStarted = false;
        int lastVal = 0;
        for (int i = 0; i < len; i++) {
            char c = base32.charAt(i);
            if (ignoreWhitespaceAndHyphen && (Character.isWhitespace(c) || c == '-')) {
                continue;
            }
            if (c == PADDING_CHAR) {
                paddingStarted = true;
                padCount++;
                continue;
            }
            if (paddingStarted || c >= 128 || DECODE_TABLE[c] < 0) {
                return false;
            }
            lastVal = DECODE_TABLE[c];
            dataChars++;
        }
        if (dataChars == 0) {
            return padCount == 0;
        }
        int remainder = dataChars % 8;
        int expectedPad = switch (remainder) {
            case 0 -> 0;
            case 2 -> 6;
            case 4 -> 4;
            case 5 -> 3;
            case 7 -> 1;
            default -> -1;
        };
        if (expectedPad < 0 || (padCount > 0 && padCount != expectedPad)) {
            return false;
        }
        int trailingBits = (remainder * 5) % 8;
        return trailingBits == 0 || (lastVal & ((1 << trailingBits) - 1)) == 0;
    }
}
