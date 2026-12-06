package io.github.atengk.boot.job.xxl.autoconfigure;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.boot.context.properties.bind.BindResult;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.util.StringUtils;

/**
 * XXL-Job 自动装配激活探测条件
 *
 * <p>防止业务工程仅引入 Starter 依赖但未配置调度中心地址或显式开关时发生“假激活”副作用：
 * <ul>
 *     <li>若显式设置 {@code ateng.boot.job.xxl.enabled=false}，直接不匹配；</li>
 *     <li>若配置了有效 {@code ateng.boot.job.xxl.admin-addresses}，匹配全量激活；</li>
 *     <li>若显式绑定了 {@code ateng.boot.job.xxl.enabled=true}，匹配激活本地切面、模板与看门狗包装能力；</li>
 *     <li>零配置引入时静默全旁路退出，不挂载任何 Bean 与监控探针。</li>
 * </ul></p>
 *
 * @author Ateng
 * @since 2026-12-07
 */
public class XxlJobConfiguredCondition extends SpringBootCondition {

    private static final Logger log = LoggerFactory.getLogger(XxlJobConfiguredCondition.class);

    @Override
    public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
        Environment env = context.getEnvironment();
        Binder binder = Binder.get(env);

        BindResult<Boolean> enabledBind = binder.bind("ateng.boot.job.xxl.enabled", Boolean.class);
        if (enabledBind.isBound() && Boolean.FALSE.equals(enabledBind.get())) {
            return ConditionOutcome.noMatch("ateng.boot.job.xxl.enabled is false");
        }

        String adminAddresses = binder.bind("ateng.boot.job.xxl.admin-addresses", String.class).orElse(null);
        if (StringUtils.hasText(adminAddresses)) {
            return ConditionOutcome.match("Found valid ateng.boot.job.xxl.admin-addresses");
        }

        if (enabledBind.isBound() && Boolean.TRUE.equals(enabledBind.get())) {
            return ConditionOutcome.match("Found explicit ateng.boot.job.xxl.enabled=true");
        }

        log.debug("未检测到 XXL-Job 调度中心地址与显式启用开关，ateng-boot-job-xxl 自动装配已静默旁路跳过。");
        return ConditionOutcome.noMatch("No ateng.boot.job.xxl.admin-addresses or explicit enabled=true");
    }
}
