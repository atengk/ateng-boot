package io.github.atengk.boot.sample.wechat.mp.vo;

import lombok.Builder;
import lombok.Value;

/**
 * 小程序应用配置元数据视图（严禁输出明文 appSecret）
 *
 * @author Ateng
 * @since 2026-12-24
 */
@Value
@Builder
public class AppMetadataVO {

    String appKey;
    String appId;
    boolean enabled;
    boolean secretConfigured;
}
