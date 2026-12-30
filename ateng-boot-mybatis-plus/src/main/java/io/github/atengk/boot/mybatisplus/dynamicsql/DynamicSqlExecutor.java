package io.github.atengk.boot.mybatisplus.dynamicsql;

import com.baomidou.mybatisplus.core.metadata.OrderItem;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.github.atengk.boot.core.model.PageQuery;
import io.github.atengk.boot.core.model.PageResult;
import io.github.atengk.boot.core.model.SortItem;
import io.github.atengk.boot.mybatisplus.dynamicquery.DynamicQueryRequest;
import io.github.atengk.boot.mybatisplus.dynamicquery.DynamicQueryTemplate;
import io.github.atengk.boot.mybatisplus.dynamicquery.DynamicSqlProjectionResolver;
import io.github.atengk.boot.mybatisplus.util.PageUtil;
import io.github.atengk.boot.mybatisplus.util.PersistenceJsonSupport;
import org.apache.ibatis.cursor.Cursor;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.mapping.SqlCommandType;
import org.apache.ibatis.session.Configuration;
import org.mybatis.spring.SqlSessionTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.Assert;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 通用编程式动态 SQL 执行门面组件
 * <p>
 * 依托 {@link SqlSessionTemplate}、{@link DynamicSqlRegistry} 与动态注册的 {@link MappedStatement}，
 * 提供免建 Mapper 接口的 CRUD（强制校验 {@link SqlCommandType} 防止误用）、游标流式与 Map 索引查询、
 * 符合 ADR-0010 的安全白名单排序物理分页能力，以及与 {@link DynamicQueryRequest} 的深度融合。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-18
 */
public class DynamicSqlExecutor {

    private static final Logger log = LoggerFactory.getLogger(DynamicSqlExecutor.class);

    private final SqlSessionTemplate sqlSessionTemplate;
    private final DynamicSqlRegistry registry;
    private final DynamicQueryTemplate dynamicQueryTemplate;

    public DynamicSqlExecutor(SqlSessionTemplate sqlSessionTemplate) {
        this(sqlSessionTemplate, null, null);
    }

    public DynamicSqlExecutor(SqlSessionTemplate sqlSessionTemplate, DynamicSqlRegistry registry) {
        this(sqlSessionTemplate, registry, null);
    }

    public DynamicSqlExecutor(SqlSessionTemplate sqlSessionTemplate, DynamicSqlRegistry registry, DynamicQueryTemplate dynamicQueryTemplate) {
        this.sqlSessionTemplate = Objects.requireNonNull(sqlSessionTemplate, "SqlSessionTemplate must not be null");
        this.registry = registry;
        this.dynamicQueryTemplate = dynamicQueryTemplate != null
                ? dynamicQueryTemplate
                : new DynamicQueryTemplate(sqlSessionTemplate, registry);
    }

    public SqlSessionTemplate getSqlSessionTemplate() {
        return sqlSessionTemplate;
    }

    public DynamicSqlRegistry getRegistry() {
        return registry;
    }

    public DynamicQueryTemplate getDynamicQueryTemplate() {
        return dynamicQueryTemplate;
    }

    /**
     * 执行无参单条查询并默认返回 Map 结构
     *
     * @param statementId 语句唯一标识
     * @return 查询结果 Map，无数据时返回 null
     */
    public Map<String, Object> selectOne(String statementId) {
        return selectOne(statementId, null);
    }

    /**
     * 执行单条查询并默认返回 Map 结构
     *
     * @param statementId 语句唯一标识
     * @param params      查询入参（支持 Map 或 JavaBean）
     * @return 查询结果 Map，无数据时返回 null
     */
    public Map<String, Object> selectOne(String statementId, Object params) {
        return selectOne(statementId, params, Map.class);
    }

