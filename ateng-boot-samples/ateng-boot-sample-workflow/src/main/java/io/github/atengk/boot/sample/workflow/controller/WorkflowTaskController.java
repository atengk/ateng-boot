package io.github.atengk.boot.sample.workflow.controller;

import io.github.atengk.boot.core.model.PageResult;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.sample.workflow.dto.ApproveTaskHttpRequest;
import io.github.atengk.boot.sample.workflow.dto.AssignUserHttpRequest;
import io.github.atengk.boot.sample.workflow.dto.CommentActionHttpRequest;
import io.github.atengk.boot.sample.workflow.dto.ReturnTaskHttpRequest;
import io.github.atengk.boot.workflow.enums.FieldPermission;
import io.github.atengk.boot.workflow.enums.WorkflowTaskStatus;
import io.github.atengk.boot.workflow.model.request.ApproveTaskRequest;
import io.github.atengk.boot.workflow.model.request.ReassignTaskRequest;
import io.github.atengk.boot.workflow.model.request.RejectTaskRequest;
import io.github.atengk.boot.workflow.model.request.ReturnTaskRequest;
import io.github.atengk.boot.workflow.model.request.TransferTaskRequest;
import io.github.atengk.boot.workflow.model.request.WorkflowTaskQuery;
import io.github.atengk.boot.workflow.model.vo.ProcessInstanceVO;
import io.github.atengk.boot.workflow.model.vo.ReturnableNodeVO;
import io.github.atengk.boot.workflow.model.vo.WorkflowTaskVO;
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
 * 人工审批待办/已办任务、退回、转办及管理员改派控制器
 *
 * @author Ateng
 * @since 2026-12-14
 */
@RestController
@RequestMapping("/sample/workflow/tasks")
@RequiredArgsConstructor
public class WorkflowTaskController {

    private final WorkflowTemplate workflowTemplate;

    /**
     * 查询单个任务详情
     *
     * @param taskId 任务 ID
     * @return 任务视图
     */
    @GetMapping("/{taskId}")
    public Result<WorkflowTaskVO> getTask(@PathVariable Long taskId) {
        return Result.success(workflowTemplate.getTask(taskId));
    }

    /**
     * 查询指定待办任务所在节点的有效表单字段权限矩阵
     *
     * @param taskId 任务 ID
     * @return 字段权限映射
     */
    @GetMapping("/{taskId}/field-permissions")
    public Result<Map<String, FieldPermission>> getTaskFieldPermissions(@PathVariable Long taskId) {
        return Result.success(workflowTemplate.getTaskFieldPermissions(taskId));
    }

    /**
     * 查询指定待办任务所在节点视角下裁剪 HIDDEN 后的可见表单数据
     *
     * @param taskId 任务 ID
     * @return 可见表单数据映射
     */
    @GetMapping("/{taskId}/visible-form-data")
    public Result<Map<String, Object>> getTaskVisibleFormData(@PathVariable Long taskId) {
        return Result.success(workflowTemplate.getTaskVisibleFormData(taskId));
    }

    /**
     * 计算指定待办任务当前合法可退回的前置节点列表
     *
     * @param taskId 任务 ID
     * @return 合法可退回前置节点列表
     */
    @GetMapping("/{taskId}/returnable-nodes")
    public Result<List<ReturnableNodeVO>> getReturnableNodes(@PathVariable Long taskId) {
        return Result.success(workflowTemplate.getReturnableNodes(taskId));
    }

    /**
     * 审批通过待办任务（自动驱动单人、或签与会签阈值短路推进）
     *
     * @param taskId  任务 ID
     * @param request 审批提交请求
     * @return 更新后的实例视图
     */
    @PostMapping("/{taskId}/approve")
    public Result<ProcessInstanceVO> approveTask(@PathVariable Long taskId,
                                                 @Valid @RequestBody(required = false) ApproveTaskHttpRequest request) {
        ApproveTaskHttpRequest safeReq = request != null ? request : new ApproveTaskHttpRequest();
        ApproveTaskRequest cmd = ApproveTaskRequest.builder()
                .taskId(taskId)
                .comment(safeReq.getComment())
                .formData(safeReq.getFormData())
                .ccUserIds(safeReq.getCcUserIds())
                .build();
        return Result.success(workflowTemplate.approveTask(cmd));
    }

