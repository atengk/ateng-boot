package io.github.atengk.boot.mybatisplus.dynamicquery;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableFieldInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.enums.IBaseEnum;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.model.PageQuery;
import io.github.atengk.boot.core.model.SortItem;
import io.github.atengk.boot.mybatisplus.annotation.FieldEncrypt;
import io.github.atengk.boot.mybatisplus.dynamicquery.annotation.DynamicQueryIgnore;
import io.github.atengk.boot.mybatisplus.dynamicquery.annotation.QueryField;
import io.github.atengk.boot.mybatisplus.handler.DeterministicEncryptTypeHandler;
import io.github.atengk.boot.mybatisplus.handler.EncryptTypeHandler;
import io.github.atengk.boot.mybatisplus.properties.DynamicQueryProperties;
import io.github.atengk.boot.mybatisplus.util.PageUtil;
import lombok.extern.slf4j.Slf4j;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * 动态查询与排序安全转译引擎门面
 * <p>
 * 基于实体元数据纳秒级白名单缓存与多表 AST 投影解析字典，将结构化请求安全编译为 MyBatis-Plus {@link QueryWrapper}，
 * 内建 Secure-by-Default 防 DoS 硬上限、LIKE 通配符转义与前导通配符治理、严格强类型转换（支持 {@link IBaseEnum} 与全套 JSR-310 时间类型）、
 * 聚合/窗口函数 WHERE 拦截、空 OR 组安全跳过及多维度隐私列黑名单防卫。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-19
 */
@Slf4j
public final class DynamicQueryHelper {

    private static final int DEFAULT_MAX_CONDITIONS = 50;
    private static final int DEFAULT_MAX_IN_SIZE = 1000;
    private static final int DEFAULT_MAX_OR_GROUPS = 10;
    private static final int DEFAULT_MAX_SORTS = 20;
    private static final int DEFAULT_MAX_LIKE_VALUE_LENGTH = 256;

    /**
     * 全局动态查询引擎启用开关（默认开启）
     */
    private static volatile boolean enabled = true;

    /**
     * 单次查询最大允许条件数（防大条件树 DoS）
     */
    private static volatile int maxConditions = DEFAULT_MAX_CONDITIONS;

    /**
     * 单个 IN / NOT_IN 条件最大允许元素数（防 ORA-01795 与 PG 参数上限击穿）
     */
    private static volatile int maxInSize = DEFAULT_MAX_IN_SIZE;

    /**
     * 单次查询最大允许 OR 分组数
     */
    private static volatile int maxOrGroups = DEFAULT_MAX_OR_GROUPS;

    /**
     * 单次查询最大允许排序项数
     */
    private static volatile int maxSorts = DEFAULT_MAX_SORTS;

    /**
     * 是否对 LIKE / LIKE_LEFT / LIKE_RIGHT 参数中的通配符（%、_、\）执行转义（默认 true）
     */
    private static volatile boolean escapeLikeWildcards = true;

    /**
     * 是否允许含前导通配符的 LIKE / LIKE_LEFT 操作符（默认 true）
     */
    private static volatile boolean allowLeftLike = true;

    /**
     * LIKE 模糊匹配词最大字符长度（默认 256）
     */
    private static volatile int maxLikeValueLength = DEFAULT_MAX_LIKE_VALUE_LENGTH;

    /**
     * 是否开启严格强类型转换（默认 true，转换失败抛出 BusinessException(400)）
     */
    private static volatile boolean strictTypeConversion = true;

    /**
     * 实体元数据解析缓存（ConcurrentHashMap 纳秒级查找）
     */
    private static final Map<Class<?>, EntityMetaInfo> ENTITY_META_CACHE = new ConcurrentHashMap<>();

    /**
     * 安全属性名或列名白名单正则（允许纯属性名或带表别名的点分列名，如 "deptName" 或 "d.dept_name"，防御 SQL 注入）
     */
    private static final Pattern SAFE_PROPERTY_OR_COLUMN_PATTERN = Pattern.compile("^[a-zA-Z0-9_]+(\\.[a-zA-Z0-9_]+)?$");

    private DynamicQueryHelper() {
    }

    /**
     * 联动应用 {@link DynamicQueryProperties} 全套安全与限流治理配置（由自动装配调用）
     *
     * @param properties 动态查询配置属性（为 null 时重置为安全默认值）
     */
    public static void configure(DynamicQueryProperties properties) {
        if (properties == null) {
            reset();
            return;
        }
        enabled = properties.isEnabled();
        maxConditions = Math.max(1, properties.getMaxConditions());
        maxInSize = Math.max(1, properties.getMaxInSize());
        maxOrGroups = Math.max(1, properties.getMaxOrGroups());
        maxSorts = Math.max(1, properties.getMaxSorts());
        escapeLikeWildcards = properties.isEscapeLikeWildcards();
        allowLeftLike = properties.isAllowLeftLike();
        maxLikeValueLength = Math.max(1, properties.getMaxLikeValueLength());
        strictTypeConversion = properties.isStrictTypeConversion();
    }

    /**
     * 重置动态查询转译引擎全部静态配置为 Secure-by-Default 默认值（供容器销毁与单元测试隔离使用）
     */
    public static void reset() {
        enabled = true;
        maxConditions = DEFAULT_MAX_CONDITIONS;
        maxInSize = DEFAULT_MAX_IN_SIZE;
        maxOrGroups = DEFAULT_MAX_OR_GROUPS;
        maxSorts = DEFAULT_MAX_SORTS;
        escapeLikeWildcards = true;
        allowLeftLike = true;
        maxLikeValueLength = DEFAULT_MAX_LIKE_VALUE_LENGTH;
        strictTypeConversion = true;
        ENTITY_META_CACHE.clear();
    }

    /**
     * 设置动态查询转译引擎全局开关
     *
     * @param isEnabled true 为启用，false 为禁用
     */
    public static void setEnabled(boolean isEnabled) {
        enabled = isEnabled;
    }

    /**
     * 获取动态查询转译引擎全局开关状态
     *
     * @return true 若已启用；否则 false
     */
    public static boolean isEnabled() {
        return enabled;
    }

    /**
     * 清空实体元数据反射缓存（用于类重新加载或单元测试隔离）
     */
    public static void clearCache() {
        ENTITY_META_CACHE.clear();
    }

    /**
     * 基于结构化动态查询请求与实体类型构建安全 QueryWrapper
     *
     * @param request     动态查询请求模型（承载 conditions 与 sorts）
     * @param entityClass 目标实体类型
     * @param <T>         实体泛型
     * @return 装配完成且安全过滤后的 QueryWrapper 实例
     */
    public static <T> QueryWrapper<T> buildWrapper(DynamicQueryRequest request, Class<T> entityClass) {
        Objects.requireNonNull(entityClass, "实体类型 entityClass 不能为 null");
        return buildWrapper(request, entityClass, null);
    }

