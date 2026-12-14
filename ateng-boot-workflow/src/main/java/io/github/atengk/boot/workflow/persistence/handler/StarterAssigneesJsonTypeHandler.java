package io.github.atengk.boot.workflow.persistence.handler;

import io.github.atengk.boot.mybatisplus.handler.GenericJsonTypeHandler;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;

/**
 * 发起人自选审批人映射复杂嵌套泛型 JSON 处理器
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class StarterAssigneesJsonTypeHandler
        extends GenericJsonTypeHandler<Map<String, List<String>>> {

    public StarterAssigneesJsonTypeHandler() {
        super();
    }

    public StarterAssigneesJsonTypeHandler(Class<?> type) {
        super(type);
    }

    public StarterAssigneesJsonTypeHandler(Class<?> type, Field field) {
        super(type, field);
    }
}
