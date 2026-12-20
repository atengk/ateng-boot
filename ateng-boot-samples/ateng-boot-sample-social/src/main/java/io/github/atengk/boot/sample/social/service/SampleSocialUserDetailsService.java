package io.github.atengk.boot.sample.social.service;

import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.social.model.SocialBoundAccount;
import io.github.atengk.boot.social.model.SocialUser;
import io.github.atengk.boot.social.spi.SocialUserDetailsService;
import jakarta.annotation.PostConstruct;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 社交登录持久化与用户身份映射业务 SPI 样例实现
 * <p>
 * 模拟企业用户中心与社交身份映射表结构，演示跨应用 {@code unionId} / 作用域防撞车复合键、
 * 两阶段绑定落库与孤儿死号前置安全防卫。
 * </p>
 *
 * @author Ateng
 * @since 2026-11-03
 */
@Slf4j
@Service
public class SampleSocialUserDetailsService implements SocialUserDetailsService {

    /**
     * 模拟用户数据库表 (userId -> UserProfile)
     */
    private final Map<String, UserProfile> userDatabase = new ConcurrentHashMap<>();

    /**
     * 模拟第三方账号绑定索引表 (unionId:xxx / appKey:scopedOrOpenId -> userId)
     */
    private final Map<String, String> bindingDatabase = new ConcurrentHashMap<>();

    /**
     * 模拟用户绑定的第三方账号明细字典 (userId:appKey -> SocialBoundAccount)
     */
    private final Map<String, SocialBoundAccount> boundAccountIndex = new ConcurrentHashMap<>();

    @PostConstruct
    public void initMockData() {
        UserProfile userA = UserProfile.builder()
                .userId("user_bound_1001")
                .username("ateng_normal")
                .hasPassword(true)
                .hasMobile(true)
                .boundAppKeys(ConcurrentHashMap.newKeySet())
                .build();
        userDatabase.put(userA.getUserId(), userA);

        seedBinding(userA, "github_app", "GITHUB", null, "1001", "1001", null, "ateng_normal", "阿腾测试用户");
        seedBinding(userA, "dingtalk_app", "DINGTALK", "dt_corp_01", "dt_union_1001", "dt_open_1001", "dt_union_1001", "ateng_dt", "阿腾钉钉");
        seedBinding(userA, "wechat_mp_app", "WECHAT_MINI_PROGRAM", null, "wx_open_bound_1001", "wx_open_bound_1001", null, "ateng_wx", "阿腾微信");

        UserProfile userB = UserProfile.builder()
                .userId("user_orphan_2002")
                .username("orphan_candidate")
                .hasPassword(false)
                .hasMobile(false)
                .boundAppKeys(ConcurrentHashMap.newKeySet())
                .build();
        userDatabase.put(userB.getUserId(), userB);
        seedBinding(userB, "github_app", "GITHUB", null, "gh_open_orphan", "gh_open_orphan", null, "orphan_candidate", "孤儿账号测试");

        log.info("Initialized SampleSocialUserDetailsService with mock users: [user_bound_1001, user_orphan_2002]");
    }

    @Override
    public String loadUserIdBySocialUser(String appKey, SocialUser socialUser) {
        if (socialUser == null) {
            return null;
        }
        if (hasText(socialUser.getUnionId())) {
            String userId = bindingDatabase.get("unionId:" + socialUser.getUnionId());
            if (userId != null) {
                return userId;
            }
        }
        String scopedUserId = socialUser.getScopedUserId();
        if (hasText(scopedUserId)) {
            String userId = bindingDatabase.get(appKey + ":" + scopedUserId);
            if (userId != null) {
                return userId;
            }
        }
        if (hasText(socialUser.getProviderUserId())) {
            String userId = bindingDatabase.get(appKey + ":" + socialUser.getProviderUserId());
            if (userId != null) {
                return userId;
            }
        }
        if (hasText(socialUser.getOpenId())) {
            return bindingDatabase.get(appKey + ":" + socialUser.getOpenId());
        }
        return null;
    }

    @Override
    public boolean canUnbind(String userId, String appKey) {
        UserProfile user = userDatabase.get(userId);
        if (user == null) {
            return true;
        }
        if (!user.isHasPassword() && !user.isHasMobile()) {
            log.warn("Rejected unbind for orphan account: userId=[{}], appKey=[{}] (No password & no mobile)",
                    userId, appKey);
            return false;
        }
        return true;
    }

