package io.github.atengk.boot.sample.job.local.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * 异步触发任务回执视图对象
 *
 * @author Ateng
 * @since 2026-12-16
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class JobTriggerAcceptedVO implements Serializable {

    private boolean accepted;
    private String jobName;
    private String status;
    private String message;
}
