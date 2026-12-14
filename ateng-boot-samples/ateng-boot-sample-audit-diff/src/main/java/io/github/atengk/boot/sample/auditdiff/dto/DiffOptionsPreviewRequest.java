package io.github.atengk.boot.sample.auditdiff.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * Java Record 与单次选项覆写预览请求 DTO
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
public class DiffOptionsPreviewRequest {

    /**
     * 变更前显示名
     */
    @NotBlank(message = "变更前显示名不能为空")
    private String oldDisplayName = "张明";

    /**
     * 变更后显示名
     */
    @NotBlank(message = "变更后显示名不能为空")
    private String newDisplayName = "张明";

    /**
     * 变更前个性签名（用于测试 null 与纯空白字符串判等语义）
     */
    private String oldBio = null;

    /**
     * 变更后个性签名
     */
    private String newBio = "   ";

    /**
     * 是否启用 treatBlankAsNull（true 时将纯空白字符串视同 null，不产出伪变更）
     */
    private boolean treatBlankAsNull = true;
}
