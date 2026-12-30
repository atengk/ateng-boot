package io.github.atengk.boot.mybatisplus.dynamicquery;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.toolkit.Constants;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.model.PageResult;
import io.github.atengk.boot.mybatisplus.dynamicsql.DynamicSqlDefinition;
import io.github.atengk.boot.mybatisplus.dynamicsql.DynamicSqlRegistry;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.github.atengk.boot.mybatisplus.util.PageUtil;
import io.github.atengk.boot.mybatisplus.util.PersistenceJsonSupport;
import lombok.extern.slf4j.Slf4j;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.mapping.SqlSource;
import org.apache.ibatis.session.Configuration;
import org.mybatis.spring.SqlSessionTemplate;

import java.lang.reflect.Field;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 通用受管动态查询执行模板组件
 * 作为 Spring 单例 Bean 注入持久层容器，提供跨单表实体、Mapper XML 语句或外部动态 SQL 的全套强类型动态条件直出 API，
 * 内建物理分页、多表 AST 投影别名自愈、${ew.customSqlSegment} 原生绑定与 JSqlParser AST 自适应条件追加。
 *
 * @author Ateng
 * @since 2026-10-19
 */
@Slf4j
public class DynamicQueryTemplate {

    private final SqlSessionTemplate sqlSessionTemplate;
    private final DynamicSqlRegistry dynamicSqlRegistry;

    /**
     * StatementId 对应的原始 SQL 文本缓存
     */
    private final Map<String, String> statementSqlCache = new ConcurrentHashMap<>();

    /**
     * StatementId 对应的 AST 投影映射字典缓存
     */
    private final Map<String, Map<String, String>> projectionCache = new ConcurrentHashMap<>();

    /**
     * 实体类型对应的 Mapper 实例缓存
     */
    private final Map<Class<?>, BaseMapper<?>> entityMapperCache = new ConcurrentHashMap<>();

    /**
     * MappedStatements 反射字段句柄（用于解除 StrictMap 冲突安全注入自适应 Statement）
     */
    private final Field mappedStatementsField;

    /**
     * 匹配 MyBatis 动态 SQL {@code </where>} 闭合标签的预编译正则
     */
    private static final java.util.regex.Pattern CLOSE_WHERE_PATTERN =
            java.util.regex.Pattern.compile("(?i)</where>");

    /**
     * 匹配 ORDER BY 子句关键字的预编译正则
     */
    private static final java.util.regex.Pattern ORDER_BY_CLAUSE_PATTERN =
            java.util.regex.Pattern.compile("(?i)\\bORDER\\s+BY\\b");

    /**
     * 运行时动态自适应 Statement 注册锁（与 DynamicSqlRegistry 共享同一 ReentrantLock 串行化 Configuration 变更，杜绝虚拟线程 Carrier Pinning）
     */
    private final ReentrantLock adaptiveStatementLock;

    public DynamicQueryTemplate(SqlSessionTemplate sqlSessionTemplate) {
        this(sqlSessionTemplate, null);
    }

    public DynamicQueryTemplate(SqlSessionTemplate sqlSessionTemplate, DynamicSqlRegistry dynamicSqlRegistry) {
        this.sqlSessionTemplate = Objects.requireNonNull(sqlSessionTemplate, "SqlSessionTemplate 不能为 null");
        this.dynamicSqlRegistry = dynamicSqlRegistry;
        this.adaptiveStatementLock = (dynamicSqlRegistry != null) ? dynamicSqlRegistry.getRegistryLock() : new ReentrantLock();
        this.mappedStatementsField = resolveMappedStatementsField(sqlSessionTemplate.getConfiguration());
        if (dynamicSqlRegistry != null) {
            dynamicSqlRegistry.addStatementChangeListener(this::invalidateCache);
        }
    }

    public SqlSessionTemplate getSqlSessionTemplate() {
        return sqlSessionTemplate;
    }

    public DynamicSqlRegistry getDynamicSqlRegistry() {
        return dynamicSqlRegistry;
    }

    // ==========================================
    // 1. 基于 StatementId 的多表 XML / 外部 SQL 查询
    // ==========================================

    /**
     * 基于 StatementId 与结构化请求执行多表联表分页查询并投影为 VO
     *
     * @param statementName 语句名称（支持短方法名或全限定 statementId）
     * @param request       动态查询请求
     * @param voClass       目标 VO 类型
     * @param <V>           目标 VO 泛型
     * @return 分页结果 PageResult<V>
     */
    public <V> PageResult<V> selectPage(String statementName, DynamicQueryRequest request, Class<V> voClass) {
        Objects.requireNonNull(statementName, "statementName 不能为 null");
        Objects.requireNonNull(voClass, "目标类型 voClass 不能为 null");
        if (request == null) {
            return PageResult.empty();
        }

        String statementId = findStatementId(statementName);
        Map<String, String> mapping = resolveProjections(statementId);
        QueryWrapper<V> wrapper = DynamicQueryHelper.buildWrapper(request, voClass, mapping);

        Page<V> page = PageUtil.toUnsortedPage(request);
        Map<String, Object> paramMap = new HashMap<>();
        paramMap.put("page", page);
        paramMap.put(Constants.WRAPPER, wrapper);
        paramMap.put("ew", wrapper);

        String targetStatementId = prepareTargetStatement(statementId);
        List<?> rawList = sqlSessionTemplate.selectList(targetStatementId, paramMap);
        List<V> voList = convertList(rawList, voClass);
        page.setRecords(voList);
        return PageUtil.toPageResult(page);
    }

    /**
     * 基于 StatementId 与普通查询 DTO 执行多表联表分页查询并投影为 VO
     *
     * @param statementName 语句名称
     * @param queryDto      业务查询 DTO
     * @param voClass       目标 VO 类型
     * @param <V>           目标 VO 泛型
     * @return 分页结果 PageResult<V>
     */
    public <V> PageResult<V> selectPage(String statementName, Object queryDto, Class<V> voClass) {
        if (queryDto instanceof DynamicQueryRequest request) {
            return selectPage(statementName, request, voClass);
        }
        Objects.requireNonNull(statementName, "statementName 不能为 null");
        Objects.requireNonNull(voClass, "目标类型 voClass 不能为 null");
        if (queryDto == null) {
            return PageResult.empty();
        }

        String statementId = findStatementId(statementName);
        Map<String, String> mapping = resolveProjections(statementId);
        QueryWrapper<V> wrapper = DynamicQueryHelper.buildWrapper(queryDto, voClass, mapping);

        Page<V> page = (queryDto instanceof io.github.atengk.boot.core.model.PageQuery pq)
                ? PageUtil.toUnsortedPage(pq)
                : PageUtil.toUnsortedPage(null);
        Map<String, Object> paramMap = new HashMap<>();
        paramMap.put("page", page);
        paramMap.put(Constants.WRAPPER, wrapper);
        paramMap.put("ew", wrapper);

        String targetStatementId = prepareTargetStatement(statementId);
        List<?> rawList = sqlSessionTemplate.selectList(targetStatementId, paramMap);
        List<V> voList = convertList(rawList, voClass);
        page.setRecords(voList);
        return PageUtil.toPageResult(page);
    }

