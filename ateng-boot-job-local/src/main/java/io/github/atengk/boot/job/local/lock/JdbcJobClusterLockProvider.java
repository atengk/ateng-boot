package io.github.atengk.boot.job.local.lock;

import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.job.local.properties.JobLocalProperties;
import io.github.atengk.boot.job.local.util.JobIdentitySupport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Calendar;
import java.util.TimeZone;
import java.util.function.Supplier;

/**
 * 纯 ANSI JDBC 轻量集群互斥锁提供者
 * <p>
 * 面向仅具备关系型数据库、未引入 Redis 的单体双活或轻量微服务部署场景，基于单张极简锁表实现原子抢占、
 * 过期接管、属主防误删、租约续期与最小持有窗口收缩，零数据库方言绑定。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-16
 */
public class JdbcJobClusterLockProvider implements JobClusterLockProvider {

    private static final Logger log = LoggerFactory.getLogger(JdbcJobClusterLockProvider.class);

    public static final String DEFAULT_TABLE_NAME = "ateng_job_lock";
    private static final Duration DEFAULT_LEASE_TIME = Duration.ofMinutes(5);
    private static final int MAX_LOCK_KEY_LENGTH = 200;
    private static final int MAX_LOCK_OWNER_LENGTH = 128;
    private static final int SHA256_HEX_LENGTH = 64;
    private static final TimeZone UTC_TIME_ZONE = TimeZone.getTimeZone("UTC");

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate requiresNewTxTemplate;
    private final String tableName;
    private final String namespace;
    private final String nodeId;
    private final Duration defaultLeaseTime;
    private final Clock clock;

    private final String acquireExpiredSql;
    private final String insertLockSql;
    private final String unlockSql;
    private final String updateLeaseSql;
    private final String isLockedSql;

    public JdbcJobClusterLockProvider(JdbcTemplate jdbcTemplate) {
        this(jdbcTemplate, DEFAULT_TABLE_NAME, "", null, DEFAULT_LEASE_TIME, false);
    }

    public JdbcJobClusterLockProvider(JdbcTemplate jdbcTemplate,
                                      String tableName,
                                      String namespace,
                                      String nodeId,
                                      Duration defaultLeaseTime,
                                      boolean autoCreateTable) {
        this(jdbcTemplate, tableName, namespace, nodeId, defaultLeaseTime, autoCreateTable, Clock.systemUTC(), null);
    }

    public JdbcJobClusterLockProvider(JdbcTemplate jdbcTemplate,
                                      String tableName,
                                      String namespace,
                                      String nodeId,
                                      Duration defaultLeaseTime,
                                      boolean autoCreateTable,
                                      PlatformTransactionManager transactionManager) {
        this(jdbcTemplate, tableName, namespace, nodeId, defaultLeaseTime, autoCreateTable, Clock.systemUTC(), transactionManager);
    }

    JdbcJobClusterLockProvider(JdbcTemplate jdbcTemplate,
                               String tableName,
                               String namespace,
                               String nodeId,
                               Duration defaultLeaseTime,
                               boolean autoCreateTable,
                               Clock clock) {
        this(jdbcTemplate, tableName, namespace, nodeId, defaultLeaseTime, autoCreateTable, clock, null);
    }

