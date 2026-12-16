package io.github.atengk.boot.ai.quota;

/**
 * AI 动态配额策略解析结果契约模型
 * <p>
 * 各维度阈值 {@code <= 0} 表示该维度不限制。
 * </p>
 *
 * @param tenantDailyRequests   租户单日调用次数上限
 * @param tenantDailyTokens     租户单日 Token 消耗上限
 * @param tenantMonthlyRequests 租户单月调用次数上限
 * @param tenantMonthlyTokens   租户单月 Token 消耗上限
 * @param modelDailyRequests    租户+模型单日调用次数上限
 * @param modelDailyTokens      租户+模型单日 Token 消耗上限
 * @param modelMonthlyRequests  租户+模型单月调用次数上限
 * @param modelMonthlyTokens    租户+模型单月 Token 消耗上限
 * @param userDailyRequests     租户+用户单日调用次数上限
 * @param userDailyTokens       租户+用户单日 Token 消耗上限
 * @param userMonthlyRequests   租户+用户单月调用次数上限
 * @param userMonthlyTokens     租户+用户单月 Token 消耗上限
 *
 * @author Ateng
 * @since 2026-12-16
 */
public record AiQuotaPolicy(
        long tenantDailyRequests,
        long tenantDailyTokens,
        long tenantMonthlyRequests,
        long tenantMonthlyTokens,
        long modelDailyRequests,
        long modelDailyTokens,
        long modelMonthlyRequests,
        long modelMonthlyTokens,
        long userDailyRequests,
        long userDailyTokens,
        long userMonthlyRequests,
        long userMonthlyTokens
) {

    public static AiQuotaPolicy empty() {
        return new AiQuotaPolicy(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
    }

    public static AiQuotaPolicy ofTenantDaily(long dailyRequests, long dailyTokens) {
        return new AiQuotaPolicy(dailyRequests, dailyTokens, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
    }

    public boolean hasAnyLimit() {
        return tenantDailyRequests > 0 || tenantDailyTokens > 0
                || tenantMonthlyRequests > 0 || tenantMonthlyTokens > 0
                || modelDailyRequests > 0 || modelDailyTokens > 0
                || modelMonthlyRequests > 0 || modelMonthlyTokens > 0
                || userDailyRequests > 0 || userDailyTokens > 0
                || userMonthlyRequests > 0 || userMonthlyTokens > 0;
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private long tenantDailyRequests;
        private long tenantDailyTokens;
        private long tenantMonthlyRequests;
        private long tenantMonthlyTokens;
        private long modelDailyRequests;
        private long modelDailyTokens;
        private long modelMonthlyRequests;
        private long modelMonthlyTokens;
        private long userDailyRequests;
        private long userDailyTokens;
        private long userMonthlyRequests;
        private long userMonthlyTokens;

        public Builder tenantDailyRequests(long v) { this.tenantDailyRequests = v; return this; }
        public Builder tenantDailyTokens(long v) { this.tenantDailyTokens = v; return this; }
        public Builder tenantMonthlyRequests(long v) { this.tenantMonthlyRequests = v; return this; }
        public Builder tenantMonthlyTokens(long v) { this.tenantMonthlyTokens = v; return this; }
        public Builder modelDailyRequests(long v) { this.modelDailyRequests = v; return this; }
        public Builder modelDailyTokens(long v) { this.modelDailyTokens = v; return this; }
        public Builder modelMonthlyRequests(long v) { this.modelMonthlyRequests = v; return this; }
        public Builder modelMonthlyTokens(long v) { this.modelMonthlyTokens = v; return this; }
        public Builder userDailyRequests(long v) { this.userDailyRequests = v; return this; }
        public Builder userDailyTokens(long v) { this.userDailyTokens = v; return this; }
        public Builder userMonthlyRequests(long v) { this.userMonthlyRequests = v; return this; }
        public Builder userMonthlyTokens(long v) { this.userMonthlyTokens = v; return this; }

        public AiQuotaPolicy build() {
            return new AiQuotaPolicy(
                    tenantDailyRequests, tenantDailyTokens, tenantMonthlyRequests, tenantMonthlyTokens,
                    modelDailyRequests, modelDailyTokens, modelMonthlyRequests, modelMonthlyTokens,
                    userDailyRequests, userDailyTokens, userMonthlyRequests, userMonthlyTokens
            );
        }
    }
}