    /**
     * 基于 StatementId 与结构化请求执行列表查询并投影为 VO
     *
     * @param statementName 语句名称
     * @param request       动态查询请求
     * @param voClass       目标 VO 类型
     * @param <V>           目标 VO 泛型
     * @return 列表结果，无记录时返回空集合
     */
    public <V> List<V> selectList(String statementName, DynamicQueryRequest request, Class<V> voClass) {
        Objects.requireNonNull(statementName, "statementName 不能为 null");
        Objects.requireNonNull(voClass, "目标类型 voClass 不能为 null");
        if (request == null) {
            return Collections.emptyList();
        }

        String statementId = findStatementId(statementName);
        Map<String, String> mapping = resolveProjections(statementId);
        QueryWrapper<V> wrapper = DynamicQueryHelper.buildWrapper(request, voClass, mapping);

        Map<String, Object> paramMap = new HashMap<>();
        paramMap.put(Constants.WRAPPER, wrapper);
        paramMap.put("ew", wrapper);

        String targetStatementId = prepareTargetStatement(statementId);
        List<?> rawList = sqlSessionTemplate.selectList(targetStatementId, paramMap);
        return convertList(rawList, voClass);
    }

    /**
     * 基于 StatementId 与普通查询 DTO 执行列表查询并投影为 VO
     *
     * @param statementName 语句名称
     * @param queryDto      业务查询 DTO
     * @param voClass       目标 VO 类型
     * @param <V>           目标 VO 泛型
     * @return 列表结果
     */
    public <V> List<V> selectList(String statementName, Object queryDto, Class<V> voClass) {
        if (queryDto instanceof DynamicQueryRequest request) {
            return selectList(statementName, request, voClass);
        }
        Objects.requireNonNull(statementName, "statementName 不能为 null");
        Objects.requireNonNull(voClass, "目标类型 voClass 不能为 null");
        if (queryDto == null) {
            return Collections.emptyList();
        }

        String statementId = findStatementId(statementName);
        Map<String, String> mapping = resolveProjections(statementId);
        QueryWrapper<V> wrapper = DynamicQueryHelper.buildWrapper(queryDto, voClass, mapping);

        Map<String, Object> paramMap = new HashMap<>();
        paramMap.put(Constants.WRAPPER, wrapper);
        paramMap.put("ew", wrapper);

        String targetStatementId = prepareTargetStatement(statementId);
        List<?> rawList = sqlSessionTemplate.selectList(targetStatementId, paramMap);
        return convertList(rawList, voClass);
    }

    /**
     * 基于 StatementId 执行单条查询并投影为 VO（底层携带单页 Page(1, 1, false) 防大表全量拉取）
     *
     * @param statementName 语句名称
     * @param request       动态查询请求
     * @param voClass       目标 VO 类型
     * @param <V>           目标 VO 泛型
     * @return 映射后的强类型 VO，无记录时返回 null
     */
    public <V> V selectOne(String statementName, DynamicQueryRequest request, Class<V> voClass) {
        Objects.requireNonNull(statementName, "statementName 不能为 null");
        Objects.requireNonNull(voClass, "目标类型 voClass 不能为 null");
        if (request == null) {
            return null;
        }
        String statementId = findStatementId(statementName);
        Map<String, String> mapping = resolveProjections(statementId);
        QueryWrapper<V> wrapper = DynamicQueryHelper.buildWrapper(request, voClass, mapping);
        return executeSelectOneStatement(statementId, wrapper, voClass);
    }

    /**
     * 基于 StatementId 与 DTO 执行单条查询并投影为 VO（底层携带单页 Page(1, 1, false) 防大表全量拉取）
     *
     * @param statementName 语句名称
     * @param queryDto      业务查询 DTO
     * @param voClass       目标 VO 类型
     * @param <V>           目标 VO 泛型
     * @return 映射后的强类型 VO，无记录时返回 null
     */
    public <V> V selectOne(String statementName, Object queryDto, Class<V> voClass) {
        if (queryDto instanceof DynamicQueryRequest request) {
            return selectOne(statementName, request, voClass);
        }
        Objects.requireNonNull(statementName, "statementName 不能为 null");
        Objects.requireNonNull(voClass, "目标类型 voClass 不能为 null");
        if (queryDto == null) {
            return null;
        }
        String statementId = findStatementId(statementName);
        Map<String, String> mapping = resolveProjections(statementId);
        QueryWrapper<V> wrapper = DynamicQueryHelper.buildWrapper(queryDto, voClass, mapping);
        return executeSelectOneStatement(statementId, wrapper, voClass);
    }

    private <V> V executeSelectOneStatement(String statementId, QueryWrapper<V> wrapper, Class<V> voClass) {
        Page<V> page = new Page<>(1, 1, false);
        Map<String, Object> paramMap = new HashMap<>(4);
        paramMap.put("page", page);
        paramMap.put(Constants.WRAPPER, wrapper);
        paramMap.put("ew", wrapper);

        String targetStatementId = prepareTargetStatement(statementId);
        List<?> rawList = sqlSessionTemplate.selectList(targetStatementId, paramMap);
        if (rawList == null || rawList.isEmpty()) {
            return null;
        }
        return DynamicSqlProjectionResolver.convertValueWithCamelSupport(rawList.get(0), voClass);
    }

    /**
     * 基于 StatementId 执行记录数统计
     *
     * @param statementName 语句名称
     * @param request       动态查询请求
     * @return 匹配记录总数
     */
    public long count(String statementName, DynamicQueryRequest request) {
        Objects.requireNonNull(statementName, "statementName 不能为 null");
        if (request == null) {
            return 0L;
        }
        String statementId = findStatementId(statementName);
        Map<String, String> mapping = resolveProjections(statementId);
        QueryWrapper<?> wrapper = DynamicQueryHelper.buildWrapper(request, mapping);
        return executeCountWithWrapper(statementId, wrapper);
    }

    /**
     * 基于 StatementId 与 DTO 执行记录数统计
     *
     * @param statementName 语句名称
     * @param queryDto      业务查询 DTO
     * @return 匹配记录总数
     */
    public long count(String statementName, Object queryDto) {
        if (queryDto instanceof DynamicQueryRequest request) {
            return count(statementName, request);
        }
        Objects.requireNonNull(statementName, "statementName 不能为 null");
        if (queryDto == null) {
            return 0L;
        }
        String statementId = findStatementId(statementName);
        Map<String, String> mapping = resolveProjections(statementId);
        QueryWrapper<?> wrapper = DynamicQueryHelper.buildWrapper(queryDto, mapping);
        return executeCountWithWrapper(statementId, wrapper);
    }

    /**
     * 基于 StatementId 与结构化请求执行存在性判断（基于单页 Page(1, 1, false) 实施物理短路）
     *
     * @param statementName 语句名称（支持短方法名或全限定 statementId）
     * @param request       动态查询请求
     * @return 若存在至少一条满足条件的记录则返回 true，否则返回 false
     */
    public boolean exists(String statementName, DynamicQueryRequest request) {
        return exists(statementName, request, null);
    }

    /**
     * 基于 StatementId、结构化请求与额外命名绑定参数执行存在性探测（单页 LIMIT 1 短路，不触发全表 COUNT）
     *
     * @param statementName 语句名称（支持短方法名或全限定 statementId）
     * @param request       动态查询请求（可为 null，仅依赖 extraParams 时亦可执行）
     * @param extraParams   额外命名绑定参数（供 #{key} 或动态 SQL 条件标签读取，可为 null）
     * @return 若存在至少一条满足条件的记录则返回 true，否则返回 false
     */
    public boolean exists(String statementName, DynamicQueryRequest request, Map<String, Object> extraParams) {
        return executeExists(statementName, request, extraParams);
    }

