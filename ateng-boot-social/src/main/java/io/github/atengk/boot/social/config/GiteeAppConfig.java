package io.github.atengk.boot.social.config;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * Gitee OAuth2 (v5) 应用专有配置模型
 *
 * @author Ateng
 * @since 2026-12-07
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class GiteeAppConfig implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 是否调用 {@code /api/v5/emails} 筛选已确认邮箱并设置 {@code emailVerified=true}，默认 true
     */
    @Builder.Default
    private boolean fetchEmails = true;
}
