package io.github.atengk.boot.workflow.persistence.repository;

import io.github.atengk.boot.workflow.enums.CcReadStatus;
import io.github.atengk.boot.workflow.enums.ExecutionTokenStatus;
import io.github.atengk.boot.workflow.enums.ProcessDefinitionStatus;
import io.github.atengk.boot.workflow.enums.ProcessInstanceStatus;
import io.github.atengk.boot.workflow.enums.SignType;
import io.github.atengk.boot.workflow.enums.WorkflowActionType;
import io.github.atengk.boot.workflow.enums.WorkflowTaskStatus;
import io.github.atengk.boot.workflow.exception.WorkflowException;
import io.github.atengk.boot.workflow.exception.WorkflowResultCode;
import io.github.atengk.boot.workflow.model.domain.CcRecord;
import io.github.atengk.boot.workflow.model.domain.ExecutionToken;
import io.github.atengk.boot.workflow.model.domain.ProcessDefinition;
import io.github.atengk.boot.workflow.model.domain.ProcessDefinitionVersion;
import io.github.atengk.boot.workflow.model.domain.ProcessInstance;
import io.github.atengk.boot.workflow.model.domain.TaskHistory;
import io.github.atengk.boot.workflow.model.domain.WorkflowTask;
import io.github.atengk.boot.workflow.model.graph.ProcessPolicy;
import io.github.atengk.boot.workflow.persistence.entity.WfCcRecordEntity;
import io.github.atengk.boot.workflow.persistence.entity.WfExecutionTokenEntity;
import io.github.atengk.boot.workflow.persistence.entity.WfInstanceEntity;
import io.github.atengk.boot.workflow.persistence.entity.WfProcessDefEntity;
import io.github.atengk.boot.workflow.persistence.entity.WfProcessDefVersionEntity;
import io.github.atengk.boot.workflow.persistence.entity.WfTaskEntity;
import io.github.atengk.boot.workflow.persistence.entity.WfTaskHistoryEntity;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;

/**
 * 工作流领域聚合与 MyBatis-Plus 持久化实体双向转换及安全辅助工具
 *
 * @author Ateng
 * @since 2026-12-14
 */
public final class WorkflowPersistenceMapper {

    private WorkflowPersistenceMapper() {
    }

    /**
     * 规范化租户标识，确保显式绑定存储永不为 null
     *
     * @param tenantId 原始租户标识
     * @return 清洗后的非空租户标识（缺省返回空串 ""）
     */
    public static String safeTenant(String tenantId) {
        return StringUtils.hasText(tenantId) ? tenantId.trim() : "";
    }

    /**
     * 统一转译底层持久层异常为保留完整 cause 链的工作流业务异常
     *
     * @param message 错误上下文描述
     * @param cause   原始持久层异常
     * @return 包装后的受控异常
     */
    public static WorkflowException persistenceError(String message, Throwable cause) {
        if (cause instanceof WorkflowException wfEx) {
            return wfEx;
        }
        return new WorkflowException(WorkflowResultCode.PERSISTENCE_FAILED, message + ": " + cause.getMessage(), cause);
    }

    public static WfProcessDefEntity toEntity(ProcessDefinition source) {
        if (source == null) {
            return null;
        }
        WfProcessDefEntity target = new WfProcessDefEntity();
        target.setId(source.getId());
        target.setTenantId(safeTenant(source.getTenantId()));
        target.setProcessKey(source.getProcessKey());
        target.setName(source.getName());
        target.setCategory(source.getCategory());
        target.setStatus(source.getStatus() != null ? source.getStatus().getCode() : ProcessDefinitionStatus.DRAFT.getCode());
        target.setLatestVersion(source.getLatestVersion() != null ? source.getLatestVersion() : 0);
        target.setPublishedVersion(source.getPublishedVersion());
        target.setDraftGraph(source.getDraftGraph());
        target.setDraftFormSchema(source.getDraftFormSchema() != null ? source.getDraftFormSchema() : new LinkedHashMap<>());
        target.setDraftFieldPermissions(source.getDraftFieldPermissions() != null ? source.getDraftFieldPermissions() : new LinkedHashMap<>());
        target.setDraftPolicy(source.getDraftPolicy() != null ? source.getDraftPolicy() : new ProcessPolicy());
        target.setCreateBy(source.getCreateBy());
        target.setUpdateBy(source.getUpdateBy());
        target.setCreateTime(source.getCreateTime());
        target.setUpdateTime(source.getUpdateTime());
        target.setDeleted(source.getDeleted() != null ? source.getDeleted() : 0L);
        target.setVersion(source.getVersion() != null ? source.getVersion() : 0);
        return target;
    }

