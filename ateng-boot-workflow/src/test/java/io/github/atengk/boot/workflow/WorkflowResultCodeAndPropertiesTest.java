package io.github.atengk.boot.workflow;

import io.github.atengk.boot.core.code.IResultCode;
import io.github.atengk.boot.workflow.exception.WorkflowException;
import io.github.atengk.boot.workflow.exception.WorkflowResultCode;
import io.github.atengk.boot.workflow.properties.WorkflowProperties;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 工作流错误码号段与强类型配置校验单元测试
 *
 * @author Ateng
 * @since 2026-12-14
 */
class WorkflowResultCodeAndPropertiesTest {

    @Test
    void resultCodesShouldOccupy65001RangeAndBeUnique() {
        Set<Integer> seen = new HashSet<>();
        for (WorkflowResultCode rc : WorkflowResultCode.values()) {
            assertThat((IResultCode) rc).isNotNull();
            assertThat(rc.getCode()).isBetween(65001, 65999);
            assertThat(rc.getMsg()).isNotBlank();
            assertThat(seen.add(rc.getCode())).isTrue();
        }
    }

    @Test
    void defaultPropertiesShouldValidateSuccessfully() {
        WorkflowProperties props = new WorkflowProperties();
        props.validate();
        assertThat(props.getTablePrefix()).isEqualTo("wf_");
        assertThat(props.getCondition().isSpelEnabled()).isFalse();
        assertThat(props.getMaxAutoSteps()).isEqualTo(64);
    }

    @Test
    void invalidTablePrefixOrNegativeDurationShouldFailFast() {
        WorkflowProperties invalidPrefix = new WorkflowProperties();
        invalidPrefix.setTablePrefix("WF-INVALID;");
        assertThatThrownBy(invalidPrefix::validate)
                .isInstanceOf(WorkflowException.class)
                .extracting(ex -> ((WorkflowException) ex).getCode())
                .isEqualTo(WorkflowResultCode.CONFIG_INVALID.getCode());

        WorkflowProperties invalidLock = new WorkflowProperties();
        invalidLock.getLock().setLeaseTime(Duration.ZERO);
        assertThatThrownBy(invalidLock::validate)
                .isInstanceOf(WorkflowException.class)
                .extracting(ex -> ((WorkflowException) ex).getCode())
                .isEqualTo(WorkflowResultCode.CONFIG_INVALID.getCode());
    }
}
