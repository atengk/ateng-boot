package io.github.atengk.boot.sample.workflow.controller;

import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.model.PageResult;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.sample.workflow.config.SampleWorkflowEventRecorder;
import io.github.atengk.boot.sample.workflow.dto.CommentActionHttpRequest;
import io.github.atengk.boot.sample.workflow.dto.ResubmitInstanceHttpRequest;
import io.github.atengk.boot.sample.workflow.dto.StartExpenseInstanceHttpRequest;
import io.github.atengk.boot.sample.workflow.vo.WorkflowEventSummaryVO;
import io.github.atengk.boot.workflow.enums.ProcessInstanceStatus;
import io.github.atengk.boot.workflow.model.request.ProcessInstanceQuery;
import io.github.atengk.boot.workflow.model.request.ResubmitProcessRequest;
import io.github.atengk.boot.workflow.model.request.StartProcessRequest;
import io.github.atengk.boot.workflow.model.request.TerminateInstanceRequest;
import io.github.atengk.boot.workflow.model.request.WithdrawProcessRequest;
import io.github.atengk.boot.workflow.model.vo.ProcessInstanceVO;
import io.github.atengk.boot.workflow.model.vo.TaskHistoryVO;
import io.github.atengk.boot.workflow.template.WorkflowTemplate;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 流程实例发起、重提、撤回、强终及审计历史查询控制器
 *
 * @author Ateng
 * @since 2026-12-14
 */
@RestController
@RequestMapping("/sample/workflow/instances")
@RequiredArgsConstructor
public class WorkflowInstanceController {

    private final WorkflowTemplate workflowTemplate;
    private final SampleWorkflowEventRecorder eventRecorder;

    /**
     * 发起流程审批实例（自动执行前置 SERVICE_TASK 并流转至首个审批停留点）
     *
     * @param request 发起参数
     * @return 新建流程实例视图
     */
    @PostMapping("/start")
    public Result<ProcessInstanceVO> startProcess(@Valid @RequestBody StartExpenseInstanceHttpRequest request) {
        StartProcessRequest cmd = StartProcessRequest.builder()
                .processKey(request.getProcessKey())
                .versionNo(request.getVersionNo())
                .businessKey(request.getBusinessKey())
                .title(request.getTitle())
                .formData(request.getFormData())
                .variables(request.getVariables())
                .starterSelectedAssignees(request.getStarterSelectedAssignees())
                .ccUserIds(request.getCcUserIds())
                .comment(request.getComment())
                .preventDuplicateActiveBusinessKey(request.getPreventDuplicateActiveBusinessKey())
                .build();
        return Result.success(workflowTemplate.startProcess(cmd));
    }

    /**
     * 发起人重提处于 RETURNED 暂停态的流程实例
     *
     * @param instanceId 实例 ID
     * @param request    重提参数
     * @return 更新后的流程实例视图
     */
    @PostMapping("/{instanceId}/resubmit")
    public Result<ProcessInstanceVO> resubmit(@PathVariable Long instanceId,
                                              @Valid @RequestBody(required = false) ResubmitInstanceHttpRequest request) {
        ResubmitInstanceHttpRequest safeReq = request != null ? request : new ResubmitInstanceHttpRequest();
        ResubmitProcessRequest cmd = ResubmitProcessRequest.builder()
                .instanceId(instanceId)
                .formData(safeReq.getFormData())
                .variables(safeReq.getVariables())
                .starterSelectedAssignees(safeReq.getStarterSelectedAssignees())
                .ccUserIds(safeReq.getCcUserIds())
                .comment(safeReq.getComment())
                .build();
        return Result.success(workflowTemplate.resubmit(cmd));
    }