    public static ProcessDefinition toDomain(WfProcessDefEntity entity) {
        if (entity == null) {
            return null;
        }
        return ProcessDefinition.builder()
                .id(entity.getId())
                .tenantId(safeTenant(entity.getTenantId()))
                .processKey(entity.getProcessKey())
                .name(entity.getName())
                .category(entity.getCategory())
                .status(ProcessDefinitionStatus.fromCode(entity.getStatus()))
                .latestVersion(entity.getLatestVersion())
                .publishedVersion(entity.getPublishedVersion())
                .draftGraph(entity.getDraftGraph())
                .draftFormSchema(entity.getDraftFormSchema() != null ? new LinkedHashMap<>(entity.getDraftFormSchema()) : new LinkedHashMap<>())
                .draftFieldPermissions(entity.getDraftFieldPermissions() != null ? new LinkedHashMap<>(entity.getDraftFieldPermissions()) : new LinkedHashMap<>())
                .draftPolicy(entity.getDraftPolicy() != null ? entity.getDraftPolicy() : new ProcessPolicy())
                .createBy(entity.getCreateBy())
                .updateBy(entity.getUpdateBy())
                .createTime(entity.getCreateTime())
                .updateTime(entity.getUpdateTime())
                .deleted(entity.getDeleted() != null ? entity.getDeleted() : 0L)
                .version(entity.getVersion() != null ? entity.getVersion() : 0)
                .build();
    }

    public static WfProcessDefVersionEntity toEntity(ProcessDefinitionVersion source) {
        if (source == null) {
            return null;
        }
        WfProcessDefVersionEntity target = new WfProcessDefVersionEntity();
        target.setId(source.getId());
        target.setTenantId(safeTenant(source.getTenantId()));
        target.setProcessDefId(source.getProcessDefId());
        target.setProcessKey(source.getProcessKey());
        target.setVersionNo(source.getVersionNo());
        target.setName(source.getName());
        target.setCategory(source.getCategory());
        target.setGraph(source.getGraph());
        target.setFormSchema(source.getFormSchema() != null ? source.getFormSchema() : new LinkedHashMap<>());
        target.setFieldPermissions(source.getFieldPermissions() != null ? source.getFieldPermissions() : new LinkedHashMap<>());
        target.setPolicy(source.getPolicy() != null ? source.getPolicy() : new ProcessPolicy());
        target.setCreateBy(source.getCreateBy());
        target.setUpdateBy(source.getUpdateBy());
        target.setCreateTime(source.getCreateTime());
        target.setUpdateTime(source.getUpdateTime());
        return target;
    }

    public static ProcessDefinitionVersion toDomain(WfProcessDefVersionEntity entity) {
        if (entity == null) {
            return null;
        }
        return ProcessDefinitionVersion.builder()
                .id(entity.getId())
                .tenantId(safeTenant(entity.getTenantId()))
                .processDefId(entity.getProcessDefId())
                .processKey(entity.getProcessKey())
                .versionNo(entity.getVersionNo())
                .name(entity.getName())
                .category(entity.getCategory())
                .graph(entity.getGraph())
                .formSchema(entity.getFormSchema() != null ? new LinkedHashMap<>(entity.getFormSchema()) : new LinkedHashMap<>())
                .fieldPermissions(entity.getFieldPermissions() != null ? new LinkedHashMap<>(entity.getFieldPermissions()) : new LinkedHashMap<>())
                .policy(entity.getPolicy() != null ? entity.getPolicy() : new ProcessPolicy())
                .createBy(entity.getCreateBy())
                .updateBy(entity.getUpdateBy())
                .createTime(entity.getCreateTime())
                .updateTime(entity.getUpdateTime())
                .build();
    }

