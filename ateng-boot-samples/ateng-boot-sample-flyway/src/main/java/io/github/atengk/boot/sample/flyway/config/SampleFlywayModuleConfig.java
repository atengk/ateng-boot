package io.github.atengk.boot.sample.flyway.config;

import io.github.atengk.boot.flyway.spi.FlywayModuleRegistration;
import org.flywaydb.core.api.callback.Callback;
import org.flywaydb.core.api.callback.Context;
import org.flywaydb.core.api.callback.Event;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 同库可插拔模块迁移注册 SPI 示例配置
 *
 * @author Ateng
 * @since 2026-12-02
 */
@Configuration(proxyBeanMethods = false)
public class SampleFlywayModuleConfig {

    /**
     * 注册工作流（workflow）可插拔功能模块迁移描述符
     *
     * @param tracker 局部回调轨迹跟踪器
     * @return 工作流模块迁移注册对象
     */
    @Bean
    public FlywayModuleRegistration workflowFlywayModuleRegistration(SampleModuleCallbackTracker tracker) {
        return FlywayModuleRegistration.builder("workflow")
                .locations("classpath:db/migration/modules/workflow/{vendor}")
                .table("flyway_schema_history_workflow")
                .order(100)
                .callback(new Callback() {
                    @Override
                    public boolean supports(Event event, Context context) {
                        return event == Event.AFTER_MIGRATE;
                    }

                    @Override
                    public boolean canHandleInTransaction(Event event, Context context) {
                        return true;
                    }

                    @Override
                    public void handle(Event event, Context context) {
                        tracker.recordTable(context.getConfiguration().getTable());
                    }

                    @Override
                    public String getCallbackName() {
                        return "workflowLocalAfterMigrateCallback";
                    }
                })
                .build();
    }
}
