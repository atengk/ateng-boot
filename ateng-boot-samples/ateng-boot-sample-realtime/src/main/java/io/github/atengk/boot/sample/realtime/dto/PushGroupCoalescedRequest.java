package io.github.atengk.boot.sample.realtime.dto;

import io.github.atengk.boot.realtime.enums.CoalesceMode;
import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serial;
import java.io.Serializable;

/**
 * 高频群组推流合流推送请求 DTO
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PushGroupCoalescedRequest implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 目标群组标识
     */
    @NotBlank(message = "群组标识不能为空")
    private String groupId;

    /**
     * 同群组内合流覆盖或微批分组键
     */
    private String coalesceKey;

    /**
     * 业务事件标识
     */
    @NotBlank(message = "事件标识不能为空")
    private String event;

    /**
     * 推送内容
     */
    @NotBlank(message = "推送内容不能为空")
    private String content;

    /**
     * 合流模式（LATEST_ONLY / MICRO_BATCH，默认 LATEST_ONLY）
     */
    private CoalesceMode mode;
}
