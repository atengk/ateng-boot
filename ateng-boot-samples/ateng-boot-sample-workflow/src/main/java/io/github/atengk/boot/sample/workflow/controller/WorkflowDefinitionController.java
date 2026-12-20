package io.github.atengk.boot.sample.workflow.controller;

import io.github.atengk.boot.core.model.PageResult;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.sample.workflow.dto.SaveDefinitionHttpRequest;
import io.github.atengk.boot.sample.workflow.dto.StripHiddenFieldsHttpRequest;
import io.github.atengk.boot.sample.workflow.dto.ValidateGraphHttpRequest;
import io.github.atengk.boot.sample.workflow.service.ExpenseWorkflowScenarioService;
import io.github.atengk.boot.sample.workflow.vo.ExpenseFlowBootstrapVO;
import io.github.atengk.boot.workflow.enums.FieldPermission;
import io.github.atengk.boot.workflow.enums.ProcessDefinitionStatus;
import io.github.atengk.boot.workflow.model.graph.GraphValidationResult;
import io.github.atengk.boot.workflow.model.request.ProcessDefinitionQuery;
import io.github.atengk.boot.workflow.model.request.SaveProcessDefinitionRequest;
import io.github.atengk.boot.workflow.model.vo.ProcessDefinitionVO;
import io.github.atengk.boot.workflow.model.vo.ProcessDefinitionVersionVO;
import io.github.atengk.boot.workflow.template.WorkflowTemplate;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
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
 * 流程定义、拓扑干跑预检与版本生命周期管理控制器
 *
 * @author Ateng
 * @since 2026-12-14
 */
@RestController
@RequestMapping("/sample/workflow/definitions")
@RequiredArgsConstructor
public class WorkflowDefinitionController {

    private final WorkflowTemplate workflowTemplate;
    private final ExpenseWorkflowScenarioService scenarioService;

    /**
     * 一键初始化并发布预设费用报销审批流模板
     *
     * @return 主模板与最新版本快照
     */
    @PostMapping("/bootstrap-expense")
    public Result<ExpenseFlowBootstrapVO> bootstrapExpense() {
        return Result.success(scenarioService.bootstrapExpenseDefinition());
    }

    /**
     * 只读无副作用干跑校验流程图拓扑与分支完整性
     *
     * @param request 流程图校验请求
     * @return 结构化预检结果
     */
    @PostMapping("/validate")
    public Result<GraphValidationResult> validateDefinition(@Valid @RequestBody ValidateGraphHttpRequest request) {
        return Result.success(workflowTemplate.validateDefinition(request.getGraph()));
    }

    /**
     * 保存或更新流程定义草稿
     *
     * @param request 草稿保存请求
     * @return 流程主模板视图
     */
    @PostMapping("/draft")
    public Result<ProcessDefinitionVO> saveDraft(@Valid @RequestBody SaveDefinitionHttpRequest request) {
        SaveProcessDefinitionRequest cmd = SaveProcessDefinitionRequest.builder()
                .processKey(request.getProcessKey())
                .name(request.getName())
                .category(request.getCategory())
                .graph(request.getGraph())
                .formSchema(request.getFormSchema())
                .fieldPermissions(request.getFieldPermissions())
                .policy(request.getPolicy())
                .build();
        return Result.success(workflowTemplate.saveDraft(cmd));
    }

    /**
     * 校验草稿并发布为不可变版本快照
     *
     * @param processKey 流程唯一编码
     * @return 发布后的不可变版本视图
     */
    @PostMapping("/{processKey}/publish")
    public Result<ProcessDefinitionVersionVO> publishDefinition(@PathVariable String processKey) {
        return Result.success(workflowTemplate.publishDefinition(processKey));
    }

    /**
     * 挂起已发布的流程定义
     *
     * @param processKey 流程唯一编码
     * @return 更新后的主模板视图
     */
    @PostMapping("/{processKey}/suspend")
    public Result<ProcessDefinitionVO> suspendDefinition(@PathVariable String processKey) {
        return Result.success(workflowTemplate.suspendDefinition(processKey));
    }

    /**
     * 恢复已挂起的流程定义
     *
     * @param processKey 流程唯一编码
     * @return 更新后的主模板视图
     */
    @PostMapping("/{processKey}/resume")
    public Result<ProcessDefinitionVO> resumeDefinition(@PathVariable String processKey) {
        return Result.success(workflowTemplate.resumeDefinition(processKey));
    }