    /**
     * 基于结构化动态查询请求与投影映射字典构建安全 QueryWrapper（多表联表场景）
     *
     * @param request           动态查询请求模型（承载 conditions 与 sorts）
     * @param projectionMapping 外部/XML 动态 SQL 的 AST 投影字典（属性名 -> 物理表别名/列名）
     * @param <T>               泛型
     * @return 装配完成且安全过滤后的 QueryWrapper 实例
     */
    public static <T> QueryWrapper<T> buildWrapper(DynamicQueryRequest request, Map<String, String> projectionMapping) {
        return buildWrapper(request, null, projectionMapping);
    }

    /**
     * 基于结构化动态查询请求、结果类型与投影映射字典构建安全 QueryWrapper（全功能多表联表与逃生通道模式）
     *
     * @param request           动态查询请求模型（承载 conditions 与 sorts）
     * @param resultClass       目标结果类型（Entity 或 VO，支持通过 @QueryField 声明逃生通道）
     * @param projectionMapping 外部/XML 动态 SQL 的 AST 投影字典（属性名 -> 物理表别名/列名）
     * @param <T>               泛型
     * @return 装配完成且安全过滤后的 QueryWrapper 实例
     */
    public static <T> QueryWrapper<T> buildWrapper(DynamicQueryRequest request, Class<T> resultClass, Map<String, String> projectionMapping) {
        ensureEnabled();
        if (resultClass == null && (projectionMapping == null || projectionMapping.isEmpty())) {
            throw new IllegalArgumentException("动态查询必须提供结果类型 resultClass 或有效的投影映射字典 projectionMapping");
        }

        QueryWrapper<T> wrapper = new QueryWrapper<>();
        if (request == null) {
            return wrapper;
        }

        EntityMetaInfo metaInfo = (resultClass != null) ? getOrCreateEntityMeta(resultClass) : null;

        // 1. 过滤并预处理动态条件（执行 DoS 上限检查、强类型转换与空条件裁剪，避免空 OR 组产生 AND () 语法错）
        List<QueryCondition> conditions = request.getConditions();
        if (conditions != null && !conditions.isEmpty()) {
            if (conditions.size() > maxConditions) {
                throw new BusinessException(CommonResultCode.BAD_REQUEST,
                        "动态查询条件数量超过安全上限: " + conditions.size() + " > " + maxConditions);
            }

            List<PreparedCondition> andItems = new ArrayList<>();
            Map<String, List<PreparedCondition>> orGroupMap = new LinkedHashMap<>();

            for (QueryCondition condition : conditions) {
                if (condition == null) {
                    continue;
                }
                String field = condition.getField();
                if (field == null || field.trim().isEmpty() || !isValidFieldOrProperty(field.trim())) {
                    log.warn("动态查询检测到非法字段语法或潜在注入字符，已安全忽略: {}", field);
                    continue;
                }
                String trimmedField = field.trim();
                String column = resolveColumn(trimmedField, projectionMapping, metaInfo);
                if (column == null) {
                    continue;
                }
                if (DynamicSqlProjectionResolver.isAggregateOrWindowExpression(column)) {
                    throw new BusinessException(CommonResultCode.BAD_REQUEST,
                            "聚合或窗口函数表达式不支持作为 WHERE 过滤条件: " + trimmedField);
                }

                Class<?> targetType = resolveFieldType(trimmedField, column, metaInfo);
                boolean deterministic = isDeterministicField(trimmedField, column, metaInfo);
                QueryOperator operator = (condition.getOperator() != null) ? condition.getOperator() : QueryOperator.EQ;
                if (deterministic) {
                    validateDeterministicOperator(trimmedField, operator);
                }

                PreparedCondition prepared = prepareCondition(column, operator,
                        condition.getValue(), condition.getValues(), targetType, deterministic);
                if (prepared == null) {
                    continue;
                }

                if (condition.getOrGroup() != null && !condition.getOrGroup().trim().isEmpty()) {
                    String groupKey = condition.getOrGroup().trim();
                    if (!orGroupMap.containsKey(groupKey) && orGroupMap.size() >= maxOrGroups) {
                        throw new BusinessException(CommonResultCode.BAD_REQUEST,
                                "动态查询 OR 分组数量超过安全上限: " + maxOrGroups);
                    }
                    orGroupMap.computeIfAbsent(groupKey, k -> new ArrayList<>()).add(prepared);
                } else {
                    andItems.add(prepared);
                }
            }

            // 应用常规 AND 顶层条件
            for (PreparedCondition item : andItems) {
                applyPreparedCondition(wrapper, item);
            }

            // 应用非空 or_组号 作用域嵌套 OR 逻辑块（已剔除无实际 SQL 输出的空条件，杜绝 AND () 语法崩溃）
            for (List<PreparedCondition> groupItems : orGroupMap.values()) {
                if (groupItems.isEmpty()) {
                    continue;
                }
                wrapper.and(orWrapper -> {
                    boolean first = true;
                    for (PreparedCondition groupItem : groupItems) {
                        if (!first) {
                            orWrapper.or();
                        }
                        applyPreparedCondition(orWrapper, groupItem);
                        first = false;
                    }
                });
            }
        }

        // 2. 过滤并应用排序规则
        applySorts(wrapper, request, projectionMapping, metaInfo);

        return wrapper;
    }

    /**
     * 基于 URL 查询字符串与实体类型构建安全 QueryWrapper
     *
     * @param queryString URL 查询字符串（如 "name:like=admin&or_1:status=1&or_1:role=admin"）
     * @param entityClass 目标实体类型
     * @param <T>         实体泛型
     * @return 装配完成且安全过滤后的 QueryWrapper 实例
     */
    public static <T> QueryWrapper<T> buildWrapper(String queryString, Class<T> entityClass) {
        return buildWrapper(queryString, entityClass, null);
    }

    /**
     * 基于 URL 查询字符串与投影映射字典构建安全 QueryWrapper（多表联表场景）
     *
     * @param queryString       URL 查询字符串
     * @param projectionMapping 外部/XML 动态 SQL 的 AST 投影字典
     * @param <T>               泛型
     * @return 装配完成且安全过滤后的 QueryWrapper 实例
     */
    public static <T> QueryWrapper<T> buildWrapper(String queryString, Map<String, String> projectionMapping) {
        return buildWrapper(queryString, null, projectionMapping);
    }

