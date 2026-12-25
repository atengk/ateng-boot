package io.github.atengk.boot.mybatisplus.tenant;

import com.baomidou.mybatisplus.extension.plugins.handler.TenantLineHandler;
import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.spi.TenantIgnoreTableProvider;
import io.github.atengk.boot.mybatisplus.enums.MissingTenantStrategy;
import io.github.atengk.boot.mybatisplus.enums.TenantIdType;
import io.github.atengk.boot.mybatisplus.properties.MybatisPlusProperties;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.NullValue;
import net.sf.jsqlparser.expression.StringValue;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 默认行级多租户处理器实现
 * <p>
 * 负责从 {@link TenantContextHolder} 提取并规范化当前租户标识，按 {@link TenantIdType}（AUTO 防前导零吞噬 / LONG 强校验 / STRING）
 * 构建安全 JSqlParser 字面量表达式，并融合静态配置与跨模块 {@link TenantIgnoreTableProvider} 维护精确表名与 {@code *} 通配忽略白名单
 * （自动剥离反引号、双引号、SQL Server 方括号与可选 {@code schema.} 前缀）。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-16
 */
public class DefaultTenantLineHandler implements TenantLineHandler {

    private static final Logger log = LoggerFactory.getLogger(DefaultTenantLineHandler.class);

    private final String tenantColumn;
    private final TenantIdType idType;
    private final MissingTenantStrategy missingTenantStrategy;
    private final boolean blockTenantColumnUpdate;
    private final Set<String> allIgnoreEntries;
    private final Set<String> exactIgnoreTables;
    private final List<Pattern> wildcardIgnorePatterns;

    public DefaultTenantLineHandler(MybatisPlusProperties.TenantProperties properties) {
        this(properties, Collections.emptyList());
    }

    /**
     * 构造融合静态忽略表（含 {@code *} 通配符）与跨模块 SPI 忽略表的默认行级多租户处理器
     *
     * @param properties           行级多租户配置属性（可为 null）
     * @param ignoreTableProviders 免租户过滤表白名单贡献 SPI 集合（可为 null）
     */
    public DefaultTenantLineHandler(MybatisPlusProperties.TenantProperties properties,
                                    Collection<TenantIgnoreTableProvider> ignoreTableProviders) {
        this.tenantColumn = (properties != null && properties.getColumn() != null && !properties.getColumn().isBlank())
                ? properties.getColumn().trim()
                : "tenant_id";
        this.idType = (properties != null && properties.getIdType() != null)
                ? properties.getIdType()
                : TenantIdType.AUTO;
        this.missingTenantStrategy = (properties != null && properties.getMissingTenantStrategy() != null)
                ? properties.getMissingTenantStrategy()
                : MissingTenantStrategy.DENY_ALL;
        this.blockTenantColumnUpdate = properties == null || properties.isBlockTenantColumnUpdate();

        Set<String> all = new LinkedHashSet<>();
        Set<String> exact = new LinkedHashSet<>();
        List<Pattern> wildcards = new ArrayList<>();
        if (properties != null) {
            addCleanedTables(all, exact, wildcards, properties.getIgnoreTables());
        }
        if (ignoreTableProviders != null) {
            for (TenantIgnoreTableProvider provider : ignoreTableProviders) {
                if (provider != null) {
                    addCleanedTables(all, exact, wildcards, provider.getIgnoreTables());
                }
            }
        }
        this.allIgnoreEntries = all.isEmpty() ? Collections.emptySet() : Collections.unmodifiableSet(all);
        this.exactIgnoreTables = exact.isEmpty() ? Collections.emptySet() : Collections.unmodifiableSet(exact);
        this.wildcardIgnorePatterns = wildcards.isEmpty() ? Collections.emptyList() : Collections.unmodifiableList(wildcards);
    }

    public DefaultTenantLineHandler() {
        this(new MybatisPlusProperties.TenantProperties(), Collections.emptyList());
    }

    /**
     * 获取当前生效的归一化免多租户过滤表名（含通配模式）不可变集合
     *
     * @return 归一化忽略表名集合（永不为 null）
     */
    public Set<String> getIgnoreTables() {
        return allIgnoreEntries;
    }

    /**
     * 获取租户标识字面量类型策略
     *
     * @return {@link TenantIdType}
     */
    public TenantIdType getIdType() {
        return idType;
    }

    /**
     * 获取缺失租户上下文时的安全兜底策略
     *
     * @return {@link MissingTenantStrategy}
     */
    public MissingTenantStrategy getMissingTenantStrategy() {
        return missingTenantStrategy;
    }

    /**
     * 获取非忽略态下是否阻断 UPDATE SET 篡改租户归属列
     *
     * @return true 表示阻断
     */
    public boolean isBlockTenantColumnUpdate() {
        return blockTenantColumnUpdate;
    }

