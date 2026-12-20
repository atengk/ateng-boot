package io.github.atengk.boot.sample.flyway.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 工作流插件定义响应视图对象（Zero-Entity-Leakage）
 *
 * @author Ateng
 * @since 2026-12-02
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class WorkflowDefinitionResponse {

    private Long id;
    private String processCode;
    private String processName;
    private String hostDsKey;
    private String moduleName;
    private String status;
}
