package io.github.atengk.boot.mybatisplus.plugin;

import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.handler.TableNameHandler;
import com.baomidou.mybatisplus.extension.plugins.inner.DynamicTableNameInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.InnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.OptimisticLockerInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import io.github.atengk.boot.mybatisplus.autoconfigure.AtengMybatisPlusAutoConfiguration;
import io.github.atengk.boot.mybatisplus.logicdelete.AtengLogicDeleteInnerInterceptor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link MybatisPlusInterceptorCustomizer} 与 {@link CompositeTableNameHandler} 向后兼容及共存扩展单元测试
 *
 * @author Ateng
 * @since 2026-12-14
 */
@DisplayName("MyBatis-Plus 拦截器定制点与动态表名聚合测试")
class MybatisPlusInterceptorCustomizationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AtengMybatisPlusAutoConfiguration.class));

    @Test
    @DisplayName("缺省无 TableNameHandler/DynamicTableName 时保持原有 4 个默认拦截器不变")
    void shouldPreserveExactDefaultFourInterceptorsWhenNoDynamicHandlerPresent() {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            MybatisPlusInterceptor interceptor = context.getBean(MybatisPlusInterceptor.class);
            List<InnerInterceptor> list = interceptor.getInterceptors();
            assertThat(list).hasSize(4);
            assertThat(list.get(0)).isInstanceOf(AtengLogicDeleteInnerInterceptor.class);
            assertThat(list.get(1)).isInstanceOf(PaginationInnerInterceptor.class);
            assertThat(list.get(3)).isInstanceOf(OptimisticLockerInnerInterceptor.class);
        });
    }

    @Test
    @DisplayName("多个有序 TableNameHandler 自动通过 CompositeTableNameHandler 聚合且互不覆盖")
    void shouldComposeMultipleOrderedTableNameHandlersWithoutOverwriting() {
        contextRunner.withUserConfiguration(MultipleHandlersConfig.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    MybatisPlusInterceptor interceptor = context.getBean(MybatisPlusInterceptor.class);
                    DynamicTableNameInnerInterceptor dynamic = findDynamicInterceptor(interceptor);
                    assertThat(dynamic).isNotNull();
                    assertThat(dynamic.getTableNameHandler()).isInstanceOf(CompositeTableNameHandler.class);

                    CompositeTableNameHandler composite = (CompositeTableNameHandler) dynamic.getTableNameHandler();
                    assertThat(composite.getDelegates()).hasSize(2);

                    String rewritten = dynamic.changeTable("SELECT * FROM wf_task t JOIN biz_order o ON t.id = o.id");
                    assertThat(rewritten).contains("oa_task").contains("biz_order_2026");
                    assertThat(rewritten).doesNotContain("wf_task");
                });
    }

    @Test
    @DisplayName("宿主 DynamicTableNameInnerInterceptor 与新增 TableNameHandler 共存并保留原有 Hook")
    void shouldMergeHostDynamicTableNameInterceptorWithModuleTableNameHandlersAndPreserveHook() {
        Runnable hook = () -> {
        };
        DynamicTableNameInnerInterceptor hostDynamic = new DynamicTableNameInnerInterceptor(
                (sql, tableName) -> "biz_user".equalsIgnoreCase(tableName) ? "biz_user_shard_1" : tableName
        );
        hostDynamic.setHook(hook);

        contextRunner
                .withBean("hostDynamicTableNameInnerInterceptor", DynamicTableNameInnerInterceptor.class, () -> hostDynamic)
                .withBean("workflowTableNameHandler", TableNameHandler.class,
                        () -> (sql, tableName) -> "wf_instance".equalsIgnoreCase(tableName) ? "custom_instance" : tableName)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    MybatisPlusInterceptor interceptor = context.getBean(MybatisPlusInterceptor.class);
                    DynamicTableNameInnerInterceptor dynamic = findDynamicInterceptor(interceptor);
                    assertThat(dynamic).isNotNull();
                    assertThat(dynamic.getHook()).isSameAs(hook);

                    String rewritten = dynamic.changeTable("SELECT * FROM wf_instance JOIN biz_user");
                    assertThat(rewritten).contains("custom_instance").contains("biz_user_shard_1");
                });
    }

    @Test
    @DisplayName("有序 MybatisPlusInterceptorCustomizer 应按优先级依次生效")
    void shouldApplyOrderedInterceptorCustomizers() {
        List<String> executedOrder = new ArrayList<>();
        contextRunner
                .withBean("secondCustomizer", MybatisPlusInterceptorCustomizer.class, () -> {
                    MybatisPlusInterceptorCustomizer c = interceptor -> executedOrder.add("second");
                    return c;
                })
                .withUserConfiguration(OrderedCustomizerConfig.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    MybatisPlusInterceptor interceptor = context.getBean(MybatisPlusInterceptor.class);
                    assertThat(interceptor.getInterceptors()).hasSizeGreaterThan(4);
                    assertThat(context.getBean(OrderedCustomizerConfig.class).calls).containsExactly("first");
                    assertThat(executedOrder).containsExactly("second");
                });
    }

    private static DynamicTableNameInnerInterceptor findDynamicInterceptor(MybatisPlusInterceptor interceptor) {
        return interceptor.getInterceptors().stream()
                .filter(DynamicTableNameInnerInterceptor.class::isInstance)
                .map(DynamicTableNameInnerInterceptor.class::cast)
                .findFirst()
                .orElse(null);
    }

    @Configuration(proxyBeanMethods = false)
    static class MultipleHandlersConfig {

        @Bean
        @Order(1)
        TableNameHandler workflowHandler() {
            return (sql, tableName) -> "wf_task".equalsIgnoreCase(tableName) ? "oa_task" : tableName;
        }

        @Bean
        @Order(2)
        TableNameHandler businessHandler() {
            return (sql, tableName) -> "biz_order".equalsIgnoreCase(tableName) ? "biz_order_2026" : tableName;
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class OrderedCustomizerConfig {

        final List<String> calls = new ArrayList<>();

        @Bean
        @Order(1)
        MybatisPlusInterceptorCustomizer firstCustomizer() {
            return interceptor -> {
                calls.add("first");
                interceptor.addInnerInterceptor(new InnerInterceptor() {
                });
            };
        }
    }
}