    /**
     * 基于 StatementId 与普通查询 DTO 执行存在性判断（基于单页 Page(1, 1, false) 实施物理短路）
     *
     * @param statementName 语句名称
     * @param queryDto      业务查询 DTO
     * @return 若存在至少一条满足条件的记录则返回 true，否则返回 false
     */
    public boolean exists(String statementName, Object queryDto) {
        return exists(statementName, queryDto, null);
    }

    /**
     * 基于 StatementId、普通查询 DTO 与额外命名绑定参数执行存在性探测（单页 LIMIT 1 短路）
     *
     * @param statementName 语句名称
     * @param queryDto      业务查询 DTO（可为 null，仅依赖 extraParams 时亦可执行）
     * @param extraParams   额外命名绑定参数（可为 null）
     * @return 若存在至少一条满足条件的记录则返回 true，否则返回 false
     */
    public boolean exists(String statementName, Object queryDto, Map<String, Object> extraParams) {
        return executeExists(statementName, queryDto, extraParams);
    }

    private boolean executeExists(String statementName, Object criteria, Map<String, Object> extraParams) {
        Objects.requireNonNull(statementName, "statementName 不能为 null");
        if (criteria == null && (extraParams == null || extraParams.isEmpty())) {
            return false;
        }
        String statementId = findStatementId(statementName);
        Map<String, String> projections = resolveProjections(statementId);
        QueryWrapper<?> wrapper;
        if (criteria instanceof DynamicQueryRequest request) {
            wrapper = DynamicQueryHelper.buildWrapper(request, projections);
        } else if (criteria != null) {
            wrapper = DynamicQueryHelper.buildWrapper(criteria, projections);
        } else {
            wrapper = new QueryWrapper<>();
        }
        return executeExistsWithWrapper(statementId, wrapper, extraParams);
    }

    private long executeCountWithWrapper(String statementId, QueryWrapper<?> wrapper) {
        Page<?> page = new Page<>(1, 1);
        Map<String, Object> paramMap = new HashMap<>();
        paramMap.put("page", page);
        paramMap.put(Constants.WRAPPER, wrapper);
        paramMap.put("ew", wrapper);

        String targetStatementId = prepareTargetStatement(statementId);
        List<?> list = sqlSessionTemplate.selectList(targetStatementId, paramMap);
        if (page.getTotal() > 0) {
            return page.getTotal();
        }
        return list != null ? list.size() : 0L;
    }

    private boolean executeExistsWithWrapper(String statementId, QueryWrapper<?> wrapper, Map<String, Object> extraParams) {
        Page<?> page = new Page<>(1, 1, false);
        Map<String, Object> paramMap = new HashMap<>();
        if (extraParams != null && !extraParams.isEmpty()) {
            paramMap.putAll(extraParams);
        }
        paramMap.put("page", page);
        paramMap.put(Constants.WRAPPER, wrapper);
        paramMap.put("ew", wrapper);

        String targetStatementId = prepareTargetStatement(statementId);
        List<?> list = sqlSessionTemplate.selectList(targetStatementId, paramMap);
        return list != null && !list.isEmpty();
    }

    // ==========================================
    // 2. 基于单表实体类型的直出查询
    // ==========================================

    /**
     * 基于单表实体类型执行动态分页查询并强类型投影为 VO
     *
     * @param request     动态查询请求
     * @param entityClass 目标持久化实体类型
     * @param voClass     目标 VO 类型
     * @param <V>         目标 VO 泛型
     * @return 分页结果 PageResult<V>
     */
    @SuppressWarnings("unchecked")
    public <V> PageResult<V> selectPage(DynamicQueryRequest request, Class<?> entityClass, Class<V> voClass) {
        Objects.requireNonNull(entityClass, "entityClass 不能为 null");
        Objects.requireNonNull(voClass, "voClass 不能为 null");
        if (request == null) {
            return PageResult.empty();
        }
        BaseMapper<Object> mapper = getEntityMapper((Class<Object>) entityClass);
        QueryWrapper<Object> wrapper = DynamicQueryHelper.buildWrapper(request, (Class<Object>) entityClass);
        Page<Object> page = PageUtil.toUnsortedPage(request);
        IPage<Object> resultPage = mapper.selectPage(page, wrapper);
        return PageUtil.toPageResult(resultPage, item -> PersistenceJsonSupport.convertEntityToVo(item, voClass));
    }

    /**
     * 基于单表实体类型执行动态分页查询并直接返回实体分页结果
     *
     * @param request     动态查询请求
     * @param entityClass 目标持久化实体类型
     * @param <T>         实体泛型
     * @return 实体分页结果 PageResult<T>
     */
    public <T> PageResult<T> selectPage(DynamicQueryRequest request, Class<T> entityClass) {
        Objects.requireNonNull(entityClass, "entityClass 不能为 null");
        if (request == null) {
            return PageResult.empty();
        }
        BaseMapper<T> mapper = getEntityMapper(entityClass);
        QueryWrapper<T> wrapper = DynamicQueryHelper.buildWrapper(request, entityClass);
        Page<T> page = PageUtil.toUnsortedPage(request);
        IPage<T> resultPage = mapper.selectPage(page, wrapper);
        return PageUtil.toPageResult(resultPage);
    }

    /**
     * 基于单表实体类型与 DTO 执行动态分页查询并投影为 VO
     *
     * @param queryDto    查询 DTO 对象
     * @param entityClass 目标持久化实体类型
     * @param voClass     目标 VO 类型
     * @param <V>         目标 VO 泛型
     * @return 分页结果 PageResult<V>
     */
    @SuppressWarnings("unchecked")
    public <V> PageResult<V> selectPage(Object queryDto, Class<?> entityClass, Class<V> voClass) {
        if (queryDto instanceof DynamicQueryRequest request) {
            return selectPage(request, entityClass, voClass);
        }
        Objects.requireNonNull(entityClass, "entityClass 不能为 null");
        Objects.requireNonNull(voClass, "voClass 不能为 null");
        if (queryDto == null) {
            return PageResult.empty();
        }
        BaseMapper<Object> mapper = getEntityMapper((Class<Object>) entityClass);
        QueryWrapper<Object> wrapper = DynamicQueryHelper.buildWrapper(queryDto, (Class<Object>) entityClass);
        Page<Object> page = (queryDto instanceof io.github.atengk.boot.core.model.PageQuery pq)
                ? PageUtil.toUnsortedPage(pq)
                : PageUtil.toUnsortedPage(null);
        IPage<Object> resultPage = mapper.selectPage(page, wrapper);
        return PageUtil.toPageResult(resultPage, item -> PersistenceJsonSupport.convertEntityToVo(item, voClass));
    }