    public static WfInstanceEntity toEntity(ProcessInstance source) {
        if (source == null) {
            return null;
        }
        WfInstanceEntity target = new WfInstanceEntity();
        target.setId(source.getId());
        target.setTenantId(safeTenant(source.getTenantId()));
        target.setProcessDefId(source.getProcessDefId());
        target.setProcessKey(source.getProcessKey());
        target.setVersionNo(source.getVersionNo());
        target.setBusinessKey(source.getBusinessKey());
        target.setTitle(source.getTitle());
        target.setStarterId(source.getStarterId());
        target.setStatus(source.getStatus() != null ? source.getStatus().getCode() : ProcessInstanceStatus.RUNNING.getCode());
        target.setFormData(source.getFormData() != null ? source.getFormData() : new LinkedHashMap<>());
        target.setVariables(source.getVariables() != null ? source.getVariables() : new LinkedHashMap<>());
        target.setStarterSelectedAssignees(source.getStarterSelectedAssignees() != null
                ? source.getStarterSelectedAssignees()
                : new LinkedHashMap<>());
        target.setStartTime(source.getStartTime());
        target.setEndTime(source.getEndTime());
        target.setCreateBy(source.getCreateBy());
        target.setUpdateBy(source.getUpdateBy());
        target.setCreateTime(source.getCreateTime());
        target.setUpdateTime(source.getUpdateTime());
        target.setDeleted(source.getDeleted() != null ? source.getDeleted() : 0L);
        target.setVersion(source.getVersion() != null ? source.getVersion() : 0);
        return target;
    }

    public static ProcessInstance toDomain(WfInstanceEntity entity) {
        if (entity == null) {
            return null;
        }
        return ProcessInstance.builder()
                .id(entity.getId())
                .tenantId(safeTenant(entity.getTenantId()))
                .processDefId(entity.getProcessDefId())
                .processKey(entity.getProcessKey())
                .versionNo(entity.getVersionNo())
                .businessKey(entity.getBusinessKey())
                .title(entity.getTitle())
                .starterId(entity.getStarterId())
                .status(ProcessInstanceStatus.fromCode(entity.getStatus()))
                .formData(entity.getFormData() != null ? new LinkedHashMap<>(entity.getFormData()) : new LinkedHashMap<>())
                .variables(entity.getVariables() != null ? new LinkedHashMap<>(entity.getVariables()) : new LinkedHashMap<>())
                .starterSelectedAssignees(entity.getStarterSelectedAssignees() != null
                        ? new LinkedHashMap<>(entity.getStarterSelectedAssignees())
                        : new LinkedHashMap<>())
                .startTime(entity.getStartTime())
                .endTime(entity.getEndTime())
                .createBy(entity.getCreateBy())
                .updateBy(entity.getUpdateBy())
                .createTime(entity.getCreateTime())
                .updateTime(entity.getUpdateTime())
                .deleted(entity.getDeleted() != null ? entity.getDeleted() : 0L)
                .version(entity.getVersion() != null ? entity.getVersion() : 0)
                .build();
    }