    /**
     * 基于 URL 查询字符串、结果类型与投影映射字典构建安全 QueryWrapper
     *
     * @param queryString       URL 查询字符串
     * @param resultClass       目标结果类型
     * @param projectionMapping 外部/XML 动态 SQL 的 AST 投影字典
     * @param <T>               泛型
     * @return 装配完成且安全过滤后的 QueryWrapper 实例
     */
    public static <T> QueryWrapper<T> buildWrapper(String queryString, Class<T> resultClass, Map<String, String> projectionMapping) {
        DynamicQueryRequest request = DynamicQueryParser.parse(queryString);
        return buildWrapper(request, resultClass, projectionMapping);
    }

    /**
     * 基于请求参数 Map 与实体类型构建安全 QueryWrapper
     *
     * @param parameterMap 请求参数 Map（支持 Map<String, String[]>、Map<String, List<String>> 或 Map<String, Object>）
     * @param entityClass  目标实体类型
     * @param <T>          实体泛型
     * @return 装配完成且安全过滤后的 QueryWrapper 实例
     */
    public static <T> QueryWrapper<T> buildWrapper(Map<String, ?> parameterMap, Class<T> entityClass) {
        return buildWrapper(parameterMap, entityClass, null);
    }

    /**
     * 基于请求参数 Map 与投影映射字典构建安全 QueryWrapper（多表联表场景）
     *
     * @param parameterMap      请求参数 Map
     * @param projectionMapping 外部/XML 动态 SQL 的 AST 投影字典
     * @param <T>               泛型
     * @return 装配完成且安全过滤后的 QueryWrapper 实例
     */
    public static <T> QueryWrapper<T> buildWrapper(Map<String, ?> parameterMap, Map<String, String> projectionMapping) {
        return buildWrapper(parameterMap, null, projectionMapping);
    }

    /**
     * 基于请求参数 Map、结果类型与投影映射字典构建安全 QueryWrapper
     *
     * @param parameterMap      请求参数 Map
     * @param resultClass       目标结果类型
     * @param projectionMapping 外部/XML 动态 SQL 的 AST 投影字典
     * @param <T>               泛型
     * @return 装配完成且安全过滤后的 QueryWrapper 实例
     */
    public static <T> QueryWrapper<T> buildWrapper(Map<String, ?> parameterMap, Class<T> resultClass, Map<String, String> projectionMapping) {
        DynamicQueryRequest request = DynamicQueryParser.parse(parameterMap);
        return buildWrapper(request, resultClass, projectionMapping);
    }

    /**
     * 基于声明了 @QueryField 注解的查询 DTO 对象与实体类型构建安全 QueryWrapper
     *
     * @param dto         业务查询 DTO（支持包含 @QueryField 注解或普通字段）
     * @param entityClass 目标实体类型
     * @param <T>         实体泛型
     * @return 装配完成且安全过滤后的 QueryWrapper 实例
     */
    public static <T> QueryWrapper<T> buildWrapper(Object dto, Class<T> entityClass) {
        return buildWrapper(dto, entityClass, null);
    }

    /**
     * 基于业务查询 DTO 对象与投影映射字典构建安全 QueryWrapper（多表联表场景）
     *
     * @param dto               业务查询 DTO
     * @param projectionMapping 外部/XML 动态 SQL 的 AST 投影字典
     * @param <T>               泛型
     * @return 装配完成且安全过滤后的 QueryWrapper 实例
     */
    public static <T> QueryWrapper<T> buildWrapper(Object dto, Map<String, String> projectionMapping) {
        return buildWrapper(dto, null, projectionMapping);
    }

    /**
     * 基于业务查询 DTO 对象、结果类型与投影映射字典构建安全 QueryWrapper（全功能多表联表模式）
     *
     * @param dto               业务查询 DTO
     * @param resultClass       目标结果类型（支持 VO @QueryField 逃生通道）
     * @param projectionMapping 外部/XML 动态 SQL 的 AST 投影字典
     * @param <T>               泛型
     * @return 装配完成且安全过滤后的 QueryWrapper 实例
     */
    public static <T> QueryWrapper<T> buildWrapper(Object dto, Class<T> resultClass, Map<String, String> projectionMapping) {
        ensureEnabled();
        if (resultClass == null && (projectionMapping == null || projectionMapping.isEmpty())) {
            throw new IllegalArgumentException("动态查询必须提供结果类型 resultClass 或有效的投影映射字典 projectionMapping");
        }

        if (dto instanceof DynamicQueryRequest request) {
            return buildWrapper(request, resultClass, projectionMapping);
        }

        QueryWrapper<T> wrapper = new QueryWrapper<>();
        if (dto == null) {
            return wrapper;
        }

        EntityMetaInfo metaInfo = (resultClass != null) ? getOrCreateEntityMeta(resultClass) : null;
        List<Field> fields = getAllDeclaredFields(dto.getClass());
        int appliedCount = 0;

        for (Field field : fields) {
            if (Modifier.isStatic(field.getModifiers()) || field.getDeclaringClass() == PageQuery.class) {
                continue;
            }
            QueryField queryField = field.getAnnotation(QueryField.class);
            String property;
            String explicitColumn = null;
            if (queryField != null) {
                String val = !queryField.value().trim().isEmpty() ? queryField.value().trim() : queryField.column().trim();
                if (!val.isEmpty()) {
                    explicitColumn = val;
                }
                if (!queryField.property().trim().isEmpty()) {
                    property = queryField.property().trim();
                } else {
                    property = field.getName();
                }
            } else {
                property = field.getName();
            }

            if (!isValidFieldOrProperty(property)) {
                continue;
            }

            Object value;
            try {
                field.setAccessible(true);
                value = field.get(dto);
            } catch (IllegalAccessException e) {
                log.warn("反射读取 DTO 属性失败: {}", field.getName(), e);
                continue;
            }

            boolean ignoreNull = (queryField == null) || queryField.ignoreNull();
            if (ignoreNull && isValueEmpty(value)) {
                continue;
            }

            String targetColumn;
            if (explicitColumn != null) {
                if (!isValidFieldOrProperty(explicitColumn)) {
                    log.warn("DTO @QueryField 显式列名包含非法语法，已安全忽略: {}", explicitColumn);
                    continue;
                }
                String normCol = explicitColumn.toLowerCase(Locale.ROOT);
                String colWithoutAlias = stripAliasPrefix(normCol);
                if (PageUtil.isSensitiveFieldName(explicitColumn)
                        || (metaInfo != null && (metaInfo.isIgnored(property.toLowerCase(Locale.ROOT))
                        || metaInfo.isIgnored(normCol)
                        || metaInfo.isIgnored(colWithoutAlias)))) {
                    log.warn("DTO @QueryField 显式列命中敏感/加密/隐藏列黑名单，已安全忽略: {}", explicitColumn);
                    continue;
                }
                targetColumn = explicitColumn;
            } else {
                targetColumn = resolveColumn(property, projectionMapping, metaInfo);
            }

            if (targetColumn == null) {
                continue;
            }
            if (DynamicSqlProjectionResolver.isAggregateOrWindowExpression(targetColumn)) {
                throw new BusinessException(CommonResultCode.BAD_REQUEST,
                        "聚合或窗口函数表达式不支持作为 WHERE 过滤条件: " + property);
            }

            boolean deterministic = isDeterministicField(property, targetColumn, metaInfo);
            QueryOperator operator = (queryField != null) ? queryField.operator() : QueryOperator.EQ;
            if (deterministic) {
                validateDeterministicOperator(property, operator);
            }

            List<Object> values = extractCollectionOrArray(value);
            Class<?> targetType = resolveFieldType(property, targetColumn, metaInfo);
            if (targetType == null) {
                targetType = field.getType();
            }

            PreparedCondition prepared = prepareCondition(targetColumn, operator, value, values, targetType, deterministic);
            if (prepared != null) {
                if (++appliedCount > maxConditions) {
                    throw new BusinessException(CommonResultCode.BAD_REQUEST,
                            "动态查询条件数量超过安全上限: " + maxConditions);
                }
                applyPreparedCondition(wrapper, prepared);
            }
        }

        // 若 DTO 继承了 PageQuery，自动处理其排序规则
        if (dto instanceof PageQuery pageQuery) {
            applySorts(wrapper, pageQuery, projectionMapping, metaInfo);
        }

        return wrapper;
    }

