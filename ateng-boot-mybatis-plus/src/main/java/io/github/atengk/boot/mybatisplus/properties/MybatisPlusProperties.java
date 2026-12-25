package io.github.atengk.boot.mybatisplus.properties;

import com.baomidou.mybatisplus.annotation.DbType;
import io.github.atengk.boot.mybatisplus.enums.CryptoAlgorithm;
import io.github.atengk.boot.mybatisplus.enums.CryptoWriteVersion;
import io.github.atengk.boot.mybatisplus.enums.DataPermissionFailureStrategy;
import io.github.atengk.boot.mybatisplus.enums.MissingTenantStrategy;
import io.github.atengk.boot.mybatisplus.enums.MysqlStreamingMode;
import io.github.atengk.boot.mybatisplus.enums.TenantIdType;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.NestedConfigurationProperty;
import org.springframework.validation.Errors;
import org.springframework.validation.Validator;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * MyBatis-Plus 持久层增强模块全量强类型配置属性
 * 统一纳管审计填充、行级多租户、细粒度数据权限、逻辑删除穿透、分页防刷、防全表删改、
 * 乐观锁与悲观锁、流式游标、批量写入、雪花发号、透明加解密、动态查询、外部动态 SQL、
 * 慢 SQL 防风暴、物理 SQL 审计、变更 Diff 审计、多数据源守卫与低基数 Micrometer 指标配置。
 * <p>
 * 实现 Spring 原生 {@link Validator} 契约在属性绑定阶段直接执行启动期 Fail-Fast 校验，
 * 不依赖 {@code hibernate-validator} 等第三方 JSR-303 提供者。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-15
 */
@ConfigurationProperties(prefix = "ateng.boot.mybatis-plus")
public class MybatisPlusProperties implements Validator {

    private static final Pattern SAFE_SQL_IDENTIFIER = Pattern.compile("^[a-zA-Z_][a-zA-Z0-9_]{0,63}$");
    private static final Pattern SAFE_KEY_ID = Pattern.compile("^[a-zA-Z0-9_-]{1,32}$");

    /**
     * 是否启用 MyBatis-Plus 模块自动装配（默认 true）
     */
    private boolean enabled = true;

    /**
     * 慢 SQL 性能审计与告警拦截器配置
     */
    @NestedConfigurationProperty
    private SlowSqlProperties slowSql = new SlowSqlProperties();

    /**
     * 行级多租户插件配置
     */
    @NestedConfigurationProperty
    private TenantProperties tenant = new TenantProperties();

    /**
     * 细粒度数据权限插件配置
     */
    @NestedConfigurationProperty
    private DataPermissionProperties dataPermission = new DataPermissionProperties();

    /**
     * 原生批量操作属性配置
     */
    @NestedConfigurationProperty
    private BatchProperties batch = new BatchProperties();

    /**
     * 自动审计填充配置
     */
    @NestedConfigurationProperty
    private AuditProperties audit = new AuditProperties();

    /**
     * 分页插件配置
     */
    @NestedConfigurationProperty
    private PaginationProperties pagination = new PaginationProperties();

    /**
     * 防全表更新/删除插件配置
     */
    @NestedConfigurationProperty
    private BlockAttackProperties blockAttack = new BlockAttackProperties();

    /**
     * 乐观锁插件与并发重试配置
     */
    @NestedConfigurationProperty
    private OptimisticLockerProperties optimisticLocker = new OptimisticLockerProperties();

    /**
     * 悲观行锁治理配置
     */
    @NestedConfigurationProperty
    private PessimisticLockProperties pessimisticLock = new PessimisticLockProperties();

    /**
     * 受管游标流式查询配置
     */
    @NestedConfigurationProperty
    private StreamingProperties streaming = new StreamingProperties();

    /**
     * 雪花发号器配置
     */
    @NestedConfigurationProperty
    private SnowflakeProperties snowflake = new SnowflakeProperties();

    /**
     * 数据持久化透明加解密配置
     */
    @NestedConfigurationProperty
    private CryptoProperties crypto = new CryptoProperties();

    /**
     * 外部动态 SQL 增强配置
     */
    @NestedConfigurationProperty
    private DynamicSqlProperties dynamicSql = new DynamicSqlProperties();

    /**
     * 动态查询条件转译引擎配置
     */
    @NestedConfigurationProperty
    private DynamicQueryProperties dynamicQuery = new DynamicQueryProperties();

    /**
     * 持久层守卫与诊断探针配置
     */
    @NestedConfigurationProperty
    private GuardProperties guard = new GuardProperties();

    /**
     * 数据变更 Diff 审计拦截器配置
     */
    @NestedConfigurationProperty
    private AuditChangeProperties auditChange = new AuditChangeProperties();

