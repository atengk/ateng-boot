package io.github.atengk.boot.workflow.core;

import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.workflow.enums.FieldPermission;
import io.github.atengk.boot.workflow.enums.FieldPermissionMode;
import io.github.atengk.boot.workflow.exception.WorkflowException;
import io.github.atengk.boot.workflow.exception.WorkflowResultCode;
import io.github.atengk.boot.workflow.model.domain.ProcessDefinitionVersion;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 节点表单字段权限矩阵查询与服务端写入防越权守卫
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class FieldPermissionGuard {

    /**
     * 提取指定版本下特定节点的不可变字段权限矩阵
     *
     * @param version 流程定义版本快照
     * @param nodeId  节点标识
     * @return 字段名到权限枚举的只读映射（无配置返回空 Map）
     */
    public Map<String, FieldPermission> getEffectivePermissions(ProcessDefinitionVersion version, String nodeId) {
        if (version == null || !StringUtils.hasText(nodeId) || CollectionUtils.isEmpty(version.getFieldPermissions())) {
            return Collections.emptyMap();
        }
        Map<String, FieldPermission> nodePerms = version.getFieldPermissions().get(nodeId.trim());
        if (CollectionUtils.isEmpty(nodePerms)) {
            return Collections.emptyMap();
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(nodePerms));
    }

    /**
     * 校验表单增量写入权限、合并并返回全新副本，同时强制校验所有 REQUIRED 字段非空
     *
     * @param version          流程版本快照
     * @param nodeId           当前作用节点标识（发起/重提为 START，审批为 USER_TASK 节点）
     * @param existingFormData 已有表单数据
     * @param incomingDelta    本次提交的表单字段增量
     * @param defaultMode      全局默认越权处置模式
     * @return 校验合并后的全新表单 Map（永不为 null）
     */
    public Map<String, Object> applyAndValidate(ProcessDefinitionVersion version,
                                                String nodeId,
                                                Map<String, Object> existingFormData,
                                                Map<String, Object> incomingDelta,
                                                FieldPermissionMode defaultMode) {
        Map<String, Object> merged = existingFormData != null
                ? JsonUtil.deepClone(new LinkedHashMap<>(existingFormData))
                : new LinkedHashMap<>();

        Map<String, FieldPermission> nodePerms = getEffectivePermissions(version, nodeId);
        FieldPermissionMode effectiveMode = resolveMode(version, defaultMode);

        if (!CollectionUtils.isEmpty(incomingDelta)) {
            for (Map.Entry<String, Object> entry : incomingDelta.entrySet()) {
                String fieldName = entry.getKey();
                if (!StringUtils.hasText(fieldName)) {
                    continue;
                }
                FieldPermission perm = nodePerms.get(fieldName);
                if (perm != null && !perm.isWritable()) {
                    if (effectiveMode == FieldPermissionMode.REJECT) {
                        throw new WorkflowException(WorkflowResultCode.FIELD_PERMISSION_VIOLATION,
                                "节点 [" + nodeId + "] 禁止修改 [" + perm.getCode() + "] 字段: " + fieldName);
                    }
                    // IGNORE 模式下静默剥离未授权字段变更
                    continue;
                }
                merged.put(fieldName, JsonUtil.deepClone(entry.getValue()));
            }
        }

        for (Map.Entry<String, FieldPermission> permEntry : nodePerms.entrySet()) {
            if (permEntry.getValue() == FieldPermission.REQUIRED) {
                String requiredField = permEntry.getKey();
                if (isValueMissing(merged.get(requiredField))) {
                    throw new WorkflowException(WorkflowResultCode.FIELD_REQUIRED_MISSING,
                            "节点 [" + nodeId + "] 必填字段缺失: " + requiredField);
                }
            }
        }

        return merged;
    }

    private FieldPermissionMode resolveMode(ProcessDefinitionVersion version, FieldPermissionMode defaultMode) {
        if (version != null && version.getPolicy() != null && version.getPolicy().getFieldPermissionMode() != null) {
            return version.getPolicy().getFieldPermissionMode();
        }
        return defaultMode != null ? defaultMode : FieldPermissionMode.REJECT;
    }

    private boolean isValueMissing(Object value) {
        if (value == null) {
            return true;
        }
        if (value instanceof String str) {
            return !StringUtils.hasText(str);
        }
        if (value instanceof Collection<?> col) {
            return col.isEmpty();
        }
        if (value instanceof Map<?, ?> map) {
            return map.isEmpty();
        }
        return false;
    }
}
