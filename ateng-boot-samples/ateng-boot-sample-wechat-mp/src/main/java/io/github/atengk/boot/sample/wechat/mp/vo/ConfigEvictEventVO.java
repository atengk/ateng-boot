package io.github.atengk.boot.sample.wechat.mp.vo;

import lombok.Builder;
import lombok.Value;

/**
 * 零凭据配置热驱逐事件视图
 *
 * @author Ateng
 * @since 2026-12-24
 */
@Value
@Builder
public class ConfigEvictEventVO {

    String appKey;
    String appId;
    boolean clearAll;
    boolean accessTokenEvicted;
    boolean fromCluster;
    long timestamp;
}
