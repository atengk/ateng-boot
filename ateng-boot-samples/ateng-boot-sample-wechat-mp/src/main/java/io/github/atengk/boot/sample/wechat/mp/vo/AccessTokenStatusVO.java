package io.github.atengk.boot.sample.wechat.mp.vo;

import lombok.Builder;
import lombok.Value;

/**
 * 访问令牌脱敏状态视图（严禁向前端或日志输出完整明文令牌）
 *
 * @author Ateng
 * @since 2026-12-24
 */
@Value
@Builder
public class AccessTokenStatusVO {

    String appKey;
    String tokenPreview;
    int tokenLength;
    boolean refreshed;
}
