package io.github.atengk.boot.sample.flyway.config;

import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 同库模块局部 Callback 执行轨迹跟踪器
 * <p>
 * 刻意不实现 Flyway {@code Callback} 接口，防止被容器级 {@code ObjectProvider<Callback>}
 * 自动收集并广播污染平台主库；仅由 {@code FlywayModuleRegistration} 局部内联回调注入记录。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-02
 */
@Component
public class SampleModuleCallbackTracker {

    private final List<String> triggeredTables = new CopyOnWriteArrayList<>();

    /**
     * 记录局部回调触发时对应的历史表名
     *
     * @param historyTable 历史表名
     */
    public void recordTable(String historyTable) {
        if (StringUtils.hasText(historyTable)) {
            triggeredTables.add(historyTable.trim());
        }
    }

    /**
     * 获取已捕获的模块回调触发历史表只读清单
     *
     * @return 只读列表（永不为 null）
     */
    public List<String> getTriggeredTables() {
        return List.copyOf(triggeredTables);
    }
}
