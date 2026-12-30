package io.github.atengk.boot.storage;

import io.github.atengk.boot.storage.controller.LocalStorageDownloadController;
import io.github.atengk.boot.storage.controller.LocalStorageUploadController;
import io.github.atengk.boot.storage.driver.LocalDriver;
import io.github.atengk.boot.storage.driver.StorageDriver;
import io.github.atengk.boot.storage.event.StorageUploadedEvent;
import io.github.atengk.boot.storage.exception.StorageException;
import io.github.atengk.boot.storage.exception.StorageResultCode;
import io.github.atengk.boot.storage.factory.StorageDriverFactory;
import io.github.atengk.boot.storage.guard.StorageFileType;
import io.github.atengk.boot.storage.guard.StorageGuard;
import io.github.atengk.boot.storage.model.PresignedDownloadRequest;
import io.github.atengk.boot.storage.model.PresignedUploadRequest;
import io.github.atengk.boot.storage.model.PresignedUrl;
import io.github.atengk.boot.storage.model.StorageObject;
import io.github.atengk.boot.storage.properties.StorageGuardProperties;
import io.github.atengk.boot.storage.properties.StorageProperties;
import io.github.atengk.boot.storage.resource.StorageResource;
import io.github.atengk.boot.storage.template.StorageTemplate;
import io.github.atengk.boot.storage.util.S3ChunkTokenUtil;
import io.github.atengk.boot.storage.util.StorageSecurityUtil;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.ApplicationEvent;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.util.unit.DataSize;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 存储安全防线、预签名协议对称性与非破坏落盘对抗单元测试
 *
 * @author Ateng
 * @since 2026-12-26
 */
@DisplayName("存储安全防线与预签名协议加固对抗测试")
class StorageHardeningSecurityAndProtocolTest {

    @TempDir
    Path tempDir;

    @TempDir
    Path outsideDir;

    // ==========================================
    // 1. 路径控制字符、Windows 保留名、URL 编码与符号链接逃逸防卫
    // ==========================================

    @Test
    @DisplayName("normalizePath 拦截控制字符与 Windows 保留设备名，encodeUrlPath 安全编码特殊字符且保留 /")
    void testPathHardeningAndUrlSegmentEncoding() {
        for (String bad : List.of("a\rb.txt", "a\nb.txt", "a\tb.txt", "dir/CON", "dir/nul.txt", "COM1/file.pdf", "lpt9.log")) {
            assertThatThrownBy(() -> StorageSecurityUtil.normalizePath(bad))
                    .isInstanceOf(StorageException.class)
                    .extracting(e -> ((StorageException) e).getResultCode())
                    .isEqualTo(StorageResultCode.INVALID_PATH);
        }

        assertThat(StorageSecurityUtil.encodeUrlPath("docs/2026/manual.pdf")).isEqualTo("docs/2026/manual.pdf");
        assertThat(StorageSecurityUtil.encodeUrlPath("docs/my report #1&v2+final.pdf"))
                .isEqualTo("docs/my%20report%20%231%26v2%2Bfinal.pdf");
        assertThat(StorageSecurityUtil.formatDomainUrl("https://cdn.example.com", "docs/合同 #1.pdf"))
                .startsWith("https://cdn.example.com/docs/")
                .doesNotContain(" ")
                .doesNotContain("#");
    }

    @Test
    @DisplayName("LocalDriver 符号链接逃逸与悬空符号链接 Fail-Closed 防卫")
    void testLocalDriverBlocksSymlinkEscape() throws Exception {
        LocalDriver driver = new LocalDriver(tempDir.toString());
        Path outsideSecret = outsideDir.resolve("secret.txt");
        Files.writeString(outsideSecret, "TOP_SECRET", StandardCharsets.UTF_8);

        Path symlinkFile = tempDir.resolve("escape.txt");
        try {
            Files.createSymbolicLink(symlinkFile, outsideSecret);
        } catch (UnsupportedOperationException | IOException | SecurityException ex) {
            // Windows 无管理员/开发者模式权限时跳过符号链接系统调用，不误报环境问题
            return;
        }

        assertThatThrownBy(() -> driver.download("escape.txt"))
                .isInstanceOf(StorageException.class)
                .extracting(e -> ((StorageException) e).getResultCode())
                .isEqualTo(StorageResultCode.INVALID_PATH);

        // 悬空符号链接同样 Fail-Closed 拒收
        Path dangling = tempDir.resolve("dangling.txt");
        Files.createSymbolicLink(dangling, outsideDir.resolve("not-yet-created.txt"));
        assertThatThrownBy(() -> driver.upload("dangling.txt", new ByteArrayInputStream("x".getBytes()), "text/plain", 1))
                .isInstanceOf(StorageException.class)
                .extracting(e -> ((StorageException) e).getResultCode())
                .isEqualTo(StorageResultCode.INVALID_PATH);
    }

