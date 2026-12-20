package io.github.atengk.boot.storage.controller;

import io.github.atengk.boot.storage.driver.LocalDriver;
import io.github.atengk.boot.storage.exception.StorageException;
import io.github.atengk.boot.storage.exception.StorageResultCode;
import io.github.atengk.boot.storage.factory.StorageDriverFactory;
import io.github.atengk.boot.storage.guard.StorageGuard;
import io.github.atengk.boot.storage.model.PresignedUploadRequest;
import io.github.atengk.boot.storage.model.PresignedUrl;
import io.github.atengk.boot.storage.properties.StorageProperties;
import io.github.atengk.boot.storage.util.StorageSecurityUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.util.unit.DataSize;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * LocalStorageUploadController 预签名直传写入端点测试
 *
 * @author Ateng
 * @since 2026-10-20
 */
@DisplayName("LocalStorageUploadController 预签名直传端点测试")
class LocalStorageUploadControllerTest {

    @TempDir
    Path tempDir;

    private static final String SECRET_KEY = "my-test-secure-upload-key-2026";
    private static final String DOMAIN = "http://localhost:8080";

    private LocalDriver driver;
    private LocalDriver backupDriver;
    private Path backupDir;
    private MockMvc mockMvc;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() throws Exception {
        StorageProperties properties = new StorageProperties();
        properties.getLocal().setBasePath(tempDir.toString());
        properties.getLocal().setDomain(DOMAIN);
        properties.getLocal().setSecretKey(SECRET_KEY);
        properties.getGuard().setEnabled(true);

        driver = new LocalDriver(tempDir.toString(), DOMAIN, SECRET_KEY);
        backupDir = tempDir.resolve("backup-store");
        Files.createDirectories(backupDir);
        backupDriver = new LocalDriver(backupDir.toString(), DOMAIN, "backup-secret-key-2026",
                LocalDriver.DEFAULT_DOWNLOAD_ENDPOINT, LocalDriver.DEFAULT_UPLOAD_ENDPOINT, "backup");

        StorageDriverFactory factory = new StorageDriverFactory("primary");
        factory.registerDriver("primary", driver);
        factory.registerDriver("backup", backupDriver);

        ObjectProvider<StorageDriverFactory> factoryProvider = mock(ObjectProvider.class);
        when(factoryProvider.getIfAvailable()).thenReturn(factory);

        ObjectProvider<StorageGuard> guardProvider = mock(ObjectProvider.class);
        when(guardProvider.getIfAvailable()).thenReturn(new StorageGuard(properties.getGuard()));

        LocalStorageUploadController controller = new LocalStorageUploadController(
                properties, driver, factoryProvider, guardProvider);
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    @Test
    @DisplayName("在有效期内携带合法签名通过 HTTP PUT 直传普通文本文件成功")
    void testUploadValidPresignedUrl() throws Exception {
        byte[] content = "Hello Ateng Boot Direct Upload 2026".getBytes(StandardCharsets.UTF_8);
        String path = "uploads/2026/hello.txt";

        PresignedUploadRequest request = PresignedUploadRequest.builder()
                .path(path)
                .duration(Duration.ofMinutes(15))
                .contentType("text/plain")
                .maxSizeBytes(1024)
                .build();

        PresignedUrl presigned = driver.getPresignedUploadUrl(request);
        assertNotNull(presigned);
        assertEquals("PUT", presigned.getHttpMethod());
        assertEquals("text/plain", presigned.getHeaders().get("Content-Type"));

        URI uri = URI.create(presigned.getUrl());

        mockMvc.perform(put(uri.getPath() + "?" + uri.getQuery())
                        .contentType(MediaType.TEXT_PLAIN)
                        .content(content))
                .andExpect(status().isOk());

        // 校验磁盘物理文件存在且内容完全一致
        Path savedFile = tempDir.resolve("uploads/2026/hello.txt");
        assertTrue(Files.exists(savedFile));
        assertArrayEquals(content, Files.readAllBytes(savedFile));
    }

    @Test
    @DisplayName("篡改直传路径参数时签名校验失败并被 403 阻断")
    void testTamperedPathReturnsForbidden() throws Exception {
        String path = "uploads/2026/hello.txt";
        PresignedUploadRequest request = PresignedUploadRequest.builder()
                .path(path)
                .duration(Duration.ofMinutes(15))
                .build();

        PresignedUrl presigned = driver.getPresignedUploadUrl(request);
        URI uri = URI.create(presigned.getUrl());

        // 篡改 query 中的 path
        String tamperedQuery = uri.getQuery().replace("hello.txt", "evil.sh");

        mockMvc.perform(put(uri.getPath() + "?" + tamperedQuery)
                        .contentType(MediaType.APPLICATION_OCTET_STREAM)
                        .content("fake data".getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("篡改 HMAC 签名参数时被 403 阻断")
    void testTamperedSignatureReturnsForbidden() throws Exception {
        String path = "uploads/2026/hello.txt";
        PresignedUploadRequest request = PresignedUploadRequest.builder()
                .path(path)
                .duration(Duration.ofMinutes(15))
                .build();

        PresignedUrl presigned = driver.getPresignedUploadUrl(request);
        URI uri = URI.create(presigned.getUrl());

        // 篡改 signature 字符
        String tamperedQuery = uri.getQuery().replaceFirst("signature=[a-f0-9]+", "signature=0000000000000000000000000000000000000000000000000000000000000000");

        mockMvc.perform(put(uri.getPath() + "?" + tamperedQuery)
                        .content("fake data".getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("预签名外链过期时直传请求被 403 阻断")
    void testExpiredUrlReturnsForbidden() throws Exception {
        String path = "uploads/2026/hello.txt";
        long pastExpires = 1000000000L; // 过去的时间戳
        String signPayload = path + ":" + pastExpires + "::-1";
        String signature = StorageSecurityUtil.hmacSha256(signPayload, SECRET_KEY);

        String query = "path=" + path + "&expires=" + pastExpires + "&signature=" + signature;

        mockMvc.perform(put("/storage/local/upload?" + query)
                        .content("data".getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("直传 Content-Type 与预签名限定类型不匹配时被 400 阻断")
    void testContentTypeMismatchReturnsBadRequest() throws Exception {
        String path = "uploads/2026/contract.pdf";
        PresignedUploadRequest request = PresignedUploadRequest.builder()
                .path(path)
                .duration(Duration.ofMinutes(15))
                .contentType("application/pdf")
                .build();

        PresignedUrl presigned = driver.getPresignedUploadUrl(request);
        URI uri = URI.create(presigned.getUrl());

        // 客户端声明了 text/plain，与预签名的 application/pdf 不符
        mockMvc.perform(put(uri.getPath() + "?" + uri.getQuery())
                        .contentType(MediaType.TEXT_PLAIN)
                        .content("fake pdf".getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("文件大小超出预签名 maxBytes 限制时被 413 Payload Too Large 拦截")
    void testPayloadTooLargeReturns413() throws Exception {
        String path = "uploads/2026/small.txt";
        PresignedUploadRequest request = PresignedUploadRequest.builder()
                .path(path)
                .duration(Duration.ofMinutes(15))
                .maxSizeBytes(10) // 限制最大 10 字节
                .build();

        PresignedUrl presigned = driver.getPresignedUploadUrl(request);
        URI uri = URI.create(presigned.getUrl());

        byte[] largeBytes = "This is a very long string exceeding 10 bytes limit".getBytes(StandardCharsets.UTF_8);

        mockMvc.perform(put(uri.getPath() + "?" + uri.getQuery())
                        .contentType(MediaType.TEXT_PLAIN)
                        .content(largeBytes))
                .andExpect(status().isPayloadTooLarge());

        // 确认磁盘中没有残留此文件
        Path savedFile = tempDir.resolve("uploads/2026/small.txt");
        assertFalse(Files.exists(savedFile));
    }

    @Test
    @DisplayName("伪装文件（扩展名为 png 但内容为 PE EXE）直传触发 StorageGuard 拦截返回 415")
    void testStorageGuardMagicSniffingRejectsCamouflage() throws Exception {
        String path = "uploads/2026/avatar.png";
        PresignedUploadRequest request = PresignedUploadRequest.builder()
                .path(path)
                .duration(Duration.ofMinutes(15))
                .contentType("image/png")
                .build();

        PresignedUrl presigned = driver.getPresignedUploadUrl(request);
        URI uri = URI.create(presigned.getUrl());

        // 伪装文件内容：PE EXE MZ 头
        byte[] fakeExe = new byte[]{(byte) 0x4D, (byte) 0x5A, 0x00, 0x00, 0x01, 0x02};

        mockMvc.perform(put(uri.getPath() + "?" + uri.getQuery())
                        .contentType("image/png")
                        .content(fakeExe))
                .andExpect(status().isUnsupportedMediaType());
    }

    @Test
    @DisplayName("携带 uploadId 与 chunkIndex 通过直传端点上传分片数据成功")
    void testChunkUploadValid() throws Exception {
        String targetPath = "bigfiles/video.mp4";
        String uploadId = driver.initiateChunkedUpload(targetPath);
        int chunkIndex = 1;
        long expires = System.currentTimeMillis() / 1000 + 900;

        String signPayload = targetPath + ":" + expires + ":" + uploadId + ":" + chunkIndex;
        String signature = StorageSecurityUtil.hmacSha256(signPayload, SECRET_KEY);

        byte[] chunkData = "Chunk 1 Binary Data 2026".getBytes(StandardCharsets.UTF_8);
        String query = "path=" + targetPath + "&expires=" + expires + "&signature=" + signature
                + "&uploadId=" + uploadId + "&chunkIndex=" + chunkIndex;

        mockMvc.perform(put("/storage/local/upload?" + query)
                        .content(chunkData))
                .andExpect(status().isOk());

        // 校验分片暂存目录 .chunks/{uploadId}/chunk_1 存在且内容正确
        Path chunkFile = tempDir.resolve(".chunks").resolve(uploadId).resolve("chunk_1");
        assertTrue(Files.exists(chunkFile));
        assertArrayEquals(chunkData, Files.readAllBytes(chunkFile));
    }

    @Test
    @DisplayName("端到端联动测试：通过 driver.getPresignedUploadPartUrl 生成分片直传链接并 PUT 上传成功")
    void testEndToEndPresignedUploadPartUrl() throws Exception {
        String targetPath = "media/movie.mp4";
        String uploadId = driver.initiateChunkedUpload(targetPath);

        // 1. 生成分片直传预签名 URL
        PresignedUrl presignedPartUrl = driver.getPresignedUploadPartUrl(targetPath, uploadId, 1, Duration.ofMinutes(15));
        assertNotNull(presignedPartUrl);
        assertEquals("PUT", presignedPartUrl.getHttpMethod());

        URI uri = URI.create(presignedPartUrl.getUrl());
        byte[] chunkBytes = "High Definition Video Chunk 1".getBytes(StandardCharsets.UTF_8);

        // 2. 模拟客户端直接向生成的预签名 URL 发起 PUT 请求
        mockMvc.perform(put(uri.getPath() + "?" + uri.getQuery())
                        .content(chunkBytes))
                .andExpect(status().isOk());

        // 3. 校验磁盘中成功落盘该分片
        Path chunkFile = tempDir.resolve(".chunks").resolve(uploadId).resolve("chunk_1");
        assertTrue(Files.exists(chunkFile));
        assertArrayEquals(chunkBytes, Files.readAllBytes(chunkFile));
    }

    @Test
    @DisplayName("指定多源 source 参数通过 HTTP PUT 直传普通文件成功落盘至对应存储源目录")
    void testMultiSourceUploadSuccess() throws Exception {
        byte[] content = "Multi Source Local Upload Content 2026".getBytes(StandardCharsets.UTF_8);
        String path = "reports/annual-2026.txt";

        PresignedUploadRequest request = PresignedUploadRequest.builder()
                .path(path)
                .duration(Duration.ofMinutes(15))
                .contentType("text/plain")
                .maxSizeBytes(1024)
                .build();

        PresignedUrl presigned = backupDriver.getPresignedUploadUrl(request);
        assertNotNull(presigned);
        assertEquals("PUT", presigned.getHttpMethod());
        assertTrue(presigned.getUrl().contains("source=backup"));

        URI uri = URI.create(presigned.getUrl());

        mockMvc.perform(put(uri.getPath() + "?" + uri.getQuery())
                        .contentType(MediaType.TEXT_PLAIN)
                        .content(content))
                .andExpect(status().isOk());

        // 校验文件落在 backupDir，而未落在主 tempDir
        Path savedFile = backupDir.resolve("reports/annual-2026.txt");
        assertTrue(Files.exists(savedFile));
        assertArrayEquals(content, Files.readAllBytes(savedFile));
        assertFalse(Files.exists(tempDir.resolve("reports/annual-2026.txt")));
    }

    @Test
    @DisplayName("指定多源 source 参数通过 HTTP PUT 直传分片数据成功落盘至对应存储源分片目录")
    void testMultiSourceChunkUploadSuccess() throws Exception {
        String targetPath = "backup-videos/large.mp4";
        String uploadId = backupDriver.initiateChunkedUpload(targetPath);

        PresignedUrl presignedPartUrl = backupDriver.getPresignedUploadPartUrl(targetPath, uploadId, 1, Duration.ofMinutes(15));
        assertNotNull(presignedPartUrl);
        assertTrue(presignedPartUrl.getUrl().contains("source=backup"));

        URI uri = URI.create(presignedPartUrl.getUrl());
        byte[] chunkBytes = "Backup Video Chunk 1".getBytes(StandardCharsets.UTF_8);

        mockMvc.perform(put(uri.getPath() + "?" + uri.getQuery())
                        .content(chunkBytes))
                .andExpect(status().isOk());

        Path chunkFile = backupDir.resolve(".chunks").resolve(uploadId).resolve("chunk_1");
        assertTrue(Files.exists(chunkFile));
        assertArrayEquals(chunkBytes, Files.readAllBytes(chunkFile));
        assertFalse(Files.exists(tempDir.resolve(".chunks").resolve(uploadId)));
    }

    @Test
    @DisplayName("篡改或移除 source 参数时签名失效返回 403 Forbidden，不存在 source 返回 400")
    void testMultiSourceTamperedSourceReturnsForbidden() throws Exception {
        PresignedUploadRequest request = PresignedUploadRequest.builder()
                .path("secure/data.txt")
                .duration(Duration.ofMinutes(15))
                .contentType("text/plain")
                .build();

        PresignedUrl presigned = backupDriver.getPresignedUploadUrl(request);
        URI uri = URI.create(presigned.getUrl());

        // 篡改为不存在的 source 返回 400
        String tamperedUnknownQuery = uri.getQuery().replace("source=backup", "source=unknown-source");
        mockMvc.perform(put(uri.getPath() + "?" + tamperedUnknownQuery)
                        .contentType(MediaType.TEXT_PLAIN)
                        .content("Tampered Content".getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isBadRequest());

        // 移除 source（缺少 source 导致与原签名因式不匹配）返回 403
        String tamperedOmittedQuery = uri.getQuery().replace("&source=backup", "");
        mockMvc.perform(put(uri.getPath() + "?" + tamperedOmittedQuery)
                        .contentType(MediaType.TEXT_PLAIN)
                        .content("Tampered Content".getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("PresignedUploadRequest 支持使用 Spring DataSize 强类型配置最大体积规格")
    void testDataSizeOverloadInPresignedUploadRequest() {
        PresignedUploadRequest request = PresignedUploadRequest.builder()
                .path("docs/file.pdf")
                .maxPayloadSize(DataSize.ofMegabytes(10))
                .build();

        assertEquals(10 * 1024 * 1024L, request.getMaxSizeBytes());
        assertEquals(DataSize.ofMegabytes(10), request.getMaxPayloadSize());

        PresignedUploadRequest legacy = new PresignedUploadRequest(
                "docs/legacy.pdf", Duration.ofMinutes(5), "application/pdf", 1024L, "primary", Map.of());
        assertEquals("docs/legacy.pdf", legacy.getPath());
        assertEquals(1024L, legacy.getMaxSizeBytes());
        assertEquals(null, legacy.getContentLength());
    }

    @Test
    @DisplayName("LocalDriver 签发精确 contentLength 预签名直传：校验非法约束、URL 参数及禁止回显 Content-Length")
    void testLocalDriverPresignedUploadWithExactContentLength() {
        PresignedUrl presigned = driver.getPresignedUploadUrl(PresignedUploadRequest.builder()
                .path("uploads/2026/exact.txt")
                .duration(Duration.ofMinutes(15))
                .contentType("text/plain")
                .contentLength(16L)
                .maxSizeBytes(64L)
                .build());

        assertTrue(presigned.getUrl().contains("&contentLength=16"));
        assertTrue(presigned.getHeaders().keySet().stream().noneMatch(k -> "Content-Length".equalsIgnoreCase(k.trim())));

        StorageException zeroEx = assertThrows(StorageException.class, () ->
                driver.getPresignedUploadUrl(PresignedUploadRequest.builder().path("a.txt").contentLength(0L).build()));
        assertEquals(StorageResultCode.OPERATION_FAILED, zeroEx.getResultCode());

        StorageException exceedEx = assertThrows(StorageException.class, () ->
                driver.getPresignedUploadUrl(PresignedUploadRequest.builder().path("a.txt").maxSizeBytes(10).contentLength(20L).build()));
        assertEquals(StorageResultCode.STORAGE_SIZE_EXCEEDED, exceedEx.getResultCode());

        StorageException headerEx = assertThrows(StorageException.class, () ->
                driver.getPresignedUploadUrl(PresignedUploadRequest.builder()
                        .path("a.txt")
                        .headers(Map.of("content-length", "10"))
                        .build()));
        assertEquals(StorageResultCode.OPERATION_FAILED, headerEx.getResultCode());
    }

    @Test
    @DisplayName("LocalStorageUploadController 精确 contentLength 锁定：等长 200、偏大 413、偏小 400 及篡改 403 并清理残留")
    void testExactContentLengthUploadEnforcement() throws Exception {
        byte[] exactPayload = "Exact-16-Byte!!".getBytes(StandardCharsets.UTF_8); // 15 bytes
        String path = "uploads/2026/exact-contract.txt";

        PresignedUrl presigned = driver.getPresignedUploadUrl(PresignedUploadRequest.builder()
                .path(path)
                .duration(Duration.ofMinutes(15))
                .contentType("text/plain")
                .contentLength((long) exactPayload.length)
                .build());
        URI uri = URI.create(presigned.getUrl());
        String target = uri.getPath() + "?" + uri.getQuery();
        Path savedFile = tempDir.resolve(path);

        // 1. 偏大上传 -> 413 且无残留
        mockMvc.perform(put(target)
                        .contentType(MediaType.TEXT_PLAIN)
                        .content("Exact-16-Byte!!-EXTRA".getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isPayloadTooLarge());
        assertFalse(Files.exists(savedFile));

        // 2. 偏小上传 -> 400 且无残留
        mockMvc.perform(put(target)
                        .contentType(MediaType.TEXT_PLAIN)
                        .content("Short".getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isBadRequest());
        assertFalse(Files.exists(savedFile));

        // 3. 篡改或移除 contentLength 参数 -> 403 且无残留
        mockMvc.perform(put(target.replace("contentLength=" + exactPayload.length, "contentLength=999"))
                        .contentType(MediaType.TEXT_PLAIN)
                        .content(exactPayload))
                .andExpect(status().isForbidden());
        mockMvc.perform(put(target.replace("&contentLength=" + exactPayload.length, ""))
                        .contentType(MediaType.TEXT_PLAIN)
                        .content(exactPayload))
                .andExpect(status().isForbidden());
        assertFalse(Files.exists(savedFile));

        // 4. 精确等长上传 -> 200 且磁盘内容完全一致
        mockMvc.perform(put(target)
                        .contentType(MediaType.TEXT_PLAIN)
                        .content(exactPayload))
                .andExpect(status().isOk());
        assertTrue(Files.exists(savedFile));
        assertArrayEquals(exactPayload, Files.readAllBytes(savedFile));
    }

    @Test
    @DisplayName("LocalStorageUploadController 分块流 (Content-Length=-1) 精确长度校验与多源支持")
    void testExactContentLengthChunkedStreamAndMultiSource() throws Exception {
        byte[] exactPayload = "ChunkedExactData".getBytes(StandardCharsets.UTF_8); // 16 bytes
        String path = "uploads/2026/chunked-exact.txt";

        PresignedUrl presigned = backupDriver.getPresignedUploadUrl(PresignedUploadRequest.builder()
                .path(path)
                .duration(Duration.ofMinutes(15))
                .contentType("text/plain")
                .contentLength((long) exactPayload.length)
                .build());
        URI uri = URI.create(presigned.getUrl());
        Path savedFile = backupDir.resolve(path);

        // 1. 分块流偏大 -> 运行时中断返回 413 并删除残留
        mockMvc.perform(chunkedPut(uri, "ChunkedExactData-TooLong".getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isPayloadTooLarge());
        assertFalse(Files.exists(savedFile));

        // 2. 分块流偏小 (EOF 短缺) -> 返回 400 并删除残留
        mockMvc.perform(chunkedPut(uri, "TooShort".getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isBadRequest());
        assertFalse(Files.exists(savedFile));

        // 3. 分块流精确等长 -> 返回 200 并写入 backup 存储源
        mockMvc.perform(chunkedPut(uri, exactPayload))
                .andExpect(status().isOk());
        assertTrue(Files.exists(savedFile));
        assertArrayEquals(exactPayload, Files.readAllBytes(savedFile));
    }

    private RequestBuilder chunkedPut(URI uri, byte[] payload) {
        return servletContext -> {
            MockHttpServletRequest request = new MockHttpServletRequest("PUT", uri.getPath()) {
                @Override
                public long getContentLengthLong() {
                    return -1L;
                }

                @Override
                public int getContentLength() {
                    return -1;
                }
            };
            request.setQueryString(uri.getRawQuery());
            for (String pair : uri.getRawQuery().split("&")) {
                int idx = pair.indexOf('=');
                if (idx > 0) {
                    request.addParameter(
                            java.net.URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8),
                            java.net.URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8));
                }
            }
            request.setContentType(MediaType.TEXT_PLAIN_VALUE);
            request.setContent(payload);
            return request;
        };
    }
}
