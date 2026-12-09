package io.github.atengk.boot.mfa.core;

import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.PasswordUtil;
import io.github.atengk.boot.mfa.exception.MfaResultCode;
import io.github.atengk.boot.mfa.model.RecoveryCodeBatch;
import io.github.atengk.boot.mfa.model.RecoveryCodeMatchResult;
import io.github.atengk.boot.mfa.properties.MfaProperties;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 一次性紧急恢复码高熵生成与无早退 PBKDF2 核销引擎
 * <p>
 * 采用 30 字符无歧义安全字符表 {@code 23456789ABCDEFGHJKMNPQRSTVWXYZ}（剔除 {@code 0/O/1/I/L/U}），
 * 并完全委托 {@link PasswordUtil}（PBKDF2-HMAC-SHA256 + 16 字节随机盐）执行加盐慢哈希与常量时间比对。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
public final class RecoveryCodeEngine {

    /**
     * 30 字符无歧义安全字符表（剔除易混淆字符 0/O/1/I/L 及元音 U）
     */
    public static final String ALPHABET = "23456789ABCDEFGHJKMNPQRSTVWXYZ";

    private static final char[] ALPHABET_CHARS = ALPHABET.toCharArray();
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private RecoveryCodeEngine() {
    }

    /**
     * 批量生成互不重复的高熵可读明文恢复码
     *
     * @param count      恢复码数量（1 ~ 100）
     * @param codeLength 去除分隔符后的有效字符长度（8 ~ 32）
     * @param groupSize  分组步长（0 表示不分组）
     * @param separator  分组分隔符
     * @return 不可变明文恢复码列表
     */
    public static List<String> generatePlainCodes(int count, int codeLength, int groupSize, String separator) {
        validateGenerationParams(count, codeLength, groupSize, separator);
        Set<String> uniqueCodes = new LinkedHashSet<>(count);
        while (uniqueCodes.size() < count) {
            uniqueCodes.add(generateSinglePlainCode(codeLength, groupSize, separator));
        }
        return List.copyOf(uniqueCodes);
    }

    /**
     * 批量生成成对的恢复码明文与加盐慢哈希列表
     *
     * @param count      恢复码数量
     * @param codeLength 有效字符长度
     * @param groupSize  分组步长
     * @param separator  分组分隔符
     * @param iterations PBKDF2 迭代次数
     * @return {@link RecoveryCodeBatch}
     */
    public static RecoveryCodeBatch generateBatch(int count,
                                                  int codeLength,
                                                  int groupSize,
                                                  String separator,
                                                  int iterations) {
        validateIterations(iterations);
        List<String> plainCodes = generatePlainCodes(count, codeLength, groupSize, separator);
        List<String> hashedCodes = new ArrayList<>(plainCodes.size());
        for (String plainCode : plainCodes) {
            hashedCodes.add(hash(plainCode, iterations, separator));
        }
        return new RecoveryCodeBatch(plainCodes, hashedCodes);
    }

    /**
     * 对恢复码输入执行大小写、空白与分隔符归一化
     *
     * @param rawCode   用户输入恢复码
     * @param separator 配置的分组分隔符（可选）
     * @return 归一化大写连续字符串；为空白或去分隔符后无有效内容则返回 {@code null}
     */
    public static String normalize(String rawCode, String separator) {
        if (rawCode == null || rawCode.isBlank()) {
            return null;
        }
        String working = rawCode;
        if (separator != null && !separator.isEmpty()) {
            working = working.replace(separator, "");
        }
        StringBuilder sb = new StringBuilder(working.length());
        for (int i = 0; i < working.length(); i++) {
            char c = working.charAt(i);
            if (Character.isWhitespace(c) || c == '-') {
                continue;
            }
            sb.append(c);
        }
        if (sb.isEmpty()) {
            return null;
        }
        return sb.toString().toUpperCase(Locale.ROOT);
    }

    /**
     * 对单条恢复码执行加盐 PBKDF2-HMAC-SHA256 慢哈希
     *
     * @param rawCode    恢复码明文
     * @param iterations 迭代次数
     * @param separator  配置的分隔符（可选）
     * @return {@code $pbkdf2-sha256$...} 自描述慢哈希串
     */
    public static String hash(String rawCode, int iterations, String separator) {
        validateIterations(iterations);
        String normalized = normalize(rawCode, separator);
        if (normalized == null) {
            throw new BusinessException(MfaResultCode.RECOVERY_CODE_INVALID, "恢复码明文不能为空");
        }
        return PasswordUtil.hash(normalized, iterations);
    }

