package io.github.atengk.boot.sample.workflow.controller;

import io.github.atengk.boot.core.model.PageResult;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.sample.workflow.dto.BatchCcReadHttpRequest;
import io.github.atengk.boot.sample.workflow.dto.SendCcHttpRequest;
import io.github.atengk.boot.sample.workflow.service.ExpenseWorkflowScenarioService;
import io.github.atengk.boot.sample.workflow.vo.WorkflowMetricsSnapshotVO;
import io.github.atengk.boot.workflow.enums.CcReadStatus;
import io.github.atengk.boot.workflow.model.request.CcProcessRequest;
import io.github.atengk.boot.workflow.model.request.CcRecordQuery;
import io.github.atengk.boot.workflow.model.vo.CcRecordVO;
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

/**
 * 流程抄送收件箱、已读核销及低基数引擎度量观测控制器
 *
 * @author Ateng
 * @since 2026-12-14
 */
@RestController
@RequestMapping("/sample/workflow/cc")
@RequiredArgsConstructor
public class WorkflowCcController {

    private final WorkflowTemplate workflowTemplate;
    private final ExpenseWorkflowScenarioService scenarioService;

    /**
     * 对指定在途或已结流程实例执行人工抄送通知
     *
     * @param request 抄送请求
     * @return 成功响应
     */
    @PostMapping("/send")
    public Result<Void> sendCc(@Valid @RequestBody SendCcHttpRequest request) {
        workflowTemplate.ccProcess(CcProcessRequest.builder()
                .instanceId(request.getInstanceId())
                .taskId(request.getTaskId())
                .targetUserIds(request.getTargetUserIds())
                .comment(request.getComment())
                .build());
        return Result.success(null);
    }

    /**
     * 分页查询抄送收件箱（默认查询当前请求头 X-User-Id 对应接收人）
     *
     * @param current    当前页码
     * @param size       每页条数
     * @param instanceId 过滤流程实例 ID
     * @param receiverId 指定接收人（为空取当前用户）
     * @param readStatus 已读/未读状态
     * @return 抄送记录分页结果
     */
    @GetMapping("/page")
    public Result<PageResult<CcRecordVO>> pageCcRecords(@RequestParam(defaultValue = "1") long current,
                                                        @RequestParam(defaultValue = "10") long size,
                                                        @RequestParam(required = false) Long instanceId,
                                                        @RequestParam(required = false) String receiverId,
                                                        @RequestParam(required = false) CcReadStatus readStatus) {
        CcRecordQuery query = new CcRecordQuery();
        query.setCurrent(current);
        query.setSize(size);
        query.setInstanceId(instanceId);
        query.setReceiverId(receiverId);
        query.setReadStatus(readStatus);
        return Result.success(workflowTemplate.pageCcRecords(query));
    }

    /**
     * 统计当前请求用户未读抄送数量
     *
     * @return 未读抄送条数
     */
    @GetMapping("/unread-count")
    public Result<Long> countUnreadCc() {
        return Result.success(workflowTemplate.countUnreadCc());
    }

    /**
     * 标记单条抄送记录为已读
     *
     * @param ccId 抄送记录 ID
     * @return 成功响应
     */
    @PostMapping("/{ccId}/read")
    public Result<Void> markRead(@PathVariable Long ccId) {
        workflowTemplate.markCcRead(ccId);
        return Result.success(null);
    }

    /**
     * 批量标记抄送记录为已读
     *
     * @param request 批量已读请求
     * @return 实际更新为已读的记录数
     */
    @PostMapping("/read-batch")
    public Result<Integer> markReadBatch(@Valid @RequestBody BatchCcReadHttpRequest request) {
        return Result.success(workflowTemplate.markCcReadBatch(request.getCcIds()));
    }

    /**
     * 观测工作流引擎 Micrometer 低基数指标快照
     *
     * @return 指标统计快照视图
     */
    @GetMapping("/metrics")
    public Result<WorkflowMetricsSnapshotVO> getMetricsSnapshot() {
        return Result.success(scenarioService.buildMetricsSnapshot());
    }
}