    /**
     * 执行单条查询并强类型映射为指定 Class 结果
     *
     * @param statementId 语句唯一标识
     * @param params      查询入参（支持 Map 或 JavaBean，若为 DynamicQueryRequest 则自动委派动态查询模板）
     * @param resultType  目标类型 Class
     * @param <T>         目标泛型
     * @return 映射后的强类型实体或 VO，无数据时返回 null
     */
    @SuppressWarnings("unchecked")
    public <T> T selectOne(String statementId, Object params, Class<T> resultType) {
        checkStatementCommandType(statementId, SqlCommandType.SELECT);
        if (params instanceof DynamicQueryRequest request) {
            return dynamicQueryTemplate.selectOne(statementId, request, resultType);
        }
        Object raw = sqlSessionTemplate.selectOne(statementId, params);
        if (raw == null) {
            return null;
        }
        return convertResult(raw, resultType);
    }

    /**
     * 执行单条查询并控制多条匹配时的异常处理策略
     *
     * @param statementId 语句唯一标识
     * @param params      查询入参
     * @param resultType  目标类型 Class
     * @param throwEx     为 true 时若匹配多条记录抛出 TooManyResultsException；为 false 时安全返回首条记录
     * @param <T>         目标泛型
     * @return 映射后的强类型实体或 VO，无数据时返回 null
     */
    public <T> T selectOne(String statementId, Object params, Class<T> resultType, boolean throwEx) {
        if (throwEx) {
            return selectOne(statementId, params, resultType);
        }
        checkStatementCommandType(statementId, SqlCommandType.SELECT);
        if (params instanceof DynamicQueryRequest request) {
            return dynamicQueryTemplate.selectOne(statementId, request, resultType);
        }
        List<T> list = selectList(statementId, params, resultType);
        return (list != null && !list.isEmpty()) ? list.get(0) : null;
    }

    /**
     * 基于结构化请求执行单条动态查询并映射为强类型 VO
     *
     * @param statementId 语句唯一标识
     * @param request     动态查询请求
     * @param resultType  目标类型 Class
     * @param <T>         目标泛型
     * @return 映射后的强类型 VO，无记录时返回 null
     */
    public <T> T selectOne(String statementId, DynamicQueryRequest request, Class<T> resultType) {
        checkStatementCommandType(statementId, SqlCommandType.SELECT);
        return dynamicQueryTemplate.selectOne(statementId, request, resultType);
    }

    /**
     * 基于结构化请求执行单条动态查询并默认返回 Map 结构
     *
     * @param statementId 语句唯一标识
     * @param request     动态查询请求
     * @return 查询结果 Map，无记录时返回 null
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> selectOne(String statementId, DynamicQueryRequest request) {
        return (Map<String, Object>) selectOne(statementId, request, Map.class);
    }

    /**
     * 基于业务查询 DTO 执行单条动态查询并映射为强类型 VO
     *
     * @param statementId 语句唯一标识
     * @param queryDto    业务查询 DTO
     * @param resultType  目标类型 Class
     * @param <T>         目标泛型
     * @return 映射后的强类型 VO，无记录时返回 null
     */
    public <T> T selectOneDynamic(String statementId, Object queryDto, Class<T> resultType) {
        checkStatementCommandType(statementId, SqlCommandType.SELECT);
        return dynamicQueryTemplate.selectOne(statementId, queryDto, resultType);
    }

    /**
     * 基于业务查询 DTO 执行单条动态查询并默认返回 Map 结构
     *
     * @param statementId 语句唯一标识
     * @param queryDto    业务查询 DTO
     * @return 查询结果 Map，无记录时返回 null
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> selectOneDynamic(String statementId, Object queryDto) {
        return (Map<String, Object>) selectOneDynamic(statementId, queryDto, Map.class);
    }

    /**
     * 执行无参批量查询并默认返回 List&lt;Map&gt; 结构
     *
     * @param statementId 语句唯一标识
     * @return 列表结果，无匹配时保底返回空 List
     */
    public List<Map<String, Object>> selectList(String statementId) {
        return selectList(statementId, null);
    }

    /**
     * 执行批量查询并默认返回 List&lt;Map&gt; 结构
     *
     * @param statementId 语句唯一标识
     * @param params      查询入参
     * @return 列表结果，无匹配时保底返回空 List，严禁返回 null
     */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> selectList(String statementId, Object params) {
        List<Map> list = selectList(statementId, params, Map.class);
        return (List<Map<String, Object>>) (List<?>) list;
    }

