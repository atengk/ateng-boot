package io.github.atengk.boot.workflow;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.extension.plugins.inner.DynamicTableNameInnerInterceptor;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.model.PageResult;
import io.github.atengk.boot.flyway.autoconfigure.AtengFlywayAutoConfiguration;
import io.github.atengk.boot.mybatisplus.autoconfigure.AtengMybatisPlusAutoConfiguration;
import io.github.atengk.boot.workflow.autoconfigure.AtengWorkflowAutoConfiguration;
import io.github.atengk.boot.workflow.autoconfigure.AtengWorkflowInfrastructureAutoConfiguration;
import io.github.atengk.boot.workflow.enums.AssigneeType;
import io.github.atengk.boot.workflow.enums.CcReadStatus;
import io.github.atengk.boot.workflow.enums.ConditionOperator;
import io.github.atengk.boot.workflow.enums.FieldPermission;
import io.github.atengk.boot.workflow.enums.ParallelGatewayRole;
import io.github.atengk.boot.workflow.enums.ProcessInstanceStatus;
import io.github.atengk.boot.workflow.enums.WorkflowActionType;
import io.github.atengk.boot.workflow.enums.WorkflowNodeType;
import io.github.atengk.boot.workflow.event.CcCreatedEvent;
import io.github.atengk.boot.workflow.event.ProcessCompletedEvent;
import io.github.atengk.boot.workflow.event.ProcessResubmittedEvent;
import io.github.atengk.boot.workflow.event.ProcessStartedEvent;
import io.github.atengk.boot.workflow.event.TaskCompletedEvent;
import io.github.atengk.boot.workflow.event.TaskCreatedEvent;
import io.github.atengk.boot.workflow.exception.WorkflowException;
import io.github.atengk.boot.workflow.exception.WorkflowResultCode;
import io.github.atengk.boot.workflow.model.graph.AssigneeConfig;
import io.github.atengk.boot.workflow.model.graph.ConditionGroup;
import io.github.atengk.boot.workflow.model.graph.ConditionRule;
import io.github.atengk.boot.workflow.model.graph.ProcessGraph;
import io.github.atengk.boot.workflow.model.graph.ProcessPolicy;
import io.github.atengk.boot.workflow.model.graph.WorkflowEdge;
import io.github.atengk.boot.workflow.model.graph.WorkflowNode;
import io.github.atengk.boot.workflow.model.request.ApproveTaskRequest;
import io.github.atengk.boot.workflow.model.request.CcRecordQuery;
import io.github.atengk.boot.workflow.model.request.ProcessInstanceQuery;
import io.github.atengk.boot.workflow.model.request.ResubmitProcessRequest;
import io.github.atengk.boot.workflow.model.request.ReturnTaskRequest;
import io.github.atengk.boot.workflow.model.request.SaveProcessDefinitionRequest;
import io.github.atengk.boot.workflow.model.request.StartProcessRequest;
import io.github.atengk.boot.workflow.model.request.WorkflowTaskQuery;
import io.github.atengk.boot.workflow.model.vo.ProcessDefinitionVersionVO;
import io.github.atengk.boot.workflow.model.vo.ProcessInstanceVO;
import io.github.atengk.boot.workflow.model.vo.WorkflowEvent;
import io.github.atengk.boot.workflow.model.vo.WorkflowTaskVO;
import io.github.atengk.boot.workflow.persistence.repository.MybatisPlusProcessDefinitionRepository;
import io.github.atengk.boot.workflow.repository.memory.InMemoryWorkflowStore;
import io.github.atengk.boot.workflow.spi.ServiceTaskContext;
import io.github.atengk.boot.workflow.spi.WorkflowServiceTaskHandler;
import io.github.atengk.boot.workflow.spi.repository.ProcessDefinitionRepository;
import io.github.atengk.boot.workflow.template.WorkflowTemplate;
import lombok.Data;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.mapper.MapperFactoryBean;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.JdbcTemplateAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * MyBatis-Plus 7 表持久层 + Flyway 双库迁移 + 动态表前缀 + 显式租户 + 事务事件全栈集成测试
 * 分别在 H2 {@code MODE=MySQL} 与 {@code MODE=PostgreSQL} 下端到端穿透验证
 *
 * @author Ateng
 * @since 2026-12-14
 */