    JdbcJobClusterLockProvider(JdbcTemplate jdbcTemplate,
                               String tableName,
                               String namespace,
                               String nodeId,
                               Duration defaultLeaseTime,
                               boolean autoCreateTable,
                               Clock clock,
                               PlatformTransactionManager transactionManager) {
        if (jdbcTemplate == null) {
            throw new IllegalArgumentException("JdbcTemplate must not be null");
        }
        String resolvedTable = StringUtils.hasText(tableName) ? tableName.trim() : DEFAULT_TABLE_NAME;
        if (resolvedTable.length() > 128
                || !JobLocalProperties.SAFE_JDBC_TABLE_NAME_PATTERN.matcher(resolvedTable).matches()) {
            throw new IllegalArgumentException("Illegal JDBC job lock tableName: [" + resolvedTable + "]");
        }
        this.jdbcTemplate = jdbcTemplate;
        if (transactionManager != null) {
            TransactionTemplate tx = new TransactionTemplate(transactionManager);
            tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            this.requiresNewTxTemplate = tx;
        } else {
            this.requiresNewTxTemplate = null;
        }
        this.tableName = resolvedTable;
        this.namespace = StringUtils.hasText(namespace) ? namespace.trim() : "";
        this.nodeId = StringUtils.hasText(nodeId) ? nodeId.trim() : JobIdentitySupport.generateDefaultNodeId();
        this.defaultLeaseTime = (defaultLeaseTime != null && !defaultLeaseTime.isZero() && !defaultLeaseTime.isNegative())
                ? defaultLeaseTime
                : DEFAULT_LEASE_TIME;
        this.clock = clock != null ? clock : Clock.systemUTC();

        this.acquireExpiredSql = "UPDATE " + resolvedTable
                + " SET lock_owner = ?, acquired_at = ?, lease_expire_at = ?"
                + " WHERE lock_key = ? AND lease_expire_at <= ?";
        this.insertLockSql = "INSERT INTO " + resolvedTable
                + " (lock_key, lock_owner, acquired_at, lease_expire_at) VALUES (?, ?, ?, ?)";
        this.unlockSql = "DELETE FROM " + resolvedTable
                + " WHERE lock_key = ? AND lock_owner = ?";
        this.updateLeaseSql = "UPDATE " + resolvedTable
                + " SET lease_expire_at = ?"
                + " WHERE lock_key = ? AND lock_owner = ? AND lease_expire_at > ?";
        this.isLockedSql = "SELECT COUNT(*) FROM " + resolvedTable
                + " WHERE lock_key = ? AND lease_expire_at > ?";

        if (autoCreateTable) {
            ensureTableExists();
        }
    }

    @Override
    public JobLockHandle tryLock(String jobName, Duration leaseTime) {
        if (!StringUtils.hasText(jobName)) {
            return JobLockHandle.failed(jobName);
        }
        String rawJobName = jobName.trim();
        String dbLockKey = buildDbLockKey(rawJobName);
        Duration effectiveLease = (leaseTime != null && !leaseTime.isZero() && !leaseTime.isNegative())
                ? leaseTime
                : defaultLeaseTime;
        String lockOwner = buildBoundedLockOwner(nodeId, Thread.currentThread().getName(), IdUtil.fastSimpleUUID());
        Instant now = clock.instant();
        Instant expireAt = now.plus(effectiveLease);
        Timestamp nowTs = Timestamp.from(now);
        Timestamp expireTs = Timestamp.from(expireAt);

        try {
            // 在 REQUIRES_NEW 独立短事务内执行抢锁，避免 INSERT 主键冲突毒化 PostgreSQL 外层业务事务或随外层回滚丢锁
            boolean acquired = executeInRequiresNew(() -> {
                int updated = jdbcTemplate.update(acquireExpiredSql, ps -> {
                    ps.setString(1, lockOwner);
                    ps.setTimestamp(2, nowTs, utcCalendar());
                    ps.setTimestamp(3, expireTs, utcCalendar());
                    ps.setString(4, dbLockKey);
                    ps.setTimestamp(5, nowTs, utcCalendar());
                });
                if (updated > 0) {
                    log.debug("Node [{}] acquired expired JDBC cluster lock for job [{}] (key: [{}], owner: [{}])",
                            nodeId, rawJobName, dbLockKey, lockOwner);
                    return true;
                }
                int inserted = jdbcTemplate.update(insertLockSql, ps -> {
                    ps.setString(1, dbLockKey);
                    ps.setString(2, lockOwner);
                    ps.setTimestamp(3, nowTs, utcCalendar());
                    ps.setTimestamp(4, expireTs, utcCalendar());
                });
                if (inserted > 0) {
                    log.debug("Node [{}] acquired new JDBC cluster lock for job [{}] (key: [{}], owner: [{}])",
                            nodeId, rawJobName, dbLockKey, lockOwner);
                    return true;
                }
                return false;
            });
            return acquired
                    ? JobLockHandle.success(rawJobName, lockOwner, expireAt, now)
                    : JobLockHandle.failed(rawJobName);
        } catch (DuplicateKeyException dupEx) {
            log.debug("JDBC cluster lock for job [{}] (key: [{}]) is currently held by another node",
                    rawJobName, dbLockKey);
            return JobLockHandle.failed(rawJobName);
        } catch (DataAccessException ex) {
            log.debug("Failed to acquire JDBC cluster lock for job [{}] (key: [{}]): {}",
                    rawJobName, dbLockKey, ex.getMessage());
            return JobLockHandle.error(rawJobName, ex);
        } catch (Throwable ex) {
            if (ex instanceof VirtualMachineError || ex instanceof LinkageError) {
                throw (Error) ex;
            }
            log.debug("Unexpected failure acquiring JDBC cluster lock for job [{}]: {}", rawJobName, ex.getMessage());
            return JobLockHandle.error(rawJobName, ex);
        }
    }

