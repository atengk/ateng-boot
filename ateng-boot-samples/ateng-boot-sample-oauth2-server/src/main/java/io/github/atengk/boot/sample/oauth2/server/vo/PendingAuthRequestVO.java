package io.github.atengk.boot.sample.oauth2.server.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.Set;

/**
 * SPA 同意页待决授权请求摘要视图对象
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PendingAuthRequestVO {

    /**
     * 申请授权的客户端标识
     */
    private String clientId;

    /**
     * 申请授权的客户端展示名称
     */
    private String clientName;

    /**
     * 已校验通过的精确回调地址
     */
    private String redirectUri;

    /**
     * 本次请求的 Scope 集合
     */
    private Set<String> requestedScopes;

    /**
     * 绑定的登录主体标识（待登录时为 null）
     */
    private String subjectId;

    /**
     * 所属多租户标识
     */
    private String tenantId;

    /**
     * OIDC prompt 控制指令集合
     */
    private Set<String> prompts;

    /**
     * auth_req_id 过期时间戳
     */
    private Instant expiresAt;
}
