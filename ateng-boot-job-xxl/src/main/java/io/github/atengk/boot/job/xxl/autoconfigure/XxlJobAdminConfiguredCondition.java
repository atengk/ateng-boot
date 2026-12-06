package io.github.atengk.boot.job.xxl.autoconfigure;

import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.util.StringUtils;

/**
 * XXL-Job 调度中心通信地址已配置条件
 *
 * <p>用于统一门控强依赖远程调度中心的执行器、Logback 日志镜像、健康探针与 Actuator 端点，
 * 确保未配置 {@code ateng.boot.job.xxl.admin-addresses} 时实现统一旁路退让，避免产生假激活探针或空跑端点。</p>
 *
 * @author Ateng
 * @since 2026-12-07
 */
public class XxlJobAdminConfiguredCondition extends SpringBootCondition {

    @Override
    public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
        String adminAddresses = Binder.get(context.getEnvironment())
                .bind("ateng.boot.job.xxl.admin-addresses", String.class)
                .orElse(null);
        if (StringUtils.hasText(adminAddresses)) {
            return ConditionOutcome.match("Found valid ateng.boot.job.xxl.admin-addresses");
        }
        return ConditionOutcome.noMatch("No valid ateng.boot.job.xxl.admin-addresses configured");
    }
}
