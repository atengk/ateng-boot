package io.github.atengk.boot.workflow.spi;

import java.util.Map;

/**
 * 面向 SERVICE_TASK 自动节点的静态白名单业务处理器 SPI
 *
 * @author Ateng
 * @since 2026-12-14
 */
public interface WorkflowServiceTaskHandler {

    /**
     * 获取当前处理器在流程图中声明的白名单 handlerKey
     *
     * @return 唯一处理器标识
     */
    String getHandlerKey();

    /**
     * 在当前事务内同步执行自动节点业务逻辑
     *
     * @param context 自动节点执行上下文
     * @return 需合并写入流程控制变量 variables 的键值对（可返回 null 或空 Map）
     */
    Map<String, Object> execute(ServiceTaskContext context);
}