    /**
     * 校验全局引擎开关是否已启用
     */
    private static void ensureEnabled() {
        if (!enabled) {
            throw new BusinessException("动态查询引擎已全局禁用 (ateng.boot.mybatis-plus.dynamic-query.enabled=false)");
        }
    }

    /**
     * 校验字段名称或列名是否符合安全白名单（仅允许字母、数字、下划线及至多一个点号）
     */
    private static boolean isValidFieldOrProperty(String field) {
        return field != null && SAFE_PROPERTY_OR_COLUMN_PATTERN.matcher(field.trim()).matches();
    }

    private static String stripAliasPrefix(String column) {
        if (column == null) {
            return "";
        }
        int dotIdx = column.lastIndexOf('.');
        return (dotIdx >= 0 && dotIdx < column.length() - 1) ? column.substring(dotIdx + 1) : column;
    }

    private static boolean isDeterministicField(String property, String column, EntityMetaInfo metaInfo) {
        if (metaInfo == null) {
            return false;
        }
        FieldMetaInfo fieldMeta = metaInfo.getField(property.toLowerCase(Locale.ROOT));
        if (fieldMeta == null && column != null) {
            fieldMeta = metaInfo.getField(column.toLowerCase(Locale.ROOT));
            if (fieldMeta == null) {
                fieldMeta = metaInfo.getField(stripAliasPrefix(column.toLowerCase(Locale.ROOT)));
            }
        }
        return fieldMeta != null && fieldMeta.isDeterministicEncrypt();
    }

    /**
     * 智能解析动态查询或排序属性对应的目标物理列或表达式
     * 依次按敏感词黑名单拦截、实体/VO 元数据黑名单检查、AST 投影字典自愈推导、实体/VO 白名单（含 @QueryField 逃生通道）匹配
     */
    private static String resolveColumn(String property, Map<String, String> projectionMapping, EntityMetaInfo metaInfo) {
        if (property == null || property.trim().isEmpty()) {
            return null;
        }
        String prop = property.trim();
        String normalized = prop.toLowerCase(Locale.ROOT);

        // 1. 启发式敏感黑名单过滤（覆盖精确词与驼峰/下划线尾词段）
        if (PageUtil.isSensitiveFieldName(prop)) {
            log.warn("动态查询属性命中敏感黑名单，已安全忽略: {}", prop);
            return null;
        }

        // 2. 检查实体/VO 元数据中的显式黑名单（@DynamicQueryIgnore、非确定性加密、select=false、@TableLogic 等）
        if (metaInfo != null && metaInfo.isIgnored(normalized)) {
            log.warn("动态查询属性命中安全黑名单或敏感标记，已安全忽略: {}", prop);
            return null;
        }

        // 3. 第一优先级：AST 投影字典自愈推导
        if (projectionMapping != null && !projectionMapping.isEmpty()) {
            String astColumn = DynamicSqlProjectionResolver.findColumn(projectionMapping, prop);
            if (astColumn != null) {
                String astColNoAlias = stripAliasPrefix(astColumn.toLowerCase(Locale.ROOT));
                if (PageUtil.isSensitiveFieldName(astColumn)
                        || (metaInfo != null && (metaInfo.isIgnored(astColumn.toLowerCase(Locale.ROOT)) || metaInfo.isIgnored(astColNoAlias)))) {
                    log.warn("AST 投影解析列命中敏感黑名单，已安全忽略: {} -> {}", prop, astColumn);
                    return null;
                }
                return astColumn;
            }
        }

        // 4. 第二优先级：实体/VO 白名单（含 @QueryField("d.dept_name") 逃生通道）
        if (metaInfo != null) {
            FieldMetaInfo fieldMeta = metaInfo.getField(normalized);
            if (fieldMeta != null) {
                return fieldMeta.getColumn();
            }
        }

        log.warn("动态查询属性未在 AST 投影字典或实体白名单中声明，已安全忽略: {}", prop);
        return null;
    }

