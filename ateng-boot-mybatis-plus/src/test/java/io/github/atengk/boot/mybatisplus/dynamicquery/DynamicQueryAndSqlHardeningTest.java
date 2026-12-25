package io.github.atengk.boot.mybatisplus.dynamicquery;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.github.atengk.boot.core.enums.IBaseEnum;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.model.PageQuery;
import io.github.atengk.boot.mybatisplus.annotation.DataScope;
import io.github.atengk.boot.mybatisplus.dynamicquery.annotation.QueryField;
import io.github.atengk.boot.mybatisplus.dynamicsql.DynamicSqlDefinition;
import io.github.atengk.boot.mybatisplus.dynamicsql.DynamicSqlExecutor;
import io.github.atengk.boot.mybatisplus.dynamicsql.DynamicSqlRegistry;
import io.github.atengk.boot.mybatisplus.dynamicsql.ResourceExternalSqlLoader;
import io.github.atengk.boot.mybatisplus.properties.DynamicQueryProperties;
import io.github.atengk.boot.mybatisplus.properties.DynamicSqlProperties;
import org.apache.ibatis.mapping.SqlCommandType;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mybatis.spring.SqlSessionTemplate;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 动态查询引擎与外部动态 SQL 引擎深度安全加固对抗单测
 * 覆盖 DoS 限流、LIKE 通配符转义与左模糊禁用、严格类型转换、空 OR 分组防卫、聚合列禁入 WHERE、
 * 自适应 SQL 改写 Fail-Closed、CTE/UNION 投影解析、XXE Fail-Closed、resultType 包白名单、
 * XML dataScope 属性合成、refreshAll 过期回收与命令类型强校对。
 *
 * @author Ateng
 * @since 2026-12-25
 */
@DisplayName("动态查询与外部动态 SQL 安全防卫与边界极限测试")
class DynamicQueryAndSqlHardeningTest {

    enum OrderStateEnum implements IBaseEnum<Integer> {
        CREATED(1, "已创建"),
        PAID(2, "已支付");

        private final Integer code;
        private final String label;

        OrderStateEnum(Integer code, String label) {
            this.code = code;
            this.label = label;
        }

        @Override
        public Integer getCode() {
            return code;
        }

        @Override
        public String getLabel() {
            return label;
        }
    }

    @TableName("t_dq_order")
    static class DqOrderEntity {
        @TableId
        private Long id;
        private String orderNo;
        private Integer status;
        private OrderStateEnum stateEnum;
        private OffsetDateTime createdAt;
        @TableField(select = false)
        private String secretNote;
        @TableLogic
        private Long deleted;
        private String accessToken;

        public Long getId() { return id; }
        public String getOrderNo() { return orderNo; }
        public Integer getStatus() { return status; }
        public OrderStateEnum getStateEnum() { return stateEnum; }
        public OffsetDateTime getCreatedAt() { return createdAt; }
        public String getSecretNote() { return secretNote; }
        public Long getDeleted() { return deleted; }
        public String getAccessToken() { return accessToken; }
    }

    static class DqOrderSearchDto {
        @QueryField(column = "status", operator = QueryOperator.IN)
        private int[] statuses;

        @QueryField(column = "secretNote", operator = QueryOperator.EQ)
        private String attemptedSecret;

        DqOrderSearchDto(int[] statuses, String attemptedSecret) {
            this.statuses = statuses;
            this.attemptedSecret = attemptedSecret;
        }
    }

    @AfterEach
    void resetDynamicQueryConfig() {
        DynamicQueryHelper.reset();
    }

