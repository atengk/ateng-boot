package io.github.atengk.boot.social.config;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * 钉钉新版 OAuth2 应用专有配置模型
 *
 * @author Ateng
 * @since 2026-12-07
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DingtalkAppConfig implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 指定用户需选择的组织 corpId（可选）
     */
    private String corpId;

    /**
     * 是否开启专属帐号登录，默认 false
     */
    private boolean exclusiveLogin;

    /**
     * 开启专属帐号登录的组织 corpId（可选）
     */
    private String exclusiveCorpId;

    /**
     * 控制输出特定类型的组织列表（如 management，可选）
     */
    private String orgType;
}
