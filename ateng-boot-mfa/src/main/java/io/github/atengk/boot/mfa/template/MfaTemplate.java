package io.github.atengk.boot.mfa.template;

import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.mfa.core.OtpAuthUriCodec;
import io.github.atengk.boot.mfa.core.RecoveryCodeEngine;
import io.github.atengk.boot.mfa.core.TotpEngine;
import io.github.atengk.boot.mfa.enums.MfaVerifyFailureReason;
import io.github.atengk.boot.mfa.enums.TotpAlgorithm;
import io.github.atengk.boot.mfa.event.MfaTotpVerifiedEvent;
import io.github.atengk.boot.mfa.exception.MfaResultCode;
import io.github.atengk.boot.mfa.model.RecoveryCodeBatch;
import io.github.atengk.boot.mfa.model.RecoveryCodeMatchResult;
import io.github.atengk.boot.mfa.model.TotpEnrollment;
import io.github.atengk.boot.mfa.model.TotpOptions;
import io.github.atengk.boot.mfa.model.TotpUri;
import io.github.atengk.boot.mfa.model.TotpVerifyResult;
import io.github.atengk.boot.mfa.properties.MfaProperties;
import io.github.atengk.boot.mfa.replay.InMemoryMfaReplayGuard;
import io.github.atengk.boot.mfa.replay.MfaReplayGuard;
import org.springframework.context.ApplicationEventPublisher;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * MFA 多因素认证无状态主操作门面
 * <p>
 * 聚合 RFC 6238 TOTP 动态口令签发与校验、RFC 3986 安全 {@code otpauth://totp/} URI 双向编解码、
 * 同时间窗严格单调高水位防重放守卫（{@link MfaReplayGuard}）及高熵一次性恢复码核销原语，
 * 严守“纯基础原语下沉、业务持久化与控制器留上层”的架构边界。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
public class MfaTemplate {

    private final MfaProperties properties;
    private final MfaReplayGuard replayGuard;
    private final Clock clock;
    private final ApplicationEventPublisher eventPublisher;

    /**
     * 使用默认配置与单机有界防重放守卫构造（支持脱网离线直接使用）
     */
    public MfaTemplate() {
        this(new MfaProperties(), new InMemoryMfaReplayGuard(), Clock.systemUTC(), null);
    }

    /**
     * 使用指定配置与防重放守卫构造
     *
     * @param properties  MFA 配置属性
     * @param replayGuard 同时间步防重放守卫实现
     */
    public MfaTemplate(MfaProperties properties, MfaReplayGuard replayGuard) {
        this(properties, replayGuard, Clock.systemUTC(), null);
    }

    /**
     * 全参构造受管 MFA 操作门面
     *
     * @param properties     MFA 配置属性（非空且启动即校验）
     * @param replayGuard    同时间步防重放守卫实现（非空）
     * @param clock          时间源（为空时回退 {@link Clock#systemUTC()}）
     * @param eventPublisher Spring 领域事件发布器（可为 {@code null}）
     */
    public MfaTemplate(MfaProperties properties,
                       MfaReplayGuard replayGuard,
                       Clock clock,
                       ApplicationEventPublisher eventPublisher) {
        if (properties == null) {
            throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID, "MfaProperties 不能为空");
        }
        properties.validate();
        if (replayGuard == null) {
            throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID, "MfaReplayGuard 不能为空");
        }
        this.properties = properties;
        this.replayGuard = replayGuard;
        this.clock = clock != null ? clock : Clock.systemUTC();
        this.eventPublisher = eventPublisher;
    }

    // ==================== TOTP 密钥与开户编排 ====================

    /**
     * 按全局默认算法推荐密钥长度生成无填充 Base32 TOTP 密钥
     *
     * @return 无填充大写 Base32 密钥字符串
     */
    public String generateSecret() {
        return generateSecret(properties.getTotp().getAlgorithm());
    }

    /**
     * 按指定 TOTP 算法推荐字节长度（SHA1=20B、SHA256=32B、SHA512=64B）生成无填充 Base32 密钥
     *
     * @param algorithm TOTP 算法枚举
     * @return 无填充大写 Base32 密钥字符串
     */
    public String generateSecret(TotpAlgorithm algorithm) {
        if (algorithm == null) {
            throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID, "TOTP 算法不能为空");
        }
        return TotpEngine.generateSecret(algorithm.getRecommendedSecretBytes());
    }

    /**
     * 生成指定熵字节长度的无填充 Base32 TOTP 密钥（安全下限 16 字节）
     *
     * @param byteLength 随机熵字节数（16 ~ 128）
     * @return 无填充大写 Base32 密钥字符串
     */
    public String generateSecret(int byteLength) {
        return TotpEngine.generateSecret(byteLength);
    }

    /**
     * 使用全局默认参数构建标准 RFC 3986 {@code otpauth://totp/} 绑定 URI
     *
     * @param issuer  签发方名称（传入 {@code null} 时自动回退全局 {@code ateng.boot.mfa.totp.issuer}）
     * @param account 用户账户标识
     * @param secret  Base32 密钥
     * @return RFC 3986 标准 {@code otpauth://totp/} 字符串
     */
    public String buildTotpUri(String issuer, String account, String secret) {
        return buildTotpUri(issuer, account, secret, null);
    }

    /**
     * 使用可选覆盖参数构建标准 RFC 3986 {@code otpauth://totp/} 绑定 URI
     *
     * @param issuer  签发方名称（传入 {@code null} 时自动回退全局 {@code ateng.boot.mfa.totp.issuer}）
     * @param account 用户账户标识
     * @param secret  Base32 密钥
     * @param options 单次参数覆盖项（可为 {@code null}）
     * @return RFC 3986 标准 {@code otpauth://totp/} 字符串
     */
    public String buildTotpUri(String issuer, String account, String secret, TotpOptions options) {
        TotpOptions resolved = resolveOptions(options);
        String effectiveIssuer = issuer != null ? issuer : properties.getTotp().getIssuer();
        return OtpAuthUriCodec.buildTotpUri(effectiveIssuer, account, secret, resolved);
    }

    /**
     * 对称解析并严格校验 {@code otpauth://totp/} 绑定 URI
     *
     * @param uri 待解析的 URI 字符串
     * @return 强类型不可变 {@link TotpUri}（{@code toString()} 已脱敏密钥）
     */
    public TotpUri parseTotpUri(String uri) {
        return OtpAuthUriCodec.parseTotpUri(uri);
    }

    /**
     * 使用全局默认配置执行一站式 TOTP 启用开户（生成密钥并组装安全 {@code otpauth://totp/} URI）
     *
     * @param issuer  签发方名称（传入 {@code null} 时自动回退全局配置）
     * @param account 用户账户标识
     * @return {@link TotpEnrollment} 开户载体
     */
    public TotpEnrollment createTotpEnrollment(String issuer, String account) {
        return createTotpEnrollment(issuer, account, null);
    }

    /**
     * 使用可选覆盖参数执行一站式 TOTP 启用开户
     *
     * @param issuer  签发方名称（传入 {@code null} 时自动回退全局配置）
     * @param account 用户账户标识
     * @param options 单次参数覆盖项（可为 {@code null}）
     * @return {@link TotpEnrollment} 开户载体
     */
    public TotpEnrollment createTotpEnrollment(String issuer, String account, TotpOptions options) {
        TotpOptions resolved = resolveOptions(options);
        String effectiveIssuer = issuer != null ? issuer : properties.getTotp().getIssuer();
        String secret = generateSecret(resolved.getAlgorithm());
        String uri = OtpAuthUriCodec.buildTotpUri(effectiveIssuer, account, secret, resolved);
        return new TotpEnrollment(
                secret,
                uri,
                effectiveIssuer.trim(),
                account.trim(),
                resolved.getAlgorithm(),
                resolved.getDigits(),
                resolved.getPeriod()
        );
    }

    // ==================== TOTP 口令生成与双轨校验 ====================

    /**
     * 基于当前系统时间与全局默认配置生成 TOTP 动态口令
     *
     * @param secret Base32 密钥
     * @return 定长数字验证码
     */
    public String generateTotpCode(String secret) {
        return generateTotpCode(secret, Instant.now(clock), null);
    }

    /**
     * 基于指定时间戳与全局默认配置生成 TOTP 动态口令
     *
     * @param secret    Base32 密钥
     * @param timestamp 目标时间戳
     * @return 定长数字验证码
     */
    public String generateTotpCode(String secret, Instant timestamp) {
        return generateTotpCode(secret, timestamp, null);
    }

    /**
     * 基于指定时间戳与覆写选项生成 TOTP 动态口令
     *
     * @param secret    Base32 密钥
     * @param timestamp 目标时间戳
     * @param options   单次参数覆盖项（可为 {@code null}）
     * @return 定长数字验证码
     */
    public String generateTotpCode(String secret, Instant timestamp, TotpOptions options) {
        return TotpEngine.generateCode(secret, timestamp, resolveOptions(options));
    }

    /**
     * 无状态纯算校验 TOTP 动态口令（不写入或不检查防重放水位，适用于绑定前试算或宿主自行防重放场景）
     *
     * @param secret Base32 密钥
     * @param code   待校验动态口令
     * @return {@link TotpVerifyResult} 校验结果
     */
    public TotpVerifyResult verifyTotpStateless(String secret, String code) {
        return verifyTotpStateless(secret, code, Instant.now(clock), null);
    }

    /**
     * 基于指定时间戳与覆写选项执行无状态纯算校验
     *
     * @param secret    Base32 密钥
     * @param code      待校验动态口令
     * @param timestamp 验证时间戳
     * @param options   单次参数覆盖项（可为 {@code null}）
     * @return {@link TotpVerifyResult} 校验结果
     */
    public TotpVerifyResult verifyTotpStateless(String secret,
                                                String code,
                                                Instant timestamp,
                                                TotpOptions options) {
        return TotpEngine.verifyStateless(secret, code, timestamp, resolveOptions(options));
    }

    /**
     * 非异常探测模式正式校验 TOTP 口令并执行同时间窗防重放保护
     * <p>
     * 校验流程：全窗口恒定时间验证 -> 仅命中后原子推进 {@link MfaReplayGuard} 高水位 -> 发布 {@link MfaTotpVerifiedEvent}。
     * </p>
     *
     * @param subjectKey 受保护主体标识（如 {@code user:1001} 或 {@code tenantA:user:1001}）
     * @param secret     Base32 密钥
     * @param code       待校验动态口令
     * @return 结构化 {@link TotpVerifyResult}（区分格式非法、不匹配与重放拦截）
     */
    public TotpVerifyResult verifyTotp(String subjectKey, String secret, String code) {
        return verifyTotp(subjectKey, secret, code, Instant.now(clock), null);
    }

    /**
     * 基于指定时间戳与覆写选项的非异常探测模式正式校验（含同时间窗防重放保护）
     *
     * @param subjectKey 受保护主体标识
     * @param secret     Base32 密钥
     * @param code       待校验动态口令
     * @param timestamp  验证时间戳
     * @param options    单次参数覆盖项（可为 {@code null}）
     * @return 结构化 {@link TotpVerifyResult}
     */
    public TotpVerifyResult verifyTotp(String subjectKey,
                                       String secret,
                                       String code,
                                       Instant timestamp,
                                       TotpOptions options) {
        String normalizedSubject = InMemoryMfaReplayGuard.validateSubjectKey(subjectKey);
        TotpOptions resolved = resolveOptions(options);
        TotpVerifyResult stateless = TotpEngine.verifyStateless(secret, code, timestamp, resolved);

        if (!stateless.valid()) {
            publishVerifiedEvent(normalizedSubject, stateless, timestamp);
            return stateless;
        }

        Duration replayTtl = computeReplayTtl(resolved);
        boolean acquired = replayGuard.tryAcquire(normalizedSubject, stateless.matchedStep(), replayTtl);
        TotpVerifyResult finalResult = acquired
                ? stateless
                : TotpVerifyResult.failure(MfaVerifyFailureReason.REPLAYED);
        publishVerifiedEvent(normalizedSubject, finalResult, timestamp);
        return finalResult;
    }

    /**
     * 快速失败模式正式校验 TOTP 口令并执行同时间窗防重放保护（失败时抛出语义化 {@link BusinessException}）
     *
     * @param subjectKey 受保护主体标识
     * @param secret     Base32 密钥
     * @param code       待校验动态口令
     * @return 通过时返回结构化 {@link TotpVerifyResult}（含命中步长与漂移量）
     * @throws BusinessException 格式非法抛 {@link MfaResultCode#TOTP_CODE_FORMAT_INVALID}、
     *                           重放拦截抛 {@link MfaResultCode#TOTP_CODE_REPLAYED}、
     *                           不匹配或过期抛 {@link MfaResultCode#TOTP_CODE_INVALID}
     */
    public TotpVerifyResult verifyTotpOrThrow(String subjectKey, String secret, String code) {
        return verifyTotpOrThrow(subjectKey, secret, code, Instant.now(clock), null);
    }

    /**
     * 基于指定时间戳与覆写选项的快速失败模式正式校验
     *
     * @param subjectKey 受保护主体标识
     * @param secret     Base32 密钥
     * @param code       待校验动态口令
     * @param timestamp  验证时间戳
     * @param options    单次参数覆盖项（可为 {@code null}）
     * @return 通过时返回 {@link TotpVerifyResult}
     */
    public TotpVerifyResult verifyTotpOrThrow(String subjectKey,
                                              String secret,
                                              String code,
                                              Instant timestamp,
                                              TotpOptions options) {
        TotpVerifyResult result = verifyTotp(subjectKey, secret, code, timestamp, options);
        if (result.valid()) {
            return result;
        }
        MfaResultCode errorCode = switch (result.failureReason()) {
            case INVALID_FORMAT -> MfaResultCode.TOTP_CODE_FORMAT_INVALID;
            case REPLAYED -> MfaResultCode.TOTP_CODE_REPLAYED;
            case MISMATCH, NONE -> MfaResultCode.TOTP_CODE_INVALID;
        };
        throw new BusinessException(errorCode);
    }

    /**
     * 对称清理指定主体的防重放高水位状态（用于 MFA 解绑或密钥轮换重建）
     *
     * @param subjectKey 受保护主体标识
     */
    public void clearReplayState(String subjectKey) {
        replayGuard.clear(subjectKey);
    }

    /**
     * 只读查询指定主体当前尚未过期的最高已消费 TOTP 时间步长
     *
     * @param subjectKey 受保护主体标识
     * @return 最近一次已接受的时间步长；无有效记录返回 {@code null}
     */
    public Long getLastAcceptedStep(String subjectKey) {
        return replayGuard.getLastAcceptedStep(subjectKey);
    }

    // ==================== 一次性紧急恢复码 ====================

    /**
     * 按全局默认参数生成成对的一次性恢复码明文与 PBKDF2 慢哈希列表
     *
     * @return {@link RecoveryCodeBatch}
     */
    public RecoveryCodeBatch generateRecoveryCodes() {
        MfaProperties.RecoveryProperties recovery = properties.getRecovery();
        return RecoveryCodeEngine.generateBatch(
                recovery.getCount(),
                recovery.getCodeLength(),
                recovery.getGroupSize(),
                recovery.getSeparator(),
                recovery.getPbkdf2Iterations()
        );
    }

    /**
     * 生成指定数量的一次性恢复码批次（复用全局长度、分组与迭代配置）
     *
     * @param count 恢复码数量（1 ~ 100）
     * @return {@link RecoveryCodeBatch}
     */
    public RecoveryCodeBatch generateRecoveryCodes(int count) {
        MfaProperties.RecoveryProperties recovery = properties.getRecovery();
        return RecoveryCodeEngine.generateBatch(
                count,
                recovery.getCodeLength(),
                recovery.getGroupSize(),
                recovery.getSeparator(),
                recovery.getPbkdf2Iterations()
        );
    }

    /**
     * 使用自定义数量、字符长度与分组格式生成一次性恢复码批次
     *
     * @param count      数量（1 ~ 100）
     * @param codeLength 去分隔符后的有效字符长度（8 ~ 32）
     * @param groupSize  分组步长（0 表示不分组）
     * @param separator  分组分隔符
     * @return {@link RecoveryCodeBatch}
     */
    public RecoveryCodeBatch generateRecoveryCodes(int count, int codeLength, int groupSize, String separator) {
        return RecoveryCodeEngine.generateBatch(
                count,
                codeLength,
                groupSize,
                separator,
                properties.getRecovery().getPbkdf2Iterations()
        );
    }

    /**
     * 仅生成指定数量的明文恢复码列表（适合延迟按需哈希或异步预处理场景）
     *
     * @param count 恢复码数量（1 ~ 100）
     * @return 不可变明文恢复码列表
     */
    public List<String> generatePlainRecoveryCodes(int count) {
        MfaProperties.RecoveryProperties recovery = properties.getRecovery();
        return RecoveryCodeEngine.generatePlainCodes(
                count,
                recovery.getCodeLength(),
                recovery.getGroupSize(),
                recovery.getSeparator()
        );
    }

    /**
     * 使用全局配置的 PBKDF2 迭代次数对单条恢复码生成加盐慢哈希
     *
     * @param rawCode 明文恢复码
     * @return 自描述 PBKDF2-HMAC-SHA256 存储哈希串
     */
    public String hashRecoveryCode(String rawCode) {
        return hashRecoveryCode(rawCode, properties.getRecovery().getPbkdf2Iterations());
    }

    /**
     * 使用指定迭代次数对单条恢复码生成加盐慢哈希
     *
     * @param rawCode    明文恢复码
     * @param iterations PBKDF2 迭代次数
     * @return 自描述 PBKDF2-HMAC-SHA256 存储哈希串
     */
    public String hashRecoveryCode(String rawCode, int iterations) {
        return RecoveryCodeEngine.hash(rawCode, iterations, properties.getRecovery().getSeparator());
    }

    /**
     * 核验单条恢复码与持久化哈希是否匹配（自动忽略空白、连字符与大小写差异，不抛出异常）
     *
     * @param rawCode    用户提交的恢复码
     * @param hashedCode 持久化存储的恢复码哈希
     * @return 匹配返回 {@code true}；格式非法或未匹配返回 {@code false}
     */
    public boolean verifyRecoveryCode(String rawCode, String hashedCode) {
        return RecoveryCodeEngine.verify(rawCode, hashedCode, properties.getRecovery().getSeparator());
    }

    /**
     * 无早退全量扫描匹配恢复码哈希列表，返回命中的 0-based 索引与哈希以便宿主原子消费删除
     *
     * @param rawCode     用户提交的恢复码
     * @param hashedCodes 用户当前尚未使用的恢复码哈希集合
     * @return {@link RecoveryCodeMatchResult}
     */
    public RecoveryCodeMatchResult matchRecoveryCode(String rawCode, List<String> hashedCodes) {
        return RecoveryCodeEngine.match(rawCode, hashedCodes, properties.getRecovery().getSeparator());
    }

    /**
     * 判断已存储的恢复码哈希是否低于当前配置的 PBKDF2 迭代基线（需要平滑升级）
     *
     * @param hashedCode 已存储恢复码哈希
     * @return 若低于当前基线返回 {@code true}
     */
    public boolean needsRecoveryCodeRehash(String hashedCode) {
        return RecoveryCodeEngine.needsRehash(hashedCode, properties.getRecovery().getPbkdf2Iterations());
    }

    private TotpOptions resolveOptions(TotpOptions options) {
        return options == null
                ? TotpOptions.fromDefaults(properties.getTotp())
                : options.resolveWith(properties.getTotp());
    }

    private Duration computeReplayTtl(TotpOptions resolved) {
        long windowCount = 2L * resolved.getAllowedSkew() + 1L;
        return resolved.getPeriod()
                .multipliedBy(windowCount)
                .plus(properties.getReplay().getExtraTtl());
    }

    private void publishVerifiedEvent(String subjectKey, TotpVerifyResult result, Instant occurredAt) {
        if (eventPublisher == null) {
            return;
        }
        eventPublisher.publishEvent(new MfaTotpVerifiedEvent(
                this,
                subjectKey,
                result.valid(),
                result.failureReason(),
                result.matchedStep(),
                result.stepDrift(),
                occurredAt
        ));
    }
}