    /**
     * 基于单表实体类型与 DTO 执行动态分页查询并直接返回实体
     *
     * @param queryDto    查询 DTO 对象
     * @param entityClass 目标持久化实体类型
     * @param <T>         实体泛型
     * @return 实体分页结果 PageResult<T>
     */
    public <T> PageResult<T> selectPage(Object queryDto, Class<T> entityClass) {
        if (queryDto instanceof DynamicQueryRequest request) {
            return selectPage(request, entityClass);
        }
        Objects.requireNonNull(entityClass, "entityClass 不能为 null");
        if (queryDto == null) {
            return PageResult.empty();
        }
        BaseMapper<T> mapper = getEntityMapper(entityClass);
        QueryWrapper<T> wrapper = DynamicQueryHelper.buildWrapper(queryDto, entityClass);
        Page<T> page = (queryDto instanceof io.github.atengk.boot.core.model.PageQuery pq)
                ? PageUtil.toUnsortedPage(pq)
                : PageUtil.toUnsortedPage(null);
        IPage<T> resultPage = mapper.selectPage(page, wrapper);
        return PageUtil.toPageResult(resultPage);
    }

    /**
     * 基于单表实体类型执行动态列表查询并投影为 VO
     *
     * @param request     动态查询请求
     * @param entityClass 目标实体类型
     * @param voClass     目标 VO 类型
     * @param <V>         目标 VO 泛型
     * @return 列表结果
     */
    @SuppressWarnings("unchecked")
    public <V> List<V> selectList(DynamicQueryRequest request, Class<?> entityClass, Class<V> voClass) {
        Objects.requireNonNull(entityClass, "entityClass 不能为 null");
        Objects.requireNonNull(voClass, "voClass 不能为 null");
        if (request == null) {
            return Collections.emptyList();
        }
        BaseMapper<Object> mapper = getEntityMapper((Class<Object>) entityClass);
        QueryWrapper<Object> wrapper = DynamicQueryHelper.buildWrapper(request, (Class<Object>) entityClass);
        List<Object> list = mapper.selectList(wrapper);
        return convertList(list, voClass);
    }

    /**
     * 基于单表实体类型执行动态列表查询并返回实体集合
     *
     * @param request     动态查询请求
     * @param entityClass 目标实体类型
     * @param <T>         实体泛型
     * @return 实体列表
     */
    public <T> List<T> selectList(DynamicQueryRequest request, Class<T> entityClass) {
        Objects.requireNonNull(entityClass, "entityClass 不能为 null");
        if (request == null) {
            return Collections.emptyList();
        }
        BaseMapper<T> mapper = getEntityMapper(entityClass);
        QueryWrapper<T> wrapper = DynamicQueryHelper.buildWrapper(request, entityClass);
        List<T> list = mapper.selectList(wrapper);
        return list != null ? list : Collections.emptyList();
    }

    /**
     * 基于单表实体类型与 DTO 执行动态列表查询并投影为 VO
     *
     * @param queryDto    查询 DTO 对象
     * @param entityClass 目标实体类型
     * @param voClass     目标 VO 类型
     * @param <V>         目标 VO 泛型
     * @return 列表结果
     */
    @SuppressWarnings("unchecked")
    public <V> List<V> selectList(Object queryDto, Class<?> entityClass, Class<V> voClass) {
        if (queryDto instanceof DynamicQueryRequest request) {
            return selectList(request, entityClass, voClass);
        }
        Objects.requireNonNull(entityClass, "entityClass 不能为 null");
        Objects.requireNonNull(voClass, "voClass 不能为 null");
        if (queryDto == null) {
            return Collections.emptyList();
        }
        BaseMapper<Object> mapper = getEntityMapper((Class<Object>) entityClass);
        QueryWrapper<Object> wrapper = DynamicQueryHelper.buildWrapper(queryDto, (Class<Object>) entityClass);
        List<Object> list = mapper.selectList(wrapper);
        return convertList(list, voClass);
    }

    /**
     * 基于单表实体类型与 DTO 执行动态列表查询并返回实体集合
     *
     * @param queryDto    查询 DTO 对象
     * @param entityClass 目标实体类型
     * @param <T>         实体泛型
     * @return 实体列表
     */
    public <T> List<T> selectList(Object queryDto, Class<T> entityClass) {
        if (queryDto instanceof DynamicQueryRequest request) {
            return selectList(request, entityClass);
        }
        Objects.requireNonNull(entityClass, "entityClass 不能为 null");
        if (queryDto == null) {
            return Collections.emptyList();
        }
        BaseMapper<T> mapper = getEntityMapper(entityClass);
        QueryWrapper<T> wrapper = DynamicQueryHelper.buildWrapper(queryDto, entityClass);
        List<T> list = mapper.selectList(wrapper);
        return list != null ? list : Collections.emptyList();
    }

    /**
     * 基于单表实体类型执行单条查询并投影为 VO（通过 Page(1, 1, false) 防大表全量拉取）
     *
     * @param request     动态查询请求
     * @param entityClass 目标实体类型
     * @param voClass     目标 VO 类型
     * @param <V>         目标 VO 泛型
     * @return VO 实例，无记录时返回 null
     */
    public <V> V selectOne(DynamicQueryRequest request, Class<?> entityClass, Class<V> voClass) {
        Objects.requireNonNull(voClass, "voClass 不能为 null");
        Object entity = selectOne(request, entityClass);
        return entity != null ? PersistenceJsonSupport.convertEntityToVo(entity, voClass) : null;
    }

    /**
     * 基于单表实体类型执行单条查询并返回实体（通过 Page(1, 1, false) 防大表全量拉取）
     *
     * @param request     动态查询请求
     * @param entityClass 目标实体类型
     * @param <T>         实体泛型
     * @return 实体实例，无记录时返回 null
     */
    public <T> T selectOne(DynamicQueryRequest request, Class<T> entityClass) {
        Objects.requireNonNull(entityClass, "entityClass 不能为 null");
        if (request == null) {
            return null;
        }
        BaseMapper<T> mapper = getEntityMapper(entityClass);
        QueryWrapper<T> wrapper = DynamicQueryHelper.buildWrapper(request, entityClass);
        Page<T> page = new Page<>(1, 1, false);
        IPage<T> resultPage = mapper.selectPage(page, wrapper);
        List<T> records = resultPage != null ? resultPage.getRecords() : null;
        return (records != null && !records.isEmpty()) ? records.get(0) : null;
    }

    /**
     * 基于单表实体类型与 DTO 执行单条查询并投影为 VO（通过 Page(1, 1, false) 防大表全量拉取）
     *
     * @param queryDto    查询 DTO 对象
     * @param entityClass 目标实体类型
     * @param voClass     目标 VO 类型
     * @param <V>         目标 VO 泛型
     * @return VO 实例，无记录时返回 null
     */
    public <V> V selectOne(Object queryDto, Class<?> entityClass, Class<V> voClass) {
        Objects.requireNonNull(voClass, "voClass 不能为 null");
        Object entity = selectOne(queryDto, entityClass);
        return entity != null ? PersistenceJsonSupport.convertEntityToVo(entity, voClass) : null;
    }

    /**
     * 基于单表实体类型与 DTO 执行单条查询并返回实体（通过 Page(1, 1, false) 防大表全量拉取）
     *
     * @param queryDto    查询 DTO 对象
     * @param entityClass 目标实体类型
     * @param <T>         实体泛型
     * @return 实体实例，无记录时返回 null
     */
    public <T> T selectOne(Object queryDto, Class<T> entityClass) {
        if (queryDto instanceof DynamicQueryRequest request) {
            return selectOne(request, entityClass);
        }
        Objects.requireNonNull(entityClass, "entityClass 不能为 null");
        if (queryDto == null) {
            return null;
        }
        BaseMapper<T> mapper = getEntityMapper(entityClass);
        QueryWrapper<T> wrapper = DynamicQueryHelper.buildWrapper(queryDto, entityClass);
        Page<T> page = new Page<>(1, 1, false);
        IPage<T> resultPage = mapper.selectPage(page, wrapper);
        List<T> records = resultPage != null ? resultPage.getRecords() : null;
        return (records != null && !records.isEmpty()) ? records.get(0) : null;
    }

