package io.github.atengk.boot.sample.wechat.mp.vo;

import io.github.atengk.boot.core.annotation.FieldSensitive;
import io.github.atengk.boot.core.enums.SensitiveType;
import lombok.Builder;
import lombok.Value;

/**
 * 手机号绑定出参视图（内存保留明文，Jackson 序列化期经 {@link FieldSensitive} 自动掩码展示）
 *
 * @author Ateng
 * @since 2026-12-24
 */
@Value
@Builder
public class BoundPhoneVO {

    String appKey;

    @FieldSensitive(SensitiveType.MOBILE_PHONE)
    String phoneNumber;

    @FieldSensitive(SensitiveType.MOBILE_PHONE)
    String purePhoneNumber;

    String countryCode;
    String watermarkAppId;
    Long watermarkTimestamp;
}
