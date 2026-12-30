package io.github.atengk.boot.mybatisplus.util;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.metadata.OrderItem;
import com.baomidou.mybatisplus.core.metadata.TableFieldInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.core.toolkit.StringUtils;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.model.PageQuery;
import io.github.atengk.boot.core.model.PageResult;
import io.github.atengk.boot.core.model.SortItem;
import io.github.atengk.boot.mybatisplus.annotation.FieldEncrypt;
import io.github.atengk.boot.mybatisplus.dynamicquery.annotation.DynamicQueryIgnore;
import io.github.atengk.boot.mybatisplus.handler.EncryptTypeHandler;

import java.util.HashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/**
 * MyBatis-Plus 分页模型与传输层契约转换工具
 * <p>
 * 封装持久层 {@link IPage} 与无侵入标准契约 {@link PageResult}、{@link PageQuery} 的双向映射，
 * 具备以下纵深安全防线：
 * <ul>
 *   <li>单页容量上限截断与深分页偏移量（{@code (current - 1) * size}）整型溢出快速失败阻断；</li>
 *   <li>排序字段数量上限（{@value #MAX_SORTS}）与列名去重防 ORDER BY 放大攻击；</li>
 *   <li>多维度隐私列排序禁令：自动屏蔽 {@code @DynamicQueryIgnore}、{@code @FieldEncrypt}、{@link EncryptTypeHandler}、
 *       {@code @TableLogic}、{@code @TableField(select = false)} 及敏感后缀词（password/pwd/secret/token/credential/salt 等）。</li>
 * </ul>
 * </p>
 *
 * @author Ateng
 * @since 2026-10-16
 */
public final class PageUtil {

    /**
     * 默认单页最大允许查询记录数（500 条），防御恶意构造超大 size 引发全表内存加载与 OOM
     */
    public static final long DEFAULT_MAX_LIMIT = 500L;

    /**
     * 单次分页请求允许的最大排序字段数（20），防御恶意构造海量 ORDER BY 列诱发排序 DoS
     */
    public static final int MAX_SORTS = 20;

    /**
     * 可动态配置的全局默认单页最大允许记录数，默认初始化为 {@link #DEFAULT_MAX_LIMIT}
     */
    private static volatile long defaultMaxLimit = DEFAULT_MAX_LIMIT;

    /**
     * 启发式敏感属性/列词根黑名单（按精确词或下划线/驼峰尾词段匹配），禁止通过动态过滤或 ORDER BY 侧信道探测敏感列
     */
    private static final Set<String> SENSITIVE_PROPERTY_TOKENS = Set.of(
            "password", "passwd", "pwd", "secret", "secretkey", "token",
            "accesstoken", "refreshtoken", "credential", "salt",
            "privatekey", "accesskey", "apikey", "passphrase"
    );

    private PageUtil() {
    }

    /**
     * 设置全局默认单页最大允许记录数上限（由自动装配联动 ateng.boot.mybatis-plus.pagination.max-limit）
     *
     * @param maxLimit 单页最大记录数上限（若小于等于 0 则自动回退为默认 500）
     */
    public static void setDefaultMaxLimit(long maxLimit) {
        if (maxLimit > 0) {
            defaultMaxLimit = maxLimit;
        } else {
            defaultMaxLimit = DEFAULT_MAX_LIMIT;
        }
    }

    /**
     * 获取当前全局默认单页最大允许记录数上限
     *
     * @return 当前默认最大记录数上限
     */
    public static long getDefaultMaxLimit() {
        return defaultMaxLimit;
    }

    /**
     * 将业务传输层分页入参 PageQuery 转换为 MyBatis-Plus 分页对象 Page（默认开启 count 查询）
     *
     * @param query 分页入参（若为 null 则自动降级为默认第一页每页 10 条）
     * @param <T>   实体泛型
     * @return MyBatis-Plus 分页实例
     */
    public static <T> Page<T> toPage(PageQuery query) {
        return toPage(query, (Class<T>) null, true, defaultMaxLimit);
    }

    /**
     * 将业务传输层分页入参 PageQuery 转换为 MyBatis-Plus 分页对象 Page，并显式指定是否执行 COUNT 查询
     *
     * @param query       分页入参（若为 null 或非正数则自动降级为默认第 1 页每页 10 条）
     * @param searchCount 是否执行 COUNT 查询
     * @param <T>         实体泛型
     * @return MyBatis-Plus 分页实例
     */
    public static <T> Page<T> toPage(PageQuery query, boolean searchCount) {
        return toPage(query, (Class<T>) null, searchCount, defaultMaxLimit);
    }

