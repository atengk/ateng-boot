package io.github.atengk.boot.workflow;

import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.workflow.enums.AndSignThresholdType;
import io.github.atengk.boot.workflow.enums.AssigneeType;
import io.github.atengk.boot.workflow.enums.ConditionOperator;
import io.github.atengk.boot.workflow.enums.ParallelGatewayRole;
import io.github.atengk.boot.workflow.enums.ProcessInstanceStatus;
import io.github.atengk.boot.workflow.enums.SignType;
import io.github.atengk.boot.workflow.enums.WorkflowActionType;
import io.github.atengk.boot.workflow.enums.WorkflowNodeType;
import io.github.atengk.boot.workflow.exception.WorkflowException;
import io.github.atengk.boot.workflow.exception.WorkflowResultCode;
import io.github.atengk.boot.workflow.metrics.WorkflowMetrics;
import io.github.atengk.boot.workflow.model.graph.AndSignConfig;
import io.github.atengk.boot.workflow.model.graph.AssigneeConfig;
import io.github.atengk.boot.workflow.model.graph.ConditionGroup;
import io.github.atengk.boot.workflow.model.graph.ConditionRule;
import io.github.atengk.boot.workflow.model.graph.ProcessGraph;
import io.github.atengk.boot.workflow.model.graph.ProcessPolicy;
import io.github.atengk.boot.workflow.model.graph.WorkflowEdge;
import io.github.atengk.boot.workflow.model.graph.WorkflowNode;
import io.github.atengk.boot.workflow.model.request.ApproveTaskRequest;
import io.github.atengk.boot.workflow.model.request.SaveProcessDefinitionRequest;
import io.github.atengk.boot.workflow.model.request.StartProcessRequest;
import io.github.atengk.boot.workflow.model.request.WorkflowTaskQuery;
import io.github.atengk.boot.workflow.model.vo.ProcessInstanceVO;
import io.github.atengk.boot.workflow.model.vo.WorkflowEvent;
import io.github.atengk.boot.workflow.model.vo.WorkflowTaskVO;
import io.github.atengk.boot.workflow.properties.WorkflowProperties;
import io.github.atengk.boot.workflow.repository.memory.InMemoryCcRecordRepository;
import io.github.atengk.boot.workflow.repository.memory.InMemoryExecutionTokenRepository;
import io.github.atengk.boot.workflow.repository.memory.InMemoryProcessDefinitionRepository;
import io.github.atengk.boot.workflow.repository.memory.InMemoryProcessDefinitionVersionRepository;
import io.github.atengk.boot.workflow.repository.memory.InMemoryProcessInstanceRepository;
import io.github.atengk.boot.workflow.repository.memory.InMemoryTaskHistoryRepository;
import io.github.atengk.boot.workflow.repository.memory.InMemoryWorkflowStore;
import io.github.atengk.boot.workflow.repository.memory.InMemoryWorkflowTaskRepository;
import io.github.atengk.boot.workflow.repository.memory.InMemoryWorkflowTransactionExecutor;
import io.github.atengk.boot.workflow.spi.DefaultWorkflowEventPublisher;
import io.github.atengk.boot.workflow.spi.DefaultWorkflowOperatorProvider;
import io.github.atengk.boot.workflow.spi.DefaultWorkflowTenantProvider;
import io.github.atengk.boot.workflow.spi.LocalWorkflowLockProvider;
import io.github.atengk.boot.workflow.spi.RedisWorkflowLockProvider;
import io.github.atengk.boot.workflow.spi.ServiceTaskContext;
import io.github.atengk.boot.workflow.spi.SpringWorkflowTransactionExecutor;
import io.github.atengk.boot.workflow.spi.WorkflowLockHandle;
import io.github.atengk.boot.workflow.spi.WorkflowLockProvider;
import io.github.atengk.boot.workflow.spi.WorkflowServiceTaskHandler;
import io.github.atengk.boot.workflow.spi.WorkflowTransactionExecutor;
import io.github.atengk.boot.workflow.template.WorkflowTemplate;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 自动节点回滚、自动步数熔断、并发短锁竞争、事务后事件顺序、低基数指标与 Redis Lua 锁单元测试
 *
 * @author Ateng
 * @since 2026-12-14
 */
