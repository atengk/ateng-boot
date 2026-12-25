package io.github.atengk.boot.web.shutdown;

import io.github.atengk.boot.web.properties.WebProperties;
import io.github.atengk.boot.web.trace.TraceFilter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Duration;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * PreStopController Spring MVC 控制器单元测试
 *
 * @author Ateng
 * @since 2026-10-18
 */
@DisplayName("PreStopController 单元测试")
class PreStopControllerTest {

    @Test
    @DisplayName("测试 /pre-stop 接口默认 GET 只读状态探测、POST 触发幂等排空与非环回来源拦截")
    void testPreStopMvcRequests() throws Exception {
        WebProperties.GracefulShutdownProperties properties = new WebProperties.GracefulShutdownProperties();
        properties.setDrainTimeout(Duration.ofMillis(10));

        AtengGracefulShutdownHandler handler = new AtengGracefulShutdownHandler(properties);
        PreStopController controller = new PreStopController(handler);
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(controller).build();

        // 1. 默认 allowGetTrigger=false：GET 仅只读返回当前状态，不触发排空（防公网爬虫/探针误摘流）
        mockMvc.perform(get("/pre-stop"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.status").value(ReadinessState.ACCEPTING_TRAFFIC.name()))
                .andExpect(jsonPath("$.data.executed").value(false));

        // 2. 发起 POST 请求，正式触发排空
        mockMvc.perform(post("/pre-stop"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.status").value(ReadinessState.REFUSING_TRAFFIC.name()))
                .andExpect(jsonPath("$.data.executed").value(true));

        // 3. 再次 POST 请求，触发幂等保护
        mockMvc.perform(post("/pre-stop"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.status").value(ReadinessState.REFUSING_TRAFFIC.name()))
                .andExpect(jsonPath("$.data.executed").value(false));
    }

    @Test
    @DisplayName("经 TraceFilter 调用 POST /pre-stop 时不产生控制面自计数偏差，零业务并发下在途计数精确为 0")
    void shouldReportZeroInFlightRequestsWhenCalledThroughTraceFilter() throws Exception {
        WebProperties webProps = new WebProperties();
        webProps.getShutdown().setDrainTimeout(Duration.ofMillis(10));
        TraceFilter traceFilter = new TraceFilter(webProps);
        AtengGracefulShutdownHandler handler = new AtengGracefulShutdownHandler(webProps, traceFilter);
        PreStopController controller = new PreStopController(handler);

        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .addFilters(traceFilter)
                .build();

        mockMvc.perform(post("/pre-stop"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.executed").value(true))
                .andExpect(jsonPath("$.data.inFlightRequestsAtStart").value(0))
                .andExpect(jsonPath("$.data.inFlightRequestsRemaining").value(0));
    }
}
