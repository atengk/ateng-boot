package io.github.atengk.boot.workflow.persistence.handler;

import io.github.atengk.boot.mybatisplus.handler.GenericJsonTypeHandler;
import io.github.atengk.boot.workflow.enums.FieldPermission;

import java.lang.reflect.Field;
import java.util.Map;

/**
 * 节点与表单字段权限矩阵复杂嵌套泛型 JSON 处理器
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class FieldPermissionsJsonTypeHandler
        extends GenericJsonTypeHandler<Map<String, Map<String, FieldPermission>>> {

    public FieldPermissionsJsonTypeHandler() {
        super();
    }

    public FieldPermissionsJsonTypeHandler(Class<?> type) {
        super(type);
    }

    public FieldPermissionsJsonTypeHandler(Class<?> type, Field field) {
        super(type, field);
    }
}
