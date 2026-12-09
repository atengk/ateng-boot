package io.github.atengk.boot.sample.webhook.vo;

import lombok.Builder;
import lombok.Value;

/**
 * 高熵签名密钥生成结果视图对象
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Value
@Builder
public class WebhookSecretVO {

    String secret;
    String prefix;
    int length;
}
