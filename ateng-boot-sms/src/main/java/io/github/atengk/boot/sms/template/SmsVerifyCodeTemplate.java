package io.github.atengk.boot.sms.template;

import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.util.BusinessAssert;
import io.github.atengk.boot.core.util.DesensitizeUtil;
import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.sms.exception.SmsException;
import io.github.atengk.boot.sms.exception.SmsRateLimitException;
import io.github.atengk.boot.sms.exception.SmsVerifyCodeException;
import io.github.atengk.boot.sms.limiter.SmsRateLimitPermit;
import io.github.atengk.boot.sms.limiter.SmsRateLimiter;
import io.github.atengk.boot.sms.model.SmsChannel;
import io.github.atengk.boot.sms.model.SmsRequest;
import io.github.atengk.boot.sms.model.SmsResult;
import io.github.atengk.boot.sms.properties.SmsProperties;
import io.github.atengk.boot.sms.properties.SmsVerifyCodeProperties;
import io.github.atengk.boot.sms.repository.SmsVerifyCodeRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.util.StringUtils;

import java.security.SecureRandom;
import java.util.Random;

/**
 * 验证码全生命周期治理专职门面
 * 整合频控防刷、冷却拦截、随机生成、发信投递、防爆破输错冻结与原子核销防重放
 *
 * @author Ateng
 * @since 2026-11-02
 */
@Slf4j
public class SmsVerifyCodeTemplate {

    private static final String DEFAULT_VERIFY_TEMPLATE_ID = "SMS_VERIFY_CODE";
    private static final String NUMBERS = "0123456789";
    private static final String UPPER_CHARS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ";
    private static final String ALL_CHARS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";

    private final SmsTemplate smsTemplate;
    private final SmsProperties properties;
    private final SmsRateLimiter rateLimiter;
    private final SmsVerifyCodeRepository repository;
    private final SmsVerifyCodeNamespaceResolver namespaceResolver;
    private final Random random = new SecureRandom();

    public SmsVerifyCodeTemplate(SmsTemplate smsTemplate,
                                 SmsProperties properties,
                                 SmsRateLimiter rateLimiter,
                                 SmsVerifyCodeRepository repository) {
        this(smsTemplate, properties, rateLimiter, repository, null);
    }

    public SmsVerifyCodeTemplate(SmsTemplate smsTemplate,
                                 SmsProperties properties,
                                 SmsRateLimiter rateLimiter,
                                 SmsVerifyCodeRepository repository,
                                 SmsVerifyCodeNamespaceResolver namespaceResolver) {
        this.smsTemplate = smsTemplate;
        this.properties = properties != null ? properties : new SmsProperties();
        this.rateLimiter = rateLimiter;
        this.repository = repository;
        this.namespaceResolver = namespaceResolver;
    }

    /**
     * 生成验证码并通过短信发送（使用默认模板与渠道）
     *
     * @param phone   目标手机号
     * @param bizType 业务类型标识（如 "login", "register"）
     * @return 生成的验证码明文
     */
    public String generateAndSend(String phone, String bizType) {
        return generateAndSend(phone, bizType, null, null, null);
    }

    /**
     * 生成验证码并通过短信发送（指定模板ID）
     *
     * @param phone      目标手机号
     * @param bizType    业务类型标识
     * @param templateId 短信模板ID
     * @return 生成的验证码明文
     */
    public String generateAndSend(String phone, String bizType, String templateId) {
        return generateAndSend(phone, bizType, templateId, null, null);
    }

    /**
     * 生成验证码并通过短信发送（指定模板、渠道与签名）
     *
     * @param phone      目标手机号
     * @param bizType    业务类型标识
     * @param templateId 短信模板ID
     * @param channel    指定短信渠道名
     * @param signName   覆盖短信签名
     * @return 生成的验证码明文
     */
    public String generateAndSend(String phone, String bizType, String templateId, String channel, String signName) {
        return generateAndSend(phone, bizType, templateId, channel, signName, null);
    }