    /**
     * 校验单条恢复码明文与存储哈希是否匹配（输入或哈希格式非法时安全返回 {@code false}）
     *
     * @param rawCode     用户输入的恢复码
     * @param encodedHash 持久化存储的 PBKDF2 哈希串
     * @param separator   配置的分隔符（可选）
     * @return 匹配返回 {@code true}
     */
    public static boolean verify(String rawCode, String encodedHash, String separator) {
        String normalized = normalize(rawCode, separator);
        if (normalized == null || encodedHash == null || encodedHash.isBlank()) {
            return false;
        }
        return PasswordUtil.matches(normalized, encodedHash);
    }

    /**
     * 无早退全量扫描匹配恢复码，返回首个命中索引与对应存储哈希（防止通过响应耗时推测命中位置）
     *
     * @param rawCode       用户输入的恢复码
     * @param encodedHashes 账号尚存的恢复码哈希列表
     * @param separator     配置的分隔符（可选）
     * @return {@link RecoveryCodeMatchResult}
     */
    public static RecoveryCodeMatchResult match(String rawCode, List<String> encodedHashes, String separator) {
        String normalized = normalize(rawCode, separator);
        if (normalized == null || encodedHashes == null || encodedHashes.isEmpty()) {
            return RecoveryCodeMatchResult.notMatched();
        }
        int matchedIndex = -1;
        String matchedHash = null;
        for (int i = 0; i < encodedHashes.size(); i++) {
            String candidateHash = encodedHashes.get(i);
            boolean isMatch = candidateHash != null
                    && !candidateHash.isBlank()
                    && PasswordUtil.matches(normalized, candidateHash);
            if (isMatch && matchedIndex < 0) {
                matchedIndex = i;
                matchedHash = candidateHash;
            }
        }
        return matchedIndex >= 0
                ? RecoveryCodeMatchResult.matched(matchedIndex, matchedHash)
                : RecoveryCodeMatchResult.notMatched();
    }

    /**
     * 检测已存储恢复码哈希的迭代次数是否低于目标基线（需在核销或重置时升级）
     *
     * @param encodedHash      已存储恢复码哈希
     * @param targetIterations 目标迭代次数
     * @return 低于目标迭代次数返回 {@code true}
     */
    public static boolean needsRehash(String encodedHash, int targetIterations) {
        validateIterations(targetIterations);
        return PasswordUtil.needsUpgrade(encodedHash, targetIterations);
    }

    private static String generateSinglePlainCode(int codeLength, int groupSize, String separator) {
        int sepLen = (groupSize > 0 && separator != null) ? separator.length() : 0;
        int extraCapacity = groupSize > 0 ? ((codeLength - 1) / groupSize) * sepLen : 0;
        StringBuilder sb = new StringBuilder(codeLength + extraCapacity);
        for (int i = 0; i < codeLength; i++) {
            if (groupSize > 0 && i > 0 && i % groupSize == 0) {
                sb.append(separator);
            }
            sb.append(ALPHABET_CHARS[SECURE_RANDOM.nextInt(ALPHABET_CHARS.length)]);
        }
        return sb.toString();
    }

    private static void validateGenerationParams(int count, int codeLength, int groupSize, String separator) {
        MfaProperties.RecoveryProperties check = new MfaProperties.RecoveryProperties();
        check.setCount(count);
        check.setCodeLength(codeLength);
        check.setGroupSize(groupSize);
        check.setSeparator(separator);
        check.validate();
    }

    private static void validateIterations(int iterations) {
        if (iterations < PasswordUtil.MIN_ITERATIONS || iterations > PasswordUtil.MAX_ITERATIONS) {
            throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID,
                    "恢复码 PBKDF2 迭代次数必须在 ["
                            + PasswordUtil.MIN_ITERATIONS + ", " + PasswordUtil.MAX_ITERATIONS
                            + "] 范围内，实际值: " + iterations);
        }
    }
}
