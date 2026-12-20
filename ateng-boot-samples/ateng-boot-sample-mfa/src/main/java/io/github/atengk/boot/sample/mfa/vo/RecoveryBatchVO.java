package io.github.atengk.boot.sample.mfa.vo;

import lombok.Builder;
import lombok.Data;

import java.util.List;

/**
 * 一次性紧急恢复码成对签发响应视图对象
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
@Builder
public class RecoveryBatchVO {

    private int count;
    private List<String> plainCodes;
    private List<String> hashedCodes;
}