    /**
     * 生成验证码并通过短信发送（支持 IP 协同防刷）
     *
     * @param phone      目标手机号
     * @param bizType    业务类型标识
     * @param templateId 短信模板ID
     * @param channel    指定短信渠道名
     * @param signName   覆盖短信签名
     * @param ip         客户端 IP 地址（支持协同防刷）
     * @return 生成的验证码明文
     */
    public String generateAndSend(String phone, String bizType, String templateId, String channel, String signName, String ip) {
        return generateAndSend(phone, bizType, templateId, channel, signName, ip, null);
    }

    /**
     * 按隔离命名空间（如租户 ID）生成并发送验证码（使用默认模板与渠道）
     *
     * @param namespace 隔离命名空间/租户 ID（可为空）
     * @param phone     目标手机号
     * @param bizType   业务类型标识
     * @return 生成的验证码明文
     */
    public String generateAndSendForNamespace(String namespace, String phone, String bizType) {
        return generateAndSend(phone, bizType, null, null, null, null, namespace);
    }

    /**
     * 生成验证码并通过短信发送（支持 IP 协同防刷与命名空间/租户隔离）
     *
     * @param phone      目标手机号
     * @param bizType    业务类型标识
     * @param templateId 短信模板ID
     * @param channel    指定短信渠道名
     * @param signName   覆盖短信签名
     * @param ip         客户端 IP 地址（支持协同防刷）
     * @param namespace  隔离命名空间/租户 ID（为 null 时按 SPI 或全局开关解析）
     * @return 生成的验证码明文
     */
    public String generateAndSend(String phone, String bizType, String templateId,
                                  String channel, String signName, String ip, String namespace) {
        BusinessAssert.hasText(phone, "目标手机号不能为空");
        SmsVerifyCodeProperties codeProp = resolveVerifyCodeProperties();
        String effectiveNamespace = resolveEffectiveNamespace(namespace, codeProp);
        String rateLimitNamespace = resolveRateLimitNamespace(effectiveNamespace);

        // 1. 前置重发冷却防刷拦截（前置于滑动窗口，避免虚耗频控配额）
        repository.checkCooldown(effectiveNamespace, phone, bizType);

        // 2. 滑动窗口频控防刷检查（使用独立 verify: 命名空间与普通通知频控严格隔离，支持租户、手机号与独立 IP 协同）
        SmsRateLimitPermit rateLimitPermit = null;
        if (rateLimiter != null) {
            try {
                rateLimitPermit = rateLimiter.acquireWithPermit(rateLimitNamespace, phone, ip);
            } catch (SmsRateLimitException rateEx) {
                if (smsTemplate != null && smsTemplate.getMetricsRecorder() != null) {
                    smsTemplate.getMetricsRecorder().recordRateLimited("verify", channel);
                }
                throw rateEx;
            }
        }

        // 3. 生成随机安全验证码并写入仓储
        String code = generateCode(codeProp);
        try {
            repository.save(
                    effectiveNamespace,
                    phone,
                    bizType,
                    code,
                    codeProp.getTtl(),
                    codeProp.getResendInterval(),
                    codeProp.getMaxRetryAttempts()
            );
        } catch (RuntimeException saveEx) {
            rollbackRateLimitIfNeeded(codeProp, rateLimitPermit);
            throw saveEx;
        }

        try {
            // 4. 级联解析目标模板与执行渠道：显式入参 -> verifyCode.defaultTemplateId -> 解析后渠道 defaultTemplateId -> 默认兜底常量
            ChannelAndTemplate resolved = resolveTargetTemplate(templateId, codeProp, channel);

            // 5. 组装发信请求并投递（使用唯一流水 bizId 防止跨租户/跨用户在开启出站幂等时互相误拦截）
            SmsRequest request = SmsRequest.newBuilder(phone, resolved.templateId())
                    .param("code", code)
                    .channel(resolved.channelName())
                    .signName(signName)
                    .bizId(buildVerifyBizId(effectiveNamespace, bizType))
                    .urgent(true)
                    .skipRateLimit(true)
                    .build();

            log.info("[SmsVerifyCodeTemplate] 触发验证码短信投递 -> 目标号码: {}, 业务类型: {}, 模板ID: {}",
                    DesensitizeUtil.mobilePhone(phone), bizType, resolved.templateId());

            SmsResult result = smsTemplate.send(request);
            if (!result.isSuccess()) {
                log.warn("[SmsVerifyCodeTemplate] 验证码发送失败，回滚作废验证码并退还频控配额: {}", result.getRawMessage());
                repository.remove(effectiveNamespace, phone, bizType);
                rollbackRateLimitIfNeeded(codeProp, rateLimitPermit);
                String msg = result.getRawMessage() != null ? result.getRawMessage() : "厂商发信拒绝";
                throw new SmsVerifyCodeException("验证码短信发送失败: " + msg);
            }
        } catch (Exception ex) {
            repository.remove(effectiveNamespace, phone, bizType);
            rollbackRateLimitIfNeeded(codeProp, rateLimitPermit);
            if (ex instanceof SmsException se) {
                throw se;
            }
            throw new SmsVerifyCodeException("验证码短信发送异常: " + ex.getMessage(), ex);
        }

        return code;
    }

