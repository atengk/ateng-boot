package io.github.atengk.boot.web.shutdown;

import io.github.atengk.boot.web.properties.WebProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.availability.ReadinessState;

import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * PreStopEndpoint Actuator 端点单元测试
 *
 * @author Ateng
 * @since 2026-10-18
 */
@DisplayName("PreStopEndpoint 单元测试")
class PreStopEndpointTest {

    @Test
    @DisplayName("测试 PreStopEndpoint 默认 GET 只读状态探测与 POST 触发幂等排空")
    void testPreStopEndpointOperations() {
        WebProperties.GracefulShutdownProperties properties = new WebProperties.GracefulShutdownProperties();
        properties.setDrainTimeout(Duration.ofMillis(10));

        AtengGracefulShutdownHandler handler = new AtengGracefulShutdownHandler(properties);
        PreStopEndpoint endpoint = new PreStopEndpoint(handler);

        // 默认 GET 仅只读查看当前状态
        Map<String, Object> getResult = endpoint.preStopGet();
        assertThat(getResult).isNotNull();
        assertThat(getResult.get("status")).isEqualTo(ReadinessState.ACCEPTING_TRAFFIC.name());
        assertThat(getResult.get("executed")).isEqualTo(false);

        // 首次 POST 正式触发排空
        Map<String, Object> firstPost = endpoint.preStopPost();
        assertThat(firstPost).isNotNull();
        assertThat(firstPost.get("status")).isEqualTo(ReadinessState.REFUSING_TRAFFIC.name());
        assertThat(firstPost.get("executed")).isEqualTo(true);

        // 再次 POST 触发幂等保护
        Map<String, Object> secondPost = endpoint.preStopPost();
        assertThat(secondPost).isNotNull();
        assertThat(secondPost.get("status")).isEqualTo(ReadinessState.REFUSING_TRAFFIC.name());
        assertThat(secondPost.get("executed")).isEqualTo(false);
    }
}
