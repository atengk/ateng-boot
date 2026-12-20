package io.github.atengk.boot.sample.satoken.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.Map;

/**
 * 通用挑战令牌签发请求传输对象
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChallengeTokenIssueDTO implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 业务场景标识（如 SENSITIVE_OP_CONFIRM、QR_TICKET_EXCHANGE）
     */
    @NotBlank(message = "业务场景标识不能为空")
    private String bizScene;

    /**
     * 关联业务目标标识（如订单号、设备会话标识）
     */
    @NotBlank(message = "目标标识不能为空")
    private String targetId;

    /**
     * 服务端期望核验的挑战口令或校验码
     */
    @NotBlank(message = "期望核验口令不能为空")
    private String expectedCode;

    /**
     * 最大允许连续核验失败次数（默认 3 次）
     */
    @Positive(message = "最大允许失败次数必须大于 0")
    private Integer maxAttempts;

    /**
     * 挑战令牌有效期（秒，默认 300 秒）
     */
    @Positive(message = "有效期秒数必须大于 0")
    private Long timeoutSeconds;

    /**
     * 可选只读扩展元数据
     */
    private Map<String, String> metadata;
}
