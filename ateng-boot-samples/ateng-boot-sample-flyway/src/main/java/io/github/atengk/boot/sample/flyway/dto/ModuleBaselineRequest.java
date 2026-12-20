package io.github.atengk.boot.sample.flyway.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 同库可插拔模块单目标基线初始化请求 DTO
 *
 * @author Ateng
 * @since 2026-12-02
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ModuleBaselineRequest {

    /**
     * 模块唯一逻辑名称（无需 module: 前缀）
     */
    @NotBlank(message = "模块名称 (moduleName) 不能为空")
    private String moduleName;

    /**
     * 可选基线版本号（为空则继承模块默认基线版本号 0）
     */
    private String version;

    /**
     * 可选基线描述文本
     */
    private String description;
}
