package io.github.atengk.boot.sample.workflow.dto;

import lombok.Data;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 发起人重提 RETURNED 暂停态实例请求 DTO
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
public class ResubmitInstanceHttpRequest implements Serializable {

    private static final long serialVersionUID = 1L;

    private Map<String, Object> formData = new LinkedHashMap<>();

    private Map<String, Object> variables = new LinkedHashMap<>();

    private Map<String, List<String>> starterSelectedAssignees = new LinkedHashMap<>();

    private List<String> ccUserIds = new ArrayList<>();

    private String comment;
}