    /**
     * SQL 日志打印与耗时诊断拦截器配置
     */
    @NestedConfigurationProperty
    private SqlLogProperties sqlLog = new SqlLogProperties();

    /**
     * 逻辑删除穿透与误删恢复配置
     */
    @NestedConfigurationProperty
    private LogicDeleteProperties logicDelete = new LogicDeleteProperties();

    /**
     * 可选低基数 Micrometer 指标度量配置
     */
    @NestedConfigurationProperty
    private MetricsProperties metrics = new MetricsProperties();

    @Override
    public boolean supports(Class<?> clazz) {
        return MybatisPlusProperties.class.isAssignableFrom(clazz);
    }

    @Override
    public void validate(Object target, Errors errors) {
        MybatisPlusProperties props = (MybatisPlusProperties) target;
        // 1. 审计填充校验
        if (props.audit != null && (props.audit.getDefaultOperator() == null || props.audit.getDefaultOperator().isBlank())) {
            errors.rejectValue("audit.defaultOperator", "blank.invalid",
                    "审计默认兜底操作人 defaultOperator 不能为空白字符串");
        }
        // 2. 分页校验
        if (props.pagination != null && props.pagination.getMaxLimit() != null && props.pagination.getMaxLimit() < 1L) {
            errors.rejectValue("pagination.maxLimit", "min.invalid",
                    "分页单页最大条数 maxLimit 必须大于等于 1，当前值: " + props.pagination.getMaxLimit());
        }
        // 3. 批量操作校验
        if (props.batch != null) {
            if (props.batch.getDefaultSize() < 1) {
                errors.rejectValue("batch.defaultSize", "min.invalid",
                        "批量操作默认切片大小 defaultSize 必须大于等于 1，当前值: " + props.batch.getDefaultSize());
            }
            if (props.batch.getMaxParameters() < 100) {
                errors.rejectValue("batch.maxParameters", "min.invalid",
                        "批量更新单条 SQL 参数上限 maxParameters 必须大于等于 100，当前值: " + props.batch.getMaxParameters());
            }
        }
        // 4. 乐观锁校验
        if (props.optimisticLocker != null) {
            int maxAttempts = props.optimisticLocker.getDefaultMaxAttempts();
            if (maxAttempts < 1 || maxAttempts > 100) {
                errors.rejectValue("optimisticLocker.defaultMaxAttempts", "range.invalid",
                        "乐观锁默认最大重试次数 defaultMaxAttempts 必须在 [1, 100] 范围内，当前值: " + maxAttempts);
            }
            Duration delay = props.optimisticLocker.getDefaultInitialDelay();
            if (delay == null || delay.isNegative()) {
                errors.rejectValue("optimisticLocker.defaultInitialDelay", "negative.invalid",
                        "乐观锁默认初始退避时长 defaultInitialDelay 不能为空且不能为负数");
            }
        }
        // 5. 流式游标校验
        if (props.streaming != null) {
            int fetchSize = props.streaming.getFetchSize();
            if (fetchSize == 0 || (fetchSize < 0 && fetchSize != Integer.MIN_VALUE)) {
                errors.rejectValue("streaming.fetchSize", "invalid.fetchSize",
                        "流式游标 fetchSize 必须大于 0 或为 Integer.MIN_VALUE，当前值: " + fetchSize);
            }
            Duration timeout = props.streaming.getTransactionTimeout();
            if (timeout == null || timeout.isNegative()) {
                errors.rejectValue("streaming.transactionTimeout", "negative.invalid",
                        "流式游标只读事务超时时间 transactionTimeout 不能为空且不能为负数");
            }
            if (props.streaming.getMaxBatchSize() < 1) {
                errors.rejectValue("streaming.maxBatchSize", "min.invalid",
                        "流式游标单批次最大缓冲数 maxBatchSize 必须大于等于 1，当前值: " + props.streaming.getMaxBatchSize());
            }
        }
        // 6. 雪花发号器校验（workerId 与 datacenterId 须成对配置且均在 [0, 31] 内）
        if (props.snowflake != null) {
            Long workerId = props.snowflake.getWorkerId();
            Long datacenterId = props.snowflake.getDatacenterId();
            if (workerId != null && (workerId < 0L || workerId > 31L)) {
                errors.rejectValue("snowflake.workerId", "range.invalid",
                        "Snowflake workerId 必须在 [0, 31] 范围内，当前值: " + workerId);
            }
            if (datacenterId != null && (datacenterId < 0L || datacenterId > 31L)) {
                errors.rejectValue("snowflake.datacenterId", "range.invalid",
                        "Snowflake datacenterId 必须在 [0, 31] 范围内，当前值: " + datacenterId);
            }
            if ((workerId == null) != (datacenterId == null)) {
                errors.rejectValue("snowflake.workerId", "pair.invalid",
                        "Snowflake workerId 与 datacenterId 必须同时显式配置或同时留空自动探测");
            }
        }
        // 7. 透明加密配置校验
        if (props.crypto != null) {
            String activeKeyId = props.crypto.getActiveKeyId();
            if (activeKeyId == null || !SAFE_KEY_ID.matcher(activeKeyId.trim()).matches()) {
                errors.rejectValue("crypto.activeKeyId", "invalid.keyId",
                        "加密主密钥标识 activeKeyId 仅允许字母、数字、下划线或连字符（1~32 字符），当前值: " + activeKeyId);
            }
            Map<String, String> keys = props.crypto.getKeys();
            if (keys != null && !keys.isEmpty()) {
                for (Map.Entry<String, String> entry : keys.entrySet()) {
                    String keyId = entry.getKey();
                    if (keyId == null || !SAFE_KEY_ID.matcher(keyId.trim()).matches()) {
                        errors.rejectValue("crypto.keys", "invalid.keyId",
                                "加密密钥环 keyId 非法（仅允许字母、数字、下划线或连字符，1~32 字符）: " + keyId);
                    }
                    if (entry.getValue() == null || entry.getValue().isBlank()) {
                        errors.rejectValue("crypto.keys", "blank.secret",
                                "加密密钥环中 keyId=[" + keyId + "] 对应的密钥值不能为空白");
                    }
                }
                boolean hasLegacySecret = props.crypto.getSecretKey() != null && !props.crypto.getSecretKey().isBlank();
                if (!hasLegacySecret && activeKeyId != null && !keys.containsKey(activeKeyId.trim())) {
                    errors.rejectValue("crypto.activeKeyId", "missing.activeKey",
                            "加密密钥环 keys 未包含当前激活的 activeKeyId=[" + activeKeyId + "]");
                }
            }
        }
        // 8. 多租户配置校验
        if (props.tenant != null) {
            String column = props.tenant.getColumn();
            if (column == null || !SAFE_SQL_IDENTIFIER.matcher(column.trim()).matches()) {
                errors.rejectValue("tenant.column", "invalid.identifier",
                        "多租户字段列名 tenant.column 必须为合法 SQL 标识符，当前值: " + column);
            }
        }
        // 9. 慢 SQL 配置校验（允许 0ms 用于全量 SQL 耗时诊断捕获，仅阻断 null 或负数）
        if (props.slowSql != null) {
            Duration threshold = props.slowSql.getThreshold();
            if (threshold == null || threshold.isNegative()) {
                errors.rejectValue("slowSql.threshold", "negative.invalid",
                        "慢 SQL 判定阈值 slowSql.threshold 不能为空且不能为负数，当前值: " + threshold);
            }
            Duration cooldown = props.slowSql.getCooldown();
            if (cooldown == null || cooldown.isNegative()) {
                errors.rejectValue("slowSql.cooldown", "negative.invalid",
                        "慢 SQL 告警防风暴冷却窗口 slowSql.cooldown 不能为空且不能为负数");
            }
            if (props.slowSql.getMaxSqlLength() < 0) {
                errors.rejectValue("slowSql.maxSqlLength", "min.invalid",
                        "慢 SQL 最大输出长度 slowSql.maxSqlLength 不能为负数，当前值: " + props.slowSql.getMaxSqlLength());
            }
        }
        // 10. 逻辑删除穿透配置校验
        if (props.logicDelete != null && props.logicDelete.isEnabled()) {
            List<String> cols = props.logicDelete.getColumns();
            if (cols == null || cols.isEmpty()) {
                errors.rejectValue("logicDelete.columns", "empty.invalid",
                        "启用逻辑删除穿透插件时 logicDelete.columns 不能为空");
            } else {
                for (int i = 0; i < cols.size(); i++) {
                    String col = cols.get(i);
                    if (col == null || !SAFE_SQL_IDENTIFIER.matcher(col.trim()).matches()) {
                        errors.rejectValue("logicDelete.columns[" + i + "]", "invalid.identifier",
                                "逻辑删除标识列名必须为合法 SQL 标识符，当前值: " + col);
                    }
                }
            }
        }
        // 11. 委派子属性对象校验
        if (props.auditChange != null) {
            props.auditChange.validate("auditChange", errors);
        }
        if (props.dynamicQuery != null) {
            props.dynamicQuery.validate("dynamicQuery", errors);
        }
        if (props.dynamicSql != null) {
            props.dynamicSql.validate("dynamicSql", errors);
        }
        if (props.sqlLog != null) {
            props.sqlLog.validate("sqlLog", errors);
        }
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public SlowSqlProperties getSlowSql() {
        return slowSql;
    }

    public void setSlowSql(SlowSqlProperties slowSql) {
        this.slowSql = slowSql != null ? slowSql : new SlowSqlProperties();
    }

    public AuditProperties getAudit() {
        return audit;
    }

    public void setAudit(AuditProperties audit) {
        this.audit = audit != null ? audit : new AuditProperties();
    }

    public PaginationProperties getPagination() {
        return pagination;
    }

    public void setPagination(PaginationProperties pagination) {
        this.pagination = pagination != null ? pagination : new PaginationProperties();
    }

    public BlockAttackProperties getBlockAttack() {
        return blockAttack;
    }

    public void setBlockAttack(BlockAttackProperties blockAttack) {
        this.blockAttack = blockAttack != null ? blockAttack : new BlockAttackProperties();
    }

    public OptimisticLockerProperties getOptimisticLocker() {
        return optimisticLocker;
    }

    public void setOptimisticLocker(OptimisticLockerProperties optimisticLocker) {
        this.optimisticLocker = optimisticLocker != null ? optimisticLocker : new OptimisticLockerProperties();
    }

    public PessimisticLockProperties getPessimisticLock() {
        return pessimisticLock;
    }

    public void setPessimisticLock(PessimisticLockProperties pessimisticLock) {
        this.pessimisticLock = pessimisticLock != null ? pessimisticLock : new PessimisticLockProperties();
    }

    public StreamingProperties getStreaming() {
        return streaming;
    }

    public void setStreaming(StreamingProperties streaming) {
        this.streaming = streaming != null ? streaming : new StreamingProperties();
    }

    public SnowflakeProperties getSnowflake() {
        return snowflake;
    }

    public void setSnowflake(SnowflakeProperties snowflake) {
        this.snowflake = snowflake != null ? snowflake : new SnowflakeProperties();
    }

    public CryptoProperties getCrypto() {
        return crypto;
    }

    public void setCrypto(CryptoProperties crypto) {
        this.crypto = crypto != null ? crypto : new CryptoProperties();
    }

    public DynamicSqlProperties getDynamicSql() {
        return dynamicSql;
    }

    public void setDynamicSql(DynamicSqlProperties dynamicSql) {
        this.dynamicSql = dynamicSql != null ? dynamicSql : new DynamicSqlProperties();
    }

    public TenantProperties getTenant() {
        return tenant;
    }

    public void setTenant(TenantProperties tenant) {
        this.tenant = tenant != null ? tenant : new TenantProperties();
    }

    public DataPermissionProperties getDataPermission() {
        return dataPermission;
    }

    public void setDataPermission(DataPermissionProperties dataPermission) {
        this.dataPermission = dataPermission != null ? dataPermission : new DataPermissionProperties();
    }

    public BatchProperties getBatch() {
        return batch;
    }

    public void setBatch(BatchProperties batch) {
        this.batch = batch != null ? batch : new BatchProperties();
    }

    public GuardProperties getGuard() {
        return guard;
    }

    public void setGuard(GuardProperties guard) {
        this.guard = guard != null ? guard : new GuardProperties();
    }

    public DynamicQueryProperties getDynamicQuery() {
        return dynamicQuery;
    }

    public void setDynamicQuery(DynamicQueryProperties dynamicQuery) {
        this.dynamicQuery = dynamicQuery != null ? dynamicQuery : new DynamicQueryProperties();
    }

    public AuditChangeProperties getAuditChange() {
        return auditChange;
    }

    public void setAuditChange(AuditChangeProperties auditChange) {
        this.auditChange = auditChange != null ? auditChange : new AuditChangeProperties();
    }

    public SqlLogProperties getSqlLog() {
        return sqlLog;
    }

    public void setSqlLog(SqlLogProperties sqlLog) {
        this.sqlLog = sqlLog != null ? sqlLog : new SqlLogProperties();
    }

    public LogicDeleteProperties getLogicDelete() {
        return logicDelete;
    }

    public void setLogicDelete(LogicDeleteProperties logicDelete) {
        this.logicDelete = logicDelete != null ? logicDelete : new LogicDeleteProperties();
    }

    public MetricsProperties getMetrics() {
        return metrics;
    }

    public void setMetrics(MetricsProperties metrics) {
        this.metrics = metrics != null ? metrics : new MetricsProperties();
    }

    /**
     * 审计填充属性配置
     */
    public static class AuditProperties {
        /**
         * 是否启用自动审计填充，默认 true
         */
        private boolean enabled = true;

        /**
         * 匿名或无上下文操作人默认兜底标识，默认 SYSTEM
         */
        private String defaultOperator = "SYSTEM";

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getDefaultOperator() {
            return defaultOperator;
        }

        public void setDefaultOperator(String defaultOperator) {
            this.defaultOperator = defaultOperator;
        }
    }

    /**
     * 分页拦截器属性配置
     */
    public static class PaginationProperties {
        /**
         * 是否启用分页拦截器，默认 true
         */
        private boolean enabled = true;

        /**
         * 单页最大数量限制，默认 500
         */
        private Long maxLimit = 500L;

        /**
         * 溢出总页数后是否进行处理，默认 false (继续请求)
         */
        private boolean overflow = false;

        /**
         * 数据库方言类型，默认自动探测
         */
        private DbType dbType;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public Long getMaxLimit() {
            return maxLimit;
        }

        public void setMaxLimit(Long maxLimit) {
            this.maxLimit = maxLimit;
        }

        public boolean isOverflow() {
            return overflow;
        }

        public void setOverflow(boolean overflow) {
            this.overflow = overflow;
        }

        public DbType getDbType() {
            return dbType;
        }

        public void setDbType(DbType dbType) {
            this.dbType = dbType;
        }
    }

    /**
     * 防全表更新删除拦截器属性配置
     */
    public static class BlockAttackProperties {
        /**
         * 是否启用防全表更新删除拦截器，默认 true
         */
        private boolean enabled = true;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }
    }