    /**
     * 校验并原子核销验证码（防重放攻击与防暴力破解）
     * 校验成功后立即物理销毁验证码
     * 校验失败自动扣减重试次数，连续输错达到上限自动作废并冻结
     *
     * @param phone   目标手机号
     * @param code    待核验的验证码
     * @param bizType 业务类型标识
     * @return true 表示验证通过
     */
    public boolean verify(String phone, String code, String bizType) {
        return verify(null, phone, code, bizType);
    }

    /**
     * 按隔离命名空间校验并原子核销验证码
     *
     * @param namespace 隔离命名空间/租户 ID（可为空）
     * @param phone     目标手机号
     * @param code      待核验的验证码
     * @param bizType   业务类型标识
     * @return true 表示验证通过
     */
    public boolean verify(String namespace, String phone, String code, String bizType) {
        SmsVerifyCodeProperties codeProp = resolveVerifyCodeProperties();
        return repository.verify(resolveEffectiveNamespace(namespace, codeProp), phone, code, bizType);
    }

    /**
     * 只读核对验证码（不删除，不扣减重试次数，供前置预校验使用）
     *
     * @param phone   目标手机号
     * @param code    待核对的验证码
     * @param bizType 业务类型标识
     * @return true 表示验证码有效且正确
     */
    public boolean check(String phone, String code, String bizType) {
        return check(null, phone, code, bizType);
    }

    /**
     * 按隔离命名空间只读核对验证码
     *
     * @param namespace 隔离命名空间/租户 ID（可为空）
     * @param phone     目标手机号
     * @param code      待核对的验证码
     * @param bizType   业务类型标识
     * @return true 表示验证码有效且正确
     */
    public boolean check(String namespace, String phone, String code, String bizType) {
        SmsVerifyCodeProperties codeProp = resolveVerifyCodeProperties();
        return repository.check(resolveEffectiveNamespace(namespace, codeProp), phone, code, bizType);
    }

    /**
     * 主动作废并清除指定手机号的验证码
     *
     * @param phone   目标手机号
     * @param bizType 业务类型标识
     */
    public void invalidate(String phone, String bizType) {
        invalidate(null, phone, bizType);
    }

    /**
     * 按隔离命名空间主动作废并清除指定手机号的验证码
     *
     * @param namespace 隔离命名空间/租户 ID（可为空）
     * @param phone     目标手机号
     * @param bizType   业务类型标识
     */
    public void invalidate(String namespace, String phone, String bizType) {
        SmsVerifyCodeProperties codeProp = resolveVerifyCodeProperties();
        repository.remove(resolveEffectiveNamespace(namespace, codeProp), phone, bizType);
    }

