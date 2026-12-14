package io.github.atengk.boot.sample.workflow.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 发起流程审批实例请求 DTO
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
public class StartExpenseInstanceHttpRequest implements Serializable {

    private static final long serialVersionUID = 1L;

    @NotBlank(message = "流程编码 processKey 不能为空")
    private String processKey;

    private Integer versionNo;

    private String businessKey;

    private String title;

    @NotNull(message = "业务表单 formData 不能为空")
    private Map<String, Object> formData = new LinkedHashMap<>();

    private Map<String, Object> variables = new LinkedHashMap<>();

    private Map<String, List<String>> starterSelectedAssignees = new LinkedHashMap<>();

    private List<String> ccUserIds = new ArrayList<>();

    private String comment;

    private Boolean preventDuplicateActiveBusinessKey;
}