    public static WfExecutionTokenEntity toEntity(ExecutionToken source) {
        if (source == null) {
            return null;
        }
        WfExecutionTokenEntity target = new WfExecutionTokenEntity();
        target.setId(source.getId());
        target.setTenantId(safeTenant(source.getTenantId()));
        target.setInstanceId(source.getInstanceId());
        target.setParentTokenId(source.getParentTokenId());
        target.setForkNodeId(source.getForkNodeId());
        target.setJoinNodeId(source.getJoinNodeId());
        target.setCurrentNodeId(source.getCurrentNodeId());
        target.setStatus(source.getStatus() != null ? source.getStatus().getCode() : ExecutionTokenStatus.ACTIVE.getCode());
        target.setCreateBy(source.getCreateBy());
        target.setUpdateBy(source.getUpdateBy());
        target.setCreateTime(source.getCreateTime());
        target.setUpdateTime(source.getUpdateTime());
        target.setDeleted(source.getDeleted() != null ? source.getDeleted() : 0L);
        target.setVersion(source.getVersion() != null ? source.getVersion() : 0);
        return target;
    }

    public static ExecutionToken toDomain(WfExecutionTokenEntity entity) {
        if (entity == null) {
            return null;
        }
        return ExecutionToken.builder()
                .id(entity.getId())
                .tenantId(safeTenant(entity.getTenantId()))
                .instanceId(entity.getInstanceId())
                .parentTokenId(entity.getParentTokenId())
                .forkNodeId(entity.getForkNodeId())
                .joinNodeId(entity.getJoinNodeId())
                .currentNodeId(entity.getCurrentNodeId())
                .status(ExecutionTokenStatus.fromCode(entity.getStatus()))
                .createBy(entity.getCreateBy())
                .updateBy(entity.getUpdateBy())
                .createTime(entity.getCreateTime())
                .updateTime(entity.getUpdateTime())
                .deleted(entity.getDeleted() != null ? entity.getDeleted() : 0L)
                .version(entity.getVersion() != null ? entity.getVersion() : 0)
                .build();
    }

    public static WfTaskEntity toEntity(WorkflowTask source) {
        if (source == null) {
            return null;
        }
        WfTaskEntity target = new WfTaskEntity();
        target.setId(source.getId());
        target.setTenantId(safeTenant(source.getTenantId()));
        target.setInstanceId(source.getInstanceId());
        target.setTokenId(source.getTokenId());
        target.setNodeId(source.getNodeId());
        target.setNodeName(source.getNodeName());
        target.setAssigneeId(source.getAssigneeId());
        target.setSignType(source.getSignType() != null ? source.getSignType().getCode() : SignType.SINGLE.getCode());
        target.setStatus(source.getStatus() != null ? source.getStatus().getCode() : WorkflowTaskStatus.PENDING.getCode());
        target.setComment(source.getComment());
        target.setDueTime(source.getDueTime());
        target.setFinishTime(source.getFinishTime());
        target.setCreateBy(source.getCreateBy());
        target.setUpdateBy(source.getUpdateBy());
        target.setCreateTime(source.getCreateTime());
        target.setUpdateTime(source.getUpdateTime());
        target.setDeleted(source.getDeleted() != null ? source.getDeleted() : 0L);
        target.setVersion(source.getVersion() != null ? source.getVersion() : 0);
        return target;
    }

    public static WorkflowTask toDomain(WfTaskEntity entity) {
        if (entity == null) {
            return null;
        }
        return WorkflowTask.builder()
                .id(entity.getId())
                .tenantId(safeTenant(entity.getTenantId()))
                .instanceId(entity.getInstanceId())
                .tokenId(entity.getTokenId())
                .nodeId(entity.getNodeId())
                .nodeName(entity.getNodeName())
                .assigneeId(entity.getAssigneeId())
                .signType(SignType.fromCode(entity.getSignType()))
                .status(WorkflowTaskStatus.fromCode(entity.getStatus()))
                .comment(entity.getComment())
                .dueTime(entity.getDueTime())
                .finishTime(entity.getFinishTime())
                .createBy(entity.getCreateBy())
                .updateBy(entity.getUpdateBy())
                .createTime(entity.getCreateTime())
                .updateTime(entity.getUpdateTime())
                .deleted(entity.getDeleted() != null ? entity.getDeleted() : 0L)
                .version(entity.getVersion() != null ? entity.getVersion() : 0)
                .build();
    }

