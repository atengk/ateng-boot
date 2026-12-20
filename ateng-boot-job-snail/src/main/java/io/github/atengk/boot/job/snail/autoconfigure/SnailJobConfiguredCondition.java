package io.github.atengk.boot.job.snail.autoconfigure;

import io.github.atengk.boot.job.snail.support.SnailJobInternalSupport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.boot.context.properties.bind.BindResult;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * SnailJob 双擎自动装配激活探测条件
 *
 * <p>防止业务工程仅引入 Starter 依赖但未配置任何服务端地址与启用开关时发生“假激活”副作用：
 * <ul>
 *     <li>若 {@code ateng.boot.job.snail.enabled=false}，直接不匹配；</li>
 *     <li>若配置了有效 {@code ateng.boot.job.snail.server} 或原生 {@code snail-job.enabled=true}，匹配激活；</li>
 *     <li>若业务或离线单测显式绑定了 {@code ateng.boot.job.snail.enabled=true}，匹配激活本地包装能力；</li>
 *     <li>零配置引入时静默旁路退让，避免无意义挂载或干扰容器健康探针。</li>
 * </ul></p>
 *
 * @author Ateng
 * @since 2026-12-06
 */
public class SnailJobConfiguredCondition extends SpringBootCondition {

    private static final Logger log = LoggerFactory.getLogger(SnailJobConfiguredCondition.class);

    @Override
    public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
        Environment env = context.getEnvironment();
        Binder binder = Binder.get(env);

        BindResult<Boolean> enabledBind = binder.bind("ateng.boot.job.snail.enabled", Boolean.class);
        if (enabledBind.isBound() && Boolean.FALSE.equals(enabledBind.get())) {
            return ConditionOutcome.noMatch("ateng.boot.job.snail.enabled is false");
        }

        String server = binder.bind("ateng.boot.job.snail.server", String.class).orElse(null);
        if (!SnailJobInternalSupport.parseServerNodes(server).isEmpty()) {
            return ConditionOutcome.match("Found valid ateng.boot.job.snail.server");
        }

        boolean nativeEnabled = Boolean.TRUE.equals(
                binder.bind("snail-job.enabled", Boolean.class).orElse(Boolean.FALSE));
        if (nativeEnabled) {
            return ConditionOutcome.match("Found native snail-job.enabled=true");
        }

        if (enabledBind.isBound() && Boolean.TRUE.equals(enabledBind.get())) {
            return ConditionOutcome.match("Found explicit ateng.boot.job.snail.enabled=true");
        }

        log.debug("未检测到 SnailJob 服务端地址与显式启用配置，ateng-boot-job-snail 自动装配已静默旁路跳过。");
        return ConditionOutcome.noMatch("No ateng.boot.job.snail.server, native snail-job.enabled, or explicit enabled=true");
    }
}