    /**
     * 删除无在途实例的流程定义主模板
     *
     * @param processKey 流程唯一编码
     * @return 成功响应
     */
    @DeleteMapping("/{processKey}")
    public Result<Void> deleteDefinition(@PathVariable String processKey) {
        workflowTemplate.deleteDefinition(processKey);
        return Result.success(null);
    }

    /**
     * 按主键查询流程定义主模板
     *
     * @param id 主模板 ID
     * @return 流程定义视图
     */
    @GetMapping("/by-id/{id}")
    public Result<ProcessDefinitionVO> getDefinitionById(@PathVariable Long id) {
        return Result.success(workflowTemplate.getDefinition(id));
    }

    /**
     * 按编码查询流程定义主模板
     *
     * @param processKey 流程唯一编码
     * @return 流程定义视图
     */
    @GetMapping("/{processKey}")
    public Result<ProcessDefinitionVO> getDefinitionByKey(@PathVariable String processKey) {
        return Result.success(workflowTemplate.getDefinitionByKey(processKey));
    }

    /**
     * 列出指定流程的全部历史不可变版本快照
     *
     * @param processKey 流程唯一编码
     * @return 版本快照列表
     */
    @GetMapping("/{processKey}/versions")
    public Result<List<ProcessDefinitionVersionVO>> listVersions(@PathVariable String processKey) {
        return Result.success(workflowTemplate.listDefinitionVersions(processKey));
    }

    /**
     * 查询指定版本的不可变快照详情
     *
     * @param processKey 流程唯一编码
     * @param versionNo  版本号
     * @return 版本快照视图
     */
    @GetMapping("/{processKey}/versions/{versionNo}")
    public Result<ProcessDefinitionVersionVO> getVersion(@PathVariable String processKey,
                                                         @PathVariable Integer versionNo) {
        return Result.success(workflowTemplate.getDefinitionVersion(processKey, versionNo));
    }

    /**
     * 查询指定版本与节点的有效字段权限矩阵
     *
     * @param processKey 流程唯一编码
     * @param versionNo  版本号
     * @param nodeId     节点标识
     * @return 字段权限映射
     */
    @GetMapping("/{processKey}/versions/{versionNo}/nodes/{nodeId}/field-permissions")
    public Result<Map<String, FieldPermission>> getFieldPermissions(@PathVariable String processKey,
                                                                    @PathVariable Integer versionNo,
                                                                    @PathVariable String nodeId) {
        return Result.success(workflowTemplate.getFieldPermissions(processKey, versionNo, nodeId));
    }

    /**
     * 按指定版本与节点权限矩阵非破坏性裁剪请求表单中的 HIDDEN 字段
     *
     * @param processKey 流程唯一编码
     * @param versionNo  版本号
     * @param nodeId     节点标识
     * @param request    待裁剪表单载荷
     * @return 剥离隐藏字段后的可变表单视图
     */
    @PostMapping("/{processKey}/versions/{versionNo}/nodes/{nodeId}/strip-hidden-fields")
    public Result<Map<String, Object>> stripHiddenFields(@PathVariable String processKey,
                                                         @PathVariable Integer versionNo,
                                                         @PathVariable String nodeId,
                                                         @Valid @RequestBody(required = false) StripHiddenFieldsHttpRequest request) {
        Map<String, Object> formData = request != null ? request.getFormData() : null;
        return Result.success(workflowTemplate.stripHiddenFields(processKey, versionNo, nodeId, formData));
    }

    /**
     * 分页查询流程定义主模板
     *
     * @param current     当前页码
     * @param size        每页条数
     * @param processKey  精确流程编码
     * @param nameKeyword 名称关键字
     * @param category    分类
     * @param status      状态枚举
     * @return 标准分页结果
     */
    @GetMapping("/page")
    public Result<PageResult<ProcessDefinitionVO>> pageDefinitions(@RequestParam(defaultValue = "1") long current,
                                                                   @RequestParam(defaultValue = "10") long size,
                                                                   @RequestParam(required = false) String processKey,
                                                                   @RequestParam(required = false) String nameKeyword,
                                                                   @RequestParam(required = false) String category,
                                                                   @RequestParam(required = false) ProcessDefinitionStatus status) {
        ProcessDefinitionQuery query = new ProcessDefinitionQuery();
        query.setCurrent(current);
        query.setSize(size);
        query.setProcessKey(processKey);
        query.setNameKeyword(nameKeyword);
        query.setCategory(category);
        query.setStatus(status);
        return Result.success(workflowTemplate.pageDefinitions(query));
    }
}
