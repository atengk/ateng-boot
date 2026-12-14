package io.github.atengk.boot.workflow.spi;

/**
 * 工作流当前操作人标识提供者 SPI
 *
 * @author Ateng
 * @since 2026-12-14
 */
@FunctionalInterface
public interface WorkflowOperatorProvider {

    /**
     * 获取当前操作人唯一标识
     *
     * @return 操作人标识，未登录或未知时返回 null
     */
    String getOperatorId();
}
