package io.github.atengk.boot.satoken.defense;

import cn.dev33.satoken.SaManager;
import cn.dev33.satoken.context.SaHolder;
import cn.dev33.satoken.context.model.SaRequest;
import cn.dev33.satoken.stp.StpUtil;
import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.concurrent.ConcurrentLruCache;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.CidrMatcher;
import io.github.atengk.boot.core.util.ConvertUtil;
import io.github.atengk.boot.core.util.ValidatorUtil;
import io.github.atengk.boot.satoken.metrics.SaTokenMetricsRecorder;
import io.github.atengk.boot.satoken.properties.SaTokenProperties;
import io.github.atengk.boot.satoken.util.LoginHelper;
import io.github.atengk.boot.web.util.IpUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.util.ClassUtils;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 登录防暴力破解与防撞库双轨策略治理门面服务
 * <p>
 * 支持“账号连续输错惩罚 + 客户端 IP 零信任提取与频率熔断”双轨防御：
 * <ul>
 *     <li><b>防伪造客户端 IP 嗅探</b>：存在 {@code ateng-boot-web} 时复用 {@code IpUtil} 全局授信代理基线，
 *     无 Web 依赖时启用内置 Fail-Closed 授信代理校验，直连请求严禁信任伪造的 {@code X-Forwarded-For} / {@code X-Real-IP}；</li>
 *     <li><b>Redis 单键原子 Lua 计数</b>：通过单键 Lua 脚本在单次 RTT 内完成 {@code INCR + PEXPIRE + 阈值删除}，
 *     杜绝进程崩溃遗留永不过期计数键及并发 TOCTOU，100% 兼容 Redis Cluster；</li>
 *     <li><b>单机有界单调 LRU 降级</b>：复用 {@code ateng-boot-core} 的 {@link ConcurrentLruCache}（{@link System#nanoTime()} 单调时钟 + O(1) LRU 淘汰），
 *     彻底杜绝 NTP 跳变漂移与 10000 容量打满后 Fail-Open 绕过漏洞。</li>
 * </ul>
 * </p>
 *
 * @author Ateng
 * @since 2026-10-20
 */
@Slf4j
public class LoginFailureLockService {

    /**
     * 账号失败计数 Redis 存储键前缀
     */
    public static final String KEY_PREFIX = "ateng:satoken:login-fail:";

    /**
     * 客户端 IP 失败计数 Redis 存储键前缀
     */
    public static final String KEY_IP_PREFIX = "ateng:satoken:login-fail-ip:";

    /**
     * 客户端 IP 熔断锁定 Redis 存储键前缀
     */
    public static final String KEY_IP_LOCK_PREFIX = "ateng:satoken:login-lock-ip:";

    /**
     * 默认仅信任的标准代理转发头（剔除易伪造的非标准遗留头）
     */
    private static final String HEADER_X_FORWARDED_FOR = "X-Forwarded-For";
    private static final String HEADER_X_REAL_IP = "X-Real-IP";

    /**
     * 本地 IPv4 环回地址
     */
    public static final String LOCAL_IPV4 = "127.0.0.1";

    /**
     * 本地 IPv6 完整环回地址
     */
    public static final String LOCAL_IPV6 = "0:0:0:0:0:0:0:1";

    /**
     * 本地 IPv6 缩写环回地址
     */
    public static final String LOCAL_IPV6_SHORT = "::1";

    /**
     * 过滤标识 unknown
     */
    public static final String UNKNOWN = "unknown";

    /**
     * 单机内存降级容器最大容量上限
     */
    private static final int MAX_LOCAL_FAIL_ENTRIES = 10_000;

    private static final int LOCAL_LOCK_STRIPES = 64;

    private static final boolean WEB_IP_UTIL_PRESENT =
            ClassUtils.isPresent("io.github.atengk.boot.web.util.IpUtil", LoginFailureLockService.class.getClassLoader());

    private static final boolean SERVLET_REQUEST_PRESENT =
            ClassUtils.isPresent("jakarta.servlet.http.HttpServletRequest", LoginFailureLockService.class.getClassLoader());

    private static final boolean REDIS_SCRIPT_SUPPORTED =
            ClassUtils.isPresent("org.springframework.data.redis.core.script.DefaultRedisScript", LoginFailureLockService.class.getClassLoader());

    private final ObjectProvider<StringRedisTemplate> redisTemplateProvider;
    private final SaTokenProperties properties;
    private final SaTokenMetricsRecorder metricsRecorder;

    // 单机内存降级容器（基于 Core ConcurrentLruCache：单调 nanoTime + O(1) LRU 自动淘汰，严禁 Fail-Open）
    private final ConcurrentLruCache<String, AtomicInteger> localFailCache = new ConcurrentLruCache<>(MAX_LOCAL_FAIL_ENTRIES);
    private final ConcurrentLruCache<String, AtomicInteger> localIpFailCache = new ConcurrentLruCache<>(MAX_LOCAL_FAIL_ENTRIES);
    private final ConcurrentLruCache<String, Long> localIpLockCache = new ConcurrentLruCache<>(MAX_LOCAL_FAIL_ENTRIES);
    private final ReentrantLock[] localStripeLocks = new ReentrantLock[LOCAL_LOCK_STRIPES];

    public LoginFailureLockService(ObjectProvider<StringRedisTemplate> redisTemplateProvider, SaTokenProperties properties) {
        this(redisTemplateProvider, properties, SaTokenMetricsRecorder.NOOP);
    }

    public LoginFailureLockService(ObjectProvider<StringRedisTemplate> redisTemplateProvider,
                                   SaTokenProperties properties,
                                   SaTokenMetricsRecorder metricsRecorder) {
        this.redisTemplateProvider = redisTemplateProvider;
        this.properties = properties;
        this.metricsRecorder = metricsRecorder != null ? metricsRecorder : SaTokenMetricsRecorder.NOOP;
        for (int i = 0; i < LOCAL_LOCK_STRIPES; i++) {
            this.localStripeLocks[i] = new ReentrantLock();
        }
    }

    // ==========================================
    // 1. 客户端 IP 零信任自动嗅探与识别处理
    // ==========================================

    /**
     * 从当前 Sa-Token HTTP 请求上下文中透明自动嗅探客户端真实 IP（严格执行授信代理防伪造校验）
     *
     * @return 客户端真实 IP；若上下文无效或提取失败则返回空字符串
     */
    public String sniffClientIp() {
        try {
            if (SaManager.getSaTokenContext() != null && SaManager.getSaTokenContext().isValid()) {
                SaRequest request = SaHolder.getRequest();
                if (request != null) {
                    String ip = extractClientIp(request);
                    if (isValidIp(ip)) {
                        return ip;
                    }
                }
            }
        } catch (Exception ex) {
            log.debug("未能从 SaTokenContext 嗅探客户端 IP: {}", ex.getMessage());
        }

        // 弹性防御：当 SaTokenContext 不可用时，回退至 Spring Web RequestContextHolder
        if (SERVLET_REQUEST_PRESENT) {
            try {
                org.springframework.web.context.request.RequestAttributes attrs =
                        org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
                if (attrs instanceof org.springframework.web.context.request.ServletRequestAttributes servletAttrs) {
                    jakarta.servlet.http.HttpServletRequest servletRequest = servletAttrs.getRequest();
                    if (servletRequest != null) {
                        String ip = extractClientIpFromServletRequest(servletRequest);
                        if (isValidIp(ip)) {
                            return ip;
                        }
                    }
                }
            } catch (Exception ex) {
                log.debug("未能从 RequestContextHolder 嗅探客户端 IP: {}", ex.getMessage());
            }
        }

        return "";
    }

    /**
     * 从指定 SaRequest 中提取客户端真实 IP 地址（Fail-Closed 授信代理校验，杜绝 X-Forwarded-For 伪造绕过）
     *
     * @param request SaRequest 对象
     * @return 客户端真实 IP 地址；若无效则返回空字符串
     */
    public String extractClientIp(SaRequest request) {
        if (request == null) {
            return "";
        }
        if (SERVLET_REQUEST_PRESENT) {
            try {
                Object source = request.getSource();
                if (source instanceof jakarta.servlet.http.HttpServletRequest servletRequest) {
                    return extractClientIpFromServletRequest(servletRequest);
                }
            } catch (Exception ex) {
                log.debug("从 SaRequest 提取底层 HttpServletRequest 失败: {}", ex.getMessage());
            }
        }
        // 非 Servlet 容器定制 SaRequest：仅当显式配置 "*" 信任外部网关透传时才解析转发头，默认 Fail-Closed
        List<String> trustedProxies = getTrustedProxies();
        if (containsWildcardProxy(trustedProxies)) {
            return extractFromForwardHeaders(request.getHeader(HEADER_X_FORWARDED_FOR),
                    request.getHeader(HEADER_X_REAL_IP), trustedProxies, "");
        }
        return "";
    }

    private String extractClientIpFromServletRequest(jakarta.servlet.http.HttpServletRequest servletRequest) {
        if (servletRequest == null) {
            return "";
        }
        List<String> trustedProxies = getTrustedProxies();
        if (WEB_IP_UTIL_PRESENT) {
            try {
                String resolved = WebIpResolver.resolve(servletRequest, trustedProxies);
                return isValidIp(resolved) ? normalizeIp(resolved) : "";
            } catch (Exception ex) {
                log.debug("通过 ateng-boot-web IpUtil 提取客户端 IP 异常，回退内置授信代理校验: {}", ex.getMessage());
            }
        }
        String remoteAddr = normalizeIp(servletRequest.getRemoteAddr());
        if (!isValidIp(remoteAddr)) {
            return "";
        }
        if (trustedProxies.isEmpty() || !isTrustedProxy(remoteAddr, trustedProxies)) {
            return remoteAddr;
        }
        String xff = joinHeaderValues(servletRequest, HEADER_X_FORWARDED_FOR);
        String realIp = servletRequest.getHeader(HEADER_X_REAL_IP);
        return extractFromForwardHeaders(xff, realIp, trustedProxies, remoteAddr);
    }

    private String extractFromForwardHeaders(String xffHeader,
                                             String realIpHeader,
                                             List<String> trustedProxies,
                                             String fallbackIp) {
        if (xffHeader != null && !xffHeader.isBlank()) {
            String[] parts = xffHeader.split(",");
            // 从右向左逆向剥离授信代理跳点，锁定最右侧非授信的真实客户端 IP
            String rightmostValid = null;
            for (int i = parts.length - 1; i >= 0; i--) {
                String candidate = normalizeIp(CidrMatcher.stripPort(parts[i]));
                if (!isValidIp(candidate)) {
                    continue;
                }
                if (rightmostValid == null) {
                    rightmostValid = candidate;
                }
                if (!isTrustedProxy(candidate, trustedProxies)) {
                    return candidate;
                }
            }
            if (rightmostValid != null) {
                return rightmostValid;
            }
        }
        if (realIpHeader != null && !realIpHeader.isBlank()) {
            String candidate = normalizeIp(CidrMatcher.stripPort(realIpHeader));
            if (isValidIp(candidate)) {
                return candidate;
            }
        }
        return fallbackIp;
    }

    private static String joinHeaderValues(jakarta.servlet.http.HttpServletRequest request, String headerName) {
        java.util.Enumeration<String> headers = request.getHeaders(headerName);
        if (headers == null) {
            return request.getHeader(headerName);
        }
        StringBuilder sb = new StringBuilder();
        while (headers.hasMoreElements()) {
            String v = headers.nextElement();
            if (v != null && !v.isBlank()) {
                if (sb.length() > 0) {
                    sb.append(',');
                }
                sb.append(v.trim());
            }
        }
        return sb.length() > 0 ? sb.toString() : null;
    }

    private boolean isTrustedProxy(String ip, List<String> trustedProxies) {
        if (ip == null || ip.isBlank() || trustedProxies == null || trustedProxies.isEmpty()) {
            return false;
        }
        for (String rule : trustedProxies) {
            if (rule == null || rule.isBlank()) {
                continue;
            }
            String trimmed = rule.trim();
            if ("*".equals(trimmed) || CidrMatcher.matches(ip, trimmed) || normalizeIp(trimmed).equalsIgnoreCase(ip)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsWildcardProxy(List<String> trustedProxies) {
        if (trustedProxies == null) {
            return false;
        }
        for (String rule : trustedProxies) {
            if ("*".equals(rule != null ? rule.trim() : null)) {
                return true;
            }
        }
        return false;
    }

    private List<String> getTrustedProxies() {
        if (properties == null || properties.getLoginDefense() == null
                || properties.getLoginDefense().getTrustedProxies() == null) {
            return Collections.emptyList();
        }
        List<String> raw = properties.getLoginDefense().getTrustedProxies();
        if (raw.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> cleaned = new ArrayList<>(raw.size());
        for (String item : raw) {
            if (item != null && !item.isBlank()) {
                cleaned.add(item.trim());
            }
        }
        return cleaned;
    }

    private static final class WebIpResolver {
        private static String resolve(jakarta.servlet.http.HttpServletRequest request, Collection<String> trustedProxies) {
            if (trustedProxies == null || trustedProxies.isEmpty()) {
                return IpUtil.getClientIp(request, Collections.emptyList());
            }
            return IpUtil.getClientIpWithDefaultFallback(request, trustedProxies);
        }
    }

    /**
     * 解析并确定客户端 IP（优先使用显式入参，入参为空时自动嗅探上下文）
     *
     * @param clientIp 显式指定的客户端 IP（可为 null）
     * @return 规范化后的客户端真实 IP；无有效 IP 时返回空字符串
     */
    public String resolveClientIp(String clientIp) {
        if (clientIp != null && !clientIp.isBlank()) {
            return normalizeIp(clientIp);
        }
        return sniffClientIp();
    }

    /**
     * 规范化 IP 地址（剥离 IPv6 scope 标识，并将 IPv6 本地环回转换为标准 IPv4 环回）
     *
     * @param ip 原始 IP 地址
     * @return 规范化后的 IP 地址
     */
    public String normalizeIp(String ip) {
        if (ip == null || ip.isBlank()) {
            return "";
        }
        String trimmed = ip.trim();
        int scopeIndex = trimmed.indexOf('%');
        if (scopeIndex >= 0) {
            trimmed = trimmed.substring(0, scopeIndex);
        }
        if (LOCAL_IPV6.equals(trimmed) || LOCAL_IPV6_SHORT.equals(trimmed) || (LOCAL_IPV6 + "%0").equals(trimmed)) {
            return LOCAL_IPV4;
        }
        return trimmed;
    }

    /**
     * 校验 IP 字符串是否合法有效（排除 null、空白字符与 unknown）
     *
     * @param ip 待校验 IP 字符串
     * @return true 表示为合法有效 IP
     */
    public boolean isValidIp(String ip) {
        if (ip == null || ip.isBlank() || UNKNOWN.equalsIgnoreCase(ip.trim())) {
            return false;
        }
        String trimmed = ip.trim();
        if (LOCAL_IPV4.equals(trimmed) || LOCAL_IPV6.equals(trimmed) || LOCAL_IPV6_SHORT.equals(trimmed)) {
            return true;
        }
        return ValidatorUtil.isIp(trimmed);
    }

    /**
     * 判定客户端 IP 是否命中白名单（白名单 IP 豁免 IP 维度连续输错熔断，底层委托 Core {@link CidrMatcher} 零 DNS 校验）
     *
     * @param clientIp 待判定的客户端 IP
     * @return true 表示命中白名单豁免，false 表示未命中
     */
    public boolean isIpWhiteListed(String clientIp) {
        if (clientIp == null || clientIp.isBlank()) {
            return false;
        }
        if (properties == null || properties.getLoginDefense() == null) {
            return false;
        }
        List<String> whiteList = properties.getLoginDefense().getIpWhiteList();
        if (whiteList == null || whiteList.isEmpty()) {
            return false;
        }
        String normalizedTarget = normalizeIp(clientIp);
        for (String rule : whiteList) {
            if (rule == null || rule.isBlank()) {
                continue;
            }
            String trimmedRule = rule.trim();
            if (normalizedTarget.equalsIgnoreCase(trimmedRule)
                    || normalizeIp(trimmedRule).equalsIgnoreCase(normalizedTarget)
                    || CidrMatcher.matches(normalizedTarget, trimmedRule)) {
                return true;
            }
        }
        return false;
    }

    // ==========================================
    // 2. 双轨连续失败累计与惩罚熔断
    // ==========================================

    /**
     * 构造带多租户与多账号体系作用域的防碰撞定界账号键（长度前缀定界编码）
     *
     * @param tenantId  租户标识（可为 null 或空串）
     * @param loginType 账号体系标识（为空时默认回退 {@code "login"}）
     * @param account   登录账号/用户名/标识
     * @return 防碰撞作用域键；当 {@code account} 为空或空白时返回 null
     */
    public String buildScopedAccountKey(String tenantId, String loginType, String account) {
        if (account == null || account.isBlank()) {
            return null;
        }
        String normTenant = (tenantId == null || tenantId.isBlank()) ? "" : tenantId.trim();
        String normType = normalizeLoginType(loginType);
        String normAccount = account.trim();
        return "scoped:"
                + normTenant.length() + ":" + normTenant
                + "|" + normType.length() + ":" + normType
                + "|" + normAccount.length() + ":" + normAccount;
    }

    /**
     * 记录一次登录密码错误，原子累计账号与客户端 IP 失败次数（自动嗅探客户端 IP）
     *
     * @param account 登录账号/用户名/标识
     * @return 账号剩余可重试次数（若账号或 IP 达到阈值触发锁定则返回 0）
     */
    public int recordFailure(String account) {
        return recordFailure(account, null);
    }

    /**
     * 记录一次登录密码错误，原子累计指定账号与客户端 IP 的失败次数并在超限时触发锁定
     *
     * @param account  登录账号/用户名/标识
     * @param clientIp 显式指定的客户端 IP（为 null 时自动嗅探当前 HTTP 请求）
     * @return 剩余可重试次数（若账号或 IP 达到阈值触发锁定则返回 0）
     */
    public int recordFailure(String account, String clientIp) {
        return recordFailureInternal(legacyTarget(account), clientIp);
    }

    /**
     * 记录指定租户与账号体系下的一次登录密码错误（自动嗅探客户端 IP）
     *
     * @param tenantId  租户标识
     * @param loginType 账号体系标识（为空时默认 {@code "login"}）
     * @param account   登录账号/用户名/标识
     * @return 剩余可重试次数（若账号或 IP 达到阈值触发锁定则返回 0）
     */
    public int recordFailure(String tenantId, String loginType, String account) {
        return recordFailure(tenantId, loginType, account, null);
    }

    /**
     * 记录指定租户、账号体系与客户端 IP 的一次登录密码错误并在超限时触发隔离锁定
     *
     * @param tenantId  租户标识
     * @param loginType 账号体系标识（为空时默认 {@code "login"}）
     * @param account   登录账号/用户名/标识
     * @param clientIp  显式指定的客户端 IP（为 null 时自动嗅探当前 HTTP 请求）
     * @return 剩余可重试次数（若账号或 IP 达到阈值触发锁定则返回 0）
     */
    public int recordFailure(String tenantId, String loginType, String account, String clientIp) {
        return recordFailureInternal(scopedTarget(tenantId, loginType, account), clientIp);
    }

    private int recordFailureInternal(AccountTarget target, String clientIp) {
        String ip = resolveClientIp(clientIp);

        // 1. IP 维度连续输错累计与熔断判定
        int ipRemain = -1;
        if (ip != null && !ip.isBlank() && !isIpWhiteListed(ip)) {
            ipRemain = recordIpFailure(ip);
        }

        // 2. 账号维度连续输错累计与封禁判定
        int accountRemain = -1;
        if (target != null) {
            if (!isAccountDisabled(target)) {
                accountRemain = recordAccountFailure(target);
            } else {
                accountRemain = 0;
            }
        }

        // 3. 若 IP 或账号任一维度已被锁定，则返回 0
        if ((ip != null && !ip.isBlank() && isIpLocked(ip)) || (target != null && isAccountDisabled(target))) {
            return 0;
        }

        if (accountRemain >= 0) {
            return accountRemain;
        }
        return ipRemain >= 0 ? ipRemain : 0;
    }

    /**
     * 记录账号维度的登录失败并执行阈值封禁判定
     */
    private int recordAccountFailure(AccountTarget target) {
        int maxRetry = getMaxRetryCount();
        Duration lockDuration = getLockTime();
        Duration windowDuration = getWindowTime();

        StringRedisTemplate redisTemplate = getRedisTemplate();
        if (redisTemplate != null) {
            String key = KEY_PREFIX + target.cacheKey();
            try {
                RedisFailIncrementOutcome outcome = incrementRedisCounterAtomically(
                        redisTemplate, key, windowDuration, maxRetry);
                if (outcome.thresholdReached()) {
                    disableAccount(target, lockDuration);
                    metricsRecorder.recordLoginDefense("account", "locked");
                    log.warn("【防暴力破解】账号连续密码错误达到上限，已触发账号锁定: target={}, count={}, lockDuration={}",
                            target.cacheKey(), outcome.count(), lockDuration);
                    return 0;
                }
                return Math.max(0, maxRetry - outcome.count());
            } catch (Exception ex) {
                log.warn("Redis 记录登录失败次数异常，降级回退至本地内存模式: target={}, error={}", target.cacheKey(), ex.toString());
            }
        }

        return recordFailureLocal(target, maxRetry, lockDuration, windowDuration);
    }

    /**
     * 本地单机内存模式账号原子递增与封禁判定（有界 LRU + 单调时钟，零 Fail-Open 绕过）
     */
    private int recordFailureLocal(AccountTarget target, int maxRetry, Duration lockDuration, Duration windowDuration) {
        String cacheKey = target.cacheKey();
        ReentrantLock stripeLock = localStripeLock(cacheKey);
        stripeLock.lock();
        try {
            AtomicInteger counter = localFailCache.computeIfAbsent(cacheKey, windowDuration, k -> new AtomicInteger(0));
            int current = counter.incrementAndGet();
            if (current >= maxRetry) {
                disableAccount(target, lockDuration);
                localFailCache.remove(cacheKey);
                metricsRecorder.recordLoginDefense("account", "locked");
                log.warn("【防暴力破解/内存模式】账号连续密码错误达到上限，已触发账号锁定: target={}, count={}, lockDuration={}",
                        cacheKey, current, lockDuration);
                return 0;
            }
            return Math.max(0, maxRetry - current);
        } finally {
            if (stripeLock.isHeldByCurrentThread()) {
                stripeLock.unlock();
            }
        }
    }

    /**
     * 记录客户端 IP 维度的登录失败并在达到阈值时触发熔断锁定
     *
     * @param clientIp 客户端 IP（为 null 时自动嗅探当前 HTTP 请求）
     * @return IP 剩余可尝试次数（若被锁定或达到阈值则返回 0；白名单 IP 返回 ipMaxRetryCount）
     */
    public int recordIpFailure(String clientIp) {
        String ip = resolveClientIp(clientIp);
        if (ip == null || ip.isBlank() || isIpWhiteListed(ip)) {
            return getIpMaxRetryCount();
        }
        if (isIpLocked(ip)) {
            return 0;
        }

        int ipMaxRetry = getIpMaxRetryCount();
        Duration ipLockDuration = getIpLockTime();
        Duration ipWindowDuration = getIpWindowTime();

        StringRedisTemplate redisTemplate = getRedisTemplate();
        if (redisTemplate != null) {
            String failKey = KEY_IP_PREFIX + ip;
            String lockKey = KEY_IP_LOCK_PREFIX + ip;
            try {
                RedisFailIncrementOutcome outcome = incrementRedisCounterAtomically(
                        redisTemplate, failKey, ipWindowDuration, ipMaxRetry);
                if (outcome.thresholdReached()) {
                    redisTemplate.opsForValue().set(lockKey, "LOCKED", ipLockDuration);
                    metricsRecorder.recordLoginDefense("ip", "locked");
                    log.warn("【防暴力破解】客户端 IP 连续登录失败次数达到上限，已触发 IP 临时熔断: ip={}, count={}, lockDuration={}",
                            ip, outcome.count(), ipLockDuration);
                    return 0;
                }
                return Math.max(0, ipMaxRetry - outcome.count());
            } catch (Exception ex) {
                log.warn("Redis 记录客户端 IP 登录失败次数异常，降级回退至本地内存模式: ip={}, error={}", ip, ex.toString());
            }
        }

        return recordIpFailureLocal(ip, ipMaxRetry, ipLockDuration, ipWindowDuration);
    }

    /**
     * 本地单机内存模式客户端 IP 原子递增与熔断锁定（有界 LRU + 单调时钟，零 Fail-Open 绕过）
     */
    private int recordIpFailureLocal(String ip, int ipMaxRetry, Duration ipLockDuration, Duration ipWindowDuration) {
        ReentrantLock stripeLock = localStripeLock("ip:" + ip);
        stripeLock.lock();
        try {
            if (isIpLockedLocal(ip)) {
                return 0;
            }
            AtomicInteger counter = localIpFailCache.computeIfAbsent(ip, ipWindowDuration, k -> new AtomicInteger(0));
            int current = counter.incrementAndGet();
            if (current >= ipMaxRetry) {
                long expireAtNanos = System.nanoTime() + safeDurationNanos(ipLockDuration);
                localIpLockCache.put(ip, expireAtNanos, ipLockDuration);
                localIpFailCache.remove(ip);
                metricsRecorder.recordLoginDefense("ip", "locked");
                log.warn("【防暴力破解/内存模式】客户端 IP 连续登录失败次数达到上限，已触发 IP 临时熔断: ip={}, count={}, lockDuration={}",
                        ip, current, ipLockDuration);
                return 0;
            }
            return Math.max(0, ipMaxRetry - current);
        } finally {
            if (stripeLock.isHeldByCurrentThread()) {
                stripeLock.unlock();
            }
        }
    }

    private RedisFailIncrementOutcome incrementRedisCounterAtomically(StringRedisTemplate redisTemplate,
                                                                      String key,
                                                                      Duration windowDuration,
                                                                      int maxRetry) {
        long windowMillis = Math.max(1L, windowDuration.toMillis());
        if (REDIS_SCRIPT_SUPPORTED) {
            List<?> luaResult = RedisLuaHolder.executeIncrementAndCheck(redisTemplate, key, windowMillis, maxRetry);
            if (luaResult != null && luaResult.size() >= 2) {
                int count = ConvertUtil.toInt(luaResult.get(0), 0);
                boolean reached = ConvertUtil.toInt(luaResult.get(1), 0) == 1;
                return new RedisFailIncrementOutcome(count, reached);
            }
        }
        // 兼容未桩化 Lua 脚本的受限环境或纯 Mock 模板回退
        Long count = redisTemplate.opsForValue().increment(key);
        if (count != null && count == 1L) {
            redisTemplate.expire(key, windowDuration);
        } else if (count != null && count > 1L) {
            Long ttl = redisTemplate.getExpire(key);
            if (ttl != null && ttl == -1L) {
                redisTemplate.expire(key, windowDuration);
            }
        }
        int current = count != null ? count.intValue() : 0;
        if (current >= maxRetry) {
            redisTemplate.delete(key);
            return new RedisFailIncrementOutcome(current, true);
        }
        return new RedisFailIncrementOutcome(current, false);
    }

    // ==========================================
    // 3. 登录成功对称清零与手动解封（完整对称语义）
    // ==========================================

    /**
     * 登录成功时原子清空目标账号的失败计数器
     *
     * @param account 登录账号/用户名/标识
     */
    public void clearFailure(String account) {
        clearFailureInternal(legacyTarget(account));
    }

    /**
     * 登录成功时原子清空指定租户与账号体系下目标账号的失败计数器
     *
     * @param tenantId  租户标识
     * @param loginType 账号体系标识（为空时默认 {@code "login"}）
     * @param account   登录账号/用户名/标识
     */
    public void clearFailure(String tenantId, String loginType, String account) {
        clearFailureInternal(scopedTarget(tenantId, loginType, account));
    }

    private void clearFailureInternal(AccountTarget target) {
        if (target == null) {
            return;
        }
        String cacheKey = target.cacheKey();
        StringRedisTemplate redisTemplate = getRedisTemplate();
        if (redisTemplate != null) {
            try {
                redisTemplate.delete(KEY_PREFIX + cacheKey);
            } catch (Exception ex) {
                log.warn("Redis 清除登录失败计数异常: target={}, error={}", cacheKey, ex.toString());
            }
        }
        localFailCache.remove(cacheKey);
        log.debug("已清空账号登录失败计数器: target={}", cacheKey);
    }

    /**
     * 手动解除目标账号的防爆破锁定状态并同步清空失败计数器（与自动锁定形成对称闭环）
     *
     * @param account 登录账号/用户名/标识
     */
    public void unlockAccount(String account) {
        unlockAccountInternal(legacyTarget(account));
    }

    /**
     * 手动解除指定租户与账号体系下目标账号的防爆破锁定状态并同步清空失败计数器
     *
     * @param tenantId  租户标识
     * @param loginType 账号体系标识（为空时默认 {@code "login"}）
     * @param account   登录账号/用户名/标识
     */
    public void unlockAccount(String tenantId, String loginType, String account) {
        unlockAccountInternal(scopedTarget(tenantId, loginType, account));
    }

    private void unlockAccountInternal(AccountTarget target) {
        if (target == null) {
            return;
        }
        if (target.scoped()) {
            LoginHelper.untieDisableByLoginType(target.loginType(), target.disableSubject());
        } else {
            LoginHelper.untieDisable(target.disableSubject());
        }
        clearFailureInternal(target);
        log.info("【防暴力破解】已手动解封目标账号并清空失败计数: target={}", target.cacheKey());
    }

    /**
     * 清空指定客户端 IP 的失败计数与熔断锁定状态
     *
     * @param clientIp 客户端 IP（为 null 时自动嗅探当前 HTTP 请求）
     */
    public void clearIpFailure(String clientIp) {
        String ip = resolveClientIp(clientIp);
        if (ip == null || ip.isBlank()) {
            return;
        }

        StringRedisTemplate redisTemplate = getRedisTemplate();
        if (redisTemplate != null) {
            try {
                redisTemplate.delete(KEY_IP_PREFIX + ip);
                redisTemplate.delete(KEY_IP_LOCK_PREFIX + ip);
            } catch (Exception ex) {
                log.warn("Redis 清除客户端 IP 失败计数与锁定状态异常: ip={}, error={}", ip, ex.toString());
            }
        }
        localIpFailCache.remove(ip);
        localIpLockCache.remove(ip);
        log.debug("已清空客户端 IP 登录失败计数器与锁定状态: ip={}", ip);
    }

    /**
     * 手动解除客户端 IP 熔断锁定
     *
     * @param clientIp 客户端 IP（为 null 时自动嗅探当前 HTTP 请求）
     * @see #clearIpFailure(String)
     */
    public void unlockIp(String clientIp) {
        clearIpFailure(clientIp);
    }

    /**
     * 同时手动解封账号与客户端 IP，并清空双轨失败计数器
     *
     * @param account  登录账号
     * @param clientIp 客户端 IP
     */
    public void unlockAll(String account, String clientIp) {
        unlockAccount(account);
        unlockIp(clientIp);
    }

    /**
     * 同时手动解封指定租户与账号体系下的目标账号及客户端 IP，并清空双轨失败计数器
     *
     * @param tenantId  租户标识
     * @param loginType 账号体系标识（为空时默认 {@code "login"}）
     * @param account   登录账号
     * @param clientIp  客户端 IP
     */
    public void unlockAll(String tenantId, String loginType, String account, String clientIp) {
        unlockAccount(tenantId, loginType, account);
        unlockIp(clientIp);
    }

    /**
     * 同时清空账号与客户端 IP 的失败计数与锁定状态
     *
     * @param account  登录账号
     * @param clientIp 客户端 IP
     */
    public void clearAllFailure(String account, String clientIp) {
        clearFailure(account);
        clearIpFailure(clientIp);
    }

    /**
     * 同时清空指定租户与账号体系下的账号失败计数及客户端 IP 失败/锁定状态
     *
     * @param tenantId  租户标识
     * @param loginType 账号体系标识（为空时默认 {@code "login"}）
     * @param account   登录账号
     * @param clientIp  客户端 IP
     */
    public void clearAllFailure(String tenantId, String loginType, String account, String clientIp) {
        clearFailure(tenantId, loginType, account);
        clearIpFailure(clientIp);
    }

    // ==========================================
    // 4. 状态与剩余机会实时查询
    // ==========================================

    /**
     * 查询指定账号的剩余可重试次数
     *
     * @param account 登录账号/用户名/标识
     * @return 剩余可尝试次数（下限为 0；若已被锁定则直接返回 0）
     */
    public int getRemainRetryCount(String account) {
        return getRemainRetryCountInternal(legacyTarget(account));
    }

    /**
     * 查询指定租户与账号体系下目标账号的剩余可重试次数
     *
     * @param tenantId  租户标识
     * @param loginType 账号体系标识（为空时默认 {@code "login"}）
     * @param account   登录账号/用户名/标识
     * @return 剩余可尝试次数（下限为 0；若已被锁定则直接返回 0）
     */
    public int getRemainRetryCount(String tenantId, String loginType, String account) {
        return getRemainRetryCountInternal(scopedTarget(tenantId, loginType, account));
    }

    private int getRemainRetryCountInternal(AccountTarget target) {
        if (target == null) {
            return 0;
        }
        if (isAccountDisabled(target)) {
            return 0;
        }
        int maxRetry = getMaxRetryCount();
        int current = getFailureCountInternal(target);
        return Math.max(0, maxRetry - current);
    }

    /**
     * 获取指定账号当前已累计的失败次数
     *
     * @param account 登录账号/用户名/标识
     * @return 当前失败次数（不存在或过期时返回 0）
     */
    public int getFailureCount(String account) {
        return getFailureCountInternal(legacyTarget(account));
    }

    /**
     * 获取指定租户与账号体系下目标账号当前已累计的失败次数
     *
     * @param tenantId  租户标识
     * @param loginType 账号体系标识（为空时默认 {@code "login"}）
     * @param account   登录账号/用户名/标识
     * @return 当前失败次数（不存在或过期时返回 0）
     */
    public int getFailureCount(String tenantId, String loginType, String account) {
        return getFailureCountInternal(scopedTarget(tenantId, loginType, account));
    }

    private int getFailureCountInternal(AccountTarget target) {
        if (target == null) {
            return 0;
        }
        if (isAccountDisabled(target)) {
            return getMaxRetryCount();
        }
        String cacheKey = target.cacheKey();
        StringRedisTemplate redisTemplate = getRedisTemplate();
        if (redisTemplate != null) {
            try {
                String val = redisTemplate.opsForValue().get(KEY_PREFIX + cacheKey);
                if (val != null && !val.isBlank()) {
                    return Integer.parseInt(val);
                }
                return 0;
            } catch (Exception ex) {
                log.warn("Redis 读取登录失败次数异常，降级读取内存: target={}, error={}", cacheKey, ex.toString());
            }
        }

        AtomicInteger counter = localFailCache.get(cacheKey);
        return counter != null ? counter.get() : 0;
    }

    /**
     * 查询指定客户端 IP 当前已累计的失败次数
     *
     * @param clientIp 客户端 IP（为 null 时自动嗅探当前 HTTP 请求）
     * @return 当前失败次数（白名单、不存在或已过期时返回 0）
     */
    public int getIpFailureCount(String clientIp) {
        String ip = resolveClientIp(clientIp);
        if (ip == null || ip.isBlank() || isIpWhiteListed(ip)) {
            return 0;
        }
        if (isIpLocked(ip)) {
            return getIpMaxRetryCount();
        }

        StringRedisTemplate redisTemplate = getRedisTemplate();
        if (redisTemplate != null) {
            try {
                String val = redisTemplate.opsForValue().get(KEY_IP_PREFIX + ip);
                if (val != null && !val.isBlank()) {
                    return Integer.parseInt(val);
                }
                return 0;
            } catch (Exception ex) {
                log.warn("Redis 读取客户端 IP 失败次数异常: ip={}, error={}", ip, ex.toString());
            }
        }

        AtomicInteger counter = localIpFailCache.get(ip);
        return counter != null ? counter.get() : 0;
    }

    /**
     * 查询指定客户端 IP 剩余可尝试次数
     *
     * @param clientIp 客户端 IP（为 null 时自动嗅探当前 HTTP 请求）
     * @return 剩余可尝试次数（若被锁定则返回 0；白名单 IP 返回 ipMaxRetryCount）
     */
    public int getIpRemainRetryCount(String clientIp) {
        String ip = resolveClientIp(clientIp);
        if (ip == null || ip.isBlank() || isIpWhiteListed(ip)) {
            return getIpMaxRetryCount();
        }
        if (isIpLocked(ip)) {
            return 0;
        }
        int maxRetry = getIpMaxRetryCount();
        int current = getIpFailureCount(ip);
        return Math.max(0, maxRetry - current);
    }

    /**
     * 校验指定账号是否处于锁定/封禁状态
     *
     * @param account 登录账号/用户名/标识
     * @return true 表示已被封禁锁定，false 表示正常未锁定
     */
    public boolean isLocked(String account) {
        return isLockedInternal(legacyTarget(account));
    }

    /**
     * 校验指定账号或客户端 IP 是否处于锁定状态（任一维度锁定即返回 true）
     *
     * @param account  登录账号/标识
     * @param clientIp 客户端 IP
     * @return true 表示账号或客户端 IP 处于锁定状态
     */
    public boolean isLocked(String account, String clientIp) {
        return isLockedInternal(legacyTarget(account), clientIp);
    }

    /**
     * 校验指定租户与账号体系下目标账号是否处于锁定/封禁状态
     *
     * @param tenantId  租户标识
     * @param loginType 账号体系标识（为空时默认 {@code "login"}）
     * @param account   登录账号/用户名/标识
     * @return true 表示已被封禁锁定，false 表示正常未锁定
     */
    public boolean isLocked(String tenantId, String loginType, String account) {
        return isLockedInternal(scopedTarget(tenantId, loginType, account));
    }

    /**
     * 校验指定租户与账号体系下目标账号或客户端 IP 是否处于锁定状态（任一维度锁定即返回 true）
     *
     * @param tenantId  租户标识
     * @param loginType 账号体系标识（为空时默认 {@code "login"}）
     * @param account   登录账号/用户名/标识
     * @param clientIp  客户端 IP
     * @return true 表示账号或客户端 IP 处于锁定状态
     */
    public boolean isLocked(String tenantId, String loginType, String account, String clientIp) {
        return isLockedInternal(scopedTarget(tenantId, loginType, account), clientIp);
    }

    private boolean isLockedInternal(AccountTarget target) {
        return target != null && isAccountDisabled(target);
    }

    private boolean isLockedInternal(AccountTarget target, String clientIp) {
        String ip = resolveClientIp(clientIp);
        if (ip != null && !ip.isBlank() && isIpLocked(ip)) {
            return true;
        }
        return isLockedInternal(target);
    }

    /**
     * 校验指定客户端 IP 是否处于熔断锁定状态
     *
     * @param clientIp 客户端 IP（为 null 时自动嗅探当前 HTTP 请求）
     * @return true 表示已被熔断锁定，false 表示正常未锁定（白名单 IP 始终为 false）
     */
    public boolean isIpLocked(String clientIp) {
        String ip = resolveClientIp(clientIp);
        if (ip == null || ip.isBlank() || isIpWhiteListed(ip)) {
            return false;
        }

        StringRedisTemplate redisTemplate = getRedisTemplate();
        if (redisTemplate != null) {
            try {
                Boolean hasKey = redisTemplate.hasKey(KEY_IP_LOCK_PREFIX + ip);
                if (Boolean.TRUE.equals(hasKey)) {
                    return true;
                }
            } catch (Exception ex) {
                log.warn("Redis 读取客户端 IP 锁定状态异常，降级读取内存: ip={}, error={}", ip, ex.toString());
            }
        }

        return isIpLockedLocal(ip);
    }

    private boolean isIpLockedLocal(String ip) {
        Long expireAtNanos = localIpLockCache.get(ip);
        if (expireAtNanos != null) {
            if (expireAtNanos - System.nanoTime() > 0L) {
                return true;
            }
            localIpLockCache.remove(ip);
        }
        return false;
    }

    /**
     * 获取客户端 IP 剩余锁定时间（秒）
     *
     * @param clientIp 客户端 IP（为 null 时自动嗅探当前 HTTP 请求）
     * @return 剩余锁定秒数，未被锁定或白名单 IP 返回 0
     */
    public long getIpLockTime(String clientIp) {
        String ip = resolveClientIp(clientIp);
        if (ip == null || ip.isBlank() || isIpWhiteListed(ip)) {
            return 0L;
        }

        StringRedisTemplate redisTemplate = getRedisTemplate();
        if (redisTemplate != null) {
            try {
                Long expire = redisTemplate.getExpire(KEY_IP_LOCK_PREFIX + ip);
                if (expire != null && expire > 0) {
                    return expire;
                }
            } catch (Exception ex) {
                log.warn("Redis 读取客户端 IP 锁定剩余时间异常: ip={}, error={}", ip, ex.toString());
            }
        }

        Long expireAtNanos = localIpLockCache.get(ip);
        if (expireAtNanos != null) {
            long remainNanos = expireAtNanos - System.nanoTime();
            if (remainNanos > 0L) {
                return TimeUnit.NANOSECONDS.toSeconds(remainNanos);
            }
            localIpLockCache.remove(ip);
        }
        return 0L;
    }

    /**
     * 获取账号剩余封禁时间（秒）
     *
     * @param account 登录账号/用户名/标识
     * @return 剩余封禁秒数，未被封禁时返回 0
     */
    public long getDisableTime(String account) {
        return getDisableTimeInternal(legacyTarget(account));
    }

    /**
     * 获取指定租户与账号体系下目标账号的剩余封禁时间（秒）
     *
     * @param tenantId  租户标识
     * @param loginType 账号体系标识（为空时默认 {@code "login"}）
     * @param account   登录账号/用户名/标识
     * @return 剩余封禁秒数，未被封禁时返回 0
     */
    public long getDisableTime(String tenantId, String loginType, String account) {
        return getDisableTimeInternal(scopedTarget(tenantId, loginType, account));
    }

    private long getDisableTimeInternal(AccountTarget target) {
        if (target == null) {
            return 0L;
        }
        long disableTime = getAccountDisableTime(target);
        return Math.max(0L, disableTime);
    }

    /**
     * 获取账号剩余锁定时间（秒）
     *
     * @param account 登录账号/用户名/标识
     * @return 剩余封禁秒数，未被封禁时返回 0
     * @see #getDisableTime(String)
     */
    public long getLockTime(String account) {
        return getDisableTime(account);
    }

    /**
     * 获取指定租户与账号体系下目标账号的剩余锁定时间（秒）
     *
     * @param tenantId  租户标识
     * @param loginType 账号体系标识（为空时默认 {@code "login"}）
     * @param account   登录账号/用户名/标识
     * @return 剩余封禁秒数，未被封禁时返回 0
     * @see #getDisableTime(String, String, String)
     */
    public long getLockTime(String tenantId, String loginType, String account) {
        return getDisableTime(tenantId, loginType, account);
    }

    // ==========================================
    // 5. Fail-Fast 快速失败前置防卫
    // ==========================================

    /**
     * 校验指定账号与当前请求客户端 IP 是否已被锁定，若被锁定则直接抛出 403 异常 (Fail-Fast)
     *
     * @param account 登录账号/用户名/标识（可为 null）
     */
    public void checkLocked(String account) {
        checkLocked(account, null);
    }

    /**
     * 校验指定账号与客户端 IP 是否已被锁定，若被锁定则直接 Fail-Fast 阻断
     *
     * @param account  登录账号/用户名/标识（可为 null）
     * @param clientIp 客户端真实 IP（为 null 时自动嗅探当前 HTTP 请求）
     */
    public void checkLocked(String account, String clientIp) {
        checkLockedInternal(legacyTarget(account), clientIp);
    }

    /**
     * 校验指定租户与账号体系下目标账号与当前请求客户端 IP 是否已被锁定，若被锁定则 Fail-Fast 阻断
     *
     * @param tenantId  租户标识
     * @param loginType 账号体系标识（为空时默认 {@code "login"}）
     * @param account   登录账号/用户名/标识（可为 null）
     */
    public void checkLocked(String tenantId, String loginType, String account) {
        checkLocked(tenantId, loginType, account, null);
    }

    /**
     * 校验指定租户与账号体系下目标账号与客户端 IP 是否已被锁定，若被锁定则 Fail-Fast 阻断
     *
     * @param tenantId  租户标识
     * @param loginType 账号体系标识（为空时默认 {@code "login"}）
     * @param account   登录账号/用户名/标识（可为 null）
     * @param clientIp  客户端真实 IP（为 null 时自动嗅探当前 HTTP 请求）
     */
    public void checkLocked(String tenantId, String loginType, String account, String clientIp) {
        checkLockedInternal(scopedTarget(tenantId, loginType, account), clientIp);
    }

    private void checkLockedInternal(AccountTarget target, String clientIp) {
        // 优先防卫客户端 IP 熔断
        checkIpLocked(clientIp);

        // 防卫账号封禁
        if (target != null) {
            try {
                checkAccountDisabled(target);
            } catch (RuntimeException ex) {
                metricsRecorder.recordLoginDefense("account", "blocked");
                throw ex;
            }
        }
    }

    /**
     * 校验当前上下文中的客户端真实 IP 是否已被熔断锁定
     */
    public void checkIpLocked() {
        checkIpLocked(null);
    }

    /**
     * 校验客户端真实 IP 是否已被熔断锁定，若锁定直接 Fail-Fast 抛出 HTTP 200 + code: 403 业务异常
     *
     * @param clientIp 客户端 IP（为 null 时自动嗅探当前 HTTP 请求）
     */
    public void checkIpLocked(String clientIp) {
        String ip = resolveClientIp(clientIp);
        if (ip != null && !ip.isBlank() && isIpLocked(ip)) {
            metricsRecorder.recordLoginDefense("ip", "blocked");
            throw new BusinessException(CommonResultCode.FORBIDDEN, "客户端 IP 连续登录失败次数超限，已被临时锁定");
        }
    }

    // ==========================================
    // 6. 本地内存隔离清理与配置读取
    // ==========================================

    /**
     * 清理当前实例本地内存容器中的所有记录（专用于单元测试上下文零污染与调试排障）
     */
    public void clearLocalMemory() {
        localFailCache.clear();
        localIpFailCache.clear();
        localIpLockCache.clear();
    }

    /**
     * 获取当前本地内存容器有效记录数
     *
     * @return 内存记录数
     */
    public int getLocalMemorySize() {
        return localFailCache.size() + localIpFailCache.size() + localIpLockCache.size();
    }

    private ReentrantLock localStripeLock(String key) {
        return localStripeLocks[Math.floorMod(key.hashCode(), LOCAL_LOCK_STRIPES)];
    }

    private static long safeDurationNanos(Duration duration) {
        try {
            return duration.toNanos();
        } catch (ArithmeticException ex) {
            return Long.MAX_VALUE / 4L;
        }
    }

    private StringRedisTemplate getRedisTemplate() {
        return redisTemplateProvider != null ? redisTemplateProvider.getIfAvailable() : null;
    }

    private int getMaxRetryCount() {
        if (properties != null && properties.getLoginDefense() != null) {
            return properties.getLoginDefense().getMaxRetryCount();
        }
        return 5;
    }

    private Duration getLockTime() {
        if (properties != null && properties.getLoginDefense() != null && properties.getLoginDefense().getLockTime() != null) {
            return properties.getLoginDefense().getLockTime();
        }
        return Duration.ofMinutes(15);
    }

    private Duration getWindowTime() {
        if (properties != null && properties.getLoginDefense() != null && properties.getLoginDefense().getWindowTime() != null) {
            return properties.getLoginDefense().getWindowTime();
        }
        return Duration.ofMinutes(15);
    }

    private int getIpMaxRetryCount() {
        if (properties != null && properties.getLoginDefense() != null) {
            return properties.getLoginDefense().getIpMaxRetryCount();
        }
        return 30;
    }

    private Duration getIpLockTime() {
        if (properties != null && properties.getLoginDefense() != null && properties.getLoginDefense().getIpLockTime() != null) {
            return properties.getLoginDefense().getIpLockTime();
        }
        return Duration.ofMinutes(30);
    }

    private Duration getIpWindowTime() {
        if (properties != null && properties.getLoginDefense() != null && properties.getLoginDefense().getIpWindowTime() != null) {
            return properties.getLoginDefense().getIpWindowTime();
        }
        return Duration.ofMinutes(15);
    }

    /**
     * 历史单机内存失败计数项封装（保留公有类型签名以保证二进制向后兼容）
     */
    public static class FailItem {
        private final AtomicInteger count;
        private final long expireAt;

        public FailItem(int initialCount, long expireAt) {
            this.count = new AtomicInteger(initialCount);
            this.expireAt = expireAt;
        }

        public AtomicInteger getCount() {
            return count;
        }

        public boolean isExpired() {
            return expireAt > 0 && System.currentTimeMillis() > expireAt;
        }
    }

    private AccountTarget legacyTarget(String account) {
        if (account == null || account.isBlank()) {
            return null;
        }
        return new AccountTarget(account, account, null, false);
    }

    private AccountTarget scopedTarget(String tenantId, String loginType, String account) {
        String scopedKey = buildScopedAccountKey(tenantId, loginType, account);
        if (scopedKey == null) {
            return null;
        }
        return new AccountTarget(scopedKey, scopedKey, normalizeLoginType(loginType), true);
    }

    private static String normalizeLoginType(String loginType) {
        return (loginType == null || loginType.isBlank()) ? StpUtil.TYPE : loginType.trim();
    }

    private void disableAccount(AccountTarget target, Duration lockDuration) {
        if (target.scoped()) {
            LoginHelper.disableByLoginType(target.loginType(), target.disableSubject(), lockDuration);
        } else {
            LoginHelper.disable(target.disableSubject(), lockDuration);
        }
    }

    private boolean isAccountDisabled(AccountTarget target) {
        if (target.scoped()) {
            return LoginHelper.isDisableByLoginType(target.loginType(), target.disableSubject());
        }
        return LoginHelper.isDisable(target.disableSubject());
    }

    private void checkAccountDisabled(AccountTarget target) {
        if (target.scoped()) {
            LoginHelper.checkDisableByLoginType(target.loginType(), target.disableSubject());
        } else {
            LoginHelper.checkDisable(target.disableSubject());
        }
    }

    private long getAccountDisableTime(AccountTarget target) {
        if (target.scoped()) {
            return LoginHelper.getDisableTimeByLoginType(target.loginType(), target.disableSubject());
        }
        return LoginHelper.getDisableTime(target.disableSubject());
    }

    private record AccountTarget(String cacheKey, String disableSubject, String loginType, boolean scoped) {
    }

    private record RedisFailIncrementOutcome(int count, boolean thresholdReached) {
    }

    /**
     * 延迟隔离加载 Redis 原子失败计数 Lua 脚本，避免未引入 Redis 的应用触发类加载异常
     */
    private static final class RedisLuaHolder {

        @SuppressWarnings("rawtypes")
        private static final DefaultRedisScript<List> INCREMENT_AND_CHECK_SCRIPT = createIncrementScript();

        @SuppressWarnings("rawtypes")
        private static DefaultRedisScript<List> createIncrementScript() {
            DefaultRedisScript<List> script = new DefaultRedisScript<>();
            script.setScriptText("""
                    local cnt = redis.call('INCR', KEYS[1])
                    local pttl = redis.call('PTTL', KEYS[1])
                    if cnt == 1 or pttl < 0 then
                        redis.call('PEXPIRE', KEYS[1], tonumber(ARGV[1]))
                    end
                    local maxRetry = tonumber(ARGV[2])
                    if cnt >= maxRetry then
                        redis.call('DEL', KEYS[1])
                        return {cnt, 1}
                    end
                    return {cnt, 0}
                    """);
            script.setResultType(List.class);
            return script;
        }

        private static List<?> executeIncrementAndCheck(StringRedisTemplate redisTemplate,
                                                        String key,
                                                        long windowMillis,
                                                        int maxRetry) {
            return redisTemplate.execute(
                    INCREMENT_AND_CHECK_SCRIPT,
                    Collections.singletonList(key),
                    String.valueOf(windowMillis),
                    String.valueOf(maxRetry)
            );
        }
    }
}
