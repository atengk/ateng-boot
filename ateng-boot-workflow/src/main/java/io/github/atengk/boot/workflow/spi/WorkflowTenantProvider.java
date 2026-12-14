package io.github.atengk.boot.workflow.spi;

/**
 * 工作流多租户标识提供者 SPI
 *
 * @author Ateng
 * @since 2026-12-14
 */
@FunctionalInterface
public interface WorkflowTenantProvider {

    /**
     * 获取当前请求或执行上下文的租户标识
     * 单租户模式返回空字符串 {@code ""}
     *
     * @return 租户标识（建议归一化为非 null 字符串）
     */
    String getTenantId();
}