    /**
     * 乐观锁拦截器与并发自旋重试属性配置
     */
    public static class OptimisticLockerProperties {
        /**
         * 是否启用乐观锁拦截器，默认 true
         */
        private boolean enabled = true;

        /**
         * 检测到外层存在活跃 Spring 事务时调用乐观锁重试是否直接快速失败阻断（默认 false 仅输出明确 WARN 告警）
         */
        private boolean failOnActiveTransaction = false;

        /**
         * 默认最大重试尝试次数（范围 [1, 100]，默认 3）
         */
        private int defaultMaxAttempts = 3;

        /**
         * 默认初始退避等待时长（默认 50ms）
         */
        private Duration defaultInitialDelay = Duration.ofMillis(50);

        /**
         * 是否开启随机退避抖动防高并发惊群（默认 true）
         */
        private boolean jitter = true;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public boolean isFailOnActiveTransaction() {
            return failOnActiveTransaction;
        }

        public void setFailOnActiveTransaction(boolean failOnActiveTransaction) {
            this.failOnActiveTransaction = failOnActiveTransaction;
        }

        public int getDefaultMaxAttempts() {
            return defaultMaxAttempts;
        }

        public void setDefaultMaxAttempts(int defaultMaxAttempts) {
            this.defaultMaxAttempts = defaultMaxAttempts;
        }