    public static WfTaskHistoryEntity toEntity(TaskHistory source) {
        if (source == null) {
            return null;
        }
        WfTaskHistoryEntity target = new WfTaskHistoryEntity();
        target.setId(source.getId());
        target.setTenantId(safeTenant(source.getTenantId()));
        target.setInstanceId(source.getInstanceId());
        target.setTaskId(source.getTaskId());
        target.setNodeId(source.getNodeId());
        target.setNodeName(source.getNodeName());
        target.setActionType(source.getActionType() != null ? source.getActionType().getCode() : WorkflowActionType.START.getCode());
        target.setOperatorId(source.getOperatorId());
        target.setTargetUserId(source.getTargetUserId());
        target.setTargetNodeId(source.getTargetNodeId());
        target.setComment(source.getComment());
        target.setOperateTime(source.getOperateTime());
        target.setCreateBy(source.getCreateBy());
        target.setUpdateBy(source.getUpdateBy());
        target.setCreateTime(source.getCreateTime());
        target.setUpdateTime(source.getUpdateTime());
        return target;
    }

    public static TaskHistory toDomain(WfTaskHistoryEntity entity) {
        if (entity == null) {
            return null;
        }
        return TaskHistory.builder()
                .id(entity.getId())
                .tenantId(safeTenant(entity.getTenantId()))
                .instanceId(entity.getInstanceId())
                .taskId(entity.getTaskId())
                .nodeId(entity.getNodeId())
                .nodeName(entity.getNodeName())
                .actionType(WorkflowActionType.fromCode(entity.getActionType()))
                .operatorId(entity.getOperatorId())
                .targetUserId(entity.getTargetUserId())
                .targetNodeId(entity.getTargetNodeId())
                .comment(entity.getComment())
                .operateTime(entity.getOperateTime())
                .createBy(entity.getCreateBy())
                .updateBy(entity.getUpdateBy())
                .createTime(entity.getCreateTime())
                .updateTime(entity.getUpdateTime())
                .build();
    }

    public static WfCcRecordEntity toEntity(CcRecord source) {
        if (source == null) {
            return null;
        }
        WfCcRecordEntity target = new WfCcRecordEntity();
        target.setId(source.getId());
        target.setTenantId(safeTenant(source.getTenantId()));
        target.setInstanceId(source.getInstanceId());
        target.setTaskId(source.getTaskId());
        target.setNodeId(source.getNodeId());
        target.setNodeName(source.getNodeName());
        target.setReceiverId(source.getReceiverId());
        target.setSenderId(source.getSenderId());
        target.setComment(source.getComment());
        target.setReadStatus(source.getReadStatus() != null ? source.getReadStatus().getCode() : CcReadStatus.UNREAD.getCode());
        target.setReadTime(source.getReadTime());
        target.setCreateBy(source.getCreateBy());
        target.setUpdateBy(source.getUpdateBy());
        target.setCreateTime(source.getCreateTime());
        target.setUpdateTime(source.getUpdateTime());
        return target;
    }

    public static CcRecord toDomain(WfCcRecordEntity entity) {
        if (entity == null) {
            return null;
        }
        return CcRecord.builder()
                .id(entity.getId())
                .tenantId(safeTenant(entity.getTenantId()))
                .instanceId(entity.getInstanceId())
                .taskId(entity.getTaskId())
                .nodeId(entity.getNodeId())
                .nodeName(entity.getNodeName())
                .receiverId(entity.getReceiverId())
                .senderId(entity.getSenderId())
                .comment(entity.getComment())
                .readStatus(CcReadStatus.fromCode(entity.getReadStatus()))
                .readTime(entity.getReadTime())
                .createBy(entity.getCreateBy())
                .updateBy(entity.getUpdateBy())
                .createTime(entity.getCreateTime())
                .updateTime(entity.getUpdateTime())
                .build();
    }
}
