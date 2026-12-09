package io.github.atengk.boot.sample.webhook.vo;

import lombok.Builder;
import lombok.Value;

/**
 * 订阅端点入驻前置安全预检结果视图对象
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Value
@Builder
public class EndpointValidationVO {

    boolean valid;
    String maskedUrl;
    boolean dnsResolved;
    String message;
}