        public Duration getDefaultInitialDelay() {
            return defaultInitialDelay;
        }

        public void setDefaultInitialDelay(Duration defaultInitialDelay) {
            this.defaultInitialDelay = defaultInitialDelay;
        }

        public boolean isJitter() {
            return jitter;
        }

        public void setJitter(boolean jitter) {
            this.jitter = jitter;
        }
    }

    /**
     * 悲观行锁治理属性配置
     */
    public static class PessimisticLockProperties {
        /**
         * 是否强制要求悲观锁门面（{@code *ForUpdate}）在活跃事务内执行（默认 false 仅输出 WARN 告警，生产推荐设为 true）
         */
        private boolean requireTransaction = false;

        public boolean isRequireTransaction() {
            return requireTransaction;
        }

        public void setRequireTransaction(boolean requireTransaction) {
            this.requireTransaction = requireTransaction;
        }
    }

    /**
     * 受管游标流式查询属性配置
     */
    public static class StreamingProperties {
        /**
         * JDBC 游标单次拉取批次大小（默认 1000；可显式设为 {@link Integer#MIN_VALUE} 强制 MySQL 客户端真流式）
         */
        private int fetchSize = 1000;

        /**
         * MySQL 流式驱动模式（默认 AUTO：未开启 {@code useCursorFetch=true} 时自动切 {@link Integer#MIN_VALUE} 真流式防 OOM）
         */
        private MysqlStreamingMode mysqlStreamingMode = MysqlStreamingMode.AUTO;