    /**
     * 驳回待办任务
     *
     * @param taskId  任务 ID
     * @param request 驳回请求
     * @return 更新后的实例视图
     */
    @PostMapping("/{taskId}/reject")
    public Result<ProcessInstanceVO> rejectTask(@PathVariable Long taskId,
                                                @Valid @RequestBody(required = false) CommentActionHttpRequest request) {
        CommentActionHttpRequest safeReq = request != null ? request : new CommentActionHttpRequest();
        RejectTaskRequest cmd = RejectTaskRequest.builder()
                .taskId(taskId)
                .comment(safeReq.getComment())
                .ccUserIds(safeReq.getCcUserIds())
                .build();
        return Result.success(workflowTemplate.rejectTask(cmd));
    }

    /**
     * 退回待办任务至合法前置节点或 START（含并发兄弟分支安全注销）
     *
     * @param taskId  任务 ID
     * @param request 退回请求
     * @return 更新后的实例视图
     */
    @PostMapping("/{taskId}/return")
    public Result<ProcessInstanceVO> returnTask(@PathVariable Long taskId,
                                                @Valid @RequestBody ReturnTaskHttpRequest request) {
        ReturnTaskRequest cmd = ReturnTaskRequest.builder()
                .taskId(taskId)
                .targetNodeId(request.getTargetNodeId())
                .comment(request.getComment())
                .ccUserIds(request.getCcUserIds())
                .build();
        return Result.success(workflowTemplate.returnTask(cmd));
    }

    /**
     * 就地转办待办任务给其他同事
     *
     * @param taskId  任务 ID
     * @param request 转办请求
     * @return 更新后的任务视图
     */
    @PostMapping("/{taskId}/transfer")
    public Result<WorkflowTaskVO> transferTask(@PathVariable Long taskId,
                                               @Valid @RequestBody AssignUserHttpRequest request) {
        TransferTaskRequest cmd = TransferTaskRequest.builder()
                .taskId(taskId)
                .targetUserId(request.getTargetUserId())
                .comment(request.getComment())
                .ccUserIds(request.getCcUserIds())
                .build();
        return Result.success(workflowTemplate.transferTask(cmd));
    }

    /**
     * 管理员特权改派待办任务
     *
     * @param taskId  任务 ID
     * @param request 改派请求
     * @return 更新后的任务视图
     */
    @PostMapping("/{taskId}/reassign")
    public Result<WorkflowTaskVO> reassignTask(@PathVariable Long taskId,
                                               @Valid @RequestBody AssignUserHttpRequest request) {
        ReassignTaskRequest cmd = ReassignTaskRequest.builder()
                .taskId(taskId)
                .targetUserId(request.getTargetUserId())
                .comment(request.getComment())
                .build();
        return Result.success(workflowTemplate.reassignTask(cmd));
    }

    /**
     * 分页查询待办任务（默认过滤当前请求头 X-User-Id 对应受派人）
     *
     * @param current    当前页码
     * @param size       每页条数
     * @param instanceId 过滤流程实例 ID
     * @param assigneeId 显式指定受派人（为空取当前用户）
     * @param nodeId     过滤节点编码
     * @return 待办分页结果
     */
    @GetMapping("/todo")
    public Result<PageResult<WorkflowTaskVO>> pageTodoTasks(@RequestParam(defaultValue = "1") long current,
                                                            @RequestParam(defaultValue = "10") long size,
                                                            @RequestParam(required = false) Long instanceId,
                                                            @RequestParam(required = false) String assigneeId,
                                                            @RequestParam(required = false) String nodeId) {
        WorkflowTaskQuery query = new WorkflowTaskQuery();
        query.setCurrent(current);
        query.setSize(size);
        query.setInstanceId(instanceId);
        query.setAssigneeId(assigneeId);
        query.setNodeId(nodeId);
        query.setStatus(WorkflowTaskStatus.PENDING);
        return Result.success(workflowTemplate.pageTodoTasks(query));
    }

    /**
     * 分页查询已办任务（默认过滤当前请求头 X-User-Id 对应审批人）
     *
     * @param current    当前页码
     * @param size       每页条数
     * @param instanceId 过滤流程实例 ID
     * @param assigneeId 显式指定受派人（为空取当前用户）
     * @param nodeId     过滤节点编码
     * @return 已办分页结果
     */
    @GetMapping("/done")
    public Result<PageResult<WorkflowTaskVO>> pageDoneTasks(@RequestParam(defaultValue = "1") long current,
                                                            @RequestParam(defaultValue = "10") long size,
                                                            @RequestParam(required = false) Long instanceId,
                                                            @RequestParam(required = false) String assigneeId,
                                                            @RequestParam(required = false) String nodeId) {
        WorkflowTaskQuery query = new WorkflowTaskQuery();
        query.setCurrent(current);
        query.setSize(size);
        query.setInstanceId(instanceId);
        query.setAssigneeId(assigneeId);
        query.setNodeId(nodeId);
        return Result.success(workflowTemplate.pageDoneTasks(query));
    }
}
