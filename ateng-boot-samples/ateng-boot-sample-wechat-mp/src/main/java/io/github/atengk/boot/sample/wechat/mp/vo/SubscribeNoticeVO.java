package io.github.atengk.boot.sample.wechat.mp.vo;

import lombok.Builder;
import lombok.Value;

/**
 * 订阅消息发送结果视图
 *
 * @author Ateng
 * @since 2026-12-24
 */
@Value
@Builder
public class SubscribeNoticeVO {

    String appKey;
    String toUser;
    String templateId;
    boolean accepted;
}