    /**
     * 执行批量查询并强类型映射为 List&lt;T&gt;
     *
     * @param statementId 语句唯一标识
     * @param params      查询入参（若为 DynamicQueryRequest 则自动委派动态查询模板）
     * @param resultType  目标实体或 VO 类型 Class
     * @param <T>         目标泛型
     * @return 列表结果，无匹配时保底返回空 List，严禁返回 null
     */
    @SuppressWarnings("unchecked")
    public <T> List<T> selectList(String statementId, Object params, Class<T> resultType) {
        checkStatementCommandType(statementId, SqlCommandType.SELECT);
        if (params instanceof DynamicQueryRequest request) {
            return dynamicQueryTemplate.selectList(statementId, request, resultType);
        }
        List<?> rawList = sqlSessionTemplate.selectList(statementId, params);
        if (rawList == null || rawList.isEmpty()) {
            return Collections.emptyList();
        }
        if (resultType == null || resultType == Map.class || resultType == Object.class) {
            return (List<T>) rawList;
        }
        return rawList.stream()
                .map(item -> convertResult(item, resultType))
                .toList();
    }

    /**
     * 基于结构化请求执行批量动态查询并强类型映射为 List&lt;T&gt;
     *
     * @param statementId 语句唯一标识
     * @param request     动态查询请求
     * @param resultType  目标实体或 VO 类型 Class
     * @param <T>         目标泛型
     * @return 列表结果，无匹配时保底返回空 List，严禁返回 null
     */
    public <T> List<T> selectList(String statementId, DynamicQueryRequest request, Class<T> resultType) {
        checkStatementCommandType(statementId, SqlCommandType.SELECT);
        return dynamicQueryTemplate.selectList(statementId, request, resultType);
    }

    /**
     * 基于结构化请求执行批量动态查询并默认返回 List&lt;Map&gt; 结构
     *
     * @param statementId 语句唯一标识
     * @param request     动态查询请求
     * @return 列表结果，无匹配时保底返回空 List，严禁返回 null
     */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> selectList(String statementId, DynamicQueryRequest request) {
        List<Map> list = selectList(statementId, request, Map.class);
        return (List<Map<String, Object>>) (List<?>) list;
    }

    /**
     * 基于业务查询 DTO 执行批量动态查询并强类型映射为 List&lt;T&gt;
     *
     * @param statementId 语句唯一标识
     * @param queryDto    业务查询 DTO
     * @param resultType  目标实体或 VO 类型 Class
     * @param <T>         目标泛型
     * @return 列表结果，无匹配时保底返回空 List，严禁返回 null
     */
    public <T> List<T> selectListDynamic(String statementId, Object queryDto, Class<T> resultType) {
        checkStatementCommandType(statementId, SqlCommandType.SELECT);
        return dynamicQueryTemplate.selectList(statementId, queryDto, resultType);
    }

    /**
     * 基于业务查询 DTO 执行批量动态查询并默认返回 List&lt;Map&gt; 结构
     *
     * @param statementId 语句唯一标识
     * @param queryDto    业务查询 DTO
     * @return 列表结果，无匹配时保底返回空 List，严禁返回 null
     */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> selectListDynamic(String statementId, Object queryDto) {
        List<Map> list = selectListDynamic(statementId, queryDto, Map.class);
        return (List<Map<String, Object>>) (List<?>) list;
    }

    /**
     * 执行查询并按指定键属性构建键值映射（Map）
     *
     * @param statementId 语句唯一标识
     * @param params      查询参数
     * @param mapKey      用作 Map Key 的属性或列名
     * @param <K>         键类型
     * @param <V>         值类型
     * @return 键值映射（无数据时保底返回空 Map）
     */
    public <K, V> Map<K, V> selectMap(String statementId, Object params, String mapKey) {
        Assert.hasText(mapKey, "mapKey must not be blank");
        checkStatementCommandType(statementId, SqlCommandType.SELECT);
        Map<K, V> result = sqlSessionTemplate.selectMap(statementId, params, mapKey);
        return result != null ? result : Collections.emptyMap();
    }

