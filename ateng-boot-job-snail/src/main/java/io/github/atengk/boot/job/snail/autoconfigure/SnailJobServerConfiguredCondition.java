package io.github.atengk.boot.job.snail.autoconfigure;

import io.github.atengk.boot.job.snail.support.SnailJobInternalSupport;
import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.util.StringUtils;

/**
 * SnailJob 远程服务端已配置探测条件
 *
 * <p>用于门控依赖真实服务端连接的组件（如 Logback 远程日志镜像追加器与健康探针），
 * 确保仅显式开启 {@code enabled=true} 但未配置任何服务端地址的脱网场景不产生外部探活或日志钩子副作用。</p>
 *
 * @author Ateng
 * @since 2026-12-06
 */
public class SnailJobServerConfiguredCondition extends SpringBootCondition {

    @Override
    public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
        Environment env = context.getEnvironment();
        Binder binder = Binder.get(env);

        String server = binder.bind("ateng.boot.job.snail.server", String.class).orElse(null);
        if (!SnailJobInternalSupport.parseServerNodes(server).isEmpty()) {
            return ConditionOutcome.match("Found valid ateng.boot.job.snail.server");
        }

        boolean nativeEnabled = Boolean.TRUE.equals(
                binder.bind("snail-job.enabled", Boolean.class).orElse(Boolean.FALSE));
        String nativeHost = binder.bind("snail-job.server.host", String.class).orElse(null);
        if (nativeEnabled && StringUtils.hasText(nativeHost)) {
            return ConditionOutcome.match("Found native snail-job.enabled=true and snail-job.server.host");
        }

        return ConditionOutcome.noMatch("No valid SnailJob server configured");
    }
}
