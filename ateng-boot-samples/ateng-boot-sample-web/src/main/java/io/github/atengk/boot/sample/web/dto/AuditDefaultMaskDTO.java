package io.github.atengk.boot.sample.web.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 默认敏感基线脱敏审计演示载荷（涵盖 password / secret / token / authorization 敏感字段）
 *
 * @author Ateng
 * @since 2026-12-25
 */
@Data
public class AuditDefaultMaskDTO {

    @NotBlank(message = "账号不能为空")
    private String account;

    private String password;

    private String secret;

    private String token;

    private String authorization;
}