    @Override
    public Expression getTenantId() {
        String rawTenantId = TenantContextHolder.getTenantId();
        if (rawTenantId == null || rawTenantId.isBlank()) {
            if (!TenantContextHolder.isIgnoreTenant()) {
                if (missingTenantStrategy == MissingTenantStrategy.THROW) {
                    throw new BusinessException(CommonResultCode.FORBIDDEN,
                            "多租户环境上下文缺失有效 tenantId，已按 THROW 策略拒绝执行 SQL");
                }
                if (missingTenantStrategy == MissingTenantStrategy.ALLOW_NULL) {
                    log.warn("多租户环境上下文未获取到有效的 TenantId，已按 ALLOW_NULL 策略回退为 NULL 表达式");
                }
            }
            return new NullValue();
        }

        String tenantId = rawTenantId.trim();
        return switch (idType) {
            case STRING -> new StringValue(tenantId);
            case LONG -> parseStrictLongValue(tenantId);
            case AUTO -> parseAutoTenantExpression(tenantId);
        };
    }

    @Override
    public String getTenantIdColumn() {
        return tenantColumn;
    }

    @Override
    public boolean ignoreTable(String tableName) {
        if (tableName == null || tableName.isBlank()) {
            return false;
        }
        String cleanFull = cleanTableName(tableName);
        if (cleanFull.isEmpty()) {
            return false;
        }
        if (matchesIgnore(cleanFull)) {
            return true;
        }
        // 支持带 schema 前缀的表名（如 public.sys_dict / `db`.`sys_dict`），自动剥离 schema 再次匹配
        int dotIdx = cleanFull.lastIndexOf('.');
        if (dotIdx >= 0 && dotIdx < cleanFull.length() - 1) {
            String bareTable = cleanFull.substring(dotIdx + 1).trim();
            return !bareTable.isEmpty() && matchesIgnore(bareTable);
        }
        return false;
    }

    private boolean matchesIgnore(String normalizedName) {
        if (exactIgnoreTables.contains(normalizedName)) {
            return true;
        }
        for (Pattern pattern : wildcardIgnorePatterns) {
            if (pattern.matcher(normalizedName).matches()) {
                return true;
            }
        }
        return false;
    }

    private static void addCleanedTables(
            Set<String> all,
            Set<String> exact,
            List<Pattern> wildcards,
            Collection<String> tables) {
        if (tables == null || tables.isEmpty()) {
            return;
        }
        for (String table : tables) {
            if (table == null || table.isBlank()) {
                continue;
            }
            String cleaned = cleanTableName(table);
            if (cleaned.isEmpty()) {
                continue;
            }
            if (all.add(cleaned)) {
                if (cleaned.indexOf('*') >= 0) {
                    wildcards.add(compileWildcardPattern(cleaned));
                } else {
                    exact.add(cleaned);
                }
            }
        }
    }

    private static Pattern compileWildcardPattern(String glob) {
        StringBuilder regex = new StringBuilder(glob.length() + 16);
        regex.append('^');
        int segmentStart = 0;
        for (int i = 0; i < glob.length(); i++) {
            if (glob.charAt(i) == '*') {
                if (i > segmentStart) {
                    regex.append(Pattern.quote(glob.substring(segmentStart, i)));
                }
                regex.append(".*");
                segmentStart = i + 1;
            }
        }
        if (segmentStart < glob.length()) {
            regex.append(Pattern.quote(glob.substring(segmentStart)));
        }
        regex.append('$');
        return Pattern.compile(regex.toString());
    }

    private static Expression parseStrictLongValue(String tenantId) {
        if (!isSignedAsciiDigits(tenantId)) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST,
                    "租户标识类型策略为 LONG，但当前上下文 tenantId=[" + tenantId + "] 非合法长整型数字");
        }
        try {
            return new LongValue(Long.parseLong(tenantId));
        } catch (NumberFormatException ex) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST,
                    "租户标识类型策略为 LONG，但当前上下文 tenantId=[" + tenantId + "] 超出 64 位长整型范围", ex);
        }
    }

    private static Expression parseAutoTenantExpression(String tenantId) {
        // 严格仅对无前导零（"0" 除外）的纯 ASCII 数字转 LongValue，保护 "00123" 等编码型租户标识不被吞噬前导零
        if (isUnsignedAsciiDigits(tenantId) && (tenantId.length() == 1 || tenantId.charAt(0) != '0')) {
            try {
                return new LongValue(Long.parseLong(tenantId));
            } catch (NumberFormatException ignored) {
                return new StringValue(tenantId);
            }
        }
        return new StringValue(tenantId);
    }

    /**
     * 清理表名中的反引号、双引号、方括号及首尾空白，并基于 {@link Locale#ROOT} 统一转小写
     */
    static String cleanTableName(String tableName) {
        return tableName.replace("`", "")
                .replace("\"", "")
                .replace("[", "")
                .replace("]", "")
                .trim()
                .toLowerCase(Locale.ROOT);
    }

    private static boolean isUnsignedAsciiDigits(String str) {
        if (str == null || str.isEmpty()) {
            return false;
        }
        for (int i = 0; i < str.length(); i++) {
            char c = str.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }

    private static boolean isSignedAsciiDigits(String str) {
        if (str == null || str.isEmpty()) {
            return false;
        }
        int start = (str.charAt(0) == '-') ? 1 : 0;
        if (start == str.length()) {
            return false;
        }
        for (int i = start; i < str.length(); i++) {
            char c = str.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }
}
