package io.github.atengk.boot.job.local.lock;

import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.job.local.util.JobIdentitySupport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.util.StringUtils;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.regex.Pattern;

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
    private static final Pattern SAFE_TABLE_NAME_PATTERN = Pattern.compile("^[a-zA-Z_][a-zA-Z0-9_$.]{0,127}$");
    private static final int MAX_LOCK_KEY_LENGTH = 200;

    private final JdbcTemplate jdbcTemplate;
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
        this(jdbcTemplate, tableName, namespace, nodeId, defaultLeaseTime, autoCreateTable, Clock.systemUTC());
    }

    JdbcJobClusterLockProvider(JdbcTemplate jdbcTemplate,
                               String tableName,
                               String namespace,
                               String nodeId,
                               Duration defaultLeaseTime,
                               boolean autoCreateTable,
                               Clock clock) {
        if (jdbcTemplate == null) {
            throw new IllegalArgumentException("JdbcTemplate must not be null");
        }
        String resolvedTable = StringUtils.hasText(tableName) ? tableName.trim() : DEFAULT_TABLE_NAME;
        if (!SAFE_TABLE_NAME_PATTERN.matcher(resolvedTable).matches()) {
            throw new IllegalArgumentException("Illegal JDBC job lock tableName: [" + resolvedTable + "]");
        }
        this.jdbcTemplate = jdbcTemplate;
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
        String lockOwner = nodeId + "@" + Thread.currentThread().getName() + ":" + IdUtil.fastSimpleUUID();
        Instant now = clock.instant();
        Instant expireAt = now.plus(effectiveLease);
        Timestamp nowTs = Timestamp.from(now);
        Timestamp expireTs = Timestamp.from(expireAt);

        try {
            // 1. 先尝试通过条件 UPDATE 原子接管已过期锁记录
            int updated = jdbcTemplate.update(acquireExpiredSql, lockOwner, nowTs, expireTs, dbLockKey, nowTs);
            if (updated > 0) {
                log.debug("Node [{}] acquired expired JDBC cluster lock for job [{}] (key: [{}], owner: [{}])",
                        nodeId, rawJobName, dbLockKey, lockOwner);
                return JobLockHandle.success(rawJobName, lockOwner, expireAt, now);
            }

            // 2. 无现存或未过期记录时尝试 INSERT 新锁记录，主键冲突即代表竞争失败
            try {
                int inserted = jdbcTemplate.update(insertLockSql, dbLockKey, lockOwner, nowTs, expireTs);
                if (inserted > 0) {
                    log.debug("Node [{}] acquired new JDBC cluster lock for job [{}] (key: [{}], owner: [{}])",
                            nodeId, rawJobName, dbLockKey, lockOwner);
                    return JobLockHandle.success(rawJobName, lockOwner, expireAt, now);
                }
                return JobLockHandle.failed(rawJobName);
            } catch (DuplicateKeyException dupEx) {
                log.debug("JDBC cluster lock for job [{}] (key: [{}]) is currently held by another node",
                        rawJobName, dbLockKey);
                return JobLockHandle.failed(rawJobName);
            }
        } catch (DataAccessException ex) {
            log.debug("Failed to acquire JDBC cluster lock for job [{}] (key: [{}]): {}",
                    rawJobName, dbLockKey, ex.getMessage());
            return JobLockHandle.error(rawJobName, ex);
        } catch (Exception ex) {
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
            int deleted = jdbcTemplate.update(unlockSql, dbLockKey, expectedOwner);
            boolean released = deleted > 0;
            if (!released) {
                log.warn("JDBC cluster lock release ignored for job [{}] (key: [{}]): owner [{}] mismatch or already expired",
                        rawJobName, dbLockKey, expectedOwner);
            }
            return released;
        } catch (Exception ex) {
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
        try {
            int updated = jdbcTemplate.update(
                    updateLeaseSql,
                    Timestamp.from(window.targetExpireAt()),
                    dbLockKey,
                    handle.getLockOwner(),
                    Timestamp.from(now)
            );
            return updated > 0;
        } catch (Exception ex) {
            log.error("Failed to shrink JDBC cluster lock for job [{}] (key: [{}]): {}",
                    rawJobName, dbLockKey, ex.getMessage(), ex);
            return false;
        }
    }

    @Override
    public boolean renew(JobLockHandle handle, Duration leaseTime) {
        if (ClusterLockSupport.isInvalidHandle(handle)
                || leaseTime == null || leaseTime.isZero() || leaseTime.isNegative() || leaseTime.toMillis() <= 0) {
            return false;
        }
        Instant now = clock.instant();
        Instant newExpireAt = now.plus(leaseTime);
        String rawJobName = handle.getLockKey().trim();
        String dbLockKey = buildDbLockKey(rawJobName);
        try {
            int updated = jdbcTemplate.update(
                    updateLeaseSql,
                    Timestamp.from(newExpireAt),
                    dbLockKey,
                    handle.getLockOwner(),
                    Timestamp.from(now)
            );
            return updated > 0;
        } catch (Exception ex) {
            log.error("Failed to renew JDBC cluster lock for job [{}] (key: [{}]): {}",
                    rawJobName, dbLockKey, ex.getMessage(), ex);
            return false;
        }
    }

    @Override
    public boolean isLocked(String jobName) {
        if (!StringUtils.hasText(jobName)) {
            return false;
        }
        String dbLockKey = buildDbLockKey(jobName.trim());
        try {
            Integer count = jdbcTemplate.queryForObject(isLockedSql, Integer.class, dbLockKey, Timestamp.from(clock.instant()));
            return count != null && count > 0;
        } catch (Exception ex) {
            log.error("Failed to query JDBC cluster lock state for job [{}] (key: [{}]): {}",
                    jobName, dbLockKey, ex.getMessage(), ex);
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
        if (fullKey.length() > MAX_LOCK_KEY_LENGTH) {
            throw new IllegalArgumentException(
                    "JDBC cluster lock key exceeds max length (" + MAX_LOCK_KEY_LENGTH + "): " + fullKey);
        }
        return fullKey;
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