    /**
     * 执行流式游标查询（需在事务上下文内打开并在 try-with-resources 中确定性关闭）
     *
     * @param statementId 语句唯一标识
     * @param params      查询参数
     * @param <T>         行对象类型
     * @return MyBatis 原生流式游标
     */
    public <T> Cursor<T> selectCursor(String statementId, Object params) {
        checkStatementCommandType(statementId, SqlCommandType.SELECT);
        return sqlSessionTemplate.selectCursor(statementId, params);
    }

    /**
     * 执行 DML 增删改操作并返回物理受影响行数（严格拒绝 SELECT 语句误调用）
     *
     * @param statementId 语句唯一标识
     * @param params      参数
     * @return 受影响行数
     */
    public int executeDml(String statementId, Object params) {
        MappedStatement ms = checkStatementCommandType(statementId,
                SqlCommandType.INSERT, SqlCommandType.UPDATE, SqlCommandType.DELETE);
        SqlCommandType commandType = ms.getSqlCommandType();
        return switch (commandType) {
            case INSERT -> sqlSessionTemplate.insert(statementId, params);
            case DELETE -> sqlSessionTemplate.delete(statementId, params);
            default -> sqlSessionTemplate.update(statementId, params);
        };
    }

    /**
     * 编程式执行动态 INSERT 语句（强校验语句命令类型为 INSERT）
     *
     * @param statementId 动态 SQL 唯一标识
     * @param params      执行参数
     * @return 影响的数据库行数
     */
    public int insert(String statementId, Object params) {
        checkStatementCommandType(statementId, SqlCommandType.INSERT);
        return sqlSessionTemplate.insert(statementId, params);
    }

    /**
     * 编程式执行动态 UPDATE 语句（强校验语句命令类型为 UPDATE）
     *
     * @param statementId 动态 SQL 唯一标识
     * @param params      执行参数
     * @return 影响的数据库行数
     */
    public int update(String statementId, Object params) {
        checkStatementCommandType(statementId, SqlCommandType.UPDATE);
        return sqlSessionTemplate.update(statementId, params);
    }

    /**
     * 编程式执行动态 DELETE 语句（强校验语句命令类型为 DELETE）
     *
     * @param statementId 动态 SQL 唯一标识
     * @param params      执行参数
     * @return 影响的数据库行数
     */
    public int delete(String statementId, Object params) {
        checkStatementCommandType(statementId, SqlCommandType.DELETE);
        return sqlSessionTemplate.delete(statementId, params);
    }

    /**
     * 执行记录数统计（无附加条件）
     *
     * @param statementId 语句唯一标识
     * @return 匹配记录总数
     */
    public long count(String statementId) {
        checkStatementCommandType(statementId, SqlCommandType.SELECT);
        return count(statementId, new DynamicQueryRequest());
    }

    /**
     * 基于结构化请求执行动态记录数统计
     *
     * @param statementId 语句唯一标识
     * @param request     动态查询请求
     * @return 匹配记录总数
     */
    public long count(String statementId, DynamicQueryRequest request) {
        checkStatementCommandType(statementId, SqlCommandType.SELECT);
        return dynamicQueryTemplate.count(statementId, request);
    }

    /**
     * 基于查询入参执行记录数统计（支持 DynamicQueryRequest 或业务 DTO）
     *
     * @param statementId 语句唯一标识
     * @param queryDto    查询参数或业务 DTO
     * @return 匹配记录总数
     */
    public long count(String statementId, Object queryDto) {
        checkStatementCommandType(statementId, SqlCommandType.SELECT);
        if (queryDto instanceof DynamicQueryRequest request) {
            return dynamicQueryTemplate.count(statementId, request);
        }
        return dynamicQueryTemplate.count(statementId, queryDto);
    }

    /**
     * 基于业务查询 DTO 显式执行动态记录数统计
     *
     * @param statementId 语句唯一标识
     * @param queryDto    业务查询 DTO
     * @return 匹配记录总数
     */
    public long countDynamic(String statementId, Object queryDto) {
        checkStatementCommandType(statementId, SqlCommandType.SELECT);
        return dynamicQueryTemplate.count(statementId, queryDto);
    }

