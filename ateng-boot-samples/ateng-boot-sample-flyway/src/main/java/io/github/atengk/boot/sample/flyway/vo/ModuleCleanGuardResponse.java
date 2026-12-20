package io.github.atengk.boot.sample.flyway.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 同库模块 clean 无条件拦截演示响应视图对象
 *
 * @author Ateng
 * @since 2026-12-02
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ModuleCleanGuardResponse {

    private String targetKey;
    private boolean blocked;
    private int errorCode;
    private String message;
}