        /**
         * 受管只读流式事务默认超时时间（默认 10 分钟，防大表导出无界悬挂连接池；{@code 0s} 表示使用驱动默认）
         */
        private Duration transactionTimeout = Duration.ofMinutes(10);

        /**
         * 分批消费 {@code forEachBatch} 允许的单批最大缓冲条数上限（默认 10000，防超大 batchSize 诱发 OOM）
         */
        private int maxBatchSize = 10000;

        public int getFetchSize() {
            return fetchSize;
        }

        public void setFetchSize(int fetchSize) {
            this.fetchSize = fetchSize;
        }

        public MysqlStreamingMode getMysqlStreamingMode() {
            return mysqlStreamingMode;
        }

        public void setMysqlStreamingMode(MysqlStreamingMode mysqlStreamingMode) {
            this.mysqlStreamingMode = mysqlStreamingMode != null ? mysqlStreamingMode : MysqlStreamingMode.AUTO;
        }

        public Duration getTransactionTimeout() {
            return transactionTimeout;
        }

        public void setTransactionTimeout(Duration transactionTimeout) {
            this.transactionTimeout = transactionTimeout;
        }

        public int getMaxBatchSize() {
            return maxBatchSize;
        }

        public void setMaxBatchSize(int maxBatchSize) {
            this.maxBatchSize = maxBatchSize;
        }
    }