    // ==========================================
    // 2. StorageGuard 全链路防绕过：未知流、现代魔数、主动 SVG、分片合并复核
    // ==========================================

    @Test
    @DisplayName("StorageGuard 拦截现代魔数、Webshell 扩展名、未知流长超限与主动恶意 SVG（含超 2MB Fail-Closed）")
    void testGuardModernMagicUnknownStreamLimitAndActiveSvg() {
        // 1. 现代魔数嗅探
        assertThat(StorageGuard.sniff(new byte[]{0x00, 0x00, 0x00, 0x18, 'f', 't', 'y', 'p', 'h', 'e', 'i', 'c'}))
                .isEqualTo(StorageFileType.HEIC);
        assertThat(StorageGuard.sniff(new byte[]{0x00, 0x00, 0x00, 0x18, 'f', 't', 'y', 'p', 'a', 'v', 'i', 'f'}))
                .isEqualTo(StorageFileType.AVIF);
        assertThat(StorageGuard.sniff(new byte[]{0x00, 0x00, 0x00, 0x14, 'f', 't', 'y', 'p', 'q', 't', ' ', ' '}))
                .isEqualTo(StorageFileType.MOV);
        assertThat(StorageGuard.sniff(new byte[]{0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01}))
                .isEqualTo(StorageFileType.RAR);
        assertThat(StorageGuard.sniff(new byte[]{0x00, 0x00, 0x01, 0x00}))
                .isEqualTo(StorageFileType.ICO);
        assertThat(StorageGuard.sniff(new byte[]{0x49, 0x49, 0x2A, 0x00}))
                .isEqualTo(StorageFileType.TIFF);
        assertThat(StorageGuard.sniff(new byte[]{0x66, 0x4C, 0x61, 0x43}))
                .isEqualTo(StorageFileType.FLAC);
        assertThat(StorageGuard.sniff(new byte[]{0x4F, 0x67, 0x67, 0x53}))
                .isEqualTo(StorageFileType.OGG);
        assertThat(StorageGuard.sniff(new byte[]{0x1A, 0x45, (byte) 0xDF, (byte) 0xA3}))
                .isEqualTo(StorageFileType.MKV);
        assertThat(StorageGuard.sniff(new byte[]{(byte) 0xCF, (byte) 0xFA, (byte) 0xED, (byte) 0xFE}))
                .isEqualTo(StorageFileType.MACH_O);

        // 普通文档偶然提及 <svg 不误判为 SVG
        assertThat(StorageGuard.sniff("README: use <svg> tag in html".getBytes(StandardCharsets.UTF_8))).isNull();

        // 2. 高危 Webshell 后缀拦截
        for (String evil : List.of("shell.jsp", "backdoor.php", "cmd.aspx", "pkg.war", "Evil.class", "a.hta")) {
            assertThat(StorageSecurityUtil.isDangerousExtension(evil)).isTrue();
        }

        // 3. 未知流长 (size=-1) 走 StorageTemplate.upload 触发运行时有界计数流熔断 40020
        StorageGuardProperties guardProps = new StorageGuardProperties();
        guardProps.setEnabled(true);
        guardProps.setMaxFileSize(DataSize.ofBytes(16));
        guardProps.setMaxSvgInspectSize(DataSize.ofBytes(256));
        StorageGuard guard = new StorageGuard(guardProps);
        LocalDriver driver = new LocalDriver(tempDir.toString());
        StorageTemplate template = new StorageTemplate(driver);
        template.setStorageGuard(guard);

        assertThatThrownBy(() -> template.upload("oversized.txt",
                new ByteArrayInputStream("0123456789ABCDEFG".getBytes(StandardCharsets.UTF_8))))
                .isInstanceOf(StorageException.class)
                .extracting(e -> ((StorageException) e).getResultCode())
                .isEqualTo(StorageResultCode.STORAGE_SIZE_EXCEEDED);
        assertThat(driver.exists("oversized.txt")).isFalse();

        // 4. 恶意主动 SVG 拦截（包含头部注释填充隐藏的 <script> 与 onload 事件）
        guardProps.setMaxFileSize(DataSize.ofKilobytes(10));
        String commentPaddedEvilSvg = "<!-- " + "A".repeat(120) + " --><svg xmlns=\"http://www.w3.org/2000/svg\"><script>alert(1)</script></svg>";
        assertThatThrownBy(() -> guard.inspect("icon.svg",
                new ByteArrayInputStream(commentPaddedEvilSvg.getBytes(StandardCharsets.UTF_8)), "image/svg+xml"))
                .isInstanceOf(StorageException.class)
                .extracting(e -> ((StorageException) e).getResultCode())
                .isEqualTo(StorageResultCode.STORAGE_FILE_NOT_ALLOWED);

        String onloadSvg = "<svg xmlns=\"http://www.w3.org/2000/svg\" onload=\"alert(1)\"><circle r=\"5\"/></svg>";
        assertThatThrownBy(() -> guard.inspect("badge.svg",
                new ByteArrayInputStream(onloadSvg.getBytes(StandardCharsets.UTF_8)), "image/svg+xml"))
                .isInstanceOf(StorageException.class)
                .extracting(e -> ((StorageException) e).getResultCode())
                .isEqualTo(StorageResultCode.STORAGE_FILE_NOT_ALLOWED);

        // 超出 max-svg-inspect-size 按 Fail-Closed 直接拒收
        String oversizedSvg = "<svg xmlns=\"http://www.w3.org/2000/svg\">" + "a".repeat(300) + "</svg>";
        assertThatThrownBy(() -> guard.inspect("huge.svg",
                new ByteArrayInputStream(oversizedSvg.getBytes(StandardCharsets.UTF_8)), "image/svg+xml"))
                .isInstanceOf(StorageException.class)
                .extracting(e -> ((StorageException) e).getResultCode())
                .isEqualTo(StorageResultCode.STORAGE_FILE_NOT_ALLOWED);

        // 合法纯净 SVG 正常放行且流内容零损耗
        String cleanSvg = "<svg xmlns=\"http://www.w3.org/2000/svg\"><circle cx=\"10\" cy=\"10\" r=\"5\"/></svg>";
        StorageGuard.GuardResult okSvg = guard.inspect("clean.svg",
                new ByteArrayInputStream(cleanSvg.getBytes(StandardCharsets.UTF_8)), "image/svg+xml");
        assertThat(okSvg.getDetectedType()).isEqualTo(StorageFileType.SVG);
    }

