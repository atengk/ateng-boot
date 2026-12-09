package io.github.atengk.boot.mail.registry;

import io.github.atengk.boot.mail.exception.MailResultCode;
import io.github.atengk.boot.mail.exception.MailSendException;
import io.github.atengk.boot.mail.model.AuthMode;
import io.github.atengk.boot.mail.model.MailAccount;
import io.github.atengk.boot.mail.properties.MailProperties;
import io.github.atengk.boot.mail.provider.MailAccessTokenProvider;
import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.MessagingException;
import lombok.Getter;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.javamail.JavaMailSenderImpl;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * 发信账号注册中心与底层物理 Sender 缓存容器
 * <p>
 * 纳管启动时静态预热的多发件账号（支持多租户配置与 Spring 原生平滑纳管），
 * 并提供基于受控容量 LRU 缓存与可重入互斥锁 {@link ReentrantLock} 的并发安全动态账号管理能力（适配 JDK 21+ 虚拟线程）。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-22
 */
public class MailAccountRegistry {

    private final Map<String, MailAccount> accountMap = new ConcurrentHashMap<>();

    @Getter
    private final String defaultAccountName;

    @Getter
    private final int maxDynamicAccounts;

    @Getter
    private final Duration dynamicCacheTtl;

    @Getter
    private final boolean dynamicCacheEnabled;

    private final MailProperties globalMailProperties;

    @Getter
    private final MailAccessTokenProvider accessTokenProvider;

    private final Clock clock;

    private final ReentrantLock dynamicLock = new ReentrantLock();
    private final ReentrantLock oauthExecutionLock = new ReentrantLock();
    private final Map<String, CachedDynamicAccount> dynamicAccountLruCache;
    private final Map<String, CachedDynamicAccount> dynamicAccountByNameCache;

    public MailAccountRegistry(String defaultAccountName) {
        this(defaultAccountName, 100, null, null, null);
    }

    public MailAccountRegistry(String defaultAccountName, int maxDynamicAccounts) {
        this(defaultAccountName, maxDynamicAccounts, null, null, null);
    }

    public MailAccountRegistry(String defaultAccountName, int maxDynamicAccounts, MailProperties globalMailProperties) {
        this(defaultAccountName, maxDynamicAccounts, globalMailProperties, null, null);
    }

    public MailAccountRegistry(String defaultAccountName, int maxDynamicAccounts,
                               MailProperties globalMailProperties, MailAccessTokenProvider accessTokenProvider) {
        this(defaultAccountName, maxDynamicAccounts, globalMailProperties, accessTokenProvider, null);
    }

    public MailAccountRegistry(String defaultAccountName, int maxDynamicAccounts,
                               MailProperties globalMailProperties, MailAccessTokenProvider accessTokenProvider,
                               Clock clock) {
        this(defaultAccountName, maxDynamicAccounts, resolveTtlFromProps(globalMailProperties),
                globalMailProperties, accessTokenProvider, clock);
    }

    public MailAccountRegistry(String defaultAccountName, int maxDynamicAccounts, Duration dynamicCacheTtl,
                               MailProperties globalMailProperties, MailAccessTokenProvider accessTokenProvider,
                               Clock clock) {
        this.defaultAccountName = (defaultAccountName != null && !defaultAccountName.isBlank())
                ? defaultAccountName
                : "default";
        this.maxDynamicAccounts = maxDynamicAccounts > 0 ? maxDynamicAccounts : 100;
        this.globalMailProperties = globalMailProperties != null ? globalMailProperties : new MailProperties();
        this.dynamicCacheTtl = normalizeDuration(dynamicCacheTtl);
        this.dynamicCacheEnabled = globalMailProperties == null
                || globalMailProperties.getRegistry() == null
                || globalMailProperties.getRegistry().isDynamicCacheEnabled();
        this.accessTokenProvider = accessTokenProvider;
        this.clock = clock != null ? clock : Clock.systemDefaultZone();
        this.dynamicAccountLruCache = createLruMap(this.maxDynamicAccounts);
        this.dynamicAccountByNameCache = createLruMap(this.maxDynamicAccounts);
    }