    /**
     * 将业务传输层分页入参 PageQuery 转换为 MyBatis-Plus 分页对象 Page，支持自定义单页最大记录数上限
     *
     * @param query       分页入参（若为 null 或非正数则自动降级为默认第 1 页每页 10 条）
     * @param searchCount 是否执行 COUNT 查询
     * @param maxLimit    单页最大允许记录数上限（若小于等于 0 则自动采用当前 defaultMaxLimit）
     * @param <T>         实体泛型
     * @return MyBatis-Plus 分页实例
     */
    public static <T> Page<T> toPage(PageQuery query, boolean searchCount, long maxLimit) {
        return toPage(query, (Class<T>) null, searchCount, maxLimit);
    }

    /**
     * 将业务传输层分页入参 PageQuery 转换为 MyBatis-Plus 分页对象 Page，并依托实体类元数据白名单安全转译排序字段
     *
     * @param query       分页入参
     * @param entityClass 目标实体类型（用于校验与映射排序字段白名单，杜绝未授权列探测与注入）
     * @param <T>         实体泛型
     * @return MyBatis-Plus 分页实例
     */
    public static <T> Page<T> toPage(PageQuery query, Class<T> entityClass) {
        return toPage(query, entityClass, true, defaultMaxLimit);
    }

    /**
     * 将业务传输层分页入参 PageQuery 转换为 MyBatis-Plus 分页对象 Page，支持指定是否统计总数与实体白名单安全转译
     *
     * @param query       分页入参
     * @param entityClass 目标实体类型
     * @param searchCount 是否执行 COUNT 查询
     * @param <T>         实体泛型
     * @return MyBatis-Plus 分页实例
     */
    public static <T> Page<T> toPage(PageQuery query, Class<T> entityClass, boolean searchCount) {
        return toPage(query, entityClass, searchCount, defaultMaxLimit);
    }

    /**
     * 将业务传输层分页入参 PageQuery 转换为无排序 MyBatis-Plus 分页对象 Page（默认开启 count 查询）
     * 专供 DynamicQueryHelper、DynamicQueryTemplate 等已在 QueryWrapper 中接管排序与 AST 联表投影解析的链路调用
     *
     * @param query 分页入参（若为 null 则自动降级为默认第一页每页 10 条）
     * @param <T>   实体泛型
     * @return 不包含任何 OrderItem 的 MyBatis-Plus 分页实例
     */
    public static <T> Page<T> toUnsortedPage(PageQuery query) {
        return toUnsortedPage(query, true, defaultMaxLimit);
    }

    /**
     * 将业务传输层分页入参 PageQuery 转换为无排序 MyBatis-Plus 分页对象 Page，并显式指定是否执行 COUNT 查询
     *
     * @param query       分页入参（若为 null 或非正数则自动降级为默认第 1 页每页 10 条）
     * @param searchCount 是否执行 COUNT 查询
     * @param <T>         实体泛型
     * @return 不包含任何 OrderItem 的 MyBatis-Plus 分页实例
     */
    public static <T> Page<T> toUnsortedPage(PageQuery query, boolean searchCount) {
        return toUnsortedPage(query, searchCount, defaultMaxLimit);
    }

    /**
     * 将业务传输层分页入参 PageQuery 转换为无排序 MyBatis-Plus 分页对象 Page，支持自定义单页最大记录数上限
     *
     * @param query       分页入参（若为 null 或非正数则自动降级为默认第 1 页每页 10 条）
     * @param searchCount 是否执行 COUNT 查询
     * @param maxLimit    单页最大允许记录数上限（若小于等于 0 则自动采用当前 defaultMaxLimit）
     * @param <T>         实体泛型
     * @return 不包含任何 OrderItem 的 MyBatis-Plus 分页实例
     */
    public static <T> Page<T> toUnsortedPage(PageQuery query, boolean searchCount, long maxLimit) {
        long current = (query == null || query.getCurrent() < 1L) ? 1L : query.getCurrent();
        long rawSize = (query == null || query.getSize() < 1L) ? 10L : query.getSize();
        long limit = maxLimit > 0 ? maxLimit : defaultMaxLimit;
        long size = Math.min(rawSize, limit);
        validateOffsetOverflow(current, size);
        return new Page<>(current, size, searchCount);
    }