class WorkflowServiceTaskConcurrencyAndObservabilityTest {

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
        UserContextHolder.clear();
    }

    @Test
    void shouldExecuteServiceTaskSyncRollbackOnFailureAndTripMaxAutoSteps() {
        AtomicBoolean failNow = new AtomicBoolean(false);
        WorkflowServiceTaskHandler scoreHandler = new WorkflowServiceTaskHandler() {
            @Override
            public String getHandlerKey() {
                return "calcRiskScore";
            }

            @Override
            public Map<String, Object> execute(ServiceTaskContext context) {
                if (failNow.get()) {
                    throw new IllegalStateException("下游风控服务超时");
                }
                return Map.of("riskLevel", "LOW", "score", 95);
            }
        };

        WorkflowProperties props = new WorkflowProperties();
        props.setMaxAutoSteps(4);
        InMemoryWorkflowStore store = new InMemoryWorkflowStore(1000);
        InMemoryProcessInstanceRepository instRepo = new InMemoryProcessInstanceRepository(store);
        InMemoryWorkflowTaskRepository taskRepo = new InMemoryWorkflowTaskRepository(store);
        List<WorkflowEvent> events = new ArrayList<>();

        WorkflowTemplate template = new WorkflowTemplate(
                props,
                new InMemoryProcessDefinitionRepository(store),
                new InMemoryProcessDefinitionVersionRepository(store),
                instRepo,
                new InMemoryExecutionTokenRepository(store),
                taskRepo,
                new InMemoryTaskHistoryRepository(store),
                new InMemoryCcRecordRepository(store),
                new DefaultWorkflowTenantProvider(),
                new DefaultWorkflowOperatorProvider(),
                Collections.emptyList(),
                null,
                List.of(scoreHandler),
                events::add,
                new LocalWorkflowLockProvider(),
                new InMemoryWorkflowTransactionExecutor(store),
                null,
                Clock.systemDefaultZone()
        );

        TenantContextHolder.setTenantId("t1");
        UserContextHolder.set("starter");

        // 1. 合法执行：自动节点输出仅写入 variables（不影响 formData），并驱动排他网关
        ProcessGraph svcGraph = ProcessGraph.builder()
                .nodes(List.of(
                        WorkflowNode.builder().nodeId("start").nodeName("发起").nodeType(WorkflowNodeType.START).build(),
                        WorkflowNode.builder().nodeId("svc").nodeName("风控评分").nodeType(WorkflowNodeType.SERVICE_TASK)
                                .handlerKey("calcRiskScore").build(),
                        WorkflowNode.builder().nodeId("gw").nodeName("风险网关").nodeType(WorkflowNodeType.EXCLUSIVE_GATEWAY).build(),
                        WorkflowNode.builder().nodeId("lowTask").nodeName("快速审批").nodeType(WorkflowNodeType.USER_TASK)
                                .assigneeConfig(users("fastUser")).build(),
                        WorkflowNode.builder().nodeId("highTask").nodeName("人工复审").nodeType(WorkflowNodeType.USER_TASK)
                                .assigneeConfig(users("riskUser")).build(),
                        WorkflowNode.builder().nodeId("end").nodeName("结束").nodeType(WorkflowNodeType.END).build()
                ))
                .edges(List.of(
                        edge("e1", "start", "svc"),
                        edge("e2", "svc", "gw"),
                        WorkflowEdge.builder().edgeId("e3").sourceNodeId("gw").targetNodeId("lowTask").priority(1)
                                .conditionGroup(ConditionGroup.builder().rules(List.of(
                                        ConditionRule.builder().fieldPath("vars.riskLevel").operator(ConditionOperator.EQ).value("LOW").build()
                                )).build()).build(),
                        WorkflowEdge.builder().edgeId("e4").sourceNodeId("gw").targetNodeId("highTask").defaultEdge(true).build(),
                        edge("e5", "lowTask", "end"),
                        edge("e6", "highTask", "end")
                ))
                .build();
        template.saveDraft(SaveProcessDefinitionRequest.builder().processKey("svc_ok").name("自动节点").graph(svcGraph).build());
        template.publishDefinition("svc_ok");

        ProcessInstanceVO okInst = template.startProcess(StartProcessRequest.builder()
                .processKey("svc_ok")
                .formData(Map.of("title", "采购申请"))
                .build());
        assertThat(okInst.getVariables()).containsEntry("riskLevel", "LOW").containsEntry("score", 95);
        assertThat(okInst.getFormData()).doesNotContainKey("riskLevel");
        assertThat(taskRepo.listPendingByNodeId("t1", okInst.getId(), "lowTask")).hasSize(1);
        events.clear();

        // 2. 自动节点异常保留 cause 链并原子回滚，且零事件派发
        failNow.set(true);
        assertThatThrownBy(() -> template.startProcess(StartProcessRequest.builder().processKey("svc_ok").build()))
                .isInstanceOf(WorkflowException.class)
                .satisfies(ex -> {
                    WorkflowException wex = (WorkflowException) ex;
                    assertThat(wex.getResultCode()).isEqualTo(WorkflowResultCode.SERVICE_TASK_FAILED);
                    assertThat(wex.getCause()).isInstanceOf(IllegalStateException.class)
                            .hasMessageContaining("下游风控服务超时");
                });
        assertThat(events).isEmpty();
        assertThat(instRepo.findPage("t1", null).getTotal()).isEqualTo(1L);

        // 3. 缺失白名单 handlerKey 触发 SERVICE_TASK_NOT_FOUND
        failNow.set(false);
        ProcessGraph missingHandlerGraph = ProcessGraph.builder()
                .nodes(List.of(
                        WorkflowNode.builder().nodeId("start").nodeName("发起").nodeType(WorkflowNodeType.START).build(),
                        WorkflowNode.builder().nodeId("svcMissing").nodeName("缺失处理器").nodeType(WorkflowNodeType.SERVICE_TASK)
                                .handlerKey("unregisteredKey").build(),
                        WorkflowNode.builder().nodeId("end").nodeName("结束").nodeType(WorkflowNodeType.END).build()
                ))
                .edges(List.of(edge("e1", "start", "svcMissing"), edge("e2", "svcMissing", "end")))
                .build();
        template.saveDraft(SaveProcessDefinitionRequest.builder().processKey("svc_missing").name("缺失处理器").graph(missingHandlerGraph).build());
        template.publishDefinition("svc_missing");
        assertThatThrownBy(() -> template.startProcess(StartProcessRequest.builder().processKey("svc_missing").build()))
                .isInstanceOf(WorkflowException.class)
                .extracting("resultCode").isEqualTo(WorkflowResultCode.SERVICE_TASK_NOT_FOUND);

        // 4. 连续自动节点超过 maxAutoSteps=4 触发熔断
        ProcessGraph deepAutoGraph = ProcessGraph.builder()
                .nodes(List.of(
                        WorkflowNode.builder().nodeId("start").nodeName("发起").nodeType(WorkflowNodeType.START).build(),
                        WorkflowNode.builder().nodeId("c1").nodeName("c1").nodeType(WorkflowNodeType.CC_TASK).build(),
                        WorkflowNode.builder().nodeId("c2").nodeName("c2").nodeType(WorkflowNodeType.CC_TASK).build(),
                        WorkflowNode.builder().nodeId("c3").nodeName("c3").nodeType(WorkflowNodeType.CC_TASK).build(),
                        WorkflowNode.builder().nodeId("c4").nodeName("c4").nodeType(WorkflowNodeType.CC_TASK).build(),
                        WorkflowNode.builder().nodeId("c5").nodeName("c5").nodeType(WorkflowNodeType.CC_TASK).build(),
                        WorkflowNode.builder().nodeId("end").nodeName("结束").nodeType(WorkflowNodeType.END).build()
                ))
                .edges(List.of(
                        edge("e1", "start", "c1"),
                        edge("e2", "c1", "c2"),
                        edge("e3", "c2", "c3"),
                        edge("e4", "c3", "c4"),
                        edge("e5", "c4", "c5"),
                        edge("e6", "c5", "end")
                ))
                .build();
        template.saveDraft(SaveProcessDefinitionRequest.builder().processKey("deep_auto").name("步数熔断").graph(deepAutoGraph).build());
        template.publishDefinition("deep_auto");
        assertThatThrownBy(() -> template.startProcess(StartProcessRequest.builder().processKey("deep_auto").build()))
                .isInstanceOf(WorkflowException.class)
                .extracting("resultCode").isEqualTo(WorkflowResultCode.MAX_AUTO_STEPS_EXCEEDED);
    }

    @Test
    void shouldCoordinateConcurrentAndSignAndParallelJoinViaExternalLock() throws Exception {
        InMemoryWorkflowStore store = new InMemoryWorkflowStore(2000);
        InMemoryWorkflowTaskRepository taskRepo = new InMemoryWorkflowTaskRepository(store);
        InMemoryExecutionTokenRepository tokenRepo = new InMemoryExecutionTokenRepository(store);
        WorkflowTemplate template = new WorkflowTemplate(
                new WorkflowProperties(),
                new InMemoryProcessDefinitionRepository(store),
                new InMemoryProcessDefinitionVersionRepository(store),
                new InMemoryProcessInstanceRepository(store),
                tokenRepo,
                taskRepo,
                new InMemoryTaskHistoryRepository(store),
                new InMemoryCcRecordRepository(store),
                new DefaultWorkflowTenantProvider(),
                new DefaultWorkflowOperatorProvider(),
                Collections.emptyList(),
                null,
                Collections.emptyList(),
                event -> {
                },
                new LocalWorkflowLockProvider(),
                new InMemoryWorkflowTransactionExecutor(store),
                null,
                Clock.systemDefaultZone()
        );

        ProcessGraph parallelAndSign = ProcessGraph.builder()
                .nodes(List.of(
                        WorkflowNode.builder().nodeId("start").nodeName("发起").nodeType(WorkflowNodeType.START).build(),
                        WorkflowNode.builder().nodeId("fork").nodeName("分叉").nodeType(WorkflowNodeType.PARALLEL_GATEWAY)
                                .gatewayRole(ParallelGatewayRole.FORK).build(),
                        WorkflowNode.builder().nodeId("signA").nodeName("A会签").nodeType(WorkflowNodeType.USER_TASK)
                                .signType(SignType.AND_SIGN)
                                .andSignConfig(AndSignConfig.builder().thresholdType(AndSignThresholdType.ALL).build())
                                .assigneeConfig(users("a1", "a2", "a3")).build(),
                        WorkflowNode.builder().nodeId("taskB").nodeName("B单审").nodeType(WorkflowNodeType.USER_TASK)
                                .assigneeConfig(users("b1")).build(),
                        WorkflowNode.builder().nodeId("join").nodeName("汇聚").nodeType(WorkflowNodeType.PARALLEL_GATEWAY)
                                .gatewayRole(ParallelGatewayRole.JOIN).build(),
                        WorkflowNode.builder().nodeId("after").nodeName("汇后终审").nodeType(WorkflowNodeType.USER_TASK)
                                .assigneeConfig(users("boss")).build(),
                        WorkflowNode.builder().nodeId("end").nodeName("结束").nodeType(WorkflowNodeType.END).build()
                ))
                .edges(List.of(
                        edge("e1", "start", "fork"),
                        edge("e2", "fork", "signA"),
                        edge("e3", "fork", "taskB"),
                        edge("e4", "signA", "join"),
                        edge("e5", "taskB", "join"),
                        edge("e6", "join", "after"),
                        edge("e7", "after", "end")
                ))
                .build();

        TenantContextHolder.setTenantId("t1");
        UserContextHolder.set("starter");
        template.saveDraft(SaveProcessDefinitionRequest.builder().processKey("concurrent_flow").name("并发测试").graph(parallelAndSign).build());
        template.publishDefinition("concurrent_flow");
        ProcessInstanceVO inst = template.startProcess(StartProcessRequest.builder().processKey("concurrent_flow").build());

        List<String> actors = List.of("a1", "a2", "a3", "b1");
        List<Long> taskIds = actors.stream()
                .map(u -> {
                    WorkflowTaskQuery query = new WorkflowTaskQuery();
                    query.setInstanceId(inst.getId());
                    query.setAssigneeId(u);
                    return template.pageTodoTasks(query).getRecords().get(0).getId();
                })
                .toList();

        ExecutorService pool = Executors.newFixedThreadPool(4);
        CountDownLatch ready = new CountDownLatch(4);
        CountDownLatch go = new CountDownLatch(1);
        List<Callable<Boolean>> callables = new ArrayList<>();
        for (int i = 0; i < actors.size(); i++) {
            final String actor = actors.get(i);
            final Long taskId = taskIds.get(i);
            callables.add(() -> {
                TenantContextHolder.setTenantId("t1");
                UserContextHolder.set(actor);
                ready.countDown();
                assertThat(go.await(5, TimeUnit.SECONDS)).isTrue();
                try {
                    template.approveTask(ApproveTaskRequest.builder().taskId(taskId).build());
                    return true;
                } finally {
                    TenantContextHolder.clear();
                    UserContextHolder.clear();
                }
            });
        }
        try {
            List<Future<Boolean>> futures = new ArrayList<>();
            for (Callable<Boolean> c : callables) {
                futures.add(pool.submit(c));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            for (Future<Boolean> f : futures) {
                assertThat(f.get(10, TimeUnit.SECONDS)).isTrue();
            }
        } finally {
            pool.shutdownNow();
        }

        // 外置分段锁严格串行，汇聚后唯一生成 1 个 boss 待办
        assertThat(taskRepo.listPendingByNodeId("t1", inst.getId(), "after")).hasSize(1);
        assertThat(taskRepo.listPendingByInstanceId("t1", inst.getId())).hasSize(1);
        assertThat(tokenRepo.listOpenByInstanceId("t1", inst.getId())).hasSize(1);
    }

    @Test
    void shouldVerifyLockTxAfterCommitEventOrderingRollbackSilenceAndLowCardinalityMetrics() {
        List<String> trace = new ArrayList<>();
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        WorkflowMetrics metrics = new WorkflowMetrics(meterRegistry);

        WorkflowLockProvider tracingLock = new WorkflowLockProvider() {
            private final LocalWorkflowLockProvider delegate = new LocalWorkflowLockProvider();

            @Override
            public WorkflowLockHandle tryLock(String tenantId, Long instanceId, Duration waitTimeout, Duration leaseTime) {
                trace.add("LOCK");
                return delegate.tryLock(tenantId, instanceId, waitTimeout, leaseTime);
            }

            @Override
            public void unlock(WorkflowLockHandle handle) {
                trace.add("UNLOCK");
                delegate.unlock(handle);
            }
        };

        AbstractPlatformTransactionManager recordingTxManager = new AbstractPlatformTransactionManager() {
            @Override
            protected Object doGetTransaction() {
                return new Object();
            }

            @Override
            protected void doBegin(Object transaction, TransactionDefinition definition) {
                trace.add("TX_BEGIN");
            }

            @Override
            protected void doCommit(DefaultTransactionStatus status) {
                trace.add("TX_COMMIT");
            }

            @Override
            protected void doRollback(DefaultTransactionStatus status) {
                trace.add("TX_ROLLBACK");
            }
        };

        ApplicationEventPublisher recordingPublisher = event -> trace.add("EVENT:" + event.getClass().getSimpleName());
        AtomicBoolean failHandler = new AtomicBoolean(false);
        WorkflowServiceTaskHandler maybeFailHandler = new WorkflowServiceTaskHandler() {
            @Override
            public String getHandlerKey() {
                return "txCheck";
            }

            @Override
            public Map<String, Object> execute(ServiceTaskContext context) {
                if (failHandler.get()) {
                    throw new RuntimeException("强制事务回滚");
                }
                return Collections.emptyMap();
            }
        };

        InMemoryWorkflowStore store = new InMemoryWorkflowStore(1000);
        WorkflowTemplate template = new WorkflowTemplate(
                new WorkflowProperties(),
                new InMemoryProcessDefinitionRepository(store),
                new InMemoryProcessDefinitionVersionRepository(store),
                new InMemoryProcessInstanceRepository(store),
                new InMemoryExecutionTokenRepository(store),
                new InMemoryWorkflowTaskRepository(store),
                new InMemoryTaskHistoryRepository(store),
                new InMemoryCcRecordRepository(store),
                new DefaultWorkflowTenantProvider(),
                new DefaultWorkflowOperatorProvider(),
                Collections.emptyList(),
                null,
                List.of(maybeFailHandler),
                new DefaultWorkflowEventPublisher(recordingPublisher),
                tracingLock,
                new SpringWorkflowTransactionExecutor(recordingTxManager),
                metrics,
                Clock.systemDefaultZone()
        );

        ProcessGraph graph = ProcessGraph.builder()
                .nodes(List.of(
                        WorkflowNode.builder().nodeId("start").nodeName("发起").nodeType(WorkflowNodeType.START).build(),
                        WorkflowNode.builder().nodeId("svc").nodeName("自动").nodeType(WorkflowNodeType.SERVICE_TASK)
                                .handlerKey("txCheck").build(),
                        WorkflowNode.builder().nodeId("u1").nodeName("审批").nodeType(WorkflowNodeType.USER_TASK)
                                .assigneeConfig(users("alice")).build(),
                        WorkflowNode.builder().nodeId("end").nodeName("结束").nodeType(WorkflowNodeType.END).build()
                ))
                .edges(List.of(edge("e1", "start", "svc"), edge("e2", "svc", "u1"), edge("e3", "u1", "end")))
                .build();

        TenantContextHolder.setTenantId("tenant_secret");
        UserContextHolder.set("starter");
        template.saveDraft(SaveProcessDefinitionRequest.builder().processKey("tx_order").name("事务顺序").graph(graph).build());
        template.publishDefinition("tx_order");

        trace.clear();
        ProcessInstanceVO inst = template.startProcess(StartProcessRequest.builder().processKey("tx_order").build());
        assertThat(trace).containsExactly(
                "LOCK",
                "TX_BEGIN",
                "TX_COMMIT",
                "EVENT:ProcessStartedEvent",
                "EVENT:TaskCreatedEvent",
                "UNLOCK"
        );

        trace.clear();
        UserContextHolder.set("alice");
        WorkflowTaskQuery aliceQuery = new WorkflowTaskQuery();
        aliceQuery.setInstanceId(inst.getId());
        WorkflowTaskVO aliceTask = template.pageTodoTasks(aliceQuery)
                .getRecords().get(0);
        template.approveTask(ApproveTaskRequest.builder().taskId(aliceTask.getId()).build());
        assertThat(trace).containsExactly(
                "LOCK",
                "TX_BEGIN",
                "TX_COMMIT",
                "EVENT:TaskCompletedEvent",
                "EVENT:ProcessCompletedEvent",
                "UNLOCK"
        );

        // 事务回滚时零事件且严格保持 LOCK -> TX_BEGIN -> TX_ROLLBACK -> UNLOCK
        failHandler.set(true);
        trace.clear();
        UserContextHolder.set("starter");
        assertThatThrownBy(() -> template.startProcess(StartProcessRequest.builder().processKey("tx_order").build()))
                .isInstanceOf(WorkflowException.class);
        assertThat(trace).containsExactly("LOCK", "TX_BEGIN", "TX_ROLLBACK", "UNLOCK");

        // 校验低基数指标标签严格收敛于 status 与 action，禁止高基数维度
        Counter startedCounter = meterRegistry.get(WorkflowMetrics.INSTANCES_STARTED_METRIC).counter();
        assertThat(startedCounter.count()).isEqualTo(1.0d);
        Counter completedCounter = meterRegistry.get(WorkflowMetrics.INSTANCES_COMPLETED_METRIC)
                .tag(WorkflowMetrics.TAG_STATUS, ProcessInstanceStatus.APPROVED.getCode()).counter();
        assertThat(completedCounter.count()).isEqualTo(1.0d);
        assertThat(meterRegistry.get(WorkflowMetrics.TASK_ACTIONS_METRIC)
                .tag(WorkflowMetrics.TAG_ACTION, WorkflowActionType.APPROVE.getCode()).counter().count()).isEqualTo(1.0d);

        for (Counter counter : meterRegistry.find(WorkflowMetrics.INSTANCES_COMPLETED_METRIC).counters()) {
            List<String> keys = counter.getId().getTags().stream().map(Tag::getKey).toList();
            assertThat(keys).containsOnly(WorkflowMetrics.TAG_STATUS);
        }
        for (Counter counter : meterRegistry.find(WorkflowMetrics.TASK_ACTIONS_METRIC).counters()) {
            List<String> keys = counter.getId().getTags().stream().map(Tag::getKey).toList();
            assertThat(keys).containsOnly(WorkflowMetrics.TAG_ACTION);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldAcquireAndReleaseRedisLuaLockAndThrowOnTimeout() {
        StringRedisTemplate redisTemplate = Mockito.mock(StringRedisTemplate.class);
        RedisWorkflowLockProvider provider = new RedisWorkflowLockProvider(redisTemplate, "ateng:wf:lock:");

        when(redisTemplate.execute(any(RedisScript.class), anyList(), anyString(), anyString()))
                .thenReturn(1L);
        when(redisTemplate.execute(any(RedisScript.class), anyList(), anyString()))
                .thenReturn(1L);

        WorkflowLockHandle handle = provider.tryLock("t1", 99L, Duration.ofMillis(50), Duration.ofSeconds(10));
        assertThat(handle.getLockKey()).isEqualTo("ateng:wf:lock:t1:99");
        assertThat(handle.getOwnerToken()).isNotBlank();
        provider.unlock(handle);

        verify(redisTemplate).execute(any(RedisScript.class), Mockito.eq(List.of("ateng:wf:lock:t1:99")),
                Mockito.eq(handle.getOwnerToken()), Mockito.eq("10000"));
        verify(redisTemplate).execute(any(RedisScript.class), Mockito.eq(List.of("ateng:wf:lock:t1:99")),
                Mockito.eq(handle.getOwnerToken()));

        // 获取超时应抛出 LOCK_ACQUIRE_FAILED
        when(redisTemplate.execute(any(RedisScript.class), anyList(), anyString(), anyString()))
                .thenReturn(0L);
        assertThatThrownBy(() -> provider.tryLock("t1", 99L, Duration.ZERO, Duration.ofSeconds(10)))
                .isInstanceOf(WorkflowException.class)
                .extracting("resultCode").isEqualTo(WorkflowResultCode.LOCK_ACQUIRE_FAILED);
    }

    @Test
    void shouldPreventDuplicateActiveBusinessKeyUnderConcurrentStart() throws Exception {
        InMemoryWorkflowStore store = new InMemoryWorkflowStore(1000);
        InMemoryProcessInstanceRepository instRepo = new InMemoryProcessInstanceRepository(store);
        WorkflowTemplate template = new WorkflowTemplate(
                new WorkflowProperties(),
                new InMemoryProcessDefinitionRepository(store),
                new InMemoryProcessDefinitionVersionRepository(store),
                instRepo,
                new InMemoryExecutionTokenRepository(store),
                new InMemoryWorkflowTaskRepository(store),
                new InMemoryTaskHistoryRepository(store),
                new InMemoryCcRecordRepository(store),
                new DefaultWorkflowTenantProvider(),
                new DefaultWorkflowOperatorProvider(),
                Collections.emptyList(),
                null,
                Collections.emptyList(),
                event -> {
                },
                new LocalWorkflowLockProvider(),
                new InMemoryWorkflowTransactionExecutor(store),
                null,
                Clock.systemDefaultZone()
        );

        ProcessGraph simpleGraph = ProcessGraph.builder()
                .nodes(List.of(
                        WorkflowNode.builder().nodeId("start").nodeName("发起").nodeType(WorkflowNodeType.START).build(),
                        WorkflowNode.builder().nodeId("u1").nodeName("审批").nodeType(WorkflowNodeType.USER_TASK)
                                .assigneeConfig(users("alice")).build(),
                        WorkflowNode.builder().nodeId("end").nodeName("结束").nodeType(WorkflowNodeType.END).build()
                ))
                .edges(List.of(edge("e1", "start", "u1"), edge("e2", "u1", "end")))
                .build();

        TenantContextHolder.setTenantId("t1");
        UserContextHolder.set("admin");
        template.saveDraft(SaveProcessDefinitionRequest.builder()
                .processKey("dup_biz_flow")
                .name("防重流程")
                .graph(simpleGraph)
                .policy(ProcessPolicy.builder().preventDuplicateActiveBusinessKey(true).build())
                .build());
        template.publishDefinition("dup_biz_flow");

        int concurrency = 6;
        ExecutorService pool = Executors.newFixedThreadPool(concurrency);
        CountDownLatch ready = new CountDownLatch(concurrency);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger successCount = new AtomicInteger(0);
        AtomicInteger duplicateCount = new AtomicInteger(0);
        try {
            List<Future<Void>> futures = new ArrayList<>();
            for (int i = 0; i < concurrency; i++) {
                futures.add(pool.submit(() -> {
                    TenantContextHolder.setTenantId("t1");
                    UserContextHolder.set("starter");
                    ready.countDown();
                    assertThat(go.await(5, TimeUnit.SECONDS)).isTrue();
                    try {
                        template.startProcess(StartProcessRequest.builder()
                                .processKey("dup_biz_flow")
                                .businessKey("CONCURRENT-BIZ-001")
                                .build());
                        successCount.incrementAndGet();
                    } catch (WorkflowException ex) {
                        if (ex.getResultCode() == WorkflowResultCode.DUPLICATE_ACTIVE_BUSINESS_KEY) {
                            duplicateCount.incrementAndGet();
                        } else {
                            throw ex;
                        }
                    } finally {
                        TenantContextHolder.clear();
                        UserContextHolder.clear();
                    }
                    return null;
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            for (Future<Void> f : futures) {
                f.get(10, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(successCount.get()).isEqualTo(1);
        assertThat(duplicateCount.get()).isEqualTo(concurrency - 1);
        assertThat(instRepo.findPage("t1", null).getTotal()).isEqualTo(1L);
    }

    @Test
    void shouldEnforceGlobalMaxAutoStepsAcrossNestedParallelFork() {
        WorkflowProperties props = new WorkflowProperties();
        props.setMaxAutoSteps(4);
        InMemoryWorkflowStore store = new InMemoryWorkflowStore(1000);
        WorkflowTemplate template = new WorkflowTemplate(
                props,
                new InMemoryProcessDefinitionRepository(store),
                new InMemoryProcessDefinitionVersionRepository(store),
                new InMemoryProcessInstanceRepository(store),
                new InMemoryExecutionTokenRepository(store),
                new InMemoryWorkflowTaskRepository(store),
                new InMemoryTaskHistoryRepository(store),
                new InMemoryCcRecordRepository(store),
                new DefaultWorkflowTenantProvider(),
                new DefaultWorkflowOperatorProvider(),
                Collections.emptyList(),
                null,
                Collections.emptyList(),
                event -> {
                },
                new LocalWorkflowLockProvider(),
                new InMemoryWorkflowTransactionExecutor(store),
                null,
                Clock.systemDefaultZone()
        );

        ProcessGraph nestedParallelAuto = ProcessGraph.builder()
                .nodes(List.of(
                        WorkflowNode.builder().nodeId("start").nodeName("发起").nodeType(WorkflowNodeType.START).build(),
                        WorkflowNode.builder().nodeId("fork1").nodeName("外分叉").nodeType(WorkflowNodeType.PARALLEL_GATEWAY)
                                .gatewayRole(ParallelGatewayRole.FORK).build(),
                        WorkflowNode.builder().nodeId("c1").nodeName("c1").nodeType(WorkflowNodeType.CC_TASK).build(),
                        WorkflowNode.builder().nodeId("fork2").nodeName("内分叉").nodeType(WorkflowNodeType.PARALLEL_GATEWAY)
                                .gatewayRole(ParallelGatewayRole.FORK).build(),
                        WorkflowNode.builder().nodeId("c2").nodeName("c2").nodeType(WorkflowNodeType.CC_TASK).build(),
                        WorkflowNode.builder().nodeId("c3").nodeName("c3").nodeType(WorkflowNodeType.CC_TASK).build(),
                        WorkflowNode.builder().nodeId("join2").nodeName("内汇聚").nodeType(WorkflowNodeType.PARALLEL_GATEWAY)
                                .gatewayRole(ParallelGatewayRole.JOIN).build(),
                        WorkflowNode.builder().nodeId("c4").nodeName("c4").nodeType(WorkflowNodeType.CC_TASK).build(),
                        WorkflowNode.builder().nodeId("join1").nodeName("外汇聚").nodeType(WorkflowNodeType.PARALLEL_GATEWAY)
                                .gatewayRole(ParallelGatewayRole.JOIN).build(),
                        WorkflowNode.builder().nodeId("u1").nodeName("终审").nodeType(WorkflowNodeType.USER_TASK)
                                .assigneeConfig(users("boss")).build(),
                        WorkflowNode.builder().nodeId("end").nodeName("结束").nodeType(WorkflowNodeType.END).build()
                ))
                .edges(List.of(
                        edge("e1", "start", "fork1"),
                        edge("e2", "fork1", "c1"),
                        edge("e3", "fork1", "c4"),
                        edge("e4", "c1", "fork2"),
                        edge("e5", "fork2", "c2"),
                        edge("e6", "fork2", "c3"),
                        edge("e7", "c2", "join2"),
                        edge("e8", "c3", "join2"),
                        edge("e9", "join2", "join1"),
                        edge("e10", "c4", "join1"),
                        edge("e11", "join1", "u1"),
                        edge("e12", "u1", "end")
                ))
                .build();

        TenantContextHolder.setTenantId("t1");
        UserContextHolder.set("starter");
        template.saveDraft(SaveProcessDefinitionRequest.builder()
                .processKey("nested_fork_steps")
                .name("嵌套并行步数护栏")
                .graph(nestedParallelAuto)
                .build());
        template.publishDefinition("nested_fork_steps");

        assertThatThrownBy(() -> template.startProcess(StartProcessRequest.builder()
                .processKey("nested_fork_steps")
                .build()))
                .isInstanceOf(WorkflowException.class)
                .extracting("resultCode").isEqualTo(WorkflowResultCode.MAX_AUTO_STEPS_EXCEEDED);
    }

    @Test
    void shouldDeferCustomWorkflowEventPublisherUntilAfterCommitAndSilenceOnRollback() {
        List<String> trace = new ArrayList<>();
        AtomicBoolean failOnCommit = new AtomicBoolean(false);
        AtomicBoolean failServiceTask = new AtomicBoolean(false);

        WorkflowLockProvider tracingLock = new WorkflowLockProvider() {
            private final LocalWorkflowLockProvider delegate = new LocalWorkflowLockProvider();

            @Override
            public WorkflowLockHandle tryLock(String tenantId, Long instanceId, Duration waitTimeout, Duration leaseTime) {
                trace.add("LOCK");
                return delegate.tryLock(tenantId, instanceId, waitTimeout, leaseTime);
            }

            @Override
            public void unlock(WorkflowLockHandle handle) {
                trace.add("UNLOCK");
                delegate.unlock(handle);
            }
        };

        AbstractPlatformTransactionManager recordingTxManager = new AbstractPlatformTransactionManager() {
            @Override
            protected Object doGetTransaction() {
                return new Object();
            }

            @Override
            protected void doBegin(Object transaction, TransactionDefinition definition) {
                trace.add("TX_BEGIN");
            }

            @Override
            protected void doCommit(DefaultTransactionStatus status) {
                if (failOnCommit.get()) {
                    throw new TransactionSystemException("模拟提交阶段失败");
                }
                trace.add("TX_COMMIT");
            }

            @Override
            protected void doRollback(DefaultTransactionStatus status) {
                trace.add("TX_ROLLBACK");
            }
        };

        WorkflowServiceTaskHandler handler = new WorkflowServiceTaskHandler() {
            @Override
            public String getHandlerKey() {
                return "customEventGuard";
            }

            @Override
            public Map<String, Object> execute(ServiceTaskContext context) {
                if (failServiceTask.get()) {
                    throw new IllegalStateException("自动节点异常回滚");
                }
                return Collections.emptyMap();
            }
        };

        InMemoryWorkflowStore store = new InMemoryWorkflowStore(1000);
        WorkflowTemplate template = new WorkflowTemplate(
                new WorkflowProperties(),
                new InMemoryProcessDefinitionRepository(store),
                new InMemoryProcessDefinitionVersionRepository(store),
                new InMemoryProcessInstanceRepository(store),
                new InMemoryExecutionTokenRepository(store),
                new InMemoryWorkflowTaskRepository(store),
                new InMemoryTaskHistoryRepository(store),
                new InMemoryCcRecordRepository(store),
                new DefaultWorkflowTenantProvider(),
                new DefaultWorkflowOperatorProvider(),
                Collections.emptyList(),
                null,
                List.of(handler),
                // 自定义裸 SPI（未主动调用 TransactionUtil）
                event -> trace.add("CUSTOM_EVENT:" + event.getClass().getSimpleName()),
                tracingLock,
                new SpringWorkflowTransactionExecutor(recordingTxManager),
                null,
                Clock.systemDefaultZone()
        );

        ProcessGraph graph = ProcessGraph.builder()
                .nodes(List.of(
                        WorkflowNode.builder().nodeId("start").nodeName("发起").nodeType(WorkflowNodeType.START).build(),
                        WorkflowNode.builder().nodeId("svc").nodeName("自动").nodeType(WorkflowNodeType.SERVICE_TASK)
                                .handlerKey("customEventGuard").build(),
                        WorkflowNode.builder().nodeId("u1").nodeName("审批").nodeType(WorkflowNodeType.USER_TASK)
                                .assigneeConfig(users("alice")).build(),
                        WorkflowNode.builder().nodeId("end").nodeName("结束").nodeType(WorkflowNodeType.END).build()
                ))
                .edges(List.of(edge("e1", "start", "svc"), edge("e2", "svc", "u1"), edge("e3", "u1", "end")))
                .build();

        TenantContextHolder.setTenantId("t1");
        UserContextHolder.set("starter");
        template.saveDraft(SaveProcessDefinitionRequest.builder().processKey("custom_evt").name("自定义事件提交后测试").graph(graph).build());
        template.publishDefinition("custom_evt");

        // 1. 正常提交：自定义 SPI 事件严格在 TX_COMMIT 之后触发
        trace.clear();
        template.startProcess(StartProcessRequest.builder().processKey("custom_evt").build());
        assertThat(trace).containsExactly(
                "LOCK",
                "TX_BEGIN",
                "TX_COMMIT",
                "CUSTOM_EVENT:ProcessStartedEvent",
                "CUSTOM_EVENT:TaskCreatedEvent",
                "UNLOCK"
        );

        // 2. 提交阶段异常（即使业务 action 已成功返回且调用了 flushDeferredBatch）：自定义 SPI 零幽灵事件
        trace.clear();
        failOnCommit.set(true);
        assertThatThrownBy(() -> template.startProcess(StartProcessRequest.builder().processKey("custom_evt").build()))
                .isInstanceOf(TransactionSystemException.class);
        assertThat(trace).noneMatch(s -> s.startsWith("CUSTOM_EVENT:"));
        assertThat(trace).containsExactly("LOCK", "TX_BEGIN", "UNLOCK");

        // 3. 自动节点异常回滚：自定义 SPI 零幽灵事件
        failOnCommit.set(false);
        failServiceTask.set(true);
        trace.clear();
        assertThatThrownBy(() -> template.startProcess(StartProcessRequest.builder().processKey("custom_evt").build()))
                .isInstanceOf(WorkflowException.class);
        assertThat(trace).containsExactly("LOCK", "TX_BEGIN", "TX_ROLLBACK", "UNLOCK");
    }

    private static AssigneeConfig users(String... ids) {
        return AssigneeConfig.builder().type(AssigneeType.USERS).values(List.of(ids)).build();
    }

    private static WorkflowEdge edge(String id, String src, String tgt) {
        return WorkflowEdge.builder().edgeId(id).sourceNodeId(src).targetNodeId(tgt).build();
    }
}