    private SmsVerifyCodeProperties resolveVerifyCodeProperties() {
        return properties.getVerifyCode() != null
                ? properties.getVerifyCode()
                : new SmsVerifyCodeProperties();
    }

    private void rollbackRateLimitIfNeeded(SmsVerifyCodeProperties codeProp, SmsRateLimitPermit permit) {
        if (rateLimiter != null && permit != null && !permit.isEmpty() && codeProp.isRollbackRateLimitOnFailure()) {
            rateLimiter.rollback(permit);
        }
    }

    private String resolveEffectiveNamespace(String explicitNamespace, SmsVerifyCodeProperties codeProp) {
        if (StringUtils.hasText(explicitNamespace)) {
            return explicitNamespace.trim();
        }
        if (namespaceResolver != null) {
            String resolved = namespaceResolver.resolveNamespace();
            if (StringUtils.hasText(resolved)) {
                return resolved.trim();
            }
        }
        if (codeProp != null && codeProp.isTenantIsolationEnabled()) {
            String tenantId = TenantContextHolder.getTenantId();
            if (StringUtils.hasText(tenantId)) {
                return tenantId.trim();
            }
        }
        return null;
    }

    private static String resolveRateLimitNamespace(String effectiveNamespace) {
        return StringUtils.hasText(effectiveNamespace)
                ? "verify:" + effectiveNamespace.trim()
                : "verify";
    }

    private static String buildVerifyBizId(String effectiveNamespace, String bizType) {
        String normalizedBizType = StringUtils.hasText(bizType) ? bizType.trim() : "verify";
        String prefix = StringUtils.hasText(effectiveNamespace)
                ? effectiveNamespace.trim() + ":" + normalizedBizType
                : normalizedBizType;
        return prefix + ":" + IdUtil.fastSimpleUUID();
    }

    private ChannelAndTemplate resolveTargetTemplate(String explicitTemplateId,
                                                     SmsVerifyCodeProperties codeProp,
                                                     String requestedChannel) {
        if (StringUtils.hasText(explicitTemplateId)) {
            return new ChannelAndTemplate(requestedChannel, explicitTemplateId.trim());
        }
        if (StringUtils.hasText(codeProp.getDefaultTemplateId())) {
            return new ChannelAndTemplate(requestedChannel, codeProp.getDefaultTemplateId().trim());
        }
        if (smsTemplate != null) {
            SmsChannel resolvedChannel = smsTemplate.resolveChannel(requestedChannel);
            String pinnedChannel = StringUtils.hasText(requestedChannel) ? requestedChannel : resolvedChannel.getName();
            if (SmsTemplate.LOAD_BALANCE_CHANNEL.equalsIgnoreCase(smsTemplate.resolveChannelName(requestedChannel))) {
                pinnedChannel = resolvedChannel.getName();
            }
            if (StringUtils.hasText(resolvedChannel.getDefaultTemplateId())) {
                return new ChannelAndTemplate(pinnedChannel, resolvedChannel.getDefaultTemplateId().trim());
            }
            return new ChannelAndTemplate(pinnedChannel, DEFAULT_VERIFY_TEMPLATE_ID);
        }
        return new ChannelAndTemplate(requestedChannel, DEFAULT_VERIFY_TEMPLATE_ID);
    }

    /**
     * 生成随机验证码
     */
    private String generateCode(SmsVerifyCodeProperties prop) {
        int length = prop.getLength() > 0 ? prop.getLength() : 6;
        String source = switch (prop.getCharType()) {
            case ALPHA_NUMERIC -> ALL_CHARS;
            case UPPER_NUMERIC -> UPPER_CHARS;
            default -> NUMBERS;
        };

        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append(source.charAt(random.nextInt(source.length())));
        }
        return sb.toString();
    }

    private record ChannelAndTemplate(String channelName, String templateId) {
    }
}
