package io.github.atengk.boot.sample.webhook.vo;

import lombok.Builder;
import lombok.Value;

/**
 * 事务提交后投递演练结果视图对象
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Value
@Builder
public class AfterCommitDemoVO {

    String orderNo;
    boolean committed;
    boolean deliveryTriggered;
    int receivedCountBefore;
    int receivedCountAfter;
    String maskedTargetUrl;
}
