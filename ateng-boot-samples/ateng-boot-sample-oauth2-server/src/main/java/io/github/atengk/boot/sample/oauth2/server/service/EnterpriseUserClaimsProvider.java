package io.github.atengk.boot.sample.oauth2.server.service;

import io.github.atengk.boot.oauth2.server.model.OAuth2UserClaims;
import io.github.atengk.boot.oauth2.server.spi.OAuth2UserClaimsProvider;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Map;
import java.util.Set;

/**
 * 企业员工目录 OIDC 标准声明提供者实现
 * <p>
 * 演示宿主应用按 {@code subjectId} 加载员工档案（含标准 OIDC 字段及自定义部门工号扩展声明）；
 * 所有返回字段在 {@code /oauth2/userinfo} 或 {@code id_token} 输出前，均由核心引擎按已授权 Scope 白名单强裁剪。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Component
public class EnterpriseUserClaimsProvider implements OAuth2UserClaimsProvider {

    private static final Map<String, OAuth2UserClaims> DIRECTORY = Map.of(
            "emp-10086", OAuth2UserClaims.builder()
                    .subjectId("emp-10086")
                    .name("林知秋")
                    .givenName("知秋")
                    .familyName("林")
                    .nickname("知秋")
                    .preferredUsername("linzhiqiu")
                    .profile("https://portal.ateng-corp.example/users/emp-10086")
                    .picture("https://cdn.ateng-corp.example/avatars/emp-10086.png")
                    .email("linzhiqiu@ateng-corp.example")
                    .emailVerified(true)
                    .phoneNumber("+86-13800008000")
                    .phoneNumberVerified(true)
                    .updatedAt(Instant.parse("2026-12-01T08:00:00Z"))
                    .additionalClaims(Map.of(
                            "department", "平台架构部",
                            "employee_no", "AT-10086"
                    ))
                    .build(),
            "emp-10087", OAuth2UserClaims.builder()
                    .subjectId("emp-10087")
                    .name("陈明远")
                    .givenName("明远")
                    .familyName("陈")
                    .nickname("明远")
                    .preferredUsername("chenmingyuan")
                    .profile("https://portal.ateng-corp.example/users/emp-10087")
                    .picture("https://cdn.ateng-corp.example/avatars/emp-10087.png")
                    .email("chenmingyuan@ateng-corp.example")
                    .emailVerified(true)
                    .phoneNumber("+86-13900009000")
                    .phoneNumberVerified(false)
                    .updatedAt(Instant.parse("2026-12-05T10:30:00Z"))
                    .additionalClaims(Map.of(
                            "department", "财务清结算中心",
                            "employee_no", "AT-10087"
                    ))
                    .build()
    );

    @Override
    public OAuth2UserClaims loadUserClaims(String subjectId,
                                           String tenantId,
                                           Set<String> grantedScopes,
                                           String clientId) {
        OAuth2UserClaims matched = DIRECTORY.get(subjectId);
        if (matched != null) {
            return matched;
        }
        return OAuth2UserClaims.builder()
                .subjectId(subjectId)
                .name(subjectId)
                .preferredUsername(subjectId)
                .additionalClaims(Map.of("department", "默认业务部门"))
                .build();
    }
}