    /**
     * 发起人撤回在途流程实例
     *
     * @param instanceId 实例 ID
     * @param request    撤回附言
     * @return 更新后的流程实例视图
     */
    @PostMapping("/{instanceId}/withdraw")
    public Result<ProcessInstanceVO> withdraw(@PathVariable Long instanceId,
                                              @Valid @RequestBody(required = false) CommentActionHttpRequest request) {
        String comment = request != null ? request.getComment() : null;
        return Result.success(workflowTemplate.withdraw(WithdrawProcessRequest.builder()
                .instanceId(instanceId)
                .comment(comment)
                .build()));
    }

    /**
     * 管理员特权强制终止在途流程实例
     *
     * @param instanceId 实例 ID
     * @param request    终止原因
     * @return 更新后的流程实例视图
     */
    @PostMapping("/{instanceId}/terminate")
    public Result<ProcessInstanceVO> terminateInstance(@PathVariable Long instanceId,
                                                       @Valid @RequestBody(required = false) CommentActionHttpRequest request) {
        String comment = request != null ? request.getComment() : null;
        return Result.success(workflowTemplate.terminateInstance(TerminateInstanceRequest.builder()
                .instanceId(instanceId)
                .comment(comment)
                .build()));
    }

    /**
     * 查询流程实例详情
     *
     * @param instanceId 实例 ID
     * @return 实例视图
     */
    @GetMapping("/{instanceId}")
    public Result<ProcessInstanceVO> getInstance(@PathVariable Long instanceId) {
        return Result.success(workflowTemplate.getInstance(instanceId));
    }

    /**
     * 查询流程实例在指定节点视角下的可见表单数据（自动裁剪 HIDDEN 字段）
     *
     * @param instanceId 实例 ID
     * @param nodeId     目标节点编码（可为空，为空时返回完整深拷贝表单）
     * @return 可见表单数据映射
     */
    @GetMapping("/{instanceId}/visible-form-data")
    public Result<Map<String, Object>> getInstanceVisibleFormData(@PathVariable Long instanceId,
                                                                  @RequestParam(required = false) String nodeId) {
        return Result.success(workflowTemplate.getInstanceVisibleFormData(instanceId, nodeId));
    }

    /**
     * 分页查询流程实例列表
     *
     * @param current      当前页码
     * @param size         每页条数
     * @param processKey   流程编码
     * @param businessKey  业务单号
     * @param starterId    发起人
     * @param status       实例状态
     * @param titleKeyword 标题关键字
     * @return 标准分页结果
     */
    @GetMapping("/page")
    public Result<PageResult<ProcessInstanceVO>> pageInstances(@RequestParam(defaultValue = "1") long current,
                                                               @RequestParam(defaultValue = "10") long size,
                                                               @RequestParam(required = false) String processKey,
                                                               @RequestParam(required = false) String businessKey,
                                                               @RequestParam(required = false) String starterId,
                                                               @RequestParam(required = false) ProcessInstanceStatus status,
                                                               @RequestParam(required = false) String titleKeyword) {
        ProcessInstanceQuery query = new ProcessInstanceQuery();
        query.setCurrent(current);
        query.setSize(size);
        query.setProcessKey(processKey);
        query.setBusinessKey(businessKey);
        query.setStarterId(starterId);
        query.setStatus(status);
        query.setTitleKeyword(titleKeyword);
        return Result.success(workflowTemplate.pageInstances(query));
    }

    /**
     * 查询实例全链路审批操作历史流水
     *
     * @param instanceId 实例 ID
     * @return 不可变审批历史列表
     */
    @GetMapping("/{instanceId}/histories")
    public Result<List<TaskHistoryVO>> listHistories(@PathVariable Long instanceId) {
        return Result.success(workflowTemplate.listTaskHistories(instanceId));
    }

    /**
     * 查询当前租户下指定实例捕获的事务提交后 (afterCommit) 领域事件列表
     *
     * @param instanceId 实例 ID
     * @return 领域事件摘要列表
     */
    @GetMapping("/{instanceId}/events")
    public Result<List<WorkflowEventSummaryVO>> listCommittedEvents(@PathVariable Long instanceId) {
        return Result.success(eventRecorder.listEvents(TenantContextHolder.getTenantId(), instanceId));
    }
}
