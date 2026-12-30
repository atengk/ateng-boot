package io.github.atengk.boot.sample.storage;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.sample.storage.config.SampleStorageTestS3Config;
import io.github.atengk.boot.sample.storage.service.S3StorageScenarioService;
import io.github.atengk.boot.storage.exception.StorageException;
import io.github.atengk.boot.storage.exception.StorageResultCode;
import io.github.atengk.boot.storage.model.PresignedUrl;
import io.github.atengk.boot.storage.model.StorageObject;
import io.github.atengk.boot.storage.template.StorageTemplate;
import io.github.atengk.boot.storage.util.StorageHashUtil;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 云原生 S3 样例工程双模自适应端到端集成测试
 * 遵循 ADR-0028 与 ADR-0061 规范，实现单测试套件双模自适应架构：
 * 1. 默认/CI 模式 (!local profile)：自动装配 MockS3StorageDriver 内存桩，100% 离线秒级通过
 * 2. Local 真实模式 (local profile)：Mock 桩自动失效，直连物理 S3/RustFS 真实服务进行全真读写与清理断言
 *
 * @author Ateng
 * @since 2026-10-28
 */
@Slf4j
@SpringBootTest
@AutoConfigureMockMvc
@Import(SampleStorageTestS3Config.class)
@DisplayName("ateng-boot-sample-storage S3 样例双模自适应集成测试")
class SampleS3DualModeIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private S3StorageScenarioService scenarioService;

    @Autowired
    private StorageTemplate storageTemplate;

    @Autowired
    private Environment environment;

    private final Set<String> createdPaths = ConcurrentHashMap.newKeySet();

    @BeforeEach
    void setUp() {
        boolean isLocal = Arrays.asList(environment.getActiveProfiles()).contains("local");
        log.info(">>> S3 集成测试启动，当前运行模式: [{}]", isLocal ? "REAL_RUSTFS_PHYSICAL" : "OFFLINE_MOCK_CI");
    }

    @AfterEach
    void tearDown() {
        // 确定性资源清理铁律：清理本次测试产生的全部临时对象，防止脏数据累积
        for (String path : createdPaths) {
            try {
                scenarioService.deleteObject(path);
                log.debug("成功清理测试对象: {}", path);
            } catch (Exception e) {
                log.warn("清理测试对象失败 [{}]: {}", path, e.getMessage());
            }
        }
        createdPaths.clear();
    }

    @Test
    @DisplayName("场景 1：未知流长自适应流式分片上传（双阶缓冲防 OOM）")
    void testUploadAdaptiveStream_ShouldSucceed() throws Exception {
        String path = "test-s3/adaptive-stream-" + System.currentTimeMillis() + ".txt";
        createdPaths.add(path);

        String content = "2026年度经营大报表实时动态生成流数据（未知流长双阶缓冲防OOM）";
        byte[] payload = content.getBytes(StandardCharsets.UTF_8);

        mockMvc.perform(post("/sample/storage/transfer/upload-adaptive")
                        .param("path", path)
                        .param("content", content)
                        .param("contentType", "text/plain")
                        .param("source", "s3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.path").value(path))
                .andExpect(jsonPath("$.data.size").value(payload.length));

        StorageObject details = scenarioService.getObjectDetails(path);
        assertThat(details).isNotNull();
        assertThat(details.getPath()).isEqualTo(path);
        assertThat(details.getSize()).isEqualTo((long) payload.length);
    }

    @Test
    @DisplayName("场景 2：公共读权限直传与永久直接访问链接 (getUrl)")
    void testPublicReadAndPermanentPublicUrl_ShouldSucceed() throws Exception {
        String path = "test-s3/public-direct-" + System.currentTimeMillis() + ".html";
        createdPaths.add(path);

        byte[] payload = "<html><body><h1>Public Read Direct Link</h1></body></html>".getBytes(StandardCharsets.UTF_8);
        ByteArrayInputStream in = new ByteArrayInputStream(payload);

        StorageObject result = scenarioService.uploadPublicRead(path, in, "text/html", payload.length);
        assertThat(result).isNotNull();
        assertThat(result.getPath()).isEqualTo(path);

        // 验证通过 StoragePresignedController 获取永久直接访问 URL
        MvcResult mvcResult = mockMvc.perform(get("/sample/storage/presigned/public-url")
                        .param("path", path)
                        .param("source", "s3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").isNotEmpty())
                .andReturn();

        String permanentUrl = objectMapper.readTree(mvcResult.getResponse().getContentAsString()).get("data").asText();
        log.info("获取到的永久直接访问 URL: {}", permanentUrl);

        assertThat(permanentUrl).isNotBlank();
        assertThat(permanentUrl).contains(path);
        // 强断言：永久直链不得包含临时签名字段
        assertThat(permanentUrl).doesNotContain("X-Amz-Signature");
        assertThat(permanentUrl).doesNotContain("X-Amz-Expires");
    }

    @Test
    @DisplayName("场景 3：分段切片字节范围读取 (Byte-Range Read)")
    void testByteRangePartialDownload_ShouldSucceed() throws Exception {
        String path = "test-s3/range-data-" + System.currentTimeMillis() + ".dat";
        createdPaths.add(path);

        // 构造有序测试数据: 0123456789abcdefghijklmnopqrstuvwxyz
        String content = "0123456789abcdefghijklmnopqrstuvwxyz";
        byte[] payload = content.getBytes(StandardCharsets.UTF_8);

        scenarioService.uploadAdaptiveStream(path, new ByteArrayInputStream(payload), "text/plain");

        // 通过 HTTP 端点截取索引 10 开始，长度为 5 的切片，预期为 "abcde"
        mockMvc.perform(get("/sample/storage/transfer/download-range")
                        .param("path", path)
                        .param("startOffset", "10")
                        .param("length", "5")
                        .param("source", "s3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").value("abcde"));
    }

    @Test
    @DisplayName("场景 4：预签名临时下载外链与友好中文文件名定制响应头")
    void testPresignedDownloadUrlWithFriendlyChineseFilename_ShouldSucceed() throws Exception {
        String path = "test-s3/report-" + System.currentTimeMillis() + ".txt";
        createdPaths.add(path);

        byte[] payload = "binary-stream-or-text-data-for-presigned-download".getBytes(StandardCharsets.UTF_8);
        scenarioService.uploadAdaptiveStream(path, new ByteArrayInputStream(payload), "text/plain");

        String downloadFilename = "2026年度业务审计报表.xlsx";

        // 通过 StoragePresignedController 获取友好中文文件名预签名外链
        MvcResult mvcResult = mockMvc.perform(get("/sample/storage/presigned/friendly-download-url")
                        .param("path", path)
                        .param("filename", downloadFilename)
                        .param("durationSeconds", "900")
                        .param("source", "s3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.url").isNotEmpty())
                .andReturn();

        String presignedUrl = objectMapper.readTree(mvcResult.getResponse().getContentAsString())
                .get("data").get("url").asText();
        log.info("生成的友好中文文件名预签名外链: {}", presignedUrl);

        assertThat(presignedUrl).isNotBlank();
        // 强断言：生成的预签名 URL 必须包含 response-content-disposition 响应头重写参数
        assertThat(presignedUrl).contains("response-content-disposition");
    }

    @Test
    @DisplayName("场景 5：对象标签 Tagging 完整生命周期 (设置、获取、清空)")
    void testObjectTaggingLifecycle_ShouldSucceed() throws Exception {
        String path = "test-s3/tagged-object-" + System.currentTimeMillis() + ".log";
        createdPaths.add(path);

        byte[] payload = "log-content-for-tagging-verification".getBytes(StandardCharsets.UTF_8);
        scenarioService.uploadAdaptiveStream(path, new ByteArrayInputStream(payload), "text/plain");

        // 1. 设置对象标签 (通过 StorageGovernanceController)
        Map<String, String> tags = Map.of(
                "environment", "uat",
                "department", "technology",
                "project", "ateng-boot"
        );
        mockMvc.perform(post("/sample/storage/governance/tags")
                        .param("path", path)
                        .param("source", "s3")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(tags)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        // 2. 读取并强断言标签存在 (通过 StorageGovernanceController)
        mockMvc.perform(get("/sample/storage/governance/tags")
                        .param("path", path)
                        .param("source", "s3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.environment").value("uat"))
                .andExpect(jsonPath("$.data.department").value("technology"))
                .andExpect(jsonPath("$.data.project").value("ateng-boot"));

        // 3. 删除对象标签并断言已被清空 (通过 StorageGovernanceController)
        mockMvc.perform(delete("/sample/storage/governance/tags")
                        .param("path", path)
                        .param("source", "s3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        mockMvc.perform(get("/sample/storage/governance/tags")
                        .param("path", path)
                        .param("source", "s3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").isEmpty());
    }

    @Test
    @DisplayName("场景 6：存储元数据与冷热分层/服务端加密元数据提取")
    void testStorageClassAndMetadataExtraction_ShouldSucceed() {
        String path = "test-s3/metadata-test-" + System.currentTimeMillis() + ".txt";
        createdPaths.add(path);

        byte[] payload = "metadata-verification-payload".getBytes(StandardCharsets.UTF_8);
        ByteArrayInputStream in = new ByteArrayInputStream(payload);

        StorageObject created = scenarioService.uploadStandard(path, in, "text/plain", payload.length);
        assertThat(created).isNotNull();

        StorageObject details = scenarioService.getObjectDetails(path);
        assertThat(details).isNotNull();
        assertThat(details.getPath()).isEqualTo(path);
        assertThat(details.getSize()).isEqualTo((long) payload.length);
        assertThat(details.getContentType()).isEqualTo("text/plain");
        if (details.getStorageClass() != null) {
            assertThat(details.getStorageClass()).isNotBlank();
        }
        if (details.getServerSideEncryption() != null) {
            assertThat(details.getServerSideEncryption()).isNotBlank();
        }
    }

    @Test
    @DisplayName("场景 7：S3 存储源健康探测 (ping) 与配置/连接池运维诊断 (diagnostics)")
    void testS3HealthPingAndDiagnostics_ShouldSucceed() throws Exception {
        // 1. 验证连通性 ping (通过 StorageGovernanceController)
        mockMvc.perform(get("/sample/storage/governance/ping")
                        .param("source", "s3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").value(true));

        // 2. 验证诊断上下文提取 (通过 StorageGovernanceController)
        mockMvc.perform(get("/sample/storage/governance/diagnostics")
                        .param("source", "s3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.type").value("s3"));
    }

    @Test
    @DisplayName("场景 8：Local -> S3 跨源流式复制与 executeWith 作用域协同探测（双模通用）")
    void testCrossSourceCopyToS3AndExecuteWithScope_ShouldSucceed() throws Exception {
        long ts = System.currentTimeMillis();
        String localSourcePath = "cross-s3/local-origin-" + ts + ".txt";
        String s3TargetPath = "test-s3/cross-copy-" + ts + ".txt";
        createdPaths.add(s3TargetPath);

        storageTemplate.uploadString(localSourcePath, "Cross Source Local-to-S3 Dual-Mode Payload");
        try {
            mockMvc.perform(post("/sample/storage/object/copy-to")
                            .param("sourcePath", localSourcePath)
                            .param("targetSourceKey", "s3")
                            .param("targetPath", s3TargetPath))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(200))
                    .andExpect(jsonPath("$.data.path").value(s3TargetPath));

            assertThat(storageTemplate.use("s3").downloadString(s3TargetPath))
                    .isEqualTo("Cross Source Local-to-S3 Dual-Mode Payload");

            mockMvc.perform(get("/sample/storage/governance/execute-with")
                            .param("source", "s3")
                            .param("path", s3TargetPath))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(200))
                    .andExpect(jsonPath("$.data.scopedSource").value("s3"))
                    .andExpect(jsonPath("$.data.exists").value(true))
                    .andExpect(jsonPath("$.data.outerAfter").isEmpty());
        } finally {
            storageTemplate.delete(localSourcePath);
        }
    }

    @Test
    @DisplayName("场景 9：单文件预签名直传精确 contentLength 锁定（双模通用 + local 真实 HTTP PUT 验真）")
    void testPresignedUploadExactContentLength_ShouldSucceed() throws Exception {
        String path = "test-s3/exact-presigned-" + System.currentTimeMillis() + ".txt";
        createdPaths.add(path);

        byte[] exactPayload = "Exact-S3-Presigned-Upload-2026".getBytes(StandardCharsets.UTF_8);

        MvcResult mvcResult = mockMvc.perform(get("/sample/storage/presigned/upload-url")
                        .param("path", path)
                        .param("durationSeconds", "300")
                        .param("contentType", "text/plain")
                        .param("contentLength", String.valueOf(exactPayload.length))
                        .param("source", "s3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.httpMethod").value("PUT"))
                .andExpect(jsonPath("$.data.url").isNotEmpty())
                .andReturn();

        var dataNode = objectMapper.readTree(mvcResult.getResponse().getContentAsString()).path("data");
        String presignedUrl = dataNode.path("url").asText();
        var headersNode = dataNode.path("headers");

        assertThat(presignedUrl).isNotBlank();
        assertThat(presignedUrl).contains("X-Amz-SignedHeaders=");
        assertThat(presignedUrl.toLowerCase()).contains("content-length");
        headersNode.fieldNames().forEachRemaining(name ->
                assertThat(name.trim()).isNotEqualToIgnoringCase("Content-Length"));

        boolean isLocal = Arrays.asList(environment.getActiveProfiles()).contains("local");
        if (isLocal) {
            HttpClient httpClient = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(10))
                    .build();

            // 1. 偏大载荷直传应被对象存储直接拒绝 (4xx)
            byte[] largerPayload = "Exact-S3-Presigned-Upload-2026-EXTRA".getBytes(StandardCharsets.UTF_8);
            HttpResponse<String> largerResp = sendSignedPut(httpClient, presignedUrl, headersNode, largerPayload);
            assertThat(largerResp.statusCode()).isBetween(400, 499);

            // 2. 偏小载荷直传应被对象存储直接拒绝 (4xx)
            byte[] shorterPayload = "Short".getBytes(StandardCharsets.UTF_8);
            HttpResponse<String> shorterResp = sendSignedPut(httpClient, presignedUrl, headersNode, shorterPayload);
            assertThat(shorterResp.statusCode()).isBetween(400, 499);

            // 3. 精确等长载荷直传返回 200 且可回查对象字节大小一致
            HttpResponse<String> exactResp = sendSignedPut(httpClient, presignedUrl, headersNode, exactPayload);
            assertThat(exactResp.statusCode()).isBetween(200, 299);

            StorageObject uploaded = scenarioService.getObjectDetails(path);
            assertThat(uploaded.getSize()).isEqualTo((long) exactPayload.length);
        }
    }

    @Test
    @DisplayName("场景 10：S3 幂等防覆盖 uploadIfAbsent (40024) 与同路径 move/copy 防自删保护")
    void testS3UploadIfAbsentAndSamePathMoveProtection() {
        String path = "test-s3/idempotent-guard-" + System.currentTimeMillis() + ".txt";
        createdPaths.add(path);

        byte[] first = "FIRST-IMMUTABLE-CONTRACT".getBytes(StandardCharsets.UTF_8);
        StorageObject created = storageTemplate.use("s3")
                .uploadIfAbsent(new ByteArrayInputStream(first), path, "text/plain", first.length);
        assertThat(created.getPath()).isEqualTo(path);

        // 二次防覆盖写入必须被拦截为 40024
        byte[] second = "SECOND-OVERWRITE-ATTEMPT".getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> storageTemplate.use("s3")
                .uploadIfAbsent(new ByteArrayInputStream(second), path, "text/plain", second.length))
                .isInstanceOf(StorageException.class)
                .extracting(e -> ((StorageException) e).getResultCode())
                .isEqualTo(StorageResultCode.STORAGE_OBJECT_ALREADY_EXISTS);

        // 同路径 copy(p,p) 与 move(p,p) 安全短路，绝不误删原对象
        assertThat(storageTemplate.use("s3").copy(path, path)).isTrue();
        assertThat(storageTemplate.use("s3").move(path, path)).isTrue();
        assertThat(storageTemplate.use("s3").exists(path)).isTrue();
        assertThat(storageTemplate.use("s3").downloadString(path)).isEqualTo("FIRST-IMMUTABLE-CONTRACT");
    }

    @Test
    @DisplayName("场景 11：S3 对象级高级上传（SHA-256 完整性校验 40021 与单 RTT 原生标签写入）")
    void testS3AdvancedUploadHashAndNativeTags() throws Exception {
        String path = "test-s3/advanced-hash-" + System.currentTimeMillis() + ".txt";
        createdPaths.add(path);

        byte[] payload = "S3-Integrity-And-Native-Tags-2026".getBytes(StandardCharsets.UTF_8);
        String goodSha256 = StorageHashUtil.sha256Hex(new ByteArrayInputStream(payload));
        MockMultipartFile file = new MockMultipartFile("file", "advanced.txt", "text/plain", payload);

        // 1. 哈希不匹配 -> 40021 且自动清理远端脏对象
        mockMvc.perform(multipart("/sample/storage/object/upload-advanced")
                        .file(file)
                        .param("path", path)
                        .param("expectedHash", "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff")
                        .param("hashAlgorithm", "SHA256")
                        .param("source", "s3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(40021));
        assertThat(storageTemplate.use("s3").exists(path)).isFalse();

        // 2. 正确哈希 + 单 RTT 原生标签写入 -> 200 且标签可直接反查
        mockMvc.perform(multipart("/sample/storage/object/upload-advanced")
                        .file(file)
                        .param("path", path)
                        .param("expectedHash", goodSha256)
                        .param("hashAlgorithm", "SHA256")
                        .param("cacheControl", "max-age=600")
                        .param("tagKey", "costCenter")
                        .param("tagValue", "platform")
                        .param("source", "s3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.path").value(path));
        assertThat(storageTemplate.use("s3").downloadString(path)).isEqualTo("S3-Integrity-And-Native-Tags-2026");
        assertThat(storageTemplate.use("s3").getObjectTags(path)).containsEntry("costCenter", "platform");
    }

    @Test
    @DisplayName("场景 12：S3 原生游标真分页 listCursor、forEachObject 与前缀生命周期清理")
    void testS3CursorPaginationForEachAndPrefixCleanup() throws Exception {
        String prefix = "test-s3/cursor-" + System.currentTimeMillis() + "/";
        String p1 = prefix + "a.txt";
        String p2 = prefix + "b.txt";
        String p3 = prefix + "c.txt";
        createdPaths.add(p1);
        createdPaths.add(p2);
        createdPaths.add(p3);

        storageTemplate.use("s3").uploadString(p1, "A");
        storageTemplate.use("s3").uploadString(p2, "B");
        storageTemplate.use("s3").uploadString(p3, "C");

        java.util.List<String> keys = new java.util.ArrayList<>();
        String token = null;
        int rounds = 0;
        do {
            var req = get("/sample/storage/object/list-cursor")
                    .param("prefix", prefix)
                    .param("maxKeys", "2")
                    .param("recursive", "true")
                    .param("source", "s3");
            if (token != null) {
                req.param("continuationToken", token);
            }
            MvcResult res = mockMvc.perform(req)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(200))
                    .andReturn();
            var data = objectMapper.readTree(res.getResponse().getContentAsString()).path("data");
            data.path("objects").forEach(node -> keys.add(node.path("path").asText()));
            token = data.path("nextContinuationToken").isMissingNode() || data.path("nextContinuationToken").isNull()
                    ? null
                    : data.path("nextContinuationToken").asText();
            rounds++;
        } while (token != null);

        assertThat(rounds).isEqualTo(2);
        assertThat(keys).containsExactly(p1, p2, p3);

        java.util.List<String> visited = new java.util.ArrayList<>();
        storageTemplate.use("s3").forEachObject(prefix, true, obj -> visited.add(obj.getPath()));
        assertThat(visited).containsExactly(p1, p2, p3);

        // cleanExpiredObjects 针对新写入对象使用 24h TTL 应扫描 3 条、过期 0 条
        mockMvc.perform(post("/sample/storage/governance/lifecycle/clean-prefix")
                        .param("prefix", prefix)
                        .param("maxAgeSeconds", "86400")
                        .param("source", "s3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.scannedCount").value(3))
                .andExpect(jsonPath("$.data.deletedCount").value(0));

        // 批量前缀清理收回全部测试对象
        assertThat(storageTemplate.use("s3").deletePrefix(prefix)).isTrue();
        assertThat(storageTemplate.use("s3").exists(p1)).isFalse();
    }

    @Test
    @DisplayName("场景 13：S3 服务端分片上传、listUploadedChunks (/chunk/parts) 与 abortChunkedUpload 幂等清理")
    void testS3MultipartChunkedUploadListPartsAndAbortIdempotency() throws Exception {
        String path = "test-s3/multipart-" + System.currentTimeMillis() + ".txt";
        createdPaths.add(path);

        // 1. 初始化 S3 Multipart 会话（生成 V2 无状态防篡改 Token）
        MvcResult initRes = mockMvc.perform(post("/sample/storage/chunk/initiate")
                        .param("path", path)
                        .param("source", "s3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andReturn();
        String uploadId = objectMapper.readTree(initRes.getResponse().getContentAsString()).path("data").asText();

        // 2. 上传单分片（末片允许 < 5MB，符合 S3 协议规范）并调用 /chunk/parts 查回已传分片
        byte[] chunkPayload = "S3-Multipart-Single-Part-Payload-2026".getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(multipart("/sample/storage/chunk/upload")
                        .file(new MockMultipartFile("file", "part1.bin", "application/octet-stream", chunkPayload))
                        .param("uploadId", uploadId)
                        .param("chunkIndex", "1")
                        .param("source", "s3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        mockMvc.perform(get("/sample/storage/chunk/parts")
                        .param("uploadId", uploadId)
                        .param("source", "s3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].chunkIndex").value(1))
                .andExpect(jsonPath("$.data[0].size").value(chunkPayload.length));

        // 3. 合并落盘并验证内容
        mockMvc.perform(post("/sample/storage/chunk/complete")
                        .param("uploadId", uploadId)
                        .param("path", path)
                        .param("totalChunks", "1")
                        .param("source", "s3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
        assertThat(storageTemplate.use("s3").downloadString(path)).isEqualTo("S3-Multipart-Single-Part-Payload-2026");

        // 4. 独立会话测试 abortChunkedUpload 连续两次调用天然幂等（404/NoSuchUpload 静默成功）
        String abortPath = "test-s3/abort-" + System.currentTimeMillis() + ".bin";
        String abortId = storageTemplate.use("s3").initiateChunkedUpload(abortPath);
        storageTemplate.use("s3").abortChunkedUpload(abortId);
        storageTemplate.use("s3").abortChunkedUpload(abortId);
    }

    private HttpResponse<String> sendSignedPut(
            HttpClient httpClient, String presignedUrl, com.fasterxml.jackson.databind.JsonNode headersNode, byte[] payload)
            throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(presignedUrl))
                .timeout(Duration.ofSeconds(10))
                .PUT(HttpRequest.BodyPublishers.ofByteArray(payload));
        headersNode.fields().forEachRemaining(entry ->
                builder.header(entry.getKey(), entry.getValue().asText()));
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }
}
