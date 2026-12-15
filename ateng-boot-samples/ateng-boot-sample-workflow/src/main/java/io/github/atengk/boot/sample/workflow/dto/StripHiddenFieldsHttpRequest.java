package io.github.atengk.boot.sample.workflow.dto;

import lombok.Data;

import java.io.Serializable;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 按指定节点权限矩阵非破坏性裁剪隐藏字段请求 DTO
 *
 * @author Ateng
 * @since 2026-12-15
 */
@Data
public class StripHiddenFieldsHttpRequest implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 待裁剪的原始表单数据载荷
     */
    private Map<String, Object> formData = new LinkedHashMap<>();
}
