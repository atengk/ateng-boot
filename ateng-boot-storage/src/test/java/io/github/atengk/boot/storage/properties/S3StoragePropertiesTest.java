package io.github.atengk.boot.storage.properties;

import io.github.atengk.boot.storage.driver.S3Driver;
import io.github.atengk.boot.storage.exception.StorageException;
import io.github.atengk.boot.storage.exception.StorageResultCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.UploadPartRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.UploadPartPresignRequest;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * S3 存储配置属性与客户端装配单元测试
 *
 * @author Ateng
 * @since 2026-10-28
 */
@DisplayName("S3StorageProperties 生产级连接池与超时治理测试")
class S3StoragePropertiesTest {

    @Test
    @DisplayName("测试 S3 连接池与超时默认值符合生产安全基线")
    void testDefaultValues() {
        S3StorageProperties properties = new S3StorageProperties();

        assertEquals(Duration.ofSeconds(10), properties.getConnectTimeout());
        assertEquals(Duration.ofSeconds(30), properties.getSocketTimeout());
        assertEquals(Duration.ofSeconds(60), properties.getApiCallTimeout());
        assertEquals(Duration.ofSeconds(10), properties.getConnectionAcquisitionTimeout());
        assertEquals(50, properties.getMaxConnections());
        assertEquals("us-east-1", properties.getRegion());
        assertEquals(true, properties.isPathStyle());
        assertNull(properties.getPresignEndpoint());
    }

    @Test
    @DisplayName("测试 S3 配置属性支持自定义覆盖")
    void testCustomProperties() {
        S3StorageProperties properties = new S3StorageProperties();
        properties.setConnectTimeout(Duration.ofSeconds(5));
        properties.setSocketTimeout(Duration.ofSeconds(15));
        properties.setApiCallTimeout(Duration.ofSeconds(20));
        properties.setConnectionAcquisitionTimeout(Duration.ofSeconds(8));
        properties.setMaxConnections(100);

        assertEquals(Duration.ofSeconds(5), properties.getConnectTimeout());
        assertEquals(Duration.ofSeconds(15), properties.getSocketTimeout());
        assertEquals(Duration.ofSeconds(20), properties.getApiCallTimeout());
        assertEquals(Duration.ofSeconds(8), properties.getConnectionAcquisitionTimeout());
        assertEquals(100, properties.getMaxConnections());
    }

    @Test
    @DisplayName("测试 S3Driver.createS3Client 防御性检查 null")
    void testCreateS3ClientNull() {
        assertThrows(StorageException.class, () -> S3Driver.createS3Client(null));
    }

    @Test
    @DisplayName("测试 S3Driver.createS3Client 装配 ApacheHttpClient 连接池与超时治理")
    void testCreateS3ClientWithApacheHttpClient() {
        S3StorageProperties properties = new S3StorageProperties();
        properties.setEndpoint("http://127.0.0.1:9000");
        properties.setBucket("test-bucket");
        properties.setAccessKey("admin");
        properties.setSecretKey("Admin@123");
        properties.setRegion("us-east-1");
        properties.setPathStyle(true);
        properties.setConnectTimeout(Duration.ofSeconds(5));
        properties.setSocketTimeout(Duration.ofSeconds(15));
        properties.setApiCallTimeout(Duration.ofSeconds(30));
        properties.setConnectionAcquisitionTimeout(Duration.ofSeconds(5));
        properties.setMaxConnections(20);

        try (S3Client s3Client = S3Driver.createS3Client(properties)) {
            assertNotNull(s3Client, "S3Client 实例应当成功构建且非空");
        }
    }

