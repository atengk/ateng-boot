package io.github.atengk.boot.workflow.template;

import io.github.atengk.boot.core.model.PageResult;
import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.core.util.TransactionUtil;
import io.github.atengk.boot.workflow.core.AssigneeResolutionService;
import io.github.atengk.boot.workflow.core.DefaultWorkflowConditionEvaluator;
import io.github.atengk.boot.workflow.core.FieldPermissionGuard;
import io.github.atengk.boot.workflow.core.ProcessGraphTopology;
import io.github.atengk.boot.workflow.core.ProcessGraphValidator;
import io.github.atengk.boot.workflow.core.WorkflowDomainMapper;
import io.github.atengk.boot.workflow.enums.AndSignRejectPolicy;
import io.github.atengk.boot.workflow.enums.AndSignThresholdType;
import io.github.atengk.boot.workflow.enums.CcReadStatus;
import io.github.atengk.boot.workflow.enums.EmptyAssigneePolicy;
import io.github.atengk.boot.workflow.enums.ExecutionTokenStatus;
import io.github.atengk.boot.workflow.enums.FieldPermission;
import io.github.atengk.boot.workflow.enums.ParallelGatewayRole;
import io.github.atengk.boot.workflow.enums.ProcessDefinitionStatus;
import io.github.atengk.boot.workflow.enums.ProcessInstanceStatus;
import io.github.atengk.boot.workflow.enums.SignType;
import io.github.atengk.boot.workflow.enums.WithdrawPolicy;
import io.github.atengk.boot.workflow.enums.WorkflowActionType;
import io.github.atengk.boot.workflow.enums.WorkflowNodeType;
import io.github.atengk.boot.workflow.enums.WorkflowTaskStatus;
import io.github.atengk.boot.workflow.event.CcCreatedEvent;
import io.github.atengk.boot.workflow.event.ProcessCompletedEvent;
import io.github.atengk.boot.workflow.event.ProcessResubmittedEvent;
import io.github.atengk.boot.workflow.event.ProcessStartedEvent;
import io.github.atengk.boot.workflow.event.TaskCompletedEvent;
import io.github.atengk.boot.workflow.event.TaskCreatedEvent;
import io.github.atengk.boot.workflow.exception.WorkflowException;
import io.github.atengk.boot.workflow.exception.WorkflowResultCode;
import io.github.atengk.boot.workflow.metrics.WorkflowMetricsRecorder;
import io.github.atengk.boot.workflow.model.domain.CcRecord;
import io.github.atengk.boot.workflow.model.domain.ExecutionToken;
import io.github.atengk.boot.workflow.model.domain.ProcessDefinition;
import io.github.atengk.boot.workflow.model.domain.ProcessDefinitionVersion;
import io.github.atengk.boot.workflow.model.domain.ProcessInstance;
import io.github.atengk.boot.workflow.model.domain.TaskHistory;
import io.github.atengk.boot.workflow.model.domain.WorkflowTask;
import io.github.atengk.boot.workflow.model.graph.AndSignConfig;
import io.github.atengk.boot.workflow.model.graph.GraphValidationResult;
import io.github.atengk.boot.workflow.model.graph.ProcessGraph;
import io.github.atengk.boot.workflow.model.graph.ProcessPolicy;
import io.github.atengk.boot.workflow.model.graph.WorkflowEdge;
import io.github.atengk.boot.workflow.model.graph.WorkflowNode;
import io.github.atengk.boot.workflow.model.request.ApproveTaskRequest;
import io.github.atengk.boot.workflow.model.request.CcProcessRequest;
import io.github.atengk.boot.workflow.model.request.CcRecordQuery;
import io.github.atengk.boot.workflow.model.request.ProcessDefinitionQuery;
import io.github.atengk.boot.workflow.model.request.ProcessInstanceQuery;
import io.github.atengk.boot.workflow.model.request.ReassignTaskRequest;
import io.github.atengk.boot.workflow.model.request.RejectTaskRequest;
import io.github.atengk.boot.workflow.model.request.ResubmitProcessRequest;
import io.github.atengk.boot.workflow.model.request.ReturnTaskRequest;
import io.github.atengk.boot.workflow.model.request.SaveProcessDefinitionRequest;
import io.github.atengk.boot.workflow.model.request.StartProcessRequest;
import io.github.atengk.boot.workflow.model.request.TerminateInstanceRequest;
import io.github.atengk.boot.workflow.model.request.TransferTaskRequest;
import io.github.atengk.boot.workflow.model.request.WithdrawProcessRequest;
import io.github.atengk.boot.workflow.model.request.WorkflowTaskQuery;
import io.github.atengk.boot.workflow.model.vo.CcRecordVO;
import io.github.atengk.boot.workflow.model.vo.ProcessDefinitionVO;
import io.github.atengk.boot.workflow.model.vo.ProcessDefinitionVersionVO;
import io.github.atengk.boot.workflow.model.vo.ProcessInstanceVO;
import io.github.atengk.boot.workflow.model.vo.ReturnableNodeVO;
import io.github.atengk.boot.workflow.model.vo.TaskHistoryVO;
import io.github.atengk.boot.workflow.model.vo.WorkflowEvent;
import io.github.atengk.boot.workflow.model.vo.WorkflowTaskVO;
import io.github.atengk.boot.workflow.properties.WorkflowProperties;
import io.github.atengk.boot.workflow.spi.AssigneeResolveContext;
import io.github.atengk.boot.workflow.spi.ConditionEvaluationContext;
import io.github.atengk.boot.workflow.spi.DefaultWorkflowEventPublisher;
import io.github.atengk.boot.workflow.spi.ServiceTaskContext;
import io.github.atengk.boot.workflow.spi.WorkflowAssigneeResolver;
import io.github.atengk.boot.workflow.spi.WorkflowConditionEvaluator;
import io.github.atengk.boot.workflow.spi.WorkflowEventPublisher;
import io.github.atengk.boot.workflow.spi.WorkflowLockHandle;
import io.github.atengk.boot.workflow.spi.WorkflowLockProvider;
import io.github.atengk.boot.workflow.spi.WorkflowOperatorProvider;
import io.github.atengk.boot.workflow.spi.WorkflowServiceTaskHandler;
import io.github.atengk.boot.workflow.spi.WorkflowTenantProvider;
import io.github.atengk.boot.workflow.spi.WorkflowTransactionExecutor;
import io.github.atengk.boot.workflow.spi.repository.CcRecordRepository;
import io.github.atengk.boot.workflow.spi.repository.ExecutionTokenRepository;
import io.github.atengk.boot.workflow.spi.repository.ProcessDefinitionRepository;
import io.github.atengk.boot.workflow.spi.repository.ProcessDefinitionVersionRepository;
import io.github.atengk.boot.workflow.spi.repository.ProcessInstanceRepository;
import io.github.atengk.boot.workflow.spi.repository.TaskHistoryRepository;
import io.github.atengk.boot.workflow.spi.repository.WorkflowTaskRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/**
 * 轻量持久化审批工作流引擎对外唯一无状态编程主操作门面
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class WorkflowTemplate {

    private static final Logger log = LoggerFactory.getLogger(WorkflowTemplate.class);

    /**
     * 事务提交前事件与指标暂存缓冲，保障仅当动作成功时派发并在 finally 确定清理
     */
    private static final ThreadLocal<DeferredBatch> DEFERRED_BATCH = new ThreadLocal<>();

    private final WorkflowProperties properties;
    private final ProcessDefinitionRepository definitionRepository;
    private final ProcessDefinitionVersionRepository versionRepository;
    private final ProcessInstanceRepository instanceRepository;
    private final ExecutionTokenRepository tokenRepository;
    private final WorkflowTaskRepository taskRepository;
    private final TaskHistoryRepository historyRepository;
    private final CcRecordRepository ccRecordRepository;
    private final WorkflowTenantProvider tenantProvider;
    private final WorkflowOperatorProvider operatorProvider;
    private final WorkflowConditionEvaluator conditionEvaluator;
    private final WorkflowEventPublisher eventPublisher;
    private final WorkflowLockProvider lockProvider;
    private final WorkflowTransactionExecutor transactionExecutor;
    private final WorkflowMetricsRecorder metricsRecorder;
    private final ProcessGraphValidator graphValidator;
    private final FieldPermissionGuard fieldPermissionGuard;
    private final AssigneeResolutionService assigneeService;
    private final Map<String, WorkflowServiceTaskHandler> serviceTaskHandlers;
    private final Clock clock;

    /**
     * 兼容 16 参数构造方法（默认采用直通事务与空操作指标记录器）
     */
    public WorkflowTemplate(WorkflowProperties properties,
                            ProcessDefinitionRepository definitionRepository,
                            ProcessDefinitionVersionRepository versionRepository,
                            ProcessInstanceRepository instanceRepository,
                            ExecutionTokenRepository tokenRepository,
                            WorkflowTaskRepository taskRepository,
                            TaskHistoryRepository historyRepository,
                            CcRecordRepository ccRecordRepository,
                            WorkflowTenantProvider tenantProvider,
                            WorkflowOperatorProvider operatorProvider,
                            List<WorkflowAssigneeResolver> assigneeResolvers,
                            WorkflowConditionEvaluator conditionEvaluator,
                            List<WorkflowServiceTaskHandler> serviceTaskHandlers,
                            WorkflowEventPublisher eventPublisher,
                            WorkflowLockProvider lockProvider,
                            Clock clock) {
        this(properties,
                definitionRepository,
                versionRepository,
                instanceRepository,
                tokenRepository,
                taskRepository,
                historyRepository,
                ccRecordRepository,
                tenantProvider,
                operatorProvider,
                assigneeResolvers,
                conditionEvaluator,
                serviceTaskHandlers,
                eventPublisher,
                lockProvider,
                null,
                null,
                clock);
    }

    /**
     * 完整构造工作流编程主操作门面
     */
    public WorkflowTemplate(WorkflowProperties properties,
                            ProcessDefinitionRepository definitionRepository,
                            ProcessDefinitionVersionRepository versionRepository,
                            ProcessInstanceRepository instanceRepository,
                            ExecutionTokenRepository tokenRepository,
                            WorkflowTaskRepository taskRepository,
                            TaskHistoryRepository historyRepository,
                            CcRecordRepository ccRecordRepository,
                            WorkflowTenantProvider tenantProvider,
                            WorkflowOperatorProvider operatorProvider,
                            List<WorkflowAssigneeResolver> assigneeResolvers,
                            WorkflowConditionEvaluator conditionEvaluator,
                            List<WorkflowServiceTaskHandler> serviceTaskHandlers,
                            WorkflowEventPublisher eventPublisher,
                            WorkflowLockProvider lockProvider,
                            WorkflowTransactionExecutor transactionExecutor,
                            WorkflowMetricsRecorder metricsRecorder,
                            Clock clock) {
        this.properties = Objects.requireNonNull(properties, "properties 不能为空");
        this.definitionRepository = Objects.requireNonNull(definitionRepository, "definitionRepository 不能为空");
        this.versionRepository = Objects.requireNonNull(versionRepository, "versionRepository 不能为空");
        this.instanceRepository = Objects.requireNonNull(instanceRepository, "instanceRepository 不能为空");
        this.tokenRepository = Objects.requireNonNull(tokenRepository, "tokenRepository 不能为空");
        this.taskRepository = Objects.requireNonNull(taskRepository, "taskRepository 不能为空");
        this.historyRepository = Objects.requireNonNull(historyRepository, "historyRepository 不能为空");
        this.ccRecordRepository = Objects.requireNonNull(ccRecordRepository, "ccRecordRepository 不能为空");
        this.tenantProvider = Objects.requireNonNull(tenantProvider, "tenantProvider 不能为空");
        this.operatorProvider = Objects.requireNonNull(operatorProvider, "operatorProvider 不能为空");
        this.conditionEvaluator = conditionEvaluator != null ? conditionEvaluator : new DefaultWorkflowConditionEvaluator(properties);
        this.eventPublisher = eventPublisher != null ? eventPublisher : event -> {
        };
        this.lockProvider = Objects.requireNonNull(lockProvider, "lockProvider 不能为空");
        this.transactionExecutor = transactionExecutor != null ? transactionExecutor : WorkflowTransactionExecutor.direct();
        this.metricsRecorder = metricsRecorder != null ? metricsRecorder : WorkflowMetricsRecorder.noop();
        this.graphValidator = new ProcessGraphValidator();
        this.fieldPermissionGuard = new FieldPermissionGuard();
        this.assigneeService = new AssigneeResolutionService(assigneeResolvers);
        this.serviceTaskHandlers = indexServiceHandlers(serviceTaskHandlers);
        this.clock = clock != null ? clock : Clock.systemDefaultZone();
    }

    private static Map<String, WorkflowServiceTaskHandler> indexServiceHandlers(List<WorkflowServiceTaskHandler> handlers) {
        if (CollectionUtils.isEmpty(handlers)) {
            return Collections.emptyMap();
        }
        Map<String, WorkflowServiceTaskHandler> map = new LinkedHashMap<>();
        for (WorkflowServiceTaskHandler handler : handlers) {
            if (handler != null && StringUtils.hasText(handler.getHandlerKey())) {
                map.put(handler.getHandlerKey().trim(), handler);
            }
        }
        return Collections.unmodifiableMap(map);
    }

    // ==================== 流程定义管理与预检 ====================

    /**
     * 只读无副作用干跑校验流程图拓扑与分支配置
     *
     * @param graph 待校验流程图
     * @return 结构化预检结果
     */
    public GraphValidationResult validateDefinition(ProcessGraph graph) {
        return graphValidator.validate(graph);
    }

    /**
     * 保存或更新流程定义草稿
     *
     * @param request 保存草稿请求
     * @return 流程定义视图对象
     */
    public ProcessDefinitionVO saveDraft(SaveProcessDefinitionRequest request) {
        if (request == null || !StringUtils.hasText(request.getProcessKey()) || !StringUtils.hasText(request.getName())) {
            throw new WorkflowException(WorkflowResultCode.INVALID_PARAMETER, "processKey 与 name 不能为空");
        }
        String tenantId = resolveTenantId();
        String operatorId = requireOperatorId();
        String processKey = request.getProcessKey().trim();

        ProcessDefinition existing = definitionRepository.findByProcessKey(tenantId, processKey);
        if (existing == null) {
            ProcessDefinition created = ProcessDefinition.builder()
                    .tenantId(tenantId)
                    .processKey(processKey)
                    .name(request.getName().trim())
                    .category(trimOrNull(request.getCategory()))
                    .status(ProcessDefinitionStatus.DRAFT)
                    .latestVersion(0)
                    .publishedVersion(null)
                    .draftGraph(request.getGraph())
                    .draftFormSchema(request.getFormSchema() != null ? request.getFormSchema() : new LinkedHashMap<>())
                    .draftFieldPermissions(request.getFieldPermissions() != null ? request.getFieldPermissions() : new LinkedHashMap<>())
                    .draftPolicy(request.getPolicy() != null ? request.getPolicy() : new ProcessPolicy())
                    .createBy(operatorId)
                    .updateBy(operatorId)
                    .build();
            return WorkflowDomainMapper.toDefinitionVO(definitionRepository.save(created));
        }

        Integer expectedVersion = existing.getVersion();
        existing.setName(request.getName().trim());
        existing.setCategory(trimOrNull(request.getCategory()));
        existing.setDraftGraph(request.getGraph());
        existing.setDraftFormSchema(request.getFormSchema() != null ? request.getFormSchema() : new LinkedHashMap<>());
        existing.setDraftFieldPermissions(request.getFieldPermissions() != null ? request.getFieldPermissions() : new LinkedHashMap<>());
        existing.setDraftPolicy(request.getPolicy() != null ? request.getPolicy() : new ProcessPolicy());
        existing.setUpdateBy(operatorId);

        if (!definitionRepository.updateWithVersion(existing, expectedVersion)) {
            throw new WorkflowException(WorkflowResultCode.CONCURRENT_MODIFICATION,
                    "流程定义并发修改冲突，请刷新后重试: " + processKey);
        }
        return WorkflowDomainMapper.toDefinitionVO(existing);
    }

    /**
     * 校验草稿并发布为不可变版本快照
     *
     * @param processKey 流程唯一编码
     * @return 新生成的不可变版本快照视图
     */
    public ProcessDefinitionVersionVO publishDefinition(String processKey) {
        if (!StringUtils.hasText(processKey)) {
            throw new WorkflowException(WorkflowResultCode.INVALID_PARAMETER, "processKey 不能为空");
        }
        String tenantId = resolveTenantId();
        String operatorId = requireOperatorId();
        String trimmedKey = processKey.trim();
        ProcessDefinition def = definitionRepository.findByProcessKey(tenantId, trimmedKey);
        if (def == null) {
            throw new WorkflowException(WorkflowResultCode.PROCESS_DEF_NOT_FOUND, "流程定义不存在: " + processKey);
        }

        ProcessDefinitionVersion savedVersion = transactionExecutor.execute(tenantId, def.getId(), () -> {
            ProcessDefinition currentDef = definitionRepository.findByProcessKey(tenantId, trimmedKey);
            if (currentDef == null) {
                throw new WorkflowException(WorkflowResultCode.PROCESS_DEF_NOT_FOUND, "流程定义不存在: " + processKey);
            }
            graphValidator.validateOrThrow(currentDef.getDraftGraph());

            int nextVersion = (currentDef.getLatestVersion() == null ? 0 : currentDef.getLatestVersion()) + 1;
            ProcessDefinitionVersion version = ProcessDefinitionVersion.builder()
                    .tenantId(tenantId)
                    .processDefId(currentDef.getId())
                    .processKey(currentDef.getProcessKey())
                    .versionNo(nextVersion)
                    .name(currentDef.getName())
                    .category(currentDef.getCategory())
                    .graph(currentDef.getDraftGraph())
                    .formSchema(currentDef.getDraftFormSchema() != null ? currentDef.getDraftFormSchema() : new LinkedHashMap<>())
                    .fieldPermissions(currentDef.getDraftFieldPermissions() != null ? currentDef.getDraftFieldPermissions() : new LinkedHashMap<>())
                    .policy(currentDef.getDraftPolicy() != null ? currentDef.getDraftPolicy() : new ProcessPolicy())
                    .createBy(operatorId)
                    .updateBy(operatorId)
                    .build();

            Integer expectedVersion = currentDef.getVersion();
            currentDef.setLatestVersion(nextVersion);
            currentDef.setPublishedVersion(nextVersion);
            currentDef.setStatus(ProcessDefinitionStatus.PUBLISHED);
            currentDef.setUpdateBy(operatorId);
            if (!definitionRepository.updateWithVersion(currentDef, expectedVersion)) {
                throw new WorkflowException(WorkflowResultCode.CONCURRENT_MODIFICATION,
                        "发布流程定义时发生并发冲突: " + processKey);
            }
            return versionRepository.save(version);
        });
        return WorkflowDomainMapper.toVersionVO(savedVersion);
    }

    /**
     * 挂起已发布的流程定义（禁止新发起实例，在途实例不受影响）
     *
     * @param processKey 流程唯一编码
     * @return 更新后的流程定义视图
     */
    public ProcessDefinitionVO suspendDefinition(String processKey) {
        return transitionDefinitionStatus(processKey, ProcessDefinitionStatus.PUBLISHED, ProcessDefinitionStatus.SUSPENDED);
    }

    /**
     * 恢复已挂起的流程定义
     *
     * @param processKey 流程唯一编码
     * @return 更新后的流程定义视图
     */
    public ProcessDefinitionVO resumeDefinition(String processKey) {
        return transitionDefinitionStatus(processKey, ProcessDefinitionStatus.SUSPENDED, ProcessDefinitionStatus.PUBLISHED);
    }

    private ProcessDefinitionVO transitionDefinitionStatus(String processKey,
                                                             ProcessDefinitionStatus expected,
                                                             ProcessDefinitionStatus target) {
        if (!StringUtils.hasText(processKey)) {
            throw new WorkflowException(WorkflowResultCode.INVALID_PARAMETER, "processKey 不能为空");
        }
        String tenantId = resolveTenantId();
        String operatorId = requireOperatorId();
        ProcessDefinition def = definitionRepository.findByProcessKey(tenantId, processKey.trim());
        if (def == null) {
            throw new WorkflowException(WorkflowResultCode.PROCESS_DEF_NOT_FOUND, "流程定义不存在: " + processKey);
        }
        if (def.getStatus() != expected || def.getPublishedVersion() == null) {
            throw new WorkflowException(WorkflowResultCode.PROCESS_DEF_STATE_INVALID,
                    "流程定义当前状态 [" + def.getStatus() + "] 不允许切换至 [" + target + "]");
        }
        Integer expectedVersion = def.getVersion();
        def.setStatus(target);
        def.setUpdateBy(operatorId);
        if (!definitionRepository.updateWithVersion(def, expectedVersion)) {
            throw new WorkflowException(WorkflowResultCode.CONCURRENT_MODIFICATION,
                    "更新流程定义状态并发冲突: " + processKey);
        }
        return WorkflowDomainMapper.toDefinitionVO(def);
    }

    /**
     * 删除流程定义主模板（存在在途 RUNNING/RETURNED 实例时禁止删除）
     *
     * @param processKey 流程唯一编码
     */
    public void deleteDefinition(String processKey) {
        if (!StringUtils.hasText(processKey)) {
            throw new WorkflowException(WorkflowResultCode.INVALID_PARAMETER, "processKey 不能为空");
        }
        String tenantId = resolveTenantId();
        String operatorId = requireOperatorId();
        ProcessDefinition def = definitionRepository.findByProcessKey(tenantId, processKey.trim());
        if (def == null) {
            throw new WorkflowException(WorkflowResultCode.PROCESS_DEF_NOT_FOUND, "流程定义不存在: " + processKey);
        }
        if (instanceRepository.existsActiveByProcessDefId(tenantId, def.getId())) {
            throw new WorkflowException(WorkflowResultCode.PROCESS_DEF_HAS_ACTIVE_INSTANCES,
                    "流程 [" + processKey + "] 仍存在在途实例，禁止删除");
        }
        if (!definitionRepository.softDeleteWithVersion(tenantId, def.getId(), def.getVersion(), operatorId)) {
            throw new WorkflowException(WorkflowResultCode.CONCURRENT_MODIFICATION,
                    "删除流程定义并发冲突: " + processKey);
        }
    }

    /**
     * 按主键查询流程定义
     *
     * @param id 主模板 ID
     * @return 流程定义视图（不存在返回 null）
     */
    public ProcessDefinitionVO getDefinition(Long id) {
        if (id == null) {
            return null;
        }
        return WorkflowDomainMapper.toDefinitionVO(definitionRepository.findById(resolveTenantId(), id));
    }

    /**
     * 按流程编码查询流程定义
     *
     * @param processKey 流程唯一编码
     * @return 流程定义视图（不存在返回 null）
     */
    public ProcessDefinitionVO getDefinitionByKey(String processKey) {
        if (!StringUtils.hasText(processKey)) {
            return null;
        }
        return WorkflowDomainMapper.toDefinitionVO(definitionRepository.findByProcessKey(resolveTenantId(), processKey.trim()));
    }

    /**
     * 查询不可变版本快照详情
     *
     * @param processKey 流程编码
     * @param versionNo  版本号
     * @return 版本快照视图（不存在返回 null）
     */
    public ProcessDefinitionVersionVO getDefinitionVersion(String processKey, Integer versionNo) {
        if (!StringUtils.hasText(processKey) || versionNo == null) {
            return null;
        }
        return WorkflowDomainMapper.toVersionVO(
                versionRepository.findByProcessKeyAndVersion(resolveTenantId(), processKey.trim(), versionNo));
    }

    /**
     * 列出指定流程的全部已发布不可变版本快照
     *
     * @param processKey 流程编码
     * @return 版本快照视图列表（无数据返回空列表）
     */
    public List<ProcessDefinitionVersionVO> listDefinitionVersions(String processKey) {
        if (!StringUtils.hasText(processKey)) {
            return Collections.emptyList();
        }
        return versionRepository.listByProcessKey(resolveTenantId(), processKey.trim()).stream()
                .map(WorkflowDomainMapper::toVersionVO)
                .toList();
    }

    /**
     * 分页查询流程定义主模板
     *
     * @param query 分页条件
     * @return 标准分页结果
     */
    public PageResult<ProcessDefinitionVO> pageDefinitions(ProcessDefinitionQuery query) {
        return definitionRepository.findPage(resolveTenantId(), query)
                .map(WorkflowDomainMapper::toDefinitionVO);
    }

    // ==================== 流程实例生命周期与全动作流转 ====================

    /**
     * 发起流程实例并推进至首个停留节点或直接归档（全动作纳管于实例外置短锁与单事务原子边界内）
     *
     * @param request 发起请求
     * @return 流程实例视图
     */
    public ProcessInstanceVO startProcess(StartProcessRequest request) {
        if (request == null || !StringUtils.hasText(request.getProcessKey())) {
            throw new WorkflowException(WorkflowResultCode.INVALID_PARAMETER, "processKey 不能为空");
        }
        String tenantId = resolveTenantId();
        String operatorId = requireOperatorId();
        String processKey = request.getProcessKey().trim();

        ProcessDefinition def = definitionRepository.findByProcessKey(tenantId, processKey);
        if (def == null) {
            throw new WorkflowException(WorkflowResultCode.PROCESS_DEF_NOT_FOUND, "流程定义不存在: " + processKey);
        }
        if (def.getStatus() != ProcessDefinitionStatus.PUBLISHED || def.getPublishedVersion() == null) {
            throw new WorkflowException(WorkflowResultCode.PROCESS_DEF_STATE_INVALID,
                    "流程 [" + processKey + "] 当前未处于已发布状态，无法发起新实例: " + def.getStatus());
        }
        int targetVersionNo = request.getVersionNo() != null ? request.getVersionNo() : def.getPublishedVersion();
        ProcessDefinitionVersion version = versionRepository.findByProcessKeyAndVersion(tenantId, processKey, targetVersionNo);
        if (version == null) {
            throw new WorkflowException(WorkflowResultCode.PROCESS_DEF_VERSION_NOT_FOUND,
                    "流程版本快照不存在: " + processKey + " v" + targetVersionNo);
        }

        ProcessGraphTopology topology = ProcessGraphTopology.analyze(version.getGraph());
        WorkflowNode startNode = topology.requireNode(topology.getStartNodeId());
        String businessKey = trimOrNull(request.getBusinessKey());
        boolean preventDup = Boolean.TRUE.equals(request.getPreventDuplicateActiveBusinessKey())
                || (version.getPolicy() != null && Boolean.TRUE.equals(version.getPolicy().getPreventDuplicateActiveBusinessKey()));

        Long preAllocatedInstanceId = IdUtil.getSnowflakeNextId();
        Long lockKeyId = (preventDup && StringUtils.hasText(businessKey))
                ? deriveBusinessKeyLockId(processKey, businessKey)
                : preAllocatedInstanceId;
        return WorkflowDomainMapper.toInstanceVO(executeInLockAndTransaction(tenantId, lockKeyId, preAllocatedInstanceId, () -> {
            if (preventDup && StringUtils.hasText(businessKey)
                    && instanceRepository.existsActiveByBusinessKey(tenantId, processKey, businessKey)) {
                throw new WorkflowException(WorkflowResultCode.DUPLICATE_ACTIVE_BUSINESS_KEY,
                        "业务单据 [" + businessKey + "] 在流程 [" + processKey + "] 中已存在在途实例");
            }

            Map<String, Object> safeFormData = fieldPermissionGuard.applyAndValidate(
                    version, startNode.getNodeId(), Collections.emptyMap(),
                    request.getFormData(), properties.getFieldPermissionMode());
            Map<String, Object> safeVariables = copyMapDeep(request.getVariables());

            LocalDateTime now = nowLocalDateTime();
            ProcessInstance instance = ProcessInstance.builder()
                    .id(preAllocatedInstanceId)
                    .tenantId(tenantId)
                    .processDefId(def.getId())
                    .processKey(processKey)
                    .versionNo(version.getVersionNo())
                    .businessKey(businessKey)
                    .title(StringUtils.hasText(request.getTitle()) ? request.getTitle().trim() : def.getName())
                    .starterId(operatorId)
                    .status(ProcessInstanceStatus.RUNNING)
                    .formData(safeFormData)
                    .variables(safeVariables)
                    .starterSelectedAssignees(copySelectedAssignees(request.getStarterSelectedAssignees()))
                    .startTime(now)
                    .createBy(operatorId)
                    .updateBy(operatorId)
                    .build();
            instance = instanceRepository.save(instance);

            ExecutionToken rootToken = ExecutionToken.builder()
                    .tenantId(tenantId)
                    .instanceId(instance.getId())
                    .currentNodeId(startNode.getNodeId())
                    .status(ExecutionTokenStatus.ACTIVE)
                    .createBy(operatorId)
                    .updateBy(operatorId)
                    .build();
            rootToken = tokenRepository.save(rootToken);

            recordHistory(tenantId, instance.getId(), null, startNode, WorkflowActionType.START,
                    operatorId, null, null, trimOrNull(request.getComment()), now);

            createManualCcRecords(tenantId, instance, null, startNode, request.getCcUserIds(),
                    operatorId, trimOrNull(request.getComment()), now);

            deferEvent(ProcessStartedEvent.builder()
                    .tenantId(tenantId)
                    .instanceId(instance.getId())
                    .processKey(instance.getProcessKey())
                    .versionNo(instance.getVersionNo())
                    .businessKey(instance.getBusinessKey())
                    .operatorId(operatorId)
                    .starterId(instance.getStarterId())
                    .occurredAt(nowInstant())
                    .build());
            deferMetric(metricsRecorder::recordInstanceStarted);
            deferMetric(() -> metricsRecorder.recordTaskAction(WorkflowActionType.START));

            driveFromCurrentNode(instance, topology, version, rootToken, startNode, operatorId, now, new int[]{0});
            return instanceRepository.findById(tenantId, instance.getId());
        }));
    }

    /**
     * 发起人重提处于 RETURNED 暂停态的流程实例
     *
     * @param request 重提请求
     * @return 更新后的流程实例视图
     */
    public ProcessInstanceVO resubmit(ResubmitProcessRequest request) {
        if (request == null || request.getInstanceId() == null) {
            throw new WorkflowException(WorkflowResultCode.INVALID_PARAMETER, "instanceId 不能为空");
        }
        String tenantId = resolveTenantId();
        String operatorId = requireOperatorId();
        ProcessInstance preCheck = instanceRepository.findById(tenantId, request.getInstanceId());
        if (preCheck == null) {
            throw new WorkflowException(WorkflowResultCode.INSTANCE_NOT_FOUND, "流程实例不存在: " + request.getInstanceId());
        }
        if (!Objects.equals(operatorId, preCheck.getStarterId())) {
            throw new WorkflowException(WorkflowResultCode.TASK_OPERATOR_MISMATCH,
                    "仅流程发起人本人 [" + preCheck.getStarterId() + "] 允许重新提交");
        }

        return WorkflowDomainMapper.toInstanceVO(executeInInstanceLockAndTransaction(tenantId, preCheck.getId(), () -> {
            ProcessInstance instance = requireInstance(tenantId, request.getInstanceId());
            if (instance.getStatus() != ProcessInstanceStatus.RETURNED) {
                throw new WorkflowException(WorkflowResultCode.INSTANCE_STATE_INVALID,
                        "流程实例当前状态 [" + instance.getStatus() + "] 仅 RETURNED 态允许重提");
            }
            if (!Objects.equals(operatorId, instance.getStarterId())) {
                throw new WorkflowException(WorkflowResultCode.TASK_OPERATOR_MISMATCH,
                        "仅流程发起人本人 [" + instance.getStarterId() + "] 允许重新提交");
            }

            ProcessDefinitionVersion version = requireVersion(tenantId, instance.getProcessKey(), instance.getVersionNo());
            ProcessGraphTopology topology = ProcessGraphTopology.analyze(version.getGraph());
            WorkflowNode startNode = topology.requireNode(topology.getStartNodeId());
            LocalDateTime now = nowLocalDateTime();

            Map<String, Object> mergedFormData = fieldPermissionGuard.applyAndValidate(
                    version, startNode.getNodeId(), instance.getFormData(),
                    request.getFormData(), properties.getFieldPermissionMode());
            instance.setFormData(mergedFormData);

            if (!CollectionUtils.isEmpty(request.getVariables())) {
                Map<String, Object> mergedVars = copyMapDeep(instance.getVariables());
                request.getVariables().forEach((k, v) -> {
                    if (StringUtils.hasText(k)) {
                        mergedVars.put(k.trim(), JsonUtil.deepClone(v));
                    }
                });
                instance.setVariables(mergedVars);
            }
            if (!CollectionUtils.isEmpty(request.getStarterSelectedAssignees())) {
                Map<String, List<String>> mergedSelected = new LinkedHashMap<>(
                        instance.getStarterSelectedAssignees() != null
                                ? instance.getStarterSelectedAssignees()
                                : Collections.emptyMap());
                mergedSelected.putAll(copySelectedAssignees(request.getStarterSelectedAssignees()));
                instance.setStarterSelectedAssignees(mergedSelected);
            }

            Integer expectedInstVer = instance.getVersion();
            instance.setStatus(ProcessInstanceStatus.RUNNING);
            instance.setUpdateBy(operatorId);
            if (!instanceRepository.updateWithVersion(instance, ProcessInstanceStatus.RETURNED, expectedInstVer)) {
                throw new WorkflowException(WorkflowResultCode.CONCURRENT_MODIFICATION, "重提流程实例并发冲突");
            }

            ExecutionToken rootToken = ExecutionToken.builder()
                    .tenantId(tenantId)
                    .instanceId(instance.getId())
                    .currentNodeId(startNode.getNodeId())
                    .status(ExecutionTokenStatus.ACTIVE)
                    .createBy(operatorId)
                    .updateBy(operatorId)
                    .build();
            rootToken = tokenRepository.save(rootToken);

            recordHistory(tenantId, instance.getId(), null, startNode, WorkflowActionType.RESUBMIT,
                    operatorId, null, null, trimOrNull(request.getComment()), now);

            createManualCcRecords(tenantId, instance, null, startNode, request.getCcUserIds(),
                    operatorId, trimOrNull(request.getComment()), now);

            deferEvent(ProcessResubmittedEvent.builder()
                    .tenantId(tenantId)
                    .instanceId(instance.getId())
                    .processKey(instance.getProcessKey())
                    .versionNo(instance.getVersionNo())
                    .businessKey(instance.getBusinessKey())
                    .operatorId(operatorId)
                    .occurredAt(nowInstant())
                    .build());
            deferMetric(() -> metricsRecorder.recordTaskAction(WorkflowActionType.RESUBMIT));

            driveFromCurrentNode(instance, topology, version, rootToken, startNode, operatorId, now, new int[]{0});
            return instanceRepository.findById(tenantId, instance.getId());
        }));
    }

    /**
     * 审批通过待办任务（完整支持 SINGLE、OR_SIGN 与 AND_SIGN 阈值短路推进）
     *
     * @param request 审批通过请求
     * @return 更新后的流程实例视图
     */
    public ProcessInstanceVO approveTask(ApproveTaskRequest request) {
        if (request == null || request.getTaskId() == null) {
            throw new WorkflowException(WorkflowResultCode.INVALID_PARAMETER, "taskId 不能为空");
        }
        String tenantId = resolveTenantId();
        String operatorId = requireOperatorId();
        WorkflowTask preCheck = taskRepository.findById(tenantId, request.getTaskId());
        if (preCheck == null) {
            throw new WorkflowException(WorkflowResultCode.TASK_NOT_FOUND, "待办任务不存在: " + request.getTaskId());
        }
        if (!Objects.equals(operatorId, preCheck.getAssigneeId())) {
            throw new WorkflowException(WorkflowResultCode.TASK_OPERATOR_MISMATCH,
                    "当前操作人 [" + operatorId + "] 无权审批该任务");
        }

        return WorkflowDomainMapper.toInstanceVO(executeInInstanceLockAndTransaction(tenantId, preCheck.getInstanceId(), () -> {
            WorkflowTask task = taskRepository.findById(tenantId, request.getTaskId());
            if (task == null) {
                throw new WorkflowException(WorkflowResultCode.TASK_NOT_FOUND, "待办任务不存在: " + request.getTaskId());
            }
            if (task.getStatus() != WorkflowTaskStatus.PENDING) {
                throw new WorkflowException(WorkflowResultCode.TASK_STATE_INVALID,
                        "任务当前状态 [" + task.getStatus() + "] 无法重复审批");
            }
            if (!Objects.equals(operatorId, task.getAssigneeId())) {
                throw new WorkflowException(WorkflowResultCode.TASK_OPERATOR_MISMATCH,
                        "当前操作人 [" + operatorId + "] 无权审批该任务");
            }

            ProcessInstance instance = requireRunningInstance(tenantId, task.getInstanceId());
            ProcessDefinitionVersion version = requireVersion(tenantId, instance.getProcessKey(), instance.getVersionNo());
            ProcessGraphTopology topology = ProcessGraphTopology.analyze(version.getGraph());
            WorkflowNode node = topology.requireNode(task.getNodeId());
            LocalDateTime now = nowLocalDateTime();

            if (!CollectionUtils.isEmpty(request.getFormData())) {
                Map<String, Object> mergedFormData = fieldPermissionGuard.applyAndValidate(
                        version, task.getNodeId(), instance.getFormData(),
                        request.getFormData(), properties.getFieldPermissionMode());
                Integer expectedInstVer = instance.getVersion();
                instance.setFormData(mergedFormData);
                instance.setUpdateBy(operatorId);
                if (!instanceRepository.updateWithVersion(instance, ProcessInstanceStatus.RUNNING, expectedInstVer)) {
                    throw new WorkflowException(WorkflowResultCode.CONCURRENT_MODIFICATION, "实例表单状态更新并发冲突");
                }
            } else {
                // 即使未提交增量，也强制校对当前节点是否有 REQUIRED 字段未补全
                fieldPermissionGuard.applyAndValidate(
                        version, task.getNodeId(), instance.getFormData(),
                        Collections.emptyMap(), properties.getFieldPermissionMode());
            }

            Integer expectedTaskVer = task.getVersion();
            task.setStatus(WorkflowTaskStatus.APPROVED);
            task.setComment(trimOrNull(request.getComment()));
            task.setFinishTime(now);
            task.setUpdateBy(operatorId);
            if (!taskRepository.compareAndUpdate(task, WorkflowTaskStatus.PENDING, expectedTaskVer)) {
                throw new WorkflowException(WorkflowResultCode.CONCURRENT_MODIFICATION, "任务并发审批冲突");
            }

            recordHistory(tenantId, instance.getId(), task.getId(), node, WorkflowActionType.APPROVE,
                    operatorId, null, null, trimOrNull(request.getComment()), now);

            createManualCcRecords(tenantId, instance, task.getId(), node, request.getCcUserIds(),
                    operatorId, trimOrNull(request.getComment()), now);

            deferEvent(TaskCompletedEvent.builder()
                    .tenantId(tenantId)
                    .instanceId(instance.getId())
                    .processKey(instance.getProcessKey())
                    .versionNo(instance.getVersionNo())
                    .businessKey(instance.getBusinessKey())
                    .operatorId(operatorId)
                    .taskId(task.getId())
                    .nodeId(node.getNodeId())
                    .nodeName(node.getNodeName())
                    .actionType(WorkflowActionType.APPROVE)
                    .occurredAt(nowInstant())
                    .build());
            deferMetric(() -> metricsRecorder.recordTaskAction(WorkflowActionType.APPROVE));

            SignType signType = node.getSignType() != null ? node.getSignType() : SignType.SINGLE;
            boolean shouldAdvance;
            if (signType == SignType.AND_SIGN) {
                List<WorkflowTask> roundTasks = listRoundTasks(tenantId, instance.getId(), task.getTokenId(), node.getNodeId(), task);
                int requiredVotes = computeRequiredVotes(node.getAndSignConfig(), roundTasks.size());
                long approvedCount = roundTasks.stream()
                        .filter(t -> t.getStatus() == WorkflowTaskStatus.APPROVED)
                        .count();
                if (approvedCount >= requiredVotes) {
                    taskRepository.cancelPendingByTokenExceptTask(tenantId, instance.getId(), task.getTokenId(), task.getId(), operatorId);
                    shouldAdvance = true;
                } else {
                    shouldAdvance = false;
                }
            } else {
                taskRepository.cancelPendingByTokenExceptTask(tenantId, instance.getId(), task.getTokenId(), task.getId(), operatorId);
                shouldAdvance = true;
            }

            if (shouldAdvance) {
                ExecutionToken token = tokenRepository.findById(tenantId, task.getTokenId());
                if (token != null && token.getStatus() == ExecutionTokenStatus.ACTIVE) {
                    driveFromCurrentNode(instance, topology, version, token, node, operatorId, now, new int[]{0});
                }
            }
            return instanceRepository.findById(tenantId, instance.getId());
        }));
    }

    /**
     * 驳回待办任务（支持 SINGLE/OR_SIGN 立即终止以及 AND_SIGN 按策略 IMPOSSIBLE_TO_PASS / ANY_REJECT 裁决）
     *
     * @param request 驳回请求
     * @return 更新后的流程实例视图
     */
    public ProcessInstanceVO rejectTask(RejectTaskRequest request) {
        if (request == null || request.getTaskId() == null) {
            throw new WorkflowException(WorkflowResultCode.INVALID_PARAMETER, "taskId 不能为空");
        }
        String tenantId = resolveTenantId();
        String operatorId = requireOperatorId();
        WorkflowTask preCheck = taskRepository.findById(tenantId, request.getTaskId());
        if (preCheck == null) {
            throw new WorkflowException(WorkflowResultCode.TASK_NOT_FOUND, "待办任务不存在: " + request.getTaskId());
        }
        if (!Objects.equals(operatorId, preCheck.getAssigneeId())) {
            throw new WorkflowException(WorkflowResultCode.TASK_OPERATOR_MISMATCH,
                    "当前操作人 [" + operatorId + "] 无权驳回该任务");
        }

        return WorkflowDomainMapper.toInstanceVO(executeInInstanceLockAndTransaction(tenantId, preCheck.getInstanceId(), () -> {
            WorkflowTask task = taskRepository.findById(tenantId, request.getTaskId());
            if (task == null) {
                throw new WorkflowException(WorkflowResultCode.TASK_NOT_FOUND, "待办任务不存在: " + request.getTaskId());
            }
            if (task.getStatus() != WorkflowTaskStatus.PENDING) {
                throw new WorkflowException(WorkflowResultCode.TASK_STATE_INVALID,
                        "任务当前状态 [" + task.getStatus() + "] 无法执行驳回");
            }
            if (!Objects.equals(operatorId, task.getAssigneeId())) {
                throw new WorkflowException(WorkflowResultCode.TASK_OPERATOR_MISMATCH,
                        "当前操作人 [" + operatorId + "] 无权驳回该任务");
            }

            ProcessInstance instance = requireRunningInstance(tenantId, task.getInstanceId());
            ProcessDefinitionVersion version = requireVersion(tenantId, instance.getProcessKey(), instance.getVersionNo());
            ProcessGraphTopology topology = ProcessGraphTopology.analyze(version.getGraph());
            WorkflowNode node = topology.requireNode(task.getNodeId());
            LocalDateTime now = nowLocalDateTime();

            Integer expectedTaskVer = task.getVersion();
            task.setStatus(WorkflowTaskStatus.REJECTED);
            task.setComment(trimOrNull(request.getComment()));
            task.setFinishTime(now);
            task.setUpdateBy(operatorId);
            if (!taskRepository.compareAndUpdate(task, WorkflowTaskStatus.PENDING, expectedTaskVer)) {
                throw new WorkflowException(WorkflowResultCode.CONCURRENT_MODIFICATION, "任务并发驳回冲突");
            }

            recordHistory(tenantId, instance.getId(), task.getId(), node, WorkflowActionType.REJECT,
                    operatorId, null, null, trimOrNull(request.getComment()), now);

            createManualCcRecords(tenantId, instance, task.getId(), node, request.getCcUserIds(),
                    operatorId, trimOrNull(request.getComment()), now);

            deferEvent(TaskCompletedEvent.builder()
                    .tenantId(tenantId)
                    .instanceId(instance.getId())
                    .processKey(instance.getProcessKey())
                    .versionNo(instance.getVersionNo())
                    .businessKey(instance.getBusinessKey())
                    .operatorId(operatorId)
                    .taskId(task.getId())
                    .nodeId(node.getNodeId())
                    .nodeName(node.getNodeName())
                    .actionType(WorkflowActionType.REJECT)
                    .occurredAt(nowInstant())
                    .build());
            deferMetric(() -> metricsRecorder.recordTaskAction(WorkflowActionType.REJECT));

            boolean shouldTerminate = true;
            SignType signType = node.getSignType() != null ? node.getSignType() : SignType.SINGLE;
            if (signType == SignType.AND_SIGN) {
                AndSignConfig config = node.getAndSignConfig();
                AndSignRejectPolicy rejectPolicy = (config != null && config.getRejectPolicy() != null)
                        ? config.getRejectPolicy()
                        : AndSignRejectPolicy.IMPOSSIBLE_TO_PASS;
                if (rejectPolicy == AndSignRejectPolicy.IMPOSSIBLE_TO_PASS) {
                    List<WorkflowTask> roundTasks = listRoundTasks(tenantId, instance.getId(), task.getTokenId(), node.getNodeId(), task);
                    int requiredVotes = computeRequiredVotes(config, roundTasks.size());
                    long approvedCount = roundTasks.stream()
                            .filter(t -> t.getStatus() == WorkflowTaskStatus.APPROVED)
                            .count();
                    long pendingCount = roundTasks.stream()
                            .filter(t -> t.getStatus() == WorkflowTaskStatus.PENDING)
                            .count();
                    shouldTerminate = (approvedCount + pendingCount) < requiredVotes;
                }
            }

            if (shouldTerminate) {
                terminateInstanceAsStatus(tenantId, instance, ProcessInstanceStatus.REJECTED, operatorId, now);
            }
            return instanceRepository.findById(tenantId, instance.getId());
        }));
    }

    /**
     * 查询指定待办任务当前合法可退回的前置节点清单（与 {@link #returnTask} 共享同一判定模型）
     *
     * @param taskId 待办任务 ID
     * @return 合法可退回前置节点列表（按拓扑序升序）
     */
    public List<ReturnableNodeVO> getReturnableNodes(Long taskId) {
        if (taskId == null) {
            return Collections.emptyList();
        }
        String tenantId = resolveTenantId();
        WorkflowTask task = taskRepository.findById(tenantId, taskId);
        if (task == null) {
            throw new WorkflowException(WorkflowResultCode.TASK_NOT_FOUND, "待办任务不存在: " + taskId);
        }
        if (task.getStatus() != WorkflowTaskStatus.PENDING) {
            return Collections.emptyList();
        }
        ProcessInstance instance = instanceRepository.findById(tenantId, task.getInstanceId());
        if (instance == null || instance.getStatus() != ProcessInstanceStatus.RUNNING) {
            return Collections.emptyList();
        }
        ProcessDefinitionVersion version = requireVersion(tenantId, instance.getProcessKey(), instance.getVersionNo());
        ProcessGraphTopology topology = ProcessGraphTopology.analyze(version.getGraph());
        List<TaskHistory> histories = historyRepository.listByInstanceId(tenantId, instance.getId());
        return topology.computeReturnableNodes(task.getNodeId(), histories);
    }

    /**
     * 将待办任务退回至指定合法前置节点或 START（含并发兄弟令牌/任务安全注销）
     *
     * @param request 退回请求
     * @return 更新后的流程实例视图
     */
    public ProcessInstanceVO returnTask(ReturnTaskRequest request) {
        if (request == null || request.getTaskId() == null || !StringUtils.hasText(request.getTargetNodeId())) {
            throw new WorkflowException(WorkflowResultCode.INVALID_PARAMETER, "taskId 与 targetNodeId 不能为空");
        }
        String tenantId = resolveTenantId();
        String operatorId = requireOperatorId();
        WorkflowTask preCheck = taskRepository.findById(tenantId, request.getTaskId());
        if (preCheck == null) {
            throw new WorkflowException(WorkflowResultCode.TASK_NOT_FOUND, "待办任务不存在: " + request.getTaskId());
        }
        if (!Objects.equals(operatorId, preCheck.getAssigneeId())) {
            throw new WorkflowException(WorkflowResultCode.TASK_OPERATOR_MISMATCH,
                    "当前操作人 [" + operatorId + "] 无权退回该任务");
        }

        String targetNodeId = request.getTargetNodeId().trim();
        return WorkflowDomainMapper.toInstanceVO(executeInInstanceLockAndTransaction(tenantId, preCheck.getInstanceId(), () -> {
            WorkflowTask task = taskRepository.findById(tenantId, request.getTaskId());
            if (task == null) {
                throw new WorkflowException(WorkflowResultCode.TASK_NOT_FOUND, "待办任务不存在: " + request.getTaskId());
            }
            if (task.getStatus() != WorkflowTaskStatus.PENDING) {
                throw new WorkflowException(WorkflowResultCode.TASK_STATE_INVALID,
                        "任务当前状态 [" + task.getStatus() + "] 无法执行退回");
            }
            if (!Objects.equals(operatorId, task.getAssigneeId())) {
                throw new WorkflowException(WorkflowResultCode.TASK_OPERATOR_MISMATCH,
                        "当前操作人 [" + operatorId + "] 无权退回该任务");
            }

            ProcessInstance instance = requireRunningInstance(tenantId, task.getInstanceId());
            ProcessDefinitionVersion version = requireVersion(tenantId, instance.getProcessKey(), instance.getVersionNo());
            ProcessGraphTopology topology = ProcessGraphTopology.analyze(version.getGraph());
            WorkflowNode currentNode = topology.requireNode(task.getNodeId());
            List<TaskHistory> histories = historyRepository.listByInstanceId(tenantId, instance.getId());
            List<ReturnableNodeVO> returnableNodes = topology.computeReturnableNodes(currentNode.getNodeId(), histories);

            boolean targetAllowed = returnableNodes.stream().anyMatch(n -> Objects.equals(targetNodeId, n.getNodeId()));
            if (!targetAllowed) {
                throw new WorkflowException(WorkflowResultCode.RETURN_TARGET_INVALID,
                        "节点 [" + currentNode.getNodeId() + "] 不允许退回至目标节点 [" + targetNodeId + "]");
            }
            WorkflowNode targetNode = topology.requireNode(targetNodeId);
            LocalDateTime now = nowLocalDateTime();

            Integer expectedTaskVer = task.getVersion();
            task.setStatus(WorkflowTaskStatus.RETURNED);
            task.setComment(trimOrNull(request.getComment()));
            task.setFinishTime(now);
            task.setUpdateBy(operatorId);
            if (!taskRepository.compareAndUpdate(task, WorkflowTaskStatus.PENDING, expectedTaskVer)) {
                throw new WorkflowException(WorkflowResultCode.CONCURRENT_MODIFICATION, "任务并发退回冲突");
            }

            recordHistory(tenantId, instance.getId(), task.getId(), currentNode, WorkflowActionType.RETURN,
                    operatorId, null, targetNode.getNodeId(), trimOrNull(request.getComment()), now);

            createManualCcRecords(tenantId, instance, task.getId(), currentNode, request.getCcUserIds(),
                    operatorId, trimOrNull(request.getComment()), now);

            deferEvent(TaskCompletedEvent.builder()
                    .tenantId(tenantId)
                    .instanceId(instance.getId())
                    .processKey(instance.getProcessKey())
                    .versionNo(instance.getVersionNo())
                    .businessKey(instance.getBusinessKey())
                    .operatorId(operatorId)
                    .taskId(task.getId())
                    .nodeId(currentNode.getNodeId())
                    .nodeName(currentNode.getNodeName())
                    .actionType(WorkflowActionType.RETURN)
                    .occurredAt(nowInstant())
                    .build());
            deferMetric(() -> metricsRecorder.recordTaskAction(WorkflowActionType.RETURN));

            if (targetNode.getNodeType() == WorkflowNodeType.START) {
                taskRepository.cancelAllPendingByInstanceId(tenantId, instance.getId(), operatorId);
                tokenRepository.cancelAllOpenByInstanceId(tenantId, instance.getId(), operatorId);
                Integer expectedInstVer = instance.getVersion();
                instance.setStatus(ProcessInstanceStatus.RETURNED);
                instance.setUpdateBy(operatorId);
                if (!instanceRepository.updateWithVersion(instance, ProcessInstanceStatus.RUNNING, expectedInstVer)) {
                    throw new WorkflowException(WorkflowResultCode.CONCURRENT_MODIFICATION, "实例退回至发起人状态更新冲突");
                }
                return instanceRepository.findById(tenantId, instance.getId());
            }

            // 退回至任意前置 USER_TASK：沿父指针上溯跨越的 FORK 作用域并安全注销子孙未决令牌与待办
            ExecutionToken currentToken = tokenRepository.findById(tenantId, task.getTokenId());
            if (currentToken == null || !currentToken.getStatus().isOpen()) {
                throw new WorkflowException(WorkflowResultCode.INSTANCE_STATE_INVALID, "关联执行令牌无效或已关闭");
            }
            List<String> currStack = topology.getEntryScopeStack(currentNode.getNodeId());
            List<String> targetStack = topology.getEntryScopeStack(targetNode.getNodeId());
            int levelsUp = currStack.size() - targetStack.size();
            ExecutionToken scopeRoot = currentToken;
            for (int i = 0; i < levelsUp; i++) {
                if (scopeRoot.getParentTokenId() == null) {
                    throw new WorkflowException(WorkflowResultCode.PROCESS_GRAPH_INVALID, "跨并行作用域退回找不到父令牌");
                }
                scopeRoot = tokenRepository.findById(tenantId, scopeRoot.getParentTokenId());
                if (scopeRoot == null) {
                    throw new WorkflowException(WorkflowResultCode.PROCESS_GRAPH_INVALID, "跨并行作用域退回父令牌不存在");
                }
            }

            List<ExecutionToken> allOpenTokens = tokenRepository.listOpenByInstanceId(tenantId, instance.getId());
            Set<Long> tokensToCancel = collectOpenTokenSubtree(scopeRoot.getId(), allOpenTokens);
            taskRepository.cancelPendingByTokenIds(tenantId, instance.getId(), tokensToCancel, operatorId);
            taskRepository.cancelPendingByTokenExceptTask(tenantId, instance.getId(), currentToken.getId(), task.getId(), operatorId);
            tokenRepository.cancelByIds(tenantId, instance.getId(), tokensToCancel, operatorId);

            ExecutionToken returnToken = ExecutionToken.builder()
                    .tenantId(tenantId)
                    .instanceId(instance.getId())
                    .parentTokenId(scopeRoot.getParentTokenId())
                    .forkNodeId(scopeRoot.getForkNodeId())
                    .joinNodeId(scopeRoot.getJoinNodeId())
                    .currentNodeId(targetNode.getNodeId())
                    .status(ExecutionTokenStatus.ACTIVE)
                    .createBy(operatorId)
                    .updateBy(operatorId)
                    .build();
            returnToken = tokenRepository.save(returnToken);

            enterResolvedNode(instance, topology, version, returnToken, targetNode, operatorId, now, new int[]{0});
            return instanceRepository.findById(tenantId, instance.getId());
        }));
    }

    /**
     * 就地转办待办任务给其他审批人（禁止非受派人操作、转己及转给同节点已持待办同僚）
     *
     * @param request 转办请求
     * @return 更新后的任务视图
     */
    public WorkflowTaskVO transferTask(TransferTaskRequest request) {
        if (request == null || request.getTaskId() == null || !StringUtils.hasText(request.getTargetUserId())) {
            throw new WorkflowException(WorkflowResultCode.INVALID_PARAMETER, "taskId 与 targetUserId 不能为空");
        }
        String tenantId = resolveTenantId();
        String operatorId = requireOperatorId();
        String targetUserId = request.getTargetUserId().trim();
        WorkflowTask preCheck = taskRepository.findById(tenantId, request.getTaskId());
        if (preCheck == null) {
            throw new WorkflowException(WorkflowResultCode.TASK_NOT_FOUND, "待办任务不存在: " + request.getTaskId());
        }
        if (!Objects.equals(operatorId, preCheck.getAssigneeId())) {
            throw new WorkflowException(WorkflowResultCode.TASK_OPERATOR_MISMATCH,
                    "当前操作人 [" + operatorId + "] 无权转办该任务");
        }

        return WorkflowDomainMapper.toTaskVO(executeInInstanceLockAndTransaction(tenantId, preCheck.getInstanceId(), () -> {
            WorkflowTask task = taskRepository.findById(tenantId, request.getTaskId());
            if (task == null) {
                throw new WorkflowException(WorkflowResultCode.TASK_NOT_FOUND, "待办任务不存在: " + request.getTaskId());
            }
            if (task.getStatus() != WorkflowTaskStatus.PENDING) {
                throw new WorkflowException(WorkflowResultCode.TASK_STATE_INVALID,
                        "任务当前状态 [" + task.getStatus() + "] 无法转办");
            }
            if (!Objects.equals(operatorId, task.getAssigneeId())) {
                throw new WorkflowException(WorkflowResultCode.TASK_OPERATOR_MISMATCH,
                        "当前操作人 [" + operatorId + "] 无权转办该任务");
            }
            if (Objects.equals(operatorId, targetUserId)) {
                throw new WorkflowException(WorkflowResultCode.TRANSFER_NOT_ALLOWED, "禁止将任务转办给自己");
            }

            ProcessInstance instance = requireRunningInstance(tenantId, task.getInstanceId());
            ensureNoSiblingPendingForUser(tenantId, instance.getId(), task, targetUserId);

            ProcessDefinitionVersion version = requireVersion(tenantId, instance.getProcessKey(), instance.getVersionNo());
            WorkflowNode node = requireNode(version.getGraph(), task.getNodeId());
            LocalDateTime now = nowLocalDateTime();
            String originalAssignee = task.getAssigneeId();

            Integer expectedVer = task.getVersion();
            task.setAssigneeId(targetUserId);
            task.setUpdateBy(operatorId);
            if (!taskRepository.compareAndUpdate(task, WorkflowTaskStatus.PENDING, expectedVer)) {
                throw new WorkflowException(WorkflowResultCode.CONCURRENT_MODIFICATION, "转办更新待办并发冲突");
            }

            String auditComment = formatTransferComment(request.getComment(), originalAssignee, targetUserId);
            recordHistory(tenantId, instance.getId(), task.getId(), node, WorkflowActionType.TRANSFER,
                    operatorId, targetUserId, null, auditComment, now);

            createManualCcRecords(tenantId, instance, task.getId(), node, request.getCcUserIds(),
                    operatorId, trimOrNull(request.getComment()), now);

            deferEvent(TaskCreatedEvent.builder()
                    .tenantId(tenantId)
                    .instanceId(instance.getId())
                    .processKey(instance.getProcessKey())
                    .versionNo(instance.getVersionNo())
                    .businessKey(instance.getBusinessKey())
                    .operatorId(operatorId)
                    .taskId(task.getId())
                    .nodeId(task.getNodeId())
                    .nodeName(task.getNodeName())
                    .assigneeId(targetUserId)
                    .signType(task.getSignType())
                    .occurredAt(nowInstant())
                    .build());
            deferMetric(() -> metricsRecorder.recordTaskAction(WorkflowActionType.TRANSFER));
            return taskRepository.findById(tenantId, task.getId());
        }));
    }

    /**
     * 发起人撤回在途流程实例（严格遵循 WithdrawPolicy 三态规则）
     *
     * @param request 撤回请求
     * @return 更新后的流程实例视图
     */
    public ProcessInstanceVO withdraw(WithdrawProcessRequest request) {
        if (request == null || request.getInstanceId() == null) {
            throw new WorkflowException(WorkflowResultCode.INVALID_PARAMETER, "instanceId 不能为空");
        }
        String tenantId = resolveTenantId();
        String operatorId = requireOperatorId();
        ProcessInstance preCheck = instanceRepository.findById(tenantId, request.getInstanceId());
        if (preCheck == null) {
            throw new WorkflowException(WorkflowResultCode.INSTANCE_NOT_FOUND, "流程实例不存在: " + request.getInstanceId());
        }
        if (!Objects.equals(operatorId, preCheck.getStarterId())) {
            throw new WorkflowException(WorkflowResultCode.WITHDRAW_NOT_ALLOWED,
                    "仅流程发起人本人 [" + preCheck.getStarterId() + "] 允许撤回该流程");
        }

        return WorkflowDomainMapper.toInstanceVO(executeInInstanceLockAndTransaction(tenantId, preCheck.getId(), () -> {
            ProcessInstance instance = requireInstance(tenantId, request.getInstanceId());
            if (instance.getStatus().isTerminal()) {
                throw new WorkflowException(WorkflowResultCode.WITHDRAW_NOT_ALLOWED,
                        "流程实例已处于终态 [" + instance.getStatus() + "]，无法撤回");
            }
            if (!Objects.equals(operatorId, instance.getStarterId())) {
                throw new WorkflowException(WorkflowResultCode.WITHDRAW_NOT_ALLOWED,
                        "仅流程发起人本人 [" + instance.getStarterId() + "] 允许撤回该流程");
            }

            ProcessDefinitionVersion version = requireVersion(tenantId, instance.getProcessKey(), instance.getVersionNo());
            WithdrawPolicy policy = (version.getPolicy() != null && version.getPolicy().getWithdrawPolicy() != null)
                    ? version.getPolicy().getWithdrawPolicy()
                    : WithdrawPolicy.BEFORE_FIRST_APPROVAL;

            switch (policy) {
                case DISABLED -> throw new WorkflowException(WorkflowResultCode.WITHDRAW_NOT_ALLOWED,
                        "当前流程策略已禁用发起人撤回");
                case BEFORE_FIRST_APPROVAL -> {
                    if (instance.getStatus() != ProcessInstanceStatus.RETURNED) {
                        List<TaskHistory> histories = historyRepository.listByInstanceId(tenantId, instance.getId());
                        boolean hasApproved = histories.stream()
                                .anyMatch(h -> h.getActionType() == WorkflowActionType.APPROVE);
                        if (hasApproved) {
                            throw new WorkflowException(WorkflowResultCode.WITHDRAW_NOT_ALLOWED,
                                    "流程已产生人工同意记录且未处于退回重提态，禁止撤回");
                        }
                    }
                }
                case ANYTIME_RUNNING -> {
                    // 终态前均允许撤回
                }
            }

            LocalDateTime now = nowLocalDateTime();
            recordHistory(tenantId, instance.getId(), null, null, WorkflowActionType.WITHDRAW,
                    operatorId, null, null, trimOrNull(request.getComment()), now);
            deferMetric(() -> metricsRecorder.recordTaskAction(WorkflowActionType.WITHDRAW));
            terminateInstanceAsStatus(tenantId, instance, ProcessInstanceStatus.WITHDRAWN, operatorId, now);
            return instanceRepository.findById(tenantId, instance.getId());
        }));
    }

    /**
     * 管理员特权改派待办任务（独立审计流水，与普通转办路径严格隔离）
     *
     * @param request 管理员改派请求
     * @return 更新后的任务视图
     */
    public WorkflowTaskVO reassignTask(ReassignTaskRequest request) {
        if (request == null || request.getTaskId() == null || !StringUtils.hasText(request.getTargetUserId())) {
            throw new WorkflowException(WorkflowResultCode.INVALID_PARAMETER, "taskId 与 targetUserId 不能为空");
        }
        String tenantId = resolveTenantId();
        String operatorId = requireOperatorId();
        String targetUserId = request.getTargetUserId().trim();
        WorkflowTask preCheck = taskRepository.findById(tenantId, request.getTaskId());
        if (preCheck == null) {
            throw new WorkflowException(WorkflowResultCode.TASK_NOT_FOUND, "待办任务不存在: " + request.getTaskId());
        }

        return WorkflowDomainMapper.toTaskVO(executeInInstanceLockAndTransaction(tenantId, preCheck.getInstanceId(), () -> {
            WorkflowTask task = taskRepository.findById(tenantId, request.getTaskId());
            if (task == null) {
                throw new WorkflowException(WorkflowResultCode.TASK_NOT_FOUND, "待办任务不存在: " + request.getTaskId());
            }
            if (task.getStatus() != WorkflowTaskStatus.PENDING) {
                throw new WorkflowException(WorkflowResultCode.TASK_STATE_INVALID,
                        "任务当前状态 [" + task.getStatus() + "] 无法执行管理员改派");
            }
            if (Objects.equals(task.getAssigneeId(), targetUserId)) {
                throw new WorkflowException(WorkflowResultCode.TRANSFER_NOT_ALLOWED,
                        "改派目标受派人 [" + targetUserId + "] 与原受派人相同");
            }

            ProcessInstance instance = requireRunningInstance(tenantId, task.getInstanceId());
            ensureNoSiblingPendingForUser(tenantId, instance.getId(), task, targetUserId);

            ProcessDefinitionVersion version = requireVersion(tenantId, instance.getProcessKey(), instance.getVersionNo());
            WorkflowNode node = requireNode(version.getGraph(), task.getNodeId());
            LocalDateTime now = nowLocalDateTime();
            String originalAssignee = task.getAssigneeId();

            Integer expectedVer = task.getVersion();
            task.setAssigneeId(targetUserId);
            task.setUpdateBy(operatorId);
            if (!taskRepository.compareAndUpdate(task, WorkflowTaskStatus.PENDING, expectedVer)) {
                throw new WorkflowException(WorkflowResultCode.CONCURRENT_MODIFICATION, "管理员改派待办并发冲突");
            }

            String baseComment = trimOrNull(request.getComment());
            String auditNote = "[原受派人: " + originalAssignee + " -> 新受派人: " + targetUserId + "]";
            String auditComment = baseComment != null ? baseComment + " " + auditNote : auditNote;
            recordHistory(tenantId, instance.getId(), task.getId(), node, WorkflowActionType.ADMIN_REASSIGN,
                    operatorId, targetUserId, null, auditComment, now);

            deferEvent(TaskCreatedEvent.builder()
                    .tenantId(tenantId)
                    .instanceId(instance.getId())
                    .processKey(instance.getProcessKey())
                    .versionNo(instance.getVersionNo())
                    .businessKey(instance.getBusinessKey())
                    .operatorId(operatorId)
                    .taskId(task.getId())
                    .nodeId(task.getNodeId())
                    .nodeName(task.getNodeName())
                    .assigneeId(targetUserId)
                    .signType(task.getSignType())
                    .occurredAt(nowInstant())
                    .build());
            deferMetric(() -> metricsRecorder.recordTaskAction(WorkflowActionType.ADMIN_REASSIGN));
            return taskRepository.findById(tenantId, task.getId());
        }));
    }

    /**
     * 管理员特权强制终止在途流程实例（取消全部未决任务与令牌并写入 ADMIN_TERMINATE 流水）
     *
     * @param request 强制终止请求
     * @return 更新后的流程实例视图
     */
    public ProcessInstanceVO terminateInstance(TerminateInstanceRequest request) {
        if (request == null || request.getInstanceId() == null) {
            throw new WorkflowException(WorkflowResultCode.INVALID_PARAMETER, "instanceId 不能为空");
        }
        String tenantId = resolveTenantId();
        String operatorId = requireOperatorId();
        ProcessInstance preCheck = instanceRepository.findById(tenantId, request.getInstanceId());
        if (preCheck == null) {
            throw new WorkflowException(WorkflowResultCode.INSTANCE_NOT_FOUND, "流程实例不存在: " + request.getInstanceId());
        }

        return WorkflowDomainMapper.toInstanceVO(executeInInstanceLockAndTransaction(tenantId, preCheck.getId(), () -> {
            ProcessInstance instance = requireInstance(tenantId, request.getInstanceId());
            if (instance.getStatus().isTerminal()) {
                throw new WorkflowException(WorkflowResultCode.INSTANCE_STATE_INVALID,
                        "流程实例已处于终态 [" + instance.getStatus() + "]，无法再次强终");
            }
            LocalDateTime now = nowLocalDateTime();
            recordHistory(tenantId, instance.getId(), null, null, WorkflowActionType.ADMIN_TERMINATE,
                    operatorId, null, null, trimOrNull(request.getComment()), now);
            deferMetric(() -> metricsRecorder.recordTaskAction(WorkflowActionType.ADMIN_TERMINATE));
            terminateInstanceAsStatus(tenantId, instance, ProcessInstanceStatus.TERMINATED, operatorId, now);
            return instanceRepository.findById(tenantId, instance.getId());
        }));
    }

    // ==================== 抄送与只读查询契约 ====================

    /**
     * 对指定在途或已结流程执行人工抄送
     *
     * @param request 抄送请求
     */
    public void ccProcess(CcProcessRequest request) {
        if (request == null || request.getInstanceId() == null) {
            throw new WorkflowException(WorkflowResultCode.INVALID_PARAMETER, "instanceId 不能为空");
        }
        String tenantId = resolveTenantId();
        String operatorId = requireOperatorId();
        ProcessInstance preCheck = instanceRepository.findById(tenantId, request.getInstanceId());
        if (preCheck == null) {
            throw new WorkflowException(WorkflowResultCode.INSTANCE_NOT_FOUND, "流程实例不存在: " + request.getInstanceId());
        }
        List<String> receivers = AssigneeResolutionService.deduplicate(request.getTargetUserIds());
        if (receivers.isEmpty()) {
            throw new WorkflowException(WorkflowResultCode.INVALID_PARAMETER, "抄送目标用户不能为空");
        }
        executeInInstanceLockAndTransaction(tenantId, preCheck.getId(), () -> {
            ProcessInstance instance = requireInstance(tenantId, request.getInstanceId());
            WorkflowNode dummyNode = WorkflowNode.builder().nodeId("MANUAL_CC").nodeName("人工抄送").build();
            if (request.getTaskId() != null) {
                WorkflowTask task = taskRepository.findById(tenantId, request.getTaskId());
                if (task != null) {
                    dummyNode = WorkflowNode.builder().nodeId(task.getNodeId()).nodeName(task.getNodeName()).build();
                }
            }
            createManualCcRecords(tenantId, instance, request.getTaskId(), dummyNode, receivers,
                    operatorId, trimOrNull(request.getComment()), nowLocalDateTime());
            return null;
        });
    }

    /**
     * 分页查询抄送收件箱（默认查询当前操作人收到的抄送）
     *
     * @param query 查询条件
     * @return 标准分页结果
     */
    public PageResult<CcRecordVO> pageCcRecords(CcRecordQuery query) {
        String tenantId = resolveTenantId();
        CcRecordQuery effectiveQuery = query != null ? query : new CcRecordQuery();
        if (!StringUtils.hasText(effectiveQuery.getReceiverId())) {
            String operator = operatorProvider.getOperatorId();
            if (StringUtils.hasText(operator)) {
                effectiveQuery.setReceiverId(operator.trim());
            }
        }
        return ccRecordRepository.findPage(tenantId, effectiveQuery).map(WorkflowDomainMapper::toCcRecordVO);
    }

    /**
     * 统计当前操作人未读抄送数量
     *
     * @return 未读抄送条数
     */
    public long countUnreadCc() {
        return ccRecordRepository.countUnread(resolveTenantId(), requireOperatorId());
    }

    /**
     * 将单条抄送记录标记为已读
     *
     * @param ccId 抄送记录 ID
     */
    public void markCcRead(Long ccId) {
        if (ccId == null) {
            throw new WorkflowException(WorkflowResultCode.INVALID_PARAMETER, "ccId 不能为空");
        }
        String tenantId = resolveTenantId();
        String operatorId = requireOperatorId();
        CcRecord record = ccRecordRepository.findById(tenantId, ccId);
        if (record == null) {
            throw new WorkflowException(WorkflowResultCode.CC_RECORD_NOT_FOUND, "抄送记录不存在: " + ccId);
        }
        if (!Objects.equals(operatorId, record.getReceiverId())) {
            throw new WorkflowException(WorkflowResultCode.CC_OPERATOR_MISMATCH, "无权操作他人的抄送记录");
        }
        ccRecordRepository.markRead(tenantId, ccId, operatorId, nowLocalDateTime());
    }

    /**
     * 批量将当前操作人的抄送记录标记为已读
     *
     * @param ccIds 抄送记录 ID 列表
     * @return 本次实际标记已读条数
     */
    public int markCcReadBatch(List<Long> ccIds) {
        if (CollectionUtils.isEmpty(ccIds)) {
            return 0;
        }
        return ccRecordRepository.markReadBatch(resolveTenantId(), ccIds, requireOperatorId(), nowLocalDateTime());
    }

    /**
     * 查询流程实例详情
     *
     * @param instanceId 流程实例 ID
     * @return 流程实例视图（不存在返回 null）
     */
    public ProcessInstanceVO getInstance(Long instanceId) {
        if (instanceId == null) {
            return null;
        }
        return WorkflowDomainMapper.toInstanceVO(instanceRepository.findById(resolveTenantId(), instanceId));
    }

    /**
     * 分页查询流程实例
     *
     * @param query 查询条件
     * @return 标准分页结果
     */
    public PageResult<ProcessInstanceVO> pageInstances(ProcessInstanceQuery query) {
        return instanceRepository.findPage(resolveTenantId(), query).map(WorkflowDomainMapper::toInstanceVO);
    }

    /**
     * 查询流程实例全链路审批流水
     *
     * @param instanceId 流程实例 ID
     * @return 按发生顺序排列的审批历史视图列表
     */
    public List<TaskHistoryVO> listTaskHistories(Long instanceId) {
        if (instanceId == null) {
            return Collections.emptyList();
        }
        return historyRepository.listByInstanceId(resolveTenantId(), instanceId).stream()
                .map(WorkflowDomainMapper::toHistoryVO)
                .toList();
    }

    /**
     * 查询待办/任务详情
     *
     * @param taskId 任务 ID
     * @return 任务视图（不存在返回 null）
     */
    public WorkflowTaskVO getTask(Long taskId) {
        if (taskId == null) {
            return null;
        }
        return WorkflowDomainMapper.toTaskVO(taskRepository.findById(resolveTenantId(), taskId));
    }

    /**
     * 查询指定版本与节点的有效字段权限矩阵
     *
     * @param processKey 流程编码
     * @param versionNo  版本号
     * @param nodeId     节点标识
     * @return 不可变字段权限映射
     */
    public Map<String, FieldPermission> getFieldPermissions(String processKey, Integer versionNo, String nodeId) {
        if (!StringUtils.hasText(processKey) || versionNo == null || !StringUtils.hasText(nodeId)) {
            return Collections.emptyMap();
        }
        ProcessDefinitionVersion version = versionRepository.findByProcessKeyAndVersion(
                resolveTenantId(), processKey.trim(), versionNo);
        return fieldPermissionGuard.getEffectivePermissions(version, nodeId);
    }

    /**
     * 查询指定待办任务所在节点的有效字段权限矩阵
     *
     * @param taskId 任务 ID
     * @return 不可变字段权限映射
     */
    public Map<String, FieldPermission> getTaskFieldPermissions(Long taskId) {
        if (taskId == null) {
            return Collections.emptyMap();
        }
        String tenantId = resolveTenantId();
        WorkflowTask task = taskRepository.findById(tenantId, taskId);
        if (task == null) {
            throw new WorkflowException(WorkflowResultCode.TASK_NOT_FOUND, "待办任务不存在: " + taskId);
        }
        ProcessInstance instance = requireInstance(tenantId, task.getInstanceId());
        ProcessDefinitionVersion version = requireVersion(tenantId, instance.getProcessKey(), instance.getVersionNo());
        return fieldPermissionGuard.getEffectivePermissions(version, task.getNodeId());
    }

    /**
     * 按指定流程版本与节点的字段权限矩阵，非破坏性裁剪表单中的 HIDDEN 字段
     *
     * @param processKey 流程编码
     * @param versionNo  版本号
     * @param nodeId     节点标识
     * @param formData   原始表单数据
     * @return 裁剪后的可变表单副本（永不为 null，不修改入参）
     */
    public Map<String, Object> stripHiddenFields(String processKey,
                                                   Integer versionNo,
                                                   String nodeId,
                                                   Map<String, Object> formData) {
        if (CollectionUtils.isEmpty(formData)) {
            return new LinkedHashMap<>();
        }
        if (!StringUtils.hasText(processKey) || versionNo == null || !StringUtils.hasText(nodeId)) {
            return JsonUtil.deepClone(new LinkedHashMap<>(formData));
        }
        ProcessDefinitionVersion version = versionRepository.findByProcessKeyAndVersion(
                resolveTenantId(), processKey.trim(), versionNo);
        return fieldPermissionGuard.stripHiddenFields(version, nodeId, formData);
    }

    /**
     * 查询指定待办任务所在节点视角下的可见表单数据（自动裁剪 HIDDEN 顶层与集合/子对象字段，不修改持久化明文）
     *
     * @param taskId 任务 ID
     * @return 裁剪后的可见表单数据（永不为 null）
     */
    public Map<String, Object> getTaskVisibleFormData(Long taskId) {
        if (taskId == null) {
            return Collections.emptyMap();
        }
        String tenantId = resolveTenantId();
        WorkflowTask task = taskRepository.findById(tenantId, taskId);
        if (task == null) {
            throw new WorkflowException(WorkflowResultCode.TASK_NOT_FOUND, "待办任务不存在: " + taskId);
        }
        ProcessInstance instance = requireInstance(tenantId, task.getInstanceId());
        ProcessDefinitionVersion version = requireVersion(tenantId, instance.getProcessKey(), instance.getVersionNo());
        return fieldPermissionGuard.stripHiddenFields(version, task.getNodeId(), instance.getFormData());
    }

    /**
     * 查询指定流程实例在特定节点视角下的可见表单数据（nodeId 为空时返回深拷贝完整表单）
     *
     * @param instanceId 流程实例 ID
     * @param nodeId     目标节点标识（可空，例如 START 或任意审批节点）
     * @return 裁剪后的可见表单数据（永不为 null）
     */
    public Map<String, Object> getInstanceVisibleFormData(Long instanceId, String nodeId) {
        if (instanceId == null) {
            return Collections.emptyMap();
        }
        String tenantId = resolveTenantId();
        ProcessInstance instance = requireInstance(tenantId, instanceId);
        if (!StringUtils.hasText(nodeId)) {
            return instance.getFormData() != null
                    ? JsonUtil.deepClone(new LinkedHashMap<>(instance.getFormData()))
                    : new LinkedHashMap<>();
        }
        ProcessDefinitionVersion version = requireVersion(tenantId, instance.getProcessKey(), instance.getVersionNo());
        return fieldPermissionGuard.stripHiddenFields(version, nodeId, instance.getFormData());
    }

    /**
     * 分页查询待办任务（若未指定 assigneeId 则默认过滤当前操作人）
     *
     * @param query 查询条件
     * @return 标准分页结果
     */
    public PageResult<WorkflowTaskVO> pageTodoTasks(WorkflowTaskQuery query) {
        WorkflowTaskQuery effective = prepareTaskQuery(query);
        return taskRepository.findTodoPage(resolveTenantId(), effective).map(WorkflowDomainMapper::toTaskVO);
    }

    /**
     * 分页查询已办任务（若未指定 assigneeId 则默认过滤当前操作人）
     *
     * @param query 查询条件
     * @return 标准分页结果
     */
    public PageResult<WorkflowTaskVO> pageDoneTasks(WorkflowTaskQuery query) {
        WorkflowTaskQuery effective = prepareTaskQuery(query);
        return taskRepository.findDonePage(resolveTenantId(), effective).map(WorkflowDomainMapper::toTaskVO);
    }

    private WorkflowTaskQuery prepareTaskQuery(WorkflowTaskQuery query) {
        WorkflowTaskQuery effective = query != null ? query : new WorkflowTaskQuery();
        if (!StringUtils.hasText(effective.getAssigneeId())) {
            String operator = operatorProvider.getOperatorId();
            if (StringUtils.hasText(operator)) {
                effective.setAssigneeId(operator.trim());
            }
        }
        return effective;
    }

    // ==================== 核心图推进状态机 ====================

    private void driveFromCurrentNode(ProcessInstance instance,
                                      ProcessGraphTopology topology,
                                      ProcessDefinitionVersion version,
                                      ExecutionToken token,
                                      WorkflowNode currentNode,
                                      String operatorId,
                                      LocalDateTime now,
                                      int[] stepCounter) {
        ProcessInstance liveInstance = instance;
        WorkflowNode cursor = currentNode;
        ExecutionToken liveToken = token;

        while (true) {
            if (++stepCounter[0] > properties.getMaxAutoSteps()) {
                throw new WorkflowException(WorkflowResultCode.MAX_AUTO_STEPS_EXCEEDED,
                        "流程推进自动步数超出上限: " + properties.getMaxAutoSteps());
            }

            WorkflowNode nextNode = resolveNextNode(liveInstance, topology, cursor);
            Integer expectedTokenVer = liveToken.getVersion();
            ExecutionTokenStatus expectedTokenStatus = liveToken.getStatus();
            liveToken.setCurrentNodeId(nextNode.getNodeId());
            liveToken.setUpdateBy(operatorId);
            if (!tokenRepository.compareAndUpdate(liveToken, expectedTokenStatus, expectedTokenVer)) {
                throw new WorkflowException(WorkflowResultCode.CONCURRENT_MODIFICATION, "执行令牌推进并发冲突");
            }

            NodeStepOutcome outcome = handleEnteredNode(liveInstance, topology, version, liveToken, nextNode, operatorId, now, stepCounter);
            if (!outcome.continueLoop) {
                return;
            }
            liveInstance = outcome.latestInstance;
            liveToken = outcome.latestToken;
            cursor = nextNode;
        }
    }

    private void enterResolvedNode(ProcessInstance instance,
                                   ProcessGraphTopology topology,
                                   ProcessDefinitionVersion version,
                                   ExecutionToken token,
                                   WorkflowNode enteredNode,
                                   String operatorId,
                                   LocalDateTime now,
                                   int[] stepCounter) {
        if (++stepCounter[0] > properties.getMaxAutoSteps()) {
            throw new WorkflowException(WorkflowResultCode.MAX_AUTO_STEPS_EXCEEDED,
                    "流程推进自动步数超出上限: " + properties.getMaxAutoSteps());
        }
        NodeStepOutcome outcome = handleEnteredNode(instance, topology, version, token, enteredNode, operatorId, now, stepCounter);
        if (outcome.continueLoop) {
            driveFromCurrentNode(outcome.latestInstance, topology, version, outcome.latestToken, enteredNode, operatorId, now, stepCounter);
        }
    }

    private NodeStepOutcome handleEnteredNode(ProcessInstance instance,
                                              ProcessGraphTopology topology,
                                              ProcessDefinitionVersion version,
                                              ExecutionToken token,
                                              WorkflowNode enteredNode,
                                              String operatorId,
                                              LocalDateTime now,
                                              int[] stepCounter) {
        return switch (enteredNode.getNodeType()) {
            case EXCLUSIVE_GATEWAY -> NodeStepOutcome.advance(instance, token);
            case CC_TASK -> {
                executeCcNode(instance, version, enteredNode, operatorId, now);
                yield NodeStepOutcome.advance(instance, token);
            }
            case SERVICE_TASK -> {
                ProcessInstance updatedInstance = executeServiceTaskNode(instance, version, enteredNode, operatorId, now);
                yield NodeStepOutcome.advance(updatedInstance, token);
            }
            case USER_TASK -> {
                boolean autoContinue = enterUserTaskNode(instance, version, token, enteredNode, operatorId, now);
                yield autoContinue
                        ? NodeStepOutcome.advance(instance, token)
                        : NodeStepOutcome.stop();
            }
            case PARALLEL_GATEWAY -> {
                ParallelGatewayRole role = topology.getParallelRole(enteredNode.getNodeId());
                if (role == ParallelGatewayRole.FORK) {
                    executeParallelFork(instance, topology, version, token, enteredNode, operatorId, now, stepCounter);
                    yield NodeStepOutcome.stop();
                } else {
                    ExecutionToken reactivatedParent = executeParallelJoin(instance, topology, token, enteredNode, operatorId);
                    if (reactivatedParent == null) {
                        yield NodeStepOutcome.stop();
                    }
                    ProcessInstance refreshed = requireInstance(instance.getTenantId(), instance.getId());
                    yield NodeStepOutcome.advance(refreshed, reactivatedParent);
                }
            }
            case END -> {
                completeTokenAtEnd(instance, token, enteredNode, operatorId, now);
                yield NodeStepOutcome.stop();
            }
            case START -> throw new WorkflowException(WorkflowResultCode.PROCESS_GRAPH_INVALID,
                    "运行期不允许流转回 START 节点");
        };
    }

    private void executeParallelFork(ProcessInstance instance,
                                     ProcessGraphTopology topology,
                                     ProcessDefinitionVersion version,
                                     ExecutionToken parentToken,
                                     WorkflowNode forkNode,
                                     String operatorId,
                                     LocalDateTime now,
                                     int[] stepCounter) {
        String tenantId = instance.getTenantId();
        String forkNodeId = forkNode.getNodeId().trim();
        String joinNodeId = topology.getMatchingJoinNodeId(forkNodeId);
        List<WorkflowEdge> branchEdges = topology.getOutEdges(forkNodeId);

        Integer expectedParentVer = parentToken.getVersion();
        ExecutionTokenStatus expectedParentStatus = parentToken.getStatus();
        parentToken.setStatus(ExecutionTokenStatus.WAITING_JOIN);
        parentToken.setCurrentNodeId(forkNodeId);
        parentToken.setUpdateBy(operatorId);
        if (!tokenRepository.compareAndUpdate(parentToken, expectedParentStatus, expectedParentVer)) {
            throw new WorkflowException(WorkflowResultCode.CONCURRENT_MODIFICATION, "并行分叉父令牌挂起并发冲突");
        }

        // 先批量落库所有兄弟分支令牌，确保任一分支立即抵达 JOIN 时其余分支令牌均已可见并受栅栏统计
        List<ExecutionToken> childDrafts = new ArrayList<>(branchEdges.size());
        for (WorkflowEdge branchEdge : branchEdges) {
            childDrafts.add(ExecutionToken.builder()
                    .tenantId(tenantId)
                    .instanceId(instance.getId())
                    .parentTokenId(parentToken.getId())
                    .forkNodeId(forkNodeId)
                    .joinNodeId(joinNodeId)
                    .currentNodeId(branchEdge.getTargetNodeId().trim())
                    .status(ExecutionTokenStatus.ACTIVE)
                    .createBy(operatorId)
                    .updateBy(operatorId)
                    .build());
        }
        List<ExecutionToken> savedChildren = tokenRepository.saveBatch(childDrafts);

        for (ExecutionToken child : savedChildren) {
            ProcessInstance latestInstance = instanceRepository.findById(tenantId, instance.getId());
            if (latestInstance == null || latestInstance.getStatus() != ProcessInstanceStatus.RUNNING) {
                return;
            }
            ExecutionToken latestChild = tokenRepository.findById(tenantId, child.getId());
            if (latestChild == null || latestChild.getStatus() != ExecutionTokenStatus.ACTIVE) {
                continue;
            }
            WorkflowNode targetNode = topology.requireNode(latestChild.getCurrentNodeId());
            enterResolvedNode(latestInstance, topology, version, latestChild, targetNode, operatorId, now, stepCounter);
        }
    }

    private ExecutionToken executeParallelJoin(ProcessInstance instance,
                                               ProcessGraphTopology topology,
                                               ExecutionToken branchToken,
                                               WorkflowNode joinNode,
                                               String operatorId) {
        String tenantId = instance.getTenantId();
        String joinNodeId = joinNode.getNodeId().trim();

        Integer expectedBranchVer = branchToken.getVersion();
        ExecutionTokenStatus expectedBranchStatus = branchToken.getStatus();
        branchToken.setStatus(ExecutionTokenStatus.WAITING_JOIN);
        branchToken.setCurrentNodeId(joinNodeId);
        branchToken.setUpdateBy(operatorId);
        if (!tokenRepository.compareAndUpdate(branchToken, expectedBranchStatus, expectedBranchVer)) {
            throw new WorkflowException(WorkflowResultCode.CONCURRENT_MODIFICATION, "并行汇聚分支令牌状态更新并发冲突");
        }

        Long parentTokenId = branchToken.getParentTokenId();
        String forkNodeId = branchToken.getForkNodeId();
        if (parentTokenId == null || !StringUtils.hasText(forkNodeId)) {
            throw new WorkflowException(WorkflowResultCode.PROCESS_GRAPH_INVALID,
                    "并行汇聚节点 [" + joinNodeId + "] 关联的子令牌缺少父令牌或分叉锚点");
        }

        int expectedBranches = topology.getOutEdges(forkNodeId).size();
        List<ExecutionToken> siblings = tokenRepository.listOpenByParentTokenId(
                tenantId, instance.getId(), parentTokenId, forkNodeId);
        if (siblings.size() != expectedBranches) {
            return null;
        }
        for (ExecutionToken sib : siblings) {
            if (sib.getStatus() != ExecutionTokenStatus.WAITING_JOIN
                    || !Objects.equals(joinNodeId, sib.getCurrentNodeId())) {
                return null;
            }
        }

        // 所有兄弟分支已全部抵达同一 JOIN 栅栏，逐个收敛消费兄弟令牌并唤醒父令牌继续向下推进
        for (ExecutionToken sib : siblings) {
            Integer ver = sib.getVersion();
            sib.setStatus(ExecutionTokenStatus.COMPLETED);
            sib.setUpdateBy(operatorId);
            if (!tokenRepository.compareAndUpdate(sib, ExecutionTokenStatus.WAITING_JOIN, ver)) {
                throw new WorkflowException(WorkflowResultCode.CONCURRENT_MODIFICATION, "并行汇聚关闭子令牌并发冲突");
            }
        }

        ExecutionToken parentToken = tokenRepository.findById(tenantId, parentTokenId);
        if (parentToken == null || parentToken.getStatus() != ExecutionTokenStatus.WAITING_JOIN) {
            throw new WorkflowException(WorkflowResultCode.CONCURRENT_MODIFICATION,
                    "并行汇聚父令牌不存在或状态异常: " + parentTokenId);
        }
        Integer parentVer = parentToken.getVersion();
        parentToken.setStatus(ExecutionTokenStatus.ACTIVE);
        parentToken.setCurrentNodeId(joinNodeId);
        parentToken.setUpdateBy(operatorId);
        if (!tokenRepository.compareAndUpdate(parentToken, ExecutionTokenStatus.WAITING_JOIN, parentVer)) {
            throw new WorkflowException(WorkflowResultCode.CONCURRENT_MODIFICATION, "唤醒并行汇聚父令牌并发冲突");
        }
        return parentToken;
    }

    private ProcessInstance executeServiceTaskNode(ProcessInstance instance,
                                                   ProcessDefinitionVersion version,
                                                   WorkflowNode serviceNode,
                                                   String operatorId,
                                                   LocalDateTime now) {
        String handlerKey = trimOrNull(serviceNode.getHandlerKey());
        WorkflowServiceTaskHandler handler = handlerKey != null ? serviceTaskHandlers.get(handlerKey) : null;
        if (handler == null) {
            throw new WorkflowException(WorkflowResultCode.SERVICE_TASK_NOT_FOUND,
                    "自动节点 [" + serviceNode.getNodeId() + "] 指定的处理器未注册: " + handlerKey);
        }

        ServiceTaskContext context = ServiceTaskContext.builder()
                .tenantId(instance.getTenantId())
                .instanceId(instance.getId())
                .processKey(version.getProcessKey())
                .versionNo(version.getVersionNo())
                .businessKey(instance.getBusinessKey())
                .starterId(instance.getStarterId())
                .node(serviceNode)
                .formData(Collections.unmodifiableMap(copyMapDeep(instance.getFormData())))
                .variables(Collections.unmodifiableMap(copyMapDeep(instance.getVariables())))
                .build();

        Map<String, Object> output;
        try {
            output = handler.execute(context);
        } catch (WorkflowException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new WorkflowException(WorkflowResultCode.SERVICE_TASK_FAILED,
                    "自动节点 [" + serviceNode.getNodeId() + "] 处理器 [" + handlerKey + "] 执行失败: " + ex.getMessage(),
                    ex);
        }

        ProcessInstance working = instance;
        if (output != null && !output.isEmpty()) {
            Map<String, Object> mergedVars = copyMapDeep(working.getVariables());
            output.forEach((k, v) -> {
                if (StringUtils.hasText(k)) {
                    mergedVars.put(k.trim(), JsonUtil.deepClone(v));
                }
            });
            Integer expectedInstVer = working.getVersion();
            working.setVariables(mergedVars);
            working.setUpdateBy(operatorId);
            if (!instanceRepository.updateWithVersion(working, ProcessInstanceStatus.RUNNING, expectedInstVer)) {
                throw new WorkflowException(WorkflowResultCode.CONCURRENT_MODIFICATION, "自动节点回写流程变量并发冲突");
            }
        }

        recordHistory(working.getTenantId(), working.getId(), null, serviceNode, WorkflowActionType.SERVICE_EXEC,
                operatorId, null, null, handlerKey, now);
        deferMetric(() -> metricsRecorder.recordTaskAction(WorkflowActionType.SERVICE_EXEC));
        return working;
    }

    private WorkflowNode resolveNextNode(ProcessInstance instance,
                                         ProcessGraphTopology topology,
                                         WorkflowNode currentNode) {
        List<WorkflowEdge> outEdges = topology.getOutEdges(currentNode.getNodeId());
        if (outEdges.isEmpty()) {
            throw new WorkflowException(WorkflowResultCode.PROCESS_GRAPH_INVALID,
                    "节点 [" + currentNode.getNodeId() + "] 缺少下游出边");
        }
        if (currentNode.getNodeType() != WorkflowNodeType.EXCLUSIVE_GATEWAY) {
            return topology.requireNode(outEdges.get(0).getTargetNodeId());
        }

        List<WorkflowEdge> conditionalEdges = outEdges.stream()
                .filter(e -> !Boolean.TRUE.equals(e.getDefaultEdge()))
                .sorted(Comparator.comparing(e -> e.getPriority() != null ? e.getPriority() : 0))
                .toList();

        for (WorkflowEdge edge : conditionalEdges) {
            ConditionEvaluationContext edgeContext = ConditionEvaluationContext.builder()
                    .tenantId(instance.getTenantId())
                    .starterId(instance.getStarterId())
                    .edge(edge)
                    .formData(instance.getFormData())
                    .variables(instance.getVariables())
                    .build();
            if (conditionEvaluator.evaluate(edgeContext)) {
                return topology.requireNode(edge.getTargetNodeId());
            }
        }

        WorkflowEdge defaultEdge = outEdges.stream()
                .filter(e -> Boolean.TRUE.equals(e.getDefaultEdge()))
                .findFirst()
                .orElseThrow(() -> new WorkflowException(WorkflowResultCode.PROCESS_GRAPH_INVALID,
                        "排他网关 [" + currentNode.getNodeId() + "] 缺少默认兜底边"));
        return topology.requireNode(defaultEdge.getTargetNodeId());
    }

    private void executeCcNode(ProcessInstance instance,
                               ProcessDefinitionVersion version,
                               WorkflowNode ccNode,
                               String operatorId,
                               LocalDateTime now) {
        List<String> receivers = resolveNodeUsers(instance, version, ccNode);
        if (receivers.isEmpty()) {
            return;
        }
        createManualCcRecords(instance.getTenantId(), instance, null, ccNode, receivers, operatorId, null, now);
    }

    private boolean enterUserTaskNode(ProcessInstance instance,
                                      ProcessDefinitionVersion version,
                                      ExecutionToken token,
                                      WorkflowNode userNode,
                                      String operatorId,
                                      LocalDateTime now) {
        List<String> assignees = resolveNodeUsers(instance, version, userNode);
        if (assignees.isEmpty()) {
            EmptyAssigneePolicy policy = userNode.getEmptyAssigneePolicy() != null
                    ? userNode.getEmptyAssigneePolicy()
                    : properties.getDefaultEmptyAssigneePolicy();
            switch (policy) {
                case AUTO_PASS -> {
                    recordHistory(instance.getTenantId(), instance.getId(), null, userNode,
                            WorkflowActionType.AUTO_PASS, operatorId, null, null, "空审批人自动通过", now);
                    deferMetric(() -> metricsRecorder.recordTaskAction(WorkflowActionType.AUTO_PASS));
                    return true;
                }
                case AUTO_REJECT -> {
                    recordHistory(instance.getTenantId(), instance.getId(), null, userNode,
                            WorkflowActionType.AUTO_REJECT, operatorId, null, null, "空审批人自动驳回", now);
                    deferMetric(() -> metricsRecorder.recordTaskAction(WorkflowActionType.AUTO_REJECT));
                    terminateInstanceAsStatus(instance.getTenantId(), instance, ProcessInstanceStatus.REJECTED, operatorId, now);
                    return false;
                }
                case FALLBACK_ASSIGNEE -> {
                    List<String> fallback = AssigneeResolutionService.deduplicate(userNode.getFallbackAssignees());
                    if (fallback.isEmpty()) {
                        fallback = AssigneeResolutionService.deduplicate(properties.getDefaultFallbackAssignees());
                    }
                    if (fallback.isEmpty()) {
                        throw new WorkflowException(WorkflowResultCode.ASSIGNEE_EMPTY,
                                "节点 [" + userNode.getNodeId() + "] 审批人及兜底审批人均为空");
                    }
                    assignees = fallback;
                }
                case FAIL_FAST -> throw new WorkflowException(WorkflowResultCode.ASSIGNEE_EMPTY,
                        "节点 [" + userNode.getNodeId() + "] 审批人解析结果为空");
            }
        }

        SignType signType = userNode.getSignType() != null ? userNode.getSignType() : SignType.SINGLE;
        List<String> effectiveAssignees = (signType == SignType.SINGLE && assignees.size() > 1)
                ? List.of(assignees.get(0))
                : assignees;

        List<WorkflowTask> toCreate = new ArrayList<>(effectiveAssignees.size());
        for (String assignee : effectiveAssignees) {
            toCreate.add(WorkflowTask.builder()
                    .tenantId(instance.getTenantId())
                    .instanceId(instance.getId())
                    .tokenId(token.getId())
                    .nodeId(userNode.getNodeId())
                    .nodeName(userNode.getNodeName())
                    .assigneeId(assignee)
                    .signType(signType)
                    .status(WorkflowTaskStatus.PENDING)
                    .createBy(operatorId)
                    .updateBy(operatorId)
                    .build());
        }
        List<WorkflowTask> created = taskRepository.saveBatch(toCreate);
        for (WorkflowTask task : created) {
            deferEvent(TaskCreatedEvent.builder()
                    .tenantId(instance.getTenantId())
                    .instanceId(instance.getId())
                    .processKey(instance.getProcessKey())
                    .versionNo(instance.getVersionNo())
                    .businessKey(instance.getBusinessKey())
                    .operatorId(operatorId)
                    .taskId(task.getId())
                    .nodeId(task.getNodeId())
                    .nodeName(task.getNodeName())
                    .assigneeId(task.getAssigneeId())
                    .signType(task.getSignType())
                    .occurredAt(nowInstant())
                    .build());
        }
        return false;
    }

    private void completeTokenAtEnd(ProcessInstance instance,
                                    ExecutionToken token,
                                    WorkflowNode endNode,
                                    String operatorId,
                                    LocalDateTime now) {
        Integer expectedVer = token.getVersion();
        ExecutionTokenStatus expectedStatus = token.getStatus();
        token.setStatus(ExecutionTokenStatus.COMPLETED);
        token.setUpdateBy(operatorId);
        if (!tokenRepository.compareAndUpdate(token, expectedStatus, expectedVer)) {
            throw new WorkflowException(WorkflowResultCode.CONCURRENT_MODIFICATION, "结束节点令牌关闭并发冲突");
        }
        List<ExecutionToken> openTokens = tokenRepository.listOpenByInstanceId(instance.getTenantId(), instance.getId());
        if (openTokens.isEmpty()) {
            ProcessInstanceStatus finalStatus = endNode.getEndStatus() != null
                    ? endNode.getEndStatus()
                    : ProcessInstanceStatus.APPROVED;
            terminateInstanceAsStatus(instance.getTenantId(), instance, finalStatus, operatorId, now);
        }
    }

    private void terminateInstanceAsStatus(String tenantId,
                                           ProcessInstance instance,
                                           ProcessInstanceStatus finalStatus,
                                           String operatorId,
                                           LocalDateTime now) {
        taskRepository.cancelAllPendingByInstanceId(tenantId, instance.getId(), operatorId);
        tokenRepository.cancelAllOpenByInstanceId(tenantId, instance.getId(), operatorId);

        ProcessInstance fresh = instanceRepository.findById(tenantId, instance.getId());
        if (fresh == null || fresh.getStatus().isTerminal()) {
            return;
        }
        Integer expectedVer = fresh.getVersion();
        ProcessInstanceStatus expectedStatus = fresh.getStatus();
        fresh.setStatus(finalStatus);
        fresh.setEndTime(now);
        fresh.setUpdateBy(operatorId);
        if (!instanceRepository.updateWithVersion(fresh, expectedStatus, expectedVer)) {
            throw new WorkflowException(WorkflowResultCode.CONCURRENT_MODIFICATION, "归档更新实例状态并发冲突");
        }
        deferEvent(ProcessCompletedEvent.builder()
                .tenantId(tenantId)
                .instanceId(fresh.getId())
                .processKey(fresh.getProcessKey())
                .versionNo(fresh.getVersionNo())
                .businessKey(fresh.getBusinessKey())
                .operatorId(operatorId)
                .finalStatus(finalStatus)
                .occurredAt(nowInstant())
                .build());
        deferMetric(() -> metricsRecorder.recordInstanceCompleted(finalStatus));
    }

    // ==================== 内部协同与短锁事务边界编排 ====================

    private List<WorkflowTask> listRoundTasks(String tenantId,
                                              Long instanceId,
                                              Long tokenId,
                                              String nodeId,
                                              WorkflowTask currentTask) {
        if (tokenId == null) {
            return List.of(currentTask);
        }
        List<WorkflowTask> tasks = taskRepository.listByTokenId(tenantId, instanceId, tokenId).stream()
                .filter(t -> Objects.equals(nodeId, t.getNodeId()))
                .toList();
        return tasks.isEmpty() ? List.of(currentTask) : tasks;
    }

    private int computeRequiredVotes(AndSignConfig config, int totalCount) {
        if (totalCount <= 1) {
            return 1;
        }
        AndSignThresholdType type = (config != null && config.getThresholdType() != null)
                ? config.getThresholdType()
                : AndSignThresholdType.ALL;
        return switch (type) {
            case ALL -> totalCount;
            case PERCENTAGE -> {
                int pct = config.getThresholdValue() != null ? config.getThresholdValue() : 100;
                int clampedPct = Math.max(1, Math.min(100, pct));
                int ceilVotes = (int) (((long) totalCount * clampedPct + 99L) / 100L);
                yield Math.min(totalCount, Math.max(1, ceilVotes));
            }
            case COUNT -> {
                int count = config.getThresholdValue() != null ? config.getThresholdValue() : totalCount;
                yield Math.min(totalCount, Math.max(1, count));
            }
        };
    }

    private Set<Long> collectOpenTokenSubtree(Long rootTokenId, List<ExecutionToken> openTokens) {
        Set<Long> collected = new LinkedHashSet<>();
        Deque<Long> queue = new ArrayDeque<>();
        collected.add(rootTokenId);
        queue.add(rootTokenId);
        while (!queue.isEmpty()) {
            Long parentId = queue.poll();
            for (ExecutionToken open : openTokens) {
                if (Objects.equals(parentId, open.getParentTokenId()) && collected.add(open.getId())) {
                    queue.add(open.getId());
                }
            }
        }
        return collected;
    }

    private void ensureNoSiblingPendingForUser(String tenantId,
                                             Long instanceId,
                                             WorkflowTask currentTask,
                                             String targetUserId) {
        List<WorkflowTask> sameRoundTasks = currentTask.getTokenId() != null
                ? taskRepository.listByTokenId(tenantId, instanceId, currentTask.getTokenId())
                : taskRepository.listPendingByNodeId(tenantId, instanceId, currentTask.getNodeId());
        boolean conflict = sameRoundTasks.stream()
                .filter(t -> Objects.equals(currentTask.getNodeId(), t.getNodeId()))
                .filter(t -> t.getStatus() == WorkflowTaskStatus.PENDING)
                .filter(t -> !Objects.equals(currentTask.getId(), t.getId()))
                .anyMatch(t -> Objects.equals(targetUserId, t.getAssigneeId()));
        if (conflict) {
            throw new WorkflowException(WorkflowResultCode.TRANSFER_NOT_ALLOWED,
                    "目标审批人 [" + targetUserId + "] 已在当前节点持有待办任务，禁止重复分配");
        }
    }

    private String formatTransferComment(String rawComment, String originalAssignee, String targetUserId) {
        String note = "[原受派人: " + originalAssignee + " -> 新受派人: " + targetUserId + "]";
        String trimmed = trimOrNull(rawComment);
        return trimmed != null ? trimmed + " " + note : note;
    }

    private List<String> resolveNodeUsers(ProcessInstance instance,
                                          ProcessDefinitionVersion version,
                                          WorkflowNode node) {
        AssigneeResolveContext ctx = AssigneeResolveContext.builder()
                .tenantId(instance.getTenantId())
                .instanceId(instance.getId())
                .processKey(version.getProcessKey())
                .versionNo(version.getVersionNo())
                .businessKey(instance.getBusinessKey())
                .starterId(instance.getStarterId())
                .node(node)
                .assigneeConfig(node.getAssigneeConfig())
                .formData(instance.getFormData())
                .variables(instance.getVariables())
                .starterSelectedAssignees(instance.getStarterSelectedAssignees())
                .build();
        return assigneeService.resolve(ctx);
    }

    private void createManualCcRecords(String tenantId,
                                       ProcessInstance instance,
                                       Long taskId,
                                       WorkflowNode node,
                                       List<String> rawReceivers,
                                       String senderId,
                                       String comment,
                                       LocalDateTime now) {
        List<String> receivers = AssigneeResolutionService.deduplicate(rawReceivers);
        if (receivers.isEmpty()) {
            return;
        }
        List<CcRecord> records = new ArrayList<>(receivers.size());
        for (String receiver : receivers) {
            records.add(CcRecord.builder()
                    .tenantId(tenantId)
                    .instanceId(instance.getId())
                    .taskId(taskId)
                    .nodeId(node.getNodeId())
                    .nodeName(node.getNodeName())
                    .receiverId(receiver)
                    .senderId(senderId)
                    .comment(comment)
                    .readStatus(CcReadStatus.UNREAD)
                    .createBy(senderId)
                    .updateBy(senderId)
                    .build());
        }
        ccRecordRepository.saveBatch(records);
        recordHistory(tenantId, instance.getId(), taskId, node, WorkflowActionType.CC,
                senderId, String.join(",", receivers), null, comment, now);
        deferEvent(CcCreatedEvent.builder()
                .tenantId(tenantId)
                .instanceId(instance.getId())
                .processKey(instance.getProcessKey())
                .versionNo(instance.getVersionNo())
                .businessKey(instance.getBusinessKey())
                .operatorId(senderId)
                .taskId(taskId)
                .nodeId(node.getNodeId())
                .receiverIds(receivers)
                .occurredAt(nowInstant())
                .build());
        deferMetric(() -> metricsRecorder.recordTaskAction(WorkflowActionType.CC));
    }

    private void recordHistory(String tenantId,
                               Long instanceId,
                               Long taskId,
                               WorkflowNode node,
                               WorkflowActionType actionType,
                               String operatorId,
                               String targetUserId,
                               String targetNodeId,
                               String comment,
                               LocalDateTime now) {
        historyRepository.save(TaskHistory.builder()
                .tenantId(tenantId)
                .instanceId(instanceId)
                .taskId(taskId)
                .nodeId(node != null ? node.getNodeId() : null)
                .nodeName(node != null ? node.getNodeName() : null)
                .actionType(actionType)
                .operatorId(operatorId)
                .targetUserId(targetUserId)
                .targetNodeId(targetNodeId)
                .comment(comment)
                .operateTime(now)
                .createBy(operatorId)
                .updateBy(operatorId)
                .build());
    }

    /**
     * 严格执行“获取外置实例短锁 -> 开启事务 -> 事务提交（登记提交后事件/指标） -> 释放外置短锁”生命周期编排
     */
    private <T> T executeInInstanceLockAndTransaction(String tenantId, Long instanceId, Supplier<T> action) {
        return executeInLockAndTransaction(tenantId, instanceId, instanceId, action);
    }

    private <T> T executeInLockAndTransaction(String tenantId,
                                              Long lockKeyId,
                                              Long txInstanceId,
                                              Supplier<T> action) {
        WorkflowLockHandle handle;
        try {
            handle = lockProvider.tryLock(
                    tenantId,
                    lockKeyId,
                    properties.getLock().getWaitTimeout(),
                    properties.getLock().getLeaseTime());
        } catch (WorkflowException ex) {
            if (ex.getResultCode() == WorkflowResultCode.LOCK_ACQUIRE_FAILED) {
                metricsRecorder.recordLockConflict();
            }
            throw ex;
        }

        try {
            return transactionExecutor.execute(tenantId, txInstanceId, () -> {
                DeferredBatch previous = DEFERRED_BATCH.get();
                DeferredBatch current = new DeferredBatch();
                DEFERRED_BATCH.set(current);
                try {
                    T result = action.get();
                    if (previous != null) {
                        previous.events.addAll(current.events);
                        previous.metrics.addAll(current.metrics);
                    } else {
                        flushDeferredBatch(current);
                    }
                    return result;
                } finally {
                    if (previous != null) {
                        DEFERRED_BATCH.set(previous);
                    } else {
                        DEFERRED_BATCH.remove();
                    }
                }
            });
        } finally {
            lockProvider.unlock(handle);
        }
    }

    private static Long deriveBusinessKeyLockId(String processKey, String businessKey) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest((processKey + "\0" + businessKey).getBytes(StandardCharsets.UTF_8));
            long raw = 0L;
            for (int i = 0; i < 8; i++) {
                raw = (raw << 8) | (hash[i] & 0xFFL);
            }
            return raw >= 0L ? -(raw + 1L) : raw;
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 算法不可用", ex);
        }
    }

    private void flushDeferredBatch(DeferredBatch batch) {
        if (batch == null) {
            return;
        }
        if (!batch.events.isEmpty()) {
            List<WorkflowEvent> eventsToPublish = List.copyOf(batch.events);
            if (eventPublisher instanceof DefaultWorkflowEventPublisher) {
                eventsToPublish.forEach(this::publishEventSafely);
            } else {
                TransactionUtil.executeAfterCommit(() -> eventsToPublish.forEach(this::publishEventSafely));
            }
        }
        if (!batch.metrics.isEmpty()) {
            List<Runnable> metricTasks = List.copyOf(batch.metrics);
            TransactionUtil.executeAfterCommit(() -> metricTasks.forEach(this::runMetricSafely));
        }
    }

    private void publishEventSafely(WorkflowEvent event) {
        try {
            eventPublisher.publish(event);
        } catch (RuntimeException ex) {
            log.warn("工作流领域事件派发异常，已受控隔离防止影响主流程: event={}",
                    event != null ? event.getClass().getSimpleName() : "null", ex);
        }
    }

    private void runMetricSafely(Runnable metricTask) {
        try {
            metricTask.run();
        } catch (RuntimeException ex) {
            log.warn("工作流度量指标记录异常，已受控隔离防止影响主流程", ex);
        }
    }

    private void deferEvent(WorkflowEvent event) {
        if (event == null) {
            return;
        }
        DeferredBatch batch = DEFERRED_BATCH.get();
        if (batch != null) {
            batch.events.add(event);
        } else {
            eventPublisher.publish(event);
        }
    }

    private void deferMetric(Runnable metricAction) {
        if (metricAction == null) {
            return;
        }
        DeferredBatch batch = DEFERRED_BATCH.get();
        if (batch != null) {
            batch.metrics.add(metricAction);
        } else {
            metricAction.run();
        }
    }

    private ProcessInstance requireInstance(String tenantId, Long instanceId) {
        ProcessInstance instance = instanceRepository.findById(tenantId, instanceId);
        if (instance == null) {
            throw new WorkflowException(WorkflowResultCode.INSTANCE_NOT_FOUND, "流程实例不存在: " + instanceId);
        }
        return instance;
    }

    private ProcessInstance requireRunningInstance(String tenantId, Long instanceId) {
        ProcessInstance instance = requireInstance(tenantId, instanceId);
        if (instance.getStatus() != ProcessInstanceStatus.RUNNING) {
            throw new WorkflowException(WorkflowResultCode.INSTANCE_STATE_INVALID,
                    "流程实例当前状态 [" + instance.getStatus() + "] 不允许执行操作");
        }
        return instance;
    }

    private ProcessDefinitionVersion requireVersion(String tenantId, String processKey, Integer versionNo) {
        ProcessDefinitionVersion version = versionRepository.findByProcessKeyAndVersion(tenantId, processKey, versionNo);
        if (version == null) {
            throw new WorkflowException(WorkflowResultCode.PROCESS_DEF_VERSION_NOT_FOUND,
                    "流程版本快照不存在: " + processKey + " v" + versionNo);
        }
        return version;
    }

    private WorkflowNode requireNode(ProcessGraph graph, String nodeId) {
        if (graph == null || CollectionUtils.isEmpty(graph.getNodes()) || !StringUtils.hasText(nodeId)) {
            throw new WorkflowException(WorkflowResultCode.PROCESS_GRAPH_INVALID, "未找到节点: " + nodeId);
        }
        String trimmed = nodeId.trim();
        return graph.getNodes().stream()
                .filter(n -> Objects.equals(trimmed, n.getNodeId() != null ? n.getNodeId().trim() : null))
                .findFirst()
                .orElseThrow(() -> new WorkflowException(WorkflowResultCode.PROCESS_GRAPH_INVALID, "节点不存在: " + nodeId));
    }

    private Map<String, List<String>> copySelectedAssignees(Map<String, List<String>> source) {
        if (CollectionUtils.isEmpty(source)) {
            return new LinkedHashMap<>();
        }
        Map<String, List<String>> copy = new LinkedHashMap<>();
        source.forEach((k, v) -> {
            if (StringUtils.hasText(k) && !CollectionUtils.isEmpty(v)) {
                copy.put(k.trim(), AssigneeResolutionService.deduplicate(v));
            }
        });
        return copy;
    }

    private Map<String, Object> copyMapDeep(Map<String, Object> source) {
        if (CollectionUtils.isEmpty(source)) {
            return new LinkedHashMap<>();
        }
        return JsonUtil.deepClone(new LinkedHashMap<>(source));
    }

    private String resolveTenantId() {
        String tenantId = tenantProvider.getTenantId();
        return StringUtils.hasText(tenantId) ? tenantId.trim() : "";
    }

    private String requireOperatorId() {
        String operatorId = operatorProvider.getOperatorId();
        if (!StringUtils.hasText(operatorId)) {
            throw new WorkflowException(WorkflowResultCode.OPERATOR_REQUIRED, "当前操作人标识不能为空");
        }
        return operatorId.trim();
    }

    private LocalDateTime nowLocalDateTime() {
        return LocalDateTime.now(clock);
    }

    private Instant nowInstant() {
        return Instant.now(clock);
    }

    private static String trimOrNull(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    private static final class DeferredBatch {
        private final List<WorkflowEvent> events = new ArrayList<>();
        private final List<Runnable> metrics = new ArrayList<>();
    }

    private record NodeStepOutcome(boolean continueLoop, ProcessInstance latestInstance, ExecutionToken latestToken) {

        static NodeStepOutcome advance(ProcessInstance instance, ExecutionToken token) {
            return new NodeStepOutcome(true, instance, token);
        }

        static NodeStepOutcome stop() {
            return new NodeStepOutcome(false, null, null);
        }
    }
}