    @Override
    public boolean unlock(JobLockHandle handle) {
        if (ClusterLockSupport.isInvalidHandle(handle)) {
            return false;
        }
        String rawJobName = handle.getLockKey().trim();
        String dbLockKey = buildDbLockKey(rawJobName);
        String expectedOwner = handle.getLockOwner();
        try {
            int deleted = executeInRequiresNew(() -> jdbcTemplate.update(unlockSql, dbLockKey, expectedOwner));
            boolean released = deleted > 0;
            if (!released) {
                log.warn("JDBC cluster lock release ignored for job [{}] (key: [{}]): owner [{}] mismatch or already expired",
                        rawJobName, dbLockKey, expectedOwner);
            }
            return released;
        } catch (Throwable ex) {
            if (ex instanceof VirtualMachineError || ex instanceof LinkageError) {
                throw (Error) ex;
            }
            log.error("Failed to release JDBC cluster lock for job [{}] (key: [{}]): {}",
                    rawJobName, dbLockKey, ex.getMessage(), ex);
            return false;
        }
    }

    @Override
    public boolean unlock(JobLockHandle handle, Duration minHoldTime) {
        if (ClusterLockSupport.isInvalidHandle(handle)) {
            return false;
        }
        Instant now = clock.instant();
        ClusterLockSupport.MinHoldWindow window = ClusterLockSupport.resolveShrinkWindow(handle, minHoldTime, now);
        if (window == null) {
            return unlock(handle);
        }
        String rawJobName = handle.getLockKey().trim();
        String dbLockKey = buildDbLockKey(rawJobName);
        Timestamp targetTs = Timestamp.from(window.targetExpireAt());
        Timestamp nowTs = Timestamp.from(now);
        try {
            int updated = executeInRequiresNew(() -> jdbcTemplate.update(updateLeaseSql, ps -> {
                ps.setTimestamp(1, targetTs, utcCalendar());
                ps.setString(2, dbLockKey);
                ps.setString(3, handle.getLockOwner());
                ps.setTimestamp(4, nowTs, utcCalendar());
            }));
            return updated > 0;
        } catch (Throwable ex) {
            if (ex instanceof VirtualMachineError || ex instanceof LinkageError) {
                throw (Error) ex;
            }
            log.error("Failed to shrink JDBC cluster lock for job [{}] (key: [{}]): {}",
                    rawJobName, dbLockKey, ex.getMessage(), ex);
            return false;
        }
    }

    @Override
    public boolean renew(JobLockHandle handle, Duration leaseTime) {
        return renewWithResult(handle, leaseTime).isRenewed();
    }

    @Override
    public RenewResult renewWithResult(JobLockHandle handle, Duration leaseTime) {
        if (ClusterLockSupport.isInvalidHandle(handle)
                || leaseTime == null || leaseTime.isZero() || leaseTime.isNegative()) {
            return RenewResult.notHeld();
        }
        Duration effectiveLease = leaseTime.toMillis() < 1L ? Duration.ofMillis(1) : leaseTime;
        Instant now = clock.instant();
        Instant newExpireAt = now.plus(effectiveLease);
        String rawJobName = handle.getLockKey().trim();
        String dbLockKey = buildDbLockKey(rawJobName);
        Timestamp expireTs = Timestamp.from(newExpireAt);
        Timestamp nowTs = Timestamp.from(now);
        try {
            int updated = executeInRequiresNew(() -> jdbcTemplate.update(updateLeaseSql, ps -> {
                ps.setTimestamp(1, expireTs, utcCalendar());
                ps.setString(2, dbLockKey);
                ps.setString(3, handle.getLockOwner());
                ps.setTimestamp(4, nowTs, utcCalendar());
            }));
            return updated > 0 ? RenewResult.renewed() : RenewResult.notHeld();
        } catch (Throwable ex) {
            if (ex instanceof VirtualMachineError || ex instanceof LinkageError) {
                throw (Error) ex;
            }
            log.error("Failed to renew JDBC cluster lock for job [{}] (key: [{}]): {}",
                    rawJobName, dbLockKey, ex.getMessage(), ex);
            return RenewResult.error(ex);
        }
    }

