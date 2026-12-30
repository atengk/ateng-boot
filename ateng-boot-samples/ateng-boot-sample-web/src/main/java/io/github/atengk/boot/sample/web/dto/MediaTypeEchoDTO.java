package io.github.atengk.boot.sample.web.dto;

import lombok.Data;

/**
 * 媒体类型协商约束演示传输载荷
 *
 * @author Ateng
 * @since 2026-12-25
 */
@Data
public class MediaTypeEchoDTO {

    /**
     * 演示业务键名
     */
    private String key;

    /**
     * 演示业务键值
     */
    private String value;
}