    @Override
    public void bind(String userId, String appKey, SocialUser socialUser) {
        UserProfile user = userDatabase.computeIfAbsent(userId, id -> UserProfile.builder()
                .userId(id)
                .username("user_" + id)
                .hasPassword(true)
                .hasMobile(true)
                .boundAppKeys(ConcurrentHashMap.newKeySet())
                .build());

        user.getBoundAppKeys().add(appKey);
        String primaryKey = firstNonBlank(socialUser.getScopedUserId(), socialUser.getProviderUserId(), socialUser.getOpenId());
        if (hasText(primaryKey)) {
            bindingDatabase.put(appKey + ":" + primaryKey, userId);
        }
        if (hasText(socialUser.getProviderUserId())) {
            bindingDatabase.put(appKey + ":" + socialUser.getProviderUserId(), userId);
        }
        if (hasText(socialUser.getOpenId())) {
            bindingDatabase.put(appKey + ":" + socialUser.getOpenId(), userId);
        }
        if (hasText(socialUser.getUnionId())) {
            bindingDatabase.put("unionId:" + socialUser.getUnionId(), userId);
        }

        boundAccountIndex.put(userId + ":" + appKey, SocialBoundAccount.builder()
                .appKey(appKey)
                .provider(socialUser.getProvider())
                .tenantScopeId(socialUser.getTenantScopeId())
                .providerUserId(firstNonBlank(socialUser.getProviderUserId(), socialUser.getOpenId()))
                .openId(socialUser.getOpenId())
                .unionId(socialUser.getUnionId())
                .username(firstNonBlank(socialUser.getUsername(), user.getUsername()))
                .nickname(firstNonBlank(socialUser.getNickname(), user.getUsername()))
                .avatar(socialUser.getAvatar())
                .boundAt(Instant.now())
                .build());
    }

    @Override
    public void unbind(String userId, String appKey) {
        UserProfile user = userDatabase.get(userId);
        if (user != null) {
            user.getBoundAppKeys().remove(appKey);
        }
        boundAccountIndex.remove(userId + ":" + appKey);
        bindingDatabase.entrySet().removeIf(entry ->
                entry.getKey().startsWith(appKey + ":") && userId.equals(entry.getValue())
        );
    }

    @Override
    public String autoRegisterUser(String appKey, SocialUser socialUser) {
        String newUserId = "auto_user_" + IdUtil.fastSimpleUUID().substring(0, 8);
        UserProfile profile = UserProfile.builder()
                .userId(newUserId)
                .username("auto_" + firstNonBlank(socialUser.getUsername(), socialUser.getProviderUserId(), socialUser.getOpenId()))
                .hasPassword(false)
                .hasMobile(false)
                .boundAppKeys(ConcurrentHashMap.newKeySet())
                .build();
        userDatabase.put(newUserId, profile);
        bind(newUserId, appKey, socialUser);
        return newUserId;
    }

    @Override
    public List<SocialBoundAccount> listBoundAccounts(String userId) {
        UserProfile user = userDatabase.get(userId);
        if (user == null || user.getBoundAppKeys() == null || user.getBoundAppKeys().isEmpty()) {
            return Collections.emptyList();
        }
        List<SocialBoundAccount> list = new ArrayList<>();
        for (String appKey : user.getBoundAppKeys()) {
            SocialBoundAccount account = boundAccountIndex.get(userId + ":" + appKey);
            if (account != null) {
                list.add(account);
            }
        }
        return list;
    }

    /**
     * 重置业务数据库（供测试用例自洽清理）
     */
    public void reset() {
        userDatabase.clear();
        bindingDatabase.clear();
        boundAccountIndex.clear();
        initMockData();
    }

    private void seedBinding(UserProfile user,
                             String appKey,
                             String provider,
                             String tenantScopeId,
                             String providerUserId,
                             String openId,
                             String unionId,
                             String username,
                             String nickname) {
        user.getBoundAppKeys().add(appKey);
        if (hasText(tenantScopeId) && hasText(providerUserId)) {
            bindingDatabase.put(appKey + ":" + tenantScopeId + "#" + providerUserId, user.getUserId());
        }
        if (hasText(providerUserId)) {
            bindingDatabase.put(appKey + ":" + providerUserId, user.getUserId());
        }
        if (hasText(openId)) {
            bindingDatabase.put(appKey + ":" + openId, user.getUserId());
        }
        if (hasText(unionId)) {
            bindingDatabase.put("unionId:" + unionId, user.getUserId());
        }
        boundAccountIndex.put(user.getUserId() + ":" + appKey, SocialBoundAccount.builder()
                .appKey(appKey)
                .provider(provider)
                .tenantScopeId(tenantScopeId)
                .providerUserId(providerUserId)
                .openId(openId)
                .unionId(unionId)
                .username(username)
                .nickname(nickname)
                .boundAt(Instant.now())
                .build());
    }

    private static boolean hasText(String str) {
        return str != null && !str.isBlank();
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (hasText(value)) {
                return value;
            }
        }
        return null;
    }

    /**
     * 本地用户画像数据载体
     */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class UserProfile {
        private String userId;
        private String username;
        private boolean hasPassword;
        private boolean hasMobile;
        private Set<String> boundAppKeys;
    }
}