    private static Duration resolveTtlFromProps(MailProperties props) {
        if (props != null) {
            return props.getDynamicCacheTtl();
        }
        return Duration.ofMinutes(30);
    }

    private static Duration normalizeDuration(Duration ttl) {
        if (ttl == null || ttl.isNegative() || ttl.isZero()) {
            return Duration.ZERO;
        }
        return ttl;
    }

    private static <K, V> Map<K, V> createLruMap(int maxCapacity) {
        return new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<K, V> eldest) {
                return size() > maxCapacity;
            }
        };
    }

    /**
     * 注册静态发信账号
     *
     * @param account 账号模型
     */
    public void register(MailAccount account) {
        if (account != null && account.getName() != null) {
            accountMap.put(account.getName(), account);
        }
    }

    /**
     * 注销并移除已注册的发信账号（保障门面操作的对称语义完备性）
     *
     * @param name 账号名称
     * @return 被移除的账号实例，若不存在返回 null
     */
    public MailAccount unregister(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        return accountMap.remove(name);
    }

    /**
     * 根据名称获取已注册发信账号
     *
     * @param name 账号名称
     * @return 账号实例，不存在返回 null
     */
    public MailAccount get(String name) {
        if (name == null || name.isBlank()) {
            return getDefault();
        }
        return accountMap.get(name);
    }

    /**
     * 尝试获取默认发信账号（无可用账号时返回 null）
     *
     * @return 默认账号实例，若注册表为空返回 null
     */
    public MailAccount findDefault() {
        MailAccount account = accountMap.get(defaultAccountName);
        if (account != null) {
            return account;
        }
        if (!accountMap.isEmpty()) {
            return accountMap.values().iterator().next();
        }
        return null;
    }

    /**
     * 获取默认发信账号
     *
     * @return 默认账号实例
     * @throws MailSendException 若无任何可用账号则抛出异常
     */
    public MailAccount getDefault() {
        MailAccount account = findDefault();
        if (account != null) {
            return account;
        }
        throw new MailSendException(MailResultCode.MAIL_ACCOUNT_NOT_FOUND, "未找到默认发件账号: [" + defaultAccountName + "]");
    }

    /**
     * 是否包含指定名称的静态账号
     *
     * @param name 账号名称
     * @return 存在返回 true
     */
    public boolean contains(String name) {
        return name != null && accountMap.containsKey(name);
    }

    /**
     * 获取已注册静态账号数量
     *
     * @return 静态账号数量
     */
    public int size() {
        return accountMap.size();
    }

    /**
     * 获取所有已注册静态账号只读集合
     *
     * @return 账号集合
     */
    public Collection<MailAccount> getAll() {
        return Collections.unmodifiableCollection(accountMap.values());
    }

    // ==================== 编程式动态账号与 LRU 缓存 ====================

    /**
     * 根据账号逻辑名称获取已缓存的动态账号（超过 TTL 时惰性淘汰并返回 null 触发回源重载）
     *
     * @param name 账号逻辑名称
     * @return 动态账号实体，若未缓存或已过期返回 null
     */
    public MailAccount getDynamic(String name) {
        if (!dynamicCacheEnabled || name == null || name.isBlank()) {
            return null;
        }
        long ttlMillis = resolveTtlMillis();
        long now = clock.millis();
        return withDynamicLock(() -> {
            CachedDynamicAccount entry = dynamicAccountByNameCache.get(name);
            if (entry == null) {
                return null;
            }
            if (isExpired(entry, now, ttlMillis)) {
                dynamicAccountByNameCache.remove(name);
                cleanupOrphanOrExpiredFingerprintLocked(
                        entry.account() != null ? entry.account().toFingerprint() : null, now, ttlMillis);
                return null;
            }
            MailAccount managed = entry.account();
            if (managed != null && managed.getSender() != null) {
                String fingerprint = managed.toFingerprint();
                // 同步刷新或补齐底层指纹 LRU 条目，防止共享指纹早期条目过期后误删仍处于存活期的兄弟别名
                CachedDynamicAccount fpEntry = dynamicAccountLruCache.get(fingerprint);
                if (fpEntry == null || isExpired(fpEntry, now, ttlMillis)) {
                    dynamicAccountLruCache.put(fingerprint, new CachedDynamicAccount(managed, entry.cachedAtMillis()));
                }
            }
            return managed;
        });
    }

    /**
     * 获取或创建编程式动态账号（依托 LRU 缓存并发复用底层 Sender，防范内存泄漏与重复握手）
     *
     * @param dynamicAccount 动态发信账号配置实体
     * @param globalProps    全局配置属性（提供连接与读写超时）
     * @return 绑定了物理池化 Sender 的受管动态账号实例
     */
    public MailAccount getOrCreateDynamic(MailAccount dynamicAccount, MailProperties globalProps) {
        Objects.requireNonNull(dynamicAccount, "dynamicAccount must not be null");
        return getOrCreateDynamic(dynamicAccount.getName(), dynamicAccount, globalProps);
    }

    /**
     * 获取或创建编程式动态账号并按指定逻辑名称纳管（依托有界 TTL + LRU 缓存并发复用底层 Sender，防范内存泄漏与重复握手）
     *
     * @param accountName    账号逻辑标识
     * @param dynamicAccount 动态发信账号配置实体
     * @param globalProps    全局配置属性（提供连接与读写超时）
     * @return 绑定了物理池化 Sender 的受管动态账号实例
     */
    public MailAccount getOrCreateDynamic(String accountName, MailAccount dynamicAccount, MailProperties globalProps) {
        Objects.requireNonNull(dynamicAccount, "dynamicAccount must not be null");
        boolean hasExplicitName = (accountName != null && !accountName.isBlank())
                || (dynamicAccount.getName() != null && !dynamicAccount.getName().isBlank());
        String effectiveName = (accountName != null && !accountName.isBlank())
                ? accountName
                : (dynamicAccount.getName() != null && !dynamicAccount.getName().isBlank() ? dynamicAccount.getName() : "dynamic");
        if (dynamicAccount.getName() == null || dynamicAccount.getName().isBlank()) {
            dynamicAccount.setName(effectiveName);
        }

        MailProperties effectiveProps = globalProps != null ? globalProps : this.globalMailProperties;
        if (!dynamicCacheEnabled) {
            if (dynamicAccount.getSender() != null) {
                return dynamicAccount;
            }
            return copyWithSender(dynamicAccount, createSender(dynamicAccount, effectiveProps));
        }

        long ttlMillis = resolveTtlMillis();
        long now = clock.millis();
        return withDynamicLock(() -> {
            purgeExpiredLocked(now, ttlMillis);

            MailAccount managed;
            if (dynamicAccount.getSender() != null) {
                managed = dynamicAccount;
            } else {
                String fingerprint = dynamicAccount.toFingerprint();
                CachedDynamicAccount cached = dynamicAccountLruCache.get(fingerprint);
                if (cached != null && !isExpired(cached, now, ttlMillis)
                        && cached.account() != null && cached.account().getSender() != null) {
                    managed = copyWithSender(dynamicAccount, cached.account().getSender());
                    // 延续共享物理 Sender 的指纹缓存租期，确保新近注册的别名不被早期别名时间戳连带过期
                    dynamicAccountLruCache.put(fingerprint, new CachedDynamicAccount(cached.account(), now));
                } else {
                    if (cached != null) {
                        dynamicAccountLruCache.remove(fingerprint);
                    }
                    JavaMailSenderImpl sender = createSender(dynamicAccount, effectiveProps);
                    managed = copyWithSender(dynamicAccount, sender);
                    dynamicAccountLruCache.put(fingerprint, new CachedDynamicAccount(managed, now));
                }
            }

            CachedDynamicAccount previousByName = dynamicAccountByNameCache.get(effectiveName);
            String newFingerprint = managed.toFingerprint();
            dynamicAccountByNameCache.put(effectiveName, new CachedDynamicAccount(managed, now));
            if (hasExplicitName && previousByName != null && previousByName.account() != null) {
                String oldFingerprint = previousByName.account().toFingerprint();
                if (!Objects.equals(oldFingerprint, newFingerprint)) {
                    cleanupOrphanOrExpiredFingerprintLocked(oldFingerprint, now, ttlMillis);
                }
            }
            return managed;
        });
    }

    /**
     * 精准驱逐指定逻辑名称的动态账号缓存并释放对应底层物理 Sender
     *
     * @param name 账号逻辑名称
     * @return 被移除的动态账号实例，若不存在返回 null
     */
    public MailAccount evictDynamic(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        long ttlMillis = resolveTtlMillis();
        long now = clock.millis();
        return withDynamicLock(() -> {
            CachedDynamicAccount removedEntry = dynamicAccountByNameCache.remove(name);
            MailAccount removed = removedEntry != null ? removedEntry.account() : null;
            if (removed != null) {
                cleanupOrphanOrExpiredFingerprintLocked(removed.toFingerprint(), now, ttlMillis);
            } else {
                // 防御性补偿：若 nameCache 已被淘汰但指纹缓存仍残留该名称且无其他别名引用，清理对应指纹缓存
                dynamicAccountLruCache.entrySet().removeIf(entry -> {
                    CachedDynamicAccount cached = entry.getValue();
                    MailAccount acc = cached != null ? cached.account() : null;
                    return cached == null || isExpired(cached, now, ttlMillis)
                            || (acc != null && name.equals(acc.getName())
                            && !hasLiveDynamicAliasWithFingerprint(entry.getKey(), now, ttlMillis));
                });
            }
            return removed;
        });
    }

    private void cleanupOrphanOrExpiredFingerprintLocked(String fingerprint, long nowMillis, long ttlMillis) {
        if (fingerprint == null) {
            return;
        }
        CachedDynamicAccount fpEntry = dynamicAccountLruCache.get(fingerprint);
        if (fpEntry == null) {
            return;
        }
        if (isExpired(fpEntry, nowMillis, ttlMillis) || !hasLiveDynamicAliasWithFingerprint(fingerprint, nowMillis, ttlMillis)) {
            dynamicAccountLruCache.remove(fingerprint);
        }
    }

    private boolean hasLiveDynamicAliasWithFingerprint(String fingerprint, long nowMillis, long ttlMillis) {
        if (fingerprint == null) {
            return false;
        }
        for (CachedDynamicAccount entry : dynamicAccountByNameCache.values()) {
            if (entry != null && !isExpired(entry, nowMillis, ttlMillis)
                    && entry.account() != null && fingerprint.equals(entry.account().toFingerprint())) {
                return true;
            }
        }
        return false;
    }

    private void purgeExpiredLocked(long nowMillis, long ttlMillis) {
        if (ttlMillis <= 0L) {
            return;
        }
        dynamicAccountByNameCache.entrySet().removeIf(entry -> isExpired(entry.getValue(), nowMillis, ttlMillis));
        dynamicAccountLruCache.entrySet().removeIf(entry -> isExpired(entry.getValue(), nowMillis, ttlMillis));
    }

    private long resolveTtlMillis() {
        return (dynamicCacheTtl != null && !dynamicCacheTtl.isNegative() && !dynamicCacheTtl.isZero())
                ? dynamicCacheTtl.toMillis()
                : 0L;
    }

    private boolean isExpired(CachedDynamicAccount entry, long nowMillis, long ttlMillis) {
        return entry == null || (ttlMillis > 0L && (nowMillis - entry.cachedAtMillis()) >= ttlMillis);
    }

    /**
     * 获取当前处于受管状态的动态账号 LRU 缓存条目数（已过滤过期条目）
     *
     * @return 动态缓存条目数
     */
    public int dynamicSize() {
        long ttlMillis = resolveTtlMillis();
        long now = clock.millis();
        return withDynamicLock(() -> {
            purgeExpiredLocked(now, ttlMillis);
            return Math.max(dynamicAccountByNameCache.size(), dynamicAccountLruCache.size());
        });
    }

    private record CachedDynamicAccount(MailAccount account, long cachedAtMillis) {
    }

    /**
     * 清理所有动态账号 LRU 缓存
     */
    public void clearDynamic() {
        withDynamicLock(() -> {
            dynamicAccountByNameCache.clear();
            dynamicAccountLruCache.clear();
        });
    }

    private <T> T withDynamicLock(Supplier<T> action) {
        dynamicLock.lock();
        try {
            return action.get();
        } finally {
            if (dynamicLock.isHeldByCurrentThread()) {
                dynamicLock.unlock();
            }
        }
    }

    private void withDynamicLock(Runnable action) {
        withDynamicLock(() -> {
            action.run();
            return null;
        });
    }

    /**
     * 校验指定账号实体的物理 SMTP 连通性（快速布尔型探测）
     *
     * @param account 待检测的发信账号
     * @return 连通成功返回 true，发生网络或认证异常返回 false
     */
    public boolean testConnection(MailAccount account) {
        try {
            testConnectionOrThrow(account);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 校验指定逻辑名称账号的物理 SMTP 连通性（快速布尔型探测）
     *
     * @param accountName 账号逻辑名称
     * @return 连通成功返回 true，发生网络或认证异常返回 false
     */
    public boolean testConnection(String accountName) {
        try {
            testConnectionOrThrow(accountName);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 校验指定逻辑名称账号的物理 SMTP 连通性（异常型探测，失败时抛出语义化异常并保留因果链）
     *
     * @param accountName 账号逻辑名称
     * @throws MailSendException 连通失败或账号不存在时抛出
     */
    public void testConnectionOrThrow(String accountName) {
        MailAccount account = get(accountName);
        if (account == null) {
            account = getDynamic(accountName);
        }
        if (account == null) {
            throw new MailSendException(MailResultCode.MAIL_ACCOUNT_NOT_FOUND, "未找到指定的发信账号: [" + accountName + "]");
        }
        testConnectionOrThrow(account);
    }

    /**
     * 校验指定账号实体的物理 SMTP 连通性（异常型探测，失败时抛出语义化异常并保留因果链）
     *
     * @param account 待检测的发信账号
     * @throws MailSendException 连通失败时抛出
     */
    public void testConnectionOrThrow(MailAccount account) {
        if (account == null) {
            throw new IllegalArgumentException("MailAccount must not be null");
        }
        JavaMailSenderImpl sender = account.getSender();
        if (sender == null) {
            sender = createSender(account, this.globalMailProperties);
        }
        doTestConnection(account, sender);
    }

    private void doTestConnection(MailAccount account, JavaMailSenderImpl sender) {
        try {
            executeWithOAuth2Refresh(account, sender, this.accessTokenProvider, sender::testConnection);
        } catch (MailSendException mse) {
            throw mse;
        } catch (AuthenticationFailedException afe) {
            throw new MailSendException(MailResultCode.MAIL_AUTHENTICATION_ERROR,
                    "发件账号 [" + account.getName() + "] 邮件服务器身份认证失败: " + afe.getMessage(), afe);
        } catch (MessagingException me) {
            if (isAuthenticationFailure(me)) {
                throw new MailSendException(MailResultCode.MAIL_AUTHENTICATION_ERROR,
                        "发件账号 [" + account.getName() + "] 邮件服务器身份认证失败: " + me.getMessage(), me);
            }
            Throwable cause = me.getCause();
            if (isTimeoutOrConnectRefused(me, cause)) {
                throw new MailSendException(MailResultCode.MAIL_CONNECT_TIMEOUT,
                        "发件账号 [" + account.getName() + "] 邮件服务器连接超时或无法连接: " + me.getMessage(), me);
            }
            throw new MailSendException(MailResultCode.MAIL_SEND_ERROR,
                    "发件账号 [" + account.getName() + "] 邮件服务器连通性检测失败: " + me.getMessage(), me);
        } catch (Exception e) {
            if (isAuthenticationFailure(e)) {
                throw new MailSendException(MailResultCode.MAIL_AUTHENTICATION_ERROR,
                        "发件账号 [" + account.getName() + "] 邮件服务器身份认证失败: " + e.getMessage(), e);
            }
            throw new MailSendException(MailResultCode.MAIL_SEND_ERROR,
                    "发件账号 [" + account.getName() + "] 邮件服务器连通性检测异常: " + e.getMessage(), e);
        }
    }

    /**
     * 执行带 XOAUTH2 令牌动态注入与认证失败单次刷新重试的发送/探活操作
     *
     * @param account       目标发信账号
     * @param sender        物理发信器
     * @param tokenProvider 令牌供给器（可为 null）
     * @param action        实际连接或投递动作
     * @throws Exception 原始或转换后异常
     */
    public void executeWithOAuth2Refresh(MailAccount account, JavaMailSenderImpl sender,
                                         MailAccessTokenProvider tokenProvider,
                                         CheckedSenderAction action) throws Exception {
        if (account.resolveEffectiveAuthMode() != AuthMode.XOAUTH2) {
            action.execute();
            return;
        }
        MailAccessTokenProvider effectiveProvider = tokenProvider != null ? tokenProvider : this.accessTokenProvider;
        boolean refreshedOnInit = false;
        String initialToken = resolveInitialOAuth2Token(account, effectiveProvider);
        if ((initialToken == null || initialToken.isBlank()) && effectiveProvider != null) {
            initialToken = invokeRefreshAccessToken(account, effectiveProvider);
            refreshedOnInit = true;
        }
        applySenderPasswordIfChanged(sender, initialToken);
        try {
            action.execute();
        } catch (Exception ex) {
            if (!refreshedOnInit && effectiveProvider != null && isAuthenticationFailure(ex)) {
                String refreshed = invokeRefreshAccessToken(account, effectiveProvider);
                if (refreshed != null && !refreshed.isBlank()) {
                    applySenderPasswordIfChanged(sender, refreshed);
                    action.execute();
                    return;
                }
            }
            throw ex;
        }
    }

    private void applySenderPasswordIfChanged(JavaMailSenderImpl sender, String token) {
        if (token == null || token.isBlank()) {
            return;
        }
        oauthExecutionLock.lock();
        try {
            if (!token.equals(sender.getPassword())) {
                sender.setPassword(token);
            }
        } finally {
            if (oauthExecutionLock.isHeldByCurrentThread()) {
                oauthExecutionLock.unlock();
            }
        }
    }

    private static String resolveInitialOAuth2Token(MailAccount account, MailAccessTokenProvider tokenProvider) {
        if (tokenProvider != null) {
            try {
                String provided = tokenProvider.getAccessToken(account);
                if (provided != null && !provided.isBlank()) {
                    return provided;
                }
            } catch (Exception e) {
                throw new MailSendException(MailResultCode.MAIL_AUTHENTICATION_ERROR,
                        "获取 XOAUTH2 访问令牌失败: " + e.getMessage(), e);
            }
        }
        return account.resolveStaticAccessToken();
    }

    private static String invokeRefreshAccessToken(MailAccount account, MailAccessTokenProvider tokenProvider) {
        try {
            return tokenProvider.refreshAccessToken(account);
        } catch (Exception e) {
            throw new MailSendException(MailResultCode.MAIL_AUTHENTICATION_ERROR,
                    "刷新 XOAUTH2 访问令牌失败: " + e.getMessage(), e);
        }
    }

    /**
     * 判断异常因果链是否属于 SMTP 身份认证失败
     *
     * @param throwable 异常对象
     * @return true 表示身份认证失败
     */
    public static boolean isAuthenticationFailure(Throwable throwable) {
        if (throwable == null) {
            return false;
        }
        if (throwable instanceof org.springframework.mail.MailSendException springEx) {
            Exception[] messageExceptions = springEx.getMessageExceptions();
            if (messageExceptions != null) {
                for (Exception me : messageExceptions) {
                    if (isAuthenticationFailure(me)) {
                        return true;
                    }
                }
            }
        }
        Throwable current = throwable;
        while (current != null) {
            if (current instanceof MailAuthenticationException || current instanceof AuthenticationFailedException) {
                return true;
            }
            if (current instanceof MailSendException mse && mse.getResultCode() == MailResultCode.MAIL_AUTHENTICATION_ERROR) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    /**
     * 可抛受检异常的发信/探活回调接口
     */
    @FunctionalInterface
    public interface CheckedSenderAction {
        /**
         * 执行底层发信或连通性探活操作
         *
         * @throws Exception 执行失败时抛出异常
         */
        void execute() throws Exception;
    }

    private static boolean isTimeoutOrConnectRefused(Throwable t, Throwable cause) {
        if (t instanceof java.net.SocketTimeoutException || t instanceof java.net.ConnectException) {
            return true;
        }
        if (cause instanceof java.net.SocketTimeoutException || cause instanceof java.net.ConnectException) {
            return true;
        }
        String msg = t.getMessage();
        if (msg != null) {
            String lower = msg.toLowerCase(Locale.ROOT);
            return lower.contains("timeout") || lower.contains("connect refused") || lower.contains("connection refused") || lower.contains("could not connect");
        }
        return false;
    }

    /**
     * 为指定账号模型构建物理 JavaMailSenderImpl 实例
     *
     * @param account     账号配置模型
     * @param globalProps 全局超时与协议配置
     * @return 发送器实现
     */
    public static JavaMailSenderImpl createSender(MailAccount account, MailProperties globalProps) {
        JavaMailSenderImpl sender = new JavaMailSenderImpl();
        sender.setHost(account.getHost());
        sender.setPort(account.getPort() > 0 ? account.getPort() : 465);
        sender.setDefaultEncoding(StandardCharsets.UTF_8.name());

        Properties props = sender.getJavaMailProperties();
        props.put("mail.transport.protocol", account.getProtocol() != null ? account.getProtocol() : "smtp");

        AuthMode effectiveAuthMode = account.resolveEffectiveAuthMode();
        if (effectiveAuthMode == AuthMode.NONE) {
            props.put("mail.smtp.auth", "false");
            sender.setUsername(null);
            sender.setPassword(null);
        } else if (effectiveAuthMode == AuthMode.XOAUTH2) {
            sender.setUsername(account.getUsername());
            sender.setPassword(account.resolveStaticAccessToken());
            props.put("mail.smtp.auth", "true");
            props.put("mail.smtp.auth.mechanisms", "XOAUTH2");
        } else {
            sender.setUsername(account.getUsername());
            sender.setPassword(account.getPassword());
            props.put("mail.smtp.auth", "true");
        }

        if (globalProps != null) {
            if (globalProps.getConnectionTimeout() != null) {
                props.put("mail.smtp.connectiontimeout", String.valueOf(globalProps.getConnectionTimeout().toMillis()));
            }
            if (globalProps.getReadTimeout() != null) {
                props.put("mail.smtp.timeout", String.valueOf(globalProps.getReadTimeout().toMillis()));
            }
            if (globalProps.getWriteTimeout() != null) {
                props.put("mail.smtp.writetimeout", String.valueOf(globalProps.getWriteTimeout().toMillis()));
            }
        }

        applySslProperties(props, account);
        if (account.getProperties() != null) {
            props.putAll(account.getProperties());
        }

        return sender;
    }

    private static void applySslProperties(Properties props, MailAccount account) {
        String trust = (account.getSslTrust() != null && !account.getSslTrust().isBlank())
                ? account.getSslTrust().trim()
                : null;
        if (account.isSsl()) {
            props.put("mail.smtp.ssl.enable", "true");
            if (trust != null) {
                props.put("mail.smtp.ssl.trust", trust);
                props.put("mail.smtp.ssl.checkserveridentity", "*".equals(trust) ? "false" : "true");
            } else {
                props.put("mail.smtp.ssl.checkserveridentity", "true");
            }
        }
        if (account.isStarttls()) {
            props.put("mail.smtp.starttls.enable", "true");
            if (!account.isSsl() && trust != null) {
                props.put("mail.smtp.ssl.trust", trust);
            }
        }
    }

    private MailAccount copyWithSender(MailAccount source, JavaMailSenderImpl sender) {
        return source.withSender(sender);
    }
}
