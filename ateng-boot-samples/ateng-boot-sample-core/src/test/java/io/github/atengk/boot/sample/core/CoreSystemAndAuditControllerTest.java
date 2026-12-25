package io.github.atengk.boot.sample.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.core.audit.OperateTypeEnum;
import io.github.atengk.boot.core.util.FileUtil;
import io.github.atengk.boot.sample.core.dto.AuditAndDiagnoseRequest;
import io.github.atengk.boot.sample.core.dto.SlowAlertAndFileRequest;
import io.github.atengk.boot.sample.core.dto.SlowAlertSampleRequest;
import io.github.atengk.boot.sample.core.listener.SampleAuditEventListener;
import io.github.atengk.boot.sample.core.listener.SampleSlowAlertEventListener;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Core 系统基线防卫、网络探测、慢方法告警与审计诊断端到端 HTTP 集成测试
 * 覆盖 CoreSystemAndAuditController 全部 3 个对外接口契约、CIDR 匹配、@SlowAlert 耗时拦截、临时文件安全治理与审计事件流转
 *
 * @author Ateng
 * @since 2026-11-07
 */
@SpringBootTest
@AutoConfigureMockMvc
@DisplayName("Core 系统基线与运维诊断端到端集成测试")
class CoreSystemAndAuditControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private SampleAuditEventListener auditEventListener;

    @Autowired
    private SampleSlowAlertEventListener slowAlertEventListener;

    @org.junit.jupiter.api.BeforeEach
    void setUp() {
        auditEventListener.reset();
        slowAlertEventListener.reset();
    }

    @AfterEach
    void tearDown() {
        auditEventListener.reset();
        slowAlertEventListener.reset();
        Path tempDir = FileUtil.getAppTempDirectory("sample-core");
        FileUtil.cleanDirectorySafely(tempDir);
    }

    @Test
    @DisplayName("测试系统环境基线防卫与网络探测 (时区、编码、Headless、超时、物理IPv4、CIDR与IPv6清洗)")
    void testGetBaselineAndNet_Success() throws Exception {
        mockMvc.perform(get("/sample/core/system/baseline-and-net")
                        .param("clientIp", "192.168.1.188:8443")
                        .param("cidrPattern", "192.168.1.0/24"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code", is(200)))
                .andExpect(jsonPath("$.success", is(true)))
                .andExpect(jsonPath("$.data.timezone", is("Asia/Shanghai")))
                .andExpect(jsonPath("$.data.headless", is(true)))
                .andExpect(jsonPath("$.data.connectTimeout", is("10000")))
                .andExpect(jsonPath("$.data.readTimeout", is("10000")))
                .andExpect(jsonPath("$.data.physicalIpv4", notNullValue()))
                .andExpect(jsonPath("$.data.usablePort", notNullValue()))
                .andExpect(jsonPath("$.data.rawClientIp", is("192.168.1.188:8443")))
                .andExpect(jsonPath("$.data.cleanedClientIp", is("192.168.1.188")))
                .andExpect(jsonPath("$.data.cidrMatched", is(true)))
                .andExpect(jsonPath("$.data.ipv6Cleaned", is("fe80::1")))
                .andExpect(jsonPath("$.data.ipv6CidrMatched", is(true)));
    }

    @Test
    @DisplayName("测试慢方法告警、安全文件名清洗与受管临时目录治理 (验证零磁盘残留)")
    void testExecuteSlowAlertAndFile_Success() throws Exception {
        SlowAlertAndFileRequest request = SlowAlertAndFileRequest.builder()
                .taskId("bench-task-999")
                .secretToken("secretToken-ABC-123456")
                .filename("../../malicious/path/export-audit.txt")
                .content("Ateng-Boot 2026 Core Baseline Audit File Content")
                .maxReadBytes(512)
                .build();

        mockMvc.perform(post("/sample/core/system/slow-alert-and-file")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code", is(200)))
                .andExpect(jsonPath("$.success", is(true)))
                .andExpect(jsonPath("$.data.taskId", is("bench-task-999")))
                .andExpect(jsonPath("$.data.slowMethodCostMillis", notNullValue()))
                .andExpect(jsonPath("$.data.originalFilename", is("../../malicious/path/export-audit.txt")))
                .andExpect(jsonPath("$.data.cleanedFilename", is("export-audit.txt")))
                .andExpect(jsonPath("$.data.readContent", is("Ateng-Boot 2026 Core Baseline Audit File Content")))
                .andExpect(jsonPath("$.data.readByteCount", is(48)))
                .andExpect(jsonPath("$.data.cleanedFileCount", greaterThanOrEqualTo(1)))
                .andExpect(jsonPath("$.data.fileExistedBeforeClean", is(true)))
                .andExpect(jsonPath("$.data.fileDestroyedAfterClean", is(true)))
                .andExpect(jsonPath("$.data.safeResolvedPath", notNullValue()))
                .andExpect(jsonPath("$.data.junkFileDetected", is(false)))
                .andExpect(jsonPath("$.data.junkFilteredCount", is(3)))
                .andExpect(jsonPath("$.data.stopWatchReport", containsString("1.慢调用方法执行与脱敏告警")))
                .andExpect(jsonPath("$.data.stopWatchReport", containsString("4.受管临时目录确定性清理")));

        // 强断言：物理磁盘临时文件已彻底销毁，零残留；且经由 Spring 代理成功触发 @SlowAlert 事件发布
        Path appTempDir = FileUtil.getAppTempDirectory("sample-core");
        Path cleanedFilePath = appTempDir.resolve("export-audit.txt");
        assertThat(Files.exists(cleanedFilePath)).isFalse();
        assertThat(slowAlertEventListener.getEventCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("测试宿主系统垃圾与隐性文件治理 (.DS_Store精准拦截与过滤)")
    void testExecuteSlowAlertAndFile_WithJunkFile() throws Exception {
        SlowAlertAndFileRequest request = SlowAlertAndFileRequest.builder()
                .taskId("junk-check-001")
                .secretToken("secret-xyz")
                .filename(".DS_Store")
                .content("Mock DS Store Content")
                .maxReadBytes(128)
                .build();

        mockMvc.perform(post("/sample/core/system/slow-alert-and-file")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code", is(200)))
                .andExpect(jsonPath("$.success", is(true)))
                .andExpect(jsonPath("$.data.junkFileDetected", is(true)))
                .andExpect(jsonPath("$.data.junkFilteredCount", is(3)));
    }

    @Test
    @DisplayName("测试慢方法与文件治理入参 JSR-303 格式校验快速失败")
    void testExecuteSlowAlertAndFile_ValidationFailure() throws Exception {
        SlowAlertAndFileRequest invalidRequest = SlowAlertAndFileRequest.builder()
                .taskId("")
                .secretToken("")
                .filename("")
                .content("")
                .maxReadBytes(0)
                .build();

        mockMvc.perform(post("/sample/core/system/slow-alert-and-file")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(invalidRequest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code", is(400)))
                .andExpect(jsonPath("$.success", is(false)));
    }

    @Test
    @DisplayName("测试结构化操作与 DML SQL 审计、事件消费与异常深度因果追溯")
    void testExecuteAuditAndDiagnose_DmlSqlAndException() throws Exception {
        AuditAndDiagnoseRequest request = AuditAndDiagnoseRequest.builder()
                .module("系统基线管理")
                .operateType(OperateTypeEnum.INSERT)
                .description("新增系统参数配置")
                .sql("INSERT INTO sys_config (config_key, config_value) VALUES ('sys.timeout', '30s')")
                .errorMessage("底层数据库连接池耗尽拒绝连接")
                .build();

        mockMvc.perform(post("/sample/core/system/audit-and-diagnose")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code", is(200)))
                .andExpect(jsonPath("$.success", is(true)))
                .andExpect(jsonPath("$.data.traceId", notNullValue()))
                .andExpect(jsonPath("$.data.operateLog.module", is("系统基线管理")))
                .andExpect(jsonPath("$.data.operateLog.operateType", is("INSERT")))
                .andExpect(jsonPath("$.data.eventConsumedCount", greaterThanOrEqualTo(1)))
                .andExpect(jsonPath("$.data.consumedEventModel.module", is("系统基线管理")))
                .andExpect(jsonPath("$.data.sqlLog.sqlType", is("INSERT")))
                .andExpect(jsonPath("$.data.dml", is(true)))
                .andExpect(jsonPath("$.data.query", is(false)))
                .andExpect(jsonPath("$.data.rootCauseClass", is("java.lang.IllegalStateException")))
                .andExpect(jsonPath("$.data.rootCauseMessage", is("底层数据库连接池耗尽拒绝连接")))
                .andExpect(jsonPath("$.data.truncatedStackTrace", containsString("底层数据库连接池耗尽拒绝连接")))
                .andExpect(jsonPath("$.data.stackTruncated", is(true)));

        // 强断言：验证事件监听器确实消费到了相同的审计事件
        assertThat(auditEventListener.getEventCount()).isGreaterThanOrEqualTo(1);
        assertThat(auditEventListener.getLastReceivedModel()).isNotNull();
        assertThat(auditEventListener.getLastReceivedModel().getModule()).isEqualTo("系统基线管理");
    }

    @Test
    @DisplayName("测试只读 SELECT SQL 审计识别与状态判定")
    void testExecuteAuditAndDiagnose_SelectSql() throws Exception {
        AuditAndDiagnoseRequest request = AuditAndDiagnoseRequest.builder()
                .module("用户审计中心")
                .operateType(OperateTypeEnum.QUERY)
                .description("查询系统用户详情")
                .sql("SELECT * FROM t_user WHERE id = 1001 AND status = 1")
                .errorMessage("模拟只读查询超时")
                .build();

        mockMvc.perform(post("/sample/core/system/audit-and-diagnose")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code", is(200)))
                .andExpect(jsonPath("$.success", is(true)))
                .andExpect(jsonPath("$.data.sqlLog.sqlType", is("SELECT")))
                .andExpect(jsonPath("$.data.dml", is(false)))
                .andExpect(jsonPath("$.data.query", is(true)));
    }

    @Test
    @DisplayName("测试 OperateTypeEnum 枚举选项下发以及数字/字符串编码绑定与非法值拦截")
    void testOperateTypeEnumOptionsAndBinding() throws Exception {
        // 1. 查询通用操作审计动作类型选项列表（11 项：0=其他 至 10=清空）
        mockMvc.perform(get("/sample/core/system/audit-operate-types"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code", is(200)))
                .andExpect(jsonPath("$.success", is(true)))
                .andExpect(jsonPath("$.data.length()", is(11)))
                .andExpect(jsonPath("$.data[0].code", is(0)))
                .andExpect(jsonPath("$.data[0].label", is("其他")))
                .andExpect(jsonPath("$.data[1].code", is(1)))
                .andExpect(jsonPath("$.data[1].label", is("新增")))
                .andExpect(jsonPath("$.data[10].code", is(10)))
                .andExpect(jsonPath("$.data[10].label", is("清空")));

        // 2. 数字编码、字符串编码与小写枚举常量名入参反序列化（序列化出参保持常量名字符串）
        String numericPayload = """
                {
                    "module": "审计中心",
                    "operateType": 10,
                    "description": "清空过期日志",
                    "sql": "DELETE FROM sys_log WHERE created_at < '2026-01-01'",
                    "errorMessage": "模拟归档异常"
                }
                """;
        mockMvc.perform(post("/sample/core/system/audit-and-diagnose")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(numericPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code", is(200)))
                .andExpect(jsonPath("$.data.operateLog.operateType", is("CLEAN")));

        String stringCodePayload = """
                {
                    "module": "审计中心",
                    "operateType": "1",
                    "description": "字符串编码新增",
                    "sql": "INSERT INTO sys_log VALUES (1)",
                    "errorMessage": "模拟写入异常"
                }
                """;
        mockMvc.perform(post("/sample/core/system/audit-and-diagnose")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(stringCodePayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code", is(200)))
                .andExpect(jsonPath("$.data.operateLog.operateType", is("INSERT")));

        String lowerNamePayload = """
                {
                    "module": "审计中心",
                    "operateType": "query",
                    "description": "小写常量名查询",
                    "sql": "SELECT 1 FROM sys_log",
                    "errorMessage": "模拟查询异常"
                }
                """;
        mockMvc.perform(post("/sample/core/system/audit-and-diagnose")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(lowerNamePayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code", is(200)))
                .andExpect(jsonPath("$.data.operateLog.operateType", is("QUERY")));

        // 3. 非法枚举编码在 Web HTTP 边界触发 BaseEnumDeserializer Fail-Fast 拦截返回 400
        String invalidPayload = """
                {
                    "module": "审计中心",
                    "operateType": 999,
                    "description": "非法操作类型",
                    "sql": "SELECT 1",
                    "errorMessage": "异常"
                }
                """;
        mockMvc.perform(post("/sample/core/system/audit-and-diagnose")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(invalidPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code", is(400)))
                .andExpect(jsonPath("$.success", is(false)));
    }

    @Test
    @DisplayName("测试慢调用领域事件 SlowAlertEvent 消费与启动期慢 Bean 诊断闭环接口")
    void testExecuteSlowAlert_Success() throws Exception {
        SlowAlertSampleRequest request = SlowAlertSampleRequest.builder()
                .taskId("http-slow-950")
                .secretToken("raw-secret-950")
                .build();

        mockMvc.perform(post("/sample/core/system/slow-alert")
                        .header("X-Trace-Id", "trace-http-950")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code", is(200)))
                .andExpect(jsonPath("$.success", is(true)))
                .andExpect(jsonPath("$.data.taskId", is("http-slow-950")))
                .andExpect(jsonPath("$.data.eventConsumedCount", is(1)))
                .andExpect(jsonPath("$.data.className", containsString("CoreSystemScenarioService")))
                .andExpect(jsonPath("$.data.methodName", is("processSlowComputation")))
                .andExpect(jsonPath("$.data.elapsedMs", notNullValue()))
                .andExpect(jsonPath("$.data.thresholdMs", notNullValue()))
                .andExpect(jsonPath("$.data.argsSummary", containsString("******")))
                .andExpect(jsonPath("$.data.traceId", notNullValue()))
                .andExpect(jsonPath("$.data.occurredAt", notNullValue()))
                .andExpect(jsonPath("$.data.slowBeanDiagnosticEnabled", is(true)))
                .andExpect(jsonPath("$.data.recordedSlowBeanCount", greaterThanOrEqualTo(0)))
                .andExpect(jsonPath("$.data.recordedSlowBeans").isArray());

        assertThat(slowAlertEventListener.getEventCount()).isEqualTo(1);
        assertThat(slowAlertEventListener.getLastEvent()).isNotNull();
        assertThat(slowAlertEventListener.getLastEvent().getElapsedMs()).isGreaterThanOrEqualTo(30L);
        assertThat(slowAlertEventListener.getLastEvent().getThresholdMs()).isEqualTo(30L);
        assertThat(slowAlertEventListener.getLastEvent().getArgsSummary()).doesNotContain("raw-secret-950");
    }

    @Test
    @DisplayName("测试慢调用诊断接口 JSR-303 参数校验快速失败")
    void testExecuteSlowAlert_ValidationFailure() throws Exception {
        SlowAlertSampleRequest invalidRequest = SlowAlertSampleRequest.builder()
                .taskId("")
                .secretToken("")
                .build();

        mockMvc.perform(post("/sample/core/system/slow-alert")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(invalidRequest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code", is(400)))
                .andExpect(jsonPath("$.success", is(false)));

        assertThat(slowAlertEventListener.getEventCount()).isZero();
    }

    @Test
    @DisplayName("测试 UserAgentUtil 轻量零依赖客户端 User-Agent 解析与防注入净化端点")
    void testParseUserAgent_Success() throws Exception {
        String chromeUa = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36";
        mockMvc.perform(get("/sample/core/system/user-agent")
                        .header("User-Agent", chromeUa))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code", is(200)))
                .andExpect(jsonPath("$.data.browser", is("Chrome")))
                .andExpect(jsonPath("$.data.browserVersion", is("126.0.0.0")))
                .andExpect(jsonPath("$.data.os", is("Windows")))
                .andExpect(jsonPath("$.data.deviceType", is("Desktop")))
                .andExpect(jsonPath("$.data.mobile", is(false)));

        String iphoneUa = "Mozilla/5.0 (iPhone; CPU iPhone OS 17_5 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Mobile/15E148 Safari/604.1";
        mockMvc.perform(get("/sample/core/system/user-agent")
                        .param("ua", iphoneUa))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code", is(200)))
                .andExpect(jsonPath("$.data.browser", is("Safari")))
                .andExpect(jsonPath("$.data.os", is("iOS")))
                .andExpect(jsonPath("$.data.mobile", is(true)));
    }

    @Test
    @DisplayName("测试 VersionUtil 框架与运行库真实版本号双级解析端点")
    void testGetFrameworkVersion_Success() throws Exception {
        mockMvc.perform(get("/sample/core/system/framework-version"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code", is(200)))
                .andExpect(jsonPath("$.success", is(true)))
                .andExpect(jsonPath("$.data.coreVersion", notNullValue()))
                .andExpect(jsonPath("$.data.springBootVersion", is("3.3.13")))
                .andExpect(jsonPath("$.data.jacksonVersion", notNullValue()));
    }

    @Test
    @DisplayName("测试 NetUtil 出站 SSRF 内网、云元数据、IPv4-mapped IPv6 与公网判定端点")
    void testCheckSsrfAddress_Success() throws Exception {
        // 1. 默认云元数据地址 169.254.169.254 -> 拦截
        mockMvc.perform(get("/sample/core/system/ssrf-address-check"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code", is(200)))
                .andExpect(jsonPath("$.success", is(true)))
                .andExpect(jsonPath("$.data.targetAddress", is("169.254.169.254")))
                .andExpect(jsonPath("$.data.internalOrReserved", is(true)))
                .andExpect(jsonPath("$.data.publicAddress", is(false)))
                .andExpect(jsonPath("$.data.probeMatrix['::ffff:127.0.0.1']", is(true)))
                .andExpect(jsonPath("$.data.probeMatrix['8.8.8.8']", is(false)))
                .andExpect(jsonPath("$.data.tieredPolicyCheck.metadataOrSpecialReserved", is(true)))
                .andExpect(jsonPath("$.data.tieredPolicyCheck.privateNetwork", is(false)));

        // 2. IPv4-mapped IPv6 回环映射地址 -> 拦截
        mockMvc.perform(get("/sample/core/system/ssrf-address-check")
                        .param("address", "::ffff:127.0.0.1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code", is(200)))
                .andExpect(jsonPath("$.data.internalOrReserved", is(true)))
                .andExpect(jsonPath("$.data.publicAddress", is(false)));

        // 3. 公网单播地址 -> 放行
        mockMvc.perform(get("/sample/core/system/ssrf-address-check")
                        .param("address", "8.8.8.8"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code", is(200)))
                .andExpect(jsonPath("$.data.internalOrReserved", is(false)))
                .andExpect(jsonPath("$.data.publicAddress", is(true)));
    }
}
