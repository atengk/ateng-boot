package io.github.atengk.boot.sample.core.vo;

import io.github.atengk.boot.core.enums.TransactionCompletionStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * 事务生命周期钩子与消息协同响应视图对象
 *
 * @author Ateng
 * @since 2026-11-07
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TxMqCooperateVO implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 业务主键
     */
    private String bizKey;

    /**
     * 消息头中提取的 TraceId
     */
    private String messageTraceId;

    /**
     * 序列化后的十六进制字符串
     */
    private String serializedHex;

    /**
     * 反序列化还原的明文载荷
     */
    private String deserializedPayload;

    /**
     * 事务提交前钩子是否触发
     */
    private boolean beforeCommitHookTriggered;

    /**
     * 事务提交后钩子是否触发
     */
    private boolean afterCommitHookTriggered;

    /**
     * 事务终态生命周期状态
     */
    private TransactionCompletionStatus completionStatus;

    /**
     * 是否判定为不可自愈毒丸异常
     */
    private boolean fatalPoisonPill;

    /**
     * 毒丸致命原因说明
     */
    private String fatalReason;

    /**
     * 消息上下文是否成功激活
     */
    private boolean messageContextActivated;

    /**
     * 退出消息作用域后是否成功对称还原线程上下文
     */
    private boolean messageContextRestored;

    /**
     * 消息消费执行作用域内的 TraceId
     */
    private String consumedTraceId;

    /**
     * 作用域退出并对称还原后的 TraceId
     */
    private String restoredTraceId;

    /**
     * 默认 Fail-Closed 策略是否成功阻断未授权入站 X-Ignore-Tenant: true
     */
    private boolean inboundIgnoreTenantBlocked;

    /**
     * 显式局部授权 activate(headers, true) 是否成功激活并在退出后还原
     */
    private boolean trustedIgnoreTenantActivated;

    /**
     * 非致命异常白名单 registerTransient / unregisterTransient 对称覆写是否生效
     */
    private boolean transientWhitelistOverridden;

    /**
     * 跨中间件投递异常 MessageDeliveryException 封装的统一错误码
     */
    private Integer deliveryExceptionCode;
}
