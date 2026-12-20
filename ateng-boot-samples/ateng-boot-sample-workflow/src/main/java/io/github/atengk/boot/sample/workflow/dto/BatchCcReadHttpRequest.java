package io.github.atengk.boot.sample.workflow.dto;

import jakarta.validation.constraints.NotEmpty;
import lombok.Data;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * 批量标记抄送已读请求 DTO
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
public class BatchCcReadHttpRequest implements Serializable {

    private static final long serialVersionUID = 1L;

    @NotEmpty(message = "抄送记录 ID 列表 ccIds 不能为空")
    private List<Long> ccIds = new ArrayList<>();
}