    /**
     * 基于单表实体类型执行满足条件的记录数统计
     *
     * @param request     动态查询请求
     * @param entityClass 目标实体类型
     * @return 匹配记录总数
     */
    @SuppressWarnings({"rawtypes", "unchecked"})
    public long count(DynamicQueryRequest request, Class<?> entityClass) {
        Objects.requireNonNull(entityClass, "entityClass 不能为 null");
        BaseMapper mapper = getEntityMapper(entityClass);
        QueryWrapper wrapper = DynamicQueryHelper.buildWrapper(request, (Class) entityClass);
        Long count = mapper.selectCount((Wrapper) wrapper);
        return count != null ? count : 0L;
    }

    /**
     * 基于单表实体类型与 DTO 执行满足条件的记录数统计
     *
     * @param queryDto    查询 DTO 对象
     * @param entityClass 目标实体类型
     * @return 匹配记录总数
     */
    @SuppressWarnings({"rawtypes", "unchecked"})
    public long count(Object queryDto, Class<?> entityClass) {
        if (queryDto instanceof DynamicQueryRequest request) {
            return count(request, entityClass);
        }
        Objects.requireNonNull(entityClass, "entityClass 不能为 null");
        BaseMapper mapper = getEntityMapper(entityClass);
        QueryWrapper wrapper = DynamicQueryHelper.buildWrapper(queryDto, (Class) entityClass);
        Long count = mapper.selectCount((Wrapper) wrapper);
        return count != null ? count : 0L;
    }

    /**
     * 基于单表实体类型与结构化请求执行存在性判断（物理短路 LIMIT 1）
     *
     * @param request     动态查询请求
     * @param entityClass 目标实体类型
     * @return 若存在至少一条满足条件的记录则返回 true，否则返回 false
     */
    @SuppressWarnings({"rawtypes", "unchecked"})
    public boolean exists(DynamicQueryRequest request, Class<?> entityClass) {
        Objects.requireNonNull(entityClass, "entityClass 不能为 null");
        if (request == null) {
            return false;
        }
        BaseMapper mapper = getEntityMapper(entityClass);
        QueryWrapper wrapper = DynamicQueryHelper.buildWrapper(request, (Class) entityClass);
        return mapper.exists((Wrapper) wrapper);
    }

    /**
     * 基于单表实体类型与普通查询 DTO 执行存在性判断（物理短路 LIMIT 1）
     *
     * @param queryDto    业务查询 DTO
     * @param entityClass 目标实体类型
     * @return 若存在至少一条满足条件的记录则返回 true，否则返回 false
     */
    @SuppressWarnings({"rawtypes", "unchecked"})
    public boolean exists(Object queryDto, Class<?> entityClass) {
        if (queryDto instanceof DynamicQueryRequest request) {
            return exists(request, entityClass);
        }
        Objects.requireNonNull(entityClass, "entityClass 不能为 null");
        if (queryDto == null) {
            return false;
        }
        BaseMapper mapper = getEntityMapper(entityClass);
        QueryWrapper wrapper = DynamicQueryHelper.buildWrapper(queryDto, (Class) entityClass);
        return mapper.exists((Wrapper) wrapper);
    }

    // ==========================================
    // 3. 核心辅助方法与自适应 Statement 处理
    // ==========================================

    /**
     * 解析目标 StatementId 的多表 AST 投影映射字典
     *
     * @param statementId MyBatis 语句唯一标识
     * @return 投影字典（属性名 -> 物理表别名/列名）
     */
    public Map<String, String> resolveProjections(String statementId) {
        if (statementId == null || statementId.trim().isEmpty()) {
            return Collections.emptyMap();
        }
        String resolvedId = findStatementId(statementId);
        return projectionCache.computeIfAbsent(resolvedId, id -> {
            if (dynamicSqlRegistry != null) {
                DynamicSqlDefinition def = dynamicSqlRegistry.getDefinition(id);
                if (def != null && def.getProjections() != null && !def.getProjections().isEmpty()) {
                    return def.getProjections();
                }
            }
            String sql = resolveStatementSql(id);
            if (sql == null || sql.trim().isEmpty()) {
                return Collections.emptyMap();
            }
            return DynamicSqlProjectionResolver.resolveProjections(id, sql);
        });
    }

    /**
     * 清理目标 StatementId 的本地 AST 投影与 SQL 文本缓存（供动态脚本热加载或卸载联动）
     *
     * @param statementId 语句唯一标识
     */
    public void invalidateCache(String statementId) {
        if (statementId != null && !statementId.trim().isEmpty()) {
            String key = statementId.trim();
            projectionCache.remove(key);
            statementSqlCache.remove(key);
            DynamicSqlProjectionResolver.invalidate(key);
            safelyRemoveStatement(key + "$dynamicAdaptive");
            if (key.contains(".")) {
                String shortKey = key.substring(key.lastIndexOf('.') + 1);
                projectionCache.remove(shortKey);
                statementSqlCache.remove(shortKey);
                DynamicSqlProjectionResolver.invalidate(shortKey);
            }
        }
    }

    private void safelyRemoveStatement(String id) {
        if (mappedStatementsField == null) {
            return;
        }
        adaptiveStatementLock.lock();
        try {
            @SuppressWarnings("unchecked")
            Map<String, ?> map = (Map<String, ?>) mappedStatementsField.get(sqlSessionTemplate.getConfiguration());
            if (map != null) {
                map.remove(id);
                if (id.contains(".")) {
                    String shortName = id.substring(id.lastIndexOf('.') + 1);
                    Object existing = map.get(shortName);
                    if (existing instanceof MappedStatement existingMs && id.equals(existingMs.getId())) {
                        map.remove(shortName);
                    }
                }
            }
        } catch (Throwable e) {
            log.debug("反射移除 Statement [{}] 跳过: {}", id, e.getMessage());
        } finally {
            if (adaptiveStatementLock.isHeldByCurrentThread()) {
                adaptiveStatementLock.unlock();
            }
        }
    }

    /**
     * 提取 StatementId 对应的原始 SQL 文本（带缓存）
     */
    public String resolveStatementSql(String statementId) {
        if (statementId == null || statementId.trim().isEmpty()) {
            return "";
        }
        return statementSqlCache.computeIfAbsent(statementId.trim(), this::extractSqlFromStatement);
    }

    /**
     * 智能定位 StatementId（支持短方法名在全局 Statement 中模糊匹配）
     */
    public String findStatementId(String statementName) {
        if (statementName == null || statementName.trim().isEmpty()) {
            throw new IllegalArgumentException("statementName 不能为 null 或空字符串");
        }
        String name = statementName.trim();
        Configuration configuration = sqlSessionTemplate.getConfiguration();

        // 1. 若已经是精确匹配的全限定 StatementId（包含点号且存在），优先直接返回
        if (name.contains(".") && configuration.hasStatement(name)) {
            return name;
        }

        // 2. 遍历查找匹配全限定 StatementId（支持通过类名.方法名、内部类$类名.方法名、或纯方法名）
        for (String id : configuration.getMappedStatementNames()) {
            if (id.contains(".") && (id.equals(name) || id.endsWith("." + name) || id.endsWith("$" + name))) {
                return id;
            }
        }

        // 3. 回退检查 configuration 中是否有该语句
        if (configuration.hasStatement(name)) {
            return name;
        }
        return name;
    }