    /**
     * 雪花发号器属性配置
     */
    public static class SnowflakeProperties {
        /**
         * 是否启用雪花算法发号器注册，默认 true
         */
        private boolean enabled = true;

        /**
         * 工作机器节点 ID (0~31)，须与 datacenterId 成对配置
         */
        private Long workerId;

        /**
         * 数据中心节点 ID (0~31)，须与 workerId 成对配置
         */
        private Long datacenterId;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public Long getWorkerId() {
            return workerId;
        }

        public void setWorkerId(Long workerId) {
            this.workerId = workerId;
        }

        public Long getDatacenterId() {
            return datacenterId;
        }

        public void setDatacenterId(Long datacenterId) {
            this.datacenterId = datacenterId;
        }
    }

    /**
     * 数据持久化透明加解密属性配置
     */
    public static class CryptoProperties {
        /**
         * 单密钥简化配置（支持 {@code base64:} / {@code hex:} / {@code raw:} 前缀、标准 Base64 密钥或自定义口令）
         * 当实体存在加密字段且未配置 {@code secretKey} 与 {@code keys} 时，默认启动期 Fail-Fast 阻断
         */
        private String secretKey;

        /**
         * 当前新写入加密采用的对称算法（默认 {@link CryptoAlgorithm#AES_GCM}，可选国密 {@link CryptoAlgorithm#SM4_GCM}）
         */
        private CryptoAlgorithm algorithm = CryptoAlgorithm.AES_GCM;

        /**
         * 新写入密文的协议版本（默认 {@link CryptoWriteVersion#V2}，可选 {@link CryptoWriteVersion#V1} 供跨版本灰度回滚）
         */
        private CryptoWriteVersion writeVersion = CryptoWriteVersion.V2;

        /**
         * 当前激活的写入主密钥标识（默认 {@code "default"}），用于多密钥环无停机轮换
         */
        private String activeKeyId = "default";

        /**
         * 多版本加密密钥环（key 为 {@code keyId}，value 为对应密钥材料），支持“新密钥加密写入、旧密钥平滑解密”
         */
        private Map<String, String> keys = new LinkedHashMap<>();

        /**
         * 当检测到已加密密文（{@code v1:} / {@code v2:}）解密失败（如密钥错配、密文篡改或截断）时是否快速抛出异常（默认 false）。
         * <ul>
         *     <li>{@code false}（默认）：打印 WARN 日志并降级返回原始值，兼容存量过渡场景；</li>
         *     <li>{@code true}：立即抛出受控异常快速失败，严防未解密密文流入业务明文链路。</li>
         * </ul>
         */
        private boolean failOnDecryptError = false;

        /**
         * 是否允许在未配置密钥时降级使用内置开发态默认密钥（默认 false，严禁生产裸奔；开启后会输出醒目 ERROR 警示横幅）
         */
        private boolean allowInsecureDevKey = false;

        /**
         * 启动期是否扫描已注册实体 {@code TableInfo} 执行加解密配置一致性体检（默认 true）：
         * 阻断“标 {@code @FieldEncrypt} 漏配 TypeHandler”、“配加密 Handler 漏开 {@code autoResultMap=true}”及注解与 Handler 策略冲突
         */
        private boolean validateEntitiesOnStartup = true;

        public String getSecretKey() {
            return secretKey;
        }

        public void setSecretKey(String secretKey) {
            this.secretKey = secretKey;
        }

        public CryptoAlgorithm getAlgorithm() {
            return algorithm;
        }

        public void setAlgorithm(CryptoAlgorithm algorithm) {
            this.algorithm = algorithm != null ? algorithm : CryptoAlgorithm.AES_GCM;
        }

        public CryptoWriteVersion getWriteVersion() {
            return writeVersion;
        }

        public void setWriteVersion(CryptoWriteVersion writeVersion) {
            this.writeVersion = writeVersion != null ? writeVersion : CryptoWriteVersion.V2;
        }

        public String getActiveKeyId() {
            return activeKeyId;
        }

        public void setActiveKeyId(String activeKeyId) {
            this.activeKeyId = activeKeyId;
        }

