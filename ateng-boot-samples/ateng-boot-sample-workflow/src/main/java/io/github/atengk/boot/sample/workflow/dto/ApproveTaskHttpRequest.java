package io.github.atengk.boot.sample.workflow.dto;

import lombok.Data;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 审批通过待办任务请求 DTO
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
public class ApproveTaskHttpRequest implements Serializable {

    private static final long serialVersionUID = 1L;

    private String comment;

    private Map<String, Object> formData = new LinkedHashMap<>();

    private List<String> ccUserIds = new ArrayList<>();
}
