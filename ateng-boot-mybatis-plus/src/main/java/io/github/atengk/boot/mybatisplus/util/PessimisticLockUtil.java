package io.github.atengk.boot.mybatisplus.util;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.SharedString;
import io.github.atengk.boot.mybatisplus.enums.LockMode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.lang.reflect.Field;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 悲观并发锁控制工具类
 * <p>
 * 统一收敛 Wrapper 级别悲观行锁语法注入、多数据库方言/语义版本快速失败防御、MySQL 5.7 {@code LOCK IN SHARE MODE} 翻译、
 * 事务上下文活跃性守卫与单行锁 {@code LIMIT 1} 安全拼装，杜绝业务层裸写 SQL 片段或静默锁表风险。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-27
 */
public final class PessimisticLockUtil {

    private static final Logger log = LoggerFactory.getLogger(PessimisticLockUtil.class);

    private static volatile DbType currentDbType;
    private static final ConcurrentHashMap<DbType, String> DATABASE_VERSIONS = new ConcurrentHashMap<>();
    private static volatile boolean mysqlSkipLockedSupported = true;
    private static volatile boolean requireTransaction = false;

    private static final ThreadLocal<DbType> LOCAL_DB_TYPE = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> LOCAL_MYSQL_SKIP_LOCKED_SUPPORTED = new ThreadLocal<>();

    private static final Field LAST_SQL_FIELD;

    /**
     * 语义主/次版本号提取正则（匹配如 "5.7.44", "8.0.36-MariaDB", "10.6.12", "14.9"）
     */
    private static final Pattern SEMVER_PREFIX = Pattern.compile("^(\\d+)(?:\\.(\\d+))?");

    /**
     * 识别尾部已存在的悲观锁子句（忽略大小写与多余空白）
     */
    private static final Pattern TRAILING_LOCK_CLAUSE = Pattern.compile(
            "(?is)(?:\\s+|^)(FOR\\s+UPDATE(?:\\s+(?:NOWAIT|SKIP\\s+LOCKED))?|FOR\\s+SHARE|LOCK\\s+IN\\s+SHARE\\s+MODE)\\s*$"
    );

    /**
     * 识别已存在的单行/分页截断子句，避免重复拼接 LIMIT
     */
    private static final Pattern CONTAINS_LIMIT_CLAUSE = Pattern.compile(
            "(?is)\\b(LIMIT|FETCH\\s+FIRST|ROWNUM)\\b"
    );

    static {
        Field field = null;
        try {
            field = AbstractWrapper.class.getDeclaredField("lastSql");
            field.setAccessible(true);
        } catch (Exception e) {
            log.debug("反射获取 AbstractWrapper.lastSql 字段异常: {}", e.getMessage());
        }
        LAST_SQL_FIELD = field;
    }

    /**
     * 明确不支持末尾 {@code FOR UPDATE} 行级悲观锁语法的方言集合
     * （含无行锁方言与使用表级提示 {@code WITH (UPDLOCK, ROWLOCK)} 的 SQL Server）
     */
    private static final Set<DbType> UNSUPPORTED_LOCK_DIALECTS = EnumSet.of(
            DbType.SQLITE,
            DbType.CLICK_HOUSE,
            DbType.HIVE2,
            DbType.PRESTO,
            DbType.TRINO,
            DbType.DUCKDB,
            DbType.SQL_SERVER,
            DbType.SQL_SERVER2005
    );

    /**
     * 明确不支持 {@code FOR SHARE} 共享读锁语法的方言集合（Oracle / 达梦 / H2 等）
     */
    private static final Set<DbType> UNSUPPORTED_FOR_SHARE_DIALECTS = EnumSet.of(
            DbType.ORACLE,
            DbType.ORACLE_12C,
            DbType.DM,
            DbType.H2,
            DbType.DERBY,
            DbType.HSQL
    );

    /**
     * 原生支持 {@code NOWAIT} / {@code SKIP LOCKED} 的现代数据库白名单（MySQL 单独叠加版本判定）
     */
    private static final Set<DbType> SUPPORTED_SKIP_LOCKED_DIALECTS = EnumSet.of(
            DbType.MYSQL,
            DbType.POSTGRE_SQL,
            DbType.ORACLE,
            DbType.ORACLE_12C,
            DbType.MARIADB,
            DbType.H2,
            DbType.KINGBASE_ES,
            DbType.OPENGAUSS,
            DbType.HIGH_GO,
            DbType.OCEAN_BASE,
            DbType.DM,
            DbType.GAUSS,
            DbType.GAUSS_DB
    );