    /**
     * 预处理单项条件并执行 DoS 防御、LIKE 规则校验、强类型转换与有效载荷裁剪；
     * 若最终不会生成任何 SQL 片段则返回 null（供调用方跳过并防止空 OR 组产生语法错）
     */
    private static PreparedCondition prepareCondition(String column, QueryOperator operator,
                                                      Object value, List<Object> values,
                                                      Class<?> targetType, boolean deterministicEncrypt) {
        QueryOperator effectiveOp = (operator != null) ? operator : QueryOperator.EQ;

        // 1. 无值操作符直接生成
        if (effectiveOp == QueryOperator.IS_NULL || effectiveOp == QueryOperator.IS_NOT_NULL) {
            return new PreparedCondition(column, effectiveOp, null, null);
        }

        // 2. 模糊查询规则校验（前导通配符禁令、长度上限、通配符转义）
        if (effectiveOp == QueryOperator.LIKE || effectiveOp == QueryOperator.LIKE_LEFT || effectiveOp == QueryOperator.LIKE_RIGHT) {
            if (!allowLeftLike && (effectiveOp == QueryOperator.LIKE || effectiveOp == QueryOperator.LIKE_LEFT)) {
                throw new BusinessException(CommonResultCode.BAD_REQUEST,
                        "当前动态查询配置禁止使用前导通配符操作符: " + effectiveOp);
            }
            if (value == null) {
                return null;
            }
            String likeVal = value.toString().trim();
            if (likeVal.isEmpty()) {
                return null;
            }
            if (likeVal.length() > maxLikeValueLength) {
                throw new BusinessException(CommonResultCode.BAD_REQUEST,
                        "模糊查询关键词长度超过安全上限: " + likeVal.length() + " > " + maxLikeValueLength);
            }
            String safeLikeVal = escapeLikeWildcards ? escapeLikeValue(likeVal) : likeVal;
            return new PreparedCondition(column, effectiveOp, safeLikeVal, null);
        }

        // 3. 多值操作符（IN / NOT_IN / BETWEEN）
        if (effectiveOp == QueryOperator.IN || effectiveOp == QueryOperator.NOT_IN || effectiveOp == QueryOperator.BETWEEN) {
            List<Object> rawItems = (values != null && !values.isEmpty()) ? values : extractCollectionOrArray(value);
            if (rawItems == null || rawItems.isEmpty()) {
                return null;
            }
            if (effectiveOp == QueryOperator.BETWEEN) {
                if (rawItems.size() < 2) {
                    return null;
                }
                Object low = convertOrEncryptSingle(rawItems.get(0), targetType, effectiveOp, deterministicEncrypt);
                Object high = convertOrEncryptSingle(rawItems.get(1), targetType, effectiveOp, deterministicEncrypt);
                if (low == null || high == null) {
                    return null;
                }
                return new PreparedCondition(column, effectiveOp, null, List.of(low, high));
            }
            // IN / NOT_IN：校验最大元素数上限并剔除无效 null 元素
            if (rawItems.size() > maxInSize) {
                throw new BusinessException(CommonResultCode.BAD_REQUEST,
                        effectiveOp + " 条件元素数量超过安全上限: " + rawItems.size() + " > " + maxInSize);
            }
            List<Object> convertedList = new ArrayList<>(rawItems.size());
            for (Object item : rawItems) {
                Object converted = convertOrEncryptSingle(item, targetType, effectiveOp, deterministicEncrypt);
                if (converted != null) {
                    convertedList.add(converted);
                }
            }
            if (convertedList.isEmpty()) {
                return null;
            }
            return new PreparedCondition(column, effectiveOp, null, convertedList);
        }

        // 4. 普通单值比较操作符（EQ / NE / GT / GE / LT / LE）
        Object converted = convertOrEncryptSingle(value, targetType, effectiveOp, deterministicEncrypt);
        if (converted == null) {
            return null;
        }
        return new PreparedCondition(column, effectiveOp, converted, null);
    }

    private static Object convertOrEncryptSingle(Object raw, Class<?> targetType, QueryOperator operator, boolean deterministicEncrypt) {
        if (raw == null) {
            return null;
        }
        if (deterministicEncrypt) {
            String plain = raw.toString();
            if (plain.isEmpty()) {
                return null;
            }
            return EncryptTypeHandler.encryptDeterministic(plain);
        }
        return convertSingleValue(raw, targetType, operator);
    }

    /**
     * 将预处理后的合法条件写入 QueryWrapper
     */
    private static <T> void applyPreparedCondition(QueryWrapper<T> wrapper, PreparedCondition item) {
        String column = item.column();
        switch (item.operator()) {
            case EQ -> wrapper.eq(column, item.singleValue());
            case NE -> wrapper.ne(column, item.singleValue());
            case GT -> wrapper.gt(column, item.singleValue());
            case GE -> wrapper.ge(column, item.singleValue());
            case LT -> wrapper.lt(column, item.singleValue());
            case LE -> wrapper.le(column, item.singleValue());
            case LIKE -> wrapper.like(column, item.singleValue());
            case LIKE_LEFT -> wrapper.likeLeft(column, item.singleValue());
            case LIKE_RIGHT -> wrapper.likeRight(column, item.singleValue());
            case IN -> wrapper.in(column, item.multiValues());
            case NOT_IN -> wrapper.notIn(column, item.multiValues());
            case BETWEEN -> wrapper.between(column, item.multiValues().get(0), item.multiValues().get(1));
            case IS_NULL -> wrapper.isNull(column);
            case IS_NOT_NULL -> wrapper.isNotNull(column);
        }
    }

