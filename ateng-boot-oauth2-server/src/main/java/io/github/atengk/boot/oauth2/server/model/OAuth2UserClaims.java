package io.github.atengk.boot.oauth2.server.model;

import lombok.Getter;

import java.io.Serial;
import java.io.Serializable;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * OIDC 用户标准声明载体模型
 * 涵盖 OIDC Core §5.1 标准声明与自定义扩展声明，{@code updated_at} 统一规范为数值秒级时间戳（Epoch Seconds）
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
public final class OAuth2UserClaims implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private final String subjectId;
    private final String name;
    private final String givenName;
    private final String familyName;
    private final String middleName;
    private final String nickname;
    private final String preferredUsername;
    private final String profile;
    private final String picture;
    private final String website;
    private final String gender;
    private final String birthdate;
    private final String zoneinfo;
    private final String locale;
    private final Long updatedAtEpochSeconds;
    private final String email;
    private final Boolean emailVerified;
    private final String phoneNumber;
    private final Boolean phoneNumberVerified;
    private final Map<String, Object> address;
    private final Map<String, Object> additionalClaims;

    private OAuth2UserClaims(Builder builder) {
        if (builder.subjectId == null || builder.subjectId.isBlank()) {
            throw new IllegalArgumentException("OAuth2UserClaims subjectId 不能为空");
        }
        this.subjectId = builder.subjectId.trim();
        this.name = builder.name;
        this.givenName = builder.givenName;
        this.familyName = builder.familyName;
        this.middleName = builder.middleName;
        this.nickname = builder.nickname;
        this.preferredUsername = builder.preferredUsername;
        this.profile = builder.profile;
        this.picture = builder.picture;
        this.website = builder.website;
        this.gender = builder.gender;
        this.birthdate = builder.birthdate;
        this.zoneinfo = builder.zoneinfo;
        this.locale = builder.locale;
        this.updatedAtEpochSeconds = builder.updatedAtEpochSeconds;
        this.email = builder.email;
        this.emailVerified = builder.emailVerified;
        this.phoneNumber = builder.phoneNumber;
        this.phoneNumberVerified = builder.phoneNumberVerified;
        this.address = builder.address == null || builder.address.isEmpty()
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(builder.address));
        this.additionalClaims = builder.additionalClaims == null || builder.additionalClaims.isEmpty()
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(builder.additionalClaims));
    }

    public static Builder builder() {
        return new Builder();
    }

    /**
     * 展开为未经裁剪的 OIDC 标准键名声明字典（{@code sub} 不可被扩展字段覆盖）
     *
     * @return 标准 OIDC Claims 字典
     */
    public Map<String, Object> toClaimsMap() {
        Map<String, Object> claims = new LinkedHashMap<>();
        putIfNotNull(claims, "name", name);
        putIfNotNull(claims, "given_name", givenName);
        putIfNotNull(claims, "family_name", familyName);
        putIfNotNull(claims, "middle_name", middleName);
        putIfNotNull(claims, "nickname", nickname);
        putIfNotNull(claims, "preferred_username", preferredUsername);
        putIfNotNull(claims, "profile", profile);
        putIfNotNull(claims, "picture", picture);
        putIfNotNull(claims, "website", website);
        putIfNotNull(claims, "gender", gender);
        putIfNotNull(claims, "birthdate", birthdate);
        putIfNotNull(claims, "zoneinfo", zoneinfo);
        putIfNotNull(claims, "locale", locale);
        putIfNotNull(claims, "updated_at", updatedAtEpochSeconds);
        putIfNotNull(claims, "email", email);
        putIfNotNull(claims, "email_verified", emailVerified);
        putIfNotNull(claims, "phone_number", phoneNumber);
        putIfNotNull(claims, "phone_number_verified", phoneNumberVerified);
        if (!address.isEmpty()) {
            claims.put("address", address);
        }
        if (!additionalClaims.isEmpty()) {
            for (Map.Entry<String, Object> entry : additionalClaims.entrySet()) {
                if (entry.getKey() != null && !entry.getKey().isBlank() && entry.getValue() != null) {
                    claims.put(entry.getKey().trim(), entry.getValue());
                }
            }
        }
        claims.put("sub", subjectId);
        return Collections.unmodifiableMap(claims);
    }

    private static void putIfNotNull(Map<String, Object> target, String key, Object value) {
        if (value != null) {
            target.put(key, value);
        }
    }

    /**
     * {@link OAuth2UserClaims} 流式构建器
     */
    public static final class Builder {
        private String subjectId;
        private String name;
        private String givenName;
        private String familyName;
        private String middleName;
        private String nickname;
        private String preferredUsername;
        private String profile;
        private String picture;
        private String website;
        private String gender;
        private String birthdate;
        private String zoneinfo;
        private String locale;
        private Long updatedAtEpochSeconds;
        private String email;
        private Boolean emailVerified;
        private String phoneNumber;
        private Boolean phoneNumberVerified;
        private Map<String, Object> address = new LinkedHashMap<>();
        private Map<String, Object> additionalClaims = new LinkedHashMap<>();

        private Builder() {
        }

        public Builder subjectId(String subjectId) {
            this.subjectId = subjectId;
            return this;
        }

        public Builder name(String name) {
            this.name = name;
            return this;
        }

        public Builder givenName(String givenName) {
            this.givenName = givenName;
            return this;
        }

        public Builder familyName(String familyName) {
            this.familyName = familyName;
            return this;
        }

        public Builder middleName(String middleName) {
            this.middleName = middleName;
            return this;
        }

        public Builder nickname(String nickname) {
            this.nickname = nickname;
            return this;
        }

        public Builder preferredUsername(String preferredUsername) {
            this.preferredUsername = preferredUsername;
            return this;
        }

        public Builder profile(String profile) {
            this.profile = profile;
            return this;
        }

        public Builder picture(String picture) {
            this.picture = picture;
            return this;
        }

        public Builder website(String website) {
            this.website = website;
            return this;
        }

        public Builder gender(String gender) {
            this.gender = gender;
            return this;
        }

        public Builder birthdate(String birthdate) {
            this.birthdate = birthdate;
            return this;
        }

        public Builder zoneinfo(String zoneinfo) {
            this.zoneinfo = zoneinfo;
            return this;
        }

        public Builder locale(String locale) {
            this.locale = locale;
            return this;
        }

        public Builder updatedAtEpochSeconds(Long updatedAtEpochSeconds) {
            this.updatedAtEpochSeconds = updatedAtEpochSeconds;
            return this;
        }

        public Builder updatedAt(Instant updatedAt) {
            this.updatedAtEpochSeconds = updatedAt != null ? updatedAt.getEpochSecond() : null;
            return this;
        }

        public Builder email(String email) {
            this.email = email;
            return this;
        }

        public Builder emailVerified(Boolean emailVerified) {
            this.emailVerified = emailVerified;
            return this;
        }

        public Builder phoneNumber(String phoneNumber) {
            this.phoneNumber = phoneNumber;
            return this;
        }

        public Builder phoneNumberVerified(Boolean phoneNumberVerified) {
            this.phoneNumberVerified = phoneNumberVerified;
            return this;
        }

        public Builder address(Map<String, Object> address) {
            this.address = address != null ? new LinkedHashMap<>(address) : new LinkedHashMap<>();
            return this;
        }

        public Builder additionalClaims(Map<String, Object> additionalClaims) {
            this.additionalClaims = additionalClaims != null
                    ? new LinkedHashMap<>(additionalClaims) : new LinkedHashMap<>();
            return this;
        }

        public OAuth2UserClaims build() {
            return new OAuth2UserClaims(this);
        }
    }
}