    /**
     * 将业务传输层分页入参 PageQuery 转换为 MyBatis-Plus 分页对象 Page，支持全维度参数定制与实体白名单安全转译
     * 对非法非正整数页码与页容量实施前置防御性修正，校验深分页偏移量溢出，限制单页最大条数与排序项上限，并安全转译去重 sorts 排序规则
     *
     * @param query       分页入参（若为 null 或非正数则自动降级为默认第 1 页每页 10 条）
     * @param entityClass 目标实体类型（若为 null 则退化为基础驼峰下划线转译）
     * @param searchCount 是否执行 COUNT 查询
     * @param maxLimit    单页最大允许记录数上限（若小于等于 0 则自动采用当前 defaultMaxLimit）
     * @param <T>         实体泛型
     * @return MyBatis-Plus 分页实例
     */
    public static <T> Page<T> toPage(PageQuery query, Class<T> entityClass, boolean searchCount, long maxLimit) {
        long current = (query == null || query.getCurrent() < 1L) ? 1L : query.getCurrent();
        long rawSize = (query == null || query.getSize() < 1L) ? 10L : query.getSize();
        long limit = maxLimit > 0 ? maxLimit : defaultMaxLimit;
        long size = Math.min(rawSize, limit);
        validateOffsetOverflow(current, size);
        Page<T> page = new Page<>(current, size, searchCount);

        if (query != null && query.getSorts() != null && !query.getSorts().isEmpty()) {
            TableInfo tableInfo = (entityClass != null) ? TableInfoHelper.getTableInfo(entityClass) : null;
            Set<String> seenColumns = new HashSet<>();
            int accepted = 0;
            for (SortItem sort : query.getSorts()) {
                if (accepted >= MAX_SORTS) {
                    break;
                }
                if (sort == null) {
                    continue;
                }
                String property = sort.getProperty();
                if (property == null || property.trim().isEmpty() || !SortItem.isValidProperty(property.trim())) {
                    // 非法字段平滑过滤，防御 SQL 注入与恶意探测
                    continue;
                }
                String trimmedProp = property.trim();
                String column = resolveColumn(trimmedProp, tableInfo);
                if (column != null && !column.isEmpty() && seenColumns.add(column.toLowerCase(Locale.ROOT))) {
                    OrderItem orderItem = sort.isAsc() ? OrderItem.asc(column) : OrderItem.desc(column);
                    page.addOrder(orderItem);
                    accepted++;
                }
            }
        }
        return page;
    }

