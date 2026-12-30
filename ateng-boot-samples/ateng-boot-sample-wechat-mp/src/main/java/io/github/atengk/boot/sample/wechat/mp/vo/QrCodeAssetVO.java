package io.github.atengk.boot.sample.wechat.mp.vo;

import lombok.Builder;
import lombok.Value;

/**
 * 小程序码生成出参视图
 *
 * @author Ateng
 * @since 2026-12-24
 */
@Value
@Builder
public class QrCodeAssetVO {

    String appKey;
    String contentType;
    long contentLength;
    String dataUri;
    String base64Preview;
}