    @Test
    @DisplayName("测试 S3Driver.createS3Presigner 优先使用独立公网 presignEndpoint 并正确生成三类 SigV4 外链")
    void testCreateS3PresignerUsesPresignEndpoint() {
        S3StorageProperties properties = new S3StorageProperties();
        properties.setEndpoint("http://rustfs:9000");
        properties.setPresignEndpoint("  https://s3.example.com  ");
        properties.setBucket("test-bucket");
        properties.setAccessKey("test-ak");
        properties.setSecretKey("test-sk");
        properties.setRegion("us-east-1");
        properties.setPathStyle(true);

        try (S3Presigner presigner = S3Driver.createS3Presigner(properties)) {
            String putUrl = presigner.presignPutObject(PutObjectPresignRequest.builder()
                    .signatureDuration(Duration.ofMinutes(10))
                    .putObjectRequest(PutObjectRequest.builder().bucket("test-bucket").key("contracts/a.txt").build())
                    .build()).url().toString();
            String getUrl = presigner.presignGetObject(GetObjectPresignRequest.builder()
                    .signatureDuration(Duration.ofMinutes(10))
                    .getObjectRequest(GetObjectRequest.builder().bucket("test-bucket").key("contracts/a.txt").build())
                    .build()).url().toString();
            String partUrl = presigner.presignUploadPart(UploadPartPresignRequest.builder()
                    .signatureDuration(Duration.ofMinutes(10))
                    .uploadPartRequest(UploadPartRequest.builder().bucket("test-bucket").key("contracts/a.txt").uploadId("u1").partNumber(1).build())
                    .build()).url().toString();

            for (String url : new String[]{putUrl, getUrl, partUrl}) {
                assertTrue(url.startsWith("https://s3.example.com/test-bucket/contracts/a.txt"), "应面向 presignEndpoint 签名: " + url);
                assertTrue(url.contains("X-Amz-Signature="), "应包含 SigV4 签名参数: " + url);
                assertFalse(url.contains("rustfs:9000"), "不得暴露内网 endpoint: " + url);
            }
        }
    }

    @Test
    @DisplayName("测试 S3Driver.createS3Presigner 在 presignEndpoint 为空或空白时回退使用 endpoint")
    void testCreateS3PresignerFallbackToEndpoint() {
        S3StorageProperties properties = new S3StorageProperties();
        properties.setEndpoint("http://127.0.0.1:9000");
        properties.setPresignEndpoint("   ");
        properties.setBucket("test-bucket");
        properties.setAccessKey("test-ak");
        properties.setSecretKey("test-sk");
        properties.setRegion("us-east-1");
        properties.setPathStyle(true);

        try (S3Presigner presigner = S3Driver.createS3Presigner(properties)) {
            String putUrl = presigner.presignPutObject(PutObjectPresignRequest.builder()
                    .signatureDuration(Duration.ofMinutes(10))
                    .putObjectRequest(PutObjectRequest.builder().bucket("test-bucket").key("docs/fallback.txt").build())
                    .build()).url().toString();
            assertTrue(putUrl.startsWith("http://127.0.0.1:9000/test-bucket/docs/fallback.txt"));
        }
    }

    @Test
    @DisplayName("测试 S3Driver.createS3Presigner 对非法 presignEndpoint 快速失败并保留因果异常")
    void testCreateS3PresignerRejectsInvalidPresignEndpoint() {
        S3StorageProperties missingScheme = new S3StorageProperties();
        missingScheme.setPresignEndpoint("s3.example.com:9000");
        StorageException ex1 = assertThrows(StorageException.class, () -> S3Driver.createS3Presigner(missingScheme));
        assertEquals(StorageResultCode.OPERATION_FAILED, ex1.getResultCode());

        S3StorageProperties invalidScheme = new S3StorageProperties();
        invalidScheme.setPresignEndpoint("ftp://s3.example.com");
        StorageException ex2 = assertThrows(StorageException.class, () -> S3Driver.createS3Presigner(invalidScheme));
        assertEquals(StorageResultCode.OPERATION_FAILED, ex2.getResultCode());

        S3StorageProperties invalidSyntax = new S3StorageProperties();
        invalidSyntax.setPresignEndpoint("http://bad host");
        StorageException ex3 = assertThrows(StorageException.class, () -> S3Driver.createS3Presigner(invalidSyntax));
        assertEquals(StorageResultCode.OPERATION_FAILED, ex3.getResultCode());
        assertNotNull(ex3.getCause());
    }
}
