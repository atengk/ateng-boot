package io.github.atengk.boot.social.config;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * GitHub OAuth Apps 专有配置模型
 *
 * @author Ateng
 * @since 2026-12-07
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class GithubAppConfig implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 是否调用 {@code /user/emails} 筛选已验证主邮箱并设置 {@code emailVerified=true}，默认 true
     */
    @Builder.Default
    private boolean fetchEmails = true;
}
