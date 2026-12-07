package io.github.atengk.boot.social.autoconfigure;

import io.github.atengk.boot.social.properties.AtengSocialProperties;
import io.github.atengk.boot.social.session.SaTokenSocialSessionManager;
import io.github.atengk.boot.social.session.SocialSessionManager;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Sa-Token 会话联动组件条件自动装配
 * <p>
 * 默认 {@code ateng.boot.social.session.auto-issue=false} 时不装配直签会话管理器，
 * 仅当类路径存在 {@code LoginHelper} 且显式开启 {@code ateng.boot.social.session.auto-issue=true} 时激活。
 * </p>
 *
 * @author Ateng
 * @since 2026-11-03
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(name = "io.github.atengk.boot.satoken.util.LoginHelper")
@ConditionalOnProperty(prefix = "ateng.boot.social.session", name = "auto-issue", havingValue = "true")
public class SaTokenSocialSessionConfiguration {

    @Bean
    @ConditionalOnMissingBean(SocialSessionManager.class)
    public SocialSessionManager saTokenSocialSessionManager(AtengSocialProperties properties) {
        String defaultLoginType = properties != null && properties.getSession() != null
                ? properties.getSession().getDefaultLoginType()
                : null;
        return new SaTokenSocialSessionManager(defaultLoginType);
    }
}
