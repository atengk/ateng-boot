package io.github.atengk.boot.social.config;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * 企业微信扫码应用专有配置模型
 *
 * @author Ateng
 * @since 2026-12-07
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class WecomAppConfig implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 企业内部自建应用 AgentId
     */
    private String agentId;

    /**
     * 扫码授权入口模式（WWLOGIN: 新版 Web 登录入口; QRCONNECT: 旧版 qrConnect 入口）
     */
    @Builder.Default
    private String loginMode = "WWLOGIN";

    /**
     * 新版企微登录类型（CorpApp: 企业自建应用; ServiceApp: 服务商应用）
     */
    @Builder.Default
    private String wecomLoginType = "CorpApp";

    /**
     * 界面语言编码，默认 zh
     */
    @Builder.Default
    private String lang = "zh";

    /**
     * 当返回 user_ticket 时是否自动换取成员敏感详情，默认 true
     */
    @Builder.Default
    private boolean fetchUserDetail = true;
}
