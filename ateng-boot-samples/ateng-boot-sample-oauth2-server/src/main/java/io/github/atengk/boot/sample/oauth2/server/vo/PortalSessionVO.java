package io.github.atengk.boot.sample.oauth2.server.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 门户员工当前主会话状态视图对象
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PortalSessionVO {

    /**
     * 当前请求是否处于有效登录态
     */
    private boolean loggedIn;

    /**
     * 主会话主体标识（未登录时为 null）
     */
    private String subjectId;

    /**
     * 主会话所属租户标识（未登录或无租户时为 null）
     */
    private String tenantId;

    /**
     * Sa-Token 传输请求头名称（如 satoken）
     */
    private String tokenName;

    /**
     * 当前 Sa-Token 会话凭据值（未登录时为 null）
     */
    private String tokenValue;
}