    @Override
    public boolean isLocked(String jobName) {
        if (!StringUtils.hasText(jobName)) {
            return false;
        }
        String dbLockKey = buildDbLockKey(jobName.trim());
        Timestamp nowTs = Timestamp.from(clock.instant());
        try {
            Integer count = executeInRequiresNew(() -> jdbcTemplate.query(isLockedSql, ps -> {
                ps.setString(1, dbLockKey);
                ps.setTimestamp(2, nowTs, utcCalendar());
            }, rs -> rs.next() ? rs.getInt(1) : 0));
            return count != null && count > 0;
        } catch (Throwable ex) {
            if (ex instanceof VirtualMachineError || ex instanceof LinkageError) {
                throw (Error) ex;
            }
            log.error("Failed to query JDBC cluster lock state for job [{}] (key: [{}]): {}",
                    jobName, dbLockKey, ex.getMessage(), ex);
            return false;
        }
    }

    @Override
    public boolean checkHealth() {
        try {
            return executeInRequiresNew(this::tableExists);
        } catch (Throwable ex) {
            if (ex instanceof VirtualMachineError || ex instanceof LinkageError) {
                throw (Error) ex;
            }
            log.debug("JDBC cluster lock health probe failed for table [{}]: {}", tableName, ex.getMessage());
            return false;
        }
    }

    @Override
    public String getProviderName() {
        return "JDBC";
    }

    public String getTableName() {
        return tableName;
    }

    public String getNamespace() {
        return namespace;
    }

    public String getNodeId() {
        return nodeId;
    }

    public String buildDbLockKey(String jobName) {
        String trimmed = jobName != null ? jobName.trim() : "";
        String fullKey = StringUtils.hasText(namespace) ? (namespace + ":" + trimmed) : trimmed;
        if (fullKey.length() <= MAX_LOCK_KEY_LENGTH) {
            return fullKey;
        }
        // 超长键名自动执行 SHA-256 确定性折叠（保留可读前缀 + 64 位摘要），严格保证 <= 200 字符零碰撞
        String digest = sha256Hex(fullKey);
        int prefixLimit = MAX_LOCK_KEY_LENGTH - 1 - SHA256_HEX_LENGTH;
        return fullKey.substring(0, prefixLimit) + ":" + digest;
    }

    /**
     * 构造严格受控于 VARCHAR(128) 列宽上限的属主签名（超长时截断前缀并 100% 保留末尾唯一 UUID）
     */
    static String buildBoundedLockOwner(String nodeId, String threadName, String uniqueId) {
        String safeUnique = StringUtils.hasText(uniqueId) ? uniqueId : IdUtil.fastSimpleUUID();
        if (safeUnique.length() >= MAX_LOCK_OWNER_LENGTH) {
            return safeUnique.substring(0, MAX_LOCK_OWNER_LENGTH);
        }
        String prefix = (nodeId != null ? nodeId : "") + "@" + (threadName != null ? threadName : "");
        int maxPrefixLen = MAX_LOCK_OWNER_LENGTH - 1 - safeUnique.length();
        if (prefix.length() > maxPrefixLen) {
            prefix = prefix.substring(0, maxPrefixLen);
        }
        return prefix + ":" + safeUnique;
    }

    private <T> T executeInRequiresNew(Supplier<T> action) {
        if (requiresNewTxTemplate == null) {
            return action.get();
        }
        return requiresNewTxTemplate.execute(status -> action.get());
    }

    private static Calendar utcCalendar() {
        return Calendar.getInstance(UTC_TIME_ZONE);
    }

    private static String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm is unavailable in current JVM", ex);
        }
    }

    private void ensureTableExists() {
        if (tableExists()) {
            return;
        }
        String createSql = "CREATE TABLE " + tableName + " ("
                + "lock_key VARCHAR(200) NOT NULL PRIMARY KEY, "
                + "lock_owner VARCHAR(128) NOT NULL, "
                + "acquired_at TIMESTAMP(3) NOT NULL, "
                + "lease_expire_at TIMESTAMP(3) NOT NULL"
                + ")";
        try {
            jdbcTemplate.execute(createSql);
            log.info("Created JDBC job cluster lock table [{}] automatically", tableName);
        } catch (DataAccessException ex) {
            if (!tableExists()) {
                throw new IllegalStateException("Failed to auto-create JDBC cluster lock table [" + tableName + "]", ex);
            }
        }
    }

    private boolean tableExists() {
        try {
            jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + tableName + " WHERE 1 = 0", Integer.class);
            return true;
        } catch (DataAccessException ex) {
            return false;
        }
    }
}