        public Map<String, String> getKeys() {
            return keys;
        }

        public void setKeys(Map<String, String> keys) {
            this.keys = keys != null ? new LinkedHashMap<>(keys) : new LinkedHashMap<>();
        }

        public boolean isFailOnDecryptError() {
            return failOnDecryptError;
        }

        public void setFailOnDecryptError(boolean failOnDecryptError) {
            this.failOnDecryptError = failOnDecryptError;
        }

        public boolean isAllowInsecureDevKey() {
            return allowInsecureDevKey;
        }

        public void setAllowInsecureDevKey(boolean allowInsecureDevKey) {
            this.allowInsecureDevKey = allowInsecureDevKey;
        }

        public boolean isValidateEntitiesOnStartup() {
            return validateEntitiesOnStartup;
        }

        public void setValidateEntitiesOnStartup(boolean validateEntitiesOnStartup) {
            this.validateEntitiesOnStartup = validateEntitiesOnStartup;
        }
    }

    /**
     * 行级多租户属性配置
     */
    public static class TenantProperties {
        /**
         * 是否启用行级多租户插件，默认 false
         */
        private boolean enabled = false;

        /**
         * 数据库租户字段列名，默认 tenant_id
         */
        private String column = "tenant_id";

        /**
         * 租户标识 SQL 字面量类型策略（默认 {@link TenantIdType#AUTO}：仅无前导零纯 ASCII 数字转长整型，强烈建议生产显式指定 LONG 或 STRING）
         */
        private TenantIdType idType = TenantIdType.AUTO;

        /**
         * 当前线程缺失有效租户上下文（且未忽略租户）时的安全兜底策略（默认 {@link MissingTenantStrategy#DENY_ALL}：读返回空集、写快速失败阻断）
         */
        private MissingTenantStrategy missingTenantStrategy = MissingTenantStrategy.DENY_ALL;

        /**
         * 非忽略租户态下是否阻断 UPDATE SET 子句篡改租户归属列（默认 true，防跨租户数据劫持）
         */
        private boolean blockTenantColumnUpdate = true;

        /**
         * 全局免多租户过滤的静态数据表名清单（支持精确表名、带 schema 表名以及 {@code *} 通配符如 {@code sys_*}）
         */
        private List<String> ignoreTables = new ArrayList<>();

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getColumn() {
            return column;
        }

        public void setColumn(String column) {
            this.column = column;
        }

        public TenantIdType getIdType() {
            return idType;
        }

        public void setIdType(TenantIdType idType) {
            this.idType = idType != null ? idType : TenantIdType.AUTO;
        }

        public MissingTenantStrategy getMissingTenantStrategy() {
            return missingTenantStrategy;
        }

        public void setMissingTenantStrategy(MissingTenantStrategy missingTenantStrategy) {
            this.missingTenantStrategy = missingTenantStrategy != null ? missingTenantStrategy : MissingTenantStrategy.DENY_ALL;
        }

        public boolean isBlockTenantColumnUpdate() {
            return blockTenantColumnUpdate;
        }

        public void setBlockTenantColumnUpdate(boolean blockTenantColumnUpdate) {
            this.blockTenantColumnUpdate = blockTenantColumnUpdate;
        }

        public List<String> getIgnoreTables() {
            return ignoreTables;
        }

        public void setIgnoreTables(List<String> ignoreTables) {
            this.ignoreTables = ignoreTables != null ? new ArrayList<>(ignoreTables) : new ArrayList<>();
        }
    }

    /**
     * 细粒度数据权限属性配置
     */
    public static class DataPermissionProperties {
        /**
         * 是否启用细粒度数据权限拦截器，默认 false
         */
        private boolean enabled = false;

        /**
         * 数据权限 SPI 发生非受控异常时的失败兜底策略（默认 DENY_ALL：注入 1 = 0 安全拒止条件）
         */
        private DataPermissionFailureStrategy failureStrategy = DataPermissionFailureStrategy.DENY_ALL;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public DataPermissionFailureStrategy getFailureStrategy() {
            return failureStrategy;
        }

        public void setFailureStrategy(DataPermissionFailureStrategy failureStrategy) {
            this.failureStrategy = failureStrategy != null ? failureStrategy : DataPermissionFailureStrategy.DENY_ALL;
        }
    }

    /**
     * 原生批量操作属性配置
     */
    public static class BatchProperties {
        /**
         * 原生分批批量插入/更新/Upsert 默认切片批次大小，默认 1000
         */
        private int defaultSize = 1000;

        /**
         * 单条 CASE WHEN 批量更新 SQL 允许的最大 JDBC 绑定参数上限（默认 30000，防击穿 PG 65535 与 SQL Server 2100 上限）
         */
        private int maxParameters = 30000;

