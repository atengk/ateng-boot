package io.github.atengk.boot.sample.redis.model.traffic;

import io.github.atengk.boot.core.annotation.FieldSensitive;
import io.github.atengk.boot.core.enums.SensitiveType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * 征信核验结果视图对象
 * <p>
 * 遵循 ADR-0012 “内存真明文，展示边界脱敏”不变量：内存中保持原始身份证号，仅在 JSON 序列化出站时通过 {@link FieldSensitive} 自动脱敏。
 * </p>
 *
 * @author Ateng
 * @since 2026-11-08
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CreditCheckVO implements Serializable {
    private static final long serialVersionUID = 1L;

    @FieldSensitive(SensitiveType.ID_CARD)
    private String idCard;
    private String customerName;
    private Integer creditScore;
    private Boolean fallback;
    private String message;
}
