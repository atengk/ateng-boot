package io.github.atengk.boot.sample.web.sign;

import io.github.atengk.boot.web.properties.WebProperties;
import io.github.atengk.boot.web.sign.model.SignAppPrincipal;
import io.github.atengk.boot.web.sign.provider.DefaultSignKeyProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 开放平台多应用 {@link SignAppPrincipal} 样例 SPI 实现
 * <p>
 * 在复用 {@link DefaultSignKeyProvider} 单应用 YAML 默认配置（保障 {@code default} 应用向后兼容）基础上，
 * 为开放平台多合作方演示应用提供启停状态、过期时间、主备平滑轮换双密钥、CIDR 来源 IP 白名单、
 * Scope 授权及租户/用户上下文绑定契约。
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Component
@ConditionalOnProperty(prefix = "ateng.boot.web.sign", name = "enabled", havingValue = "true")
public class SampleOpenPlatformSignKeyProvider extends DefaultSignKeyProvider {

    public static final String APP_PARTNER_ALPHA = "partner-alpha";
    public static final String APP_PARTNER_LIMITED = "partner-limited";
    public static final String APP_PARTNER_DISABLED = "partner-disabled";
    public static final String APP_PARTNER_EXPIRED = "partner-expired";

    public static final String ALPHA_PRIMARY_SECRET = "sample-partner-alpha-primary-secret-01";
    public static final String ALPHA_SECONDARY_SECRET = "sample-partner-alpha-secondary-secret-02";
    public static final String LIMITED_PRIMARY_SECRET = "sample-partner-limited-secret-01";

    private final Map<String, SignAppPrincipal> principals = new ConcurrentHashMap<>();

    public SampleOpenPlatformSignKeyProvider(WebProperties webProperties) {
        super(webProperties.getSign());
        principals.put(APP_PARTNER_ALPHA, SignAppPrincipal.builder()
                .appId(APP_PARTNER_ALPHA)
                .enabled(true)
                .expiresAt(Instant.now().plusSeconds(86400))
                .secretKey(ALPHA_PRIMARY_SECRET)
                .secondarySecretKey(ALPHA_SECONDARY_SECRET)
                .allowedIps(Set.of("127.0.0.1/32", "10.88.0.0/16"))
                .scopes(Set.of("order:*"))
                .tenantId("tenant-partner-alpha")
                .userId("bot-partner-alpha")
                .build());
        principals.put(APP_PARTNER_LIMITED, SignAppPrincipal.builder()
                .appId(APP_PARTNER_LIMITED)
                .enabled(true)
                .secretKey(LIMITED_PRIMARY_SECRET)
                .scopes(Set.of("order:read"))
                .tenantId("tenant-partner-limited")
                .userId("bot-partner-limited")
                .build());
        principals.put(APP_PARTNER_DISABLED, SignAppPrincipal.builder()
                .appId(APP_PARTNER_DISABLED)
                .enabled(false)
                .secretKey("sample-disabled-secret-01")
                .scopes(Set.of("*"))
                .build());
        principals.put(APP_PARTNER_EXPIRED, SignAppPrincipal.builder()
                .appId(APP_PARTNER_EXPIRED)
                .enabled(true)
                .expiresAt(Instant.now().minusSeconds(60))
                .secretKey("sample-expired-secret-01")
                .scopes(Set.of("*"))
                .build());
    }

    @Override
    public SignAppPrincipal getPrincipal(String appId) {
        if (appId == null) {
            return null;
        }
        return principals.get(appId);
    }
}