    private PessimisticLockUtil() {
    }

    /**
     * 设置当前数据库方言类型（全局默认）
     *
     * @param dbType 数据库方言枚举
     */
    public static void setDbType(DbType dbType) {
        currentDbType = dbType;
    }

    /**
     * 按目标数据库方言与真实产品版本号设置版本能力状态
     * <p>
     * 仅在目标方言为 {@link DbType#MYSQL} 时更新 MySQL 8.0+ 版本标志，杜绝 H2（如 {@code 2.2.224}）或 PostgreSQL 版本字符串误污染 MySQL 能力判断。
     * </p>
     *
     * @param dbType  数据库方言类型
     * @param version 数据库产品版本字符串
     */
    public static void setDatabaseVersion(DbType dbType, String version) {
        if (dbType == null) {
            return;
        }
        if (version == null || version.isBlank()) {
            DATABASE_VERSIONS.remove(dbType);
            if (dbType == DbType.MYSQL) {
                mysqlSkipLockedSupported = true;
            }
            return;
        }
        DATABASE_VERSIONS.put(dbType, version.trim());
        if (dbType == DbType.MYSQL) {
            mysqlSkipLockedSupported = isVersionAtLeast(version, 8, 0, true);
        }
    }

    /**
     * 设置当前 MySQL 数据库版本（用于识别 MySQL 5.7 等低版本快速失败与 {@code LOCK IN SHARE MODE} 降级翻译）
     *
     * @param version MySQL 版本字符串（如 "5.7.44" 或 "8.0.32"）
     */
    public static void setMysqlVersion(String version) {
        setDatabaseVersion(DbType.MYSQL, version);
    }

    /**
     * 设置是否强制要求在活跃 Spring 事务内执行悲观锁门面
     *
     * @param requireTransaction true 表示无事务时快速失败抛出 {@link IllegalStateException}；false 表示仅输出 WARN 告警
     */
    public static void setRequireTransaction(boolean requireTransaction) {
        PessimisticLockUtil.requireTransaction = requireTransaction;
    }

    /**
     * 获取当前是否强制要求在活跃事务内执行悲观锁门面
     *
     * @return true 表示强制事务守卫
     */
    public static boolean isRequireTransaction() {
        return requireTransaction;
    }

