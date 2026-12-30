package io.github.atengk.boot.sample.wechat.mp.vo;

import lombok.Builder;
import lombok.Value;

/**
 * 受管通用逃生舱调用响应视图
 *
 * @author Ateng
 * @since 2026-12-24
 */
@Value
@Builder
public class GatewayCallVO {

    String appKey;
    String path;
    String rawResponse;
}
