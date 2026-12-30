package io.github.atengk.boot.core.audit;

import io.github.atengk.boot.core.annotation.SlowAlert;
import io.github.atengk.boot.core.aspect.SlowAlertAspect;
import io.github.atengk.boot.core.event.SlowAlertEvent;
import io.github.atengk.boot.core.pipeline.Pipeline;
import io.github.atengk.boot.core.pipeline.PipelineErrorHandler;
import io.github.atengk.boot.core.pipeline.PipelineResult;
import io.github.atengk.boot.core.pipeline.PipelineStage;
import io.github.atengk.boot.core.properties.SlowAlertProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 审计事件、SlowAlertAspect 全局入参开关/有界序列化脱敏及 PipelineErrorHandler 单元测试
 *
 * @author Ateng
 * @since 2026-12-25
 */
@DisplayName("审计事件、慢调用全局脱敏熔断与管道错误处理器测试")
class OperateLogEventTest {

    static class SlowService {
        @SlowAlert(threshold = 15, includeArgs = true, value = "支付对账任务")
        public String slowWithNestedSecret(Map<String, Object> payload, List<String> items) {
            try {
                Thread.sleep(25);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            return "ok";
        }
    }

    @Test
    @DisplayName("OperateLogEvent 强制校验非空模型，OperateLogModel 扩展字典空安全")
    void shouldValidateOperateLogEventAndModel() {
        assertThatThrownBy(() -> new OperateLogEvent(this, null))
                .isInstanceOf(IllegalArgumentException.class);

        OperateLogModel model = OperateLogModel.builder()
                .module("账务中心")
                .operateType(OperateTypeEnum.EXPORT)
                .status(0)
                .build();
        model.addExtra("tenant", "t-01");
        OperateLogEvent event = new OperateLogEvent(this, model);

        assertThat(event.getLogModel()).isSameAs(model);
        assertThat(model.isSuccess()).isTrue();
        assertThat(model.getExtra()).containsEntry("tenant", "t-01");
    }

    @Test
    @DisplayName("SlowAlertAspect 全局 includeArgs=false 作为强制总闸拦截注解开启，且开启时对嵌套敏感键与大集合做有界脱敏防 OOM")
    void shouldEnforceGlobalIncludeArgsKillSwitchAndBoundedDeepMasking() {
        // 1. 全局关闭 includeArgs=false 时，即使注解标注 includeArgs=true 也不得输出任何入参
        SlowAlertProperties killSwitchProps = new SlowAlertProperties();
        killSwitchProps.setDefaultThreshold(Duration.ofMillis(10));
        killSwitchProps.setIncludeArgs(false);
        killSwitchProps.setMaxArgsLength(120);

        List<SlowAlertEvent> blockedEvents = new ArrayList<>();
        SlowAlertAspect blockedAspect = new SlowAlertAspect(killSwitchProps, event -> {
            if (event instanceof SlowAlertEvent se) {
                blockedEvents.add(se);
            }
        });
        AspectJProxyFactory factory1 = new AspectJProxyFactory(new SlowService());
        factory1.addAspect(blockedAspect);
        SlowService proxy1 = factory1.getProxy();

        Map<String, Object> nested = new LinkedHashMap<>();
        nested.put("orderNo", "ORD-20261225-001");
        nested.put("nestedAuth", Map.of("accessToken", "tok-live-secret-999", "phone", "13800138000"));
        proxy1.slowWithNestedSecret(nested, List.of("a", "b"));

        assertThat(blockedEvents).hasSize(1);
        assertThat(blockedEvents.get(0).getArgsSummary()).isNullOrEmpty();

        // 2. 全局开启 includeArgs=true 时，深层敏感字段被掩码，大列表被有界截断
        SlowAlertProperties openProps = new SlowAlertProperties();
        openProps.setDefaultThreshold(Duration.ofMillis(10));
        openProps.setIncludeArgs(true);
        openProps.setMaxArgsLength(160);

        List<SlowAlertEvent> openEvents = new ArrayList<>();
        SlowAlertAspect openAspect = new SlowAlertAspect(openProps, event -> {
            if (event instanceof SlowAlertEvent se) {
                openEvents.add(se);
            }
        });
        AspectJProxyFactory factory2 = new AspectJProxyFactory(new SlowService());
        factory2.addAspect(openAspect);
        SlowService proxy2 = factory2.getProxy();

        List<String> bigList = new ArrayList<>();
        for (int i = 0; i < 500; i++) {
            bigList.add("item-" + i);
        }
        proxy2.slowWithNestedSecret(nested, bigList);

        assertThat(openEvents).hasSize(1);
        String summary = openEvents.get(0).getArgsSummary();
        assertThat(summary)
                .isNotBlank()
                .doesNotContain("tok-live-secret-999")
                .contains("******");
        assertThat(summary.length()).isLessThanOrEqualTo(160 + 25);
    }

    @Test
    @DisplayName("PipelineErrorHandler 精准捕获阶段未受检异常并阻断后续阶段执行")
    void shouldInvokePipelineErrorHandlerOnStageException() {
        AtomicReference<String> failedStageName = new AtomicReference<>();
        AtomicReference<Throwable> failedCause = new AtomicReference<>();
        List<String> executed = new ArrayList<>();

        PipelineErrorHandler<String> errorHandler = (stage, ctx, ex) -> {
            failedStageName.set(stage.getName());
            failedCause.set(ex);
        };

        Pipeline<String> pipeline = Pipeline.<String>builder()
                .addStage(PipelineStage.ofConsumer("风控预检", ctx -> executed.add("风控预检")))
                .addStage(PipelineStage.ofConsumer("库存扣减", ctx -> {
                    executed.add("库存扣减");
                    throw new IllegalStateException("库存锁超时");
                }))
                .addStage(PipelineStage.ofConsumer("生成账单", ctx -> executed.add("生成账单")))
                .setErrorHandler(errorHandler)
                .build();

        PipelineResult result = pipeline.execute("ORD-1001");
        assertThat(result.isSuccess()).isFalse();
        assertThat(result.isFailed()).isTrue();
        assertThat(result.getTerminatedStageName()).isEqualTo("库存扣减");
        assertThat(failedStageName.get()).isEqualTo("库存扣减");
        assertThat(failedCause.get()).isInstanceOf(IllegalStateException.class).hasMessage("库存锁超时");
        assertThat(executed).containsExactly("风控预检", "库存扣减");
    }
}
