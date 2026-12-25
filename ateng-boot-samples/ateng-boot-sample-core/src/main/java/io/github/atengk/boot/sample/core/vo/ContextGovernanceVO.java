package io.github.atengk.boot.sample.core.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * 上下文治理、多语言透传与定时调度器验证视图对象
 *
 * @author Ateng
 * @since 2026-12-25
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ContextGovernanceVO implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * AsyncContext.capture() + openScope() 是否成功还原四维上下文并在退出后归位
     */
    private boolean asyncScopeRestored;

    /**
     * UserContextHolder 嵌套 RunAs 切换后是否精准恢复外层操作人身份
     */
    private boolean runAsRestored;

    /**
     * 嵌套 RunAs 内部观测到的代理身份标识
     */
    private String nestedRunAsUser;

    /**
     * 退出嵌套 RunAs 后恢复的外层操作人身份标识
     */
    private String restoredOuterUser;

    /**
     * LocaleAsyncContextSnapshotProvider 透传至异步工作线程的语种标签
     */
    private String propagatedLocaleTag;

    /**
     * 受管定时调度器 AsyncExecutorFactory.createScheduledExecutor 执行线程名
     */
    private String scheduledThreadName;

    /**
     * 受管定时调度器工作线程接收到的追踪标识
     */
    private String scheduledTraceId;

    /**
     * 受管定时调度器工作线程接收到的租户标识
     */
    private String scheduledTenantId;
}