    /**
     * 基于结构化动态查询请求执行存在性探测（底层通过单页 LIMIT 1 短路，不触发全表 COUNT）
     *
     * @param statementId 已注册的语句标识
     * @param request     动态查询请求
     * @return 若存在至少一条匹配记录返回 true，否则返回 false
     */
    public boolean exists(String statementId, DynamicQueryRequest request) {
        checkStatementCommandType(statementId, SqlCommandType.SELECT);
        return dynamicQueryTemplate.exists(statementId, request);
    }

    /**
     * 基于结构化动态查询请求与额外命名参数执行存在性探测
     *
     * @param statementId 已注册的语句标识
     * @param request     动态查询请求（可为 null）
     * @param extraParams 额外命名绑定参数（供 SQL 模板中的 #{key} 或条件判断使用，可为 null）
     * @return 若存在至少一条匹配记录返回 true，否则返回 false
     */
    public boolean exists(String statementId, DynamicQueryRequest request, Map<String, Object> extraParams) {
        checkStatementCommandType(statementId, SqlCommandType.SELECT);
        return dynamicQueryTemplate.exists(statementId, request, extraParams);
    }

    /**
     * 基于普通查询 DTO（支持 @QueryField 注解或同名属性）执行存在性探测
     *
     * @param statementId 已注册的语句标识
     * @param queryDto    业务查询 DTO
     * @return 若存在至少一条匹配记录返回 true，否则返回 false
     */
    public boolean existsDynamic(String statementId, Object queryDto) {
        checkStatementCommandType(statementId, SqlCommandType.SELECT);
        return dynamicQueryTemplate.exists(statementId, queryDto);
    }

    /**
     * 基于普通查询 DTO 与额外命名参数执行存在性探测
     *
     * @param statementId 已注册的语句标识
     * @param queryDto    业务查询 DTO（可为 null）
     * @param extraParams 额外命名绑定参数（供 SQL 模板中的 #{key} 或条件判断使用，可为 null）
     * @return 若存在至少一条匹配记录返回 true，否则返回 false
     */
    public boolean existsDynamic(String statementId, Object queryDto, Map<String, Object> extraParams) {
        checkStatementCommandType(statementId, SqlCommandType.SELECT);
        return dynamicQueryTemplate.exists(statementId, queryDto, extraParams);
    }

    /**
     * 深度融合 ADR-0010 分页契约的通用动态流式分页查询
     * 底层自动驱动 MyBatis-Plus 物理方言分页插件完成 count 统计与 limit 分页截取，并对排序列执行白名单过滤后转换为 PageResult&lt;T&gt;
     *
     * @param statementId 语句唯一标识
     * @param params      业务查询参数
     * @param pageQuery   业务传输层分页入参
     * @param resultType  目标结果类型 Class
     * @param <T>         目标泛型
     * @return 符合标准契约的前端分页结果 PageResult&lt;T&gt;
     */
    public <T> PageResult<T> selectPage(String statementId, Object params, PageQuery pageQuery, Class<T> resultType) {
        checkStatementCommandType(statementId, SqlCommandType.SELECT);
        Page<T> mpPage = buildSafePage(statementId, pageQuery, resultType);

        Map<String, Object> paramMap = wrapPageParams(params, mpPage);
        List<?> records = sqlSessionTemplate.selectList(statementId, paramMap);

        // 防御性保障：无论插件是否已直接回写 records，均执行强类型转换与保底装配
        if (mpPage.getRecords() == null || mpPage.getRecords().isEmpty()) {
            if (records != null && !records.isEmpty()) {
                List<T> converted = records.stream()
                        .map(r -> convertResult(r, resultType))
                        .toList();
                mpPage.setRecords(converted);
            } else {
                mpPage.setRecords(Collections.emptyList());
            }
        } else {
            List<T> converted = mpPage.getRecords().stream()
                    .map(r -> convertResult(r, resultType))
                    .toList();
            mpPage.setRecords(converted);
        }

        return PageUtil.toPageResult(mpPage);
    }