    /**
     * 判断目标 Statement 是否已原生支持动态 Wrapper 参数占位符
     */
    public boolean hasWrapperPlaceholder(String statementId) {
        Configuration configuration = sqlSessionTemplate.getConfiguration();
        if (!configuration.hasStatement(statementId)) {
            return false;
        }
        MappedStatement ms = configuration.getMappedStatement(statementId);
        try {
            QueryWrapper<Object> probe = new QueryWrapper<>();
            probe.eq("__DYNAMIC_PROBE_SENTINEL__", "1");
            Map<String, Object> probeParams = new HashMap<>();
            probeParams.put(Constants.WRAPPER, probe);
            probeParams.put("ew", probe);
            BoundSql boundSql = ms.getBoundSql(probeParams);
            String sql = boundSql.getSql();
            return sql != null && sql.contains("__DYNAMIC_PROBE_SENTINEL__");
        } catch (Throwable e) {
            return false;
        }
    }

    /**
     * 为目标 Statement 准备可执行的 statementId（自适应检测 ${ew.customSqlSegment}）
     */
    private String prepareTargetStatement(String statementId) {
        if (hasWrapperPlaceholder(statementId)) {
            return statementId;
        }
        String originalSql = resolveStatementSql(statementId);
        if (originalSql == null || originalSql.trim().isEmpty()) {
            return statementId;
        }
        // 未声明占位符：利用 JSqlParser 自动挂载自适应动态脚本并注册自适应 Statement
        return getOrCreateAdaptiveStatement(statementId, originalSql);
    }

