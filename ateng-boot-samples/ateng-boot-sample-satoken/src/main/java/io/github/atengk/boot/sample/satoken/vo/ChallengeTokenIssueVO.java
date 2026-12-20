package io.github.atengk.boot.sample.satoken.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.Map;

/**
 * 挑战令牌签发响应视图对象
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChallengeTokenIssueVO implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 生成的高熵挑战令牌
     */
    private String token;

    /**
     * 最大允许失败次数上限
     */
    private Integer maxAttempts;

    /**
     * 剩余有效时间（秒）
     */
    private Long ttlSeconds;

    /**
     * 绑定的只读扩展元数据
     */
    private Map<String, String> metadata;
}
