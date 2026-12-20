package io.github.atengk.boot.workflow.core;

import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.workflow.enums.FieldPermission;
import io.github.atengk.boot.workflow.enums.FieldPermissionMode;
import io.github.atengk.boot.workflow.exception.WorkflowException;
import io.github.atengk.boot.workflow.exception.WorkflowResultCode;
import io.github.atengk.boot.workflow.model.domain.ProcessDefinitionVersion;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 节点表单字段权限矩阵查询、读取裁剪与服务端写入防越权守卫
 * <p>
 * 支持顶层字段及两级点分路径（{@code <parentKey>.<childKey>}，覆盖 {@code List<Map>} 明细集合子列与单层嵌套 {@code Map} 子对象）。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class FieldPermissionGuard {

    private static final int MAX_VALUE_COMPARE_DEPTH = 32;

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
     * 按指定版本与节点权限矩阵非破坏性裁剪表单中的 {@link FieldPermission#HIDDEN} 字段
     *
     * @param version  流程定义版本快照
     * @param nodeId   节点标识
     * @param formData 原始表单数据
     * @return 剥离隐藏字段后的全新可变表单副本（永不为 null，不修改入参）
     */
    public Map<String, Object> stripHiddenFields(ProcessDefinitionVersion version,
                                                   String nodeId,
                                                   Map<String, Object> formData) {
        return stripHiddenFields(getEffectivePermissions(version, nodeId), formData);
    }

    /**
     * 按节点字段权限映射非破坏性裁剪表单中的 {@link FieldPermission#HIDDEN} 字段
     *
     * @param nodePermissions 节点有效字段权限矩阵
     * @param formData        原始表单数据
     * @return 剥离隐藏字段后的全新可变表单副本（永不为 null，不修改入参）
     */
    public Map<String, Object> stripHiddenFields(Map<String, FieldPermission> nodePermissions,
                                                   Map<String, Object> formData) {
        if (CollectionUtils.isEmpty(formData)) {
            return new LinkedHashMap<>();
        }
        Map<String, Object> result = JsonUtil.deepClone(new LinkedHashMap<>(formData));
        if (CollectionUtils.isEmpty(nodePermissions)) {
            return result;
        }

        // 1. 先执行顶层（含顶层字面量含点键及整表/整子对象）HIDDEN 键剥离
        Map<String, Set<String>> hiddenChildrenByParent = new LinkedHashMap<>();
        for (Map.Entry<String, FieldPermission> entry : nodePermissions.entrySet()) {
            if (entry.getValue() != FieldPermission.HIDDEN || !StringUtils.hasText(entry.getKey())) {
                continue;
            }
            String key = entry.getKey();
            result.remove(key);
            TwoLevelPath path = parseTwoLevelPath(key);
            if (path != null) {
                hiddenChildrenByParent.computeIfAbsent(path.parentKey(), ignored -> new LinkedHashSet<>())
                        .add(path.childKey());
            }
        }

        // 2. 再剥离明细集合各行与单层嵌套 Map 内的二级 HIDDEN 子键
        for (Map.Entry<String, Set<String>> hiddenEntry : hiddenChildrenByParent.entrySet()) {
            Object parentVal = result.get(hiddenEntry.getKey());
            Set<String> hiddenChildren = hiddenEntry.getValue();
            if (parentVal instanceof List<?> list) {
                for (Object item : list) {
                    if (item instanceof Map<?, ?> rowMap) {
                        for (String hiddenChild : hiddenChildren) {
                            rowMap.remove(hiddenChild);
                        }
                    }
                }
            } else if (parentVal instanceof Map<?, ?> childMap) {
                for (String hiddenChild : hiddenChildren) {
                    childMap.remove(hiddenChild);
                }
            }
        }
        return result;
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
        Map<String, Map<String, FieldPermission>> childPermsByParent = collectChildPermissions(nodePerms);

        // 1. 校验并合并本次提交增量（顶层硬门禁优先，其次校验受保护两级容器）
        if (!CollectionUtils.isEmpty(incomingDelta)) {
            for (Map.Entry<String, Object> entry : incomingDelta.entrySet()) {
                String fieldName = entry.getKey();
                if (!StringUtils.hasText(fieldName)) {
                    continue;
                }
                Object incomingVal = entry.getValue();
                FieldPermission topPerm = nodePerms.get(fieldName);
                if (topPerm != null && !topPerm.isWritable()) {
                    if (effectiveMode == FieldPermissionMode.REJECT) {
                        throw violation(nodeId, topPerm, fieldName);
                    }
                    // IGNORE 模式下静默剥离未授权顶层字段变更
                    continue;
                }

                Map<String, FieldPermission> childPerms = childPermsByParent.get(fieldName);
                if (!hasProtectedChildPermission(childPerms)) {
                    merged.put(fieldName, JsonUtil.deepClone(incomingVal));
                    continue;
                }
                applyProtectedContainer(nodeId, fieldName, merged, incomingVal, childPerms, effectiveMode);
            }
        }

        // 2. 对合并后的完整表单执行顶层与两级点分路径 REQUIRED 必填校验
        validateRequiredFields(nodeId, nodePerms, merged);

        return merged;
    }

    private void applyProtectedContainer(String nodeId,
                                         String fieldName,
                                         Map<String, Object> merged,
                                         Object incomingVal,
                                         Map<String, FieldPermission> childPerms,
                                         FieldPermissionMode effectiveMode) {
        Object existingVal = merged.get(fieldName);
        if (incomingVal == null) {
            if (isNonEmptyContainer(existingVal)) {
                if (effectiveMode == FieldPermissionMode.REJECT) {
                    throw new WorkflowException(WorkflowResultCode.FIELD_PERMISSION_VIOLATION,
                            "节点 [" + nodeId + "] 存在受保护子字段，禁止清空字段: " + fieldName);
                }
                return;
            }
            merged.put(fieldName, null);
            return;
        }

        if (incomingVal instanceof List<?> incomingList) {
            if (existingVal != null && !(existingVal instanceof List<?>)) {
                if (effectiveMode == FieldPermissionMode.REJECT) {
                    throw new WorkflowException(WorkflowResultCode.FIELD_PERMISSION_VIOLATION,
                            "节点 [" + nodeId + "] 字段类型不匹配，禁止覆写受保护字段: " + fieldName);
                }
                return;
            }
            List<?> existingList = existingVal instanceof List<?> list ? list : Collections.emptyList();
            List<Object> mergedList = mergeProtectedList(nodeId, fieldName, existingList, incomingList, childPerms, effectiveMode);
            merged.put(fieldName, mergedList);
            return;
        }

        if (incomingVal instanceof Map<?, ?> rawIncomingMap) {
            if (existingVal != null && !(existingVal instanceof Map<?, ?>)) {
                if (effectiveMode == FieldPermissionMode.REJECT) {
                    throw new WorkflowException(WorkflowResultCode.FIELD_PERMISSION_VIOLATION,
                            "节点 [" + nodeId + "] 字段类型不匹配，禁止覆写受保护字段: " + fieldName);
                }
                return;
            }
            Map<?, ?> existingMap = existingVal instanceof Map<?, ?> map ? map : null;
            Map<String, Object> mergedMap = mergeProtectedMap(nodeId, fieldName, existingMap, rawIncomingMap, childPerms, effectiveMode);
            merged.put(fieldName, mergedMap);
            return;
        }

        if (effectiveMode == FieldPermissionMode.REJECT) {
            throw new WorkflowException(WorkflowResultCode.FIELD_PERMISSION_VIOLATION,
                    "节点 [" + nodeId + "] 存在受保护子字段，禁止提交非对象/非集合值覆写: " + fieldName);
        }
    }

    private List<Object> mergeProtectedList(String nodeId,
                                              String fieldName,
                                              List<?> existingList,
                                              List<?> incomingList,
                                              Map<String, FieldPermission> childPerms,
                                              FieldPermissionMode effectiveMode) {
        List<Object> mergedList = new ArrayList<>(incomingList.size());
        for (int i = 0; i < incomingList.size(); i++) {
            Object incomingElem = incomingList.get(i);
            boolean hasExistingAtIndex = i < existingList.size();
            Object existingElem = hasExistingAtIndex ? existingList.get(i) : null;

            if (!(incomingElem instanceof Map<?, ?> rawIncomingRow)) {
                if (effectiveMode == FieldPermissionMode.REJECT) {
                    throw new WorkflowException(WorkflowResultCode.FIELD_PERMISSION_VIOLATION,
                            "节点 [" + nodeId + "] 字段 [" + fieldName + "] 第 " + (i + 1) + " 行结构非法，禁止非对象元素绕过子列权限");
                }
                if (hasExistingAtIndex) {
                    mergedList.add(JsonUtil.deepClone(existingElem));
                }
                continue;
            }

            boolean isExistingRow = existingElem instanceof Map<?, ?>;
            Map<?, ?> existingRow = isExistingRow ? (Map<?, ?>) existingElem : null;
            Map<String, Object> mergedRow = new LinkedHashMap<>();

            for (Map.Entry<?, ?> rowEntry : rawIncomingRow.entrySet()) {
                String childKey = rowEntry.getKey() != null ? String.valueOf(rowEntry.getKey()) : null;
                if (!StringUtils.hasText(childKey)) {
                    continue;
                }
                Object rawVal = rowEntry.getValue();
                FieldPermission childPerm = childPerms.get(childKey);
                if (childPerm == null || childPerm.isWritable()) {
                    mergedRow.put(childKey, JsonUtil.deepClone(rawVal));
                    continue;
                }

                String fullPath = fieldName + "." + childKey;
                if (childPerm == FieldPermission.HIDDEN) {
                    // 防猜值侧信道：客户端提交载荷中只要出现 HIDDEN 键即视为越权（既有行原值在下方统一回填）
                    if (effectiveMode == FieldPermissionMode.REJECT) {
                        throw violation(nodeId, childPerm, fullPath + "（第 " + (i + 1) + " 行）");
                    }
                    continue;
                }

                // READONLY 子列判定：既有行判值变更（允许同值回传），新增行容忍空占位但拦截非缺失值
                if (isExistingRow) {
                    boolean existingHasKey = existingRow.containsKey(childKey);
                    Object existingChildVal = existingHasKey ? existingRow.get(childKey) : null;
                    if (!areFieldValuesEqual(existingChildVal, rawVal, 0)) {
                        if (effectiveMode == FieldPermissionMode.REJECT) {
                            throw violation(nodeId, childPerm, fullPath + "（第 " + (i + 1) + " 行）");
                        }
                        continue;
                    }
                    if (existingHasKey) {
                        mergedRow.put(childKey, JsonUtil.deepClone(existingChildVal));
                    }
                } else if (!isValueMissing(rawVal)) {
                    if (effectiveMode == FieldPermissionMode.REJECT) {
                        throw violation(nodeId, childPerm, fullPath + "（新增第 " + (i + 1) + " 行）");
                    }
                }
            }

            // 整行快照下，自动回填原行中未提交或被 IGNORE 剥离的受保护列，防止既有数据丢失
            if (isExistingRow) {
                backfillProtectedColumns(existingRow, mergedRow, childPerms);
            }
            mergedList.add(mergedRow);
        }
        return mergedList;
    }

    private Map<String, Object> mergeProtectedMap(String nodeId,
                                                  String fieldName,
                                                  Map<?, ?> existingMap,
                                                  Map<?, ?> rawIncomingMap,
                                                  Map<String, FieldPermission> childPerms,
                                                  FieldPermissionMode effectiveMode) {
        Map<String, Object> mergedMap = copyAsStringKeyMap(existingMap);

        for (Map.Entry<?, ?> entry : rawIncomingMap.entrySet()) {
            String childKey = entry.getKey() != null ? String.valueOf(entry.getKey()) : null;
            if (!StringUtils.hasText(childKey)) {
                continue;
            }
            Object rawVal = entry.getValue();
            FieldPermission childPerm = childPerms.get(childKey);
            if (childPerm == null || childPerm.isWritable()) {
                mergedMap.put(childKey, JsonUtil.deepClone(rawVal));
                continue;
            }

            String fullPath = fieldName + "." + childKey;
            if (childPerm == FieldPermission.HIDDEN) {
                if (effectiveMode == FieldPermissionMode.REJECT) {
                    throw violation(nodeId, childPerm, fullPath);
                }
                continue;
            }

            if (existingMap != null && existingMap.containsKey(childKey)) {
                if (!areFieldValuesEqual(existingMap.get(childKey), rawVal, 0)) {
                    if (effectiveMode == FieldPermissionMode.REJECT) {
                        throw violation(nodeId, childPerm, fullPath);
                    }
                }
            } else if (!isValueMissing(rawVal)) {
                if (effectiveMode == FieldPermissionMode.REJECT) {
                    throw violation(nodeId, childPerm, fullPath);
                }
            }
        }
        return mergedMap;
    }

    private void validateRequiredFields(String nodeId,
                                        Map<String, FieldPermission> nodePerms,
                                        Map<String, Object> merged) {
        for (Map.Entry<String, FieldPermission> permEntry : nodePerms.entrySet()) {
            if (permEntry.getValue() != FieldPermission.REQUIRED) {
                continue;
            }
            String requiredField = permEntry.getKey();
            TwoLevelPath path = parseTwoLevelPath(requiredField);
            if (path == null) {
                if (isValueMissing(merged.get(requiredField))) {
                    throw requiredMissing(nodeId, requiredField);
                }
                continue;
            }

            // 顶层父字段声明为不可写（READONLY / HIDDEN）时跳过其子列 REQUIRED，避免审批人死锁
            FieldPermission parentPerm = nodePerms.get(path.parentKey());
            if (parentPerm != null && !parentPerm.isWritable()) {
                continue;
            }

            // 向后兼容：若顶层显式存在字面量含点键，按顶层精确键校验
            if (merged.containsKey(requiredField)) {
                if (isValueMissing(merged.get(requiredField))) {
                    throw requiredMissing(nodeId, requiredField);
                }
                continue;
            }

            Object parentVal = merged.get(path.parentKey());
            if (parentVal == null) {
                continue;
            }
            if (parentVal instanceof List<?> list) {
                for (int i = 0; i < list.size(); i++) {
                    Object item = list.get(i);
                    if (!(item instanceof Map<?, ?> rowMap) || isValueMissing(rowMap.get(path.childKey()))) {
                        throw requiredMissing(nodeId, requiredField + "（第 " + (i + 1) + " 行）");
                    }
                }
                continue;
            }
            if (parentVal instanceof Map<?, ?> childMap) {
                if (!childMap.isEmpty() && isValueMissing(childMap.get(path.childKey()))) {
                    throw requiredMissing(nodeId, requiredField);
                }
                continue;
            }
            if (!isValueMissing(parentVal)) {
                throw requiredMissing(nodeId, requiredField);
            }
        }
    }

    private void backfillProtectedColumns(Map<?, ?> existingRow,
                                          Map<String, Object> mergedRow,
                                          Map<String, FieldPermission> childPerms) {
        for (Map.Entry<String, FieldPermission> permEntry : childPerms.entrySet()) {
            FieldPermission perm = permEntry.getValue();
            if (perm != null && !perm.isWritable()) {
                String childKey = permEntry.getKey();
                if (existingRow.containsKey(childKey) && !mergedRow.containsKey(childKey)) {
                    mergedRow.put(childKey, JsonUtil.deepClone(existingRow.get(childKey)));
                }
            }
        }
    }

    private Map<String, Object> copyAsStringKeyMap(Map<?, ?> source) {
        Map<String, Object> copy = new LinkedHashMap<>();
        if (source == null) {
            return copy;
        }
        for (Map.Entry<?, ?> entry : source.entrySet()) {
            if (entry.getKey() != null) {
                copy.put(String.valueOf(entry.getKey()), JsonUtil.deepClone(entry.getValue()));
            }
        }
        return copy;
    }

    private Map<String, Map<String, FieldPermission>> collectChildPermissions(Map<String, FieldPermission> nodePerms) {
        if (CollectionUtils.isEmpty(nodePerms)) {
            return Collections.emptyMap();
        }
        Map<String, Map<String, FieldPermission>> grouped = new LinkedHashMap<>();
        for (Map.Entry<String, FieldPermission> entry : nodePerms.entrySet()) {
            if (entry.getValue() == null) {
                continue;
            }
            TwoLevelPath path = parseTwoLevelPath(entry.getKey());
            if (path != null) {
                grouped.computeIfAbsent(path.parentKey(), ignored -> new LinkedHashMap<>())
                        .put(path.childKey(), entry.getValue());
            }
        }
        return grouped;
    }

    private boolean hasProtectedChildPermission(Map<String, FieldPermission> childPerms) {
        if (CollectionUtils.isEmpty(childPerms)) {
            return false;
        }
        for (FieldPermission perm : childPerms.values()) {
            if (perm != null && !perm.isWritable()) {
                return true;
            }
        }
        return false;
    }

    private boolean isNonEmptyContainer(Object value) {
        if (value instanceof List<?> list) {
            return !list.isEmpty();
        }
        if (value instanceof Map<?, ?> map) {
            return !map.isEmpty();
        }
        return false;
    }

    private TwoLevelPath parseTwoLevelPath(String fieldKey) {
        if (!StringUtils.hasText(fieldKey)) {
            return null;
        }
        int dotIndex = fieldKey.indexOf('.');
        if (dotIndex <= 0 || dotIndex >= fieldKey.length() - 1) {
            return null;
        }
        // 仅支持恰好一个分隔点的两级路径，3 级及以上或畸形点键安全回退顶层字面量匹配
        if (fieldKey.indexOf('.', dotIndex + 1) >= 0) {
            return null;
        }
        String parentKey = fieldKey.substring(0, dotIndex);
        String childKey = fieldKey.substring(dotIndex + 1);
        if (!StringUtils.hasText(parentKey) || !StringUtils.hasText(childKey)) {
            return null;
        }
        return new TwoLevelPath(parentKey, childKey);
    }

    private boolean areFieldValuesEqual(Object left, Object right, int depth) {
        if (left == right) {
            return true;
        }
        if (left == null || right == null) {
            return false;
        }
        if (depth > MAX_VALUE_COMPARE_DEPTH) {
            return Objects.equals(left, right);
        }
        if (left instanceof Number leftNum && right instanceof Number rightNum) {
            BigDecimal leftBd = toBigDecimal(leftNum);
            BigDecimal rightBd = toBigDecimal(rightNum);
            if (leftBd != null && rightBd != null) {
                return leftBd.compareTo(rightBd) == 0;
            }
            return Objects.equals(left, right);
        }
        if (left instanceof List<?> leftList && right instanceof List<?> rightList) {
            if (leftList.size() != rightList.size()) {
                return false;
            }
            for (int i = 0; i < leftList.size(); i++) {
                if (!areFieldValuesEqual(leftList.get(i), rightList.get(i), depth + 1)) {
                    return false;
                }
            }
            return true;
        }
        if (left instanceof Map<?, ?> leftMap && right instanceof Map<?, ?> rightMap) {
            if (leftMap.size() != rightMap.size()) {
                return false;
            }
            for (Map.Entry<?, ?> entry : leftMap.entrySet()) {
                Object key = entry.getKey();
                if (!rightMap.containsKey(key) || !areFieldValuesEqual(entry.getValue(), rightMap.get(key), depth + 1)) {
                    return false;
                }
            }
            return true;
        }
        return Objects.equals(left, right);
    }

    private BigDecimal toBigDecimal(Number number) {
        if (number instanceof BigDecimal bd) {
            return bd;
        }
        if (number instanceof BigInteger bi) {
            return new BigDecimal(bi);
        }
        if (number instanceof Double d) {
            if (d.isNaN() || d.isInfinite()) {
                return null;
            }
            return BigDecimal.valueOf(d);
        }
        if (number instanceof Float f) {
            if (f.isNaN() || f.isInfinite()) {
                return null;
            }
            return new BigDecimal(Float.toString(f));
        }
        if (number instanceof Long || number instanceof Integer || number instanceof Short || number instanceof Byte) {
            return BigDecimal.valueOf(number.longValue());
        }
        try {
            return new BigDecimal(number.toString());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private WorkflowException violation(String nodeId, FieldPermission perm, String fieldPath) {
        return new WorkflowException(WorkflowResultCode.FIELD_PERMISSION_VIOLATION,
                "节点 [" + nodeId + "] 禁止修改 [" + perm.getCode() + "] 字段: " + fieldPath);
    }

    private WorkflowException requiredMissing(String nodeId, String fieldPath) {
        return new WorkflowException(WorkflowResultCode.FIELD_REQUIRED_MISSING,
                "节点 [" + nodeId + "] 必填字段缺失: " + fieldPath);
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

    private record TwoLevelPath(String parentKey, String childKey) {
    }
}