class WorkflowMybatisPlusDualDialectIntegrationTest {

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
        UserContextHolder.clear();
    }

    @Test
    void shouldRunEndToEndPersistenceInH2MySqlCompatibilityMode() {
        runDualDialectSuite("MySQL", "jdbc:h2:mem:wf_mysql_" + randomDb() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
    }

    @Test
    void shouldRunEndToEndPersistenceInH2PostgreSqlCompatibilityMode() {
        runDualDialectSuite("PostgreSQL", "jdbc:h2:mem:wf_pg_" + randomDb() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
    }

    private void runDualDialectSuite(String dialectName, String jdbcUrl) {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        DataSourceAutoConfiguration.class,
                        DataSourceTransactionManagerAutoConfiguration.class,
                        JdbcTemplateAutoConfiguration.class,
                        FlywayAutoConfiguration.class,
                        AtengWorkflowInfrastructureAutoConfiguration.class,
                        AtengMybatisPlusAutoConfiguration.class,
                        AtengFlywayAutoConfiguration.class,
                        com.baomidou.mybatisplus.autoconfigure.MybatisPlusAutoConfiguration.class,
                        AtengWorkflowAutoConfiguration.class
                ))
                .withUserConfiguration(DualDialectTestConfig.class)
                .withPropertyValues(
                        "spring.datasource.url=" + jdbcUrl,
                        "spring.datasource.driver-class-name=org.h2.Driver",
                        "spring.datasource.username=sa",
                        "spring.datasource.password=",
                        "ateng.boot.flyway.enabled=true",
                        "ateng.boot.flyway.vendor.resolve-h2-compatibility-mode=true",
                        "ateng.boot.mybatis-plus.tenant.enabled=true",
                        "ateng.boot.workflow.table-prefix=oa_",
                        "ateng.boot.workflow.flyway.enabled=true"
                );

        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(ProcessDefinitionRepository.class))
                    .isInstanceOf(MybatisPlusProcessDefinitionRepository.class);
            assertThat(context).doesNotHaveBean(InMemoryWorkflowStore.class);

            JdbcTemplate jdbc = context.getBean(JdbcTemplate.class);
            WorkflowTemplate workflowTemplate = context.getBean(WorkflowTemplate.class);
            BizOrderMapper bizOrderMapper = context.getBean(BizOrderMapper.class);
            DualDialectTestConfig testConfig = context.getBean(DualDialectTestConfig.class);

            // 1. 验证 Flyway 双库迁移表与独立历史表（使用非默认 prefix oa_）
            Integer histRows = jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history_workflow", Integer.class);
            assertThat(histRows).as("[%s] Flyway 历史记录数", dialectName).isGreaterThanOrEqualTo(1);
            jdbc.execute("CREATE TABLE IF NOT EXISTS biz_order_2026 (id BIGINT PRIMARY KEY, tenant_id BIGINT, order_no VARCHAR(64))");

            // 2. 验证宿主 DynamicTableNameInnerInterceptor（biz_order -> biz_order_2026）与工作流 oa_* 互不干扰共存
            TenantContextHolder.setTenantId("10086");
            BizOrderEntity order = new BizOrderEntity();
            order.setOrderNo("ORD-10086");
            bizOrderMapper.insert(order);
            assertThat(bizOrderMapper.selectList(new LambdaQueryWrapper<>())).hasSize(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM biz_order_2026 WHERE tenant_id = 10086", Integer.class))
                    .isEqualTo(1);

            // 3. 在 AtengTenantLineInnerInterceptor 启用下，分别验证纯数字租户（10086）与字符串租户（tenant_alpha）
            ProcessGraph complexGraph = buildComplexDualBranchGraph();
            Map<String, Map<String, FieldPermission>> perms = Map.of(
                    "start", Map.of("amount", FieldPermission.REQUIRED, "dept", FieldPermission.EDITABLE),
                    "nodeA1", Map.of("amount", FieldPermission.READONLY)
            );

            UserContextHolder.set("admin_10086");
            workflowTemplate.saveDraft(SaveProcessDefinitionRequest.builder()
                    .processKey("expense_approval")
                    .name("费控审批流")
                    .category("FINANCE")
                    .graph(complexGraph)
                    .formSchema(Map.of("type", "object"))
                    .fieldPermissions(perms)
                    .policy(ProcessPolicy.builder().preventDuplicateActiveBusinessKey(true).build())
                    .build());
            ProcessDefinitionVersionVO v1 = workflowTemplate.publishDefinition("expense_approval");
            assertThat(v1.getVersionNo()).isEqualTo(1);
            assertThat(v1.getGraph().getNodes()).hasSize(complexGraph.getNodes().size());
            assertThat(v1.getFieldPermissions().get("nodeA1")).containsEntry("amount", FieldPermission.READONLY);

            // 验证 WorkflowEdge.properties 在 MyBatis-Plus 持久化与版本快照往返中无损保留
            WorkflowEdge persistedDraftEdge = workflowTemplate.getDefinitionByKey("expense_approval")
                    .getDraftGraph().getEdges().stream()
                    .filter(e -> "e3".equals(e.getEdgeId()))
                    .findFirst().orElseThrow();
            assertThat(persistedDraftEdge.getProperties()).containsEntry("lineColor", "#fa541c");
            assertThat(persistedDraftEdge.getProperties().get("pointsList")).isInstanceOf(List.class);
            WorkflowEdge persistedVersionEdge = v1.getGraph().getEdges().stream()
                    .filter(e -> "e3".equals(e.getEdgeId()))
                    .findFirst().orElseThrow();
            assertThat(persistedVersionEdge.getProperties()).containsEntry("lineColor", "#fa541c");
            assertThat(persistedVersionEdge.getProperties().get("labelOffset")).isEqualTo(Map.of("dx", 10, "dy", -6));

            // 隔离租户 tenant_alpha 不得看见 10086 的流程定义
            TenantContextHolder.setTenantId("tenant_alpha");
            UserContextHolder.set("admin_alpha");
            assertThat(workflowTemplate.getDefinitionByKey("expense_approval")).isNull();

            // 在 tenant_alpha 发起字符串租户流程并在提交前触发 JDBC 事务原子回滚（SERVICE_TASK 抛错）
            workflowTemplate.saveDraft(SaveProcessDefinitionRequest.builder()
                    .processKey("alpha_flow")
                    .name("字符串租户流程")
                    .graph(complexGraph)
                    .fieldPermissions(perms)
                    .build());
            workflowTemplate.publishDefinition("alpha_flow");

            testConfig.failServiceTask.set(true);
            testConfig.events.clear();
            assertThatThrownBy(() -> workflowTemplate.startProcess(StartProcessRequest.builder()
                    .processKey("alpha_flow")
                    .businessKey("ALPHA-ROLLBACK-1")
                    .formData(Map.of("amount", 800, "dept", "RD"))
                    .build()))
                    .isInstanceOf(WorkflowException.class)
                    .extracting("resultCode").isEqualTo(WorkflowResultCode.SERVICE_TASK_FAILED);
            // 事务原子回滚验证：数据库零残留且零 afterCommit 事件泄漏
            assertThat(testConfig.events).isEmpty();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM oa_instance WHERE tenant_id = 'tenant_alpha'", Integer.class))
                    .isZero();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM oa_task WHERE tenant_id = 'tenant_alpha'", Integer.class))
                    .isZero();

            // 关闭故障注入后切回纯数字租户 10086，跑通完整：发起 -> 自动节点写 variables -> 并行分叉 -> 退回 START -> 重提 -> 跨支批准 -> JOIN 汇聚 -> END
            testConfig.failServiceTask.set(false);
            TenantContextHolder.setTenantId("10086");
            UserContextHolder.set("starter_10086");
            testConfig.events.clear();

            ProcessInstanceVO started = workflowTemplate.startProcess(StartProcessRequest.builder()
                    .processKey("expense_approval")
                    .businessKey("BIZ-10086")
                    .formData(Map.of("amount", 1500, "dept", "FIN"))
                    .ccUserIds(List.of("cc_boss"))
                    .build());
            assertThat(started.getStatus()).isEqualTo(ProcessInstanceStatus.RUNNING);
            assertThat(started.getVariables()).containsEntry("risk", "OK");
            assertThat(testConfig.events).anySatisfy(e -> assertThat(e).isInstanceOf(ProcessStartedEvent.class));
            assertThat(testConfig.events).anySatisfy(e -> assertThat(e).isInstanceOf(CcCreatedEvent.class));
            assertThat(testConfig.events).anySatisfy(e -> assertThat(e).isInstanceOf(TaskCreatedEvent.class));

            // 退回至 START 并验证在途实例切入 RETURNED 且未决分支全部注销
            WorkflowTaskVO aTask = singleTodo(workflowTemplate, started.getId(), "alice");
            UserContextHolder.set("alice");
            ProcessInstanceVO returned = workflowTemplate.returnTask(ReturnTaskRequest.builder()
                    .taskId(aTask.getId())
                    .targetNodeId("start")
                    .comment("补充预算")
                    .build());
            assertThat(returned.getStatus()).isEqualTo(ProcessInstanceStatus.RETURNED);
            assertThat(testConfig.events).anySatisfy(e -> assertThat(e).isInstanceOf(TaskCompletedEvent.class));
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM oa_execution_token WHERE instance_id = ? AND status IN ('ACTIVE','WAITING_JOIN')",
                    Integer.class, started.getId())).isZero();

            // 发起人重提触发 ProcessResubmittedEvent 与 RE_ROUTE
            UserContextHolder.set("starter_10086");
            ProcessInstanceVO resubmitted = workflowTemplate.resubmit(ResubmitProcessRequest.builder()
                    .instanceId(started.getId())
                    .formData(Map.of("amount", 900))
                    .comment("金额调整完毕")
                    .build());
            assertThat(resubmitted.getStatus()).isEqualTo(ProcessInstanceStatus.RUNNING);
            assertThat(testConfig.events).anySatisfy(e -> assertThat(e).isInstanceOf(ProcessResubmittedEvent.class));

            // 批准分支 A 与分支 B，经过 JOIN 汇聚并完成整个流程
            WorkflowTaskVO a2 = singleTodo(workflowTemplate, started.getId(), "alice");
            WorkflowTaskVO b2 = singleTodo(workflowTemplate, started.getId(), "bob");
            UserContextHolder.set("alice");
            workflowTemplate.approveTask(ApproveTaskRequest.builder().taskId(a2.getId()).build());
            UserContextHolder.set("bob");
            ProcessInstanceVO finished = workflowTemplate.approveTask(ApproveTaskRequest.builder().taskId(b2.getId()).build());
            assertThat(finished.getStatus()).isEqualTo(ProcessInstanceStatus.APPROVED);
            assertThat(testConfig.events).anySatisfy(e -> assertThat(e).isInstanceOf(ProcessCompletedEvent.class));

            // 校验审批流水、抄送收件箱以及跨租户查询隔离
            assertThat(workflowTemplate.listTaskHistories(started.getId()))
                    .extracting(h -> h.getActionType())
                    .contains(WorkflowActionType.START, WorkflowActionType.SERVICE_EXEC, WorkflowActionType.RETURN,
                            WorkflowActionType.RESUBMIT, WorkflowActionType.APPROVE);

            UserContextHolder.set("cc_boss");
            assertThat(workflowTemplate.countUnreadCc()).isEqualTo(1L);
            CcRecordQuery ccQuery = new CcRecordQuery();
            ccQuery.setReadStatus(CcReadStatus.UNREAD);
            assertThat(workflowTemplate.pageCcRecords(ccQuery).getTotal()).isEqualTo(1L);

            TenantContextHolder.setTenantId("tenant_alpha");
            ProcessInstanceQuery alphaQuery = new ProcessInstanceQuery();
            PageResult<ProcessInstanceVO> alphaInstances = workflowTemplate.pageInstances(alphaQuery);
            assertThat(alphaInstances.getTotal()).isZero();
        });
    }

    private WorkflowTaskVO singleTodo(WorkflowTemplate template, Long instanceId, String assigneeId) {
        WorkflowTaskQuery query = new WorkflowTaskQuery();
        query.setInstanceId(instanceId);
        query.setAssigneeId(assigneeId);
        List<WorkflowTaskVO> list = template.pageTodoTasks(query).getRecords();
        assertThat(list).hasSize(1);
        return list.get(0);
    }

    private static ProcessGraph buildComplexDualBranchGraph() {
        return ProcessGraph.builder()
                .nodes(List.of(
                        WorkflowNode.builder().nodeId("start").nodeName("发起").nodeType(WorkflowNodeType.START).build(),
                        WorkflowNode.builder().nodeId("svc").nodeName("风控自动节点").nodeType(WorkflowNodeType.SERVICE_TASK)
                                .handlerKey("dualRiskCheck").build(),
                        WorkflowNode.builder().nodeId("gw").nodeName("路由网关").nodeType(WorkflowNodeType.EXCLUSIVE_GATEWAY).build(),
                        WorkflowNode.builder().nodeId("ccLow").nodeName("低额知会").nodeType(WorkflowNodeType.CC_TASK)
                                .assigneeConfig(users("cc_low")).build(),
                        WorkflowNode.builder().nodeId("fork").nodeName("并行分叉").nodeType(WorkflowNodeType.PARALLEL_GATEWAY)
                                .gatewayRole(ParallelGatewayRole.FORK).build(),
                        WorkflowNode.builder().nodeId("nodeA1").nodeName("财务审批").nodeType(WorkflowNodeType.USER_TASK)
                                .assigneeConfig(users("alice")).build(),
                        WorkflowNode.builder().nodeId("nodeB1").nodeName("法务审批").nodeType(WorkflowNodeType.USER_TASK)
                                .assigneeConfig(users("bob")).build(),
                        WorkflowNode.builder().nodeId("join").nodeName("并行汇聚").nodeType(WorkflowNodeType.PARALLEL_GATEWAY)
                                .gatewayRole(ParallelGatewayRole.JOIN).build(),
                        WorkflowNode.builder().nodeId("end").nodeName("结束").nodeType(WorkflowNodeType.END).build()
                ))
                .edges(List.of(
                        edge("e1", "start", "svc"),
                        edge("e2", "svc", "gw"),
                        WorkflowEdge.builder().edgeId("e3").sourceNodeId("gw").targetNodeId("ccLow").priority(1)
                                .conditionGroup(ConditionGroup.builder().rules(List.of(
                                        ConditionRule.builder().fieldPath("form.amount").operator(ConditionOperator.LT).value(0).build()
                                )).build())
                                .properties(Map.of(
                                        "pointsList", List.of(Map.of("x", 220, "y", 160), Map.of("x", 360, "y", 240)),
                                        "labelOffset", Map.of("dx", 10, "dy", -6),
                                        "lineColor", "#fa541c"
                                ))
                                .build(),
                        WorkflowEdge.builder().edgeId("e4").sourceNodeId("gw").targetNodeId("fork").defaultEdge(true).build(),
                        edge("e5", "ccLow", "fork"),
                        edge("e6", "fork", "nodeA1"),
                        edge("e7", "fork", "nodeB1"),
                        edge("e8", "nodeA1", "join"),
                        edge("e9", "nodeB1", "join"),
                        edge("e10", "join", "end")
                ))
                .build();
    }

    private static AssigneeConfig users(String... ids) {
        return AssigneeConfig.builder().type(AssigneeType.USERS).values(List.of(ids)).build();
    }

    private static WorkflowEdge edge(String id, String src, String tgt) {
        return WorkflowEdge.builder().edgeId(id).sourceNodeId(src).targetNodeId(tgt).build();
    }

    private static String randomDb() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }

    @Configuration(proxyBeanMethods = false)
    static class DualDialectTestConfig {

        final AtomicBoolean failServiceTask = new AtomicBoolean(false);
        final List<WorkflowEvent> events = new CopyOnWriteArrayList<>();

        @Bean
        DynamicTableNameInnerInterceptor hostDynamicTableNameInnerInterceptor() {
            return new DynamicTableNameInnerInterceptor((sql, tableName) ->
                    "biz_order".equalsIgnoreCase(tableName) ? "biz_order_2026" : tableName);
        }

        @Bean
        MapperFactoryBean<BizOrderMapper> bizOrderMapper(SqlSessionFactory sqlSessionFactory) {
            MapperFactoryBean<BizOrderMapper> factory = new MapperFactoryBean<>(BizOrderMapper.class);
            factory.setSqlSessionFactory(sqlSessionFactory);
            return factory;
        }

        @Bean
        WorkflowServiceTaskHandler dualRiskCheckHandler() {
            return new WorkflowServiceTaskHandler() {
                @Override
                public String getHandlerKey() {
                    return "dualRiskCheck";
                }

                @Override
                public Map<String, Object> execute(ServiceTaskContext context) {
                    if (failServiceTask.get()) {
                        throw new IllegalStateException("模拟数据库事务原子回滚");
                    }
                    return Map.of("risk", "OK");
                }
            };
        }

        @EventListener
        public void onWorkflowEvent(WorkflowEvent event) {
            events.add(event);
        }
    }

    @Data
    @TableName("biz_order")
    static class BizOrderEntity {

        @TableId(type = IdType.ASSIGN_ID)
        private Long id;
        private Long tenantId;
        private String orderNo;
    }

    interface BizOrderMapper extends BaseMapper<BizOrderEntity> {
    }
}
