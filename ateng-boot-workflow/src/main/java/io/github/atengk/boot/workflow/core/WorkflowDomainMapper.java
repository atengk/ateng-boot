package io.github.atengk.boot.workflow.core;

import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.workflow.model.domain.CcRecord;
import io.github.atengk.boot.workflow.model.domain.ProcessDefinition;
import io.github.atengk.boot.workflow.model.domain.ProcessDefinitionVersion;
import io.github.atengk.boot.workflow.model.domain.ProcessInstance;
import io.github.atengk.boot.workflow.model.domain.TaskHistory;
import io.github.atengk.boot.workflow.model.domain.WorkflowTask;
import io.github.atengk.boot.workflow.model.vo.CcRecordVO;
import io.github.atengk.boot.workflow.model.vo.ProcessDefinitionVO;
import io.github.atengk.boot.workflow.model.vo.ProcessDefinitionVersionVO;
import io.github.atengk.boot.workflow.model.vo.ProcessInstanceVO;
import io.github.atengk.boot.workflow.model.vo.TaskHistoryVO;
import io.github.atengk.boot.workflow.model.vo.WorkflowTaskVO;

import java.util.Collections;
import java.util.LinkedHashMap;

/**
 * 内部领域实体至外部只读 VO 转换映射器（严守 Zero-Entity-Leakage）
 *
 * @author Ateng
 * @since 2026-12-14
 */
public final class WorkflowDomainMapper {

    private WorkflowDomainMapper() {
    }

    public static ProcessDefinitionVO toDefinitionVO(ProcessDefinition def) {
        if (def == null) {
            return null;
        }
        return ProcessDefinitionVO.builder()
                .id(def.getId())
                .tenantId(def.getTenantId())
                .processKey(def.getProcessKey())
                .name(def.getName())
                .category(def.getCategory())
                .status(def.getStatus())
                .latestVersion(def.getLatestVersion())
                .publishedVersion(def.getPublishedVersion())
                .draftGraph(JsonUtil.deepClone(def.getDraftGraph()))
                .draftFormSchema(def.getDraftFormSchema() != null ? JsonUtil.deepClone(def.getDraftFormSchema()) : Collections.emptyMap())
                .draftFieldPermissions(def.getDraftFieldPermissions() != null ? JsonUtil.deepClone(def.getDraftFieldPermissions()) : Collections.emptyMap())
                .draftPolicy(JsonUtil.deepClone(def.getDraftPolicy()))
                .createTime(def.getCreateTime())
                .updateTime(def.getUpdateTime())
                .build();
    }

    public static ProcessDefinitionVersionVO toVersionVO(ProcessDefinitionVersion version) {
        if (version == null) {
            return null;
        }
        return ProcessDefinitionVersionVO.builder()
                .id(version.getId())
                .tenantId(version.getTenantId())
                .processDefId(version.getProcessDefId())
                .processKey(version.getProcessKey())
                .versionNo(version.getVersionNo())
                .name(version.getName())
                .category(version.getCategory())
                .graph(JsonUtil.deepClone(version.getGraph()))
                .formSchema(version.getFormSchema() != null ? JsonUtil.deepClone(version.getFormSchema()) : Collections.emptyMap())
                .fieldPermissions(version.getFieldPermissions() != null ? JsonUtil.deepClone(version.getFieldPermissions()) : Collections.emptyMap())
                .policy(JsonUtil.deepClone(version.getPolicy()))
                .createTime(version.getCreateTime())
                .build();
    }

    public static ProcessInstanceVO toInstanceVO(ProcessInstance instance) {
        if (instance == null) {
            return null;
        }
        return ProcessInstanceVO.builder()
                .id(instance.getId())
                .tenantId(instance.getTenantId())
                .processDefId(instance.getProcessDefId())
                .processKey(instance.getProcessKey())
                .versionNo(instance.getVersionNo())
                .businessKey(instance.getBusinessKey())
                .title(instance.getTitle())
                .starterId(instance.getStarterId())
                .status(instance.getStatus())
                .formData(instance.getFormData() != null ? new LinkedHashMap<>(JsonUtil.deepClone(instance.getFormData())) : Collections.emptyMap())
                .variables(instance.getVariables() != null ? new LinkedHashMap<>(JsonUtil.deepClone(instance.getVariables())) : Collections.emptyMap())
                .startTime(instance.getStartTime())
                .endTime(instance.getEndTime())
                .build();
    }

    public static WorkflowTaskVO toTaskVO(WorkflowTask task) {
        if (task == null) {
            return null;
        }
        return WorkflowTaskVO.builder()
                .id(task.getId())
                .tenantId(task.getTenantId())
                .instanceId(task.getInstanceId())
                .tokenId(task.getTokenId())
                .nodeId(task.getNodeId())
                .nodeName(task.getNodeName())
                .assigneeId(task.getAssigneeId())
                .signType(task.getSignType())
                .status(task.getStatus())
                .comment(task.getComment())
                .dueTime(task.getDueTime())
                .finishTime(task.getFinishTime())
                .createTime(task.getCreateTime())
                .build();
    }

    public static TaskHistoryVO toHistoryVO(TaskHistory history) {
        if (history == null) {
            return null;
        }
        return TaskHistoryVO.builder()
                .id(history.getId())
                .tenantId(history.getTenantId())
                .instanceId(history.getInstanceId())
                .taskId(history.getTaskId())
                .nodeId(history.getNodeId())
                .nodeName(history.getNodeName())
                .actionType(history.getActionType())
                .operatorId(history.getOperatorId())
                .targetUserId(history.getTargetUserId())
                .targetNodeId(history.getTargetNodeId())
                .comment(history.getComment())
                .operateTime(history.getOperateTime())
                .build();
    }

    public static CcRecordVO toCcRecordVO(CcRecord record) {
        if (record == null) {
            return null;
        }
        return CcRecordVO.builder()
                .id(record.getId())
                .tenantId(record.getTenantId())
                .instanceId(record.getInstanceId())
                .taskId(record.getTaskId())
                .nodeId(record.getNodeId())
                .nodeName(record.getNodeName())
                .receiverId(record.getReceiverId())
                .senderId(record.getSenderId())
                .comment(record.getComment())
                .readStatus(record.getReadStatus())
                .readTime(record.getReadTime())
                .createTime(record.getCreateTime())
                .build();
    }
}