    @Test
    @DisplayName("分片合并安全复核：Local 替换前拦截伪装文件且不破坏已有合法文件，S3 复核失败自动删档")
    void testChunkedCompleteGuardEnforcementOnLocalAndS3() {
        StorageGuardProperties guardProps = new StorageGuardProperties();
        guardProps.setEnabled(true);
        guardProps.setInspectChunkedComplete(true);
        StorageGuard guard = new StorageGuard(guardProps);

        // 1. Local 已有合法 PNG 文件
        LocalDriver localDriver = new LocalDriver(tempDir.toString());
        StorageTemplate localTemplate = new StorageTemplate(localDriver);
        localTemplate.setStorageGuard(guard);

        byte[] validPng = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x01, 0x02};
        localTemplate.uploadBytes("avatars/user.png", validPng, "image/png");

        // 恶意分片拼接为 PE EXE 试图冒充覆盖 avatars/user.png
        String uploadId = localTemplate.initiateChunkedUpload("avatars/user.png");
        localTemplate.uploadChunk(uploadId, 1, new byte[]{0x4D, 0x5A, (byte) 0x90});
        localTemplate.uploadChunk(uploadId, 2, new byte[]{0x00, 0x03, 0x00});

        assertThatThrownBy(() -> localTemplate.completeChunkedUpload(uploadId, "avatars/user.png", 2))
                .isInstanceOf(StorageException.class)
                .extracting(e -> ((StorageException) e).getResultCode())
                .isEqualTo(StorageResultCode.STORAGE_FILE_TYPE_MISMATCH);

        // 既有合法 PNG 文件完好无损！
        assertThat(localTemplate.downloadBytes("avatars/user.png")).isEqualTo(validPng);

