package io.github.atengk.boot.sample.web.dto;

import lombok.Data;

import java.math.BigDecimal;

/**
 * HTTP Payload 双向采样与敏感凭据打码演示载荷
 *
 * @author Ateng
 * @since 2026-12-25
 */
@Data
public class PayloadEchoDTO {

    private String username;

    private String password;

    private String token;

    private BigDecimal amount;

    private String exempt;
}
