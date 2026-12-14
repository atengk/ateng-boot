package io.github.atengk.boot.workflow.spi;

import io.github.atengk.boot.core.context.TenantContextHolder;
import org.springframework.util.StringUtils;

/**
 * 默认工作流租户标识提供者（桥接 Core TenantContextHolder）
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class DefaultWorkflowTenantProvider implements WorkflowTenantProvider {

    @Override
    public String getTenantId() {
        String tenantId = TenantContextHolder.getTenantId();
        return StringUtils.hasText(tenantId) ? tenantId.trim() : "";
    }
}
