package io.github.atengk.boot.sample.satoken.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * 通用挑战令牌核验与原子消费请求传输对象
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChallengeTokenVerifyDTO implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 待核验的挑战令牌
     */
    @NotBlank(message = "挑战令牌不能为空")
    private String token;

    /**
     * 客户端提交的待核验口令
     */
    @NotBlank(message = "提交核验码不能为空")
    private String submittedCode;
}