    /**
     * 转义 LIKE 模糊匹配词中的通配符与转义符（\ -> \\，% -> \%，_ -> \_），防御通配符注入
     */
    private static String escapeLikeValue(String raw) {
        StringBuilder sb = new StringBuilder(raw.length() + 4);
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\\' || c == '%' || c == '_') {
                sb.append('\\');
            }
            sb.append(c);
        }
        return sb.toString();
    }

    private static List<Object> extractCollectionOrArray(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Collection<?> col) {
            return new ArrayList<>(col);
        }
        if (value.getClass().isArray()) {
            int len = Array.getLength(value);
            List<Object> list = new ArrayList<>(len);
            for (int i = 0; i < len; i++) {
                list.add(Array.get(value, i));
            }
            return list;
        }
        return null;
    }

    /**
     * 解析字段的目标强类型（优先从实体/VO 元数据推导，保障 PostgreSQL 等强类型方言参数自适应）
     */
    private static Class<?> resolveFieldType(String property, String resolvedColumn, EntityMetaInfo metaInfo) {
        if (metaInfo == null) {
            return null;
        }
        // 1. 尝试直接以属性名匹配
        if (property != null) {
            FieldMetaInfo meta = metaInfo.getField(property.trim().toLowerCase(Locale.ROOT));
            if (meta != null && meta.getFieldType() != null) {
                return meta.getFieldType();
            }
        }
        // 2. 尝试以解析出的物理列名匹配（如 u.age -> age）
        if (resolvedColumn != null) {
            String colWithoutAlias = stripAliasPrefix(resolvedColumn.trim());
            FieldMetaInfo meta = metaInfo.getField(colWithoutAlias.toLowerCase(Locale.ROOT));
            if (meta != null && meta.getFieldType() != null) {
                return meta.getFieldType();
            }
        }
        return null;
    }

    /**
     * 将输入值根据目标类型与操作符安全自适应转换（支持数值、布尔、全套 JSR-310 / Date 时间、IBaseEnum 与标准 Enum）
     * 当 {@code strictTypeConversion=true} 且类型转换失败时抛出 {@link BusinessException} 快速失败
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Object convertSingleValue(Object value, Class<?> targetType, QueryOperator operator) {
        if (value == null) {
            return null;
        }
        // 若业务 DTO 直接传递 IBaseEnum 枚举实例，直接提取其数据库存储码值（兼容无 EnumTypeHandler 的原生 Wrapper）
        if (value instanceof IBaseEnum<?> baseEnum) {
            return baseEnum.getCode();
        }
        if (!(value instanceof String rawStr)) {
            return value;
        }
        String str = rawStr.trim();
        if (str.isEmpty()) {
            return (targetType == String.class) ? "" : null;
        }

        // 模糊匹配系列操作符强制保留字符串，严禁转为数值或对象
        if (operator == QueryOperator.LIKE || operator == QueryOperator.LIKE_LEFT || operator == QueryOperator.LIKE_RIGHT) {
            return str;
        }

        // 1. 若已知目标强类型，执行精准转换
        if (targetType != null) {
            try {
                if (targetType == String.class || targetType == CharSequence.class) {
                    return str;
                }
                if (targetType == Integer.class || targetType == int.class) {
                    return Integer.valueOf(str);
                }
                if (targetType == Long.class || targetType == long.class) {
                    return Long.valueOf(str);
                }
                if (targetType == Short.class || targetType == short.class) {
                    return Short.valueOf(str);
                }
                if (targetType == Byte.class || targetType == byte.class) {
                    return Byte.valueOf(str);
                }
                if (targetType == Double.class || targetType == double.class) {
                    return Double.valueOf(str);
                }
                if (targetType == Float.class || targetType == float.class) {
                    return Float.valueOf(str);
                }
                if (targetType == BigDecimal.class) {
                    return new BigDecimal(str);
                }
                if (targetType == BigInteger.class) {
                    return new BigInteger(str);
                }
                if (targetType == Boolean.class || targetType == boolean.class) {
                    if ("1".equals(str) || "true".equalsIgnoreCase(str)) {
                        return Boolean.TRUE;
                    }
                    if ("0".equals(str) || "false".equalsIgnoreCase(str)) {
                        return Boolean.FALSE;
                    }
                    throw new IllegalArgumentException("非法布尔值字面量: " + str);
                }
                if (targetType == LocalDate.class) {
                    if (str.length() >= 10 && str.charAt(4) == '-' && str.charAt(7) == '-') {
                        return LocalDate.parse(str.substring(0, 10));
                    }
                    return LocalDate.parse(str);
                }
                if (targetType == LocalDateTime.class) {
                    return parseLocalDateTime(str);
                }
                if (targetType == LocalTime.class) {
                    return LocalTime.parse(str);
                }
                if (targetType == Instant.class) {
                    return Instant.parse(str);
                }
                if (targetType == OffsetDateTime.class) {
                    return parseOffsetDateTime(str);
                }
                if (targetType == ZonedDateTime.class) {
                    return parseZonedDateTime(str);
                }
                if (targetType == Date.class) {
                    return parseLegacyDate(str);
                }
                if (targetType.isEnum()) {
                    return parseEnumValue(targetType, str);
                }
            } catch (Exception e) {
                if (strictTypeConversion) {
                    throw new BusinessException(CommonResultCode.BAD_REQUEST,
                            "动态查询参数类型转换失败: 目标类型=" + targetType.getSimpleName() + ", 传入值=" + str, e);
                }
                log.warn("动态查询参数类型转换失败，已保底回退原始值. targetType={}, value={}, error={}",
                        targetType.getSimpleName(), str, e.getMessage());
                return str;
            }
        }

        // 2. 若未提供 targetType，仅在数值比较操作符下尝试启发式推断数值（防御弱类型 SQL 方言）
        if (operator == QueryOperator.GT || operator == QueryOperator.GE
                || operator == QueryOperator.LT || operator == QueryOperator.LE
                || operator == QueryOperator.BETWEEN) {
            try {
                if (str.matches("^-?\\d+$")) {
                    if (str.length() < 10) {
                        return Integer.valueOf(str);
                    }
                    return Long.valueOf(str);
                }
                if (str.matches("^-?\\d+\\.\\d+$")) {
                    return Double.valueOf(str);
                }
            } catch (Exception ignored) {
            }
        }

        return str;
    }

    private static LocalDateTime parseLocalDateTime(String str) {
        String isoStr = str.replace(' ', 'T');
        if (isoStr.length() == 10) {
            return LocalDate.parse(isoStr).atStartOfDay();
        }
        if (isoStr.endsWith("Z") || hasTimezoneOffset(isoStr)) {
            return OffsetDateTime.parse(isoStr).atZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime();
        }
        return LocalDateTime.parse(isoStr);
    }

    private static OffsetDateTime parseOffsetDateTime(String str) {
        String isoStr = str.replace(' ', 'T');
        if (isoStr.endsWith("Z") || hasTimezoneOffset(isoStr)) {
            return OffsetDateTime.parse(isoStr);
        }
        LocalDateTime ldt = parseLocalDateTime(isoStr);
        return ldt.atZone(ZoneId.systemDefault()).toOffsetDateTime();
    }

    private static ZonedDateTime parseZonedDateTime(String str) {
        String isoStr = str.replace(' ', 'T');
        if (isoStr.contains("[") || isoStr.endsWith("Z") || hasTimezoneOffset(isoStr)) {
            return ZonedDateTime.parse(isoStr);
        }
        return parseLocalDateTime(isoStr).atZone(ZoneId.systemDefault());
    }

    private static Date parseLegacyDate(String str) {
        String isoStr = str.replace(' ', 'T');
        if (isoStr.endsWith("Z") || hasTimezoneOffset(isoStr)) {
            return Date.from(OffsetDateTime.parse(isoStr).toInstant());
        }
        LocalDateTime ldt = parseLocalDateTime(isoStr);
        return Date.from(ldt.atZone(ZoneId.systemDefault()).toInstant());
    }

    private static boolean hasTimezoneOffset(String isoStr) {
        int tIdx = isoStr.indexOf('T');
        if (tIdx < 0) {
            return false;
        }
        String timePart = isoStr.substring(tIdx + 1);
        return timePart.contains("+") || timePart.contains("-");
    }

    private static Object parseEnumValue(Class<?> enumClass, String str) {
        Object[] constants = enumClass.getEnumConstants();
        if (constants == null) {
            throw new IllegalArgumentException("无效枚举类型: " + enumClass.getName());
        }
        boolean isBaseEnum = IBaseEnum.class.isAssignableFrom(enumClass);
        for (Object constant : constants) {
            Enum<?> enumConstant = (Enum<?>) constant;
            if (isBaseEnum) {
                IBaseEnum<?> baseEnum = (IBaseEnum<?>) constant;
                if (Objects.equals(String.valueOf(baseEnum.getCode()), str)
                        || enumConstant.name().equalsIgnoreCase(str)) {
                    return baseEnum.getCode();
                }
            } else if (enumConstant.name().equalsIgnoreCase(str)) {
                return enumConstant;
            }
        }
        throw new IllegalArgumentException("无法匹配枚举 [" + enumClass.getSimpleName() + "] 的合法常量: " + str);
    }

    /**
     * 将 PageQuery 中携带的 sorts 列表安全校验后装配至 QueryWrapper（执行数量上限防 DoS 与列名去重）
     */
    private static <T> void applySorts(QueryWrapper<T> wrapper, PageQuery pageQuery, Map<String, String> projectionMapping, EntityMetaInfo metaInfo) {
        if (pageQuery.getSorts() == null || pageQuery.getSorts().isEmpty()) {
            return;
        }
        if (pageQuery.getSorts().size() > maxSorts) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST,
                    "动态查询排序字段数量超过安全上限: " + pageQuery.getSorts().size() + " > " + maxSorts);
        }
        Set<String> seenColumns = new HashSet<>();
        for (SortItem sort : pageQuery.getSorts()) {
            if (sort == null || sort.getProperty() == null) {
                continue;
            }
            String prop = sort.getProperty().trim();
            if (!isValidFieldOrProperty(prop)) {
                log.warn("排序属性检测到非法语法或特殊字符，已安全忽略: {}", prop);
                continue;
            }
            // 校验确定性加密字段禁止排序
            if (metaInfo != null) {
                FieldMetaInfo fieldMeta = metaInfo.getField(prop.toLowerCase(Locale.ROOT));
                if (fieldMeta != null && fieldMeta.isDeterministicEncrypt()) {
                    throw new IllegalArgumentException("确定性加密字段 [" + prop + "] 为密文存储，不支持 ORDER BY 排序");
                }
            }
            String sortColumn = resolveColumn(prop, projectionMapping, metaInfo);
            if (sortColumn == null) {
                continue;
            }
            if (metaInfo != null) {
                FieldMetaInfo colMeta = metaInfo.getField(sortColumn.toLowerCase(Locale.ROOT));
                if (colMeta != null && colMeta.isDeterministicEncrypt()) {
                    throw new IllegalArgumentException("确定性加密字段 [" + prop + "] 为密文存储，不支持 ORDER BY 排序");
                }
            }
            if (seenColumns.add(sortColumn.toLowerCase(Locale.ROOT))) {
                wrapper.orderBy(true, sort.isAsc(), sortColumn);
            }
        }
    }

    /**
     * 校验确定性加密字段的操作符合法性（仅允许等值与 IN/IS_NULL 类检索，禁止模糊与范围运算）
     */
    private static void validateDeterministicOperator(String fieldName, QueryOperator operator) {
        if (operator == null) {
            return;
        }
        switch (operator) {
            case EQ, NE, IN, NOT_IN, IS_NULL, IS_NOT_NULL -> {
                // 允许的操作符
            }
            default -> throw new IllegalArgumentException(
                    "确定性加密字段 [" + fieldName + "] 仅支持精确等值检索 (EQ/NE/IN/NOT_IN/IS_NULL/IS_NOT_NULL)，不支持 " + operator + " 操作符");
        }
    }

    /**
     * 判断对象值是否为空（兼容 null、空字符串、空集合与任意原始/对象数组）
     */
    private static boolean isValueEmpty(Object value) {
        if (value == null) {
            return true;
        }
        if (value instanceof CharSequence cs) {
            return cs.toString().trim().isEmpty();
        }
        if (value instanceof Collection<?> col) {
            return col.isEmpty();
        }
        if (value.getClass().isArray()) {
            return Array.getLength(value) == 0;
        }
        return false;
    }

    /**
     * 递归获取类及其父类所有声明的字段
     */
    private static List<Field> getAllDeclaredFields(Class<?> clazz) {
        List<Field> fields = new ArrayList<>();
        Class<?> current = clazz;
        while (current != null && current != Object.class) {
            fields.addAll(Arrays.asList(current.getDeclaredFields()));
            current = current.getSuperclass();
        }
        return fields;
    }

    /**
     * 获取或构建目标实体的元数据缓存
     */
    private static EntityMetaInfo getOrCreateEntityMeta(Class<?> entityClass) {
        return ENTITY_META_CACHE.computeIfAbsent(entityClass, DynamicQueryHelper::resolveEntityMeta);
    }

    /**
     * 解析实体类型的白名单与黑名单元数据（覆盖 @DynamicQueryIgnore、非确定性加密、@TableField(exist=false/select=false)、@TableLogic 与敏感词根）
     */
    private static EntityMetaInfo resolveEntityMeta(Class<?> entityClass) {
        Map<String, FieldMetaInfo> propertyMap = new ConcurrentHashMap<>();
        Set<String> ignoredProperties = new HashSet<>();

        TableInfo tableInfo = TableInfoHelper.getTableInfo(entityClass);
        List<Field> allFields = getAllDeclaredFields(entityClass);

        // 1. 扫描黑名单注解、隐藏列、逻辑删除列与非物理字段
        for (Field field : allFields) {
            String propName = field.getName().toLowerCase(Locale.ROOT);
            String colName = DynamicSqlProjectionResolver.camelToUnderline(field.getName()).toLowerCase(Locale.ROOT);

            boolean ignored = false;
            if (field.isAnnotationPresent(DynamicQueryIgnore.class)) {
                ignored = true;
            }
            if (field.isAnnotationPresent(TableLogic.class)) {
                ignored = true;
            }
            if (isNonDeterministicEncryptField(field)) {
                ignored = true;
            }
            TableField tf = field.getAnnotation(TableField.class);
            if (tf != null) {
                if (!tf.exist() || !tf.select()) {
                    ignored = true;
                }
                if (!tf.value().trim().isEmpty()) {
                    colName = tf.value().trim().toLowerCase(Locale.ROOT);
                }
            }
            if (PageUtil.isSensitiveFieldName(propName) || PageUtil.isSensitiveFieldName(colName)) {
                ignored = true;
            }

            if (ignored) {
                ignoredProperties.add(propName);
                ignoredProperties.add(colName);
            }
        }

        // 2. 扫描 TableInfo 中的逻辑删除、select=false 与物理列名双向映射
        if (tableInfo != null) {
            if (tableInfo.isWithLogicDelete() && tableInfo.getLogicDeleteFieldInfo() != null) {
                ignoredProperties.add(tableInfo.getLogicDeleteFieldInfo().getProperty().toLowerCase(Locale.ROOT));
                ignoredProperties.add(tableInfo.getLogicDeleteFieldInfo().getColumn().toLowerCase(Locale.ROOT));
            }
            if (tableInfo.getFieldList() != null) {
                for (TableFieldInfo fieldInfo : tableInfo.getFieldList()) {
                    String prop = fieldInfo.getProperty().toLowerCase(Locale.ROOT);
                    String col = fieldInfo.getColumn().toLowerCase(Locale.ROOT);
                    if (!fieldInfo.isSelect() || fieldInfo.isLogicDelete()
                            || ignoredProperties.contains(prop) || ignoredProperties.contains(col)) {
                        ignoredProperties.add(prop);
                        ignoredProperties.add(col);
                    }
                }
            }
        }

        // 3. 构建实体物理字段白名单（被忽略的属性严格禁止注册入白名单）
        if (tableInfo != null) {
            if (tableInfo.getKeyProperty() != null && tableInfo.getKeyColumn() != null) {
                String keyProp = tableInfo.getKeyProperty();
                String keyCol = tableInfo.getKeyColumn();
                if (!ignoredProperties.contains(keyProp.toLowerCase(Locale.ROOT))
                        && !ignoredProperties.contains(keyCol.toLowerCase(Locale.ROOT))) {
                    FieldMetaInfo meta = new FieldMetaInfo(keyProp, keyCol, tableInfo.getKeyType(), false);
                    registerFieldMeta(propertyMap, keyProp, keyCol, meta);
                }
            }
            if (tableInfo.getFieldList() != null) {
                for (TableFieldInfo fieldInfo : tableInfo.getFieldList()) {
                    String prop = fieldInfo.getProperty();
                    String col = fieldInfo.getColumn();
                    if (!ignoredProperties.contains(prop.toLowerCase(Locale.ROOT))
                            && !ignoredProperties.contains(col.toLowerCase(Locale.ROOT))) {
                        boolean deterministic = isDeterministicEncryptField(fieldInfo.getField());
                        FieldMetaInfo meta = new FieldMetaInfo(prop, col, fieldInfo.getPropertyType(), deterministic);
                        registerFieldMeta(propertyMap, prop, col, meta);
                    }
                }
            }
        } else {
            // 未初始化 TableInfo 时（如轻量级单测或纯 VO），依托反射构建白名单（同时支持 @QueryField 逃生通道）
            for (Field field : allFields) {
                if (Modifier.isStatic(field.getModifiers()) || Modifier.isTransient(field.getModifiers())) {
                    continue;
                }
                String prop = field.getName();
                String col = DynamicSqlProjectionResolver.camelToUnderline(prop);

                TableField tf = field.getAnnotation(TableField.class);
                if (tf != null && !tf.value().trim().isEmpty()) {
                    col = tf.value().trim();
                }

                QueryField qf = field.getAnnotation(QueryField.class);
                if (qf != null) {
                    String val = !qf.value().trim().isEmpty() ? qf.value().trim() : qf.column().trim();
                    if (!val.isEmpty()) {
                        col = val;
                    }
                }

                if (!ignoredProperties.contains(prop.toLowerCase(Locale.ROOT))
                        && !ignoredProperties.contains(col.toLowerCase(Locale.ROOT))) {
                    boolean deterministic = isDeterministicEncryptField(field);
                    FieldMetaInfo meta = new FieldMetaInfo(prop, col, field.getType(), deterministic);
                    registerFieldMeta(propertyMap, prop, col, meta);
                }
            }
        }

        return new EntityMetaInfo(propertyMap, ignoredProperties);
    }

    private static boolean isDeterministicEncryptField(Field field) {
        if (field == null) {
            return false;
        }
        FieldEncrypt fe = field.getAnnotation(FieldEncrypt.class);
        if (fe != null && fe.deterministic()) {
            return true;
        }
        TableField tf = field.getAnnotation(TableField.class);
        return tf != null && DeterministicEncryptTypeHandler.class.isAssignableFrom(tf.typeHandler());
    }

    private static boolean isNonDeterministicEncryptField(Field field) {
        if (field == null) {
            return false;
        }
        if (isDeterministicEncryptField(field)) {
            return false;
        }
        if (field.isAnnotationPresent(FieldEncrypt.class)) {
            return true;
        }
        TableField tf = field.getAnnotation(TableField.class);
        return tf != null && EncryptTypeHandler.class.isAssignableFrom(tf.typeHandler());
    }

    private static void registerFieldMeta(Map<String, FieldMetaInfo> map, String prop, String col, FieldMetaInfo meta) {
        if (prop != null) {
            map.put(prop.toLowerCase(Locale.ROOT), meta);
        }
        if (col != null) {
            map.put(col.toLowerCase(Locale.ROOT), meta);
        }
    }

    /**
     * 字段元数据
     */
    private static class FieldMetaInfo {
        private final String property;
        private final String column;
        private final Class<?> fieldType;
        private final boolean deterministicEncrypt;

        public FieldMetaInfo(String property, String column, Class<?> fieldType, boolean deterministicEncrypt) {
            this.property = property;
            this.column = column;
            this.fieldType = fieldType;
            this.deterministicEncrypt = deterministicEncrypt;
        }

        public String getProperty() {
            return property;
        }

        public String getColumn() {
            return column;
        }

        public Class<?> getFieldType() {
            return fieldType;
        }

        public boolean isDeterministicEncrypt() {
            return deterministicEncrypt;
        }
    }

    /**
     * 实体元数据聚合对象
     */
    private static class EntityMetaInfo {
        private final Map<String, FieldMetaInfo> propertyMap;
        private final Set<String> ignoredProperties;

        public EntityMetaInfo(Map<String, FieldMetaInfo> propertyMap, Set<String> ignoredProperties) {
            this.propertyMap = propertyMap;
            this.ignoredProperties = ignoredProperties;
        }

        public boolean isIgnored(String normalizedProp) {
            if (ignoredProperties.contains(normalizedProp)) {
                return true;
            }
            FieldMetaInfo meta = propertyMap.get(normalizedProp);
            if (meta != null) {
                return ignoredProperties.contains(meta.getProperty().toLowerCase(Locale.ROOT))
                        || ignoredProperties.contains(meta.getColumn().toLowerCase(Locale.ROOT));
            }
            return false;
        }

        public FieldMetaInfo getField(String normalizedProp) {
            return propertyMap.get(normalizedProp);
        }
    }

    /**
     * 已通过校验与类型转换的待下推条件（保证必有真实 SQL 产出）
     */
    private record PreparedCondition(String column, QueryOperator operator, Object singleValue, List<Object> multiValues) {
    }
}
