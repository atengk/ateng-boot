package io.github.atengk.boot.workflow.exception;

import io.github.atengk.boot.core.code.IResultCode;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 工作流基础设施领域专属业务状态码枚举（65001 ~ 65999）
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
@AllArgsConstructor
public enum WorkflowResultCode implements IResultCode {

    /**
     * 工作流请求参数非法
     */
    INVALID_PARAMETER(65001, "工作流请求参数非法"),

    /**
     * 工作流参数配置非法
     */
    CONFIG_INVALID(65002, "工作流参数配置非法"),

    /**
     * 工作流持久化存储不可用
     */
    STORAGE_UNAVAILABLE(65003, "工作流持久化存储不可用"),

    /**
     * 工作流租户标识缺失
     */
    TENANT_REQUIRED(65004, "工作流租户标识缺失"),

    /**
     * 工作流操作人标识缺失
     */
    OPERATOR_REQUIRED(65005, "工作流操作人标识缺失"),

    /**
     * 流程定义主模板不存在
     */
    PROCESS_DEF_NOT_FOUND(65006, "流程定义主模板不存在"),

    /**
     * 流程定义编码已存在
     */
    PROCESS_DEF_ALREADY_EXISTS(65007, "流程定义编码已存在"),

    /**
     * 当前流程定义状态不允许执行该操作
     */
    PROCESS_DEF_STATE_INVALID(65008, "当前流程定义状态不允许执行该操作"),

    /**
     * 流程定义存在在途实例，禁止删除
     */
    PROCESS_DEF_HAS_ACTIVE_INSTANCES(65009, "流程定义存在在途实例，禁止删除"),

    /**
     * 流程定义版本快照不存在
     */
    PROCESS_DEF_VERSION_NOT_FOUND(65010, "流程定义版本快照不存在"),

    /**
     * 流程图拓扑结构校验未通过
     */
    PROCESS_GRAPH_INVALID(65011, "流程图拓扑结构校验未通过"),

    /**
     * 流程实例不存在
     */
    INSTANCE_NOT_FOUND(65012, "流程实例不存在"),

    /**
     * 当前流程实例状态不允许执行该操作
     */
    INSTANCE_STATE_INVALID(65013, "当前流程实例状态不允许执行该操作"),

    /**
     * 同一业务单据存在在途流程实例，禁止重复发起
     */
    DUPLICATE_ACTIVE_BUSINESS_KEY(65014, "同一业务单据存在在途流程实例，禁止重复发起"),

    /**
     * 待办任务不存在
     */
    TASK_NOT_FOUND(65015, "待办任务不存在"),

    /**
     * 当前任务状态不允许执行该操作
     */
    TASK_STATE_INVALID(65016, "当前任务状态不允许执行该操作"),

    /**
     * 当前操作人无权处理该任务
     */
    TASK_OPERATOR_MISMATCH(65017, "当前操作人无权处理该任务"),

    /**
     * 节点审批人解析结果为空
     */
    ASSIGNEE_EMPTY(65018, "节点审批人解析结果为空"),

    /**
     * 节点审批人解析失败
     */
    ASSIGNEE_RESOLVE_FAILED(65019, "节点审批人解析失败"),

    /**
     * 分支条件求值失败
     */
    CONDITION_EVALUATION_FAILED(65020, "分支条件求值失败"),

    /**
     * 受控只读 SpEL 条件求值未启用
     */
    SPEL_DISABLED(65021, "受控只读 SpEL 条件求值未启用"),

    /**
     * 表单字段权限校验违规（越权写入只读或隐藏字段）
     */
    FIELD_PERMISSION_VIOLATION(65022, "表单字段权限校验违规"),

    /**
     * 表单必填字段缺失
     */
    FIELD_REQUIRED_MISSING(65023, "表单必填字段缺失"),

    /**
     * 抄送记录不存在
     */
    CC_RECORD_NOT_FOUND(65024, "抄送记录不存在"),

    /**
     * 当前操作人无权操作该抄送记录
     */
    CC_OPERATOR_MISMATCH(65025, "当前操作人无权操作该抄送记录"),

    /**
     * 获取流程实例并发锁超时或失败
     */
    LOCK_ACQUIRE_FAILED(65026, "获取流程实例并发锁超时或失败"),

    /**
     * 流程并发状态发生冲突，请刷新后重试
     */
    CONCURRENT_MODIFICATION(65027, "流程并发状态发生冲突，请刷新后重试"),

    /**
     * 退回目标节点不合法
     */
    RETURN_TARGET_INVALID(65028, "退回目标节点不合法"),

    /**
     * 当前操作不允许转办
     */
    TRANSFER_NOT_ALLOWED(65029, "当前操作不允许转办"),

    /**
     * 当前流程不允许撤回
     */
    WITHDRAW_NOT_ALLOWED(65030, "当前流程不允许撤回"),

    /**
     * 自动节点处理器未注册
     */
    SERVICE_TASK_NOT_FOUND(65031, "自动节点处理器未注册"),

    /**
     * 自动节点处理器执行失败
     */
    SERVICE_TASK_FAILED(65032, "自动节点处理器执行失败"),

    /**
     * 流程自动流转步数超过最大安全上限
     */
    MAX_AUTO_STEPS_EXCEEDED(65033, "流程自动流转步数超过最大安全上限"),

    /**
     * 工作流数据持久化失败
     */
    PERSISTENCE_FAILED(65034, "工作流数据持久化失败"),

    /**
     * 当前阶段或配置不支持该特性
     */
    FEATURE_NOT_SUPPORTED(65035, "当前阶段或配置不支持该特性");

    private final Integer code;
    private final String msg;
}