    /**
     * 深度融合 ADR-0010 分页契约的通用动态流式分页查询（默认返回 Map 结构）
     *
     * @param statementId 语句唯一标识
     * @param params      业务查询参数
     * @param pageQuery   业务传输层分页入参
     * @return 符合标准契约的前端分页结果 PageResult&lt;Map&lt;String, Object&gt;&gt;
     */
    @SuppressWarnings("unchecked")
    public PageResult<Map<String, Object>> selectPage(String statementId, Object params, PageQuery pageQuery) {
        PageResult<Map> result = selectPage(statementId, params, pageQuery, Map.class);
        return (PageResult<Map<String, Object>>) (PageResult<?>) result;
    }

    /**
     * 基于结构化请求执行动态流式分页查询并投影为强类型 VO
     * 自动完成多表 AST 投影别名自愈、${ew.customSqlSegment} 绑定与 JSqlParser AST 自适应追加
     *
     * @param statementId 语句唯一标识
     * @param request     动态查询请求（包含 filters、orders、pageNum、pageSize 等）
     * @param resultType  目标 VO 类型 Class
     * @param <T>         目标泛型
     * @return 分页结果 PageResult&lt;T&gt;
     */
    public <T> PageResult<T> selectPage(String statementId, DynamicQueryRequest request, Class<T> resultType) {
        checkStatementCommandType(statementId, SqlCommandType.SELECT);
        return dynamicQueryTemplate.selectPage(statementId, request, resultType);
    }

    /**
     * 基于结构化请求执行动态流式分页查询并默认返回 Map 结构
     *
     * @param statementId 语句唯一标识
     * @param request     动态查询请求
     * @return 分页结果 PageResult&lt;Map&lt;String, Object&gt;&gt;
     */
    @SuppressWarnings("unchecked")
    public PageResult<Map<String, Object>> selectPage(String statementId, DynamicQueryRequest request) {
        PageResult<Map> result = selectPage(statementId, request, Map.class);
        return (PageResult<Map<String, Object>>) (PageResult<?>) result;
    }

    /**
     * 基于业务查询 DTO（支持 @QueryField 或继承 PageQuery）执行动态流式分页查询并投影为强类型 VO
     *
     * @param statementId 语句唯一标识
     * @param queryDto    业务查询 DTO
     * @param resultType  目标 VO 类型 Class
     * @param <T>         目标泛型
     * @return 分页结果 PageResult&lt;T&gt;
     */
    public <T> PageResult<T> selectPage(String statementId, Object queryDto, Class<T> resultType) {
        checkStatementCommandType(statementId, SqlCommandType.SELECT);
        if (queryDto instanceof DynamicQueryRequest request) {
            return selectPage(statementId, request, resultType);
        }
        return dynamicQueryTemplate.selectPage(statementId, queryDto, resultType);
    }

    /**
     * 基于业务查询 DTO 执行动态流式分页查询并默认返回 Map 结构
     *
     * @param statementId 语句唯一标识
     * @param queryDto    业务查询 DTO
     * @return 分页结果 PageResult&lt;Map&lt;String, Object&gt;&gt;
     */
    @SuppressWarnings("unchecked")
    public PageResult<Map<String, Object>> selectPage(String statementId, Object queryDto) {
        PageResult<Map> result = selectPage(statementId, queryDto, Map.class);
        return (PageResult<Map<String, Object>>) (PageResult<?>) result;
    }

