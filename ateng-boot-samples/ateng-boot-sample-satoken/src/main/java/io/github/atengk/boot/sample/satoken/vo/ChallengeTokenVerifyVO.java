package io.github.atengk.boot.sample.satoken.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.Map;

/**
 * 挑战令牌核验与原子消费响应视图对象
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChallengeTokenVerifyVO implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 本次核验是否匹配通过
     */
    private boolean verified;

    /**
     * 挑战令牌是否已成功原子消费核销
     */
    private boolean consumed;

    /**
     * 失败时的原子处理状态（RECORDED / EXHAUSTED_DESTROYED / NOT_FOUND_OR_EXPIRED）
     */
    private String failureStatus;

    /**
     * 累计失败次数
     */
    private Integer failedAttempts;

    /**
     * 最大允许失败次数上限
     */
    private Integer maxAttempts;

    /**
     * 剩余允许试错次数
     */
    private Integer remainingAttempts;

    /**
     * 挑战令牌当前是否已销毁失效
     */
    private boolean destroyed;

    /**
     * 业务场景标识
     */
    private String bizScene;

    /**
     * 关联业务目标标识
     */
    private String targetId;

    /**
     * 绑定的只读扩展元数据
     */
    private Map<String, String> metadata;
}
