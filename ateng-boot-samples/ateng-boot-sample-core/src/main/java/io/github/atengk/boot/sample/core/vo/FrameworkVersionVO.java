package io.github.atengk.boot.sample.core.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * 框架与基础运行库版本号探测响应视图对象
 *
 * @author Ateng
 * @since 2026-12-04
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class FrameworkVersionVO implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * ateng-boot-core 构件版本号（未打包直跑时返回 unknown）
     */
    private String coreVersion;

    /**
     * Spring Boot 运行时版本号
     */
    private String springBootVersion;

    /**
     * Jackson Databind 运行时版本号
     */
    private String jacksonVersion;
}