    /**
     * 校验 {@code (current - 1) * size} 是否超出 {@link Long#MAX_VALUE} 安全上限，防止负数偏移量下发至数据库报错
     */
    private static void validateOffsetOverflow(long current, long size) {
        if (current > 1L && size > 0L && (current - 1L) > (Long.MAX_VALUE / size)) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST, "分页偏移量超出安全上限，请缩小页码或页容量");
        }
    }

    /**
     * 将业务属性名安全解析为底层物理数据库列名
     * 若提供了实体元数据，严格依托实体字段白名单映射并阻断隐藏/加密/逻辑删除列；否则采用驼峰转下划线规则并应用敏感词过滤
     *
     * @param property  排序属性名
     * @param tableInfo 实体元数据信息
     * @return 映射后的物理列名；若非法或敏感则返回 null（平滑忽略）
     */
    private static String resolveColumn(String property, TableInfo tableInfo) {
        if (property == null || property.isBlank()) {
            return null;
        }
        if (isSensitivePropertyName(property)) {
            return null;
        }
        if (tableInfo != null) {
            // 1. 匹配主键字段
            if (tableInfo.getKeyProperty() != null && tableInfo.getKeyProperty().equalsIgnoreCase(property)) {
                return tableInfo.getKeyColumn();
            }
            if (tableInfo.getKeyColumn() != null && tableInfo.getKeyColumn().equalsIgnoreCase(property)) {
                return tableInfo.getKeyColumn();
            }
            // 2. 匹配普通字段，并联动屏蔽 @TableLogic / select=false / @DynamicQueryIgnore / @FieldEncrypt / EncryptTypeHandler
            if (tableInfo.getFieldList() != null) {
                for (TableFieldInfo fieldInfo : tableInfo.getFieldList()) {
                    if (fieldInfo.getProperty().equalsIgnoreCase(property)
                            || fieldInfo.getColumn().equalsIgnoreCase(property)) {
                        if (isDisallowedSortField(fieldInfo)) {
                            return null;
                        }
                        return fieldInfo.getColumn();
                    }
                }
            }
            // 实体元数据存在但未匹配到有效映射，说明是非法/未授权属性，返回 null 执行平滑忽略
            return null;
        }
        // 未指定实体元数据时，默认执行驼峰转下划线清洗
        return StringUtils.camelToUnderline(property);
    }

    private static boolean isDisallowedSortField(TableFieldInfo fieldInfo) {
        if (fieldInfo.isLogicDelete() || !fieldInfo.isSelect()) {
            return true;
        }
        Class<?> typeHandler = fieldInfo.getTypeHandler();
        if (typeHandler != null && EncryptTypeHandler.class.isAssignableFrom(typeHandler)) {
            return true;
        }
        if (fieldInfo.getField() != null) {
            if (fieldInfo.getField().isAnnotationPresent(DynamicQueryIgnore.class)
                    || fieldInfo.getField().isAnnotationPresent(FieldEncrypt.class)) {
                return true;
            }
        }
        return isSensitivePropertyName(fieldInfo.getColumn());
    }

    /**
     * 敏感属性/列名启发式判定（跨组件共享单一数据源）：
     * 支持可选表别名前缀剥离（如 {@code u.password}）、精确词匹配及下划线/驼峰尾词段匹配
     * （如 {@code user_password}、{@code apiSecret}、{@code privateKey}、{@code accessToken}）。
     *
     * @param rawName 待检测属性名或物理列名
     * @return true 表示命中敏感凭据黑名单
     */
    public static boolean isSensitiveFieldName(String rawName) {
        return isSensitivePropertyName(rawName);
    }

    /**
     * 敏感排序属性名启发式判定：支持精确词匹配及下划线/驼峰分词尾词匹配（如 {@code user_password}、{@code apiSecret}、{@code privateKey}）
     */
    private static boolean isSensitivePropertyName(String rawName) {
        if (rawName == null || rawName.isBlank()) {
            return false;
        }
        String normalized = rawName.trim();
        int dotIdx = normalized.lastIndexOf('.');
        if (dotIdx >= 0 && dotIdx < normalized.length() - 1) {
            normalized = normalized.substring(dotIdx + 1).trim();
        }
        String underlined = StringUtils.camelToUnderline(normalized).toLowerCase(Locale.ROOT);
        String compact = underlined.replace("_", "");
        if (SENSITIVE_PROPERTY_TOKENS.contains(compact)) {
            return true;
        }
        String[] segments = underlined.split("_");
        if (segments.length > 0) {
            String last = segments[segments.length - 1];
            if (SENSITIVE_PROPERTY_TOKENS.contains(last)) {
                return true;
            }
            if (segments.length >= 2) {
                String tailPair = segments[segments.length - 2] + last;
                if (SENSITIVE_PROPERTY_TOKENS.contains(tailPair)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 将 MyBatis-Plus 持久层分页对象 IPage 转换为标准传输层响应 PageResult
     *
     * @param page MyBatis-Plus 分页结果（若为 null 则返回标准空分页）
     * @param <T>  实体泛型
     * @return 标准传输层分页结果
     */
    public static <T> PageResult<T> toPageResult(IPage<T> page) {
        if (page == null) {
            return PageResult.empty();
        }
        return PageResult.of(page.getRecords(), page.getTotal(), page.getCurrent(), page.getSize(), page.getPages());
    }

    /**
     * 将 MyBatis-Plus 持久层分页对象 IPage 转换为标准传输层响应 PageResult，并流式映射实体至视图对象 (VO)
     *
     * @param page   MyBatis-Plus 分页结果（若为 null 则返回标准空分页）
     * @param mapper 实体至 VO 的映射转换函数
     * @param <T>    源实体泛型
     * @param <R>    目标视图泛型
     * @return 转换后的标准传输层分页结果
     */
    public static <T, R> PageResult<R> toPageResult(IPage<T> page, Function<? super T, ? extends R> mapper) {
        Objects.requireNonNull(mapper, "映射转换函数 mapper 不能为 null");
        return toPageResult(page).map(mapper);
    }
}