        // 2. 非 Local 驱动（模拟 S3）：合并后读取头部发现 PE 伪装，立即 delete 清理脏对象
        StorageDriver mockRemote = mock(StorageDriver.class);
        when(mockRemote.completeChunkedUpload("up-remote", "docs/fake.png", 1))
                .thenReturn(StorageObject.builder().path("docs/fake.png").size(6L).build());
        when(mockRemote.download("docs/fake.png", 0L, StorageGuard.MAX_MAGIC_BUFFER_SIZE))
                .thenReturn(new ByteArrayInputStream(new byte[]{0x4D, 0x5A, 0x00, 0x00, 0x01, 0x02}));

        StorageTemplate remoteTemplate = new StorageTemplate(mockRemote);
        remoteTemplate.setStorageGuard(guard);
        assertThatThrownBy(() -> remoteTemplate.completeChunkedUpload("up-remote", "docs/fake.png", 1))
                .isInstanceOf(StorageException.class)
                .extracting(e -> ((StorageException) e).getResultCode())
                .isEqualTo(StorageResultCode.STORAGE_FILE_TYPE_MISMATCH);
        verify(mockRemote).delete("docs/fake.png");
    }

    // ==========================================
    // 3. Local 预签名端点协议加固（signedHeaders、非破坏写、事件、HEAD/nosniff/304/206）
    // ==========================================

    @Test
    @DisplayName("Local 预签名上传：signedHeaders 对称验签、全局 guard.maxFileSize 防绕过、失败零破坏旧文件与事件广播")
    void testLocalPresignedUploadSignedHeadersNonDestructiveAndEvent() throws Exception {
        String secret = "hardening-upload-secret-key-2026";
        StorageProperties properties = new StorageProperties();
        properties.getLocal().setBasePath(tempDir.toString());
        properties.getLocal().setDomain("http://localhost:8080");
        properties.getLocal().setSecretKey(secret);
        properties.getGuard().setEnabled(true);
        properties.getGuard().setMaxFileSize(DataSize.ofBytes(20));

        LocalDriver driver = new LocalDriver(tempDir.toString(), "http://localhost:8080", secret);
        List<Object> events = new ArrayList<>();
        LocalStorageUploadController controller = new LocalStorageUploadController(
                properties, driver, null, null, events::add, null, null);
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(controller).build();

        // 1. 先写入一个合法旧文件
        String path = "docs/important contract.txt";
        byte[] oldContent = "ORIGINAL_SAFE".getBytes(StandardCharsets.UTF_8);
        driver.upload(path, new ByteArrayInputStream(oldContent), "text/plain", oldContent.length);

        // 2. 签发带自定义 headers（且不设 maxBytes）的预签名上传 URL
        PresignedUrl presigned = driver.getPresignedUploadUrl(PresignedUploadRequest.builder()
                .path(path)
                .duration(Duration.ofMinutes(10))
                .contentType("text/plain")
                .headers(Map.of("X-Biz-Tenant", "t-001", "X-Biz-Trace", "tr-9"))
                .build());
        assertThat(presigned.getUrl()).contains("signedHeaders=");
        assertThat(presigned.getUrl()).contains("important%20contract.txt");
        URI uri = URI.create(presigned.getUrl());

        // 2a. 缺少必带自定义头 -> 403 且旧文件完好
        mockMvc.perform(put(uri)
                        .contentType(MediaType.TEXT_PLAIN)
                        .header("X-Biz-Tenant", "t-001")
                        .content("NEW_OK".getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isForbidden());
        assertThat(readAllBytesClosed(driver, path)).isEqualTo(oldContent);

        // 2b. 篡改自定义头值 -> 403 且旧文件完好
        mockMvc.perform(put(uri)
                        .contentType(MediaType.TEXT_PLAIN)
                        .header("X-Biz-Tenant", "t-999")
                        .header("X-Biz-Trace", "tr-9")
                        .content("NEW_OK".getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isForbidden());
        assertThat(readAllBytesClosed(driver, path)).isEqualTo(oldContent);

        // 2c. 超过全局 guard.maxFileSize (20B) -> 413 且绝不删毁既有旧文件！
        mockMvc.perform(put(uri)
                        .contentType(MediaType.TEXT_PLAIN)
                        .header("X-Biz-Tenant", "t-001")
                        .header("X-Biz-Trace", "tr-9")
                        .content("THIS_PAYLOAD_EXCEEDS_20_BYTES_LIMIT".getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isPayloadTooLarge());
        assertThat(driver.exists(path)).isTrue();
        assertThat(readAllBytesClosed(driver, path)).isEqualTo(oldContent);

        // 2d. 携带完整自定义头且在体积内 -> 200、内容更新且发布 StorageUploadedEvent
        byte[] newContent = "UPDATED_SAFE".getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(put(uri)
                        .contentType(MediaType.TEXT_PLAIN)
                        .header("X-Biz-Tenant", "t-001")
                        .header("X-Biz-Trace", "tr-9")
                        .content(newContent))
                .andExpect(status().isOk());
        assertThat(readAllBytesClosed(driver, path)).isEqualTo(newContent);
        assertThat(events).anyMatch(e -> e instanceof StorageUploadedEvent ue && path.equals(ue.getPath()));
    }

    @Test
    @DisplayName("Local 预签名下载端点支持 HEAD、nosniff、ETag/Last-Modified、If-None-Match 304、Range 206/416 与非法 MediaType 400")
    void testLocalPresignedDownloadHttpSemantics() throws Exception {
        String secret = "hardening-download-secret-key-2026";
        StorageProperties properties = new StorageProperties();
        properties.getLocal().setBasePath(tempDir.toString());
        properties.getLocal().setDomain("http://localhost:8080");
        properties.getLocal().setSecretKey(secret);

        LocalDriver driver = new LocalDriver(tempDir.toString(), "http://localhost:8080", secret);
        byte[] data = "0123456789ABCDEF".getBytes(StandardCharsets.UTF_8);
        String path = "reports/q4 report.txt";
        StorageObject uploaded = driver.upload(path, new ByteArrayInputStream(data), "text/plain", data.length);

        LocalStorageDownloadController controller = new LocalStorageDownloadController(properties, driver);
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(controller).build();

        PresignedUrl presigned = driver.getPresignedUrl(path, Duration.ofMinutes(15));
        URI uri = URI.create(presigned.getUrl());
        String expectedEtag = "\"" + uploaded.getEtag() + "\"";

        // 1. GET 常规下载带 nosniff / Accept-Ranges / ETag / Last-Modified
        mockMvc.perform(get(uri))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string(HttpHeaders.ACCEPT_RANGES, "bytes"))
                .andExpect(header().string(HttpHeaders.ETAG, expectedEtag))
                .andExpect(header().exists(HttpHeaders.LAST_MODIFIED))
                .andExpect(content().bytes(data));

        // 2. HEAD 探测返回 200 与完整头、0 字节响应体
        mockMvc.perform(head(uri))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string(HttpHeaders.ETAG, expectedEtag))
                .andExpect(header().longValue(HttpHeaders.CONTENT_LENGTH, data.length))
                .andExpect(content().bytes(new byte[0]));

        // 3. If-None-Match 命中 ETag 返回 304 Not Modified
        mockMvc.perform(get(uri).header(HttpHeaders.IF_NONE_MATCH, expectedEtag))
                .andExpect(status().isNotModified())
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string(HttpHeaders.ETAG, expectedEtag));

        // 4. Range 断点续传返回 206 Partial Content 与精准子区间
        mockMvc.perform(get(uri).header(HttpHeaders.RANGE, "bytes=4-9"))
                .andExpect(status().isPartialContent())
                .andExpect(header().string(HttpHeaders.CONTENT_RANGE, "bytes 4-9/16"))
                .andExpect(header().longValue(HttpHeaders.CONTENT_LENGTH, 6))
                .andExpect(content().string("456789"));

        // 5. 越界 Range 返回 416
        mockMvc.perform(get(uri).header(HttpHeaders.RANGE, "bytes=100-200"))
                .andExpect(status().isRequestedRangeNotSatisfiable())
                .andExpect(header().string(HttpHeaders.CONTENT_RANGE, "bytes */16"));

        // 6. 非法 MediaType 返回 400 而非 500
        PresignedUrl badMimeUrl = driver.getPresignedUrl(PresignedDownloadRequest.builder()
                .path(path)
                .duration(Duration.ofMinutes(15))
                .responseContentType("not_a_valid_mime_type")
                .build());
        URI badUri = URI.create(badMimeUrl.getUrl());
        mockMvc.perform(get(badUri))
                .andExpect(status().isBadRequest());
    }

    // ==========================================
    // 4. S3ChunkTokenUtil V2 与 V1 兼容、跨源预签名路由与有效期上限
    // ==========================================

    @Test
    @DisplayName("S3ChunkTokenUtil V2 免疫含 :: 路径碰撞并 100% 向下兼容历史 V1 Token 解码")
    void testS3ChunkTokenV2AndV1Compat() {
        String key = "chunk-secret-key-2026";
        String trickyPath = "archive/v1::v2/report.tar.gz";
        String trickyRawId = "raw::upload::id-123";

        String v2Token = S3ChunkTokenUtil.encode(trickyPath, trickyRawId, key);
        assertThat(v2Token).doesNotContain("/").doesNotContain("+");
        S3ChunkTokenUtil.S3ChunkToken decodedV2 = S3ChunkTokenUtil.decode(v2Token, key);
        assertThat(decodedV2.path()).isEqualTo(trickyPath);
        assertThat(decodedV2.rawUploadId()).isEqualTo(trickyRawId);

        // 构造历史 V1 Token 并验证平滑向下兼容
        String v1Data = "docs/legacy.pdf::legacy-upload-999";
        String v1Hmac = StorageSecurityUtil.hmacSha256(v1Data, key);
        String v1Token = Base64.getUrlEncoder().withoutPadding()
                .encodeToString((v1Data + "::" + v1Hmac).getBytes(StandardCharsets.UTF_8));
        S3ChunkTokenUtil.S3ChunkToken decodedV1 = S3ChunkTokenUtil.decode(v1Token, key);
        assertThat(decodedV1.path()).isEqualTo("docs/legacy.pdf");
        assertThat(decodedV1.rawUploadId()).isEqualTo("legacy-upload-999");
    }

    @Test
    @DisplayName("StorageTemplate 跨源预签名按 request.source 路由至对应驱动、绑定冲突 Fail-Fast 且强校 maxPresignDuration")
    void testPresignedCrossSourceRoutingConflictAndMaxDuration() throws Exception {
        Path dir1 = tempDir.resolve("src1");
        Path dir2 = tempDir.resolve("src2");
        Files.createDirectories(dir1);
        Files.createDirectories(dir2);

        LocalDriver d1 = new LocalDriver(dir1.toString(), "http://localhost:8080", "secret-primary-1",
                LocalDriver.DEFAULT_DOWNLOAD_ENDPOINT, LocalDriver.DEFAULT_UPLOAD_ENDPOINT, null);
        LocalDriver d2 = new LocalDriver(dir2.toString(), "http://localhost:8080", "secret-archive-2",
                LocalDriver.DEFAULT_DOWNLOAD_ENDPOINT, LocalDriver.DEFAULT_UPLOAD_ENDPOINT, "archive");
        StorageDriverFactory factory = new StorageDriverFactory("primary", Map.of("primary", d1, "archive", d2));
        StorageTemplate template = new StorageTemplate(d1, factory);
        template.setMaxPresignDuration(Duration.ofDays(7));

        // 未绑定模板按 request.source=archive 路由至 d2 并使用 secret-archive-2 签发
        PresignedUrl dlUrl = template.getPresignedUrl(PresignedDownloadRequest.builder()
                .path("cold/a.txt")
                .duration(Duration.ofMinutes(10))
                .source("archive")
                .build());
        URI dlUri = URI.create(dlUrl.getUrl());
        String query = dlUri.getRawQuery();
        long expires = Long.parseLong(extractQueryParam(query, "expires"));
        String sig = extractQueryParam(query, "signature");
        String expectedPayload = StorageSecurityUtil.buildPresignedDownloadSignaturePayload("cold/a.txt", expires, null, null, null, "archive");
        assertThat(StorageSecurityUtil.verifyHmacSha256(expectedPayload, "secret-archive-2", sig)).isTrue();
        assertThat(StorageSecurityUtil.verifyHmacSha256(expectedPayload, "secret-primary-1", sig)).isFalse();

        // 已显式绑定 use("primary") 但 request.source="archive" -> 冲突 Fail-Fast
        assertThatThrownBy(() -> template.use("primary").getPresignedUploadUrl(PresignedUploadRequest.builder()
                .path("cold/a.txt")
                .duration(Duration.ofMinutes(10))
                .source("archive")
                .build()))
                .isInstanceOf(StorageException.class)
                .extracting(e -> ((StorageException) e).getResultCode())
                .isEqualTo(StorageResultCode.OPERATION_FAILED);

        // 超出 maxPresignDuration (7d) -> Fail-Fast
        assertThatThrownBy(() -> template.getPresignedUrl("cold/a.txt", Duration.ofDays(8)))
                .isInstanceOf(StorageException.class)
                .extracting(e -> ((StorageException) e).getResultCode())
                .isEqualTo(StorageResultCode.OPERATION_FAILED);
    }

    // ==========================================
    // 5. downloadAsZip Zip Slip / 响应头污染防卫 & StorageResource 异常隔离
    // ==========================================

    @Test
    @DisplayName("downloadAsZip 拦截 Zip Slip，且文件缺失时不提前污染 HttpServletResponse 响应头")
    void testDownloadAsZipZipSlipAndNoHeaderPollution() {
        LocalDriver driver = new LocalDriver(tempDir.toString());
        StorageTemplate template = new StorageTemplate(driver);
        template.uploadString("safe/a.txt", "hello");

        // 1. Zip Slip 拦截
        Map<String, String> evilMap = new LinkedHashMap<>();
        evilMap.put("safe/a.txt", "../../evil.txt");
        assertThatThrownBy(() -> template.downloadAsZip(evilMap, new ByteArrayOutputStream()))
                .isInstanceOf(StorageException.class)
                .extracting(e -> ((StorageException) e).getResultCode())
                .isEqualTo(StorageResultCode.INVALID_PATH);

        // 2. 缺失文件时不得提前写入 Content-Type 或 Content-Disposition
        MockHttpServletResponse response = new MockHttpServletResponse();
        assertThatThrownBy(() -> template.downloadAsZip(List.of("safe/a.txt", "safe/missing.txt"), response, "batch\r\nX-Injected: 1"))
                .isInstanceOf(StorageException.class)
                .extracting(e -> ((StorageException) e).getResultCode())
                .isEqualTo(StorageResultCode.OBJECT_NOT_FOUND);
        assertThat(response.getContentType()).isNull();
        assertThat(response.getHeader(HttpHeaders.CONTENT_DISPOSITION)).isNull();
    }

    @Test
    @DisplayName("StorageResource 写异常中止绝不上传脏文件、空元数据字段无 NPE、403 异常不伪装为 404")
    void testStorageResourceHardening() throws Exception {
        // 1. 写入中途发生异常后 close() 严禁上传半写文件
        LocalDriver driver = new LocalDriver(tempDir.toString());
        StorageResource res = new StorageResource("res/partial.txt", driver);
        try (OutputStream out = res.getOutputStream()) {
            out.write("half".getBytes(StandardCharsets.UTF_8));
            // 传入非法越界偏移触发 write 异常，验证 aborted 标记阻止 close() 上传
            assertThrows(IndexOutOfBoundsException.class, () -> out.write(new byte[2], 0, 10));
        }
        assertThat(driver.exists("res/partial.txt")).isFalse();

        // 2. 元数据字段为 null 时 contentLength/lastModified 不抛 NPE
        StorageDriver stubDriver = mock(StorageDriver.class);
        when(stubDriver.getMetadata("null-fields.bin"))
                .thenReturn(StorageObject.builder().path("null-fields.bin").size(null).lastModified(null).build());
        StorageResource nullFieldsRes = new StorageResource("null-fields.bin", stubDriver);
        assertThat(nullFieldsRes.contentLength()).isEqualTo(0L);
        assertThat(nullFieldsRes.lastModified()).isEqualTo(0L);

        // 3. 非 OBJECT_NOT_FOUND（403 AccessDenied）抛通用 IOException 而非 FileNotFoundException
        when(stubDriver.download("denied.bin"))
                .thenThrow(new StorageException(StorageResultCode.STORAGE_ACCESS_DENIED, "403 AccessDenied"));
        StorageResource deniedRes = new StorageResource("denied.bin", stubDriver);
        assertThatThrownBy(deniedRes::getInputStream)
                .isInstanceOf(IOException.class)
                .isNotInstanceOf(FileNotFoundException.class);
    }

    private static byte[] readAllBytesClosed(LocalDriver driver, String path) throws IOException {
        try (java.io.InputStream in = driver.download(path)) {
            return in.readAllBytes();
        }
    }

    private static String extractQueryParam(String query, String key) {
        for (String pair : query.split("&")) {
            int idx = pair.indexOf('=');
            if (idx > 0 && pair.substring(0, idx).equals(key)) {
                return pair.substring(idx + 1);
            }
        }
        return null;
    }
}