    /**
     * 校验悲观锁调用是否位于活跃 Spring 事务上下文内
     * <p>
     * 在自动提交（auto-commit）模式下，行锁会在 SELECT 语句返回瞬间立即释放，失去并发串行保护意义。
     * 当 {@code requireTransaction=true} 时直接 Fail-Fast 阻断；默认仅输出清晰 WARN 提示。
     * </p>
     *
     * @param operation 触发调用的门面方法名
     */
    public static void validateTransactionContext(String operation) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            String message = "在非事务上下文中调用悲观锁门面 [" + operation
                    + "]：自动提交模式下行级锁会在 SELECT 结束瞬间立即释放，无法保障并发临界区互斥，请在外层显式标注 @Transactional";
            if (requireTransaction) {
                throw new IllegalStateException(message);
            }
            log.warn(message);
        }
    }

    /**
     * 设置当前线程独立的数据库方言上下文（多数据源动态切源时防并发覆盖）
     *
     * @param dbType 数据库方言枚举
     */
    public static void setLocalDbType(DbType dbType) {
        LOCAL_DB_TYPE.set(dbType);
    }

    /**
     * 设置当前线程独立的 MySQL SKIP_LOCKED 支持状态
     *
     * @param supported 是否支持
     */
    public static void setLocalMysqlSkipLockedSupported(boolean supported) {
        LOCAL_MYSQL_SKIP_LOCKED_SUPPORTED.set(supported);
    }

    /**
     * 获取当前生效的数据库方言类型（优先线程独立上下文，保底全局默认）
     *
     * @return 数据库方言枚举，未显式探测或配置时返回 null
     */
    public static DbType getDbType() {
        DbType local = LOCAL_DB_TYPE.get();
        return local != null ? local : currentDbType;
    }

    /**
     * 重置数据库方言类型、版本与事务守卫状态（主要用于容器销毁与单测现场清理）
     */
    public static void resetDbType() {
        currentDbType = null;
        DATABASE_VERSIONS.clear();
        mysqlSkipLockedSupported = true;
        requireTransaction = false;
        LOCAL_DB_TYPE.remove();
        LOCAL_MYSQL_SKIP_LOCKED_SUPPORTED.remove();
    }

    /**
     * 仅清理当前线程独立的数据库方言与版本上下文（不影响全局默认配置）
     */
    public static void clearLocal() {
        LOCAL_DB_TYPE.remove();
        LOCAL_MYSQL_SKIP_LOCKED_SUPPORTED.remove();
    }

    /**
     * 在指定数据库方言的受控闭包中执行逻辑，并在退出时自动恢复先前的线程独立方言与版本上下文
     *
     * @param dbType   目标数据库方言
     * @param runnable 执行任务
     */
    public static void runWithDbType(DbType dbType, Runnable runnable) {
        Objects.requireNonNull(dbType, "dbType 不能为 null");
        Objects.requireNonNull(runnable, "runnable 不能为 null");
        DbType previousDb = LOCAL_DB_TYPE.get();
        Boolean previousMysqlSkip = LOCAL_MYSQL_SKIP_LOCKED_SUPPORTED.get();
        try {
            setLocalDbType(dbType);
            runnable.run();
        } finally {
            restoreLocalState(previousDb, previousMysqlSkip);
        }
    }

    /**
     * 在指定数据库方言的受控闭包中执行逻辑并获取返回值，并在退出时自动恢复先前的线程独立方言与版本上下文
     *
     * @param dbType   目标数据库方言
     * @param supplier 具有返回值的计算任务
     * @param <R>      返回值泛型
     * @return 任务执行结果
     */
    public static <R> R callWithDbType(DbType dbType, Supplier<R> supplier) {
        Objects.requireNonNull(dbType, "dbType 不能为 null");
        Objects.requireNonNull(supplier, "supplier 不能为 null");
        DbType previousDb = LOCAL_DB_TYPE.get();
        Boolean previousMysqlSkip = LOCAL_MYSQL_SKIP_LOCKED_SUPPORTED.get();
        try {
            setLocalDbType(dbType);
            return supplier.get();
        } finally {
            restoreLocalState(previousDb, previousMysqlSkip);
        }
    }

    private static void restoreLocalState(DbType previousDb, Boolean previousMysqlSkip) {
        if (previousDb != null) {
            LOCAL_DB_TYPE.set(previousDb);
        } else {
            LOCAL_DB_TYPE.remove();
        }
        if (previousMysqlSkip != null) {
            LOCAL_MYSQL_SKIP_LOCKED_SUPPORTED.set(previousMysqlSkip);
        } else {
            LOCAL_MYSQL_SKIP_LOCKED_SUPPORTED.remove();
        }
    }

    /**
     * 向条件封装器安全注入默认悲观排他锁语法（FOR UPDATE）
     *
     * @param wrapper 条件构造器实例（不能为 null）
     * @param <W>     Wrapper 泛型
     * @return 注入悲观锁后的原条件构造器
     */
    public static <W extends AbstractWrapper<?, ?, ?>> W forUpdate(W wrapper) {
        return apply(wrapper, LockMode.FOR_UPDATE);
    }

    /**
     * 向条件封装器安全注入指定模式的悲观锁语法
     *
     * @param wrapper  条件构造器实例（不能为 null）
     * @param lockMode 悲观锁控制模式（不能为 null）
     * @param <W>      Wrapper 泛型
     * @return 注入悲观锁后的原条件构造器
     */
    public static <W extends AbstractWrapper<?, ?, ?>> W forUpdate(W wrapper, LockMode lockMode) {
        return apply(wrapper, lockMode);
    }

    /**
     * 向条件封装器注入指定模式的悲观锁控制语法，并在方言/版本不匹配时实施 Fail-Fast 快速失败阻断
     * 智能识别并保留既有 lastSql（如 LIMIT 子句），忽略大小写处理幂等与冲突锁子句替换
     *
     * @param wrapper  条件构造器实例（不能为 null）
     * @param lockMode 悲观锁控制模式（不能为 null）
     * @param <W>      Wrapper 泛型
     * @return 注入悲观锁后的原条件构造器
     * @throws UnsupportedOperationException 当底层数据库方言或版本不支持目标悲观锁语义时抛出
     */
    public static <W extends AbstractWrapper<?, ?, ?>> W apply(W wrapper, LockMode lockMode) {
        Objects.requireNonNull(wrapper, "wrapper 不能为 null");
        Objects.requireNonNull(lockMode, "lockMode 不能为 null");
        validateDialect(lockMode);

        String suffix = resolveSqlSuffix(lockMode);
        String existingLastSql = getExistingLastSql(wrapper);

        if (existingLastSql != null && !existingLastSql.isBlank()) {
            String trimmed = existingLastSql.trim();
            Matcher existingLockMatcher = TRAILING_LOCK_CLAUSE.matcher(trimmed);
            if (existingLockMatcher.find()) {
                String existingClause = existingLockMatcher.group(1).replaceAll("\\s+", " ").trim();
                if (existingClause.equalsIgnoreCase(suffix)) {
                    // 忽略大小写已存在完全一致的锁子句，幂等返回
                    return wrapper;
                }
                // 替换末尾既有冲突锁子句，防止拼出 "FOR UPDATE FOR UPDATE NOWAIT" 非法语法
                String prefixWithoutLock = trimmed.substring(0, existingLockMatcher.start()).trim();
                wrapper.last(prefixWithoutLock.isEmpty() ? suffix : prefixWithoutLock + " " + suffix);
                return wrapper;
            }
            wrapper.last(trimmed + " " + suffix);
        } else {
            wrapper.last(suffix);
        }

        return wrapper;
    }

    /**
     * 获取当前 Wrapper 的原始 {@code lastSql} 字符串（供服务层在调用结束后无侵入还原调用方 Wrapper 状态）
     *
     * @param wrapper 条件构造器实例
     * @return 原 {@code lastSql} 字符串，无设置或不可读取时返回 null
     */
    public static String getExistingLastSql(AbstractWrapper<?, ?, ?> wrapper) {
        if (wrapper == null || LAST_SQL_FIELD == null) {
            return null;
        }
        try {
            SharedString sharedString = (SharedString) LAST_SQL_FIELD.get(wrapper);
            return sharedString != null ? sharedString.getStringValue() : null;
        } catch (Exception e) {
            log.debug("获取 Wrapper.lastSql 失败: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 恢复 Wrapper 的 {@code lastSql} 至调用前原始值（防止 Service 悲观锁门面污染调用方复用的 Wrapper）
     *
     * @param wrapper         条件构造器实例
     * @param originalLastSql 调用前捕获的原始 {@code lastSql} 值
     */
    public static void restoreLastSql(AbstractWrapper<?, ?, ?> wrapper, String originalLastSql) {
        if (wrapper == null || LAST_SQL_FIELD == null) {
            return;
        }
        try {
            SharedString sharedString = (SharedString) LAST_SQL_FIELD.get(wrapper);
            if (sharedString != null) {
                sharedString.setStringValue(originalLastSql);
            }
        } catch (Exception e) {
            log.debug("还原 Wrapper.lastSql 失败: {}", e.getMessage());
        }
    }

    /**
     * 为单条悲观锁检索（{@code getOneForUpdate} 非抛异常模式）前置追加单行限制子句，避免锁住全量匹配行。
     * 若调用方已手工指定 {@code LIMIT} / {@code FETCH FIRST} 或方言为 Oracle（不支持尾部 LIMIT 1）则保持原样。
     *
     * @param wrapper 条件构造器实例
     */
    public static void applySingleRowLimitIfAbsent(AbstractWrapper<?, ?, ?> wrapper) {
        if (wrapper == null) {
            return;
        }
        String existing = getExistingLastSql(wrapper);
        if (existing != null && CONTAINS_LIMIT_CLAUSE.matcher(existing).find()) {
            return;
        }
        DbType dbType = getDbType();
        if (dbType == DbType.ORACLE || dbType == DbType.ORACLE_12C) {
            return;
        }
        String limitClause = "LIMIT 1";
        if (existing != null && !existing.isBlank()) {
            Matcher lockMatcher = TRAILING_LOCK_CLAUSE.matcher(existing.trim());
            if (lockMatcher.find()) {
                String beforeLock = existing.trim().substring(0, lockMatcher.start()).trim();
                String lockPart = existing.trim().substring(lockMatcher.start()).trim();
                String combined = beforeLock.isEmpty()
                        ? limitClause + " " + lockPart
                        : beforeLock + " " + limitClause + " " + lockPart;
                wrapper.last(combined);
                return;
            }
            wrapper.last(existing.trim() + " " + limitClause);
        } else {
            wrapper.last(limitClause);
        }
    }

    /**
     * 解析当前方言下目标锁模式的真实 SQL 后缀
     * （MySQL 5.7 等低于 8.0 版本将 {@link LockMode#FOR_SHARE} 自动降级翻译为 {@code LOCK IN SHARE MODE}）
     */
    private static String resolveSqlSuffix(LockMode lockMode) {
        if (lockMode == LockMode.FOR_SHARE && getDbType() == DbType.MYSQL && !isEffectiveMysql8Plus()) {
            return "LOCK IN SHARE MODE";
        }
        return lockMode.getSqlSuffix();
    }

    /**
     * 校验当前数据库方言与语义版本对指定悲观锁语法的支持度
     *
     * @param lockMode 悲观锁控制模式
     */
    private static void validateDialect(LockMode lockMode) {
        DbType dbType = getDbType();
        if (dbType == null) {
            return;
        }
        if (UNSUPPORTED_LOCK_DIALECTS.contains(dbType)) {
            throw new UnsupportedOperationException("当前数据库方言 [" + dbType + "] 不支持悲观行级锁特性");
        }
        if (lockMode == LockMode.FOR_SHARE && UNSUPPORTED_FOR_SHARE_DIALECTS.contains(dbType)) {
            throw new UnsupportedOperationException("当前数据库方言 [" + dbType + "] 不支持 FOR_SHARE 共享读锁语法");
        }
        if (lockMode == LockMode.SKIP_LOCKED || lockMode == LockMode.NOWAIT) {
            if (!SUPPORTED_SKIP_LOCKED_DIALECTS.contains(dbType)) {
                throw new UnsupportedOperationException("当前数据库方言 [" + dbType + "] 不支持 " + lockMode.name() + " 悲观排队锁特性");
            }
            if (dbType == DbType.MYSQL && !isEffectiveMysql8Plus()) {
                String mysqlVer = DATABASE_VERSIONS.get(DbType.MYSQL);
                String verDesc = mysqlVer != null ? mysqlVer : "5.7 及以下";
                throw new UnsupportedOperationException(
                        "当前 MySQL 版本 [" + verDesc + "] 不支持 " + lockMode.name() + " 悲观排队锁特性，最低需 MySQL 8.0+");
            }
            String mariaVer = DATABASE_VERSIONS.get(DbType.MARIADB);
            if (dbType == DbType.MARIADB && mariaVer != null
                    && !isVersionAtLeast(mariaVer, 10, 6, true)) {
                throw new UnsupportedOperationException(
                        "当前 MariaDB 版本 [" + mariaVer + "] 不支持 " + lockMode.name() + " 悲观排队锁特性，最低需 MariaDB 10.6+");
            }
            String pgVer = DATABASE_VERSIONS.get(DbType.POSTGRE_SQL);
            if (dbType == DbType.POSTGRE_SQL && pgVer != null
                    && !isVersionAtLeast(pgVer, 9, 5, true)) {
                throw new UnsupportedOperationException(
                        "当前 PostgreSQL 版本 [" + pgVer + "] 不支持 " + lockMode.name() + " 悲观排队锁特性，最低需 PostgreSQL 9.5+");
            }
        }
    }

    private static boolean isEffectiveMysql8Plus() {
        Boolean localSupported = LOCAL_MYSQL_SKIP_LOCKED_SUPPORTED.get();
        return localSupported != null ? localSupported : mysqlSkipLockedSupported;
    }

    /**
     * 解析语义版本号并判断是否达到 {@code minMajor.minMinor}
     */
    private static boolean isVersionAtLeast(String version, int minMajor, int minMinor, boolean defaultIfUnparseable) {
        if (version == null || version.isBlank()) {
            return defaultIfUnparseable;
        }
        Matcher m = SEMVER_PREFIX.matcher(version.trim());
        if (!m.find()) {
            return defaultIfUnparseable;
        }
        try {
            int major = Integer.parseInt(m.group(1));
            int minor = m.group(2) != null ? Integer.parseInt(m.group(2)) : 0;
            return major > minMajor || (major == minMajor && minor >= minMinor);
        } catch (NumberFormatException ex) {
            return defaultIfUnparseable;
        }
    }
}
