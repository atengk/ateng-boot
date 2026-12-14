package io.github.atengk.boot.workflow.template;

import io.github.atengk.boot.core.model.PageResult;
import io.github.atengk.boot.workflow.core.AssigneeResolutionService;
import io.github.atengk.boot.workflow.core.DefaultWorkflowConditionEvaluator;
import io.github.atengk.boot.workflow.core.FieldPermissionGuard;
import io.github.atengk.boot.workflow.core.ProcessGraphValidator;
import io.github.atengk.boot.workflow.core.WorkflowDomainMapper;
import io.github.atengk.boot.workflow.enums.CcReadStatus;
import io.github.atengk.boot.workflow.enums.EmptyAssigneePolicy;
import io.github.atengk.boot.workflow.enums.ExecutionTokenStatus;
import io.github.atengk.boot.workflow.enums.FieldPermission;
import io.github.atengk.boot.workflow.enums.ProcessDefinitionStatus;
import io.github.atengk.boot.workflow.enums.ProcessInstanceStatus;
import io.github.atengk.boot.workflow.enums.SignType;
import io.github.atengk.boot.workflow.enums.WorkflowActionType;
import io.github.atengk.boot.workflow.enums.WorkflowNodeType;
import io.github.atengk.boot.workflow.enums.WorkflowTaskStatus;
import io.github.atengk.boot.workflow.event.CcCreatedEvent;
import io.github.atengk.boot.workflow.event.ProcessCompletedEvent;
import io.github.atengk.boot.workflow.event.ProcessStartedEvent;
import io.github.atengk.boot.workflow.event.TaskCompletedEvent;
import io.github.atengk.boot.workflow.event.TaskCreatedEvent;
import io.github.atengk.boot.workflow.exception.WorkflowException;
import io.github.atengk.boot.workflow.exception.WorkflowResultCode;
import io.github.atengk.boot.workflow.model.domain.CcRecord;
import io.github.atengk.boot.workflow.model.domain.ExecutionToken;
import io.github.atengk.boot.workflow.model.domain.ProcessDefinition;
import io.github.atengk.boot.workflow.model.domain.ProcessDefinitionVersion;
import io.github.atengk.boot.workflow.model.domain.ProcessInstance;
import io.github.atengk.boot.workflow.model.domain.TaskHistory;
import io.github.atengk.boot.workflow.model.domain.WorkflowTask;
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
import io.github.atengk.boot.workflow.model.request.RejectTaskRequest;
import io.github.atengk.boot.workflow.model.request.SaveProcessDefinitionRequest;
import io.github.atengk.boot.workflow.model.request.StartProcessRequest;
import io.github.atengk.boot.workflow.model.request.WorkflowTaskQuery;
import io.github.atengk.boot.workflow.model.vo.CcRecordVO;
import io.github.atengk.boot.workflow.model.vo.ProcessDefinitionVO;
import io.github.atengk.boot.workflow.model.vo.ProcessDefinitionVersionVO;
import io.github.atengk.boot.workflow.model.vo.ProcessInstanceVO;
import io.github.atengk.boot.workflow.model.vo.TaskHistoryVO;
import io.github.atengk.boot.workflow.model.vo.WorkflowTaskVO;
import io.github.atengk.boot.workflow.properties.WorkflowProperties;
import io.github.atengk.boot.workflow.spi.AssigneeResolveContext;
import io.github.atengk.boot.workflow.spi.ConditionEvaluationContext;
import io.github.atengk.boot.workflow.spi.WorkflowAssigneeResolver;
import io.github.atengk.boot.workflow.spi.WorkflowConditionEvaluator;
import io.github.atengk.boot.workflow.spi.WorkflowEventPublisher;
import io.github.atengk.boot.workflow.spi.WorkflowLockHandle;
import io.github.atengk.boot.workflow.spi.WorkflowLockProvider;
import io.github.atengk.boot.workflow.spi.WorkflowOperatorProvider;
import io.github.atengk.boot.workflow.spi.WorkflowServiceTaskHandler;
import io.github.atengk.boot.workflow.spi.WorkflowTenantProvider;
import io.github.atengk.boot.workflow.spi.repository.CcRecordRepository;
import io.github.atengk.boot.workflow.spi.repository.ExecutionTokenRepository;
import io.github.atengk.boot.workflow.spi.repository.ProcessDefinitionRepository;
import io.github.atengk.boot.workflow.spi.repository.ProcessDefinitionVersionRepository;
import io.github.atengk.boot.workflow.spi.repository.ProcessInstanceRepository;
import io.github.atengk.boot.workflow.spi.repository.TaskHistoryRepository;
import io.github.atengk.boot.workflow.spi.repository.WorkflowTaskRepository;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * 轻量持久化审批工作流引擎对外唯一无状态编程主操作门面
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class WorkflowTemplate {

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
    private final ProcessGraphValidator graphValidator;
    private final FieldPermissionGuard fieldPermissionGuard;
    private final AssigneeResolutionService assigneeService;
    private final Map<String, WorkflowServiceTaskHandler> serviceTaskHandlers;
    private final Clock clock;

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
        ProcessDefinition def = definitionRepository.findByProcessKey(tenantId, processKey.trim());
        if (def == null) {
            throw new WorkflowException(WorkflowResultCode.PROCESS_DEF_NOT_FOUND, "流程定义不存在: " + processKey);
        }

        graphValidator.validateOrThrow(def.getDraftGraph());

        int nextVersion = (def.getLatestVersion() == null ? 0 : def.getLatestVersion()) + 1;
        ProcessDefinitionVersion versionSnapshot = ProcessDefinitionVersion.builder()
                .tenantId(tenantId)
                .processDefId(def.getId())
                .processKey(def.getProcessKey())
                .versionNo(nextVersion)
                .name(def.getName())
                .category(def.getCategory())
                .graph(def.getDraftGraph())
                .formSchema(def.getDraftFormSchema() != null ? def.getDraftFormSchema() : new LinkedHashMap<>())
                .fieldPermissions(def.getDraftFieldPermissions() != null ? def.getDraftFieldPermissions() : new LinkedHashMap<>())
                .policy(def.getDraftPolicy() != null ? def.getDraftPolicy() : new ProcessPolicy())
                .createBy(operatorId)
                .updateBy(operatorId)
                .build();
        ProcessDefinitionVersion savedVersion = versionRepository.save(versionSnapshot);

        Integer expectedVersion = def.getVersion();
        def.setLatestVersion(nextVersion);
        def.setPublishedVersion(nextVersion);
        def.setStatus(ProcessDefinitionStatus.PUBLISHED);
        def.setUpdateBy(operatorId);
        if (!definitionRepository.updateWithVersion(def, expectedVersion)) {
            throw new WorkflowException(WorkflowResultCode.CONCURRENT_MODIFICATION,
                    "发布流程定义时发生并发冲突: " + processKey);
        }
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

    // ==================== 流程实例发起与审批流转 ====================

    /**
     * 发起流程实例并推进至首个停留节点或直接归档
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

        String businessKey = trimOrNull(request.getBusinessKey());
        boolean preventDup = Boolean.TRUE.equals(request.getPreventDuplicateActiveBusinessKey())
                || (version.getPolicy() != null && Boolean.TRUE.equals(version.getPolicy().getPreventDuplicateActiveBusinessKey()));
        if (preventDup && StringUtils.hasText(businessKey)
                && instanceRepository.existsActiveByBusinessKey(tenantId, processKey, businessKey)) {
            throw new WorkflowException(WorkflowResultCode.DUPLICATE_ACTIVE_BUSINESS_KEY,
                    "业务单据 [" + businessKey + "] 在流程 [" + processKey + "] 中已存在在途实例");
        }

        WorkflowNode startNode = findSingleStartNode(version.getGraph());
        Map<String, Object> safeFormData = fieldPermissionGuard.applyAndValidate(
                version, startNode.getNodeId(), Collections.emptyMap(),
                request.getFormData(), properties.getFieldPermissionMode());
        Map<String, Object> safeVariables = request.getVariables() != null
                ? new LinkedHashMap<>(request.getVariables())
                : new LinkedHashMap<>();

        LocalDateTime now = nowLocalDateTime();
        ProcessInstance instance = ProcessInstance.builder()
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

        eventPublisher.publish(ProcessStartedEvent.builder()
                .tenantId(tenantId)
                .instanceId(instance.getId())
                .processKey(instance.getProcessKey())
                .versionNo(instance.getVersionNo())
                .businessKey(instance.getBusinessKey())
                .operatorId(operatorId)
                .starterId(instance.getStarterId())
                .occurredAt(nowInstant())
                .build());

        final ProcessInstance createdInstance = instance;
        final ExecutionToken createdToken = rootToken;
        return WorkflowDomainMapper.toInstanceVO(withInstanceLock(tenantId, instance.getId(), () -> {
            ProcessInstance latest = instanceRepository.findById(tenantId, createdInstance.getId());
            advanceToken(latest, version, createdToken, operatorId, now, 0);
            return instanceRepository.findById(tenantId, createdInstance.getId());
        }));
    }

    /**
     * 审批通过待办任务（支持 SINGLE 与 OR_SIGN）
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

        return WorkflowDomainMapper.toInstanceVO(withInstanceLock(tenantId, preCheck.getInstanceId(), () -> {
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
            WorkflowNode node = requireNode(version.getGraph(), task.getNodeId());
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

            SignType signType = node.getSignType() != null ? node.getSignType() : SignType.SINGLE;
            if (signType == SignType.AND_SIGN) {
                throw new WorkflowException(WorkflowResultCode.FEATURE_NOT_SUPPORTED,
                        "会签阈值裁决将于后续版本接入，当前节点仅支持 SINGLE 与 OR_SIGN");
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

            eventPublisher.publish(TaskCompletedEvent.builder()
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

            taskRepository.cancelPendingByNodeExceptTask(tenantId, instance.getId(), node.getNodeId(), task.getId(), operatorId);

            ExecutionToken token = tokenRepository.findById(tenantId, task.getTokenId());
            if (token != null && token.getStatus() == ExecutionTokenStatus.ACTIVE) {
                advanceFromCurrentNode(instance, version, token, node, operatorId, now, 0);
            }
            return instanceRepository.findById(tenantId, instance.getId());
        }));
    }

    /**
     * 驳回待办任务并终止整个流程实例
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

        return WorkflowDomainMapper.toInstanceVO(withInstanceLock(tenantId, preCheck.getInstanceId(), () -> {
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
            WorkflowNode node = requireNode(version.getGraph(), task.getNodeId());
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

            eventPublisher.publish(TaskCompletedEvent.builder()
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

            terminateInstanceAsStatus(tenantId, instance, ProcessInstanceStatus.REJECTED, operatorId, now);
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
        ProcessInstance instance = instanceRepository.findById(tenantId, request.getInstanceId());
        if (instance == null) {
            throw new WorkflowException(WorkflowResultCode.INSTANCE_NOT_FOUND, "流程实例不存在: " + request.getInstanceId());
        }
        List<String> receivers = AssigneeResolutionService.deduplicate(request.getTargetUserIds());
        if (receivers.isEmpty()) {
            throw new WorkflowException(WorkflowResultCode.INVALID_PARAMETER, "抄送目标用户不能为空");
        }
        WorkflowNode dummyNode = WorkflowNode.builder().nodeId("MANUAL_CC").nodeName("人工抄送").build();
        if (request.getTaskId() != null) {
            WorkflowTask task = taskRepository.findById(tenantId, request.getTaskId());
            if (task != null) {
                dummyNode = WorkflowNode.builder().nodeId(task.getNodeId()).nodeName(task.getNodeName()).build();
            }
        }
        createManualCcRecords(tenantId, instance, request.getTaskId(), dummyNode, receivers,
                operatorId, trimOrNull(request.getComment()), nowLocalDateTime());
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

    private void advanceToken(ProcessInstance instance,
                              ProcessDefinitionVersion version,
                              ExecutionToken token,
                              String operatorId,
                              LocalDateTime now,
                              int steps) {
        WorkflowNode currentNode = requireNode(version.getGraph(), token.getCurrentNodeId());
        advanceFromCurrentNode(instance, version, token, currentNode, operatorId, now, steps);
    }

    private void advanceFromCurrentNode(ProcessInstance instance,
                                        ProcessDefinitionVersion version,
                                        ExecutionToken token,
                                        WorkflowNode currentNode,
                                        String operatorId,
                                        LocalDateTime now,
                                        int steps) {
        int currentSteps = steps;
        WorkflowNode cursor = currentNode;
        while (true) {
            if (++currentSteps > properties.getMaxAutoSteps()) {
                throw new WorkflowException(WorkflowResultCode.MAX_AUTO_STEPS_EXCEEDED,
                        "流程推进自动步数超出上限: " + properties.getMaxAutoSteps());
            }

            WorkflowNode nextNode = resolveNextNode(instance, version, cursor);
            Integer expectedTokenVer = token.getVersion();
            ExecutionTokenStatus expectedTokenStatus = token.getStatus();
            token.setCurrentNodeId(nextNode.getNodeId());
            token.setUpdateBy(operatorId);
            if (!tokenRepository.compareAndUpdate(token, expectedTokenStatus, expectedTokenVer)) {
                throw new WorkflowException(WorkflowResultCode.CONCURRENT_MODIFICATION, "执行令牌推进并发冲突");
            }

            switch (nextNode.getNodeType()) {
                case EXCLUSIVE_GATEWAY -> cursor = nextNode;
                case CC_TASK -> {
                    executeCcNode(instance, version, nextNode, operatorId, now);
                    cursor = nextNode;
                }
                case USER_TASK -> {
                    boolean autoContinue = enterUserTaskNode(instance, version, token, nextNode, operatorId, now);
                    if (!autoContinue) {
                        return;
                    }
                    cursor = nextNode;
                }
                case END -> {
                    completeTokenAtEnd(instance, token, nextNode, operatorId, now);
                    return;
                }
                case PARALLEL_GATEWAY, SERVICE_TASK -> throw new WorkflowException(
                        WorkflowResultCode.FEATURE_NOT_SUPPORTED,
                        "节点类型 [" + nextNode.getNodeType().getCode() + "] 运行期流转将在下一迭代交付");
                case START -> throw new WorkflowException(WorkflowResultCode.PROCESS_GRAPH_INVALID,
                        "运行期不允许流转回 START 节点");
            }
        }
    }

    private WorkflowNode resolveNextNode(ProcessInstance instance,
                                         ProcessDefinitionVersion version,
                                         WorkflowNode currentNode) {
        List<WorkflowEdge> outEdges = findOutEdges(version.getGraph(), currentNode.getNodeId());
        if (outEdges.isEmpty()) {
            throw new WorkflowException(WorkflowResultCode.PROCESS_GRAPH_INVALID,
                    "节点 [" + currentNode.getNodeId() + "] 缺少下游出边");
        }
        if (currentNode.getNodeType() != WorkflowNodeType.EXCLUSIVE_GATEWAY) {
            return requireNode(version.getGraph(), outEdges.get(0).getTargetNodeId());
        }

        List<WorkflowEdge> conditionalEdges = outEdges.stream()
                .filter(e -> !Boolean.TRUE.equals(e.getDefaultEdge()))
                .sorted(Comparator.comparing(e -> e.getPriority() != null ? e.getPriority() : 0))
                .toList();

        ConditionEvaluationContext evalContext = ConditionEvaluationContext.builder()
                .tenantId(instance.getTenantId())
                .starterId(instance.getStarterId())
                .formData(instance.getFormData())
                .variables(instance.getVariables())
                .build();

        for (WorkflowEdge edge : conditionalEdges) {
            ConditionEvaluationContext edgeContext = ConditionEvaluationContext.builder()
                    .tenantId(evalContext.getTenantId())
                    .starterId(evalContext.getStarterId())
                    .edge(edge)
                    .formData(evalContext.getFormData())
                    .variables(evalContext.getVariables())
                    .build();
            if (conditionEvaluator.evaluate(edgeContext)) {
                return requireNode(version.getGraph(), edge.getTargetNodeId());
            }
        }

        WorkflowEdge defaultEdge = outEdges.stream()
                .filter(e -> Boolean.TRUE.equals(e.getDefaultEdge()))
                .findFirst()
                .orElseThrow(() -> new WorkflowException(WorkflowResultCode.PROCESS_GRAPH_INVALID,
                        "排他网关 [" + currentNode.getNodeId() + "] 缺少默认兜底边"));
        return requireNode(version.getGraph(), defaultEdge.getTargetNodeId());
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
                    return true;
                }
                case AUTO_REJECT -> {
                    recordHistory(instance.getTenantId(), instance.getId(), null, userNode,
                            WorkflowActionType.AUTO_REJECT, operatorId, null, null, "空审批人自动驳回", now);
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
            eventPublisher.publish(TaskCreatedEvent.builder()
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
        eventPublisher.publish(ProcessCompletedEvent.builder()
                .tenantId(tenantId)
                .instanceId(fresh.getId())
                .processKey(fresh.getProcessKey())
                .versionNo(fresh.getVersionNo())
                .businessKey(fresh.getBusinessKey())
                .operatorId(operatorId)
                .finalStatus(finalStatus)
                .occurredAt(nowInstant())
                .build());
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
        eventPublisher.publish(CcCreatedEvent.builder()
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

    private <T> T withInstanceLock(String tenantId, Long instanceId, Supplier<T> action) {
        WorkflowLockHandle handle = lockProvider.tryLock(
                tenantId,
                instanceId,
                properties.getLock().getWaitTimeout(),
                properties.getLock().getLeaseTime());
        try {
            return action.get();
        } finally {
            lockProvider.unlock(handle);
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
                    "流程实例当前状态 [" + instance.getStatus() + "] 不允许审批");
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

    private WorkflowNode findSingleStartNode(ProcessGraph graph) {
        if (graph == null || CollectionUtils.isEmpty(graph.getNodes())) {
            throw new WorkflowException(WorkflowResultCode.PROCESS_GRAPH_INVALID, "流程图为空");
        }
        return graph.getNodes().stream()
                .filter(n -> n.getNodeType() == WorkflowNodeType.START)
                .findFirst()
                .orElseThrow(() -> new WorkflowException(WorkflowResultCode.PROCESS_GRAPH_INVALID, "流程图缺少 START 节点"));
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

    private List<WorkflowEdge> findOutEdges(ProcessGraph graph, String sourceNodeId) {
        if (graph == null || CollectionUtils.isEmpty(graph.getEdges()) || !StringUtils.hasText(sourceNodeId)) {
            return Collections.emptyList();
        }
        String trimmed = sourceNodeId.trim();
        return graph.getEdges().stream()
                .filter(e -> Objects.equals(trimmed, e.getSourceNodeId() != null ? e.getSourceNodeId().trim() : null))
                .toList();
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
}