    /**
     * 构建带安全排序白名单过滤的物理分页对象，严防外部未受控排序字段绕过白名单注入或探测敏感列
     */
    private <T> Page<T> buildSafePage(String statementId, PageQuery pageQuery, Class<T> resultType) {
        if (pageQuery == null || pageQuery.getSorts() == null || pageQuery.getSorts().isEmpty()) {
            return PageUtil.toUnsortedPage(pageQuery);
        }
        if (resultType != null && resultType != Map.class && resultType != Object.class) {
            return PageUtil.toPage(pageQuery, resultType);
        }
        Page<T> page = PageUtil.toUnsortedPage(pageQuery);
        Map<String, String> projections = dynamicQueryTemplate.resolveProjections(statementId);
        if (projections.isEmpty()) {
            log.warn("动态 SQL [{}] 返回 Map/Object 且未提取到投影列白名单，已安全忽略外部排序参数", statementId);
            return page;
        }
        Set<String> seenColumns = new HashSet<>();
        int count = 0;
        for (SortItem sort : pageQuery.getSorts()) {
            if (sort == null || sort.getProperty() == null) {
                continue;
            }
            if (++count > PageQuery.MAX_SORTS) {
                break;
            }
            String prop = sort.getProperty().trim();
            if (!SortItem.isValidProperty(prop)) {
                continue;
            }
            String col = DynamicSqlProjectionResolver.findColumn(projections, prop);
            if (col == null || PageUtil.isSensitiveFieldName(prop) || PageUtil.isSensitiveFieldName(col)) {
                log.warn("动态 SQL [{}] 分页排序列 [{}] 未命中投影白名单或属于敏感字段，已安全忽略", statementId, prop);
                continue;
            }
            if (seenColumns.add(col.toLowerCase(Locale.ROOT))) {
                page.addOrder(sort.isAsc() ? OrderItem.asc(col) : OrderItem.desc(col));
            }
        }
        return page;
    }

    /**
     * 校验目标 statementId 是否已就绪且满足期望的 {@link SqlCommandType}
     */
    private MappedStatement checkStatementCommandType(String statementId, SqlCommandType... expectedTypes) {
        MappedStatement ms = resolveMappedStatement(statementId);
        SqlCommandType actual = ms.getSqlCommandType();
        if (expectedTypes != null && expectedTypes.length > 0) {
            for (SqlCommandType expected : expectedTypes) {
                if (actual == expected) {
                    return ms;
                }
            }
            throw new IllegalArgumentException("动态 SQL 语句 [" + statementId + "] 的命令类型为 " + actual
                    + "，不允许通过当前执行方法调用（允许类型: " + java.util.Arrays.toString(expectedTypes) + "）");
        }
        return ms;
    }

    /**
     * 解析并校验目标 statementId 是否已在持久层容器中就绪
     */
    private MappedStatement resolveMappedStatement(String statementId) {
        Assert.hasText(statementId, "statementId must not be blank");
        Configuration configuration = sqlSessionTemplate.getConfiguration();
        if (configuration.hasStatement(statementId, false)) {
            return configuration.getMappedStatement(statementId, false);
        }
        for (Object obj : configuration.getMappedStatements()) {
            if (obj instanceof MappedStatement ms && ms.getId().endsWith("." + statementId)) {
                return ms;
            }
        }
        throw new IllegalArgumentException("未找到已注册的动态 SQL 语句: [" + statementId + "]");
    }

    /**
     * 包装包含 MyBatis-Plus IPage 的联合查询参数 Map
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> wrapPageParams(Object params, Page<?> page) {
        Map<String, Object> map = new HashMap<>();
        if (params instanceof Map<?, ?> userMap) {
            userMap.forEach((k, v) -> map.put(String.valueOf(k), v));
        } else if (params != null) {
            try {
                Map<String, Object> beanMap = PersistenceJsonSupport.convertEntityToVo(params, Map.class);
                if (beanMap != null) {
                    map.putAll(beanMap);
                }
            } catch (Exception e) {
                log.debug("入参 POJO 转 Map 展开跳过，直接作为 param 载荷包装: {}", e.getMessage());
            }
            map.putIfAbsent("param", params);
            map.putIfAbsent("entity", params);
        }
        // 挂载分页对象，便于 ParameterUtils.findPage 智能嗅探
        map.put("page", page);
        return map;
    }

    /**
     * 将底层持久层原生查询结果流式转译为指定目标类型
     */
    private <T> T convertResult(Object raw, Class<T> resultType) {
        return DynamicSqlProjectionResolver.convertValueWithCamelSupport(raw, resultType);
    }
}
