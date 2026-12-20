package io.github.atengk.boot.sample.satoken.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.Map;

/**
 * 挑战令牌只读探查响应视图对象（脱敏隐藏期望挑战码）
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChallengeTokenInspectVO implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 挑战令牌
     */
    private String token;

    /**
     * 业务场景标识
     */
    private String bizScene;

    /**
     * 关联业务目标标识
     */
    private String targetId;

    /**
     * 最大允许失败次数上限
     */
    private Integer maxAttempts;

    /**
     * 累计已失败次数
     */
    private Integer failedAttempts;

    /**
     * 剩余可试错次数
     */
    private Integer remainingAttempts;

    /**
     * 剩余有效时间（秒）
     */
    private Long remainingTtlSeconds;

    /**
     * 只读扩展元数据
     */
    private Map<String, String> metadata;
}