    /**
     * 创建或复用自适应动态 Statement（JSqlParser AST 与顶层子句扫描自动条件追加）
     * <p>
     * 采用共享 {@link ReentrantLock} 双重检查锁替代 {@code synchronized}，杜绝 JDK 21+ 虚拟线程 Carrier Pinning（ADR-0029）。
     * 严格 Fail-Closed：当自适应改写或编译失败时立即抛出 {@link BusinessException}，严禁静默回退至未挂过滤条件的原始 Statement 造成全表数据泄露。
     * </p>
     */
    private String getOrCreateAdaptiveStatement(String statementId, String originalSql) {
        String adaptiveId = statementId + "$dynamicAdaptive";
        Configuration configuration = sqlSessionTemplate.getConfiguration();
        if (configuration.hasStatement(adaptiveId)) {
            return adaptiveId;
        }
        adaptiveStatementLock.lock();
        try {
            if (configuration.hasStatement(adaptiveId)) {
                return adaptiveId;
            }
            MappedStatement rawMs = configuration.getMappedStatement(statementId);
            String adaptiveSql = buildAdaptiveSql(statementId, originalSql);
            SqlSource sqlSource = configuration.getDefaultScriptingLanguageInstance().createSqlSource(configuration, adaptiveSql, Map.class);
            MappedStatement.Builder builder = new MappedStatement.Builder(configuration, adaptiveId, sqlSource, rawMs.getSqlCommandType())
                    .resource(rawMs.getResource())
                    .fetchSize(rawMs.getFetchSize())
                    .timeout(rawMs.getTimeout())
                    .statementType(rawMs.getStatementType())
                    .resultSetType(rawMs.getResultSetType())
                    .cache(rawMs.getCache())
                    .flushCacheRequired(rawMs.isFlushCacheRequired())
                    .useCache(rawMs.isUseCache())
                    .resultMaps(rawMs.getResultMaps())
                    .parameterMap(rawMs.getParameterMap());
            MappedStatement adaptiveMs = builder.build();

            safelyRegisterStatement(configuration, adaptiveId, adaptiveMs);
            return adaptiveId;
        } catch (BusinessException be) {
            throw be;
        } catch (Throwable e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "自适应改写动态查询语句 [" + statementId + "] 失败，为防止无条件全表泄露已阻断执行: " + e.getMessage(), e);
        } finally {
            if (adaptiveStatementLock.isHeldByCurrentThread()) {
                adaptiveStatementLock.unlock();
            }
        }
    }

    /**
     * 构造自适应动态查询脚本：
     * <ol>
     *     <li>优先保留 {@link DynamicSqlRegistry} 原始 XML 动态标签（{@code <where>/<if>/<choose>}），对裸 SQL 比较符执行 XML 实体安全转义；</li>
     *     <li>若存在 {@code </where>}，精准定位最后一个 {@code </where>} 并在其内部追加过滤条件，避免误匹配 CTE/子查询内部标签；</li>
     *     <li>若无 {@code </where>}，扫描最外层（括号深度 0、排除引号与注释）的 {@code GROUP BY / HAVING / ORDER BY / LIMIT / OFFSET / FETCH / FOR UPDATE / FOR SHARE} 边界，
     *     确保过滤条件始终注入于聚合、排序与分页锁定子句之前，且动态排序仅在无既有 {@code ORDER BY} 时注入至 {@code LIMIT/FETCH/FOR} 之前。</li>
     * </ol>
     */
    private String buildAdaptiveSql(String statementId, String fallbackSql) {
        DynamicSqlDefinition definition = (dynamicSqlRegistry != null) ? dynamicSqlRegistry.getDefinition(statementId) : null;
        boolean fromRegistry = (definition != null && definition.getSqlScript() != null && !definition.getSqlScript().isBlank());
        String rawScript = fromRegistry
                ? stripOuterScriptTags(definition.getSqlScript())
                : DynamicSqlDefinition.escapeBareSqlXmlOperators(fallbackSql);

        String orderBySnippet = "<if test=\"ew != null and ew.expression != null and ew.expression.orderBy != null and !ew.expression.orderBy.isEmpty()\"> ${ew.expression.orderBy.sqlSegment}</if>";

        // 1. 优先匹配最后一个 </where> 闭合标签（避免子查询内部 </where> 误命中）
        int lastCloseWherePos = findLastCloseWhereIndex(rawScript);
        if (lastCloseWherePos >= 0) {
            String beforeCloseWhere = rawScript.substring(0, lastCloseWherePos);
            String fromCloseWhere = rawScript.substring(lastCloseWherePos);
            boolean hasOrderByAfterWhere = ORDER_BY_CLAUSE_PATTERN.matcher(fromCloseWhere).find();
            String tail = hasOrderByAfterWhere
                    ? fromCloseWhere
                    : injectOrderByBeforeTerminalClause(fromCloseWhere, orderBySnippet);
            return "<script>" + beforeCloseWhere
                    + "<if test=\"ew != null and ew.nonEmptyOfNormal\"> AND ${ew.expression.normal.sqlSegment}</if>"
                    + tail
                    + "</script>";
        }

        // 2. 扫描最外层 GROUP BY / HAVING / ORDER BY / LIMIT / OFFSET / FETCH / FOR UPDATE / FOR SHARE 边界
        boolean hasWhere = hasWhereClause(rawScript);
        int trailingClausePos = findEarliestTopLevelTrailingClauseIndex(rawScript);
        if (trailingClausePos >= 0) {
            String beforeTrailing = rawScript.substring(0, trailingClausePos);
            String fromTrailing = rawScript.substring(trailingClausePos);
            String prefix = hasWhere ? " AND " : " WHERE ";
            boolean hasOrderByInTrailing = findTopLevelOrderByIndex(fromTrailing) >= 0;
            String tail = hasOrderByInTrailing
                    ? fromTrailing
                    : injectOrderByBeforeTerminalClause(fromTrailing, orderBySnippet);
            return "<script>" + beforeTrailing
                    + "<if test=\"ew != null and ew.nonEmptyOfNormal\">" + prefix + "${ew.expression.normal.sqlSegment}</if> "
                    + tail + "</script>";
        }

        // 3. 无尾置子句的纯查询
        if (hasWhere) {
            return "<script>" + rawScript
                    + "<choose>"
                    + "<when test=\"ew != null and !ew.emptyOfWhere\"> AND ${ew.sqlSegment}</when>"
                    + "<when test=\"ew != null and ew.expression != null and ew.expression.orderBy != null and !ew.expression.orderBy.isEmpty()\"> ${ew.expression.orderBy.sqlSegment}</when>"
                    + "</choose></script>";
        }
        return "<script>" + rawScript + " ${ew.customSqlSegment}</script>";
    }

    private static int findLastCloseWhereIndex(String script) {
        java.util.regex.Matcher matcher = CLOSE_WHERE_PATTERN.matcher(script);
        int lastStart = -1;
        while (matcher.find()) {
            lastStart = matcher.start();
        }
        return lastStart;
    }

    private static String injectOrderByBeforeTerminalClause(String tailSql, String orderBySnippet) {
        int terminalPos = findEarliestTopLevelTerminalClauseIndex(tailSql);
        if (terminalPos >= 0) {
            return tailSql.substring(0, terminalPos) + orderBySnippet + " " + tailSql.substring(terminalPos);
        }
        return tailSql + orderBySnippet;
    }

    /**
     * 查找 SQL 最外层最早出现的任意尾置子句（GROUP BY / HAVING / ORDER BY / LIMIT / OFFSET / FETCH / FOR UPDATE / FOR SHARE）起始下标
     */
    private static int findEarliestTopLevelTrailingClauseIndex(String sql) {
        return findEarliestTopLevelKeywordIndex(sql, true);
    }

    /**
     * 查找 SQL 最外层最早出现的终止子句（LIMIT / OFFSET / FETCH / FOR UPDATE / FOR SHARE）起始下标（用于在其之前插入 ORDER BY）
     */
    private static int findEarliestTopLevelTerminalClauseIndex(String sql) {
        return findEarliestTopLevelKeywordIndex(sql, false);
    }

    private static int findEarliestTopLevelKeywordIndex(String sql, boolean includeGroupHavingOrder) {
        if (sql == null || sql.isEmpty()) {
            return -1;
        }
        int len = sql.length();
        boolean inSingleQuote = false;
        boolean inDoubleQuote = false;
        int parenDepth = 0;
        for (int i = 0; i < len; i++) {
            char ch = sql.charAt(i);
            if (!inSingleQuote && !inDoubleQuote) {
                // 跳过单行注释 -- ...
                if (ch == '-' && i + 1 < len && sql.charAt(i + 1) == '-') {
                    int nl = sql.indexOf('\n', i + 2);
                    if (nl < 0) {
                        break;
                    }
                    i = nl;
                    continue;
                }
                // 跳过块注释 /* ... */
                if (ch == '/' && i + 1 < len && sql.charAt(i + 1) == '*') {
                    int end = sql.indexOf("*/", i + 2);
                    if (end < 0) {
                        break;
                    }
                    i = end + 1;
                    continue;
                }
            }
            if (ch == '\'' && !inDoubleQuote) {
                if (inSingleQuote && i + 1 < len && sql.charAt(i + 1) == '\'') {
                    i++;
                    continue;
                }
                inSingleQuote = !inSingleQuote;
                continue;
            }
            if (ch == '"' && !inSingleQuote) {
                inDoubleQuote = !inDoubleQuote;
                continue;
            }
            if (inSingleQuote || inDoubleQuote) {
                continue;
            }
            if (ch == '(') {
                parenDepth++;
                continue;
            }
            if (ch == ')') {
                if (parenDepth > 0) {
                    parenDepth--;
                }
                continue;
            }
            if (parenDepth == 0) {
                if (includeGroupHavingOrder) {
                    if (matchTwoWordClause(sql, i, "GROUP", "BY")
                            || matchSingleKeyword(sql, i, "HAVING")
                            || matchTwoWordClause(sql, i, "ORDER", "BY")) {
                        return i;
                    }
                }
                if (matchSingleKeyword(sql, i, "LIMIT")
                        || matchSingleKeyword(sql, i, "OFFSET")
                        || matchSingleKeyword(sql, i, "FETCH")
                        || matchTwoWordClause(sql, i, "FOR", "UPDATE")
                        || matchTwoWordClause(sql, i, "FOR", "SHARE")) {
                    return i;
                }
            }
        }
        return -1;
    }

    /**
     * 查找 SQL 最外层（括号深度为 0 且非引号/注释内部）末次出现的 {@code ORDER BY} 起始下标
     */
    private static int findTopLevelOrderByIndex(String sql) {
        if (sql == null || sql.isEmpty()) {
            return -1;
        }
        int len = sql.length();
        boolean inSingleQuote = false;
        boolean inDoubleQuote = false;
        int parenDepth = 0;
        int lastOrderByIndex = -1;
        for (int i = 0; i < len; i++) {
            char ch = sql.charAt(i);
            if (!inSingleQuote && !inDoubleQuote) {
                if (ch == '-' && i + 1 < len && sql.charAt(i + 1) == '-') {
                    int nl = sql.indexOf('\n', i + 2);
                    if (nl < 0) {
                        break;
                    }
                    i = nl;
                    continue;
                }
                if (ch == '/' && i + 1 < len && sql.charAt(i + 1) == '*') {
                    int end = sql.indexOf("*/", i + 2);
                    if (end < 0) {
                        break;
                    }
                    i = end + 1;
                    continue;
                }
            }
            if (ch == '\'' && !inDoubleQuote) {
                if (inSingleQuote && i + 1 < len && sql.charAt(i + 1) == '\'') {
                    i++;
                    continue;
                }
                inSingleQuote = !inSingleQuote;
                continue;
            }
            if (ch == '"' && !inSingleQuote) {
                inDoubleQuote = !inDoubleQuote;
                continue;
            }
            if (inSingleQuote || inDoubleQuote) {
                continue;
            }
            if (ch == '(') {
                parenDepth++;
                continue;
            }
            if (ch == ')') {
                if (parenDepth > 0) {
                    parenDepth--;
                }
                continue;
            }
            if (parenDepth == 0 && matchTwoWordClause(sql, i, "ORDER", "BY")) {
                lastOrderByIndex = i;
            }
        }
        return lastOrderByIndex;
    }

    private static boolean matchSingleKeyword(String sql, int pos, String keyword) {
        int len = sql.length();
        int kwLen = keyword.length();
        if (pos + kwLen > len || !sql.regionMatches(true, pos, keyword, 0, kwLen)) {
            return false;
        }
        boolean leftBoundary = pos == 0 || !isSqlIdentifierChar(sql.charAt(pos - 1));
        int after = pos + kwLen;
        boolean rightBoundary = after == len || !isSqlIdentifierChar(sql.charAt(after));
        return leftBoundary && rightBoundary;
    }

    private static boolean matchTwoWordClause(String sql, int pos, String first, String second) {
        int len = sql.length();
        int fLen = first.length();
        if (pos + fLen > len || !sql.regionMatches(true, pos, first, 0, fLen)) {
            return false;
        }
        if (pos > 0 && isSqlIdentifierChar(sql.charAt(pos - 1))) {
            return false;
        }
        int cursor = pos + fLen;
        if (cursor >= len || !Character.isWhitespace(sql.charAt(cursor))) {
            return false;
        }
        while (cursor < len && Character.isWhitespace(sql.charAt(cursor))) {
            cursor++;
        }
        int sLen = second.length();
        if (cursor + sLen > len || !sql.regionMatches(true, cursor, second, 0, sLen)) {
            return false;
        }
        int after = cursor + sLen;
        return after == len || !isSqlIdentifierChar(sql.charAt(after));
    }

    private static boolean isSqlIdentifierChar(char ch) {
        return Character.isLetterOrDigit(ch) || ch == '_';
    }

    private static String stripOuterScriptTags(String sqlScript) {
        String trimmed = sqlScript.trim();
        if (trimmed.length() >= 17
                && trimmed.regionMatches(true, 0, "<script>", 0, 8)
                && trimmed.regionMatches(true, trimmed.length() - 9, "</script>", 0, 9)) {
            return trimmed.substring(8, trimmed.length() - 9).trim();
        }
        return trimmed;
    }

    private boolean hasWhereClause(String sql) {
        if (sql == null || sql.trim().isEmpty()) {
            return false;
        }
        try {
            String sanitizedSql = DynamicSqlProjectionResolver.cleanSqlForAstParsing(sql);
            net.sf.jsqlparser.statement.Statement statement = net.sf.jsqlparser.parser.CCJSqlParserUtil.parse(sanitizedSql);
            if (statement instanceof net.sf.jsqlparser.statement.select.Select select) {
                net.sf.jsqlparser.statement.select.PlainSelect plainSelect = select.getPlainSelect();
                if (plainSelect != null) {
                    return plainSelect.getWhere() != null;
                }
            }
        } catch (Throwable ignored) {
        }
        return hasTopLevelWhereKeyword(sql);
    }

    private static boolean hasTopLevelWhereKeyword(String sql) {
        int len = sql.length();
        boolean inSingleQuote = false;
        int parenDepth = 0;
        for (int i = 0; i < len; i++) {
            char ch = sql.charAt(i);
            if (ch == '\'') {
                inSingleQuote = !inSingleQuote;
                continue;
            }
            if (inSingleQuote) {
                continue;
            }
            if (ch == '(') {
                parenDepth++;
            } else if (ch == ')' && parenDepth > 0) {
                parenDepth--;
            } else if (parenDepth == 0 && matchSingleKeyword(sql, i, "WHERE")) {
                return true;
            }
        }
        return false;
    }

    /**
     * 安全注册 MappedStatement 至 Configuration（解除 StrictMap 冲突并保护跨 Mapper 短名所有权）
     */
    @SuppressWarnings("unchecked")
    private void safelyRegisterStatement(Configuration configuration, String id, MappedStatement ms) {
        if (mappedStatementsField != null) {
            try {
                Map<String, Object> map = (Map<String, Object>) mappedStatementsField.get(configuration);
                if (map != null && map.containsKey(id)) {
                    Map<String, Object> patch = new HashMap<>(4);
                    patch.put(id, ms);
                    if (id.contains(".")) {
                        String shortKey = id.substring(id.lastIndexOf('.') + 1);
                        Object existingShort = map.get(shortKey);
                        if (existingShort == null || (existingShort instanceof MappedStatement existingMs && id.equals(existingMs.getId()))) {
                            patch.put(shortKey, ms);
                        }
                    }
                    map.putAll(patch);
                    return;
                }
            } catch (Throwable e) {
                log.debug("putAll 原子覆盖尝试失败，将回退至官方注册机制: {}", e.getMessage());
            }
        }
        configuration.addMappedStatement(ms);
    }

    private static Field resolveMappedStatementsField(Configuration configuration) {
        Class<?> clazz = configuration.getClass();
        while (clazz != null && clazz != Object.class) {
            try {
                Field field = clazz.getDeclaredField("mappedStatements");
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException e) {
                clazz = clazz.getSuperclass();
            }
        }
        log.warn("未能定位 Configuration.mappedStatements 字段，同 ID 热替换可能触发 StrictMap 冲突告警");
        return null;
    }

    private String extractSqlFromStatement(String statementId) {
        Configuration configuration = sqlSessionTemplate.getConfiguration();
        if (!configuration.hasStatement(statementId)) {
            return "";
        }
        MappedStatement ms = configuration.getMappedStatement(statementId);
        try {
            Map<String, Object> probeParams = new HashMap<>();
            probeParams.put(Constants.WRAPPER, new QueryWrapper<>());
            probeParams.put("ew", new QueryWrapper<>());
            BoundSql boundSql = ms.getBoundSql(probeParams);
            return boundSql.getSql();
        } catch (Throwable e) {
            try {
                return ms.getBoundSql(null).getSql();
            } catch (Throwable ex) {
                return "";
            }
        }
    }

    @SuppressWarnings("unchecked")
    private <T> BaseMapper<T> getEntityMapper(Class<T> entityClass) {
        BaseMapper<?> cached = entityMapperCache.get(entityClass);
        if (cached != null) {
            return (BaseMapper<T>) cached;
        }
        // 遍历所有 Mapper 接口匹配其实体泛型
        for (Class<?> mapperClass : sqlSessionTemplate.getConfiguration().getMapperRegistry().getMappers()) {
            for (Type type : mapperClass.getGenericInterfaces()) {
                if (type instanceof ParameterizedType pt) {
                    for (Type actual : pt.getActualTypeArguments()) {
                        if (actual.equals(entityClass)) {
                            BaseMapper<T> mapper = (BaseMapper<T>) sqlSessionTemplate.getMapper(mapperClass);
                            entityMapperCache.put(entityClass, mapper);
                            return mapper;
                        }
                    }
                }
            }
        }
        // 尝试通过类名规则推断 Mapper
        try {
            String mapperName = entityClass.getName().replace(".entity.", ".mapper.") + "Mapper";
            Class<?> mapperClass = Class.forName(mapperName);
            BaseMapper<T> mapper = (BaseMapper<T>) sqlSessionTemplate.getMapper(mapperClass);
            entityMapperCache.put(entityClass, mapper);
            return mapper;
        } catch (Throwable e) {
            throw new IllegalStateException("未能为实体类型 [" + entityClass.getName() + "] 找到对应的 Mapper 接口", e);
        }
    }

    @SuppressWarnings("unchecked")
    private <V> List<V> convertList(List<?> rawList, Class<V> voClass) {
        if (rawList == null || rawList.isEmpty()) {
            return Collections.emptyList();
        }
        if (voClass == null || voClass == Object.class) {
            return (List<V>) rawList;
        }
        return rawList.stream()
                .map(item -> DynamicSqlProjectionResolver.convertValueWithCamelSupport(item, voClass))
                .toList();
    }
}