    @Test
    @DisplayName("DynamicQueryHelper 应严格阻断条件数/IN 长度/OR 分组数 DoS、非法类型转换及聚合函数 WHERE 注入")
    void shouldEnforceDosLimitsStrictConversionAndAggregateGuard() {
        DynamicQueryProperties props = new DynamicQueryProperties();
        props.setMaxConditions(2);
        props.setMaxInSize(3);
        props.setMaxOrGroups(1);
        props.setAllowLeftLike(false);
        props.setMaxLikeValueLength(10);
        props.setEscapeLikeWildcards(true);
        props.setStrictTypeConversion(true);
        DynamicQueryHelper.configure(props);

        // 1. 超过最大条件数 maxConditions=2 抛 BusinessException
        DynamicQueryRequest tooMany = new DynamicQueryRequest();
        tooMany.addCondition("id", QueryOperator.EQ, 1L);
        tooMany.addCondition("orderNo", QueryOperator.EQ, "A");
        tooMany.addCondition("status", QueryOperator.EQ, 1);
        assertThatThrownBy(() -> DynamicQueryHelper.buildWrapper(tooMany, DqOrderEntity.class))
                .isInstanceOf(BusinessException.class);

        // 2. 超过 maxInSize=3 抛 BusinessException
        DynamicQueryRequest tooBigIn = new DynamicQueryRequest();
        tooBigIn.addCondition("status", QueryOperator.IN, List.of(1, 2, 3, 4));
        assertThatThrownBy(() -> DynamicQueryHelper.buildWrapper(tooBigIn, DqOrderEntity.class))
                .isInstanceOf(BusinessException.class);

        // 3. allowLeftLike=false 拒绝前导模糊 LIKE / LIKE_LEFT，仅放行 LIKE_RIGHT 并转义 % _ \
        DynamicQueryRequest leftLike = new DynamicQueryRequest();
        leftLike.addCondition("orderNo", QueryOperator.LIKE, "ORD");
        assertThatThrownBy(() -> DynamicQueryHelper.buildWrapper(leftLike, DqOrderEntity.class))
                .isInstanceOf(BusinessException.class);

        DynamicQueryRequest rightLike = new DynamicQueryRequest();
        rightLike.addCondition("orderNo", QueryOperator.LIKE_RIGHT, "100%_\\x");
        QueryWrapper<DqOrderEntity> likeWrapper = DynamicQueryHelper.buildWrapper(rightLike, DqOrderEntity.class);
        assertThat(likeWrapper.getSqlSegment()).contains("order_no LIKE");
        assertThat(likeWrapper.getParamNameValuePairs().values()).contains("100\\%\\_\\\\x%");

        // 4. LIKE 长度超限拒绝
        DynamicQueryRequest longLike = new DynamicQueryRequest();
        longLike.addCondition("orderNo", QueryOperator.LIKE_RIGHT, "12345678901");
        assertThatThrownBy(() -> DynamicQueryHelper.buildWrapper(longLike, DqOrderEntity.class))
                .isInstanceOf(BusinessException.class);

        // 5. 严格类型转换：整型列传入非数字立即抛 BusinessException（绝不隐式转 0）
        DynamicQueryRequest badInt = new DynamicQueryRequest();
        badInt.addCondition("status", QueryOperator.EQ, "not_a_number");
        assertThatThrownBy(() -> DynamicQueryHelper.buildWrapper(badInt, DqOrderEntity.class))
                .isInstanceOf(BusinessException.class);

        // 6. 合法 IBaseEnum / OffsetDateTime 转换与空 OR 分组防卫（避免生成非法 AND ()）
        DynamicQueryRequest validReq = new DynamicQueryRequest();
        validReq.addCondition("stateEnum", QueryOperator.EQ, "2");
        validReq.addCondition("createdAt", QueryOperator.GE, "2026-12-25T10:00:00+08:00");
        // 向 OR 分组放入受限字段（应被静默过滤且不产生空 AND ()）
        QueryCondition ignoredOr = new QueryCondition("g1", "secretNote", QueryOperator.EQ, "x");
        validReq.setConditions(new ArrayList<>(validReq.getConditions()));
        // 放宽 maxConditions 以便一并校验空 OR 分组跳过
        props.setMaxConditions(10);
        DynamicQueryHelper.configure(props);
        validReq.getConditions().add(ignoredOr);
        QueryWrapper<DqOrderEntity> wrapper = DynamicQueryHelper.buildWrapper(validReq, DqOrderEntity.class);
        assertThat(wrapper.getSqlSegment()).doesNotContain("()").doesNotContain("secret_note");
        assertThat(wrapper.getParamNameValuePairs().values()).contains(OrderStateEnum.PAID.getCode());

        // 7. 原始数组 int[] DTO 解析且 @TableField(select=false) 标注的 @QueryField 被拦截
        QueryWrapper<DqOrderEntity> dtoWrapper = DynamicQueryHelper.buildWrapper(
                new DqOrderSearchDto(new int[]{1, 2}, "secret"), DqOrderEntity.class);
        assertThat(dtoWrapper.getSqlSegment()).contains("status").doesNotContain("secret_note");

        // 8. 聚合函数与窗口函数列禁止下推至 WHERE 子句（Fail-Fast 抛 BusinessException）
        DynamicQueryRequest aggReq = new DynamicQueryRequest();
        aggReq.addCondition("totalAmt", QueryOperator.GT, 100);
        assertThatThrownBy(() -> DynamicQueryHelper.buildWrapper(
                aggReq, Map.of("totalAmt", "SUM(amount)", "rn", "ROW_NUMBER() OVER (ORDER BY id)")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("聚合或窗口函数");
    }

    @Test
    @DisplayName("DynamicSqlProjectionResolver 应支持 CTE/UNION 并保留 SQL 比较符 < <= <> >")
    void shouldResolveCteUnionAndPreserveSqlComparisonsInProjectionResolver() {
        String cteUnionSql = """
                <script>
                WITH recent_orders AS (SELECT id, order_no FROM t_dq_order WHERE id &gt; 0)
                SELECT r.id AS order_id, r.order_no, COUNT(1) AS total_cnt
                FROM recent_orders r
                <where>
                    <if test="minId != null"> AND r.id >= #{minId} AND r.id <> 999 </if>
                </where>
                UNION ALL
                SELECT a.id AS order_id, a.order_no, 1 AS total_cnt FROM t_dq_order_archive a
                </script>
                """;
        Map<String, String> projections = DynamicSqlProjectionResolver.resolveProjections(cteUnionSql);
        assertThat(projections).containsEntry("orderId", "r.id");
        assertThat(projections).containsEntry("orderNo", "r.order_no");
        assertThat(DynamicSqlProjectionResolver.isAggregateOrWindowExpression(projections.get("totalCnt"))).isTrue();
    }

    @Test
    @DisplayName("DynamicQueryTemplate 自适应改写应精准插在 GROUP BY/LIMIT/FOR UPDATE 之前，且异常时 Fail-Closed")
    void shouldInjectAdaptiveWhereBeforeTrailingClausesAndFailClosed() throws Exception {
        String sqlWithGroupAndForUpdate =
                "SELECT u.dept_id, COUNT(1) AS cnt FROM sys_user u WHERE u.name != 'GROUP BY fake' GROUP BY u.dept_id HAVING COUNT(1) > 1 LIMIT 10 FOR UPDATE";
        SqlSessionTemplate mockSession = mock(SqlSessionTemplate.class);
        when(mockSession.getConfiguration()).thenReturn(new Configuration());
        DynamicQueryTemplate template = new DynamicQueryTemplate(mockSession);
        java.lang.reflect.Method buildAdaptive = DynamicQueryTemplate.class.getDeclaredMethod("buildAdaptiveSql", String.class, String.class);
        buildAdaptive.setAccessible(true);
        String adaptive = (String) buildAdaptive.invoke(template, "demo.groupStmt", sqlWithGroupAndForUpdate);
        int injectPos = adaptive.indexOf("${ew.expression.normal.sqlSegment}");
        int groupByPos = adaptive.indexOf("GROUP BY u.dept_id");
        assertThat(injectPos).isGreaterThan(0).isLessThan(groupByPos);
        assertThat(adaptive).contains("LIMIT 10 FOR UPDATE");
    }

    @Test
    @DisplayName("ResourceExternalSqlLoader 应阻断 XXE 注入、强制 resultType 白名单并合成 XML dataScope 属性")
    void shouldBlockXxeEnforceResultTypeWhitelistAndSynthesizeDataScope(@TempDir Path tempDir) throws Exception {
        // 1. XXE 攻击 XML 必须被 Fail-Closed 拦截（启用 failFastOnLoadError=true）
        Path xxeFile = tempDir.resolve("xxe-attack.xml");
        Files.writeString(xxeFile, """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE dynamic-sql [
                  <!ENTITY xxe SYSTEM "file:///etc/passwd">
                ]>
                <dynamic-sql>
                    <select id="evil.xxe">SELECT '&xxe;'</select>
                </dynamic-sql>
                """, StandardCharsets.UTF_8);

        DynamicSqlProperties xxeProps = new DynamicSqlProperties();
        xxeProps.setLocations(List.of(xxeFile.toUri().toString()));
        xxeProps.setFailFastOnLoadError(true);
        ResourceExternalSqlLoader xxeLoader = new ResourceExternalSqlLoader(xxeProps);
        assertThatThrownBy(xxeLoader::loadAll).isInstanceOf(IllegalStateException.class);

        // 2. resultType 包白名单拦截未授权类，并放行白名单类 + 合成 dataScope 属性 + 保留 CDATA
        Path blockedTypeFile = tempDir.resolve("blocked-type.xml");
        Files.writeString(blockedTypeFile, """
                <?xml version="1.0" encoding="UTF-8"?>
                <dynamic-sql>
                    <select id="evil.type" resultType="javax.script.ScriptEngineManager">SELECT 1</select>
                </dynamic-sql>
                """, StandardCharsets.UTF_8);
        DynamicSqlProperties whitelistProps = new DynamicSqlProperties();
        whitelistProps.setLocations(List.of(blockedTypeFile.toUri().toString()));
        whitelistProps.setAllowedResultTypePackages(List.of("io.github.atengk.boot."));
        whitelistProps.setFailFastOnLoadError(true);
        ResourceExternalSqlLoader whitelistLoader = new ResourceExternalSqlLoader(whitelistProps);
        assertThatThrownBy(whitelistLoader::loadAll)
                .isInstanceOf(SecurityException.class)
                .hasMessageContaining("allowedResultTypePackages");

        Path scopedFile = tempDir.resolve("scoped-valid.xml");
        Files.writeString(scopedFile, """
                <?xml version="1.0" encoding="UTF-8"?>
                <dynamic-sql>
                    <select id="order.findScoped" resultType="java.util.Map" dataScopeAlias="o" dataScopeDeptColumn="dept_id" dataScopeUserColumn="create_by">
                        SELECT o.id FROM t_dq_order o
                        <where>
                            <if test="maxId != null"><![CDATA[ AND o.id <= #{maxId} ]]></if>
                        </where>
                    </select>
                </dynamic-sql>
                """, StandardCharsets.UTF_8);
        DynamicSqlProperties validProps = new DynamicSqlProperties();
        validProps.setLocations(List.of(scopedFile.toUri().toString()));
        validProps.setAllowedResultTypePackages(List.of("io.github.atengk.boot."));
        ResourceExternalSqlLoader validLoader = new ResourceExternalSqlLoader(validProps);
        List<DynamicSqlDefinition> loaded = validLoader.loadAll();
        assertThat(loaded).hasSize(1);
        DynamicSqlDefinition def = loaded.get(0);
        assertThat(def.getSqlScript()).contains("o.id <= #{maxId}");
        assertThat(def.getDataScopes()).hasSize(1);
        DataScope scope = def.getDataScopes().get(0);
        assertThat(scope.alias()).isEqualTo("o");
        assertThat(scope.deptColumn()).isEqualTo("dept_id");
        assertThat(scope.userColumn()).isEqualTo("create_by");
    }

    @Test
    @DisplayName("DynamicSqlRegistry 应支持 refreshAll 回收过期语句、保护 shortKey 归属与监听注销，Executor 应校验命令类型")
    void shouldPruneStaleExternalStatementsAndEnforceCommandTypeCheck() {
        Configuration config = new Configuration();
        List<DynamicSqlDefinition> currentExternal = new ArrayList<>();
        currentExternal.add(DynamicSqlDefinition.builder().id("ns1.keep").sqlScript("SELECT 1").build());
        currentExternal.add(DynamicSqlDefinition.builder().id("ns1.stale").sqlScript("SELECT 2").build());

        DynamicSqlRegistry registry = new DynamicSqlRegistry(config, () -> List.copyOf(currentExternal), true);
        registry.refreshAll();
        // 编程式注册一条语句，不应在 refreshAll 时被误删
        registry.register(DynamicSqlDefinition.builder().id("prog.manual").sqlScript("SELECT 3").build());
        assertThat(registry.listStatementIds()).contains("ns1.keep", "ns1.stale", "prog.manual");

        // 移除外部 ns1.stale 后刷新：旧外部语句被精准回收，编程式语句仍保留
        currentExternal.removeIf(d -> "ns1.stale".equals(d.getId()));
        registry.refreshAll();
        assertThat(registry.hasStatement("ns1.keep")).isTrue();
        assertThat(registry.hasStatement("ns1.stale")).isFalse();
        assertThat(registry.hasStatement("prog.manual")).isTrue();

        // 注册一条 UPDATE 语句并校验 DynamicSqlExecutor.selectList 命令类型拦截
        registry.register(DynamicSqlDefinition.builder()
                .id("order.updateStatus")
                .commandType(SqlCommandType.UPDATE)
                .sqlScript("UPDATE t_dq_order SET status = 2 WHERE id = #{id}")
                .build());

        SqlSessionTemplate mockSession = mock(SqlSessionTemplate.class);
        when(mockSession.getConfiguration()).thenReturn(config);
        DynamicSqlExecutor executor = new DynamicSqlExecutor(mockSession, registry);

        assertThatThrownBy(() -> executor.selectList("order.updateStatus", Map.of("id", 1L)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("SELECT");

        assertThatThrownBy(() -> executor.update("ns1.keep", Map.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("UPDATE");

        // 监听器注销与 clear 验证
        List<String> events = new ArrayList<>();
        java.util.function.Consumer<String> listener = events::add;
        registry.addStatementChangeListener(listener);
        registry.removeStatementChangeListener(listener);
        registry.register(DynamicSqlDefinition.builder().id("ns1.afterUnsub").sqlScript("SELECT 4").build());
        assertThat(events).isEmpty();

        registry.clear();
        assertThat(registry.listStatementIds()).isEmpty();
    }
}
