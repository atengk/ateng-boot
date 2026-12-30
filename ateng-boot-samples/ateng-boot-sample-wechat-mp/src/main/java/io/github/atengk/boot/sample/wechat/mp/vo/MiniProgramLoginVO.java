package io.github.atengk.boot.sample.wechat.mp.vo;

import lombok.Builder;
import lombok.Value;

/**
 * 小程序登录换码出参视图（严禁输出明文 sessionKey）
 *
 * @author Ateng
 * @since 2026-12-24
 */
@Value
@Builder
public class MiniProgramLoginVO {

    String appKey;
    String openId;
    String unionId;
    boolean sessionKeyPresent;
}