        /**
         * MySQL 8.0.20+ 下 Upsert 是否启用行别名语法 {@code AS _ateng_new ON DUPLICATE KEY UPDATE col = _ateng_new.col}
         * 以消除官方 Warning 1287（默认 false 沿用 {@code VALUES(col)} 兼容 MySQL 5.7 / MariaDB / H2）
         */
        private boolean mysqlUpsertUseAlias = false;

        public int getDefaultSize() {
            return defaultSize;
        }

        public void setDefaultSize(int defaultSize) {
            this.defaultSize = defaultSize;
        }

        public int getMaxParameters() {
            return maxParameters;
        }

        public void setMaxParameters(int maxParameters) {
            this.maxParameters = maxParameters;
        }

        public boolean isMysqlUpsertUseAlias() {
            return mysqlUpsertUseAlias;
        }

        public void setMysqlUpsertUseAlias(boolean mysqlUpsertUseAlias) {
            this.mysqlUpsertUseAlias = mysqlUpsertUseAlias;
        }
    }

    /**
     * 慢 SQL 性能审计与告警拦截器属性配置
     */
    public static class SlowSqlProperties {
        /**
         * 是否启用慢 SQL 拦截器，默认 true
         */
        private boolean enabled = true;

        /**
         * 慢 SQL 判定执行耗时阈值，默认 1s
         */
        private Duration threshold = Duration.ofSeconds(1);

        /**
         * 是否对 SQL 进行多行缩进美化，默认 true
         */
        private boolean formatSql = true;

        /**
         * 是否对敏感数据（{@code @FieldEncrypt}、{@code @FieldSensitive} 及密码凭据）进行脱敏掩码，默认 true
         */
        private boolean maskSensitive = true;

        /**
         * 是否启用受管线程池异步派发慢 SQL 告警与事件，默认 false（保持同步向后兼容）
         */
        private boolean asyncEnabled = false;

        /**
         * 同一 {@code statementId} 的慢 SQL 告警防风暴冷却窗口（默认 60s；设为 {@code 0s} 关闭冷却抑制）
         */
        private Duration cooldown = Duration.ofSeconds(60);

        /**
         * 慢 SQL 诊断日志与事件载荷的最大 SQL 字符长度上限（默认 4096 字符；0 表示不限制）
         */
        private int maxSqlLength = 4096;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public Duration getThreshold() {
            return threshold;
        }

        public void setThreshold(Duration threshold) {
            this.threshold = threshold;
        }

        public boolean isFormatSql() {
            return formatSql;
        }

        public void setFormatSql(boolean formatSql) {
            this.formatSql = formatSql;
        }

        public boolean isMaskSensitive() {
            return maskSensitive;
        }

        public void setMaskSensitive(boolean maskSensitive) {
            this.maskSensitive = maskSensitive;
        }

        public boolean isAsyncEnabled() {
            return asyncEnabled;
        }

        public void setAsyncEnabled(boolean asyncEnabled) {
            this.asyncEnabled = asyncEnabled;
        }

        public Duration getCooldown() {
            return cooldown;
        }

        public void setCooldown(Duration cooldown) {
            this.cooldown = cooldown;
        }

        public int getMaxSqlLength() {
            return maxSqlLength;
        }

        public void setMaxSqlLength(int maxSqlLength) {
            this.maxSqlLength = maxSqlLength;
        }
    }

    /**
     * 持久层守卫与诊断探针属性配置
     */
    public static class GuardProperties {
        /**
         * 是否启用多数据源协同诊断探针，默认 true
         */
        private boolean dynamicDatasource = true;

        public boolean isDynamicDatasource() {
            return dynamicDatasource;
        }

        public void setDynamicDatasource(boolean dynamicDatasource) {
            this.dynamicDatasource = dynamicDatasource;
        }
    }

    /**
     * 逻辑删除穿透与恢复拦截器配置
     */
    public static class LogicDeleteProperties {
        /**
         * 是否启用逻辑删除动态穿透与恢复拦截器插件，默认 true
         */
        private boolean enabled = true;

        /**
         * 逻辑删除标识列名集合（默认 deleted, is_deleted, del_flag）
         */
        private List<String> columns = new ArrayList<>(List.of("deleted", "is_deleted", "del_flag"));

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public List<String> getColumns() {
            return columns;
        }

        public void setColumns(List<String> columns) {
            this.columns = columns != null ? new ArrayList<>(columns) : new ArrayList<>();
        }
    }

    /**
     * 可选低基数 Micrometer 指标度量配置
     */
    public static class MetricsProperties {
        /**
         * 是否启用持久层低基数 Micrometer 指标上报（类路径及容器存在 MeterRegistry 时生效，默认 true）
         */
        private boolean enabled = true;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }
    }
}
