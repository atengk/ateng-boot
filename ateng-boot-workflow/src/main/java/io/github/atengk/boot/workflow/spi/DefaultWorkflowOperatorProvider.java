package io.github.atengk.boot.workflow.spi;

import io.github.atengk.boot.core.context.UserContextHolder;
import org.springframework.util.StringUtils;

/**
 * 默认工作流操作人标识提供者（桥接 Core UserContextHolder）
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class DefaultWorkflowOperatorProvider implements WorkflowOperatorProvider {

    @Override
    public String getOperatorId() {
        String userId = UserContextHolder.get();
        return StringUtils.hasText(userId) ? userId.trim() : null;
    }
}
